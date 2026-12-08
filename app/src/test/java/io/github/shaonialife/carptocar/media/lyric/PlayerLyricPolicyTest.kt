package io.github.shaonialife.carptocar.media.lyric

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 目标播放器白名单、歌词标志位、正文噪词过滤。 */
class PlayerLyricPolicyTest {
    @Test
    fun supportsTargetPlayers() {
        assertTrue(PlayerLyricPolicy.supports("com.tencent.qqmusic"))
        assertTrue(PlayerLyricPolicy.supports("com.netease.cloudmusic"))
        assertTrue(PlayerLyricPolicy.supports("com.kugou.android"))
        assertTrue(PlayerLyricPolicy.supports("cn.kuwo.player"))
        assertTrue(PlayerLyricPolicy.supports("com.luna.music"))
        assertFalse(PlayerLyricPolicy.supports("com.tencent.qqmusic.unknown"))
        assertFalse(PlayerLyricPolicy.supports("com.other.player"))
    }

    /** 普通 ticker 和白名单外通知不作歌词，目标播放器需明确标志。 */
    @Test
    fun tickerRequiresKnownPlayerAndExplicitFlag() {
        for (
        player in
        listOf(
            "com.tencent.qqmusic",
            "com.netease.cloudmusic",
            "com.kugou.android",
            "cn.kuwo.player",
        )
        ) {
            assertFalse(PlayerLyricPolicy.isLyricTicker(player, 2))
            assertTrue(PlayerLyricPolicy.isLyricTicker(player, 0x01000000))
            assertTrue(PlayerLyricPolicy.isLyricTicker(player, 0x02000000))
        }
        assertFalse(PlayerLyricPolicy.isLyricTicker("com.other.player", 0x01000000))
    }

    @Test
    fun lyricBodyRejectsMetadataText() {
        assertTrue(
            PlayerLyricPolicy.isLyricBody(
                "com.netease.cloudmusic",
                "雨下整夜我的爱溢出就像雨水",
                "七里香",
                "七里香",
                "周杰伦",
            ),
        )
        // 正文与通知标题/曲名/歌手同形时不算歌词。
        assertFalse(
            PlayerLyricPolicy.isLyricBody("com.kugou.android", "七里香", "七里香", "七里香", "周杰伦"),
        )
        assertFalse(
            PlayerLyricPolicy.isLyricBody("com.kugou.android", "周杰伦", "七里香", "七里香", "周杰伦"),
        )
        // 「歌手 - 歌名」式组合简介不是逐行歌词。
        assertFalse(
            PlayerLyricPolicy.isLyricBody("cn.kuwo.player", "周杰伦 - 七里香", "七里香", "七里香", "周杰伦"),
        )
        // 非白名单与非法载荷不进入。
        assertFalse(
            PlayerLyricPolicy.isLyricBody("com.other.player", "雨下整夜", null, "七里香", "周杰伦"),
        )
        assertFalse(
            PlayerLyricPolicy.isLyricBody("cn.kuwo.player", "https://example.com", null, "七里香", "周杰伦"),
        )
        // 播放器 UI 状态文案不是歌词。
        assertFalse(
            PlayerLyricPolicy.isLyricBody("com.kugou.android", "正在播放", null, "七里香", "周杰伦"),
        )
        assertFalse(
            PlayerLyricPolicy.isLyricBody("com.kugou.android", "暂无歌词", null, "七里香", "周杰伦"),
        )
        // 大小写与空白差异不影响 UI 噪词判定。
        assertFalse(
            PlayerLyricPolicy.isLyricBody("com.kugou.android", "  正在播放  ", null, "七里香", "周杰伦"),
        )
    }

    /** 空白、网址、未知载荷与超大实时句不能进入展示层。 */
    @Test
    fun invalidNativePayloadsAreRejected() {
        assertFalse(PlayerLyricPolicy.validText(" ", true))
        assertFalse(PlayerLyricPolicy.validText("https://example.com/lyric", false))
        assertFalse(PlayerLyricPolicy.validText("{未知载荷}", false))
        assertFalse(PlayerLyricPolicy.validText("词".repeat(2_000), true))
        assertTrue(PlayerLyricPolicy.validText("[00:01]原生歌词", false))
    }

    /** 字段名末段命中才算歌词字段。 */
    @Test
    fun lyricKeysMatchByLastSegment() {
        assertTrue(PlayerLyricNotification.isLyricsKey("lyric"))
        assertTrue(PlayerLyricNotification.isLyricsKey("com.kugou.android.lyric"))
        assertTrue(PlayerLyricNotification.isLyricsKey("android.lyrics"))
        assertTrue(PlayerLyricNotification.isLyricsKey("syncedLyrics"))
        assertTrue(PlayerLyricNotification.isLyricsKey("synced_lyrics"))
        assertFalse(PlayerLyricNotification.isLyricsKey("android.title"))
        assertFalse(PlayerLyricNotification.isLyricsKey("android.text"))
    }
}
