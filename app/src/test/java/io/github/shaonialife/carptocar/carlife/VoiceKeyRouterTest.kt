package io.github.shaonialife.carptocar.carlife

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 方控语音键状态机（2026-11-30 规格）。
 *
 * 手势：按下立即启动；语音活跃时再按 = 关闭；松手只在 1.5s～15s 才发停止；
 * 60s 租约兜底；START 后 800ms 无 `语音=1` 补 `0x10066`；`0x6803 STOP_HID` 只清按住态。
 */
class VoiceKeyRouterTest {
    private var now = 1_000L
    private val sent = mutableListOf<Int>()
    private val fallbacks = mutableListOf<Long>()
    private val ends = mutableListOf<Long>()
    private val logs = mutableListOf<String>()
    private val scheduled = mutableListOf<Pair<Long, () -> Unit>>()

    private val router =
        VoiceKeyRouter(
            nowMillis = { now },
            send = { sent.add(it) },
            sendVoiceControl = { fallbacks.add(now) },
            log = { logs.add(it) },
            onVoiceEnd = { ends.add(now) },
            scheduleDelay = { delay, action -> scheduled.add(now + delay to action) },
        )

    private fun advance(ms: Long) {
        now += ms
        var guard = 0
        while (guard++ < 50) {
            val due = scheduled.filter { it.first <= now }
            if (due.isEmpty()) return
            due.forEach { it.second() }
            scheduled.removeAll { it.first <= now }
        }
    }

    private fun down() = router.onSiriAction(VoiceKeyRouter.SIRI_ACTION_DOWN)

    private fun up() = router.onSiriAction(VoiceKeyRouter.SIRI_ACTION_UP)

    private fun engineVoice(active: Boolean) = router.onEngineVoice(active)

    @Test
    fun prewarmIsIgnored() {
        router.onSiriAction(VoiceKeyRouter.SIRI_ACTION_PREWARM)
        assertTrue(sent.isEmpty())
        assertTrue(logs.any { it.contains("预热") })
    }

    @Test
    fun pressStartsImmediatelyWithoutHoldWait() {
        down()
        assertEquals(listOf(CarLifeProtocol.HardKey.VR_START), sent)
    }

    @Test
    fun fallbackVoiceControlAfter800msWithoutEngineVoice() {
        down()
        assertTrue(fallbacks.isEmpty())
        advance(VoiceKeyRouter.FALLBACK_MILLIS)
        assertEquals(1, fallbacks.size)
        assertTrue(logs.any { it.contains("0x10066") })
    }

    @Test
    fun engineVoiceConfirmsAndCancelsFallback() {
        down()
        advance(300)
        engineVoice(true)
        advance(VoiceKeyRouter.FALLBACK_MILLIS + 100)
        assertTrue(fallbacks.isEmpty())
        assertTrue(logs.any { it.contains("启动已确认") })
    }

    @Test
    fun secondPressWhileActiveClosesVoice() {
        down()
        advance(VoiceKeyRouter.FALLBACK_MILLIS)
        engineVoice(true)
        up() // 短按松开：不打断
        advance(500)
        down() // 再次按下 → 关闭
        assertEquals(
            listOf(CarLifeProtocol.HardKey.VR_START, CarLifeProtocol.HardKey.VR_STOP),
            sent,
        )
        assertTrue(logs.any { it.contains("再次按即关闭") })
    }

    @Test
    fun shortPressReleaseDoesNotStop() {
        down()
        engineVoice(true)
        advance(1_000) // < 1.5s
        up()
        assertEquals(listOf(CarLifeProtocol.HardKey.VR_START), sent)
        assertTrue(logs.any { it.contains("短按松开") })
    }

    @Test
    fun pttWindowReleaseStopsAndNotifiesEnd() {
        down()
        engineVoice(true)
        advance(3_000) // 1.5s ~ 15s 之间
        up()
        assertEquals(
            listOf(CarLifeProtocol.HardKey.VR_START, CarLifeProtocol.HardKey.VR_STOP),
            sent,
        )
        assertEquals(1, ends.size)
    }

    @Test
    fun overLongPressReleaseDoesNotStop() {
        down()
        engineVoice(true)
        advance(VoiceKeyRouter.STOP_MAX_HOLD_MILLIS + 1)
        up()
        assertEquals(listOf(CarLifeProtocol.HardKey.VR_START), sent)
        assertTrue(logs.any { it.contains("超长按") })
    }

