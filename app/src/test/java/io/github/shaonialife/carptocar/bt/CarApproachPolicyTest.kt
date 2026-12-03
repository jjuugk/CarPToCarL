package io.github.shaonialife.carptocar.bt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「靠近车机自动启动」判定测试（2026-10-30）。
 *
 * 真实触发点是系统蓝牙 ACL 广播，时序不可控；这里只锁住「什么情况该拉起 App」这段
 * 纯逻辑——尤其要守住两条：**没指定目标车机时绝不动作**、**手动断开后不许立刻回流**。
 */
class CarApproachPolicyTest {
    private val target = "AA:BB:CC:DD:EE:FF"

    private fun decide(
        address: String? = target,
        targetAddress: String? = target,
        enabled: Boolean = true,
        sessionRunning: Boolean = false,
        suppressed: Boolean = false,
        lastTriggerAt: Long = 0L,
        now: Long = 1_000_000L,
        retrying: Boolean = false,
    ) = CarApproachPolicy.onAclConnected(
        eventAddress = address,
        targetAddress = targetAddress,
        enabled = enabled,
        sessionRunning = sessionRunning,
        suppressed = suppressed,
        lastTriggerAt = lastTriggerAt,
        now = now,
        retrying = retrying,
    )

    @Test
    fun `目标车机靠近且空闲时触发`() {
        assertEquals(CarApproachPolicy.Decision.TRIGGER, decide())
    }

    @Test
    fun `地址大小写不同也算同一台车机`() {
        assertEquals(
            CarApproachPolicy.Decision.TRIGGER,
            decide(address = "aa:bb:cc:dd:ee:ff", targetAddress = "AA:BB:CC:DD:EE:FF"),
        )
    }

    @Test
    fun `开关关闭时什么都不做`() {
        assertEquals(CarApproachPolicy.Decision.DISABLED, decide(enabled = false))
    }

    @Test
    fun `未指定目标车机时不触发——避免误连其它已配对设备`() {
        assertEquals(CarApproachPolicy.Decision.NO_TARGET, decide(targetAddress = null))
        assertEquals(CarApproachPolicy.Decision.NO_TARGET, decide(targetAddress = "  "))
    }

    @Test
    fun `别的设备连上来不算车机靠近`() {
        assertEquals(CarApproachPolicy.Decision.NOT_TARGET, decide(address = "11:22:33:44:55:66"))
        assertEquals(CarApproachPolicy.Decision.NOT_TARGET, decide(address = null))
        assertEquals(CarApproachPolicy.Decision.NOT_TARGET, decide(address = ""))
    }

    @Test
    fun `会话已在跑时不重复拉起`() {
        assertEquals(CarApproachPolicy.Decision.SESSION_RUNNING, decide(sessionRunning = true))
    }

    @Test
    fun `正在重试但还没建链时不冒称已有会话`() {
        // 2026-11-14 一加 15 实测：车机没开无线 CarPlay，蓝牙客户端一路退避重试，
        // 旧判定把「重试中」当成「已有会话」，靠近唤醒整场都被自己挡掉。
        assertEquals(CarApproachPolicy.Decision.RETRYING, decide(retrying = true))
    }

    @Test
    fun `真会话优先于重试标记`() {
        assertEquals(
            CarApproachPolicy.Decision.SESSION_RUNNING,
            decide(sessionRunning = true, retrying = true),
        )
    }

    @Test
    fun `重试中不拉起界面——优先级低于抑制、高于节流`() {
        // 抑制是用户意愿，最高优先。
        assertEquals(
            CarApproachPolicy.Decision.SUPPRESSED,
            decide(suppressed = true, retrying = true),
        )
        // 节流只管「拉起界面」；重试中的处理是「催一轮重连」，可以照做。
        assertEquals(
            CarApproachPolicy.Decision.RETRYING,
            decide(retrying = true, lastTriggerAt = 999_999L),
        )
    }

    @Test
    fun `手动断开后的抑制期内保持安静`() {
        assertEquals(CarApproachPolicy.Decision.SUPPRESSED, decide(suppressed = true))
    }

