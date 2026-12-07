package io.github.shaonialife.carptocar.aap

import io.github.shaonialife.carptocar.audio.AudioSink
import net.prototux.aare.aap.channels.AudioChannel
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AA 协议的音频落点（实现主仓 [AudioSink] 契约）。
 *
 * CarLife 源的裸 PCM 经 LinkRouter 直通到这里，按 AA 协商出的配置装进带 10B 线路头的
 * 缓冲，交给 [AudioChannel.sendPcm]。多流（媒体/播报）由 [channels] 列表承载，feedPcm
 * 投给第一个 ready 的通道。
 *
 * 采样率/声道对齐由 AARE 的协商配置决定；CarLife 侧给的是 48k PCM（媒体立体声 / 播报单声道）。
 * 若车机只给 16k，AARE 的 config 会用协商档位，这里按 srcRate 原样送——真车 M3 阶段验证对齐。
 */
class AapAudioSink : AudioSink {
    @Volatile private var channels: List<AudioChannel> = emptyList()

    @Volatile private var running = AtomicBoolean(false)
    private val pool = ArrayDeque<ByteArray>()
    private var ptsUs = 0L
    private var lastRate = 48_000
    private var lastChannels = 2

    internal fun attachChannels(channels: List<AudioChannel>) {
        this.channels = channels.filter { it.hasRoom || !it.started }
        running.set(this.channels.isNotEmpty())
        ptsUs = 0L
    }

    internal fun detachChannels() {
        running.set(false)
        channels = emptyList()
    }

    override val isRunning: Boolean get() = running.get() && channels.isNotEmpty()

    override fun feedPcm(
        srcPcm: ByteArray,
        size: Int,
        srcRate: Int,
        srcChannels: Int,
    ) {
        if (size <= 0) return
        val target = channels.firstOrNull { it.hasRoom } ?: return
        val buf = acquire(size)
        System.arraycopy(srcPcm, 0, buf, HEADROOM, size)
        target.sendPcm(buf, HEADROOM, size, ptsUs)
        // 按实际写入的 PCM 时长推进时间戳，保证车机播放节奏与采样数一致。
        lastRate = srcRate.takeIf { it > 0 } ?: 48_000
        lastChannels = if (srcChannels == 1) 1 else 2
        ptsUs += size.toLong() * 1_000_000L / (lastRate * lastChannels * 2L)
    }

    override fun onRecorded() {
        channels.forEach { it.startPlayback() }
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
        channels.forEach { runCatching { it.stopPlayback() } }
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
