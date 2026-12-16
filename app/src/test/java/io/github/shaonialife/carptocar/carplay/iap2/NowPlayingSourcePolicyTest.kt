package io.github.shaonialife.carptocar.carplay.iap2

import io.github.shaonialife.carptocar.carlife.CarLifeMediaInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0x5001 数据源仲裁：CarLife 歌词行 vs 系统媒体会话。
 *
 * 这里的每一条都对应一个**能看见的**车机现象：
 * - 三条门全过 → 标题逐行滚动（要的就是这个）；
 * - 新鲜期过了还抢 → 暂停后标题永远停在最后一句歌词；
 * - 不校验「同一首歌」→ 手机切到第三方播放器后，车机仍显示上一首的歌词；
 * - 无条件抢 → 荣耀音乐那种把歌词写进 MediaSession title 的播放器被顶掉，标题一秒来回跳。
 */
class NowPlayingSourcePolicyTest {
    private fun info(
        song: String,
        artist: String,
        album: String,
    ) = CarLifeMediaInfo(
        source = "carlife",
        song = song,
        artist = artist,
        album = album,
        albumArt = null,
        duration = 0,
        playlistNum = 0,
        songId = "",
        mode = 0,
    )

    private val base = info("总有春风为你而来 (女版)", "悠禾", "总有春风为你而来 (女版)")
    private val lyric = info("要相信所有缘分上天", "总有春风为你而来 (女版)-悠禾", "总有春风为你而来 (女版)")

    private fun decide(
        now: Long = 10_000L,
        at: Long = 9_500L,
        latest: CarLifeMediaInfo? = lyric,
        baseInfo: CarLifeMediaInfo? = base,
        title: String? = "总有春风为你而来 (女版)",
        artist: String? = "悠禾",
    ) = NowPlayingSourcePolicy.shouldShowCarLifeLyric(
        nowMillis = now,
        lastMediaInfoAtMillis = at,
        latest = latest,
        base = baseInfo,
        sessionTitle = title,
        sessionArtist = artist,
    )

    @Test
    fun `同一首歌且刚推过歌词——让歌词上位`() {
        assertTrue(decide())
    }

    @Test
    fun `不是歌词行时永远不抢`() {
        assertFalse(decide(latest = base))
    }

    @Test
    fun `新形状 歌名-画家 的歌词行也能上位`() {
        val newBase = info("你快乐 所以我快乐", "王菲", "情·菲·得意")
        val newLyric = info("词：林夕", "你快乐 所以我快乐-王菲", "情·菲·得意")
        assertTrue(
            decide(
                latest = newLyric,
                baseInfo = newBase,
                title = "你快乐 所以我快乐",
                artist = "王菲",
            ),
        )
    }

    @Test
    fun `HYDRA 现场——带空格的歌词行加带后缀的会话标题仍认同一首歌`() {
        val album = "TVアニメ「オーバーロードⅡ」エンディングテーマ「HYDRA」"
        val hydraBase = track("HYDRA", "MYTH & ROID", album, 290_000)
        val hydraLyric = track("破滅さえ 厭わないで", "HYDRA - MYTH & ROID", album, 290_000)
        assertTrue(
            decide(
                latest = hydraLyric,
                baseInfo = hydraBase,
                title = "HYDRA (TV动画《OVERLORD》第二季片尾曲:TVアニメ「オーバーロードII」EDテーマ)",
                artist = "MYTH & ROID",
            ),
        )
    }

    @Test
    fun `歌名只是同一前缀但没有词边界时不认——防止不同歌被当同一首`() {
        val album = "专辑"
        val baseTrack = track("HYDRA", "MYTH & ROID", album, 290_000)
        val line = track("某句歌词", "HYDRA - MYTH & ROID", album, 290_000)
        assertFalse(decide(latest = line, baseInfo = baseTrack, title = "HYDRAX", artist = "MYTH & ROID"))
    }

