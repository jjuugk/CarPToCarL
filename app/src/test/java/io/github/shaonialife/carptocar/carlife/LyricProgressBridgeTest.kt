package io.github.shaonialife.carptocar.carlife

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 8.9.1 的 `0x10036 mediaLyric` → 既有歌词管线的桥接回归。
 *
 * 判据全部来自 2026-12-02 的实车日志与 8.9.1 反编译；
 * 核心要求是「合成结果必须能被 [LyricLines] 认成歌词行并通过归属校验」，
 * 否则 SessionController 的歌词分阶段不会上位。
 */
class LyricProgressBridgeTest {
    private fun base(
        song: String = "leave it all behind",
        artist: String = "Rad Cat",
        album: String = "all i need *",
    ) = CarLifeMediaInfo("网易云音乐", song, artist, album, null, 196_000, 1, "song-1", 0)

    @Test
    fun `合成结果被识别为歌词行且归属校验通过`() {
        val real = base()
        val synthetic = LyricProgressBridge.synthesize(real, "It's not over, put me closer")!!
        assertEquals("It's not over, put me closer", synthetic.song)
        assertTrue(LyricLines.isLyricLine(synthetic, real))
        assertTrue(LyricLines.matchesSong(synthetic, real))
        assertEquals("Rad Cat", LyricLines.trueArtist(synthetic, real))
        assertEquals(196_000, synthetic.duration)
        assertEquals(real.albumArt, synthetic.albumArt)
    }

    @Test
    fun `歌名与专辑同名的曲目也成立`() {
        // 现场：ふらふら / album=ふらふら / artist=Saeran Foo
        val real = base(song = "ふらふら", artist = "Saeran Foo", album = "ふらふら")
        val synthetic = LyricProgressBridge.synthesize(real, "歌詞の一行")!!
        assertTrue(LyricLines.isLyricLine(synthetic, real))
        assertTrue(LyricLines.matchesSong(synthetic, real))
    }

    @Test
    fun `没有真实曲目基线时宁可不显示`() {
        assertNull(LyricProgressBridge.synthesize(null, "It's not over"))
    }

    @Test
    fun `空歌词不合成`() {
        assertNull(LyricProgressBridge.synthesize(base(), "   "))
        assertNull(LyricProgressBridge.synthesize(base(), null))
    }

    @Test
    fun `带空格的歌手拼接仍可被判据识别`() {
        // 8.9.1 实测 artists 里有 "/"，LyricLines 的归一化会处理空白+连字符。
        val real = base(song = "HYDRA", artist = "MYTH & ROID", album = "MYTH & ROID")
        val synthetic = LyricProgressBridge.synthesize(real, "歌词")!!
        assertTrue(LyricLines.isLyricLine(synthetic, real))
        assertTrue(LyricLines.matchesSong(synthetic, real))
    }
}
