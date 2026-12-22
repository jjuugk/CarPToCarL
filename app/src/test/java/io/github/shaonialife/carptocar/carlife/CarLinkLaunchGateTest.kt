package io.github.shaonialife.carptocar.carlife

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动拉起闸门回归。
 *
 * 唯一判据（2026-12-22 用户定）：开始连接时有没有画面源——没有就拉，有就不拉。
 * 不再区分系统页/画面源入口，也不看「近 2 分钟投过屏」。
 */
class CarLinkLaunchGateTest {

    private fun gate() = CarLinkLaunchGate() // 默认 enabled=true

    @Test
    fun 默认开启() {
        assertTrue(gate().enabled)
    }

    @Test
    fun 没有画面源时首次也拉起() {
        // 用户明确：不拉就永远没画面；首次、超时都一样拉
        val gate = gate()
        assertTrue(gate.shouldAutoLaunch(1_000L, launchable = true))
        assertTrue(gate.shouldAutoLaunch(999_999L, launchable = true))
    }

    @Test
    fun 有画面源时不拉起() {
        val gate = gate()
        assertFalse(gate.shouldAutoLaunch(1_000L, launchable = true, sourceLive = true))
        // 链路掉回未接管状态后，同一轮仍可拉起
        assertTrue(gate.shouldAutoLaunch(1_000L, launchable = true, sourceLive = false))
    }

    @Test
    fun 没有可拉起方式时不拉起() {
        val gate = gate()
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = false))
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = false, sourceLive = true))
    }

    @Test
    fun 开关关闭时一律不拉起() {
        val gate = gate().apply { enabled = false }
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = true))
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = true, sourceLive = true))
    }

    @Test
    fun 每轮只拉起一次领取后不再触发() {
        val gate = gate()
        assertTrue(gate.shouldAutoLaunch(2_000L, launchable = true))
        assertTrue(gate.claim())
        assertFalse(gate.shouldAutoLaunch(3_000L, launchable = true))
        assertFalse(gate.claim())
        gate.beginRound(4_000L)
        assertTrue(gate.shouldAutoLaunch(5_000L, launchable = true))
    }

    @Test
    fun 断开后重连可再拉一次() {
        val gate = gate()
        gate.claim()
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = true))
        gate.onDisconnected()
        assertTrue(gate.shouldAutoLaunch(3_000L, launchable = true))
    }

    @Test
    fun 画面源接管占住本轮机会后不再拉() {
        val gate = gate()
        gate.noteProjection()
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = true, sourceLive = false))
        gate.onDisconnected()
        assertTrue(gate.shouldAutoLaunch(3_000L, launchable = true, sourceLive = false))
    }
}
