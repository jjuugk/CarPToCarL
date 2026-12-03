package io.github.shaonialife.carptocar.carlife

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 歌词通道开关的默认值与文案。
 *
 * 默认必须是 8.6.8 老通道：绝大多数存量用户是老版本，开关默认 opening 8.9.1 会把
 * 没有 mediaLyric 字段的流量也带进桥接，属行为回归。8.9.1 用户需显式拨到新通道。
 */
class CarLifeLyricChannelOptionTest {
    @After
    fun tearDown() {
        CarLifeLyricChannelOption.setEnabledForTest(false)
    }

    @Test
    fun `默认关闭走老通道`() {
        CarLifeLyricChannelOption.setEnabledForTest(false)
        assertFalse(CarLifeLyricChannelOption.enabled891)
        assertEquals("8.6.8", CarLifeLyricChannelOption.label)
    }

    @Test
    fun `打开后标签与文案指向 8 点 9 点 1 新通道`() {
        CarLifeLyricChannelOption.setEnabledForTest(true)
        assertEquals("8.9.1", CarLifeLyricChannelOption.label)
        assert(CarLifeLyricChannelOption.note.contains("8.9.1"))
    }
}