    @Test
    fun boundaryJustBelowMinHoldDoesNotStop() {
        down()
        engineVoice(true)
        advance(VoiceKeyRouter.STOP_MIN_HOLD_MILLIS - 1)
        up()
        assertEquals(listOf(CarLifeProtocol.HardKey.VR_START), sent)
    }

    @Test
    fun boundaryAtMinHoldStops() {
        down()
        engineVoice(true)
        advance(VoiceKeyRouter.STOP_MIN_HOLD_MILLIS)
        up()
        assertEquals(
            listOf(CarLifeProtocol.HardKey.VR_START, CarLifeProtocol.HardKey.VR_STOP),
            sent,
        )
    }

    @Test
    fun leaseSendsStopWhenEngineGivesNoState() {
        down()
        advance(VoiceKeyRouter.LEASE_MILLIS)
        assertEquals(
            listOf(CarLifeProtocol.HardKey.VR_START, CarLifeProtocol.HardKey.VR_STOP),
            sent,
        )
        assertTrue(logs.any { it.contains("租约到期") })
    }

    @Test
    fun engineVoiceRefreshesLease() {
        down()
        engineVoice(true)
        advance(VoiceKeyRouter.LEASE_MILLIS - 5_000)
        engineVoice(true) // 续租
        advance(10_000) // 距第二次 VR=1 只有 10s，不该到期
        assertEquals(listOf(CarLifeProtocol.HardKey.VR_START), sent)
        advance(VoiceKeyRouter.LEASE_MILLIS)
        assertEquals(
            listOf(CarLifeProtocol.HardKey.VR_START, CarLifeProtocol.HardKey.VR_STOP),
            sent,
        )
    }

    @Test
    fun engineVoiceZeroEndsSessionWithoutStop() {
        down()
        engineVoice(true)
        engineVoice(false)
        advance(VoiceKeyRouter.LEASE_MILLIS + 1_000)
        assertEquals(listOf(CarLifeProtocol.HardKey.VR_START), sent)
        assertTrue(logs.any { it.contains("语音会话结束") })
    }

    @Test
    fun staleEngineVoiceZeroRightAfterStartIsIgnored() {
        down()
        advance(200)
        engineVoice(false) // 启动后 200ms 的陈旧 语音=0
        assertTrue(logs.any { it.contains("陈旧上报") })
        // 仍然活跃：800ms 后补兜底，租约到点仍会停
        advance(VoiceKeyRouter.FALLBACK_MILLIS)
        assertEquals(1, fallbacks.size)
        advance(VoiceKeyRouter.LEASE_MILLIS)
        assertEquals(
            listOf(CarLifeProtocol.HardKey.VR_START, CarLifeProtocol.HardKey.VR_STOP),
            sent,
        )
    }

    @Test
    fun stopHidOnlyClearsPressedStateWithoutStop() {
        down()
        engineVoice(true)
        advance(2_000)
        router.onStopHid()
        up()
        assertEquals(listOf(CarLifeProtocol.HardKey.VR_START), sent)
        assertTrue(ends.isEmpty())
        assertTrue(logs.any { it.contains("STOP_HID") })
    }

    @Test
    fun stopHidWithoutPressIsNoOp() {
        router.onStopHid()
        assertTrue(sent.isEmpty())
        assertEquals(0, logs.size)
    }

    @Test
    fun hidPathUsesSameStateMachine() {
        router.onHidDown("0x6802 0xCF")
        assertEquals(listOf(CarLifeProtocol.HardKey.VR_START), sent)
        engineVoice(true)
        advance(2_000)
        router.onHidUp("0x6802 0xCF")
        assertEquals(
            listOf(CarLifeProtocol.HardKey.VR_START, CarLifeProtocol.HardKey.VR_STOP),
            sent,
        )
        assertEquals(1, ends.size)
    }

    @Test
    fun releaseWithoutPressIsIgnored() {
        up()
        assertTrue(sent.isEmpty())
    }

    @Test
    fun repeatedDownWhileHeldIsIgnored() {
        down()
        down()
        assertEquals(1, sent.size)
        assertTrue(logs.any { it.contains("重复按下") })
    }

    @Test
    fun unknownActionIsIgnored() {
        router.onSiriAction(null)
        router.onSiriAction(0)
        router.onSiriAction(99)
        assertTrue(sent.isEmpty())
        assertEquals(3, logs.size)
    }

    @Test
    fun resetClearsActiveLease() {
        down()
        engineVoice(true)
        router.reset()
        advance(VoiceKeyRouter.LEASE_MILLIS + 1_000)
        assertFalse(sent.contains(CarLifeProtocol.HardKey.VR_STOP))
    }
}
