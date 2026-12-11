package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.media.sink.message.AudioStreamTypeOuterClass.AudioStreamType
import io.github.shaonialife.carptocar.audio.AudioSink
import net.prototux.aare.aap.channels.AudioChannel
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AA 协议的音频落点（实现主仓 [AudioSink] 契约）。
 *
 * CarLife 源的裸 PCM 经 LinkRouter 直通到这里，按 AA 协商出的配置重采样（44.1k → 48k，
 * 立体声/单声道互转），再装进带 10B 线路头的缓冲交给 [AudioChannel.sendPcm]。
 *
 * 媒体与播报由两个独立实例承载，attachChannels 时按 streamType 过滤（Media / Guidance），
 * feedPcm 投给自己列表里第一个 ready 的通道；目标采样率/声道数在 attach 时读出，避免每帧反射。
 *
 * 重采样用主仓**有状态**的 [io.github.shaonialife.carptocar.audio.PcmResampler]（Catmull-Rom，
 * 相位跨块连续）。不能用 :aap 里那个无状态线性版：它每块把相位重置为 0，44.1k→48k 时
 * 块边界周期性跳变，听感是「发毛/金属音」（CarPlay 路径早已因此换成有状态版）。
 */
class AapAudioSink : AudioSink {
    private data class Target(
        val channel: AudioChannel,
        val rate: Int,
        val channels: Int,
    )

    @Volatile private var targets: List<Target> = emptyList()
    private val running = AtomicBoolean(false)
    private val pool = ArrayDeque<ByteArray>()
    private val clock = AapPcmClock()
    private var inputBytes = 0L
    private var sentBytes = 0L
    private var droppedBytes = 0L
    private var lastInputNs = 0L
    private var maxInputGapMs = 0L
    private var reportAtNs = 0L
    private var lastPtsUs = 0L
    private val resampler =
        io.github.shaonialife.carptocar.audio
            .PcmResampler()

    @Synchronized
    internal fun attachChannels(
        channels: List<AudioChannel>,
        accept: (AudioStreamType) -> Boolean = { true },
    ) {
        val next =
            channels
                .filter { accept(it.streamType) }
                .map { ch ->
                    val cfg = ch.config
                    Target(
                        channel = ch,
                        rate = cfg?.samplingRate?.takeIf { it > 0 } ?: 48_000,
                        channels = cfg?.numberOfChannels?.takeIf { it > 0 } ?: 2,
                    )
                }
        if (next == targets) return
        targets = next
        running.set(next.isNotEmpty())
        clock.reset()
        inputBytes = 0
        sentBytes = 0
        droppedBytes = 0
        lastInputNs = 0
        maxInputGapMs = 0
        reportAtNs = 0
        resampler.reset()
    }

    @Synchronized
    internal fun detachChannels() {
        running.set(false)
        targets = emptyList()
        focusPaused = false
        resampler.reset()
    }

    override val isRunning: Boolean get() = running.get() && targets.isNotEmpty()

    /**
     * 车机把音频焦点收回时置真（来电、车机自己的音源）。
     *
     * 只在**明确收到 LOSS / LOSS_TRANSIENT** 时才暂停：从没收到过通知（多数 DHU、
     * 部分车机根本不发）时保持 false，音频照常送——不能因为「没批准」就静音。
     */
    @Volatile private var focusPaused = false

    @Synchronized
    internal fun setFocusPaused(paused: Boolean) {
        if (paused == focusPaused) return
        focusPaused = paused
        if (!paused) {
            resampler.reset()
        }
    }

