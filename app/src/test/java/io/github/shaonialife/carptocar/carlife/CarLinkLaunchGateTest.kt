package io.github.shaonialife.carptocar.carlife

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动拉起闸门回归。
 *
 * 用户明确：拉起是画面源，默认开。两类入口纪律不同：
 * - 画面源入口（CarWith/Car+）：开关开即可拉，首次也拉；
 * - 系统管理页（荣耀/三星/vivo）：仅近2分钟投屏过的重连拉，首次不弹。
 */
class CarLinkLaunchGateTest {

    private fun gate() = CarLinkLaunchGate() // 默认 enabled=true

    @Test
    fun 默认开启() {
        assertTrue(gate().enabled)
    }

    @Test
    fun 画面源入口首次也自动拉起() {
        val gate = gate()
        assertTrue(gate.shouldAutoLaunch(1_000L, launchable = true, isSystemManagerPage = false))
    }

    @Test
    fun 系统管理页首次使用不自动拉起() {
        val gate = gate()
        assertFalse(gate.shouldAutoLaunch(10_000L, launchable = true, isSystemManagerPage = true))
    }

    @Test
    fun 系统管理页近两分钟投屏过的重连才拉起() {
        val gate = gate()
        gate.noteProjection(1_000L)
        assertTrue(gate.shouldAutoLaunch(31_000L, launchable = true, isSystemManagerPage = true))
        assertFalse(gate.shouldAutoLaunch(122_000L, launchable = true, isSystemManagerPage = true))
    }

    @Test
    fun 没有可拉起方式时不拉起() {
        val gate = gate()
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = false, isSystemManagerPage = false))
    }

    @Test
    fun 画面源已被劫持时系统页不再拉起() {
        val gate = gate()
        gate.noteProjection(1_000L)
        assertFalse(gate.shouldAutoLaunch(31_000L, launchable = true, isSystemManagerPage = true, sourceLive = true))
        // 链路掉回未接管状态后，同一轮仍可拉起
        assertTrue(gate.shouldAutoLaunch(31_000L, launchable = true, isSystemManagerPage = true, sourceLive = false))
    }

    @Test
    fun 画面源已被劫持时画面源入口也不拉起() {
        val gate = gate()
        assertFalse(gate.shouldAutoLaunch(1_000L, launchable = true, isSystemManagerPage = false, sourceLive = true))
        assertTrue(gate.shouldAutoLaunch(1_000L, launchable = true, isSystemManagerPage = false, sourceLive = false))
    }

    @Test
    fun 开关关闭时两类都不拉起() {
        val gate = gate().apply { enabled = false }
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = true, isSystemManagerPage = false))
        gate.noteProjection(1_000L)
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = true, isSystemManagerPage = true))
    }

    @Test
    fun 每轮只拉起一次领取后不再触发() {
        val gate = gate()
        assertTrue(gate.shouldAutoLaunch(2_000L, launchable = true, isSystemManagerPage = false))
        assertTrue(gate.claim())
        assertFalse(gate.shouldAutoLaunch(3_000L, launchable = true, isSystemManagerPage = false))
        assertFalse(gate.claim())
        gate.beginRound(4_000L)
        assertTrue(gate.shouldAutoLaunch(5_000L, launchable = true, isSystemManagerPage = false))
    }

    @Test
    fun 断开后重连可再拉一次() {
        val gate = gate()
        gate.claim()
        assertFalse(gate.shouldAutoLaunch(2_000L, launchable = true, isSystemManagerPage = false))
        gate.onDisconnected()
        assertTrue(gate.shouldAutoLaunch(3_000L, launchable = true, isSystemManagerPage = false))
    }
}
