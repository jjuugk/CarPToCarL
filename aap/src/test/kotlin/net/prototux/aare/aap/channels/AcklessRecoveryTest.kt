package net.prototux.aare.aap.channels

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ackless one-way door must have a timed escape, but must not disturb the two legitimate
 * ackless cases: an unmarked stream, and a drop-overflow stream (the caller skips those). Timing
 * is injected so these rules are checked with a fake clock instead of real sleeps.
 */
class AcklessRecoveryTest {
    private val threshold = 8_000L

    private fun markedAt(t: Long): AcklessRecovery = AcklessRecovery().also { it.marked(t) }

    @Test
    fun `unmarked stream never recovers`() {
        val r = AcklessRecovery()
        assertFalse("no mark means no recovery, however long we wait", r.due(1_000_000_000L, threshold))
    }

    @Test
    fun `not due before threshold elapses`() {
        val r = markedAt(1_000L)
        assertFalse(r.due(1_000L, threshold))
        assertFalse(r.due(1_000L + threshold * 1_000_000 - 1, threshold))
    }

    @Test
    fun `due exactly at threshold`() {
        val r = markedAt(1_000L)
        assertTrue(r.due(1_000L + threshold * 1_000_000, threshold))
    }

    @Test
    fun `a real ACK clears the stretch`() {
        val r = markedAt(1_000L)
        r.cleared()
        assertFalse("an ACK must cancel the pending recovery", r.due(1_000L + threshold * 1_000_000 * 3, threshold))
    }

    @Test
    fun `a second mark while already ackless does not restart the clock`() {
        val r = markedAt(1_000L)
        r.marked(500L + threshold * 1_000_000)
        assertTrue(
            "re-marking mid-stretch must not postpone recovery",
            r.due(1_000L + threshold * 1_000_000, threshold),
        )
    }

    @Test
    fun `re-arming clears the stretch so a fresh stall can be timed again`() {
        val r = markedAt(1_000L)
        assertTrue(r.due(1_000L + threshold * 1_000_000, threshold))
        r.cleared()
        assertFalse(r.due(1_000L + threshold * 1_000_000, threshold))
        r.marked(2_000L + threshold * 1_000_000)
        assertTrue(r.due(2_000L + threshold * 2_000_000, threshold))
    }
}