    @Synchronized
    override fun feedPcm(
        srcPcm: ByteArray,
        size: Int,
        srcRate: Int,
        srcChannels: Int,
    ) {
        if (size <= 0) return
        require(size <= srcPcm.size)
        val now = System.nanoTime()
        inputBytes += size
        if (lastInputNs != 0L) maxInputGapMs = maxOf(maxInputGapMs, (now - lastInputNs) / 1_000_000)
        lastInputNs = now
        val target = targets.firstOrNull()
        if (focusPaused || target == null) {
            droppedBytes += size
            report(now, if (focusPaused) "focus-paused" else "no-channel")
            return
        }
        // 只取前 size 字节：调用方可能复用更大的 buffer，尾部残留不能混进音频。
        val src = if (size == srcPcm.size) srcPcm else srcPcm.copyOf(size)
        // 先对齐声道（有状态重采样器不处理声道数），再重采样到车机协商档位。
        val channelAligned = alignChannels(src, srcChannels, target.channels)
        val pcm =
            resampler.convert(
                channelAligned,
                channelAligned.size,
                srcRate,
                target.rate,
                target.channels,
            )
        val payloadSize = pcm.size
        if (payloadSize == 0) return
        val buf = acquire(payloadSize)
        System.arraycopy(pcm, 0, buf, HEADROOM, payloadSize)
        lastPtsUs = clock.advance(payloadSize / (target.channels * 2), target.rate, now / 1_000)
        val accepted = target.channel.sendPcm(buf, HEADROOM, payloadSize, lastPtsUs)
        if (accepted) sentBytes += payloadSize else droppedBytes += size
        report(now, if (accepted) "queued" else "window-or-stopped")
    }

    private fun report(
        nowNs: Long,
        reason: String,
    ) {
        if (reportAtNs != 0L && nowNs - reportAtNs < 5_000_000_000L) return
        reportAtNs = nowNs
        val target = targets.firstOrNull()
        val ch = target?.channel
        AapAppLog.i(
            "AapAudioSink",
            "AA PCM ${ch?.streamType ?: "unbound"} inputBytes=$inputBytes queuedBytes=$sentBytes " +
                "droppedSourceBytes=$droppedBytes reason=$reason maxInputGapMs=$maxInputGapMs ptsUs=$lastPtsUs " +
                "format=${target?.rate}/${target?.channels} started=${ch?.started} focusPaused=$focusPaused " +
                "sent=${ch?.streamSent} written=${ch?.streamWrites} ack=${ch?.streamAcks} " +
                "inFlight=${ch?.inFlight}/${ch?.maxUnacked} ackAgeMs=${ch?.ackAgeMs} underflows=${ch?.underflows}",
        )
        maxInputGapMs = 0
    }

    /** 单声道↔立体声互转（16bit 小端交织）；相同声道原样返回。 */
    private fun alignChannels(
        src: ByteArray,
        from: Int,
        to: Int,
    ): ByteArray {
        val inCh = if (from == 1) 1 else 2
        val outCh = if (to == 1) 1 else 2
        if (inCh == outCh) return src
        val frames = src.size / (inCh * 2)
        if (outCh == 2) {
            // 单声道 → 立体声：每个采样复制到左右。
            val out = ByteArray(frames * 4)
            var i = 0
            while (i < frames) {
                val b = i * 2
                out[b * 2] = src[b]
                out[b * 2 + 1] = src[b + 1]
                out[b * 2 + 2] = src[b]
                out[b * 2 + 3] = src[b + 1]
                i++
            }
            return out
        }
        // 立体声 → 单声道：左右取平均（丢一边会让只在单侧的音源消失）。
        val out = ByteArray(frames * 2)
        var i = 0
        while (i < frames) {
            val b = i * 4
            val l = ((src[b].toInt() and 0xFF) or (src[b + 1].toInt() shl 8)).toShort().toInt()
            val r = ((src[b + 2].toInt() and 0xFF) or (src[b + 3].toInt() shl 8)).toShort().toInt()
            val v = ((l + r) / 2).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            i++
        }
        return out
    }

    override fun onRecorded() {
        targets.forEach { it.channel.startPlayback() }
    }

    @Synchronized
    override fun noteUnderflow(): Boolean {
        reportAtNs = 0
        report(System.nanoTime(), "HU-underflow")
        return false
    }

    @Synchronized
    override fun clearPcm() {
        // Keep the running session clock: a pause/STOP must not rewind PTS to zero.
        resampler.reset()
    }

    @Synchronized
    override fun restartPipeline(reason: String): Boolean {
        resampler.reset()
        synchronized(pool) { pool.clear() }
        return true
    }

    override fun stop() {
        targets.forEach { runCatching { it.channel.stopPlayback() } }
        detachChannels()
    }

    private fun acquire(payloadSize: Int): ByteArray {
        val need = HEADROOM + payloadSize
        synchronized(pool) {
            val i = pool.indexOfFirst { it.size >= need }
            if (i >= 0) return pool.removeAt(i)
        }
        return ByteArray(need)
    }

    private companion object {
        const val HEADROOM = 10
    }
}