    @Test
    fun `抑制优先于节流`() {
        assertEquals(
            CarApproachPolicy.Decision.SUPPRESSED,
            decide(suppressed = true, lastTriggerAt = 999_999L),
        )
    }

    @Test
    fun `同一次靠近只触发一次`() {
        assertEquals(
            CarApproachPolicy.Decision.THROTTLED,
            decide(lastTriggerAt = 1_000_000L - 1L),
        )
        // 刚好到间隔：允许再触发（车机短线重连的场景）
        assertEquals(
            CarApproachPolicy.Decision.TRIGGER,
            decide(lastTriggerAt = 1_000_000L - CarApproachPolicy.RETRIGGER_INTERVAL_MILLIS),
        )
    }

    @Test
    fun `上次触发在未来（系统时间被调整）时按节流处理，不连发`() {
        assertEquals(CarApproachPolicy.Decision.THROTTLED, decide(lastTriggerAt = 1_200_000L))
    }

    @Test
    fun `ACL 兜底让位：伴生刚占坑时 ACL 被节流挡掉`() {
        // 2026-12-02：ACL 延迟 1.5s 才走统一入口。若这期间伴生主通道已触发并写下
        // lastTriggerAt，ACL 到达时必须被 THROTTLED——这正是「伴生优先、ACL 兜底」的判据。
        val companionTriggeredAt = 990_000L // now=1_000_000L，即 10 秒前伴生刚拉起
        assertEquals(
            CarApproachPolicy.Decision.THROTTLED,
            decide(lastTriggerAt = companionTriggeredAt),
        )
        // 超过 90 秒窗口后 ACL 仍可兜底触发（伴生没来或回调丢失的场景）
        assertEquals(
            CarApproachPolicy.Decision.TRIGGER,
            decide(lastTriggerAt = 1_000_000L - CarApproachPolicy.RETRIGGER_INTERVAL_MILLIS - 1L),
        )
    }

    @Test
    fun `ACL 兜底延迟在合理范围——短于节流窗口且长于 ANR 阈值下限`() {
        // 仅「伴生已关联」时才走这段延迟让位（未关联时 ACL 立即触发，不白等）。
        // 延迟必须：① 远小于 90s 节流窗口（否则兜底变慢）；② ≥ 1s（覆盖伴生 presence 回调）；
        // ③ 远小于 ANR 阈值 5s（goAsync 保活期间不能触发 ANR）。
        val delay = CarApproachReceiver.ACL_FALLBACK_DELAY_MS
        assertTrue("ACL 兜底延迟应 ≥1s 才给伴生让位窗口", delay >= 1_000L)
        assertTrue("ACL 兜底延迟应远小于 90s 节流窗口", delay < CarApproachPolicy.RETRIGGER_INTERVAL_MILLIS)
        assertTrue("ACL 兜底延迟应小于 ANR 阈值 5s", delay < 5_000L)
    }

    @Test
    fun `抑制窗口内保持安静`() {
        assertTrue(
            CarApproachPolicy.suppressionActive(
                suppressed = true,
                suppressedAt = 1_000_000L,
                now = 1_000_000L + 60_000L,
            ),
        )
    }

    @Test
    fun `抑制窗口结束后自动失效——人在车上关掉 App 也能被重新拉起`() {
        // 车机蓝牙一直连着就不会有 ACL_DISCONNECTED，标记没有别的机会被清除；
        // 所以窗口之外必须自然失效，否则用户还在车里却永远等不到自动拉起。
        assertFalse(
            CarApproachPolicy.suppressionActive(
                suppressed = true,
                suppressedAt = 1_000_000L,
                now = 1_000_000L + CarApproachPolicy.SUPPRESS_AFTER_MANUAL_STOP_MILLIS,
            ),
        )
    }

    @Test
    fun `旧版本写的抑制标记（无时刻）仍按有效处理`() {
        assertTrue(CarApproachPolicy.suppressionActive(true, suppressedAt = 0L, now = 2_000_000L))
        assertFalse(CarApproachPolicy.suppressionActive(false, suppressedAt = 0L, now = 2_000_000L))
    }
}
