package io.github.shaonialife.carptocar.input

import io.github.shaonialife.carptocar.input.SteeringPhoneButtons.Action
import io.github.shaonialife.carptocar.input.SteeringTouchPad.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteeringHidTest {
    @Test
    fun `touch pad and touch screen can share a report layout without sharing a route`() {
        val descriptor = bytes(
            "05 0d 09 05 a1 01 05 0d 09 22 a1 02 05 0d 09 33 15 00 25 01 75 01 95 01 81 02 " +
                "75 07 95 01 81 01 05 01 09 30 15 00 26 54 01 35 00 46 34 00 55 0f 65 11 75 10 95 01 81 02 " +
                "09 31 15 00 26 54 01 35 00 46 34 00 55 0f 65 11 75 10 95 01 81 02 c0 c0",
        )
        assertTrue(SteeringTouchPad.supports(descriptor))
        descriptor[3] = 0x04 // Touch Screen application usage.
        assertFalse(SteeringTouchPad.supports(descriptor))
    }

    @Test
    fun `one gesture emits one dominant direction and lift-only samples are ignored`() {
        val pad = SteeringTouchPad()
        assertNull(pad.onReport(bytes("00 54 01 89 00")))
        assertNull(pad.onReport(bytes("01 ce 00 06 01")))
        assertEquals(Direction.DOWN, pad.onReport(bytes("00 09 01 54 01")))
        assertNull(pad.onReport(bytes("01 aa 00 aa 00")))
        assertEquals(Direction.LEFT, pad.onReport(bytes("01 00 00 b6 00")))
        assertNull(pad.onReport(bytes("00 00 00 b6 00")))
        assertNull(pad.onReport(bytes("01 aa 00 aa 00")))
        assertEquals(Direction.RIGHT, pad.onReport(bytes("00 54 01 89 00")))
        assertNull(pad.onReport(bytes("01 aa 00 aa 00")))
        assertEquals(Direction.UP, pad.onReport(bytes("00 aa 00 00 00")))
    }

    @Test
    fun `the MBUX phone report distinguishes answer and drop and ignores held or mute reports`() {
        assertTrue(SteeringPhoneButtons.supports(bytes(
            "05 0b 09 01 a1 01 05 0b 09 20 09 26 09 2f 15 00 25 01 75 01 95 03 81 02 75 0d 95 01 81 01 c0",
        )))
        val buttons = SteeringPhoneButtons()
        assertEquals(Action.ANSWER, buttons.onReport(bytes("01 00")))
        assertNull(buttons.onReport(bytes("01 00")))
        assertNull(buttons.onReport(bytes("00 00")))
        assertEquals(Action.HANG_UP, buttons.onReport(bytes("02 00")))
        assertNull(buttons.onReport(bytes("04 00")))
        assertNull(buttons.onReport(bytes("03 00")))
    }

    private fun bytes(hex: String): ByteArray = hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()
}
