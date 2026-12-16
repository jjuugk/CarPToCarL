package io.github.shaonialife.carptocar

import io.github.shaonialife.carptocar.carplay.iap2.CarPlayNowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.Iap2NowPlaying
import io.github.shaonialife.carptocar.carplay.nowPlayingDedupeKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 逐行歌词 0x5001 推送的去重键回归（宝马 G38 2026-12-02 实车「信息打死车机」）。
 *
 * iAP2 没有歌词字段，歌词靠顶替 title 出场，于是 np.title 每行都在变。
 * 若去重键取 np.title，则每行歌词都被当成「换歌」，pushNowPlayingAll 走
 * WiFi + 两条蓝牙的全量三链路；实车日志一秒 3 帧全量 0x5001，把车机信息打死。
 * 正确做法：有已校验歌词行时，键取 lyricTrack 的真实歌名/歌手（不随歌词滚动），
 * 让逐行歌词命中「歌名没变、仅歌词推进」的 lyricOnly 单 WiFi 轻量分支。
 * 依据：上游《无线 CarPlay 专辑封面全链路设计规范》3.4 节四种 0x5001 形态。
 */
class NowPlayingDedupeKeyTest {
    private fun base(title: String?, artist: String?) =
        CarPlayNowPlaying(
            title = title,
            artist = artist,
            album = "all i need *",
            durationMs = 196_000,
            status = Iap2NowPlaying.STATUS_PLAYING,
            elapsedMs = 12_000,
            appName = "网易云音乐",
        )

    @Test
    fun `有歌词行时键取真实歌名不随歌词滚动`() {
        val realSong = "leave it all behind"
        val realArtist = "Rad Cat"
        val lines = listOf(
            "Fadin' slowly, just our bodies",
            "Would you leave it all behind?",
            "'Cause I can't keep goin' like this",
        )
        val keys = lines.map { line ->
            nowPlayingDedupeKey(
                base(title = line, artist = realArtist).copy(
                    lyricTrack = CarPlayNowPlaying.LyricTrack(realSong, realArtist, line),
                ),
            )
        }
        // 三行歌词顶替 title，但身份键必须恒定 → 命中 lyricOnly 轻量分支
        assertEquals(1, keys.toSet().size)
        assertEquals("$realSong|$realArtist", keys.first())
    }

    @Test
    fun `换歌后键变化走全量推送`() {
        val first = base(title = "A", artist = "X").copy(
            lyricTrack = CarPlayNowPlaying.LyricTrack("A", "X", "歌词一"),
        )
        val second = base(title = "B", artist = "Y").copy(
            lyricTrack = CarPlayNowPlaying.LyricTrack("B", "Y", "歌词二"),
        )
        assertNotEquals(nowPlayingDedupeKey(first), nowPlayingDedupeKey(second))
    }

    @Test
    fun `没有歌词行时保持老键 title 竖线 artist`() {
        val np = base(title = "leave it all behind", artist = "Rad Cat")
        assertEquals("leave it all behind|Rad Cat", nowPlayingDedupeKey(np))
    }

    @Test
    fun `导航覆盖层虽带 title 变化也不该被当歌词身份`() {
        // 导航覆盖层不带 lyricTrack（buildNowPlaying 里 navigationOverlay 不挂歌词），
        // 键仍走 title|artist，逐字节等于老路径。
        val np = base(title = "前方 200 米右转", artist = "高德地图").copy(navigationOverlay = true)
        assertEquals("前方 200 米右转|高德地图", nowPlayingDedupeKey(np))
    }
}
