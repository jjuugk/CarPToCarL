package io.github.shaonialife.carptocar.media.lyric

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 歌词与当前曲目/会话的绑定、时间顺序、过期与撤销。 */
class PlayerLyricStateTest {
    private val track = PlayerLyricIdentity("com.tencent.qqmusic", "甲", "歌曲甲", "歌手", "专辑")

    /** 实时句保留原文，不生成时间轴；错误来源和歌名不能覆盖当前内容。 */
    @Test
    fun acceptsOnlyCurrentPlayerAndMatchingTitle() {
        val state = PlayerLyricState()
        state.select(track, 1_000)
        assertFalse(state.accept("cn.kuwo.player", "1", 1_100, 100, "错误来源", true))
        assertFalse(state.accept(track.packageName, "1", 1_100, 100, "错误歌曲", false, "歌曲乙"))
        assertTrue(state.accept(track.packageName, "1", 1_100, 100, "当前原句", true))
        assertEquals("当前原句", state.current(101, true)?.text)
        assertTrue(state.current(101, true)?.live == true)
    }

    /** 切歌与元数据补齐均清除旧内容。 */
    @Test
    fun trackChangesClearOldLines() {
        val state = PlayerLyricState()
        state.select(track, 1_000)
        state.accept(track.packageName, "1", 1_100, 100, "旧句", true)
        // mediaId 变了 = 换曲
        state.select(track.copy(mediaId = "乙", title = "歌曲乙"), 2_000)
        assertNull(state.current(200, true))
        // 旧通知的迟到回调不能写回新曲
        assertFalse(state.accept(track.packageName, "1", 1_999, 200, "旧回调", true))
        state.accept(track.packageName, "1", 2_100, 300, "新句", true)
        // 专辑后到补齐：identity 变了，已收歌词作废（宁可从零开始，也不挂错歌）
        state.select(track.copy(mediaId = "乙", title = "歌曲乙", album = "补齐专辑"), 3_200)
        assertNull(state.current(400, true))
        state.clear()
        assertFalse(state.accept(track.packageName, "1", 4_000, 500, "退役回调", true))
    }

    /** 通知略早于元数据时，只有歌名明确一致的近期全文允许补入。 */
    @Test
    fun oneShotFullLyricsCanArriveJustBeforeMetadata() {
        val state = PlayerLyricState()
        state.select(track, 5_000)
        assertFalse(state.accept(track.packageName, "1", 4_900, 100, "实时句", true))
        assertFalse(state.accept(track.packageName, "1", 2_999, 100, "旧全文", false, track.title))
        assertTrue(state.accept(track.packageName, "1", 4_900, 100, "[00:01]歌词", false, track.title))
        val result = requireNotNull(state.current(50_000, true))
        assertFalse(result.live)
        assertEquals("[00:01]歌词", result.text)
    }

    /** 重用通知编号时，旧更新及旧移除都不得清掉新内容。 */
    @Test
    fun notificationOrderingAndRemovalAreBounded() {
        val state = PlayerLyricState()
        state.select(track, 1_000)
        state.accept(track.packageName, "1", 1_100, 100, "第一句", true)
        state.accept(track.packageName, "1", 1_200, 200, "第二句", true)
        assertFalse(state.accept(track.packageName, "1", 1_150, 250, "迟到第一句", true))
        assertFalse(state.remove("1", 1_100))
        assertFalse(state.remove("其他通知", 1_300))
        assertEquals("第二句", state.current(300, true)?.text)
        assertTrue(state.remove("1", 1_200))
        assertNull(state.current(400, true))
    }

    /** 暂停保留当前句，恢复后长期无更新则清除。 */
    @Test
    fun staleLiveLinesExpireWithoutAffectingFullLyrics() {
        val state = PlayerLyricState()
        state.select(track, 1_000)
        state.accept(track.packageName, "1", 1_100, 100, "实时句", true)
        assertEquals("实时句", state.current(30_000, false)?.text)
        assertNull(state.current(30_000, true))
        state.accept(track.packageName, "1", 1_200, 200, "完整歌词", false)
        assertEquals("完整歌词", state.current(90_000, true)?.text)
    }

    /** 实时通知与全文通知并存时保留时间轴，独立撤销各自来源。 */
    @Test
    fun liveUpdatesDoNotReplaceTheFullDocument() {
        val state = PlayerLyricState()
        state.select(track, 1_000)
        state.accept(track.packageName, "全文通知", 1_100, 100, "[00:01]完整时间轴", false)
        state.accept(track.packageName, "实时通知", 1_200, 200, "当前句", true)
        assertEquals("[00:01]完整时间轴", state.fullText?.text)
        assertEquals("当前句", state.current(300, true)?.text)
        state.remove("实时通知", 1_200)
        assertEquals("[00:01]完整时间轴", state.current(400, true)?.text)
        assertFalse(state.accept(track.packageName, "实时通知", 1_100, 500, "迟到旧句", true))
        state.remove("全文通知", 1_100)
        assertNull(state.fullText)
    }

    /** 没有曲目身份时一律拒收（服务刚连上、元数据还没到的窗口）。 */
    @Test
    fun rejectsEverythingWithoutIdentity() {
        val state = PlayerLyricState()
        assertFalse(state.accept("com.tencent.qqmusic", "1", 1_000, 100, "无主歌词", true))
        assertNull(state.current(200, true))
    }
}
