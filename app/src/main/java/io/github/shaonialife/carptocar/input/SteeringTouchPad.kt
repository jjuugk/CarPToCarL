package io.github.shaonialife.carptocar.input

import kotlin.math.abs

/** A Digitizer Touch Pad reports positions in its own coordinate space. */
internal class SteeringTouchPad {
    enum class Direction(val dx: Int, val dy: Int) {
        UP(0, -1), DOWN(0, 1), LEFT(-1, 0), RIGHT(1, 0),
    }

    private var start: TouchReports.Contact? = null
    private var dispatched = false

    fun onReport(report: ByteArray): Direction? {
        if (report.size != 5) return null
        val contact = TouchReports.parseSingleTouch(report).single()
        val origin = start
        if (!contact.down) {
            start = null
        } else if (origin == null) {
            start = contact
            dispatched = false
        }
        if (origin == null || dispatched) return null

        val dx = contact.xPixels - origin.xPixels
        val dy = contact.yPixels - origin.yPixels
        if (maxOf(abs(dx), abs(dy)) < MIN_MOVEMENT) return null
        dispatched = true
        return if (abs(dx) > abs(dy)) {
            if (dx < 0) Direction.LEFT else Direction.RIGHT
        } else {
            if (dy < 0) Direction.UP else Direction.DOWN
        }
    }

    companion object {
        // The observed MBUX Touch Pad has a 340 × 340 logical range.
        private const val MIN_MOVEMENT = 40
        private val touchPadApplication = byteArrayOf(0x05, 0x0D, 0x09, 0x05, 0xA1.toByte(), 0x01)

        fun supports(descriptor: ByteArray): Boolean =
            descriptor.take(touchPadApplication.size).toByteArray().contentEquals(touchPadApplication) &&
                TouchReports.formatFromDescriptor(descriptor) == TouchReports.Format.SINGLE_ABSOLUTE
    }
}
