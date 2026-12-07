package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.inputsource.message.InputReportOuterClass.InputReport
import aap_protobuf.service.inputsource.message.PointerActionOuterClass.PointerAction
import aap_protobuf.service.media.shared.message.AudioConfigurationOuterClass.AudioConfiguration
import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration
import android.util.Log
import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.protocol.ProtocolSinks
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.Transport
import net.prototux.aare.aap.channels.VideoChannel
import net.prototux.aare.aap.host.AapFrameBridge
import net.prototux.aare.aap.host.AapSessionHost

/**
 * Android Auto 连接管理器（协议栈在 app 侧的装配点）。
 *
 * 职责：
 *  - 持有 [AapSessionHost]（纯 JVM 会话编排）与两个 sink（实现主仓接口）；
 *  - App 启动时把 AA 协议注册进 [LinkRouter]，选中 AA 时由中间层把 CarLife 数据直通过来；
 *  - 触控从车机回流时转成 CarLife 的 handleTouch 回注；
 *  - 连接（BT/WiFi/USB → Transport）由上层注入 [transportFactory]，本类不碰系统连接细节。
 *
 * **默认 CarPlay，逐字节旧行为**：AA 只有用户显式选中且调用 [connect] 后才实例化会话。
 * 未选中时两个 sink 的 isRunning=false，LinkRouter 也不会往这里投递。
 */
object AapLinkManager {
    private const val TAG = "AapLinkManager"

    val videoSink = AapVideoSink()
    val audioSink = AapAudioSink()
    val navAudioSink = AapAudioSink()

    @Volatile private var host: AapSessionHost? = null

    @Volatile private var transportFactory: (() -> Transport)? = null

    @Volatile private var identityProvider: (() -> PhoneIdentity)? = null

    /** App 启动调用一次：把 AA 协议注册进中间件（不实例化会话）。 */
    fun install() {
        LinkRouter.register(
            LinkProtocol.AA,
            ProtocolSinks(video = videoSink, mediaAudio = audioSink, navAudio = navAudioSink),
        )
    }

    /**
     * 注入连接层提供的 Transport 工厂与可选证书提供器，然后启动 AA 会话。
     * 本机验证可用 SocketTransport 连 HeadUnitSimulator；真车由 BT/WiFi bootstrap 提供。
     */
    fun connect(
        transportFactory: () -> Transport,
        identityProvider: (() -> PhoneIdentity)? = null,
        deviceName: String = "CarPToCarL",
    ): Boolean {
        if (LinkRouter.current != LinkProtocol.AA) {
            Log.w(TAG, "connect() ignored: current protocol is ${LinkRouter.current}")
            return false
        }
        this.transportFactory = transportFactory
        this.identityProvider = identityProvider
        stopInternal()

        val h =
            AapSessionHost(
                transportFactory = transportFactory,
                deviceName = deviceName,
                label = "CPL",
                instanceId = "carpToCarL-aa",
                log =
                    object : AapLog {
                        override fun i(msg: String) {
                            Log.i(TAG, msg)
                        }

                        override fun w(
                            msg: String,
                            t: Throwable?,
                        ) {
                            Log.w(TAG, msg, t)
                        }

                        override fun e(
                            msg: String,
                            t: Throwable?,
                        ) {
                            Log.e(TAG, msg, t)
                        }

                        override fun d(msg: String) {
                            Log.d(TAG, msg)
                        }
                    },
                listener = HostListener(),
            )
        host = h
        return h.start(identityProvider)
    }

    /** 停止 AA 会话并清空 sink 运行态。幂等。 */
    fun stop() {
        stopInternal()
    }

    private fun stopInternal() {
        host?.stop("manager-stop")
        host = null
        videoSink.stop()
        audioSink.stop()
        navAudioSink.stop()
    }

    private class HostListener : AapSessionHost.Listener {
        @Volatile private var audioChannels: List<net.prototux.aare.aap.channels.AudioChannel> = emptyList()

        override fun onVideoReady(
            channel: VideoChannel,
            config: VideoConfiguration,
        ) {
            // bridge 只建一次：它持有 config 态与 buffer 池，focus 切换时重建会丢 config，
            // 而源侧不会重新 seedCsd，导致后续帧全部被 AARE 丢弃。
            videoSink.attachBridge(AapFrameBridge(channel))
        }

        override fun onVideoFocus(projected: Boolean) {
            // 焦点关闭时 AARE 的 sendFrame 内部会自行丢弃未聚焦帧，不需要拆掉 bridge。
            // 重新聚焦时请求关键帧，让车机立即拿到新画面（M0 里这也是首帧触发点）。
            if (projected) videoSink.requestKeyFrame()
        }

        override fun onKeyFrameNeeded() {
            videoSink.requestKeyFrame()
        }

        override fun onAudioReady(
            channel: net.prototux.aare.aap.channels.AudioChannel,
            config: AudioConfiguration,
        ) {
            // host 的 audio 列表是共享的 CopyOnWriteArrayList，通过 host 引用读取最新快照。
            audioChannels = AapLinkManager.host?.audioChannels().orEmpty()
            audioSink.attachChannels(audioChannels)
            navAudioSink.attachChannels(audioChannels)
        }

        override fun onInput(report: InputReport) {
            injectTouch(report)
        }

        override fun onRunning() {
            Log.i(TAG, "AA session RUNNING")
        }

        override fun onClosed(
            reason: String,
            error: Throwable?,
        ) {
            Log.w(TAG, "AA session closed: $reason", error)
            videoSink.detachBridge()
            audioSink.detachChannels()
            navAudioSink.detachChannels()
        }
    }

    /**
     * 把 AA 的车机触控回注到 CarLife 源。
     *
     * AA 的 TouchEvent 是「动作 + pointer 列表（绝对像素坐标，域为车机 display）」，
     * CarLife 的 handleTouch 是「slot + (x,y,down) 边沿」。这里按 pointer_id 映射到槽 0/1，
     * UP/POINTER_UP 发 down=false，其余发 down=true。
     *
     * TODO(M3 真机)：AADisplay 用了 250+ 行处理多指动作次序与补 UP（见其
     * AapSourceSession.onInput）。本实现只覆盖单指/双指基本路径，坐标域是否一致需真车验证。
     */
    private fun injectTouch(report: InputReport) {
        if (!report.hasTouchEvent()) return
        val w = CarLifeHijack.canvasWidthPx
        val h = CarLifeHijack.canvasHeightPx
        if (w <= 0 || h <= 0) return
        val ev = report.touchEvent
        val action = ev.action
        val isUp = action == PointerAction.ACTION_UP || action == PointerAction.ACTION_POINTER_UP
        // pointer_id → 槽位：按出现顺序取前两个，保持多指稳定。
        val pointers = ev.pointerDataList.take(2)
        for (slot in pointers.indices) {
            val p = pointers[slot]
            CarLifeHijack.handleTouch(slot, p.x, p.y, !isUp)
        }
    }
}
