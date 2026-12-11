package io.github.shaonialife.carptocar.aap

/** Sample clock: preserve dropped blocks and real gaps without accumulating integer rounding. */
internal class AapPcmClock {
    private var epochUs: Long? = null
    private var endUs = 0L
    private var remainder = 0L
    private var rate = 0

    fun reset() {
        epochUs = null
        endUs = 0
        remainder = 0
        rate = 0
    }

    fun advance(
        frames: Int,
        sampleRate: Int,
        nowUs: Long,
    ): Long {
        require(frames >= 0 && sampleRate > 0)
        val epoch = epochUs ?: nowUs.also { epochUs = it }
        val live = (nowUs - epoch).coerceAtLeast(0)
        if (live - endUs > 250_000) endUs = live
        if (rate != sampleRate) {
            rate = sampleRate
            remainder = 0
        }
        val start = endUs
        val numerator = frames.toLong() * 1_000_000 + remainder
        endUs += numerator / sampleRate
        remainder = numerator % sampleRate
        return start
    }
}
