package io.github.shaonialife.carptocar.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AaAnnexBTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    private val config = hex("00 00 00 01 67 42 80 28 da 01 64 14 f9 e9 00 00 01 68 ce 3c 80")
    private val idr = hex("00 00 01 65 b8 00")
    private val p = hex("00 00 00 01 41 e0 00")

    @Test
    fun `AUD and SEI before IDR with mixed prefixes are scanned completely`() {
        val frame = hex("00 00 01 09 f0 00 00 00 01 06 80") + config + idr
        assertEquals(listOf(9, 6, 7, 8, 5), AaAnnexB.nals(frame).map { it.type })
        assertEquals(listOf(9, 6, 7, 8, 5), AaAnnexB.nals(AaAnnexB.normalize(frame)).map { it.type })
    }

    @Test
    fun `SPS only is not a key frame and old size never opens gate`() {
        val gate = AaVideoGate(1920, 1080)
        assertFalse(gate.accept(config + idr))
        assertEquals("source-size-mismatch", gate.reason)
        val valid = AaVideoGate(1412, 654)
        assertFalse(valid.accept(config))
        assertEquals("parameters-only", valid.reason)
        assertFalse(valid.accept(p))
        assertTrue(valid.accept(idr))
        assertTrue(valid.accept(p))
    }

    @Test
    fun `changed parameter generation requires new IDR`() {
        val gate = AaVideoGate(1412, 654)
        assertTrue(gate.accept(config + idr))
        val updated = config.copyOf().also { it[6] = 0 }
        assertFalse(gate.accept(updated + p))
        assertEquals("waiting-idr", gate.reason)
        assertTrue(gate.accept(idr))
        gate.requestIdr()
        assertFalse(gate.accept(p))
        assertTrue(gate.accept(idr))
    }

    @Test
    fun `profile and crop are read from actual SPS`() {
        val c = AaAnnexB.config(config)!!
        assertEquals(66, c.profile)
        assertEquals(40, c.level)
        assertEquals(1424, c.dimensions!!.codedWidth)
        assertEquals(1412, c.dimensions!!.visibleWidth)
        assertEquals(654, c.dimensions!!.visibleHeight)
    }

    @Test
    fun `B slices are detected after first macroblock index`() {
        assertTrue(AaAnnexB.hasBSlice(AaAnnexB.nals(hex("00 00 01 41 a0"))))
        assertFalse(AaAnnexB.hasBSlice(AaAnnexB.nals(p)))
        assertFalse(AaAnnexB.hasBSlice(AaAnnexB.nals(config)))
    }

    @Test
    fun `transcode source gate accepts different size while output remains strict`() {
        assertTrue(AaVideoGate(null, null).accept(config + idr))
        assertFalse(AaVideoGate(1920, 1080).accept(config + idr))
    }
}
