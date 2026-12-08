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
    private var ptsUs = 0L
    private val resampler =
        io.github.shaonialife.carptocar.audio
            .PcmResampler()

    internal fun attachChannels(
        channels: List<AudioChannel>,
        accept: (AudioStreamType) -> Boolean = { true },
    ) {
        targets =
            channels
                .filter { accept(it.streamType) && (it.hasRoom || !it.started) }
                .map { ch ->
                    val cfg = ch.config
                    Target(
                        channel = ch,
                        rate = cfg?.samplingRate?.takeIf { it > 0 } ?: 48_000,
                        channels = cfg?.numberOfChannels?.takeIf { it > 0 } ?: 2,
                    )
                }
        running.set(targets.isNotEmpty())
        ptsUs = 0L
        resampler.reset()
    }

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

    /** 暂停起点（nanoTime）：恢复时把这段空档补进 PTS，否则时间戳会落后于墙钟被判迟到。 */
    @Volatile private var pausedAtNs = 0L

    internal fun setFocusPaused(paused: Boolean) {
        if (paused == focusPaused) return
        focusPaused = paused
        if (paused) {
            pausedAtNs = System.nanoTime()
        } else {
            val gapUs = (System.nanoTime() - pausedAtNs) / 1_000L
            if (gapUs > 0) ptsUs += gapUs
            resampler.reset()
        }
    }

    override fun feedPcm(
        srcPcm: ByteArray,
        size: Int,
        srcRate: Int,
        srcChannels: Int,
    ) {
        if (size <= 0) return
        if (focusPaused) return
        val target = targets.firstOrNull { it.channel.hasRoom } ?: return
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
        target.channel.sendPcm(buf, HEADROOM, payloadSize, ptsUs)
        // 时间戳按实际送入的采样数推进：目标采样率 * 声道数 * 16bit(2B)。
        ptsUs += payloadSize.toLong() * 1_000_000L / (target.rate.toLong() * target.channels * 2L)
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

    override fun noteUnderflow(): Boolean = false

    override fun clearPcm() {
        ptsUs = 0L
        resampler.reset()
    }

    override fun restartPipeline(reason: String): Boolean {
        ptsUs = 0L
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
