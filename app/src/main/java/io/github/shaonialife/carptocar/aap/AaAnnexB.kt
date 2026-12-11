package io.github.shaonialife.carptocar.aap

import io.github.shaonialife.carptocar.video.H264Sps
import java.io.ByteArrayOutputStream

/** Inspects actual access units; container flags and SPS alone do not prove an IDR exists. */
internal object AaAnnexB {
    data class Nal(
        val type: Int,
        val bytes: ByteArray,
    )

    data class Config(
        val sps: ByteArray,
        val pps: ByteArray,
    ) {
        val profile: Int get() = sps.getOrNull(1)?.toInt()?.and(255) ?: -1
        val constraints: Int get() = sps.getOrNull(2)?.toInt()?.and(255) ?: -1
        val level: Int get() = sps.getOrNull(3)?.toInt()?.and(255) ?: -1
        val dimensions: H264Sps.Dimensions? get() = H264Sps.parseNal(sps)

        fun annexB(): ByteArray = START + sps + START + pps

        fun sameAs(other: Config?): Boolean = other != null && sps.contentEquals(other.sps) && pps.contentEquals(other.pps)

        fun describe(): String =
            "profile=$profile constraints=0x${constraints.toString(16)} level=$level " +
                "coded=${dimensions?.let { "${it.codedWidth}x${it.codedHeight}" }} " +
                "visible=${dimensions?.let { "${it.visibleWidth}x${it.visibleHeight}" }}"
    }

    private val START = byteArrayOf(0, 0, 0, 1)

    fun nals(data: ByteArray): List<Nal> {
        val starts = mutableListOf<Pair<Int, Int>>()
        var i = 0
        while (i + 2 < data.size) {
            val prefix =
                when {
                    data[i] != 0.toByte() || data[i + 1] != 0.toByte() -> 0
                    data[i + 2] == 1.toByte() -> 3
                    i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte() -> 4
                    else -> 0
                }
            if (prefix == 0) {
                i++
            } else {
                starts += i to (i + prefix)
                i += prefix
            }
        }
        return starts.mapIndexedNotNull { index, (_, body) ->
            val end = starts.getOrNull(index + 1)?.first ?: data.size
            if (body >= end) null else Nal(data[body].toInt() and 31, data.copyOfRange(body, end))
        }
    }

    fun config(data: ByteArray): Config? {
        val nals = nals(data)
        val sps = nals.lastOrNull { it.type == 7 }?.bytes ?: return null
        val pps = nals.lastOrNull { it.type == 8 }?.bytes ?: return null
        return Config(sps, pps)
    }

    fun normalize(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        for (nal in nals(data)) {
            out.write(START)
            out.write(nal.bytes)
        }
        return out.toByteArray()
    }

    /** Only slice headers are needed here, not macroblock parsing. */
    fun hasBSlice(nals: List<Nal>): Boolean =
        nals.any { nal ->
            if (nal.type != 1 && nal.type != 5) return@any false
            runCatching {
                val bytes = mutableListOf<Int>()
                var zeros = 0
                for (b in nal.bytes.drop(1)) {
                    val v = b.toInt() and 255
                    if (zeros >= 2 && v == 3) {
                        zeros = 0
                    } else {
                        bytes += v
                        zeros = if (v == 0) zeros + 1 else 0
                    }
                }
                var bit = 0

                fun read(): Int {
                    val value = (bytes[bit / 8] ushr (7 - bit % 8)) and 1
                    bit++
                    return value
                }

                fun ue(): Int {
                    var count = 0
                    while (read() == 0) check(++count < 31)
                    var value = 1
                    repeat(count) { value = (value shl 1) or read() }
                    return value - 1
                }
                ue()
                ue() % 5 == 1
            }.getOrDefault(false)
        }
}

/** Source-generation gate. A changed parameter set always requires a new real IDR. */
internal class AaVideoGate(
    private val width: Int?,
    private val height: Int?,
) {
    var config: AaAnnexB.Config? = null
        private set
    var waitingForIdr = true
        private set
    var reason = "waiting-parameters"
        private set

    fun seed(data: ByteArray): Boolean {
        val next = AaAnnexB.config(data) ?: return false
        if (next.dimensions == null) return false
        if (!next.sameAs(config)) waitingForIdr = true
        config = next
        return true
    }

    fun requestIdr() {
        waitingForIdr = true
    }

    fun accept(data: ByteArray): Boolean {
        seed(data)
        val cfg = config
        val size = cfg?.dimensions
        val nals = AaAnnexB.nals(data)
        reason =
            when {
                cfg == null || size == null -> "waiting-parameters"
                width != null && height != null && (size.visibleWidth != width || size.visibleHeight != height) -> "source-size-mismatch"
                nals.none { it.type == 1 || it.type == 5 } -> "parameters-only"
                waitingForIdr && nals.none { it.type == 5 } -> "waiting-idr"
                else -> "ready"
            }
        if (reason != "ready") return false
        waitingForIdr = false
        return true
    }
}
