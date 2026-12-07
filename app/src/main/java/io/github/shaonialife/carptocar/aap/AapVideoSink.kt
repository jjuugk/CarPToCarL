package io.github.shaonialife.carptocar.aap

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
    @Volatile private var bridge: AapFrameBridge? = null

    @Volatile private var running = AtomicBoolean(false)
    private var ptsBaseNanos = System.nanoTime()

    /** 由 AapLinkManager 在视频通道就绪时绑定桥。 */
    internal fun attachBridge(bridge: AapFrameBridge) {
        this.bridge = bridge
        ptsBaseNanos = System.nanoTime()
        running.set(true)
    }

    internal fun detachBridge() {
        running.set(false)
        bridge = null
    }

    override val isRunning: Boolean get() = running.get() && bridge != null

    /** 单调微秒时间戳（相对会话起点），避免墙钟跳变影响车机 PTS 判定。 */
    private fun nextPtsUs(): Long = (System.nanoTime() - ptsBaseNanos) / 1_000L

    override fun seedCsd(annexB: ByteArray) {
        bridge?.seedCsd(annexB)
    }

    override fun submitH264(
        data: ByteArray,
        keyFrame: Boolean,
        sourceTimestampMs: Long?,
    ): Boolean = bridge?.feed(data, nextPtsUs(), keyFrame, config = false) ?: false

    override fun onSourceRestart(reason: String) {
        // 只清 config 态、等下一个 IDR；不重置帧计数器（nonce 复用会让 AEAD 校验失败）。
        bridge?.onSourceRestart()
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
