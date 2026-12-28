package io.github.shaonialife.carptocar.bt

import android.bluetooth.BluetoothProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 延迟关闭蓝牙 · CarLife 链接稳定性测试的交接时机判定。 */
class BtHandoffDelayPolicyTest {
    @Test
    fun `开关关闭时无论帧数多少都按原版立即交接`() {
        assertEquals(0L, BtHandoffDelayPolicy.delayMs(false, 0L))
        assertEquals(0L, BtHandoffDelayPolicy.delayMs(false, 11L))
        assertEquals(0L, BtHandoffDelayPolicy.delayMs(false, 1_000L))
    }

    @Test
    fun `开关打开且帧数不超过阈值时等待固定窗口`() {
        assertEquals(BtHandoffDelayPolicy.DELAY_MS, BtHandoffDelayPolicy.delayMs(true, 0L))
        assertEquals(BtHandoffDelayPolicy.DELAY_MS, BtHandoffDelayPolicy.delayMs(true, 1L))
        assertEquals(BtHandoffDelayPolicy.DELAY_MS, BtHandoffDelayPolicy.delayMs(true, 10L))
    }

    @Test
    fun `开关打开且帧数超过阈值时立即按原版交接`() {
        assertEquals(0L, BtHandoffDelayPolicy.delayMs(true, 11L))
        assertEquals(0L, BtHandoffDelayPolicy.delayMs(true, 100L))
    }

    @Test
    fun `保持蓝牙连接默认关`() {
        assertFalse(BtKeepConnectedOption.DEFAULT_ENABLED)
    }

    @Test
    fun `保持蓝牙连接打开时优先于延迟交接直接跳过`() {
        assertNull(
            BtHandoffDelayPolicy.delayMsOrNull(
                keepConnected = true,
                optionEnabled = false,
                deliveredFrames = 0L,
            ),
        )
        assertNull(
            BtHandoffDelayPolicy.delayMsOrNull(
                keepConnected = true,
                optionEnabled = true,
                deliveredFrames = 0L,
            ),
        )
        assertNull(
            BtHandoffDelayPolicy.delayMsOrNull(
                keepConnected = true,
                optionEnabled = true,
                deliveredFrames = 100L,
            ),
        )
    }

    @Test
    fun `保持蓝牙连接关闭时退化为原延迟交接判定`() {
        assertEquals(
            0L,
            BtHandoffDelayPolicy.delayMsOrNull(
                keepConnected = false,
                optionEnabled = false,
                deliveredFrames = 0L,
            ),
        )
        assertEquals(
            BtHandoffDelayPolicy.DELAY_MS,
            BtHandoffDelayPolicy.delayMsOrNull(
                keepConnected = false,
                optionEnabled = true,
                deliveredFrames = 10L,
            ),
        )
        assertEquals(
            0L,
            BtHandoffDelayPolicy.delayMsOrNull(
                keepConnected = false,
                optionEnabled = true,
                deliveredFrames = 11L,
            ),
        )
    }

    @Test
    fun `保持蓝牙连接打开时只断媒体音频保留通话HFP`() {
        val mediaOnly = BtProfiles.profilesToDrop(keepConnected = true)
        assertEquals(listOf(BluetoothProfile.A2DP, BluetoothProfile.LE_AUDIO), mediaOnly)
        assertFalse(mediaOnly.contains(BluetoothProfile.HEADSET))

        val defaultSet = BtProfiles.profilesToDrop(keepConnected = false)
        assertEquals(
            listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP, BluetoothProfile.LE_AUDIO),
            defaultSet,
        )
    }
}
