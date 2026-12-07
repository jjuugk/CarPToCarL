package net.prototux.aare.aap.host

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** PcmResampler 纯 JVM 单测：验证长度换算、声道降混/复制、幅度保真。 */
class PcmResamplerTest {
    private fun pcm(vararg samples: Int): ByteArray {
        val out = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, v ->
            out[i * 2] = (v and 0xff).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }

    private fun samples(b: ByteArray): IntArray =
        IntArray(b.size / 2) { (b[it * 2].toInt() and 0xff) or ((b[it * 2 + 1].toInt() and 0xff) shl 8) }

    @Test
    fun `identical format returns same instance`() {
        val src = pcm(100, 200, 300, 400)
        assertSame(src, PcmResampler.convert(src, 48_000, 2, 48_000, 2))
    }

    @Test
    fun `downsample 48k to 16k keeps one third of frames`() {
        // 48 个单声道帧（恒定 1000）→ 16k 应得 16 帧。
        val src = ByteArray(48 * 2).also {
            for (i in 0 until 48) {
                it[i * 2] = (1000 and 0xff).toByte()
                it[i * 2 + 1] = ((1000 shr 8) and 0xff).toByte()
            }
        }
        val out = PcmResampler.convert(src, 48_000, 1, 16_000, 1)
        assertEquals(16 * 2, out.size)
        assertArrayEquals(IntArray(16) { 1000 }, samples(out))
    }

    @Test
    fun `stereo to mono averages left and right`() {
        // 两帧立体声：(L=1000,R=3000) (L=2000,R=4000) → 单声道平均 2000 / 3000。
        val src = pcm(1000, 3000, 2000, 4000)
        val out = PcmResampler.convert(src, 48_000, 2, 48_000, 1)
        assertArrayEquals(intArrayOf(2000, 3000), samples(out))
    }

    @Test
    fun `mono to stereo duplicates channel`() {
        val src = pcm(1000, 2000)
        val out = PcmResampler.convert(src, 48_000, 1, 48_000, 2)
        assertArrayEquals(intArrayOf(1000, 1000, 2000, 2000), samples(out))
    }

    @Test
    fun `linear interpolation between frames`() {
        // 2 帧单声道 0 / 1000，48k→96k 得 4 帧：0 / 500 / 1000 / 1000（末帧 clamp）。
        val src = pcm(0, 1000)
        val out = PcmResampler.convert(src, 48_000, 1, 96_000, 1)
        assertEquals(4 * 2, out.size)
        assertArrayEquals(intArrayOf(0, 500, 1000, 1000), samples(out))
    }

    @Test
    fun `invalid args pass through unchanged`() {
        val src = pcm(1, 2)
        assertSame(src, PcmResampler.convert(src, 0, 1, 48_000, 1))
        assertSame(src, PcmResampler.convert(src, 48_000, 1, 48_000, 0))
    }
}
