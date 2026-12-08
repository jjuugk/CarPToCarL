package io.github.shaonialife.carptocar.aap

import android.util.Log
import io.github.shaonialife.carptocar.video.VideoSink
import net.prototux.aare.aap.host.AapFrameBridge
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AA 协议的画面落点（实现主仓 [VideoSink] 契约）。
 *
 * 这是"中间切换层"里 AA 那一支的视频实现：CarLife 源的 Annex-B 帧经 LinkRouter
 * 直通到这里，再由 [AapFrameBridge] 装进 AARE 的 VideoChannel。CarPlay 的 VideoSender
 * 与本类互不相干——选中哪个协议，源就往哪个 sink 喂。
 *
 * 会话未建立时 isRunning=false，源会缓存等重连（与 AirPlay 语义一致），不丢参考帧。
 */
class AapVideoSink : VideoSink {
    companion object {
        private const val TAG = "AapVideoSink"
    }

    @Volatile private var bridge: AapFrameBridge? = null

    @Volatile private var running = AtomicBoolean(false)
    private var ptsBaseNanos = System.nanoTime()

    // 是否已给 AARE 种过 codec config；帧内自带 SPS/PPS 时按需补种，避免
    // 源晚于 attach 才出参数集导致 AapFrameBridge 一直丢帧（DHU 卡 "Waiting for phone"）
    @Volatile private var csdSeeded = false

    // 节流诊断：每 40 帧打一次，确认源帧是否真的喂进 AA sink（DHU "Waiting for phone" 排障用）
    private var frameCount = 0
    private var lastReportMs = 0L

    /** 由 AapLinkManager 在视频通道就绪时绑定桥。 */
    internal fun attachBridge(bridge: AapFrameBridge) {
        this.bridge = bridge
        ptsBaseNanos = System.nanoTime()
        csdSeeded = false
        frameCount = 0
        lastReportMs = 0L
        running.set(true)
    }

    internal fun detachBridge() {
        running.set(false)
        bridge = null
        csdSeeded = false
    }

    override val isRunning: Boolean get() = running.get() && bridge != null

    /** 连接阶段卡片只读：本会话已喂给 AA 的帧数 / 参数集是否已种。 */
    internal fun stageStats(): Pair<Long, Boolean> = if (bridge != null) frameCount.toLong() to csdSeeded else 0L to false

    /** 单调微秒时间戳（相对会话起点），避免墙钟跳变影响车机 PTS 判定。 */
    private fun nextPtsUs(): Long = (System.nanoTime() - ptsBaseNanos) / 1_000L

    override fun seedCsd(annexB: ByteArray) {
        val b = bridge
        b?.seedCsd(annexB)
        csdSeeded = true
        Log.i(TAG, "seedCsd ${annexB.size}B bridge=${b != null}")
    }

    /** 从 Annex-B 里挑出 SPS(7)+PPS(8) 连续段；没有则返回 null。 */
    private fun extractCsd(data: ByteArray): ByteArray? {
        val starts = mutableListOf<Int>()
        var i = 0
        while (i + 3 < data.size) {
            val sc =
                when {
                    data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte() -> 3
                    i + 4 < data.size &&
                        data[i] == 0.toByte() &&
                        data[i + 1] == 0.toByte() &&
                        data[i + 2] == 0.toByte() &&
                        data[i + 3] == 1.toByte() -> 4
                    else -> 0
                }
            if (sc > 0) {
                starts.add(i)
                i += sc
            } else {
                i++
            }
        }
        if (starts.size < 2) return null
        var spsAt = -1
        var ppsEnd = -1
        for (idx in starts.indices) {
            val body = starts[idx] + 3
            if (body >= data.size) continue
            // NAL header 可能在 3 字节起始码后还有前导零，往后找第一个非 0 字节
            var h = body
            while (h < data.size && data[h] == 0.toByte()) h++
            if (h >= data.size) continue
            when (data[h].toInt() and 0x1F) {
                7 -> if (spsAt < 0) spsAt = starts[idx]
                8 -> ppsEnd = if (idx + 1 < starts.size) starts[idx + 1] else data.size
            }
        }
        return if (spsAt >= 0 && ppsEnd > spsAt) data.copyOfRange(spsAt, ppsEnd) else null
    }

    override fun submitH264(
        data: ByteArray,
        keyFrame: Boolean,
        sourceTimestampMs: Long?,
    ): Boolean {
        val b = bridge
        if (!csdSeeded && b != null) {
            extractCsd(data)?.let {
                b.seedCsd(it)
                csdSeeded = true
            }
        }
        val ok = b?.feed(data, nextPtsUs(), keyFrame, config = false) ?: false
        frameCount++
        val now = System.currentTimeMillis()
        if (now - lastReportMs >= 2000) {
            Log.i(
                TAG,
                "frames=$frameCount lastOk=$ok bridge=${b != null} " +
                    "size=${data.size} key=$keyFrame csd=$csdSeeded running=$isRunning",
            )
            lastReportMs = now
        }
        return ok
    }

    override fun onSourceRestart(reason: String) {
        // 只清 config 态、等下一个 IDR；不重置帧计数器（nonce 复用会让 AEAD 校验失败）。
        bridge?.onSourceRestart()
        csdSeeded = false
        ptsBaseNanos = System.nanoTime()
    }

    override fun noteWriteStall() {
        // AA 侧的背压由 AARE VideoChannel 的 ACK 窗口自行管理，这里只做观测占位。
    }

    override fun requestKeyFrame(): Boolean {
        bridge?.requestKeyFrame()
        return bridge != null
    }

    override fun pushNotice(lines: List<String>): Boolean = false

    override fun stop() {
        detachBridge()
    }
}
