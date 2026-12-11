package io.github.shaonialife.carptocar.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AapPcmClockTest {
    @Test
    fun droppedBlocksStillOccupyTheirSampleTime() {
        val clock = AapPcmClock()
        assertEquals(0L, clock.advance(480, 48_000, 0))
        clock.advance(480, 48_000, 10_000) // transport drops this block
        assertEquals(20_000L, clock.advance(480, 48_000, 20_000))
    }

    @Test
    fun longSilencePreservesWallTimeWithoutRewindingBursts() {
        val clock = AapPcmClock()
        clock.advance(480, 48_000, 1_000_000)
        assertEquals(2_000_000L, clock.advance(480, 48_000, 3_000_000))
        assertEquals(2_010_000L, clock.advance(480, 48_000, 3_000_000))
    }

    @Test
    fun oddBlocksDoNotAccumulateRoundingDrift() {
        val clock = AapPcmClock()
        repeat(44_100) { clock.advance(1, 44_100, 0) }
        assertEquals(1_000_000L, clock.advance(1, 44_100, 0))
        clock.reset()
        assertEquals(0L, clock.advance(1, 48_000, 9_000_000))
        assertTrue(clock.advance(1, 48_000, 9_000_000) > 0)
    }
}
