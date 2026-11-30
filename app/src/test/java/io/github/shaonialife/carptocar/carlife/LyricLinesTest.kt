package io.github.shaonialife.carptocar.carlife

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CarLife 歌词行的识别（`artist == "<album>-<artist>"`）。
 *
 * 这条判据直接决定「车机标题栏滚谁」：漏判 = 歌词当歌名（画家栏出现拼接串），
 * 误判 = 正常歌名被当歌词丢掉（换歌时标题停在上一行）。两边都要钉死。
 */
class LyricLinesTest {
    private fun info(
        song: String = "",
        artist: String = "",
        album: String = "",
        duration: Int = 0,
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

    @Test
    fun `真实歌曲不是歌词行`() {
        val song = info(song = "总有春风为你而来 (女版)", artist = "悠禾", album = "总有春风为你而来 (女版)")
        assertFalse(LyricLines.isLyricLine(song))
    }

    @Test
    fun `画家写成 专辑-画家 就是歌词行`() {
        val lyric = info(song = "要相信所有缘分上天", artist = "总有春风为你而来 (女版)-悠禾", album = "总有春风为你而来 (女版)")
        assertTrue(LyricLines.isLyricLine(lyric))
    }

    @Test
    fun `专辑或画家为空时不算歌词——空基线比误判安全`() {
        assertFalse(LyricLines.isLyricLine(info(song = "某句歌词", artist = "-悠禾", album = "")))
        assertFalse(LyricLines.isLyricLine(info(song = "某句歌词", artist = "", album = "专辑")))
    }

    @Test
    fun `画家只是以艺术家名字开头不算——前缀必须是 专辑- 整体`() {
        // "总有春风为你而来" 是专辑名的前缀但不等于 "专辑-"，不能命中。
        val song = info(song = "总有春风为你而来", artist = "总有春风为你而来不是专辑", album = "总有春风为你而来")
        assertFalse(LyricLines.isLyricLine(song))
    }

    @Test
    fun `歌词行本身是空串也照样认——纯音乐段落的歌词行没有文字`() {
        val lyric = info(song = "", artist = "专辑-悠禾", album = "专辑")
        assertTrue(LyricLines.isLyricLine(lyric))
    }

    @Test
    fun `trueArtist 去掉 专辑- 前缀`() {
        val lyric = info(song = "早有安排", artist = "总有春风为你而来 (女版)-悠禾", album = "总有春风为你而来 (女版)")
        assertEquals("悠禾", LyricLines.trueArtist(lyric))
    }

    @Test
    fun `trueArtist 对真实歌曲原样返回`() {
        val song = info(song = "侧脸", artist = "于果", album = "侧脸")
        assertEquals("于果", LyricLines.trueArtist(song))
    }

    @Test
    fun `新形状 歌名-画家 也是歌词行`() {
        val base = info(song = "你快乐 所以我快乐", artist = "王菲", album = "情·菲·得意")
        val lyric = info(song = "词：林夕", artist = "你快乐 所以我快乐-王菲", album = "情·菲·得意")
        assertTrue(LyricLines.isLyricLine(lyric, base))
    }

    @Test
    fun `新形状没有基线时不认——避免误伤正常歌曲`() {
        val lyric = info(song = "词：林夕", artist = "你快乐 所以我快乐-王菲", album = "情·菲·得意")
        assertFalse(LyricLines.isLyricLine(lyric))
    }

    @Test
    fun `连字符两侧有空格也认——HYDRA 现场形状`() {
        val base = info(song = "HYDRA", artist = "MYTH & ROID", album = "TVアニメ「オーバーロードⅡ」ED", duration = 290_000)
        val lyric =
            info(
                song = "破滅さえ 厭わないで",
                artist = "HYDRA - MYTH & ROID",
                album = "TVアニメ「オーバーロードⅡ」ED",
                duration = 290_000,
            )
        assertTrue(LyricLines.isLyricLine(lyric, base))
        assertTrue(LyricLines.matchesSong(lyric, base))
        assertEquals("MYTH & ROID", LyricLines.trueArtist(lyric, base))
    }

    @Test
    fun `空格只放宽连接词——不是歌名-歌手结构仍不认`() {
        val base = info(song = "HYDRA", artist = "MYTH & ROID", album = "专辑", duration = 290_000)
        assertFalse(
            LyricLines.isLyricLine(
                info(song = "某句歌词", artist = "别的歌 - MYTH & ROID", album = "专辑"),
                base,
            ),
        )
    }

    @Test
    fun `新形状专辑或画家对不上时不认`() {
        val base = info(song = "你快乐 所以我快乐", artist = "王菲", album = "情·菲·得意")
        assertFalse(
            LyricLines.isLyricLine(
                info(song = "词：林夕", artist = "你快乐 所以我快乐-王菲", album = "别的专辑"),
                base,
            ),
        )
        assertFalse(
            LyricLines.isLyricLine(
                info(song = "词：林夕", artist = "你快乐 所以我快乐-周杰伦", album = "情·菲·得意"),
                base,
            ),
        )
    }

    @Test
    fun `trueArtist 去掉 歌名- 前缀`() {
        val base = info(song = "你快乐 所以我快乐", artist = "王菲", album = "情·菲·得意")
        val lyric = info(song = "词：林夕", artist = "你快乐 所以我快乐-王菲", album = "情·菲·得意")
        assertEquals("王菲", LyricLines.trueArtist(lyric, base))
    }

    // ---- 归属校验（2026-11-27）----

    @Test
    fun `matchesSong 新形状 歌名-歌手 同专辑放行`() {
        val base = info(song = "你快乐 所以我快乐", artist = "王菲", album = "情·菲·得意")
        val lyric = info(song = "词：林夕", artist = "你快乐 所以我快乐-王菲", album = "情·菲·得意")
        assertTrue(LyricLines.matchesSong(lyric, base))
    }

    @Test
    fun `matchesSong 老形状 专辑-歌手 且时长一致放行`() {
        val base = info(song = "总有春风为你而来", artist = "悠禾", album = "总有春风为你而来", duration = 240_000)
        val lyric = info(song = "要相信所有缘分", artist = "总有春风为你而来-悠禾", album = "总有春风为你而来", duration = 240_000)
        assertTrue(LyricLines.matchesSong(lyric, base))
    }

    @Test
    fun `matchesSong 专辑不同一律否决`() {
        val base = info(song = "你快乐 所以我快乐", artist = "王菲", album = "情·菲·得意")
        val lyric = info(song = "词：林夕", artist = "你快乐 所以我快乐-王菲", album = "另一张专辑")
        assertFalse(LyricLines.matchesSong(lyric, base))
    }

    @Test
    fun `matchesSong 老形状时长冲突时否决——同名不同版本`() {
        val base = info(song = "总有春风为你而来", artist = "悠禾", album = "总有春风为你而来", duration = 240_000)
        val lyric = info(song = "要相信所有缘分", artist = "总有春风为你而来-悠禾", album = "总有春风为你而来", duration = 205_000)
        assertFalse(LyricLines.matchesSong(lyric, base))
    }

    @Test
    fun `matchesSong 真实曲目没有歌名时否决`() {
        val base = info(song = "", artist = "悠禾", album = "总有春风为你而来")
        val lyric = info(song = "要相信所有缘分", artist = "总有春风为你而来-悠禾", album = "总有春风为你而来")
        assertFalse(LyricLines.matchesSong(lyric, base))
    }
}
