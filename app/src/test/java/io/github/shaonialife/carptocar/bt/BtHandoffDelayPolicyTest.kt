package io.github.shaonialife.carptocar.bt

import org.junit.Assert.assertEquals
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
}
