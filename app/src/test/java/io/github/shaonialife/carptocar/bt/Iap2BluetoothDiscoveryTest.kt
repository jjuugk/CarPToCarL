package io.github.shaonialife.carptocar.bt

import io.github.shaonialife.carptocar.carplay.bt.Iap2BluetoothDiscovery
import io.github.shaonialife.carptocar.carplay.bt.Iap2BluetoothDiscovery.Attempt
import io.github.shaonialife.carptocar.carplay.bt.Iap2BluetoothDiscovery.Service
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Iap2BluetoothDiscoveryTest {
    private val discovery = Iap2BluetoothDiscovery()
    private val car = "02:12:34:56:78:AB"
    private val car2 = "02:12:34:56:78:CD"
    private val headset = "02:12:34:56:78:EF"

    @Test
    fun `自动模式首轮试拨失败后 入站对端能恢复为下轮候选`() {
        discovery.recordService(car, Service.UNKNOWN)
        assertEquals(Attempt.SOFT_PROBE, attempt(car))
        discovery.recordFailure(car, Attempt.SOFT_PROBE)
        assertNull(attempt(car))

        // 入站成功登记的是实际 RFCOMM 地址，不是配对名或 SDP 广播。
        val rememberedAddress = car.lowercase()
        repeat(3) {
            assertEquals(Attempt.KNOWN, attempt(car, rememberedPeer = rememberedAddress))
            discovery.recordFailure(car, Attempt.KNOWN)
        }
        // 实际对端地址优先于可能误报的设备类或设备名，但仍不要抢它的音频。
        val audioLikePeer = attempt(car, rememberedPeer = rememberedAddress, personalAudio = true)
        assertEquals(Attempt.KNOWN, audioLikePeer)
        assertFalse(audioLikePeer!!.allowsAudioRetry(personalAudio = true))
        assertEquals(Attempt.SOFT_PROBE, attempt(car2, rememberedPeer = rememberedAddress))
    }

    @Test
    fun `指定目标或已知车机遇到未知 SDP 时仍可退避后直连 迟到的 UUID 不被掩盖`() {
        for ((address, selected) in listOf(car to false, car2 to true)) {
            discovery.recordService(address, Service.UNKNOWN)
            repeat(3) {
                assertEquals(Attempt.KNOWN, attempt(address, selected, rememberedPeer = car))
                discovery.recordFailure(address, Attempt.KNOWN)
            }
            assertEquals(
                Attempt.ADVERTISED,
                attempt(address, selected, rememberedPeer = car, advertisesService = true),
            )
        }
    }

    @Test
    fun `明确不广播服务的记忆车机只等入站 指定目标保留兼容试拨但不断音频`() {
        discovery.recordService(car, Service.MISSING)
        repeat(3) {
            assertNull(attempt(car, rememberedPeer = car))
        }
        val explicitProbe = attempt(car, selected = true, rememberedPeer = car)
        assertEquals(Attempt.TARGET_WITHOUT_SERVICE, explicitProbe)
        assertFalse(explicitProbe!!.allowsAudioRetry(personalAudio = false))
    }

    @Test
    fun `普通音频和无法识别的非车机不会被反复试拨或断音频`() {
        assertNull(attempt(headset, personalAudio = true))
        discovery.recordService(headset, Service.UNKNOWN)
        val mistakenTarget = attempt(headset, selected = true, personalAudio = true)
        assertEquals(Attempt.SOFT_PROBE, mistakenTarget)
        discovery.recordFailure(headset, Attempt.SOFT_PROBE)

        // 系统没有提供耳机类和可识别的名称时，最多给一次无损试拨。
        discovery.recordService(car2, Service.UNKNOWN)
        val unverifiedProbe = attempt(car2)
        assertEquals(Attempt.SOFT_PROBE, unverifiedProbe)
        discovery.recordFailure(car2, Attempt.SOFT_PROBE)

        repeat(3) {
            assertNull(attempt(headset, selected = true, personalAudio = true))
            assertNull(attempt(car2, rememberedPeer = car))
        }
        assertTrue(attempt(car2, advertisesService = true)!!.allowsAudioRetry(personalAudio = false))
    }

    private fun attempt(
        address: String,
        selected: Boolean = false,
        rememberedPeer: String? = null,
        personalAudio: Boolean = false,
        advertisesService: Boolean = false,
    ): Attempt? = discovery.attempt(
        address,
        discovery.cachedService(address) { advertisesService },
        selected,
        rememberedPeer,
        personalAudio,
    )
}