    @Test
    fun `超出新鲜期就让位回歌名——暂停后标题不许停在最后一句`() {
        assertFalse(decide(now = 9_500L + NowPlayingSourcePolicy.LYRIC_WINDOW_MILLIS + 1))
    }

    @Test
    fun `刚好卡在窗口边界仍算新鲜`() {
        assertTrue(decide(now = 9_500L + NowPlayingSourcePolicy.LYRIC_WINDOW_MILLIS))
    }

    @Test
    fun `从没收到过媒体信息时不抢`() {
        assertFalse(decide(at = 0L))
    }

    @Test
    fun `时间戳倒挂当作过期——宁可显示歌名也不要显示错的歌词`() {
        assertFalse(decide(now = 9_000L, at = 9_500L))
    }

    @Test
    fun `手机已切到别的歌——CarLife 旧歌词不许顶上来`() {
        assertFalse(decide(title = "侧脸", artist = "于果"))
    }

    @Test
    fun `歌名相同但画家不同也不抢——同名翻唱是真实场景`() {
        assertFalse(decide(artist = "某翻唱歌手"))
    }

    @Test
    fun `没有真实歌名基线时不抢——无法证明是同一首歌`() {
        assertFalse(decide(baseInfo = null))
    }

    @Test
    fun `媒体会话没有标题时放行——那条路本来就落到 CarLife 分支`() {
        assertTrue(decide(title = null))
    }

    @Test
    fun `媒体会话没有画家时不因画家缺失而否决`() {
        assertTrue(decide(artist = null))
    }

    // ---- 联唱（歌手A/歌手B）歌词（2026-11-27）----

    private fun track(
        song: String,
        artist: String,
        album: String,
        duration: Int,
    ) = CarLifeMediaInfo(
        source = "carlife",
        song = song,
        artist = artist,
        album = album,
        albumArt = null,
        duration = duration,
        playlistNum = 0,
        songId = "",
        mode = 0,
    )

    private val duetBase = track("你快乐 所以我快乐", "王菲", "情·菲·得意", 240_000)
    private val duetLyric = track("词：林夕", "你快乐 所以我快乐-王菲", "情·菲·得意", 240_000)

    private fun duetLyricOf(
        sessionTitle: String? = duetBase.song,
        sessionArtist: String? = "王菲/张亚东",
        sessionDurationMs: Long = 240_000L,
        now: Long = 10_000L,
        at: Long = 9_500L,
        latest: CarLifeMediaInfo = duetLyric,
        baseInfo: CarLifeMediaInfo? = duetBase,
    ) = NowPlayingSourcePolicy.lyricForMultipleArtists(
        nowMillis = now,
        lastMediaInfoAtMillis = at,
        latest = latest,
        base = baseInfo,
        sessionTitle = sessionTitle,
        sessionArtist = sessionArtist,
        sessionDurationMs = sessionDurationMs,
    )

    @Test
    fun `联唱时 CarLife 只报首位歌手也能取到歌词`() {
        assertEquals("词：林夕", duetLyricOf())
    }

    @Test
    fun `不是联唱就不走这条路——普通歌曲仍由三条门决定`() {
        assertNull(duetLyricOf(sessionArtist = "王菲"))
    }

    @Test
    fun `联唱首位与 CarLife 歌手不一致时否决`() {
        assertNull(duetLyricOf(sessionArtist = "李宗盛/王菲"))
    }

    @Test
    fun `时长差超过一秒当成另一版`() {
        assertNull(duetLyricOf(sessionDurationMs = 245_000L))
    }

    @Test
    fun `歌名带 Live 后缀仍认同一首——前缀匹配`() {
        assertEquals("词：林夕", duetLyricOf(sessionTitle = "你快乐 所以我快乐 (Live)"))
    }

    @Test
    fun `新鲜期过了就不给歌词——切到第三方播放器后不能挂着旧歌词`() {
        assertNull(duetLyricOf(now = 20_000L, at = 9_500L))
    }

    @Test
    fun `没有真实歌名基线时不给歌词`() {
        assertNull(duetLyricOf(baseInfo = null))
    }
}
