package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.inputsource.message.InputReportOuterClass.InputReport
import aap_protobuf.service.media.shared.message.AudioConfigurationOuterClass.AudioConfiguration
import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration
import android.content.Context
import android.hardware.usb.UsbManager
import android.util.Log
import io.github.shaonialife.carptocar.aap.cert.PhoneCertStore
import io.github.shaonialife.carptocar.aap.transport.UsbAccessoryTransport
import io.github.shaonialife.carptocar.aap.transport.WirelessConnector
import io.github.shaonialife.carptocar.aap.transport.WirelessPermissionException
import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.protocol.ProtocolSinks
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.SocketTransport
import net.prototux.aare.aap.Transport
import net.prototux.aare.aap.channels.VideoChannel
import net.prototux.aare.aap.host.AapFrameBridge
import net.prototux.aare.aap.host.AapSessionHost
import net.prototux.aare.aap.host.TouchMapper
import java.net.ServerSocket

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

    @Volatile private var appContext: Context? = null

    @Volatile private var tcpServer: ServerSocket? = null

    /** 会话是否在握手/等待车机连入——首页「正在连接」用它，不再借用 CarPlay 的 sessionStarting。 */
    @Volatile private var connecting = false

    /** 会话是否真正 RUNNING——首页「连接成功」只认这个，不被 CarPlay 状态带偏。 */
    @Volatile private var runningSession = false

    /** 当前 TCP server 监听端口，未监听为 null（供调试入口/日志查询）。 */
    fun tcpServerPort(): Int? = tcpServer?.localPort

    /** AA 是否正在建链（含 DHU TCP 等待连入）。 */
    fun isConnecting(): Boolean = connecting && !runningSession

    /** AA 会话是否已 RUNNING（连接成功的唯一判据）。 */
    fun isConnected(): Boolean = runningSession && host != null

    /**
     * 落盘诊断：部分国产 ROM（如荣耀）会加密/吞掉第三方 App 的 logcat，
     * 关键握手节点写入私有文件，adb shell run-as 可读。仅追加，失败静默。
     */
    private fun diag(msg: String) {
        val ctx = appContext ?: return
        runCatching {
            java.io.FileOutputStream(java.io.File(ctx.filesDir, "aap_tcp_diag.log"), true).use { out ->
                out.write("${System.currentTimeMillis()} $msg\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
    }

    /** App 启动调用一次：把 AA 协议注册进中间件（不实例化会话）。 */
    fun install(context: Context? = null) {
        if (context != null) appContext = context.applicationContext
        // 首次启动主动准备证书：装了 Google AA 就提取 CarService 叶证书，否则落自签。
        appContext?.let { runCatching { PhoneCertStore.ensureExtracted(it) } }
        LinkRouter.register(
            LinkProtocol.AA,
            ProtocolSinks(video = videoSink, mediaAudio = audioSink, navAudio = navAudioSink),
        )
    }

    /**
     * 默认证书提供器：优先从已装 Google AA 提取的 CarService 叶证书，未装则自签。
     * AapSession 只消费单个身份，取 pick(context, 0)。
     */
    private fun defaultIdentityProvider(): (() -> PhoneIdentity)? = appContext?.let { ctx -> { PhoneCertStore.pick(ctx, 0) } }

    /** 共享日志适配器（AARE 的 AapLog → Android Log）。 */
    private val aapLog =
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
        }

    /**
     * 默认连接入口：扫描已配对的无线 AA 车机 → RFCOMM/WiFi bootstrap/TCP；
     * 否则探测已附着的 USB AOA accessory。必须在主线程之外调用（含阻塞的 RFCOMM/WiFi/TLS）。
     *
     * 权限缺失时返回 false 并打日志；调用方应确保 BLUETOOTH_CONNECT / NEARBY_WIFI_DEVICES /
     * ACCESS_FINE_LOCATION 已授权（主仓 Manifest 已声明）。
     */
    fun connectDefault(): Boolean {
        if (LinkRouter.current != LinkProtocol.AA) {
            Log.w(TAG, "connectDefault() ignored: current protocol is ${LinkRouter.current}")
            return false
        }
        val ctx =
            appContext ?: run {
                Log.w(TAG, "connectDefault() before install(context)")
                return false
            }
        // 先无线：已连接且支持 AA 的配对设备。
        try {
            val connector = WirelessConnector(ctx, aapLog)
            val devices = connector.findConnectedHeadUnits()
            for (device in devices) {
                Log.i(TAG, "connectDefault: wireless candidate ${device.address}")
                val transport = connector.connectBlocking(device)
                return connect(transportFactory = { transport })
            }
        } catch (e: WirelessPermissionException) {
            Log.w(TAG, "connectDefault: wireless permission missing: ${e.missing}")
        } catch (e: Throwable) {
            Log.w(TAG, "connectDefault: wireless connect failed: ${e.message}")
        }
        // 再 USB：已附着的 Android Auto accessory。
        try {
            val usb = ctx.getSystemService(UsbManager::class.java)
            val acc = usb?.accessoryList?.firstOrNull { UsbAccessoryTransport.isAndroidAuto(it) }
            if (acc != null) {
                if (!usb.hasPermission(acc)) {
                    Log.w(TAG, "connectDefault: USB accessory permission not granted")
                    return false
                }
                val transport = UsbAccessoryTransport(usb, acc)
                return connect(transportFactory = { transport })
            }
        } catch (e: Throwable) {
            Log.w(TAG, "connectDefault: USB connect failed: ${e.message}")
        }
        Log.w(TAG, "connectDefault: no reachable AA head unit (wireless or USB)")
        return false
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
        diag("connect enter current=${LinkRouter.current}")
        if (LinkRouter.current != LinkProtocol.AA) {
            diag("connect ABORT protocol=${LinkRouter.current}")
            Log.w(TAG, "connect() ignored: current protocol is ${LinkRouter.current}")
            return false
        }
        this.transportFactory = transportFactory
        this.identityProvider = identityProvider ?: defaultIdentityProvider()
        diag("connect identity=${this.identityProvider?.invoke()?.certificate?.subjectX500Principal?.name}")
        stopInternal()
        connecting = true
        runningSession = false

        val h =
            AapSessionHost(
                transportFactory = transportFactory,
                deviceName = deviceName,
                label = "CPL",
                instanceId = "carpToCarL-aa",
                log = aapLog,
                listener = HostListener(onVideoReady = ::attachSourceIfNeeded),
            )
        host = h
        val started = h.start(this.identityProvider)
        if (!started) connecting = false
        diag("connect h.start returned $started")
        return started
    }

    /**
     * DHU ADB 隧道调试入口：在本机监听 TCP 端口，接受车机连入后把 socket 包成
     * [SocketTransport] 喂给 [connect]。DHU 侧用 `desktop-head-unit --adb=<端口>` +
     * `adb forward tcp:<端口> tcp:<端口>` 连过来；DHU 是握手发起方，方向与本栈一致。
     *
     * 端口被占用/accept 失败时打日志并返回 false。重复调用会先停掉旧监听，保证幂等。
     * 必须在主线程外调用（accept 阻塞）。
     */
    fun connectTcpServer(port: Int): Boolean {
        diag("connectTcpServer enter port=$port current=${LinkRouter.current}")
        if (LinkRouter.current != LinkProtocol.AA) {
            diag("connectTcpServer ABORT protocol=${LinkRouter.current}")
            Log.w(TAG, "connectTcpServer() ignored: current protocol is ${LinkRouter.current}")
            return false
        }
        stopTcpServer()
        return try {
            val server = ServerSocket(port)
            tcpServer = server
            connecting = true
            runningSession = false
            diag("connectTcpServer listening on $port")
            Log.i(TAG, "connectTcpServer: listening on $port")
            // 单连接服务端：DHU 连一次即进入会话；accept 在子线程，收到后交给 connect()。
            Thread(
                {
                    try {
                        val socket = server.accept()
                        diag("connectTcpServer accepted ${socket.remoteSocketAddress}")
                        Log.i(TAG, "connectTcpServer: accepted ${socket.remoteSocketAddress}")
                        val ok = connect(transportFactory = { SocketTransport(socket) })
                        diag("connectTcpServer connect() returned $ok host=$host")
                    } catch (e: Throwable) {
                        diag("connectTcpServer accept/connect EX ${e.javaClass.simpleName}: ${e.message}")
                        Log.w(TAG, "connectTcpServer: accept/connect failed: ${e.message}")
                    }
                },
                "aap-tcp-accept",
            ).apply { isDaemon = true }.start()
            true
        } catch (e: Throwable) {
            diag("connectTcpServer bind $port EX ${e.javaClass.simpleName}: ${e.message}")
            Log.w(TAG, "connectTcpServer: bind $port failed: ${e.message}")
            false
        }
    }

    /** 停止 TCP 监听（不影响已建立的会话）。幂等。 */
    fun stopTcpServer() {
        tcpServer?.let { runCatching { it.close() } }
        tcpServer = null
        if (!runningSession) connecting = false
    }

    /** 停止 AA 会话并清空 sink 运行态。幂等。 */
    fun stop() {
        stopInternal()
    }

    /** AA 会话是否存活（供 USB 入口替身判定协议是否可用）。 */
    fun isSessionLive(): Boolean = host != null

    /** 会话自己报告关闭：清掉宿主引用，避免 USB 入口把死会话当成还活着。 */
    private fun onHostClosed() {
        host = null
        connecting = false
        runningSession = false
    }

    /** 当前是否有连接层持有的 Transport（会话在跑即视为已绑定）。 */
    fun hasActiveTransport(): Boolean = host != null && transportFactory != null

    private fun stopInternal() {
        host?.stop("manager-stop")
        host = null
        connecting = false
        runningSession = false
        CarLifeHijack.detach()
        videoSink.stop()
        audioSink.stop()
        navAudioSink.stop()
    }

    /**
     * AA 会话的视频通道就绪后，把 CarLife 源接到 AA sink。
     *
     * 源侧的两个 attach 点都在 CarPlay/AirPlay 会话流程里（SessionController），
     * 纯 AA 会话下不会触发——不补这一步则源帧永远只进 GOP 缓存，DHU 停在
     * "Waiting for phone"。AA 也不需要 VideoSender.startPassthrough()：
     * CarLife 引擎码流在 App 启动时 prewarm 已开始接收。
     */
    private fun attachSourceIfNeeded() {
        runCatching {
            if (CarLifeHijack.isAttached) CarLifeHijack.detach()
            CarLifeHijack.attach(videoSink) { line -> Log.i(TAG, line) }
            Log.i(TAG, "CarLife 源已接入 AapVideoSink (isAttached=${CarLifeHijack.isAttached})")
        }.onFailure { Log.w(TAG, "attach CarLife 源失败", it) }
    }

    private class HostListener(
        private val onVideoReady: () -> Unit,
    ) : AapSessionHost.Listener {
        @Volatile private var audioChannels: List<net.prototux.aare.aap.channels.AudioChannel> = emptyList()

        override fun onVideoReady(
            channel: VideoChannel,
            config: VideoConfiguration,
        ) {
            // bridge 只建一次：它持有 config 态与 buffer 池，focus 切换时重建会丢 config，
            // 而源侧不会重新 seedCsd，导致后续帧全部被 AARE 丢弃。
            videoSink.attachBridge(AapFrameBridge(channel))
            // AA 独立会话（无 CarPlay host）时，源侧的 attach 两处都在 CarPlay 流程里，
            // 不会触发。这里补上：把 CarLife 劫持帧（App 启动时 prewarm 已缓存 GOP）接进 AA sink。
            onVideoReady()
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
            // 首页只认这个时刻为「连接成功」——CarPlay 的 sessionStarting 与它无关。
            connecting = false
            runningSession = true
            diag("AA session RUNNING")
            Log.i(TAG, "AA session RUNNING")
        }

        override fun onClosed(
            reason: String,
            error: Throwable?,
        ) {
            diag("AA session CLOSED reason=$reason error=${error?.javaClass?.simpleName}: ${error?.message}")
            Log.w(TAG, "AA session closed: $reason", error)
            onHostClosed()
            touchMapper.reset()
            CarLifeHijack.detach()
            videoSink.detachBridge()
            audioSink.detachChannels()
            navAudioSink.detachChannels()
        }
    }

    /** 触控映射器（维护 pointerId→slot 稳定映射，会话重置时清空）。 */
    private val touchMapper = TouchMapper()

    /**
     * 把 AA 的车机触控回注到 CarLife 源。
     *
     * AA TouchEvent 是「动作 + pointer 列表（绝对像素坐标）」，CarLife handleTouch 是
     * 「slot(0/1) + (x,y,down) 边沿」。[TouchMapper] 负责 action→边沿翻译与多指槽位稳定，
     * 这里只做坐标按比例映射到 CarLife 画布。
     *
     * TODO(M3 真机)：AA 坐标域（车机 touch panel vs 内容区，含 widthMargin/heightMargin 裁剪）
     * 各厂商不同；当前按 x/y 就是内容像素域处理（多数车机如此）。AADisplay 用 display metrics
     * + content rect 做精细归一，需真车采样几款车机后再决定是否需要引入同样的归一化表。
     */
    private fun injectTouch(report: InputReport) {
        if (!report.hasTouchEvent()) return
        val cw = CarLifeHijack.canvasWidthPx
        val ch = CarLifeHijack.canvasHeightPx
        if (cw <= 0 || ch <= 0) return
        val ev = report.touchEvent
        val points = ev.pointerDataList.map { TouchMapper.Point(it.pointerId, it.x, it.y) }
        val edges = touchMapper.onEvent(ev.action.number, points)
        for (e in edges) {
            // 坐标域：AA 报文坐标按比例映射到 CarLife 画布；同时夹紧到画布范围。
            val x = e.x.coerceIn(0, cw - 1)
            val y = e.y.coerceIn(0, ch - 1)
            CarLifeHijack.handleTouch(e.slot, x, y, e.down)
        }
    }
}
