package io.github.shaonialife.carptocar.aap

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded real decoder probe. Phone decoding does not prove car compatibility. */
internal object AaDecodeProbe {
    private val busy = AtomicBoolean(false)

    fun check(
        config: AaAnnexB.Config,
        idr: ByteArray,
        log: (String) -> Unit,
    ) {
        if (!busy.compareAndSet(false, true)) return
        Thread({
            var decoder: MediaCodec? = null
            try {
                val size = config.dimensions ?: error("invalid SPS")
                val format =
                    MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.visibleWidth, size.visibleHeight).apply {
                        setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + config.sps))
                        setByteBuffer("csd-1", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + config.pps))
                    }
                val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format) ?: error("no decoder")
                val codec = MediaCodec.createByCodecName(name)
                decoder = codec
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                val end = System.nanoTime() + 2_000_000_000
                var queued = false
                var eos = false
                var decoded = false
                while (System.nanoTime() < end && !decoded) {
                    if (!eos) {
                        val input = codec.dequeueInputBuffer(10_000)
                        if (input >= 0) {
                            if (!queued) {
                                val b = codec.getInputBuffer(input) ?: error("missing input buffer")
                                check(b.capacity() >= idr.size) { "probe frame exceeds buffer" }
                                b.clear()
                                b.put(idr)
                                codec.queueInputBuffer(input, 0, idr.size, 0, 0)
                                queued = true
                            } else {
                                codec.queueInputBuffer(input, 0, 0, 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eos = true
                            }
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, 10_000)
                    if (index >= 0) {
                        decoded = info.size > 0
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
                log(
                    "AA source decode probe=${if (decoded) "PASS" else "NO_FRAME"} decoder=$name ${config.describe()} (phone only, not car display confirmation)",
                )
            } catch (e: Exception) {
                log("AA source decode probe=FAILED ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                decoder?.let { c ->
                    runCatching { c.stop() }
                    runCatching { c.release() }
                }
                busy.set(false)
            }
        }, "aa-source-decode-probe").apply { isDaemon = true }.start()
    }
}
