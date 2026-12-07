package io.github.shaonialife.carptocar.aap

import io.github.shaonialife.carptocar.audio.AudioSink
import net.prototux.aare.aap.channels.AudioChannel
import net.prototux.aare.aap.host.PcmResampler
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AA 协议的音频落点（实现主仓 [AudioSink] 契约）。
 *
 * CarLife 源的裸 PCM 经 LinkRouter 直通到这里，按 AA 协商出的配置重采样（48k → 车机档位，
 * 立体声/单声道互转），再装进带 10B 线路头的缓冲交给 [AudioChannel.sendPcm]。
 *
 * 多流（媒体/播报）由 [channels] 列表承载，feedPcm 投给第一个 ready 的通道；每条流的目标
 * 采样率/声道数在 [attachChannels] 时从其协商 config 读出，避免每帧反射。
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

    internal fun attachChannels(channels: List<AudioChannel>) {
        targets =
            channels
                .filter { it.hasRoom || !it.started }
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
    }

    internal fun detachChannels() {
        running.set(false)
        targets = emptyList()
    }

    override val isRunning: Boolean get() = running.get() && targets.isNotEmpty()

    override fun feedPcm(
        srcPcm: ByteArray,
        size: Int,
        srcRate: Int,
        srcChannels: Int,
    ) {
        if (size <= 0) return
        val target = targets.firstOrNull { it.channel.hasRoom } ?: return
        // 重采样到车机协商档位；无需转换时 PcmResampler 原样返回 srcPcm（零拷贝）。
        val pcm = PcmResampler.convert(srcPcm, srcRate, srcChannels, target.rate, target.channels)
        val payloadSize = pcm.size
        if (payloadSize == 0) return
        val buf = acquire(payloadSize)
        System.arraycopy(pcm, 0, buf, HEADROOM, payloadSize)
        target.channel.sendPcm(buf, HEADROOM, payloadSize, ptsUs)
        // 时间戳按实际送入的采样数推进：目标采样率 * 声道数 * 16bit(2B)。
        ptsUs += payloadSize.toLong() * 1_000_000L / (target.rate.toLong() * target.channels * 2L)
    }

    override fun onRecorded() {
        targets.forEach { it.channel.startPlayback() }
    }

    override fun noteUnderflow(): Boolean = false

    override fun clearPcm() {
        ptsUs = 0L
    }

    override fun restartPipeline(reason: String): Boolean {
        ptsUs = 0L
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
