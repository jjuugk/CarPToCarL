package net.prototux.aare.aap.host

import net.prototux.aare.aap.channels.VideoChannel

/**
 * Annex-B H.264 → AARE [VideoChannel] 的帧适配器（AADisplay `AapDisplayBridge.avcSink` 的等价实现）。
 *
 * M0 已用真实 AARE 会话 + HeadUnitSimulator 逐字节验证（2026-12-07）：
 *  - `sendCodecConfig(data, 0, size)` 直接吃 SPS/PPS Annex-B，**先于首帧**；
 *  - `sendFrame(buf, offset=10, length)` 要求帧负载前有 10 字节线路头空间；
 *  - 车机侧收到的负载与我们喂入的 Annex-B 逐字节一致（无需 AVCC 转换）。
 *
 * 关键不变量：
 *  - **帧计数器不归零**：nonce/序号由 AARE 内部维护，源重启（[onSourceRestart]）只清config态，
 *    不重置任何计数器，否则 AEAD nonce 复用会让车机校验失败。
 *  - **config 只推一次**（首个 IDR 前）：AARE 在 PROJECTED focus 时会自行补发 SPS/PPS
 *    （M0 取证 codecConfigs=2），宿主不要重复推。
 *  - buffer 池化：每帧 ~几十 KB，避免 GC 抖动。
 */
class AapFrameBridge(private val channel: VideoChannel) {
    private val pool = ArrayDeque<ByteArray>()
    @Volatile private var configSeeded = false
    @Volatile private var keyPending = true

    /**
     * Delivery diagnostics: submitted by the sink, written as DATA, acknowledged by the car,
     * and currently queued. An ACK confirms receipt/transport progress, not successful display.
     */
    fun diagnosticState(): String =
        "started=${channel.started} focused=${channel.focused} dataQueued=${channel.streamSent} " +
            "dataWritten=${channel.streamWrites} " +
            "ack=${channel.streamAcks} pending=${channel.pendingFrames} dropped=${channel.droppedFrames} " +
            "ackMs=${channel.ackLatencyMs} sendMs=${channel.sendLatencyMs} " +
            "inFlight=${channel.inFlight}/${channel.maxUnacked} ackAgeMs=${channel.ackAgeMs} ackless=${channel.ackless} " +
            channel.outputDiagnostics()

    /** 源重建（换分辨率/引擎重连）：下一段流要重新给 config + IDR，但不碰计数器。 */
    fun onSourceRestart() {
        configSeeded = false
        keyPending = true
        channel.awaitKeyFrame()
    }

    /** 预置 SPS/PPS（等价 VideoSink.seedCsd）。首帧自带 config 时会被覆盖。 */
    fun seedCsd(annexB: ByteArray) {
        channel.sendCodecConfig(annexB, 0, annexB.size)
        configSeeded = true
    }

    /**
     * 投递一帧 Annex-B。
     * @param bytes 完整 access unit（可含多 NAL）
     * @param ptsUs 微秒时间戳
     * @param key 是否关键帧（IDR）
     * @param config 这段字节是否是 SPS/PPS（来自引擎的 csd）
     * @return true = 已入队；false = 通道未就绪/关键帧未到（丢弃）
     */
    fun feed(bytes: ByteArray, ptsUs: Long, key: Boolean, config: Boolean): Boolean {
        if (bytes.isEmpty()) return false
        if (config) {
            channel.sendCodecConfig(bytes, 0, bytes.size)
            configSeeded = true
            return true
        }
        if (!configSeeded || (keyPending && !key)) {
            // 还没给过 config 又不是 IDR：AARE 无法解码，丢弃等 IDR。
            keyPending = true
            return false
        }
        val buf = acquire(bytes.size)
        System.arraycopy(bytes, 0, buf, HEADROOM, bytes.size)
        val accepted = channel.sendFrame(buf, HEADROOM, bytes.size, ptsUs, key) { release(it) }
        if (key && accepted) keyPending = false
        return accepted
    }

    /** 车机要求关键帧：下次 IDR 到来前 P 帧仍可丢，交给 AARE 的 needKeyFrame 闸门处理。 */
    fun requestKeyFrame() {
        keyPending = true
        channel.awaitKeyFrame()
    }

    private fun acquire(payloadSize: Int): ByteArray {
        val need = HEADROOM + payloadSize
        synchronized(pool) {
            val i = pool.indexOfFirst { it.size >= need }
            if (i >= 0) return pool.removeAt(i)
        }
        return ByteArray(need)
    }

    private fun release(buf: ByteArray) {
        synchronized(pool) { if (pool.size < POOL_MAX) pool.addLast(buf) }
    }

    companion object {
        const val HEADROOM = 10
        private const val POOL_MAX = 16
    }
}
