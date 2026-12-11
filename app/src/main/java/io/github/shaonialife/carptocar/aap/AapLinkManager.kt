package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.control.message.AudioFocusRequestTypeOuterClass.AudioFocusRequestType
import aap_protobuf.service.control.message.AudioFocusStateTypeOuterClass.AudioFocusStateType
import aap_protobuf.service.inputsource.message.InputReportOuterClass.InputReport
import aap_protobuf.service.media.shared.message.AudioConfigurationOuterClass.AudioConfiguration
import aap_protobuf.service.media.sink.message.AudioStreamTypeOuterClass.AudioStreamType
import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration
import aap_protobuf.service.navigationstatus.message.NavigationStatusOuterClass.NavigationStatus
import aap_protobuf.service.sensorsource.message.SensorBatchOuterClass.SensorBatch
import android.content.Context
import android.graphics.Rect
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.shaonialife.carptocar.BuildConfig
import io.github.shaonialife.carptocar.aap.cert.PhoneCertStore
import io.github.shaonialife.carptocar.aap.transport.UsbAccessoryTransport
import io.github.shaonialife.carptocar.aap.usb.AapUsbPermission
import io.github.shaonialife.carptocar.aap.usb.UsbAccessoryPermissionException
import io.github.shaonialife.carptocar.amap.AmapNaviEmission
import io.github.shaonialife.carptocar.amap.AmapNaviSource
import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.carlife.CarLifeNaviGuide
import io.github.shaonialife.carptocar.carlife.CarLifeNaviNextTurn
import io.github.shaonialife.carptocar.carlife.CarLifeProtocol
import io.github.shaonialife.carptocar.carlife.VoiceKeyRouter
import io.github.shaonialife.carptocar.launcher.settings.DisplayPrefs
import io.github.shaonialife.carptocar.media.ManeuverArrow
import io.github.shaonialife.carptocar.media.NavigationDisplay
import io.github.shaonialife.carptocar.media.NavigationIcon
import io.github.shaonialife.carptocar.media.NavigationText
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.protocol.ProtocolSinks
import io.github.shaonialife.carptocar.service.CarPlayService
import io.github.shaonialife.carptocar.session.ConnectionStageSnapshot
import io.github.shaonialife.carptocar.util.DeviceIdentity
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.AapSession
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.SocketTransport
import net.prototux.aare.aap.Transport
import net.prototux.aare.aap.channels.VideoChannel
import net.prototux.aare.aap.host.AapFrameBridge
import net.prototux.aare.aap.host.AapSessionHost
import net.prototux.aare.aap.host.TouchMapper
import java.net.ServerSocket
import io.github.shaonialife.carptocar.aap.AapAppLog as Log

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

    private val WHITESPACE = Regex("\\s+")

    /** 会话开始补发导航时，多久以内的诱导还算「当前」：高德 1Hz、CarLife 变化即推。 */
    private const val NAVI_REPLAY_WINDOW_MS = 15_000L

    val videoSink = AapVideoSink(onDiagnostic = ::diag)
    val audioSink = AapAudioSink()
    // 播报流默认「按需 START / 静默 STOP」：常开会让车机把音量旋钮钉在导航组
    // （见 AaGuidanceIdleStopOption 的注释）。媒体流保持历史行为。
    val navAudioSink =
        AapAudioSink(
            idleStopMs = if (AaGuidanceIdleStopOption.enabled) AaGuidanceIdleStopOption.IDLE_STOP_MS else 0L,
            startOnRecord = !AaGuidanceIdleStopOption.enabled,
        )

    /**
     * 首页「车机侧声音」标签用：AA 会话下媒体或播报任一路真的在推就算开。
     *
     * 不能再用 `SessionController.audioSender`——那是 AirPlay/CarPlay 的发送器，AA 会话里
     * 根本不会被创建，标签因此一直显示「关闭」（2026-12-11 实车观感「车机侧静音」）。
     */
    val audioAudible: Boolean get() = audioSink.audible || navAudioSink.audible

    /**
     * 车机声明的 AA 媒体通道采样率（Hz），0 = 未知/未连接。
     *
     * 首页采样率标签在 AA 会话下读它，显示车机到底给的是 48k 还是 44.1k——
     * 与 CarPlay 路径的 `SessionController.activeAudioSampleRate` 分开，互不干扰。
     * onAudioReady 时写入、会话关闭时清零。
     */
    @Volatile var aaMediaRateHz: Int = 0
        private set

    /** 车机自绘媒体卡片/仪表的 Now-Playing 推送（CarLife 媒体信息 → AAP playback 通道）。 */
    private val nowPlaying = AapNowPlaying(::diag)

    /**
     * 仪表/HUD 导航诱导：CarLife `0x10030` 或高德 linksdk → `NavigationStatusService`。
     *
     * 两个数据源**互斥**，判据与 CarPlay 侧完全一致（`AmapNaviSource.isReplacingCarLife()`）：
     * 开关打开时只认高德，CarLife 那条在回调里直接丢弃。两路同时推会让车机箭头互相顶。
     */
    @Volatile private var naviActive = false

    /** 已向车机报过 ACTIVE；避免每帧重复发 status。 */
    @Volatile private var naviStatusActive = false

    @Volatile private var aaCurrentGuide: NavigationDisplay.Guide? = null

    /** 已提示过「车机没有导航状态通道」，只报一次。 */
    @Volatile private var naviNoChannelLogged = false

    private var naviCarlifeListener: ((CarLifeNaviNextTurn) -> Unit)? = null
    private var naviAmapListener: ((AmapNaviEmission) -> Unit)? = null

    /** 车机状态栏电量上报（control msg 23）；RUNNING 时启动，会话关闭停止。 */
    @Volatile private var batteryReporter: AapBatteryReporter? = null

    @Volatile private var host: AapSessionHost? = null

    @Volatile private var transportFactory: (() -> Transport)? = null

    @Volatile private var identityProvider: (() -> PhoneIdentity)? = null

    @Volatile private var appContext: Context? = null

    @Volatile private var tcpServer: ServerSocket? = null

    /** 本次会话使用的证书主体（连接阶段卡片只读，避免每次 tick 重新抽取证书）。 */
    @Volatile private var identitySubject: String? = null

    /**
     * 车机在服务发现里声明、本会话挑中的视频档位；null = 还没收到。
     *
     * 这是 AA 侧**唯一**的分辨率来源：没有 `/info` 那种自由像素，只有固定枚举档位。
     * 界面（英雄卡 / 显示卡片 / 连接阶段卡）都读 [carVideoInfo]，不要各自解析 proto。
     */
    @Volatile private var carVideo: VideoConfiguration? = null

    private val vehicleSensorLock = Any()
    private var lastVehicleSensorLine = ""
    private var lastVehicleSensorLogMs = 0L

    /** 车机声明的视频档位（像素 + 帧率 + 车机自留边距）；未收到返回 null。 */
    data class CarVideoInfo(
        val width: Int,
        val height: Int,
        val fps: Int,
        val widthMargin: Int,
        val heightMargin: Int,
        val contentWidth: Int,
        val contentHeight: Int,
    )

    fun carVideoInfo(): CarVideoInfo? {
        val config = carVideo ?: return null
        val size = AapVideoConfig.sizeOf(config) ?: return null
        val content = AapVideoConfig.usableContentSize(config) ?: return null
        return CarVideoInfo(
            width = size.width,
            height = size.height,
            fps = AapVideoConfig.fpsOf(config),
            widthMargin = config.widthMargin,
            heightMargin = config.heightMargin,
            contentWidth = content.width,
            contentHeight = content.height,
        )
    }

    /** 会话是否在握手/等待车机连入——首页「正在连接」用它，不再借用 CarPlay 的 sessionStarting。 */
    @Volatile private var connecting = false

    /** 会话是否真正 RUNNING——首页「连接成功」只认这个，不被 CarPlay 状态带偏。 */
    @Volatile private var runningSession = false

    /** 车机没有回 VIDEO_FOCUS_NOTIFICATION 时的有限补请求（参考 AARE，避免黑屏）。 */
    private const val VIDEO_FOCUS_RETRY_MS = 3_000L
    private const val VIDEO_FOCUS_RETRIES = 3
    private val videoFocusRetryHandler by lazy { Handler(Looper.getMainLooper()) }
    private val videoFocusRetryLock = Any()
    private var videoFocusRetryToken = 0L
    private var videoFocusRetryCount = 0

    @Volatile private var videoFocusRetryTask: Runnable? = null

    /**
     * AA 侧的方控语音键状态机（独立于 SessionController 的 CarPlay voiceKey）。
     *
     * AA 会话不走 SessionController，引擎 `MD_MODULE_STATUS` 的 `语音=1/0` 也回传到这里
     * 的音频 sink 而非 SessionController 的。所以 AA 自己持有一个 [VoiceKeyRouter]：
     *  - `send` 直接走 touch 通道的 `0x68008 VR_START/VR_STOP`；
     *  - `sendVoiceControl` 走 command 通道的 `0x10066`，做 800ms 兜底（正是唤起助手的关键）；
     *  - `onVoiceEnd` 在 PTT 松手后调 [restartAaAudio]，把被语音助手抢走的音频恢复回来。
     */
    private val voiceKey by lazy {
        VoiceKeyRouter(
            send = { keycode -> CarLifeHijack.sendVoiceKeyOnTouch(keycode) },
            sendVoiceControl = {
                CarLifeHijack.sendVoiceControl(
                    CarLifeProtocol.VoiceControl.START_COMMAND,
                    CarLifeProtocol.VoiceControl.START_OPT,
                )
            },
            log = { line -> diag("AA-VOICE: $line") },
            onVoiceEnd = { restartAaAudio("方控语音键松手——助手回答结束") },
        )
    }

    /** GUIDANCE_ONLY 焦点兜底的最小间隔，避免车机反复下发时申请风暴。 */
    private const val FOCUS_RECOVERY_THROTTLE_MS = 1_000L
    private var lastFocusRecoveryMs = 0L

    /**
     * AA 会话的音频恢复统一入口（方案 2 松手 / 方案 4 手动重启共用）。
     *
     * 语音助手或车机原生音源抢走焦点后，媒体流虽在推但车机不放声。这里做四件事：
     *  1. 解除两路焦点暂停（[AapAudioSink.setFocusPaused] 在解除时会 reset 重采样器）；
     *  2. 重置 PCM 管线（清陈旧缓冲 / 重排定拍）；
     *  3. 主动重申请媒体焦点，把车机从「仅导航播报」状态拉回；
     *  4. 补一次 `onRecorded()`（幂等 START），确保通道处于 STARTED。
     *
     * 全程都是本地内存操作 + 一次 socket 写，不阻塞；调用方线程执行。
     */
    fun restartAaAudio(reason: String): Boolean {
        if (!isConnected()) {
            diag("AA 音频恢复被忽略（$reason）——会话不在线")
            return false
        }
        audioSink.setFocusPaused(false)
        navAudioSink.setFocusPaused(false)
        audioSink.restartPipeline(reason)
        navAudioSink.restartPipeline(reason)
        audioSink.onRecorded()
        navAudioSink.onRecorded()
        val sent = host?.requestAudioFocus(AudioFocusRequestType.AUDIO_FOCUS_GAIN) == true
        val line = "AA 音频恢复（$reason）→ 管线已重置、焦点重申请 sent=$sent"
        diag(line)
        Log.i(TAG, line)
        return true
    }

    /** 当前 TCP server 监听端口，未监听为 null（供调试入口/日志查询）。 */
    fun tcpServerPort(): Int? = tcpServer?.localPort

    /** AA 是否正在建链（含 DHU TCP 等待连入）。 */
    fun isConnecting(): Boolean = connecting && !runningSession

    /** AA 会话是否已 RUNNING（连接成功的唯一判据）。 */
    fun isConnected(): Boolean = runningSession && host != null

    /**
     * 会话是否处于「该保护」的活跃态：已 RUNNING，或正在建链（含等车机连入）。
     *
     * 收摊判定必须用这个而不是 [isSessionLive]——后者只看 `host != null`，
     * 而 `connect()` 里 host 先赋值、`start()` 失败时不会清（要等下一次 connect
     * 走 `stopInternal()` 或被会话自己关闭），拿它当「会话还在」会让一次失败的
     * 建链永久挡住「车机远离收摊」。这里只认真的在跑或在握手这两种状态。
     */
    fun isActive(): Boolean = isConnected() || isConnecting()

    /**
     * 首页「连接阶段」卡片的 AA 只读快照：只报本机确认到的事实。
     * 注意 audioChannelReady 看的是 AudioChannel 是否真的 START——当前 AA 音频
     * 触发点还没接，所以这里会如实显示未就绪，不会拿 CarPlay 的 RECORD 冒充。
     */
    fun connectionStageSnapshot(): ConnectionStageSnapshot {
        val h = host
        val state = h?.session?.state
        val video = h?.video
        val audios = h?.audioChannels().orEmpty()
        val (frames, _) = videoSink.stageStats()
        val streams =
            audios.joinToString(" / ") { ch ->
                "${ch.streamType}:${if (ch.started) "START" else "READY"}"
            }
        val car = carVideoInfo()
        val stream = CarLifeHijack.actualStreamSize
        return ConnectionStageSnapshot(
            protocol = LinkProtocol.AA,
            active = connecting || runningSession,
            hint =
                when {
                    runningSession -> "AA 会话已运行"
                    connecting -> "AA 正在建链"
                    else -> "尚未发起连接"
                },
            stage = state?.name ?: "空闲",
            tlsReady =
                state != null &&
                    state != AapSession.State.CLOSED &&
                    state.ordinal >= AapSession.State.AUTH.ordinal,
            servicesReady =
                state != null &&
                    state != AapSession.State.CLOSED &&
                    state.ordinal >= AapSession.State.DISCOVERY.ordinal,
            transport = h?.transport?.name,
            identity = identitySubject,
            videoChannelReady = video?.started == true,
            audioChannelReady = audios.any { it.started },
            videoFrames = frames,
            videoDataSent = video?.streamSent?.toLong() ?: 0L,
            videoDataWritten = video?.streamWrites?.toLong() ?: 0L,
            videoAcks = video?.streamAcks?.toLong() ?: 0L,
            videoDropped = video?.droppedFrames ?: 0L,
            videoPending = video?.pendingFrames ?: 0,
            videoAckLatencyMs = video?.ackLatencyMs ?: 0L,
            videoFocused = video?.focused == true,
            videoFocusHeard = video?.focusHeard == true,
            audioStreams = streams.ifEmpty { null },
            sourceFrames = CarLifeHijack.framesDelivered,
            // AA 口径：displaySize = 车机在服务发现里声明的档位（枚举 → 像素）；
            // videoFormat = CarLife 引擎实际编码的尺寸（SPS 确认值，未确认就留空）。
            displaySize = car?.let { "${it.width}×${it.height}@${it.fps}" },
            displayMargins = car?.let { "${it.widthMargin}×${it.heightMargin}" },
            contentSize = car?.let { "${it.contentWidth}×${it.contentHeight}" },
            videoFormat = stream?.let { "${it.first}×${it.second}" },
        )
    }

    /** AA diagnostics share the App file log and export scope. */
    private fun diag(msg: String) {
        Log.i(TAG, msg)
    }

    /**
     * 每轮连接开头打两条日志：一条逐项列出所有诊断开关，一条只列本轮真正开启的项。
     * 各开关在自己的子路径里也打印，但分散在多处；这里集中一次，方便事后按日志
     * 确认「这一轮到底开了哪些」，直接对照车机表现判断哪一档 A/B 有用。
     */
    private fun logDiagnosticSwitches() {
        val ctx = appContext
        if (ctx == null) {
            diag("AA diag switches: appContext 为空，未读取开关")
            return
        }
        val testPattern = AaVideoOptions.read(ctx).testPattern
        val certStrict = AapHeadUnitTrust.enabled(ctx)
        val trusted = AapHeadUnitTrust.trusted(ctx).size
        diag(
            "AA diag switches: test_pattern=${on(testPattern)} " +
                "start_after_focus=${on(AaStartAfterFocusOption.enabled)} " +
                "effective_canvas=${on(AaEffectiveSizeOption.enabled)} " +
                "cert_strict=${on(certStrict)}(trusted=$trusted)",
        )
        val active = ArrayList<String>()
        if (testPattern) active.add("test_pattern")
        if (AaStartAfterFocusOption.enabled) active.add("start_after_focus")
        if (AaEffectiveSizeOption.enabled) active.add("effective_canvas")
        if (certStrict) active.add("cert_strict")
        diag("AA diag ACTIVE: ${if (active.isEmpty()) "NONE（全部默认）" else active.joinToString(", ")}")
    }

    private fun on(enabled: Boolean) = if (enabled) "ON" else "OFF"

    /** App 启动调用一次：把 AA 协议注册进中间件（不实例化会话）。 */
    fun install(context: Context? = null) {
        if (context != null) {
            appContext = context.applicationContext
            Log.install(context)
        }
        // 首次启动主动准备证书：装了 Google AA 就提取 CarService 叶证书，否则落自签。
        appContext?.let { runCatching { PhoneCertStore.ensureExtracted(it) } }
        // 按键注入通道与会话解耦：只要 app 活着就能用 adb 试键，不必先连上车机。
        startKeyInjectWatcher()
        // 无线 AA 路径已移除（诊断期只走 USB AOA）；不再监听蓝牙 ACL 自动接入。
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

    /**
     * 本机蓝牙地址（给 AA 的 bluetooth 通道声明「我是哪台手机」）。
     *
     * **与 CarPlay 链路同一个来源**（[DeviceIdentity]：手填优先 → 已解析缓存），
     * 不读 `BluetoothAdapter.address`——Android 8+ 对普通应用一律返回
     * `02:00:00:00:00:00`，拿它去发 PAIRING_REQUEST 等于向车机报一台不存在的手机。
     *
     * 地址为空时返回 null，[BluetoothChannel.onOpened] 就不发配对请求，让车机走
     * 常规配对：宁可少发，也不要发假地址（VW Play 会把手机列成两台，通话走不过去）。
     */
    private fun phoneBluetoothAddress(): String? {
        val ctx = appContext ?: return null
        val override = DeviceIdentity.overrideBluetoothMac(ctx)
        val mac =
            override
                ?: DeviceIdentity.cachedBluetoothMac()?.takeIf { it != DeviceIdentity.PLACEHOLDER_MAC }
        diag("AA bluetooth address=${mac ?: "未填写"}（${if (override != null) "手填" else "缓存"}）")
        return mac
    }

    /** All protocol log levels go to logcat and the App file log. */
    private val aapLog =
        object : AapLog {
            override fun i(msg: String) = Log.i(TAG, msg)

            override fun w(
                msg: String,
                t: Throwable?,
            ) = Log.w(TAG, msg, t)

            override fun e(
                msg: String,
                t: Throwable?,
            ) = Log.e(TAG, msg, t)

            override fun d(msg: String) = Log.d(TAG, msg)
        }

    /**
     * 默认连接入口：只探测已附着的 USB AOA accessory。必须在主线程之外调用（含阻塞的 TLS）。
     *
     * 无线 AA（RFCOMM/WiFi bootstrap）路径已移除，诊断期只走 USB，避免无线的 15s 等待噪声。
     * [requestUsbPermission] 开启时可弹出 USB 授权；拒绝或超时抛出 [UsbAccessoryPermissionException]。
     */
    fun connectDefault(requestUsbPermission: Boolean = false): Boolean {
        if (LinkRouter.current != LinkProtocol.AA) {
            Log.w(TAG, "connectDefault() ignored: current protocol is ${LinkRouter.current}")
            return false
        }
        val ctx =
            appContext ?: run {
                Log.w(TAG, "connectDefault() before install(context)")
                return false
            }
        // USB：已附着的 Android Auto accessory（无线路径已移除）。
        try {
            val usb = ctx.getSystemService(UsbManager::class.java)
            val acc = usb?.accessoryList?.firstOrNull { UsbAccessoryTransport.isAndroidAuto(it) }
            if (acc != null) {
                if (!usb.hasPermission(acc)) {
                    if (!requestUsbPermission) {
                        Log.w(TAG, "connectDefault: USB accessory permission not granted")
                        return false
                    }
                    if (!AapUsbPermission.ensureGranted(ctx, usb, acc)) {
                        Log.w(TAG, "connectDefault: USB accessory permission denied or timed out")
                        throw UsbAccessoryPermissionException()
                    }
                    // 授权弹窗期间可能切换协议或已由 USB 插入入口完成连接。
                    if (LinkRouter.current != LinkProtocol.AA) return false
                    if (hasActiveTransport()) return true
                }
                val transport = UsbAccessoryTransport(usb, acc)
                return connect(transportFactory = { transport })
            }
        } catch (e: UsbAccessoryPermissionException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "connectDefault: USB connect failed: ${e.message}")
        }
        Log.w(TAG, "connectDefault: no reachable AA head unit (USB only; wireless path removed)")
        return false
    }

    /**
     * 注入连接层提供的 Transport 工厂与可选证书提供器，然后启动 AA 会话。
     * 本机验证可用 SocketTransport 连 HeadUnitSimulator；真车由 BT/WiFi bootstrap 提供。
     */
    fun connect(
        transportFactory: () -> Transport,
        identityProvider: (() -> PhoneIdentity)? = null,
        deviceName: String = appContext?.let { DeviceIdentity.deviceName(it) } ?: "CarPToCarL",
    ): Boolean {
        diag("connect enter current=${LinkRouter.current}")
        logDiagnosticSwitches()
        if (LinkRouter.current != LinkProtocol.AA) {
            diag("connect ABORT protocol=${LinkRouter.current}")
            Log.w(TAG, "connect() ignored: current protocol is ${LinkRouter.current}")
            return false
        }
        // Wireless AA can start from an ACL callback without MainActivity visible. Start the
        // shared foreground service here so the notification exists for the whole AA lifecycle.
        appContext?.let { CarPlayService.start(it) }
        this.transportFactory = transportFactory
        this.identityProvider = identityProvider ?: defaultIdentityProvider()
        identitySubject =
            this.identityProvider
                ?.invoke()
                ?.certificate
                ?.subjectX500Principal
                ?.name
        diag("connect identity=$identitySubject")
        stopInternal()
        connecting = true
        runningSession = false

        val trustPins = appContext?.let { if (AapHeadUnitTrust.enabled(it)) AapHeadUnitTrust.pins(it) else null }
        val h =
            AapSessionHost(
                transportFactory = transportFactory,
                deviceName = deviceName,
                label = "CPL",
                instanceId = "carpToCarL-aa",
                phoneBluetoothAddress = phoneBluetoothAddress(),
                log = aapLog,
                pins = trustPins,
                peerKey = if (trustPins != null) AapHeadUnitTrust.PEER_KEY else null,
                startAfterFocus = AaStartAfterFocusOption.enabled,
                listener =
                    HostListener(
                        onVideoReady = ::attachSourceIfNeeded,
                        onSensorBatch = ::onVehicleSensorBatch,
                    ),
            )
        host = h
        val started = h.start(this.identityProvider)
        if (!started) connecting = false
        diag("connect h.start returned $started")
        // 会话一起来就挂上按键注入通道（debug 包），方便 adb 脚本化验证方控/语音/旋钮。
        if (started) startKeyInjectWatcher()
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
        appContext?.let { CarPlayService.stop(it) }
    }

    /** AA 会话是否存活（供 USB 入口替身判定协议是否可用）。 */
    fun isSessionLive(): Boolean = host != null

    /** 会话自己报告关闭：清掉宿主引用，避免 USB 入口把死会话当成还活着。 */
    private fun onHostClosed() {
        cancelVideoFocusRetry()
        host = null
        connecting = false
        runningSession = false
        carVideo = null
    }

    /** 当前是否有连接层持有的 Transport（会话在跑即视为已绑定）。 */
    fun hasActiveTransport(): Boolean = host != null && transportFactory != null

    private fun stopInternal() {
        cancelVideoFocusRetry()
        // 切回 CarPlay 或重连时不能留下一个还在 accept 的 AA 端口：
        // 那个线程会收到 socket 却因协议不是 AA 而丢弃，造成 fd 泄漏。
        stopTcpServer()
        stopNaviGuide()
        batteryReporter?.stop()
        batteryReporter = null
        nowPlaying.stop()
        host?.stop("manager-stop")
        host = null
        connecting = false
        runningSession = false
        identitySubject = null
        carVideo = null
        CarLifeHijack.detach()
        videoSink.stop()
        audioSink.stop()
        navAudioSink.stop()
    }

    /** Arm only after START has been sent; any focus response (including native focus) stops it. */
    private fun armVideoFocusRetry(channel: VideoChannel) {
        cancelVideoFocusRetry()
        val task: Runnable
        synchronized(videoFocusRetryLock) {
            val token = ++videoFocusRetryToken
            videoFocusRetryCount = 0
            task = Runnable { retryVideoFocus(channel, token) }
            videoFocusRetryTask = task
        }
        videoFocusRetryHandler.postDelayed(task, VIDEO_FOCUS_RETRY_MS)
    }

    private fun retryVideoFocus(
        channel: VideoChannel,
        token: Long,
    ) {
        val attempt: Int
        val task: Runnable?
        synchronized(videoFocusRetryLock) {
            if (token != videoFocusRetryToken || host?.video !== channel || channel.focusHeard) return
            if (videoFocusRetryCount >= VIDEO_FOCUS_RETRIES) {
                videoFocusRetryTask = null
                diag("AA video focus no response after $VIDEO_FOCUS_RETRIES retries")
                return
            }
            attempt = ++videoFocusRetryCount
            task = videoFocusRetryTask
        }
        channel.requestProjectedFocus()
        diag("AA video focus retry $attempt/$VIDEO_FOCUS_RETRIES")
        task?.let { videoFocusRetryHandler.postDelayed(it, VIDEO_FOCUS_RETRY_MS) }
    }

    private fun cancelVideoFocusRetry() {
        val task: Runnable?
        synchronized(videoFocusRetryLock) {
            videoFocusRetryToken++
            videoFocusRetryCount = 0
            task = videoFocusRetryTask
            videoFocusRetryTask = null
        }
        task?.let { videoFocusRetryHandler.removeCallbacks(it) }
    }

    /**
     * 仪表导航：挂上数据源。
     *
     * CarLife 引擎的 `0x10030` 与协议无关，AA 会话下照样在推，所以这里不需要额外
     * 从引擎拉数据，只要把进程级监听器接到 `NavigationStatusService` 上。
     *
     * 高德那条同理走 [AmapNaviSource] 的旁路监听器——与 CarPlay 共用同一份状态机输出，
     * 保证「同一个开关在两套协议下行为一致」。
     */
    private fun startNaviGuide() {
        if (naviActive) return
        naviActive = true
        naviStatusActive = false
        naviNoChannelLogged = false
        val carlife: (CarLifeNaviNextTurn) -> Unit = { info ->
            // 开关打开时 CarLife 的诱导一律丢弃（替换语义，见 AmapNaviSource 类注释）。
            if (!AmapNaviSource.isReplacingCarLife()) onNaviGuide(info)
        }
        naviCarlifeListener = carlife
        CarLifeHijack.addNaviNextTurnListener(carlife)
        val amap: (AmapNaviEmission) -> Unit = { e ->
            when (e) {
                is AmapNaviEmission.Guide -> onNaviGuide(e.turn)
                AmapNaviEmission.Clear -> onNaviGuideEnd("高德清除")
            }
        }
        naviAmapListener = amap
        AmapNaviSource.addEmissionListener(amap)
        // 会话开始时导航可能已经在跑：补一帧当前状态，否则车机要等到下一个路口才亮。
        CarLifeHijack.latestNaviNextTurn?.let { info ->
            val fresh = SystemClock.elapsedRealtime() - CarLifeHijack.latestNaviNextTurnAtMs < NAVI_REPLAY_WINDOW_MS
            if (fresh && info.action != CarLifeNaviGuide.ACTION_END && !AmapNaviSource.isReplacingCarLife()) {
                onNaviGuide(info)
            }
        }
        diag("AA navi attached source=${if (AmapNaviSource.isReplacingCarLife()) "amap" else "carlife"}")
    }

    private fun stopNaviGuide() {
        naviCarlifeListener?.let { CarLifeHijack.removeNaviNextTurnListener(it) }
        naviCarlifeListener = null
        naviAmapListener?.let { AmapNaviSource.removeEmissionListener(it) }
        naviAmapListener = null
        naviActive = false
        naviStatusActive = false
        aaCurrentGuide = null
        nowPlaying.setNavigationGuide(null)
    }

    /**
     * 一条导航诱导到达（CarLife 或高德，已统一成 [CarLifeNaviNextTurn]）。
     *
     * `action == END` 单独走清除，不发 steps：带着上一路口的箭头说「结束」，
     * 车机会把它当成新的下一步继续挂着。
     */
    @Synchronized
    private fun onNaviGuide(info: CarLifeNaviNextTurn) {
        if (!runningSession) return
        val context = appContext ?: return
        if (info.action == CarLifeNaviGuide.ACTION_END) {
            onNaviGuideEnd("诱导结束")
            return
        }
        val guide =
            NavigationDisplay.Guide(
                title = NavigationText.maneuver(info.remainDistance, CarLifeNaviGuide.label(info.nextTurn)),
                road = info.roadName,
                artwork =
                    info.turnIconData?.takeIf { it.isNotEmpty() }?.let(NavigationIcon::render)
                        ?: ManeuverArrow.render(info.nextTurn),
            )
        aaCurrentGuide = guide
        val enabled = DisplayPrefs.aaNavigationGuide(context)
        nowPlaying.setNavigationGuide(if (enabled) guide else null)
        val channel = host?.navStatus
        if (channel == null) {
            // 车机没声明 NavigationStatusService（DHU 的 `instrumentcluster=false`、
            // 部分低配车机）时 host 不建通道。只报一次，否则每秒一条把 diag 刷满。
            if (!naviNoChannelLogged) {
                naviNoChannelLogged = true
                diag("AA navi 丢弃：车机未声明 NavigationStatusService（无 navStatus 通道）")
            }
            return
        }
        if (!naviStatusActive) {
            channel.status(NavigationStatus.NavigationStatusEnum.ACTIVE)
            naviStatusActive = true
        }
        channel.update(
            AapNaviGuide.state(info),
            AapNaviGuide.position(info),
            AapNaviGuide.turnEvent(info),
            AapNaviGuide.distanceEvent(info),
        )
        diag("AA navi ${AapNaviGuide.brief(info)}")
    }

    @Synchronized
    private fun onNaviGuideEnd(why: String) {
        if (!runningSession) return
        aaCurrentGuide = null
        nowPlaying.setNavigationGuide(null)
        val channel = host?.navStatus ?: return
        channel.status(NavigationStatus.NavigationStatusEnum.INACTIVE)
        naviStatusActive = false
        diag("AA navi end ($why) → INACTIVE")
    }

    /** This switch controls the media-card overlay only; AA instrument guidance stays active. */
    @Synchronized
    fun refreshNavigationGuide() {
        val context = appContext ?: return
        if (!DisplayPrefs.aaNavigationGuide(context)) {
            nowPlaying.setNavigationGuide(null)
        } else {
            nowPlaying.setNavigationGuide(aaCurrentGuide)
        }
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
            if (appContext?.let { AaVideoOptions.read(it).testPattern } == true) {
                diag("AA 测试画面已启用，不接入 CarLife 视频源")
                return
            }
            CarLifeHijack.attach(videoSink, log = { line -> Log.i(TAG, line) })
            Log.i(TAG, "CarLife 源已接入 AapVideoSink (isAttached=${CarLifeHijack.isAttached})")
        }.onFailure { Log.w(TAG, "attach CarLife 源失败", it) }
    }

    /** Persist driving-relevant vehicle sensors only; location data is deliberately omitted. */
    private fun onVehicleSensorBatch(batch: SensorBatch) {
        val details = mutableListOf<String>()
        batch.drivingStatusDataList.lastOrNull()?.let { data ->
            details += "drivingStatus=" +
                if (data.hasStatus()) {
                    "0x${data.status.toString(16)}(${drivingRestrictions(data.status)})"
                } else {
                    "unset"
                }
        }
        batch.speedDataList.lastOrNull()?.let { data ->
            details += "speedE3=" + if (data.hasSpeedE3()) data.speedE3.toString() else "unset"
        }
        batch.gearDataList.lastOrNull()?.let { details += "gear=${it.gear.name}" }
        if (details.isEmpty()) return

        val line = "AA vehicle ${details.joinToString(" ")}"
        val now = SystemClock.elapsedRealtime()
        synchronized(vehicleSensorLock) {
            if (line == lastVehicleSensorLine && now - lastVehicleSensorLogMs < 5_000L) return
            lastVehicleSensorLine = line
            lastVehicleSensorLogMs = now
        }
        diag(line)
        Log.i(TAG, line)
    }

    private fun drivingRestrictions(status: Int): String {
        if (status == 0) return "UNRESTRICTED"
        val known =
            listOf(
                1 to "NO_VIDEO",
                2 to "NO_KEYBOARD_INPUT",
                4 to "NO_VOICE_INPUT",
                8 to "NO_CONFIG",
                16 to "LIMIT_MESSAGE_LEN",
            )
        val labels = known.filter { (bit, _) -> (status and bit) != 0 }.map { it.second }.toMutableList()
        val knownMask = known.fold(0) { mask, entry -> mask or entry.first }
        val unknown = status and knownMask.inv()
        if (unknown != 0) labels += "OTHER=0x${unknown.toString(16)}"
        return labels.joinToString("+").ifEmpty { "UNKNOWN" }
    }

    private class HostListener(
        private val onVideoReady: () -> Unit,
        private val onSensorBatch: (SensorBatch) -> Unit,
    ) : AapSessionHost.Listener {
        /**
         * 车机在服务发现里给出一组固定档位，这里挑一档回 START。
         *
         * 挑选规则见 [AapVideoConfig.choose]；所有档位都落一行 diag——真车第一次接
         * 就是靠这行确认「车机到底报了哪些分辨率」，不看 logcat 也能事后翻。
         */
        override fun chooseVideoConfiguration(
            configs: List<VideoConfiguration>,
            preferred: List<Int>,
        ): Int {
            val index = AapVideoConfig.choose(configs, preferred)
            val table =
                configs.mapIndexed { i, c ->
                    "cfg[$i]=${AapVideoConfig.describe(c)}" + (if (i in preferred) "（车机首选）" else "")
                }
            val line = "AA video 档位 ${configs.size} 个：${table.joinToString(" / ")} → 选 $index"
            Log.i(TAG, line)
            diag(line)
            return index
        }

        override fun onVideoReady(
            channel: VideoChannel,
            config: VideoConfiguration,
        ) {
            // AA 车机分辨率在这里落定：档位 → 像素 → CarLife 98311 + 触摸视图域。
            // 必须赶在 bridge 接源之前做：98311 会重建编码器，新 SPS 由源侧
            // seedCsd 补种（CarLifeHijack 每拿到一组 SPS/PPS 就覆盖一次），
            // 晚于 bridge 只会让车机先按旧尺寸解一帧。
            carVideo = config
            val size = AapVideoConfig.sizeOf(config)
            // 有效区申请（[AaEffectiveSizeOption]）：车机只把 frame−margin 那块当投影画面，
            // 向 CarLife 申请整帧会让它的 UI 按更大的、比例不同的画布排版，再被压进有效区。
            val effective = AaEffectiveSizeOption.enabled
            var placement: Rect? = null
            if (size != null) {
                val content = AapVideoConfig.usableContentSize(config) ?: size
                val wanted = AapVideoConfig.requestSize(config, effective) ?: size
                // 边距均分到两侧（奥迪 508×426 → 左右各 254、上下各 213）。
                // wanted 小于整帧时，sink 会解码 → GL 摆进这块矩形 → 重编 1920×1080；
                // wanted 等于整帧时 placement 为 null，走零转码直通。
                val insetX = (config.widthMargin / 2).coerceAtLeast(0)
                val insetY = (config.heightMargin / 2).coerceAtLeast(0)
                placement =
                    if (wanted.width != size.width || wanted.height != size.height) {
                        Rect(insetX, insetY, insetX + wanted.width, insetY + wanted.height)
                    } else {
                        null
                    }
                // 触摸报文坐标系跟着 CarLife 画布走：画布是有效区，坐标就归一化到有效区。
                // 不设这个值，CarLifeHijack.handleTouch 会因 viewW/viewH=0 直接吞掉触摸
                // ——纯 AA 会话不走 SessionController，历史上没人调过 setViewSize。
                CarLifeHijack.setViewSize(wanted.width, wanted.height)
                // 引擎已按别的尺寸在编码时只有 force 能真正重建；没在编码（client 还没
                // 起来）则只记申请值，等握手时随首条 98311 下发。
                val actual = CarLifeHijack.actualStreamSize
                val force = actual == null || actual.first != wanted.width || actual.second != wanted.height
                // 申请值 == 整帧时才代表「车机画布」，可以落盘给下轮复用；
                // 有效区是投影窗，不是车机屏幕，写进 CarCanvasMemory 会污染下次开机
                // 与 CarPlay 入口的首轮 98311。
                CarLifeHijack.setRequestedResolution(
                    wanted.width,
                    wanted.height,
                    force = force,
                    remember = wanted == size,
                )
                val basis =
                    when {
                        wanted != size -> "有效区"
                        effective -> "整帧·车机未声明边距"
                        else -> "整帧·开关关闭"
                    }
                val line =
                    "AA video start ${size.width}×${size.height}@${AapVideoConfig.fpsOf(config)}" +
                        "（车机边距 ${config.widthMargin}×${config.heightMargin}，有效区 ${content.width}×${content.height}，密度 ${config.density}）" +
                        " → CarLife 98311 申请 ${wanted.width}×${wanted.height}（$basis），force=$force" +
                        "（当前 SPS=${actual?.let { "${it.first}×${it.second}" } ?: "未确认"}）" +
                        "，管线=${placement?.let { "摆位 ${it.left},${it.top}+${it.width()}×${it.height()} → 重编 ${size.width}×${size.height}" } ?: "直通"}"
                Log.i(TAG, line)
                diag(line)
            } else {
                diag("AA video start 档位无法解析：${AapVideoConfig.describe(config)}")
            }
            // bridge 只建一次：它持有 config 态与 buffer 池，focus 切换时重建会丢 config，
            // 而源侧不会重新 seedCsd，导致后续帧全部被 AARE 丢弃。
            val context = appContext ?: return
            val target = size ?: return
            // 触控基准：画布本身就是有效区，触摸按「面板 → 画布」一次归一见 touchDomain。
            loggedTouchDomain = false
            videoSink.attachBridge(
                AapFrameBridge(channel),
                context,
                target.width,
                target.height,
                AapVideoConfig.fpsOf(config),
                placement,
            )
            // AA 独立会话（无 CarPlay host）时，源侧的 attach 两处都在 CarPlay 流程里，
            // 不会触发。这里补上：把 CarLife 劫持帧（App 启动时 prewarm 已缓存 GOP）接进 AA sink。
            onVideoReady()
            armVideoFocusRetry(channel)
        }

        override fun onVideoFocus(projected: Boolean) {
            cancelVideoFocusRetry()
            val line = "AA video focus projected=$projected heard=${host?.video?.focusHeard}"
            diag(line)
            Log.i(TAG, line)
            if (projected) videoSink.requestKeyFrame()
        }

        override fun onKeyFrameNeeded() {
            diag("AA video key frame requested by channel congestion")
            videoSink.requestKeyFrame()
        }

        override fun onSensors(batch: SensorBatch) = onSensorBatch(batch)

        /**
         * 车机声明了富仪表屏（`display_type = CLUSTER`）——这是**第二条视频流**，
         * 和主屏互不影响（见 [AapSessionHost.clusterVideo]）。
         *
         * 我们目前只推主屏画面，所以这里只留一条诊断：真车一插就能确认车机到底有没有
         * 仪表视频能力，不必再靠猜。接上推帧需要单独渲染一屏（导航转向卡 / 正在播放），
         * 那是下一步的事。
         */
        override fun onClusterVideoReady(
            channel: VideoChannel,
            config: VideoConfiguration,
        ) {
            val line = "AA cluster video ready ch=${channel.id} ${AapVideoConfig.describe(config)}（暂不推帧）"
            Log.i(TAG, line)
            diag(line)
        }

        override fun onAudioReady(
            channel: net.prototux.aare.aap.channels.AudioChannel,
            config: AudioConfiguration,
        ) {
            // host 的 audio 列表是共享的 CopyOnWriteArrayList，通过 host 引用读取最新快照。
            val all = AapLinkManager.host?.audioChannels().orEmpty()
            // 媒体/播报按流类型精确绑定，不能两个 sink 抢同一条通道。
            audioSink.attachChannels(all) { it == AudioStreamType.AUDIO_STREAM_MEDIA }
            navAudioSink.attachChannels(all) { it == AudioStreamType.AUDIO_STREAM_GUIDANCE }
            // 车机声明的媒体通道率——首页采样率标签在 AA 会话下读它。
            aaMediaRateHz =
                all
                    .firstOrNull { it.streamType == AudioStreamType.AUDIO_STREAM_MEDIA }
                    ?.config
                    ?.samplingRate
                    ?.takeIf { it > 0 } ?: 0
            // AARE 的 AudioChannel 不自己 START；必须显式触发，否则 CarLife PCM 全被丢弃。
            audioSink.onRecorded()
            navAudioSink.onRecorded()
            val detail =
                "AA audio ready streams=${all.joinToString {
                    "${it.streamType.name}=" +
                        "${it.config?.samplingRate}/${it.config?.numberOfChannels}ch " +
                        "opts=[${it.allConfigs.joinToString { c -> "${c.samplingRate}/${c.numberOfChannels}" }}]"
                }} " +
                    "media=${audioSink.isRunning} nav=${navAudioSink.isRunning}"
            Log.i(TAG, detail)
            diag(detail)
        }

        override fun onAudioUnderflow(channel: net.prototux.aare.aap.channels.AudioChannel) {
            when (channel.streamType) {
                AudioStreamType.AUDIO_STREAM_MEDIA -> audioSink.noteUnderflow()
                AudioStreamType.AUDIO_STREAM_GUIDANCE -> navAudioSink.noteUnderflow()
                else -> Unit
            }
        }

        override fun onInput(report: InputReport) {
            injectTouch(report)
            injectKeys(report)
        }

        override fun onAudioFocus(state: AudioFocusStateType) {
            // 车机收回焦点（来电、切到它自己的音源）时停送 PCM，否则两路声音叠在一起。
            // 只认明确的 LOSS / LOSS_TRANSIENT：DUCK 不衰减（CarLife 侧没有音量控制面）。
            val lost =
                state == AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS ||
                    state == AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS_TRANSIENT
            audioSink.setFocusPaused(lost)
            navAudioSink.setFocusPaused(lost)
            diag("AA audio focus $state → paused=$lost")
            Log.i(TAG, "AA audio focus $state paused=$lost")

            // 2026-12-11 奥迪 MIB3：长按语音键后车机进原生助手，下发
            // GAIN_TRANSIENT_GUIDANCE_ONLY 把媒体焦点锁到「只放导航播报」，媒体 PCM 照推
            // 却听不到声音。原逻辑把这条当「不暂停」就放着不管，于是永久锁死。
            // 兜底：主动重申请 AUDIO_FOCUS_GAIN 把焦点抢回媒体通道；1 秒节流防申请风暴。
            // 受 AaFocusRecoveryOption 门控——关掉即回到改动前的逐字节行为。
            if (
                AaFocusRecoveryOption.enabled &&
                state == AudioFocusStateType.AUDIO_FOCUS_STATE_GAIN_TRANSIENT_GUIDANCE_ONLY
            ) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastFocusRecoveryMs >= FOCUS_RECOVERY_THROTTLE_MS) {
                    lastFocusRecoveryMs = now
                    val sent = host?.requestAudioFocus(AudioFocusRequestType.AUDIO_FOCUS_GAIN) == true
                    val line = "AA focus recovery GUIDANCE_ONLY → 重申请媒体焦点 sent=$sent"
                    diag(line)
                    Log.i(TAG, line)
                }
            }
        }

        override fun onRunning() {
            // 首页只认这个时刻为「连接成功」——CarPlay 的 sessionStarting 与它无关。
            connecting = false
            runningSession = true
            // 晚到的音频通道在 RUNNING 后才 READY，这里再触发一次（startPlayback 幂等）。
            audioSink.onRecorded()
            navAudioSink.onRecorded()
            // 部分车机（HUIG / VW 系）不授予媒体焦点就不放音：RUNNING 后主动申请一次。
            // 没有回执也不阻塞——绝大多数车机直接开始播。
            val audioFocusRequestSent = host?.requestAudioFocus(AudioFocusRequestType.AUDIO_FOCUS_GAIN) == true
            // 车机状态栏电量：只在会话期间上报。
            appContext?.let { ctx ->
                val session = host?.session
                if (session != null) {
                    batteryReporter?.stop()
                    batteryReporter = AapBatteryReporter(ctx).also { it.start(session) }
                }
            }
            // 车机自绘的媒体卡片/仪表：CarLife 媒体信息推过去。
            nowPlaying.start(host?.playback)
            // 仪表/HUD 导航诱导：CarLife 0x10030 或高德，按同一判据二选一。
            startNaviGuide()
            if (BuildConfig.DEBUG) {
                val querySent = host?.requestCarConnectedDevices() == true
                diag("AA car connected-device query sent=$querySent")
            }
            diag("AA session RUNNING audioFocusRequestSent=$audioFocusRequestSent playback=${host?.playback != null}")
            Log.i(TAG, "AA session RUNNING audioFocusRequestSent=$audioFocusRequestSent playback=${host?.playback != null}")
        }

        override fun onClosed(
            reason: String,
            error: Throwable?,
        ) {
            diag("AA session CLOSED reason=$reason error=${error?.javaClass?.simpleName}: ${error?.message}")
            Log.w(TAG, "AA session closed: $reason", error)
            host?.session?.pinRefusal?.fingerprint?.let { sha ->
                appContext?.let { AapHeadUnitTrust.noteRefusal(it, sha) }
                diag("AA head-unit certificate refused sha256=$sha")
            }
            batteryReporter?.stop()
            batteryReporter = null
            nowPlaying.stop()
            stopNaviGuide()
            onHostClosed()
            touchMapper.reset()
            voiceKey.reset()
            loggedTouchDomain = false
            CarLifeHijack.detach()
            videoSink.detachBridge()
            audioSink.detachChannels()
            navAudioSink.detachChannels()
            aaMediaRateHz = 0
        }
    }

    /** 调试按键注入线程（仅 debug 包装配，见 [startKeyInjectWatcher]）。 */
    @Volatile private var keyInjectThread: Thread? = null

    @Volatile private var keyInjectRunning = false

    /** 触控映射器（维护 pointerId→slot 稳定映射，会话重置时清空）。 */
    private val touchMapper = TouchMapper()

    /**
     * 触摸面板声明域与画布的容差：超过它才认定「声明比画布大、坐标其实铺在画布上」。
     *
     * 2026-12-11 实车结论：奥迪 3874 声明 1540×720，而 CarLife 画布（有效区）是 1412×654，
     * 上报坐标峰值只到内容区。声明域只是面板尺寸，不是上报域，详见 [touchDomain]。
     */
    private const val TOUCH_DOMAIN_TOLERANCE_PX = 8

    /** 每轮连接只打一次触摸域诊断（见 [logTouchDomainOnce]）。 */
    @Volatile private var loggedTouchDomain = false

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

    /**
     * 车机物理键 / 旋钮 → CarLife 源。AA 的 keycode 与 Android KeyEvent 同值；
     * 旋钮走 RelativeEvent（keycode + delta），不是 KeyEvent。
     */
    private fun injectKeys(report: InputReport) {
        if (report.hasKeyEvent()) {
            // InputReport.keyEvent 是 repeated Key（不是单个 keycode/down），一帧可带多键。
            for (key in report.keyEvent.keysList) dispatchKey(key.keycode, key.down)
        }
        if (report.hasRelativeEvent()) {
            for (rel in report.relativeEvent.dataList) dispatchKnob(rel.delta)
        }
    }

    /**
     * 单个 keycode 分发到 CarLife 源。
     *
     * 车机 `InputReport` 与 adb 注入（[startKeyInjectWatcher]）共用这一条路径，
     * 保证「注入测出来的行为」与「真车按键」完全一致，不会出现两套分支各说各话。
     */
    private fun dispatchKey(
        keycode: Int,
        down: Boolean,
    ) {
        val mapped = AapKeyMapper.map(keycode)
        if (mapped == null) {
            Log.d(TAG, "AA key unmapped keycode=$keycode")
            return
        }
        val ok =
            when (mapped.kind) {
                AapKeyMapper.Kind.MEDIA ->
                    if (down) CarLifeHijack.sendMediaKey(keycode) else true
                AapKeyMapper.Kind.VOICE -> {
                    // 2026-12-11：走 AA 自己的语音状态机，复用 800ms 兜底（补 0x10066 唤起助手）
                    // 与 PTT 松手后的音频重建；不再按下/松开各发一条裸 VR_START/VR_STOP。
                    if (down) voiceKey.onHidDown("AA key") else voiceKey.onHidUp("AA key")
                    true
                }
                AapKeyMapper.Kind.HARD ->
                    if (down) CarLifeHijack.sendKnobHardKey(mapped.hardKey) else true
            }
        Log.i(TAG, "AA key keycode=$keycode down=$down kind=${mapped.kind} sent=$ok")
    }

    /** 旋钮相对事件分发：正 delta 顺时针，一次多格按 [AapKeyMapper.knobSteps] 的上限截断。 */
    private fun dispatchKnob(delta: Int) {
        val step = AapKeyMapper.knobSteps(delta) ?: return
        var sent = false
        repeat(step.second) { sent = CarLifeHijack.sendKnobHardKey(step.first) || sent }
        Log.i(TAG, "AA knob delta=$delta hardKey=0x%02X sent=$sent".format(step.first))
    }

    /**
     * 调试用按键注入：轮询 `files/aa_key_inject`，执行完立即删除该文件。
     *
     * ## 为什么需要它
     *
     * DHU 只能把 PC 键盘映射成有限几个键（方向键 / 回车 / 返回），方控键、语音键、
     * 旋钮格数这些在 DHU 里按不出来；真车上每验一个键都要重新连一次。这条通道让
     * adb 把任意 keycode 直接喂进**与车机完全相同**的分发路径（[dispatchKey] /
     * [dispatchKnob]），一次写完多个命令、读一次日志就能对完。
     *
     * 用法（debug 包）：
     * ```
     * adb shell "run-as <pkg> sh -c 'cd files && printf \"key 87 down\nkey 87 up\nknob 3\ntouch 400 240 down\ntouch 400 240 up\n\" > aa_key_inject'"
     * ```
     *
     * 支持 `key <keycode> down|up`、`knob <delta>`（正=顺时针）、`touch <x> <y> down|up`。
     * release 包不装配（[BuildConfig.DEBUG] 为 false 时直接返回）。
     */
    private fun startKeyInjectWatcher() {
        if (!BuildConfig.DEBUG) {
            diag("INJECT watcher 跳过：非 debug 包")
            return
        }
        if (keyInjectRunning) return
        val ctx = appContext
        if (ctx == null) {
            diag("INJECT watcher 跳过：appContext 为空（install 尚未调用）")
            return
        }
        keyInjectRunning = true
        diag("INJECT watcher 启动 dir=${ctx.filesDir.absolutePath}/aa_key_inject")
        keyInjectThread =
            Thread {
                val file = java.io.File(ctx.filesDir, "aa_key_inject")
                var tick = 0
                while (keyInjectRunning) {
                    // 注入只是调试辅助：读盘/解析任何异常都不能碰到会话，但要留痕，
                    // 否则 adb 写完没反应时无从判断是「没轮询到」还是「读不了」。
                    try {
                        if (file.exists()) {
                            if (!file.canRead()) {
                                diag("INJECT 文件存在但不可读：${file.absolutePath}")
                                file.delete()
                            } else {
                                val lines = file.readLines()
                                file.delete()
                                lines.forEach { applyInjectCommand(it.trim()) }
                            }
                        }
                    } catch (e: Throwable) {
                        diag("INJECT 轮询异常：${e.javaClass.simpleName}: ${e.message}")
                    }
                    if (++tick % 200 == 0) diag("INJECT 心跳 tick=$tick exists=${file.exists()}")
                    try {
                        Thread.sleep(300)
                    } catch (_: InterruptedException) {
                        diag("INJECT 线程被中断，退出")
                        break
                    }
                }
            }.apply {
                isDaemon = true
                name = "aa-key-inject"
            }
        keyInjectThread?.start()
    }

    /** 解析一行注入命令；未知命令只记 diag，不影响后续行。 */
    private fun applyInjectCommand(line: String) {
        if (line.isEmpty() || line.startsWith("#")) return
        val parts = line.split(WHITESPACE)
        when (parts.firstOrNull()?.lowercase()) {
            "key" -> {
                val code = parts.getOrNull(1)?.toIntOrNull() ?: return diag("INJECT 非法 key 行：$line")
                val down = parts.getOrNull(2)?.lowercase() != "up"
                dispatchKey(code, down)
                diag("INJECT key $code down=$down")
            }
            "knob" -> {
                val delta = parts.getOrNull(1)?.toIntOrNull() ?: return diag("INJECT 非法 knob 行：$line")
                dispatchKnob(delta)
                diag("INJECT knob $delta")
            }
            "touch" -> {
                val x = parts.getOrNull(1)?.toIntOrNull() ?: return diag("INJECT 非法 touch 行：$line")
                val y = parts.getOrNull(2)?.toIntOrNull() ?: return diag("INJECT 非法 touch 行：$line")
                val down = parts.getOrNull(3)?.lowercase() != "up"
                CarLifeHijack.handleTouch(0, x, y, down)
                diag("INJECT touch $x,$y down=$down")
            }
            // navi <icon> <remainMeters> [road...]：走 CarLifeHijack 的真实扇出路径，
            // 与引擎推 0x10030 完全同一条（含 latestNaviNextTurn 与所有监听器）。
            // DHU 不会导航，没有这条命令就无法验证仪表箭头链路。
            "navi" -> {
                val icon = parts.getOrNull(1)?.toIntOrNull() ?: return diag("INJECT 非法 navi 行：$line")
                val remain = parts.getOrNull(2)?.toIntOrNull() ?: 0
                val road = parts.drop(3).joinToString(" ")
                val info =
                    CarLifeNaviNextTurn(
                        action = CarLifeNaviGuide.ACTION_UPDATE,
                        nextTurn = icon,
                        rawNextTurn = 0,
                        roadName = road,
                        totalDistance = remain,
                        remainDistance = remain,
                    )
                CarLifeHijack.injectNaviNextTurn(info)
                diag("INJECT navi icon=$icon remain=${remain}m road=$road")
            }
            "naviend" -> {
                CarLifeHijack.injectNaviNextTurn(
                    CarLifeNaviNextTurn(action = CarLifeNaviGuide.ACTION_END),
                )
                diag("INJECT naviend")
            }
            else -> diag("INJECT 未知命令：$line")
        }
    }

    private fun injectTouch(report: InputReport) {
        if (!report.hasTouchEvent()) return
        val cw = CarLifeHijack.canvasWidthPx
        val ch = CarLifeHijack.canvasHeightPx
        if (cw <= 0 || ch <= 0) return
        // 报文坐标系 = 车机声明的触摸面板像素域（InputSourceService.touchscreen），
        // 但**声明域 ≠ 实际上报域**，见 [touchDomain]。画布（cw×ch）已经是有效区尺寸，
        // 所以这里只做「面板 → 画布」一次归一，不再经过 AA 整帧、也不减整帧边距：
        // 车机的面板就是它的屏幕，屏幕显示的就是有效区，中间那层 1920×1080 只存在于码流里。
        val declared = host?.touchScreenSize()
        val (domainW, domainH) = touchDomain(declared, cw, ch)
        logTouchDomainOnce(declared, domainW to domainH, cw, ch)
        val ev = report.touchEvent
        val points = ev.pointerDataList.map { TouchMapper.Point(it.pointerId, it.x, it.y) }
        val edges = touchMapper.onEvent(ev.action.number, points)
        for (e in edges) {
            CarLifeHijack.handleTouch(e.slot, scaleTo(e.x, domainW, cw), scaleTo(e.y, domainH, ch), e.down)
        }
    }

    /**
     * 触摸归一化基准：面板声明域 → CarLife 画布域。
     *
     * 车机声明的 `touchscreen` 是「面板多大」，不是「上报坐标铺满多大」，两者可能不一致：
     * 奥迪 MIB3 声明 **1540×720**，而实际内容区（= 我们按有效区申请后的画布）是 1412×654，
     * 上报的 x/y 峰值只到内容区尺寸。AADisplay 对同一台车有完全相同的结论：
     * “Audi MIB3 reports a wider touchscreen (e.g. 1540×720) than content (1412×654);
     *  raw coords still span the content pixels (samples peak ≪ touchW).”
     *
     * 按声明域归一 = 把坐标整体放大 9%，再叠加整帧边距偏移，就是「越靠边越偏」的慢性偏移。
     * 因此声明域明显大于画布（超过 [TOUCH_DOMAIN_TOLERANCE_PX]）时一律以画布为域（原样透传）；
     * 其余情况保持历史行为：有声明按声明、没声明按画布。
     */
    private fun touchDomain(
        declared: Pair<Int, Int>?,
        cw: Int,
        ch: Int,
    ): Pair<Int, Int> {
        if (declared == null) return cw to ch
        val w = if (declared.first > cw + TOUCH_DOMAIN_TOLERANCE_PX) cw else declared.first
        val h = if (declared.second > ch + TOUCH_DOMAIN_TOLERANCE_PX) ch else declared.second
        return w to h
    }

    /** 每轮连接只打一行：面板声明多大、实际按多大归一、画布多大。下次实车照这行判。 */
    private fun logTouchDomainOnce(
        declared: Pair<Int, Int>?,
        domain: Pair<Int, Int>,
        cw: Int,
        ch: Int,
    ) {
        if (loggedTouchDomain) return
        loggedTouchDomain = true
        val note =
            when {
                declared == null -> "车机未声明面板，按画布归一"
                declared != domain -> "面板声明大于画布，实际坐标按内容区归一（坐标偏移的根因）"
                else -> "面板声明与画布一致，坐标原样透传"
            }
        val line =
            "AA touch 面板=${declared?.let { "${it.first}×${it.second}" } ?: "未声明"} " +
                "归一=${domain.first}×${domain.second} 画布=${cw}×${ch}（$note）"
        Log.i(TAG, line)
        diag(line)
    }

    /** 触摸面板坐标 → CarLife 画布坐标；同尺寸时原样返回（不引入舍入误差）。 */
    private fun scaleTo(
        v: Int,
        domain: Int,
        canvas: Int,
    ): Int {
        if (domain <= 0 || domain == canvas) return v.coerceIn(0, canvas - 1)
        return (v.toLong() * canvas / domain).toInt().coerceIn(0, canvas - 1)
    }
}
