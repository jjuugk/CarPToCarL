package io.github.shaonialife.carptocar.carplay

import android.content.Context
import android.view.KeyEvent
import io.github.shaonialife.carptocar.MainActivity
import io.github.shaonialife.carptocar.amap.AmapNaviEmission
import io.github.shaonialife.carptocar.amap.AmapNaviSource
import io.github.shaonialife.carptocar.amap.brief
import io.github.shaonialife.carptocar.audio.NavigationDucking
import io.github.shaonialife.carptocar.audio.PhoneMicCapture
import io.github.shaonialife.carptocar.bt.AudioGuardGate
import io.github.shaonialife.carptocar.bt.BtAudioHoldOption
import io.github.shaonialife.carptocar.bt.BtCompatPrefs
import io.github.shaonialife.carptocar.bt.BtHandoffDelayOption
import io.github.shaonialife.carptocar.bt.BtHandoffDelayPolicy
import io.github.shaonialife.carptocar.bt.BtProfiles
import io.github.shaonialife.carptocar.bt.TargetDevicePrefs
import io.github.shaonialife.carptocar.carlife.AmcarMicWriter
import io.github.shaonialife.carptocar.carlife.CarGpsFix
import io.github.shaonialife.carptocar.carlife.CarGpsOption
import io.github.shaonialife.carptocar.buick.B233Identity
import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.carlife.CarLifeLyricChannelOption
import io.github.shaonialife.carptocar.carlife.CarLifeMediaInfo
import io.github.shaonialife.carptocar.carlife.CarLifeModule
import io.github.shaonialife.carptocar.carlife.CarLifeNaviGuide
import io.github.shaonialife.carptocar.carlife.CarLifeProtocol
import io.github.shaonialife.carptocar.carlife.LyricLines
import io.github.shaonialife.carptocar.carlife.VoiceKeyRouter
import io.github.shaonialife.carptocar.carplay.CarPlayModule
import io.github.shaonialife.carptocar.carplay.ProtocolGeneration
import io.github.shaonialife.carptocar.carplay.airplay.AirPlayClient
import io.github.shaonialife.carptocar.carplay.airplay.AirPlayResourceState
import io.github.shaonialife.carptocar.carplay.airplay.AirPlaySessionPolicy
import io.github.shaonialife.carptocar.carplay.airplay.AirPlayTransportOption
import io.github.shaonialife.carptocar.carplay.airplay.AudioFirstOption
import io.github.shaonialife.carptocar.carplay.airplay.CarPlayAudioIntent
import io.github.shaonialife.carptocar.carplay.airplay.CarPlayResourceStreams
import io.github.shaonialife.carptocar.carplay.airplay.ClusterDisplayNegotiation
import io.github.shaonialife.carptocar.carplay.airplay.FreshAuthPolicy
import io.github.shaonialife.carptocar.carplay.airplay.PairVerifyClient
import io.github.shaonialife.carptocar.carplay.airplay.PairingGate
import io.github.shaonialife.carptocar.carplay.airplay.PairingMemory
import io.github.shaonialife.carptocar.carplay.airplay.PostRecordWatch
import io.github.shaonialife.carptocar.carplay.airplay.StreamOrderMemory
import io.github.shaonialife.carptocar.carplay.airplay.VirtualIap2Link
import io.github.shaonialife.carptocar.carplay.bt.BtSessionGate
import io.github.shaonialife.carptocar.carplay.bt.Iap2BluetoothClient
import io.github.shaonialife.carptocar.carplay.bt.Iap2BluetoothServer
import io.github.shaonialife.carptocar.carplay.iap2.AccessoryDeclaration
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkDedupe
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkLargeIdOption
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkProtocolOption
import io.github.shaonialife.carptocar.carplay.iap2.CarPlayNowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.Iap2ArtworkSupport
import io.github.shaonialife.carptocar.carplay.iap2.Iap2MessageIds
import io.github.shaonialife.carptocar.carplay.iap2.Iap2NowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance
import io.github.shaonialife.carptocar.carplay.iap2.Iap2SenderSession
import io.github.shaonialife.carptocar.carplay.iap2.NavCardRefreshOption
import io.github.shaonialife.carptocar.carplay.iap2.NavRefreshGate
import io.github.shaonialife.carptocar.carplay.iap2.NmeaAssembler
import io.github.shaonialife.carptocar.carplay.iap2.NmeaLocation
import io.github.shaonialife.carptocar.carplay.iap2.NowPlayingFireAndForgetOption
import io.github.shaonialife.carptocar.carplay.iap2.NowPlayingSourcePolicy
import io.github.shaonialife.carptocar.carplay.iap2.ReceiverProfile
import io.github.shaonialife.carptocar.carplay.media.audio.AudioCompatExperiment
import io.github.shaonialife.carptocar.carplay.media.audio.AudioProfile
import io.github.shaonialife.carptocar.carplay.media.audio.AudioProfileMemory
import io.github.shaonialife.carptocar.carplay.media.audio.AudioQueueOption
import io.github.shaonialife.carptocar.carplay.media.audio.AudioSender
import io.github.shaonialife.carptocar.carplay.media.audio.AudioTuning
import io.github.shaonialife.carptocar.carplay.media.audio.MicUplink
import io.github.shaonialife.carptocar.carplay.media.video.VideoSender
import io.github.shaonialife.carptocar.carplay.net.AirPlayFeatures
import io.github.shaonialife.carptocar.carplay.net.CarNetworkReadiness
import io.github.shaonialife.carptocar.carplay.net.CarPlayCtrlAdvertiser
import io.github.shaonialife.carptocar.carplay.net.CarPlayServiceBrowser
import io.github.shaonialife.carptocar.carplay.net.HotspotHint
import io.github.shaonialife.carptocar.carplay.net.NetworkMemory
import io.github.shaonialife.carptocar.carplay.net.NetworkReusePolicy
import io.github.shaonialife.carptocar.carplay.net.SilentJoinPolicy
import io.github.shaonialife.carptocar.carplay.net.WifiCarPlayConnector
import io.github.shaonialife.carptocar.carplay.net.WifiJoinGate
import io.github.shaonialife.carptocar.carplay.net.WifiLinkWatchdog
import io.github.shaonialife.carptocar.carplay.net.WifiSavedNetworks
import io.github.shaonialife.carptocar.input.ConsumerKeys
import io.github.shaonialife.carptocar.input.HidDescriptorSummary
import io.github.shaonialife.carptocar.input.KnobHardKeyOption
import io.github.shaonialife.carptocar.input.KnobReports
import io.github.shaonialife.carptocar.input.KnobRouter
import io.github.shaonialife.carptocar.input.MediaKeyRoute
import io.github.shaonialife.carptocar.input.SteeringPhoneButtons
import io.github.shaonialife.carptocar.input.SteeringTouchPad
import io.github.shaonialife.carptocar.input.TouchReports
import io.github.shaonialife.carptocar.input.TouchRouter
import io.github.shaonialife.carptocar.launcher.settings.DisplayPrefs
import io.github.shaonialife.carptocar.media.MediaSessionFallback
import io.github.shaonialife.carptocar.media.MediaSessionsState
import io.github.shaonialife.carptocar.media.NavArtworkIdCache
import io.github.shaonialife.carptocar.media.NavigationDisplay
import io.github.shaonialife.carptocar.media.NavigationIcon
import io.github.shaonialife.carptocar.media.NavigationNowPlaying
import io.github.shaonialife.carptocar.media.NotificationAccess
import io.github.shaonialife.carptocar.net.EndpointHosts
import io.github.shaonialife.carptocar.protocol.Capability
import io.github.shaonialife.carptocar.protocol.Delivery
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.protocol.ProtocolAudit
import io.github.shaonialife.carptocar.protocol.ProtocolEvent
import io.github.shaonialife.carptocar.protocol.ProtocolId
import io.github.shaonialife.carptocar.protocol.ProtocolRegistry
import io.github.shaonialife.carptocar.protocol.SourceRouter
import io.github.shaonialife.carptocar.protocol.media.MirrorVideoSink
import io.github.shaonialife.carptocar.protocol.media.VideoSink
import io.github.shaonialife.carptocar.service.CarPlayService
import io.github.shaonialife.carptocar.service.ProcFreeze
import io.github.shaonialife.carptocar.session.AppStateReporter
import io.github.shaonialife.carptocar.session.AsyncSessionStop
import io.github.shaonialife.carptocar.session.CarNightMode
import io.github.shaonialife.carptocar.session.ConnectionPreflight
import io.github.shaonialife.carptocar.session.ConnectionStageSnapshot
import io.github.shaonialife.carptocar.session.ReconnectGate
import io.github.shaonialife.carptocar.session.SessionAttemptGate
import io.github.shaonialife.carptocar.session.VideoReadyGateOption
import io.github.shaonialife.carptocar.util.Bg
import io.github.shaonialife.carptocar.util.ConnectBudget
import io.github.shaonialife.carptocar.util.ConnectStage
import io.github.shaonialife.carptocar.util.CriticalEvents
import io.github.shaonialife.carptocar.util.DebugFileLog
import io.github.shaonialife.carptocar.util.MicDumpWriter
import io.github.shaonialife.carptocar.util.SessionTrace
import io.github.shaonialife.carptocar.util.SysShell
import io.github.shaonialife.carptocar.video.StreamFps
import io.github.shaonialife.carptocar.video.VideoCanvasMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 传给车机的封面最长边（像素）。
 *
 * 与车机侧 `coverArt` 落盘尺寸一致（源图 600×600 → 存储 500×500、单文件上限 1.08MB）。
 * 按落盘尺寸输出同清晰度下比原图小约 30%，而封面是分块走 iAP2 链路的，每多一字节
 * 都在和视频抢同一条 Wi-Fi。
 */
private const val ARTWORK_MAX_EDGE = 500

/** 封面 JPEG 质量：500px + 85 通常 20~40KB。 */
private const val ARTWORK_QUALITY = 85

/** 封面协议 v2（默认关）的图像上限：600px / 256KB / 质量阶梯 82→70→58→46。 */
private const val ARTWORK_V2_MAX_EDGE = 600
private const val ARTWORK_V2_MAX_BYTES = 256 * 1024
private val ARTWORK_V2_QUALITY_STEPS = listOf(82, 70, 58, 46)

/** 导航封面连续被 CANCEL 的重试上限：真换转向时归零，防止耗尽 1..254 编号空间。 */
private const val NAV_ART_CANCEL_MAX_RETRIES = 3

/**
 * 手机麦开麦后多久内的「引擎语音=0」按陈旧上报忽略。
 *
 * 引擎在会话初期会连报几次 VR=0，若据此停麦，刚开的采集会被立刻收掉。
 */
private const val PHONE_MIC_STALE_MILLIS = 1_000L

/**
 * 进程级会话中枢：**日志缓冲**与**会话管线所有权**的唯一持有者。
 *
 * 背景（2026-10-11 用户实测发现三个连带问题）：投屏管线运行在 MainActivity 派生线程里，
 * 划掉界面（Activity 销毁）后进程被前台服务保活、管线继续跑；但重进应用创建的是**新
 * Activity 实例**——
 *  1. 老线程的日志写进老实例（已销毁）的 UI → 新界面"日志断联"（文件日志实际未断）
 *  2. 「断开连接」操作新实例的新对象 → 老管线无人持有，断不掉
 *  3. 重开连接会建第二套对象 → 双会话风险
 *
 * 本对象把这些状态提升为进程级单例：Activity 只是"挂屏"（订阅日志、转发按钮），
 * 销毁/重建对其无影响。会话逻辑线程通过 [appContext] 运行，不依赖任何 Activity。
 */
object SessionController {
    // ---- 日志缓冲（进程级；Activity 订阅渲染）----

    private val logLock = Any()
    private val logBuilder = StringBuilder()
    private val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** 当前挂屏 Activity 的渲染回调（收到**本条新增日志行**，含时间戳前缀）；Activity onDestroy 时清空。 */
    @Volatile
    var logListener: ((String) -> Unit)? = null

    /** 「监听日志」开关（由 Activity 从偏好读取后同步；关闭时不采集不渲染）。 */
    @Volatile
    var logEnabled: Boolean = true

    @Volatile
    private var appContext: Context? = null

    /**
     * 本轮连接的阶段计时器：进阶段打一行、结束打汇总。
     *
     * 存在的意义是回答「这次连接为什么慢、慢在哪」——旧实现这个答案散落在七个阶段的
     * 各自日志里，只能人工掐时间（2026-11-01 日志 090105：连接 29.7s，音频等 88s）。
     */
    private val connectBudget = ConnectBudget(sink = { line -> appendLog(line) })

    /** WiFi 等待用户操作的窗口（打开 WLAN 开关 / 手动加入热点的轮询上限）。 */
    private const val WLAN_WAIT_TIMEOUT_MS = 120_000L

    /** 加入确认弹窗的应答等待上限（无人应答按中止处理）。 */
    private const val JOIN_DIALOG_TIMEOUT_S = 90L

    /**
     * 空端点（车机声明会发 0x4301 但窗口内未到）的等待上限。
     *
     * 奥迪 MMI 9310 实测 0x4301 晚到 2 分 35 秒——保活窗口必须显著长于它；
     * 超时拆链让 BT 重连循环接管（与旧「8s 拆链」的区别只在窗口长度）。
     */
    private const val PENDING_START_SESSION_WAIT_MS = 5 * 60_000L

    /**
     * 保活期「当前 WiFi 里有没有车机 AirPlay 服务」的探测节奏。
     *
     * 一次探测 = 绑当前 WiFi + 起 8s mDNS + 停。30s 一次的用意是接住「车机是在被点了
     * 之后才把 AirPlay 起起来」的情况（车机侧启动常常晚于蓝牙握手几十秒）。
     */
    private const val PROBE_INTERVAL_MS = 30_000L

    /**
     * CarLife 导航引导心跳周期。DiPlay `BydHudRouteState.STALE_ROUTE_NS` 是 30s，
     * 取 10s 留 3 倍余量：即使某一拍被主线程卡顿/链路忙吞掉，也还有下一拍兜住，
     * 不会在 CarLife 引擎静默期把 HUD 引导误判成「导航结束」清空。
     */
    private const val ROUTE_GUIDANCE_HEARTBEAT_MS = 10_000L

    /** 一次探测等 `_airplay._tcp` 的时长；局域网内 Bonjour 应答通常 <500ms。 */
    private const val PROBE_TIMEOUT_MS = 8_000L

    /** 同一网络里最多探 6 次（≈3 分钟），再多只是刷日志。 */
    private const val PROBE_MAX_TIMES = 6

    /**
     * 「SSID 读不到、但手机确实挂在某条 WiFi 上」时用来标识那条网络的标签。
     *
     * 只在日志与本轮内部流转用，**永远不要拿它去入网**（它不是真 SSID，
     * `joinCarWifiSpecifier` 会一直失败）。配套开关是
     * `onCarPlayEndpoint(..., onCurrentWifi = true)`：告诉交接流程「网络已经绑好了，
     * 别再走加入热点那一段」。
     *
     * 值来自 [NetworkMemory]（那边用它判断「合成端点不能进复用记忆」），单一来源。
     */
    private const val CURRENT_WIFI_LABEL = NetworkMemory.CURRENT_WIFI_LABEL

    /**
     * 等车机 ctrl 邀请的上限（事件驱动，收到即走）。
     * catplay 以邀请为连接触发点；实测邀请在 ctrl 重注册后 ~1.0-1.3s 到达。
     * 车机不发邀请时（旧机型）由「已发现 _airplay._tcp」提前放行，最坏也只等这么久。
     */
    private const val CTRL_INVITE_WAIT_MS = 4_000L

    /**
     * 声明 bit37 的车机等邀请到多久后做一次端点端口探测（2026-11-17 门控降级）。
     * 1.2s 给真会邀请的车机先发邀请的机会；太早探会把「马上就邀请」的车机误判成不发。
     * 探测本身 TCP connect 最长 PROBE_TIMEOUT_MILLIS，所以只做一次、不循环。
     */
    private const val CTRL_FALLBACK_PROBE_FIRST_MS = 1_200L

    /** 端点不完整时等 mDNS 缓存命中：绑网时已开始发现，通常几百毫秒内命中。 */
    private const val ENDPOINT_RESOLVE_WAIT_MS = 3_000L

    /**
     * ctrl 邀请来源地址作为端点候选的时效。
     *
     * 车机换网段/换热点后旧地址就废了，所以只认近期的邀请；同网段判定另由
     * [invitePeerHost] 做（`EndpointHosts.isSameNetwork`）。10 分钟足够覆盖
     * 「一轮连接失败→用户重试」的常见节奏，又不至于把上一次行程的地址拖进来。
     */
    private const val INVITE_PEER_TTL_MS = 10 * 60 * 1000L

    /**
     * 明文 SETUP 被拒后「加密升级」补配对的上限（catplay handle_setup_result 路径）。
     * 只在实际被拒时才走到这里，正常车机零成本；不支持配对的接收端会在
     * pair-setup 收到 404/405/455 后立刻放弃，不会等满这个窗口。
     */
    private const val PAIRING_UPGRADE_WINDOW_MS = 30_000L

    /**
     * 明文会话初始 SETUP 的重试窗口。pre-HomeKit 车机的 AirPlay 端口常在
     * 「用户点车机上的手机图标」后才开放；端口晚开 1~2 秒不该让整轮失败。
     */
    private const val INITIAL_SETUP_WINDOW_MS = 30_000L

    /**
     * 端点已到但手机还没切到车机热点时的等待上限。
     * 覆盖「自动加入（几秒）」与「用户手动加入（常见 10-30s）」两种路径；
     * 超时后明确提示并复位 sessionStarting，不留「永久正在连接」。
     */
    private const val CAR_WIFI_BIND_WAIT_MS = 45_000L

    /**
     * `requestNetwork(WIFI)` 等 onAvailable 的上限（秒）。
     * 用户正在系统设置里手动加入热点时，回调要等关联+DHCP 完成才来，实测可达 10s+。
     * 旧值 5s 会在成功前 116ms 误判失败并放弃整轮会话（见 bindCarWifiAndRegister）。
     */
    private const val WIFI_BIND_WAIT_S = 15L

    /**
     * 热点被动断开后自动重绑的最小间隔（毫秒）。
     *
     * 车机熄火 / 走出范围 / ROM 踢关联都会连发多次 `onLost`，没有闸门就会形成
     * 「重绑→失败→再来一轮」的风暴，而每轮重绑都要 release + requestNetwork，
     * 恰好把正在恢复的关联又打断一次。15 秒 > 一次应用专属网络的关联+DHCP 时间。
     */
    private const val WIFI_REBIND_MIN_INTERVAL_MS = 15_000L

    /**
     * 等应用专属网络（`WifiNetworkSpecifier`）确认框的上限。
     *
     * **必须与车机的等待窗口对齐**：BMW iD9（IDC23）实测在交出 0x4301 后约 27 秒
     * 就拆蓝牙链（2026-10-29，连续 6 轮 25~28s）。旧值 120s 意味着每轮都要白等到
     * 车机先放弃，期间还会叠上下一轮的新请求（旧线程仍在 latch 上转），表现成
     * 「连上就闪退 + 后续越连越连不上」。15s 留出车机窗口内再试一次的余地。
     */
    private const val SPECIFIER_JOIN_TIMEOUT_MS = 15_000L

    /**
     * 入网正式窗口到点后的**宽限**：只继续等，不解绑、不弹失败。
     *
     * 由来（2026-11-07，同机型 HONOR WKL-AN20 + BMW94841 / NBT EVO）：一份能连上的参考
     * 实现日志里「尝试加入 BMW94841 CarPlay 13:05:23.407 → 已绑定 wlan0 13:05:39.136」
     * = **15.73 秒**；而我们对所有车机只等 15 秒。于是每一轮都恰好差最后半秒：
     * 15.0s 判定超时并 `release()`（注销回调 + 解绑进程网络），系统在 15.7s 建好的那条
     * 网络随即被拆掉，现场观感就是「一直卡在加入车机热点」。
     *
     * 20 秒是按该实测值留足余量（覆盖 DHCP 慢、系统确认框晚弹的情况），
     * 对真正的失败（用户点了拒绝、热点不在范围）只是把失败提示推迟 20 秒——
     * [WifiCarPlayConnector.joinCarPlayNetwork] 收到 `onUnavailable` 时**立即**返回，
     * 不会白等这段宽限。
     */
    private const val SPECIFIER_JOIN_GRACE_MS = 20_000L

    /**
     * **建议兜底**窗口：specifier 没进来之后，登记 WiFi 建议、等系统自己把手机连上热点。
     *
     * 只在 specifier 返回 `Unavailable` 后才走这一段——1.0.7 到 1.2.30 一直是用
     * specifier 直接连的（用户实测**不需要点任何东西**：系统对已有授权/关联记录的热点
     * 会静默满足请求），所以快路必须先发。建议通道是给「系统确实要人确认」的机型兜底的，
     * 排在前面会每轮白等这段窗口、把快路挤掉。
     *
     * 12 秒的取值：覆盖参考实现实测 15.73s 里「系统侧关联」那一段，又不至于把失败场景拖太久。
     */
    private const val SUGGESTION_SILENT_WAIT_MS = 12_000L

    /**
     * 建议兜底连续失败多少次后不再白等。
     *
     * 建议未授权时每轮白等 12 秒，连着几轮就会把「车机只等 27 秒」的窗口吃光。
     * 所以给两次机会：第一次登记后系统可能正在弹授权通知，第二次接住刚授权的那一下；
     * 两次都没成，说明这台机器上这条通道不可用，别再耗时间——但**也不弹任何框**。
     */
    private const val SILENT_JOIN_MAX_MISSES = 2

    /**
     * 车机麦克风上行探针（**已关闭**）。
     *
     * 打开后每轮会话：建音频流之前先绑一个本地 UDP 端口，把端口写进主音频 SETUP 的
     * `dataPort`（真 iPhone 要麦就是这个写法，不是另开 `input=true` 的流），
     * 建流成功后由 [MicUplink] 收包、解密、把 PCM 落成 wav 到 `下载/CarPToCarL`。
     *
     * 2026-11-30 实车定谳：这台车机「假接受」输入流（SETUP 回 200 但无 `streamID`、
     * `packets=0`，重复请求还回 500），车机根本不推麦克风。语音输入固定走手机麦
     * （见 [startPhoneMic]），探针不再打开，免得白占一个端口、还让车机多收一份
     * 它并不支持的端口声明。
     */
    private const val MIC_UPLINK_ENABLED = false

    /**
     * 导航播报独立流的 `audioType`（1.2.72 起固定，不提供设置项）。
     *
     * 与 101 AltAudio 配对：真 CarPlay 的导航提示音就走 `type=101 + audioType=default`，
     * 车机自己当提示音处理（要不要压低媒体由它决定）。混音器已删，这条流是导航唯一的出路。
     */
    private const val NAV_AUDIO_TYPE = "default"

    /**
     * 「音频流在 RECORD 之后加入会话」时，是否补发一次 RECORD 把它纳入会话。
     *
     * 标准 AirPlay 语义要求补（1.0.x 起一直如此；2026-10-17 奥迪实测：不补则音频包在发、
     * 采集内容非零，但车机无声）。
     *
     * 2026-11-09 暂时关掉做**单变量实验（P1）**：宝马 G38 / F22 的三份日志
     * （`log-20261109-182418` 三轮 + `log-20261109-171319`）全部是同一形态——
     *
     * ```
     * 音频 SETUP 200 → 「音频流已加入——补发 RECORD」→ RECORD 完成
     *   → 16 / 25 / 36 / 17ms 后车机关控制通道 + 事件通道 EOF → pi 变了（服务重启）
     * ```
     *
     * 三轮全中，`pi` 每轮都变，不是概率问题。这一版只摘掉这一次发送，其余（音频档、
     * MIB3 突发、空态回包、`0xFFFA`）一律不动，所以结论唯一：
     *
     * - 不崩 → 元凶就是这次重发，接着走音频优先（先 SETUP 音频、只 RECORD 一次）；
     * - 仍崩 → 与它无关，回到 `assertModes` 缺失 / 视频先于控制会话。
     *
     * **2026-11-11 恢复（P1 结论已出）**：宝马 MGU-81（vivo V2337A，20:05-20:11 五分工
     * 会话）在「停发 `0xFFFA`」之后全程不崩，而同一次会话里画面正常、音频包 1400kbps
     * 持续在发、采集电平 91%，**车机喇叭一点声音都没有**，且 `controlPort 6011` 全程
     * ICMP 端口不可达（15 个同步包 14 次被拒）——正是「流后不补 RECORD → 接收端给端口
     * 但不排播、也不为这条流开口」的教科书形态。也就是说 P1 的代价（无声）是全局的，
     * 而它要排查的崩溃已经被停发 `0xFFFA` 解决，开关没有继续关着的理由。
     *
     * 恢复后仍需实车确认两件事：① 喇叭出声；② 车机不再在 RECORD 后 16~36ms 关通道。
     * 若 ② 复发 → 说明这台接收端确实受不了「流后补 RECORD」，应转
     * [StreamOrderMemory.Order.AUDIO_FIRST]（一次 RECORD 同时纳入视频+音频），
     * 而不是再把它关掉。
     */
    private const val POST_RECORD_REACTIVATE_ENABLED = true

    /**
     * 「HID 报告映射不到 usage」最多打几条日志。
     *
     * 释放报文每按一次都会来一条（值为 0，已单独静默），但**越界值**只可能出现在
     * 「车机按了我们没声明的键」——正是语音键排查要的证据，限 8 条足够看清是哪个 usage，
     * 又不至于按住不放时刷屏。
     */
    private const val UNKNOWN_CONSUMER_LOG_LIMIT = 8

    /**
     * 旧的「独立 `input=true` 流」探针开关（**已停用**，代码先留着）。
     *
     * 2026-11-08 由 xcertplay 的接收端实现纠正：真 iPhone 不这么要麦，车机很可能不认；
     * 而且它会额外建一条同类型的流，和正常的音频流抢车机资源。新机制见 [MIC_UPLINK_ENABLED]。
     */
    private const val MIC_PROBE_ENABLED = false

    /** 探针启动前的等待：音频流刚建好时车机在做资源仲裁，抢跑会被拒。 */
    private const val MIC_PROBE_DELAY_MS = 12_000L

    /** 每组参数的监听窗口（毫秒）。车机推麦克风是**持续**流的，6 秒足够判断有没有。 */
    private const val MIC_PROBE_LISTEN_MS = 6_000L

    /**
     * 探针参数组合（按 `/info` 输入位图里最像语音的三档排序）。
     *
     * - `speechRecognition` / `0x40`（bit6）/ 24kHz：Siri 档，输入位图 `0x20000040` 里的低位
     * - `telephony` / `0x8000`（PCM48k 立体声）/ 48kHz：通话档，`0x30000050` 含 PCM 位
     * - `default` / `0x8000` / 48kHz：默认档，`0x30000050` 同样含 PCM 位
     * - `compatibility` / `0x40` / 24kHz：兼容档，`0x54`
     */
    private val MIC_PROBE_COMBOS =
        listOf(
            MicProbeCombo("speechRecognition", 1L shl 6, 24_000),
            MicProbeCombo("telephony", 1L shl 15, 48_000),
            MicProbeCombo("default", 1L shl 15, 48_000),
            MicProbeCombo("compatibility", 1L shl 6, 24_000),
        )

    /**
     * 系统确认框路径失败后的自动重试次数与间隔。
     *
     * 旧实现在这里弹「重试 / 打开 WLAN 设置」问用户——车上没人点屏，90 秒后按无人应答
     * 中止。可「点重试」和「自动再试一次」做的事完全一样，唯一区别是要人点。所以改成
     * 自动做，用次数兜住（热点不在范围时不至于无限怼）。
     */
    private const val SPECIFIER_AUTO_RETRY_TIMES = 2
    private const val SPECIFIER_RETRY_GAP_MS = 5_000L

    /**
     * 同 SSID 入网请求的去重窗口（毫秒）。
     *
     * 0x5703 与 0x4301 两条路都会触发入网，且**在同一个瞬间**各发一次（2026-11-02
     * 日志：06.581 / 06.586 两行「以应用专属网络加入」）。`joinCarPlayNetwork` 第一行
     * 就是 `release()`——后发的那次会把先发的请求就地注销，网络回调一起消失，
     * 于是「被动断开自动重绑」失效、本次入网白花 28 秒（15s 超时 + 弹窗重试）。
     * 5 秒只是挡住这种紧挨着的重复，用户手点「重试」走 force 通道不受影响。
     */
    private const val WIFI_JOIN_DEDUPE_MS = 5_000L

    /**
     * 自动重连的唯一预算与互斥（建链失败 / 解冻恢复共用）。
     *
     * 3s 覆盖「刚被拆、马上能重进」，10s 覆盖「车机重启 AirPlay 服务」，30s 覆盖
     * 「端口彻底关掉再开」；三次用完还在失败就是车机侧真坏了（2026-11-02 MBUX：
     * SETUP 回 200 却 7ms 后 FIN），继续怼只会刷屏并把 CarLife 引擎反复踢下线。
     *
     * 以前解冻恢复另有一套 3/6/12/24 秒循环，与本预算叠加成每 10~20 秒一轮的
     * 重连风暴（MGU-81 日志 17:43~17:47）；现在两个触发源都走 [ReconnectGate]。
     */
    private val reconnectGate = ReconnectGate(log = { line -> appendLog(line) })

    /**
     * 「复用网络 ≠ 复用认证」：同一接收端连续两轮没建立起会话，下一轮强制重做认证。
     *
     * 只影响**认证姿态**（是否还按上一次的配对结论跳过 pair-setup），不影响入网顺序，
     * 也不会因此拆掉已经在推流的会话。判据与 [PairingMemory] 同一把 key（见
     * [FreshAuthPolicy] 注释）：两处若各用一套，记忆跳过认证、失败计数却以为在重做，
     * 正好把「失败两次后必须重做」这个兜底吃掉。
     */
    private val freshAuthPolicy = FreshAuthPolicy(FreshAuthPolicy.DEFAULT_FAILURE_THRESHOLD)

    /** 本轮认证归属的接收端 key——成功/失败结算时用它核算连续失败轮次。 */
    @Volatile
    private var authReceiverKey: String? = null

    /**
     * 推流期间收到的 ctrl 邀请计数与时刻（2026-11-03 ID7 实测）。
     *
     * 以前推流中的邀请直接 `return` 丢掉，日志里一个字都没有——ID7 反复断流时
     * 完全看不出车机来过，排障只能靠猜。现在至少记一行，并按下面两条规则处理。
     */
    private var streamingInviteCount = 0
    private var lastStreamingInviteAt = 0L

    /** 只打一次的日志闸：高德接管与「车机不收 0x52xx」各一条，避免每秒刷屏。 */
    private var amapReplacingLogged = false
    private var amapBlockedLogged = false

    /** `0x5201` 的 `0x13` 来源名：让车机与本机日志都能分辨这条诱导是谁给的。 */
    private const val AMAP_NAVI_SOURCE_NAME = "高德地图"

    init {
        CarLifeHijack.onSourceAudioPlayback = ::onSourceAudioPlayback
        // 引擎断开 → 同步清 HUD 的回调必须**进程级常驻**：
        // 以前它挂在 installNowPlayingBridge() 里，那里有 nowPlayingBridgeInstalled
        // 幂等锁（只在 ensure() 跑一次），而 retireSessionResources() 每轮配对起步
        // 都会把回调置 null，结果本轮引擎真断开时上层根本收不到事件（2026-11-22
        // 实装日志：只有 CarLifeHijack 的「控制通道断开」，没有 SessionController
        // 的 EVENT 行，clear 帧没发、10s 心跳还在跑）。这里改成 init 里注册一次，
        // retire 不再摘；跨轮误触发由回调内的 isSessionRunning()/活跃导航守卫挡住。
        CarLifeHijack.onNaviSourceDisconnected = ::onCarLifeNavSourceDisconnected
        // 高德 linksdk 数据源（设置里的「使用手机高德地图获取导航数据」）同样是进程级：
        // 开关打开时它**替换** CarLife 0x10030 成为唯一的仪表导航数据源。
        AmapNaviSource.onEmission = ::onAmapNaviEmission
    }

    /** Activity onCreate 时调用：登记 applicationContext 并创建会话对象（幂等）。 */
    fun ensure(context: Context) {
        appContext = context.applicationContext
        ensureSessionObjects(context.applicationContext)
        CarLifeHijack.navigationNowPlayingEnabled = DisplayPrefs.navigationNowPlaying(context)
        // 封面协议 v2：默认关；打开才启用 SUCCESS 回发 / 15ms 分片泵 / 450ms 心跳等
        // 尚未实车逐项验证的行为，关闭时已通车型报文逐字节不变。
        ArtworkProtocolOption.load(context.applicationContext)
        NowPlayingFireAndForgetOption.load(context.applicationContext)
        ArtworkLargeIdOption.load(context.applicationContext)
        // AirPlay 通道增强：两个独立开关都默认关（KeepAlive 单独可回退）
        AirPlayTransportOption.load(context.applicationContext)
        // 高德数据源：开关打开才绑定（不打开就不碰高德的私有服务，连包都懒得查）。
        AmapNaviSource.configure(context.applicationContext, ::appendLog)
        AmapNaviSource.setEnabled(context.applicationContext, DisplayPrefs.amapNaviSource(context))
        // 主线程调用 shell 的告警（历史上两次真机 ANR 都源于此；HKS 下 logcat 不可读）
        SysShell.violationSink = ::appendLog
        installNowPlayingBridge()
        installAppStateBridge()
        installProtocolModules()
        startMediaWatchdog()
        // 音频自愈：音频流被 stop 掉（发包失败/收尾没建回来）后自动重建，
        // 不必等用户手动「重启一次」或整轮重连（2026-11-21 实车：断一次就永久没声音）
        startAudioSelfHealWatchdog()
        // 监听器没被系统绑上时的兜底（荣耀常态）：自己枚举会话，
        // 媒体键直投不再依赖「服务是否被绑上」。
        MediaSessionFallback.start(context.applicationContext, ::appendLog)
        // 「车机只认苹果设备」兼容模式（默认开，2026-11-08 起）：App 一起来就挂上
        // 占位 SDP 并常开监听——车机是在 discovery/配对阶段就把设备判成「不支持
        // Apple CarPlay」的，等用户点「启动连接」才注册已经晚了。
        // 蓝牙兼容监听是 CarPlay 发现层的一部分：选了 AA 就别再常驻占位 SDP/iAP2 监听，
        // 否则手机面上「正在连接」其实是 CarPlay 的监听线程在转。
        if (LinkRouter.current == LinkProtocol.CARPLAY) {
            startBtCompatWatchdog()
            if (BtCompatPrefs.enabled(context.applicationContext)) applyBtCompat(true)
        } else {
            appendLog("PROTOCOL: 当前为 AA，跳过 CarPlay 蓝牙兼容监听")
        }
    }

    /** 媒体看门狗是否已启动（幂等）。 */
    private var mediaWatchdogStarted = false

    /**
     * 媒体信息看门狗：**通知监听器没被系统绑上时，定时用系统 API 请求重绑**。
     *
     * 为什么需要：重装 APK 后授权还在（`enabled_notification_listeners` 里有本组件），
     * 但系统的「Live notification listeners」里已经没有它——`onListenerConnected`
     * 不来，`MediaSession.metadata` 就恒为 null，车机端歌名整程空白
     * （2026-10-25 实测：`dumpsys notification` Live 段无本组件 → 0x5000 到达时
     * provider 返回 null → 一条 0x5001 都发不出去）。
     *
     * 旧的自动恢复走 `cmd notification disallow/allow`，需要 shell/Shizuku；用户移除
     * Shizuku 后就永久坏掉。这里改用系统公开 API `requestRebind()`，无需任何权限。
     * 连上后拉长到 60s 只看不动，避免无意义调用。
     */
    private fun startMediaWatchdog() {
        if (mediaWatchdogStarted) return
        mediaWatchdogStarted = true
        Thread({
            var attempts = 0
            var hinted = false
            while (true) {
                val connected = NotificationAccess.isConnected
                try {
                    Thread.sleep(if (connected) 60_000L else 8_000L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (NotificationAccess.isConnected) continue
                val context = appContext ?: continue
                attempts++
                NotificationAccess.requestSystemRebind(context, ::appendLog)
                // requestRebind 在荣耀 MagicOS 上不生效（实测：只写日志、系统不动）。
                // 再补一次「组件开关」——它等价于重装 APK 触发的 PACKAGE_CHANGED 重绑，
                // 且改自己的组件不需要任何权限。两招都无效时由 MediaSessionFallback
                // 顶着，用户不需要去设置页手动关开。
                if (attempts == 2) NotificationAccess.toggleComponentForRebind(context, ::appendLog)
                // 3 次（≈24s）仍没绑上：兜底在出数据就只在日志里说明，不再要求用户操作。
                if (!hinted && attempts >= 3) {
                    hinted = true
                    appendLog(
                        if (MediaSessionFallback.isWorking) {
                            "MEDIA: 通知监听器未被系统绑定——已由会话轮询兜底接管" +
                                "（媒体键/播放状态正常，封面可能缺失）"
                        } else {
                            "MEDIA: 通知监听器未被系统绑定，兜底轮询也没拿到会话——" +
                                "请到「设置 → 通知使用权」把本应用关掉再打开一次"
                        },
                    )
                    if (!MediaSessionFallback.isWorking) {
                        uiHintSink?.invoke("车机歌名不显示：请到「设置 → 通知使用权」把本应用关掉再打开")
                    }
                }
            }
        }, "media-watchdog").apply { isDaemon = true }.start()
    }

    // ---- 本机应用态（Speech / PhoneCall）上报 ----

    /**
     * 「本机正在干什么」→ AirPlay `modesChanged.appStates`。
     *
     * 判据与推导都在 [AppStateReporter] 里（可单测）；这里只负责把三个信源接上：
     * 引擎语音会话（CarLife `语音(4)` 模块）、语音会话期间的 TTS、以及通话状态。
     *
     * 为什么以前没做：`appStates` 只把车机 `changeModes` 里的值抄回来再回显，等于全程只报
     * 「车机在干什么」。规范里 `Speech` 的硬要求是「**收音期间所有音频输出必须关闭**」——
     * 我们不报，车机就不会闭嘴，车内音响直接灌进手机麦克风。
     */
    private val appStateReporter =
        AppStateReporter(
            publish = { speech, call -> currentClient?.setOwnAppState(speech, call) },
            log = { line -> appendLog(line) },
        )

    /** 应用态信源是否已经接上（幂等）。 */
    private var appStateBridgeInstalled = false

    private fun installAppStateBridge() {
        if (appStateBridgeInstalled) return
        appStateBridgeInstalled = true
        CarLifeHijack.onVoiceSession = { active ->
            appStateReporter.onEngineVoice(active)
            // 状态机同步引擎 `MD_MODULE_STATUS` 的 VR 模块：VR=1 确认启动并续租，
            // VR=0 视为语音会话结束（只清状态，不补发停止）。
            voiceKey.onEngineVoice(active)
            // 引擎自己退出语音态时，手机麦也要跟着停：`0x10023` 不一定来
            // （18:58 那次语音=0 之后仍写了 70 秒 PCM），再不收就是往 9242 灌废音频。
            // 开麦后 1s 内的「语音=0」按陈旧上报忽略，避免刚起来就被自己关掉。
            if (!active && phoneMic != null && phoneMicAge() >= PHONE_MIC_STALE_MILLIS) {
                Bg.run("phone-mic-stop") { stopPhoneMic() }
            }
        }
        CarLifeHijack.onSpeechAudio = { appStateReporter.onSpeechAudio() }
        // AMcar 车机麦桥：引擎 0x10024/0x10023 才会走到这里，默认无消费者时是空操作。
        CarLifeHijack.onCarMicRequest = { active -> onCarMicRequest(active) }
    }

    /** 协议门面是否已装配进聚合层（幂等）。 */
    private var protocolModulesInstalled = false

    /**
     * 把两个协议门面注册进 [ProtocolRegistry]（幂等，见 [ensure]）。
     *
     * 这是「按协议分模块 + 统一聚合」的接线点：门面不持有状态，能力声明是静态的，
     * 真实动作全部委托回本类已有函数，所以装配前后**行为等价**——
     * 变的只是入口：手写的三段式变成「按 [Capability] 路由」。
     *
     * 已收口：媒体键（→ [consumeMediaKeyByCar]）、语音键（→ [sendVoiceHardKeyOnTouch]）、
     * 触摸（→ `SourceRouter.handleTouch`）、播放意图（→ [applyPlaybackIntent]）。
     * 共同点：上游状态机（`VoiceKeyRouter` 的边沿判定与 PTT 收尾、`TouchRouter` 的槽位分流、
     * `AudioIntent` 的周期登记）都留在原处，只把**判定完的动作**投出来，所以换入口不改时序。
     *
     * **刻意不接：GPS。** `CarGpsFix` 是 CarLife 协议的单位约定（度 / 0.1 米 / 0.01 km/h），
     * 且只有 CarLife 一个消费者。做成通用事件只有两条路：把 CarLife 的单位搬进聚合层
     * （让 protocol 认识 0x18010 的编码约定），或者砍掉 DOP / 卫星数 / UTC 时分秒
     * （引擎会拿到半份快照）。两条都比现状差，所以这条留在 `onCarLocation` 里不动。
     * 将来真有第二种协议要发定位，再按那时的单位差异设计事件体也不迟。
     *
     * 注意：这里**不**把 `start()`/`stop()` 绑到 `CarLifeHijack.prewarm()`/`.stop()`。
     * 门面的生命周期归会话流程管（`ensureSessionObjects` 与会话结束路径），
     * 注册表只负责事件路由，不该顺手拉起或停掉引擎。
     */
    private fun installProtocolModules() {
        if (protocolModulesInstalled) return
        protocolModulesInstalled = true
        ProtocolRegistry.register(
            CarPlayModule(
                onPlaybackIntent = { media, navigation, newMediaIntent ->
                    applyPlaybackIntent(media, navigation, newMediaIntent)
                    true
                },
            ),
        )
        ProtocolRegistry.register(
            CarLifeModule(
                onMediaKey = ::consumeMediaKeyByCar,
                onVoiceKey = { keycode, _ -> sendVoiceHardKeyOnTouch(keycode) },
                onTouch = { down, x, y, slot -> SourceRouter.handleTouch(slot, x, y, down) },
            ),
        )
        appendLog("PROTO: 协议门面已装配 —— ${ProtocolRegistry.all().joinToString { it.id.name }}")
    }

    /** 注册 CarLife 媒体信息 → iAP2 0x5001 的桥接（幂等，见 [ensure]）。 */
    private var nowPlayingBridgeInstalled = false

    private fun installNowPlayingBridge() {
        if (nowPlayingBridgeInstalled) return
        nowPlayingBridgeInstalled = true
        // 首帧后**不再**补发 assertModes + RECORD（2026-11-08，按宝马 fork 的实车结论）。
        //
        // 这段原本是给奥迪 4580 修的（81e75a6「首帧送达后重建屏激活」）：建屏阶段喂过
        // 旧帧或长时间无画面时，屏幕会话可能已进错误态（固件 badFramesThreshold=4），
        // 需要在合法当期帧到达后重新触发一次让屏仲裁。
        //
        // 但宝马 NBT EVO 上这一步是**反向的**：首帧之后重发 RECORD，车机会直接关掉
        // 视频通道（fork 实测：补发即 Broken pipe / 通道关闭）。而宝马的画面对它自己的
        // 建屏时序是够用的，不需要这一脚。
        //
        // 取舍：全局关掉（用户 2026-11-08 决定）。代价是奥迪 4580 那种「连接成功但黑屏」
        // 的老症若复现，需要把下面这段接回去——原始实现见 git show 81e75a6。
        // CarLifeHijack.onVideoSourceRecovered = { ... assertModes(); record() }
        // 数据源 A：CarLife 内置播放器（0x10035）——兜底，仅其内置播放器会推。
        // 逐行歌词也走这条（`artist == "<专辑>-<画家>"`），日志里单独标出来。
        CarLifeHijack.addMediaInfoListener { info ->
            val kind =
                if (LyricLines.isLyricLine(info, CarLifeHijack.mediaInfoSnapshot?.song)) "歌词行" else "歌名"
            appendLog(
                "EVENT: CarLife $kind「${info.song}」→ 补推 iAP2 0x5001 NowPlayingUpdate",
            )
            pushNowPlayingAll()
        }
        // 数据源 B：系统媒体会话（第三方播放器 QQ音乐/网易云等）——主源。
        // 第三方播放器不触发 CarLife 的 0x10035，歌名只能从 MediaSession 拿。
        MediaSessionsState.addListener {
            val np = MediaSessionsState.nowPlaying ?: return@addListener
            appendLog(
                "EVENT: MediaSession 歌名「${np.title ?: "?"}」→ 补推 iAP2 0x5001 NowPlayingUpdate",
            )
            pushNowPlayingAll()
        }
        // 数据源 C：播放位置（引擎每秒一条 0x10036）。必须逐秒补推 0x5001，
        // 否则车机只在换歌那刻收到一次位置，进度条永远停在 0:00。真 iPhone 也按秒推。
        CarLifeHijack.addMediaProgressListener { pushNowPlayingPosition() }

        // 数据源 D：CarLife+ 导航诱导（0x10030）。编码成 Apple iAP2 0x5201/0x5202
        // 后推给车机；是否真发由 Iap2RouteGuidance 按「该链路已订阅 0x5200」决定。
        CarLifeHijack.addNaviNextTurnListener { info ->
            // 监听器是进程级常驻的；会话退役后 CarLife 引擎可能还在推诱导，
            // 这时不能重新激活 iAP2 心跳，否则断链后还有一个 10s 空转节拍。
            if (!isSessionRunning()) return@addNaviNextTurnListener
            // 开关「使用手机高德地图获取导航数据」打开时，仪表只认高德：
            // CarLife 的 0x10030 到此为止，不再编码成 0x5201/0x5202。
            // 这是**替换**语义——两路同时推会让 HUD 箭头互相顶。
            if (AmapNaviSource.isReplacingCarLife()) {
                if (!amapReplacingLogged) {
                    amapReplacingLogged = true
                    appendLog("EVENT: 已切换高德导航数据源 → CarLife 0x10030 不再上仪表（关开关即恢复）")
                }
                return@addNaviNextTurnListener
            }
            val ending = info.action == CarLifeNaviGuide.ACTION_END
            val detail =
                "${CarLifeNaviGuide.actionLabel(info.action)} " +
                    "raw=${info.rawNextTurn} → ${CarLifeNaviGuide.label(info.nextTurn)}" +
                    "(${info.nextTurn}) · ${info.roadName} · " +
                    "${info.remainDistance}m / ${info.totalDistance}m"
            // 车机可收清单明确无 0x52xx 时一律不发送：连订阅应答、主动帧、心跳都不发。
            // 清单未到（null）仍按未知放行，与「清单只能证明有、不能证明没有」的长期判据一致。
            if (Iap2RouteGuidance.blockedByDeclaration()) {
                appendLog(
                    "EVENT: CarLife 导航诱导 $detail → 车机可收清单无 0x52xx" +
                        "（不支持 iAP2 导航引导）→ 明确不发送 0x5201/0x5202，也不启心跳",
                )
                return@addNaviNextTurnListener
            }
            val effect =
                if (ending) "同步补推 iAP2 0x5201 清除帧并停止心跳"
                else "补推 iAP2 0x5201/0x5202 + 启动 10s 心跳"
            appendLog("EVENT: CarLife 导航诱导 $detail → $effect")
            Iap2RouteGuidance.publish(info)
            // 显式结束帧也要当场扇出；不能只停心跳等 DiPlay 30s 兜底清 HUD。
            pushRouteGuidanceAll()
            refreshRouteGuidanceHeartbeat()
        }
        // 数据源 E（引擎断开）在 init 里进程级注册，见 onCarLifeNavSourceDisconnected。
    }

    /**
     * 高德数据源的发送出口（开关打开时唯一一条）。
     *
     * 三条处理与 CarLife 那条刻意保持一致，因为下游是同一个 `Iap2RouteGuidance`：
     * 守声明 → 发布 → 扇出 → 心跳/清除。
     *
     * 与 CarLife 的区别只有来源名：`0x13` 里写「高德地图」而不是「CarLife」，
     * 车机（和事后看日志的人）才能分清这帧是谁给的。
     */
    private fun onAmapNaviEmission(emission: AmapNaviEmission) {
        if (!isSessionRunning()) return
        // 车机可收清单明确无 0x52xx 时一个字节都不发，连心跳都不启（与 CarLife 同判据）。
        if (Iap2RouteGuidance.blockedByDeclaration()) {
            if (!amapBlockedLogged) {
                amapBlockedLogged = true
                appendLog("EVENT: 高德导航诱导 → 车机可收清单无 0x52xx（不支持 iAP2 导航引导）→ 明确不发送")
            }
            return
        }
        when (emission) {
            is AmapNaviEmission.Guide -> {
                appendLog(
                    "EVENT: 高德导航诱导 ${emission.turn.brief()}" +
                        " → 补推 iAP2 0x5201/0x5202 + 启动 10s 心跳",
                )
                Iap2RouteGuidance.publish(emission.turn, sourceName = AMAP_NAVI_SOURCE_NAME)
                pushRouteGuidanceAll()
                refreshRouteGuidanceHeartbeat()
                // 媒体卡片与仪表同一份影子状态：清除帧两侧必然同步，不会「仪表空了卡片还挂着」。
                pushNowPlayingGuide()
            }

            AmapNaviEmission.Clear -> {
                appendLog("EVENT: 高德导航结束 → 同步补推 iAP2 0x5201 清除帧并停止心跳")
                Iap2RouteGuidance.endRoute()
                pushRouteGuidanceAll()
                stopRouteGuidanceHeartbeat()
                // 立刻把媒体卡片交还真实歌曲，不等下一次歌名变化。
                pushNowPlayingGuide()
            }
        }
    }

    /**
     * 媒体卡片（iAP2 `0x5001` NowPlaying 覆盖层）的导航数据源。
     *
     * 三道闸的顺序有意义，不要调换：
     *
     * 1. `navigation_now_playing` 是**总闸**——关着就交还真实媒体，
     *    两个数据源一个都不看。它管的是「要不要用导航占住媒体的显示位置」，
     *    与「导航数据从哪来」是两件事，所以不能因为高德开关开着就绕过它。
     * 2. 高德开关打开时**只认高德**，与仪表链路的替换语义一致。
     *    不这么分流的话，CarLife `0x10030` 会把高德刚写上去的转向顶掉——
     *    这就是文档里说的「两路同时推，箭头互相打架」。
     * 3. 否则回到 CarLife 引擎的 `0x10030`。
     */
    private fun nowPlayingGuide(): NavigationDisplay.Guide? =
        when {
            !CarLifeHijack.navigationNowPlayingEnabled -> null
            AmapNaviSource.isReplacingCarLife() -> AmapNaviSource.currentGuide()
            else -> CarLifeHijack.navigationDisplay()
        }

    private val cardGuideLock = Any()

    /** 卡片上「已生效」的导航版本：窗口内所有 0x5001 都复用它（含箭头图编号）。 */
    @Volatile
    private var frozenCardGuide: NavigationDisplay.Guide? = null

    private var frozenCardGuideAtMs = 0L

    /**
     * 媒体卡片用的导航引导（带刷新间隔，2026-11-25）。
     *
     * `nowPlayingOverride` 是在**每次构造 `0x5001` 时**被调用的，而媒体进度每秒一条
     * `0x10036`（见 [pushNowPlayingPosition]）——所以导航箭头与文案也跟着每秒重取一次，
     * 这条路径原先**完全没有节流**。这里把窗口内的版本冻结住：卡片内容每 N 秒才换一次，
     * 进度条仍由 `0x5001` 自己每秒推进，不受影响。
     *
     * 导航结束（`null`）直通：卡片要立刻退出导航态，不能等窗口。
     */
    private fun nowPlayingGuideForCard(): NavigationDisplay.Guide? {
        val current = nowPlayingGuide()
        val interval = NavCardRefreshOption.intervalMillis
        synchronized(cardGuideLock) {
            val now = android.os.SystemClock.uptimeMillis()
            if (current == null) {
                frozenCardGuide = null
                frozenCardGuideAtMs = now
                return null
            }
            val frozen = frozenCardGuide
            if (interval > 0L && frozen != null && now - frozenCardGuideAtMs < interval) return frozen
            frozenCardGuide = current
            frozenCardGuideAtMs = now
            return current
        }
    }

    /**
     * CarLife+ 引擎控制通道意外断开（非本进程主动停止，例如手机上强杀引擎进程）。
     * 手机端来不及下发 action=3，如果不主动补一帧 clear，车机会一直保留 HUD 引导，
     * 10s 心跳还会继续刷新 DiPlay 的 30s 超时——这是 2026-11-22 实装复现的现象。
     *
     * 这道守卫替代原先「retire 时把回调置 null」的做法：回调本身进程级常驻，
     * 但只有本轮会话还在、且确实发过 CarLife 诱导时才动 iAP2 状态，
     * 防止旧 socket 晚到的断开把新一轮（比如 Apple Maps）的 HUD 清掉。
     */
    private fun onCarLifeNavSourceDisconnected() {
        if (!isSessionRunning() || !Iap2RouteGuidance.hasActiveRoute()) {
            appendLog("EVENT: CarLife+ 引擎断开，但本轮无活跃导航/会话，忽略 clear")
            return
        }
        appendLog("EVENT: CarLife+ 引擎断开 → 同步补推 iAP2 0x5201 清除帧并停止心跳")
        Iap2RouteGuidance.endRoute()
        // clear 帧推进了 sequence，这里立刻扇出到所有已订阅链路（含 WiFi 隧道）。
        pushRouteGuidanceAll()
        stopRouteGuidanceHeartbeat()
    }

    /** 把最新导航引导扇出到三条链路（与 [pushNowPlayingAll] 同样的分发形态）。 */
    private fun pushRouteGuidanceAll() {
        currentClient?.pushRouteGuidance()
        bluetoothServer?.pushRouteGuidance()
        bluetoothClient?.pushRouteGuidance()
    }

    /**
     * 导航心跳节拍。用守护线程 Timer 而不是主线程 Handler：
     * SessionController 是 object，不能在 <clinit> 里碰 `Looper.getMainLooper()`，
     * 否则纯 JVM 单测加载这个类会直接 `Looper not mocked`（2026-11-22 实测）。
     * 真正发送仍由各链路在自己的锁内完成，不会和 200ms 常规拍抢发送锁。
     */
    private val routeGuidanceHeartbeatTimer = Timer("carlife-nav-heartbeat", true)

    @Volatile
    private var routeGuidanceHeartbeatTask: TimerTask? = null

    /** 新诱导重排 10s 计时；结束/断链撤掉待执行节拍。 */
    @Synchronized
    private fun refreshRouteGuidanceHeartbeat() {
        stopRouteGuidanceHeartbeatLocked()
        if (!Iap2RouteGuidance.hasActiveRoute()) return
        val task =
            object : TimerTask() {
                override fun run() {
                    try {
                        if (!Iap2RouteGuidance.hasActiveRoute()) {
                            appendLog("IAPLINK: 导航引导心跳已停止（导航结束或会话退役）")
                            stopRouteGuidanceHeartbeat()
                            return
                        }
                        currentClient?.pushRouteGuidanceHeartbeat()
                        bluetoothServer?.pushRouteGuidanceHeartbeat()
                        bluetoothClient?.pushRouteGuidanceHeartbeat()
                    } catch (t: Throwable) {
                        appendLog("IAPLINK: 导航引导心跳异常，停止本轮心跳：${t.javaClass.simpleName} ${t.message ?: ""}")
                        stopRouteGuidanceHeartbeat()
                    }
                }
            }
        routeGuidanceHeartbeatTask = task
        routeGuidanceHeartbeatTimer.schedule(
            task,
            ROUTE_GUIDANCE_HEARTBEAT_MS,
            ROUTE_GUIDANCE_HEARTBEAT_MS,
        )
    }

    @Synchronized
    private fun stopRouteGuidanceHeartbeat() {
        stopRouteGuidanceHeartbeatLocked()
    }

    private fun stopRouteGuidanceHeartbeatLocked() {
        routeGuidanceHeartbeatTask?.cancel()
        routeGuidanceHeartbeatTask = null
    }

    /** 上次进度补推日志时刻（只影响日志，不影响发包）。 */
    @Volatile
    private var lastPositionLogAtMs = 0L

    /**
     * 只推「播放位置」的 0x5001（约每秒一次）。
     *
     * 与 [pushNowPlayingAll] 的区别：不改内容去重键、不刷每行日志、只走 WiFi 隧道
     * （真车路径）。蓝牙链路只在测试台用，逐秒补推没有意义还添噪音。
     */
    private fun pushNowPlayingPosition() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPositionLogAtMs >= 10_000L) {
            lastPositionLogAtMs = now
            appendLog("CARLIFE: 进度 ${currentElapsedMs()}ms → 静默补推 0x5001（每秒）")
        }
        currentClient?.pushNowPlaying(quiet = true)
    }

    /**
     * 当前播放位置（ms）。
     *
     * 引擎每秒推一条 0x10036，两次之间按墙钟外推（上限 3 秒），进度条连续走、
     * 不会一秒一跳；引擎停推后最多多走 3 秒，不会无限增长。
     */
    private fun currentElapsedMs(): Int {
        val base = CarLifeHijack.latestMediaProgressMs
        val at = CarLifeHijack.latestMediaProgressAtMs
        if (base <= 0 || at <= 0L) return 0
        val drift = (android.os.SystemClock.elapsedRealtime() - at).coerceIn(0L, 3_000L)
        return (base + drift).toInt()
    }

    /**
     * 歌名变化：同时补推 WiFi 隧道（currentClient）与蓝牙链路（server/client）。
     *
     * 去重保护：部分播放器（荣耀音乐等）会把「逐行歌词」写进 MediaSession title，
     * 导致每秒多次内容变化、且同一行会因多触发源（1s 轮询 + 会话回调 + metadata 回调）
     * 重复 publish。这里按 title+artist 去重，只在真正切歌/切歌词行时推一次。
     *
     * **歌词顶替 title 时，去重键必须取 [CarPlayNowPlaying.LyricTrack] 里的真实歌名**，
     * 不能用顶替后的 `np.title`。iAP2 没有歌词字段，歌词只能借 title 出场，于是
     * `np.title` 每行歌词都在变；拿它当键会让下面「歌名没变、只有歌词推进」的分支
     * 永远不成立，每行歌词都走三链路全量推送。宝马 G38 2026-12-02 实车日志就是
     * 这样一秒刷 3 帧全量 0x5001（WiFi + 蓝牙两条），把车机信息打死。符合上游
     * 《无线 CarPlay 专辑封面全链路设计规范》3.4 节：完整曲目更新只用于切歌、
     * 暂停/播放切换、首次订阅，逐行歌词属于「歌名未变」的歌词推进。
     */
    private fun pushNowPlayingAll() {
        // 这里只要去重键，不声明封面编号：真正的 0x5001 由各链路
        // 各自的 provider 构造（隧道带封面、蓝牙不带），这里先编码一遍纯属浪费。
        val np = buildNowPlaying(includeArtwork = false) ?: return
        val lyric = np.lyricTrack?.line
        // 去重键修复只在 8.9.1 新通道启用。老通道（开关关）保持上游原版的
        // title|artist 键，逐字节不变——8.6.8 的歌词来自 0x10035，其 title 本就
        // 是真实歌名，不需要这层修复。
        val key =
            if (CarLifeLyricChannelOption.enabled891) {
                nowPlayingDedupeKey(np)
            } else {
                "${np.title}|${np.artist}"
            }
        val previous = lastPushedNowPlaying.getAndSet(key to lyric)
        if (previous != null && key == previous.first) {
            // 歌名没变、只有歌词推进到下一句：只补 WiFi 隧道那条。
            // 蓝牙链路的订阅端没有歌词语义，为每句歌词再刷两帧只是噪音。
            if (!lyric.isNullOrBlank() && lyric != previous.second) {
                currentClient?.pushNowPlaying(lyricOnly = true)
            }
            return
        }
        currentClient?.pushNowPlaying()
        bluetoothServer?.pushNowPlaying()
        bluetoothClient?.pushNowPlaying()
    }

    /** 媒体回调共用的去重状态：(`title|artist`, 当前歌词行)。歌词推进但歌名不变时靠它补推。 */
    private val lastPushedNowPlaying =
        java.util.concurrent.atomic.AtomicReference<Pair<String, String?>?>()

    /** 上次推到媒体卡片的导航文案（转向+距离+路名），用于去重。 */
    private var lastPushedGuideKey: String? = null

    /**
     * 导航引导变化 → 立刻刷一次媒体卡片（`0x5001`）。
     *
     * **不能复用 [pushNowPlayingAll]**：它按 `title|artist`（真实歌曲）去重，
     * 导航期间歌名没变，调用会直接被挡掉，卡片永远停在上一首歌。
     *
     * 这段是 2026-11-24 实机缺口的补丁：媒体卡片原本只跟随「媒体事件」刷新
     * （歌名变化 / CarLife 0x10036 进度），纯 CarPlay 场景下高德 1Hz 推诱导时
     * 一个 0x5001 都不会发 —— 仪表箭头在动，媒体卡片一动不动。
     */
    private fun pushNowPlayingGuide(force: Boolean = false) {
        // 总闸关着时这条通道不存在，不要制造无意义的发包。
        if (!CarLifeHijack.navigationNowPlayingEnabled) return
        // 影子状态已由 AmapNaviSource.dispatch / CarLifeHuClient 先写入，这里只读。
        val guide = nowPlayingGuide()
        val key = guide?.let { "${it.title}|${it.road}" }
        if (key == lastPushedGuideKey) {
            // 内容没变：之前排过的尾发已经没有意义，撤掉。
            clearPendingGuidePush()
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        navCardGate.intervalMillis = NavCardRefreshOption.intervalMillis
        // 清卡片（guide == null，导航结束）与尾发帧直通，其余按间隔合并。
        if (!navCardGate.shouldEmitNow(now, forced = force || guide == null)) {
            scheduleGuideTailFlush(navCardGate.dueDelayMs(now))
            return
        }
        // **只有真的发出去了才记账**：链路未识别 / displayNowPlaying 为空时 push 返回 false，
        // 那时若同样写 lastPushedGuideKey，后续每秒都会被判成「内容未变」而永久跳过——
        // 现象就是仪表箭头在动、媒体卡片一动不动，日志里连一条 0x5001 都没有
        // （2026-11-24 真机实锤：箭头图与文案都没到车机）。
        if (currentClient?.pushNowPlaying(quiet = true) == true) {
            lastPushedGuideKey = key
            navCardGate.markEmitted(now)
            clearPendingGuidePush()
        }
    }

    /**
     * 媒体卡片导航刷新的节流闸门。
     *
     * 间隔来自 [NavCardRefreshOption]（默认 3 秒，1–15 秒或「不限」），
     * 每次发帧时读一次，改设置立即生效、不必重连。
     */
    private val navCardGate = NavRefreshGate()

    private val navCardLock = Any()

    /** 待执行的尾发任务（与 10s 导航心跳共用同一个 Timer，不额外起线程）。 */
    private var navCardTailTask: TimerTask? = null

    /** 窗口内还有一版没发出去。 */
    @Volatile
    private var navCardPending = false

    /**
     * 排一次媒体卡片尾发。
     *
     * 为什么必须有：`pushNowPlayingGuide` 是**事件驱动**的（CarLife 0x10030 / 高德 1Hz），
     * 窗口内最后一次变化之后如果没人再触发，那一版就永远发不出去——卡片的距离数字
     * 会停在窗口开始那一刻。这里显式定时补发。
     */
    private fun scheduleGuideTailFlush(delayMs: Long) {
        navCardPending = true
        if (delayMs <= 0L) {
            flushPendingGuidePush()
            return
        }
        synchronized(navCardLock) {
            navCardTailTask?.cancel()
            val task =
                object : TimerTask() {
                    override fun run() {
                        try {
                            flushPendingGuidePush()
                        } catch (t: Throwable) {
                            appendLog(
                                "CARD: 导航卡片尾发异常，已丢弃本版：" +
                                    "${t.javaClass.simpleName} ${t.message ?: ""}",
                            )
                        }
                    }
                }
            navCardTailTask = task
            routeGuidanceHeartbeatTimer.schedule(task, delayMs)
        }
    }

    private fun flushPendingGuidePush() {
        synchronized(navCardLock) {
            navCardTailTask = null
            if (!navCardPending) return
            navCardPending = false
        }
        if (!isSessionRunning()) return
        // 重新读一次当前 guide：窗口内它可能又变了几版，这里发的是最新的。
        pushNowPlayingGuide(force = true)
    }

    private fun clearPendingGuidePush() {
        synchronized(navCardLock) {
            navCardTailTask?.cancel()
            navCardTailTask = null
            navCardPending = false
        }
    }

    /**
     * 新一轮连接开始：清掉 0x5001 去重键。
     *
     * 去重键是「上次推过什么」，跨会话保留就是 bug：同一首歌在重连后需要重推一次
     * （接收端重连后是全新会话，之前收到的歌名不算数）。旧实现里 18:26 推过
     * 「真爱假说」后，18:35 重连的整轮会话即使媒体事件触发也会被这行去重静默吞掉
     * ——车机端持续空白，日志里连一行「补推」都没有（2026-10-25 实测）。
     */
    @Synchronized
    fun resetNowPlayingDedupe() {
        lastPushedNowPlaying.set(null)
        // 导航卡片的去重键同理，且原先漏了这一条：上一轮推过的「300 米右转」会吞掉
        // 这一轮完全一样的内容——重连后卡片停在空白，日志里连「补推」都没有。
        lastPushedGuideKey = null
        clearPendingGuidePush()
        navCardGate.reset()
        // 封面同理：新会话是新的车机上下文，编号与缓存都得从头来（车机侧按 id 缓存，
        // 沿用旧 id 会让它直接用缓存、根本不来要图）。
        musicArtwork.reset()
        musicArtworkClient = null
        navigationArtwork = null
        // 指纹表同属「上一轮车机上下文」：新会话的编号空间从 1 重新开始，
        // 留着旧 id 只会让车机按编号去查它根本没有的缓存。
        navigationArtworks.clear()
        navArtworkCancelRetries = 0
        frozenCardGuide = null
        artworkSeq = 0
        lastEncodedSource = null
        lastEncodedBytes = null
        // 「这台车不取封面」是**一轮连接一次**的判断：换链路/换车都可能不一样，重新试。
        Iap2ArtworkSupport.reset()
    }

    // ---- 封面（iAP2 session 12 文件传输）----

    /** 音乐封面预算不随歌词、轮询或传输编号变化；换 AirPlay 会话时重新开始。 */
    private val musicArtwork = ArtworkDedupe { allocateArtworkId(exclude = navigationArtwork?.id ?: 0) }
    private var musicArtworkClient: AirPlayClient? = null

    /**
     * 标识符分配序号 —— **换了 id 车机才会重新要图**（同 id 走它的缓存）。
     * 默认 1..254 循环（HYDRA id=6 实车可用）；[ArtworkLargeIdOption] 打开时改走
     * 规范建议的 128..254（避开车机保留的 0..127）。切换即时生效，下一张新封面起算。
     */
    private var artworkSeq: Int = 0

    /** 导航封面连续被车机 CANCEL 的次数；只有真换箭头/深底开关才归零。 */
    private var navArtworkCancelRetries = 0

    private data class NavigationArtwork(
        val id: Int,
        /** 实际发给车机的字节（原样 PNG 或深底白箭头 JPEG，见 [NavigationIcon.toCardJpeg]）。 */
        val bytes: ByteArray,
        /** 转换前的箭头 PNG：1Hz 复查时只比它，命中就不再解码+重压。 */
        val source: ByteArray,
        /** 编码时「加深色底」开关的状态：开关一变必须换新编号，否则车机会一直用缓存里的旧图。 */
        val darkTile: Boolean,
    )

    @Volatile
    private var navigationArtwork: NavigationArtwork? = null

    /** 12 种箭头 × 深色底开关两种状态 = 24，留一倍余量；真超了整表清空重来。 */
    private val navArtworkCacheMax = 32

    /** 只在 [ensureNavigationArtwork] / [onArtworkCancelled] 的 this 锁内访问。 */
    private val navigationArtworks = NavArtworkIdCache(navArtworkCacheMax)

    @Synchronized
    private fun ensureNavigationArtwork(png: ByteArray): Int {
        // 官方箭头是**纯白透明底 PNG**，浅色媒体卡片上等于隐形。是否转成深底 JPEG
        // 由「转向箭头加深色底」开关决定（默认关：原样发，深色卡片上最好看）。
        val dark = appContext?.let { DisplayPrefs.arrowDarkTile(it) } == true
        val reuse = NavCardRefreshOption.reuseArtwork
        // 「相同图片不换编号」（[NavCardRefreshOption.reuseArtwork]，默认开）：
        // 按**内容指纹**复用编号，而不是只比「最近一张」。只比最近一张有个漏：
        // 转向 A→B→A 时上一张是 B，A 会被再分配一个新编号，车机为同一张图存两份。
        // 12 种形状 × 深色底开关两种状态，最多 24 个编号。
        // 关掉这个开关就每次都分配新编号，车机会重新拉图——用于排查「箭头图不跟着变」，
        // 代价是图片被反复传输。
        val fingerprint = "${if (dark) 1 else 0}#${png.size}#${png.contentHashCode()}"
        if (reuse) {
            navigationArtworks.get(fingerprint)?.let { (id, bytes) ->
                if (navigationArtwork?.source?.contentEquals(png) == false) navArtworkCancelRetries = 0
                navigationArtwork = NavigationArtwork(id, bytes, png, dark)
                return id
            }
        }
        val previous = navigationArtwork
        if (previous != null && previous.darkTile == dark && previous.source.contentEquals(png)) {
            return previous.id
        }
        // 真换了箭头/深底开关：新一轮传输，重试额度重置。CANCEL 后 previous 为 null，
        // 此时不能归零，否则「CANCEL→换 id→又 CANCEL」会无限循环。
        if (previous != null) navArtworkCancelRetries = 0
        val converted = if (dark) NavigationIcon.toCardJpeg(png) else png
        val bytes = if (converted.isEmpty()) png else converted
        val id = allocateArtworkId(exclude = musicArtwork.currentId)
        navigationArtwork = NavigationArtwork(id, bytes, png, dark)
        if (reuse) navigationArtworks.put(fingerprint, id, bytes)
        return id
    }

    // 音乐封面与箭头共享同一个车机编号空间，环回时避开另一张仍保留的图片。
    private fun allocateArtworkId(exclude: Int): Int {
        do {
            artworkSeq = ArtworkLargeIdOption.nextId(artworkSeq)
        } while (artworkSeq == exclude)
        return artworkSeq
    }

    /**
     * 上次编码用的**源图对象**与它的编码结果。
     *
     * 歌词行会把 `title` 每 5~8 秒改一次，但图还是同一张：只要源图是同一个实例，
     * 就直接复用上次的字节，省掉一次 JPEG 压缩（25KB 图压缩一次要几毫秒，
     * 而这发生在媒体事件线程上）。
     */
    private var lastEncodedSource: android.graphics.Bitmap? = null
    private var lastEncodedBytes: ByteArray? = null
    private var lastEncodedV2 = false

    /**
     * 为当前这首歌准备封面，返回本次要声明的 `artworkId`（无封面返回 null）。
     *
     * 必须由 [buildNowPlaying] 调用：它决定 0x5001 里要不要带
     * `media_item_artwork_file_transfer_identifier`。
     *
     * 加锁的理由：[buildNowPlaying] 会被三条线程调（iAP2 节拍、媒体事件、会话线程），
     * 编码本身只要几毫秒，但并发进来会重复编码、并且把 `artworkSeq` 自增两次
     * ——车机就会收到两个连续的 id，前一张图的传输半路被新的顶掉。
     *
     * **同一张图不换编号**（[ArtworkDedupe]）：不看歌名，先看源图实例，再看实际字节，
     * 两条闸挡住——否则每滚一行歌词就重新编码、重新排队一次 25KB 传输（2026-11-15
     * 奥迪 MIB3 实测 2 分钟里 19 次 SETUP、车机 0 次 START）。
     */
    @Synchronized
    private fun ensureArtwork(): Int? {
        val client = currentClient
        if (musicArtworkClient !== client) {
            musicArtwork.reset()
            musicArtworkClient = client
        }
        val art = MediaSessionsState.nowPlaying?.art ?: return null
        val v2 = ArtworkProtocolOption.enabled
        val bytes =
            if (art === lastEncodedSource && v2 == lastEncodedV2) {
                lastEncodedBytes
            } else {
                runCatching { encodeArtwork(art, v2) }
                    .getOrElse {
                        appendLog("ART: 封面编码异常 - ${it.message}")
                        return null
                    }.also {
                        lastEncodedSource = art
                        lastEncodedBytes = it
                        lastEncodedV2 = v2
                    }
            } ?: return null
        val previousId = musicArtwork.currentId
        val id = musicArtwork.offer(bytes) ?: return null
        if (id != previousId) appendLog("ART: 封面就绪 id=$id ${bytes.size}B")
        return id
    }

    /**
     * 车机在文件传输会话上 CANCEL 了封面 id（由 [VirtualIap2Link] 经 [AirPlayClient]
     * 转发，D1 锁外派发）。
     *
     * 链路层不再宣告被取消的编号。如果宿主仍把那个编号当成当前封面，车机就会永久
     * 等一张再也不会来的图（2026-11-29 宝马 G38 实车：CANCEL id=7/9/1 后封面都不再显示）。
     * 重试只换编号并主动补推 0x5001，保留原图和重试计数；用完额度后正常上报歌名、歌词。
     *
     * 来源是导航封面 id 时不碰音乐封面状态，只清导航槽，由导航自身的 1Hz 复查重发。
     */
    private fun onArtworkCancelled(client: AirPlayClient, id: Int) {
        val retry =
            synchronized(this) {
                if (currentClient !== client || client.cancelled) return
                if (navigationArtwork?.id == id) {
                    // 关键：指纹表也必须按编号剔掉。只清当前槽的话，「相同箭头图不重复发送」
                    // 会按旧指纹取回同一个已作废编号，车机认为收过不再来要图，
                    // 屏幕上就一直挂着上一张成功收下的箭头（真车：文字左转、箭头右转）。
                    navigationArtworks.removeId(id)
                    if (navArtworkCancelRetries >= NAV_ART_CANCEL_MAX_RETRIES) {
                        // 真车机若确实反复拒收同一张图，别把 1..254 全烧光：保留当前槽，
                        // 下一次真转向时重试额度归零，那时自然会分配新编号。
                        appendLog(
                            "ART: 导航封面 id=$id 连续被车机 CANCEL $navArtworkCancelRetries 次" +
                                "——停止换编号重传，等下次转向再试",
                        )
                        false
                    } else {
                        navArtworkCancelRetries++
                        navigationArtwork = null
                        appendLog(
                            "ART: 导航封面 id=$id 被车机 CANCEL——清指纹表，下一帧换新编号重发" +
                                "（第 $navArtworkCancelRetries/$NAV_ART_CANCEL_MAX_RETRIES 次）",
                        )
                        true
                    }
                } else {
                    when (musicArtwork.cancel(id)) {
                        ArtworkDedupe.Cancellation.IGNORED -> false
                        ArtworkDedupe.Cancellation.RETRY -> {
                            appendLog("ART: 封面 id=$id 被车机 CANCEL——同一张图换新 id 重传")
                            true
                        }
                        ArtworkDedupe.Cancellation.EXHAUSTED -> {
                            appendLog("ART: 封面 id=$id 被车机 CANCEL——重试额度用完，放弃这张图（歌名照常）")
                            false
                        }
                    }
                }
            }
        // 锁外补推：让 0x5001 带新 id 出去，车机才会重新要图。
        if (retry) {
            client.pushNowPlaying()
            bluetoothServer?.pushNowPlaying()
            bluetoothClient?.pushNowPlaying()
        }
    }

    /**
     * 取系统媒体会话的封面并压成车机要的尺寸。
     *
     * **500 不是随口定的**：车机侧 `coverArt` 配置把落盘尺寸写死在 500×500
     * （源图 600×600 → 存储 500×500，单文件上限 1.08MB）。按 500 输出既不掉清晰度，
     * 又比原图小约 30%——而封面是分块走 iAP2 链路的，每多一字节都在和视频抢带宽。
     *
     * 图源是 [MediaSessionsState]（通知监听已缓存的 Bitmap，最长边已缩到 512 以内），
     * 不做二次网络请求，也不解码本地文件。
     */
    private fun encodeArtwork(
        art: android.graphics.Bitmap,
        v2: Boolean,
    ): ByteArray? {
        if (!v2) {
            val scaled = scaleArtworkForCar(art)
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, ARTWORK_QUALITY, out)
            return out.toByteArray()
        }
        // v2：中心正方形裁剪 + ≤600×600 + 有界质量阶梯（82→70→58→46），
        // 任一级落在 256KB 内即收工；全超则放弃这张图。
        val source =
            if (art.config == android.graphics.Bitmap.Config.HARDWARE) {
                art.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            } else {
                art
            }
        val square = centerSquare(source)
        val scaled = scaleArtworkForCar(square, ARTWORK_V2_MAX_EDGE)
        for (quality in ARTWORK_V2_QUALITY_STEPS) {
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out)
            val bytes = out.toByteArray()
            if (bytes.size <= ARTWORK_V2_MAX_BYTES || quality == ARTWORK_V2_QUALITY_STEPS.last()) {
                return bytes.takeIf { it.size <= ARTWORK_V2_MAX_BYTES }
            }
        }
        return null
    }

    /** 中心正方形裁剪；返回的可能是入参本身（已经是正方形时）。 */
    private fun centerSquare(src: android.graphics.Bitmap): android.graphics.Bitmap {
        val side = minOf(src.width, src.height)
        if (src.width == side && src.height == side) return src
        val left = (src.width - side) / 2
        val top = (src.height - side) / 2
        return android.graphics.Bitmap.createBitmap(src, left, top, side, side)
    }

    /**
     * 缩到最长边 [ARTWORK_MAX_EDGE]。
     *
     * 返回的 Bitmap **可能与入参是同一个**（本来就够小），所以调用方不许 recycle —
     * 那张图是 [MediaSessionsState] 与界面共用的，回收会让音乐卡片直接崩。
     */
    private fun scaleArtworkForCar(src: android.graphics.Bitmap): android.graphics.Bitmap =
        scaleArtworkForCar(src, ARTWORK_MAX_EDGE)

    private fun scaleArtworkForCar(
        src: android.graphics.Bitmap,
        maxEdge: Int,
    ): android.graphics.Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= maxEdge) return src
        val ratio = maxEdge.toFloat() / longest
        val width = (src.width * ratio).toInt().coerceAtLeast(1)
        val height = (src.height * ratio).toInt().coerceAtLeast(1)
        return android.graphics.Bitmap.createScaledBitmap(src, width, height, true)
    }

    /**
     * 合并两个歌名数据源，构造 iAP2 0x5001 载荷。
     *
     * 优先系统媒体会话（覆盖第三方播放器 + CarLife 内置播放器的绝大多数场景），
     * 读不到再退回 CarLife 0x10035 推来的媒体信息；两者皆无返回 null（不响应）。
     *
     * **唯一的例外是 CarLife 的逐行歌词**：iAP2 的 NowPlayingUpdate 没有歌词字段，
     * 歌词只能顶替 title 逐行滚动。但它不能无条件抢（会把荣耀音乐那种「播放器自己
     * 把歌词写进 MediaSession title」的显示打断，表现为标题一秒来回跳），
     * 所以交给 [NowPlayingSourcePolicy] 判三条门：确实是歌词行 / CarLife 还在推 /
     * 两边仍是同一首歌。
     *
     * [includeArtwork]=false 时不声明封面编号：**蓝牙 iAP2 链路还没有文件传输实现**，
     * 声明了编号却不传图，车机会留着封面位一直等（或反复重试同一个 id）。
     */
    private fun buildNowPlaying(includeArtwork: Boolean = true): CarPlayNowPlaying? {
        val session = MediaSessionsState.nowPlaying
        val carLife = CarLifeHijack.mediaInfoSnapshot
        val carLifeLatest = carLife?.latest
        val carLifeBase = carLife?.song
        if (session != null && session.title != null) {
            val now = android.os.SystemClock.uptimeMillis()
            val carLifeAt = carLife?.receivedAtMs ?: 0L
            val lyricTakeover =
                carLifeLatest != null &&
                    NowPlayingSourcePolicy.shouldShowCarLifeLyric(
                        nowMillis = now,
                        lastMediaInfoAtMillis = carLifeAt,
                        latest = carLifeLatest,
                        base = carLifeBase,
                        sessionTitle = session.title,
                        sessionArtist = session.artist,
                    )
            if (lyricTakeover) {
                return carLifeNowPlaying(
                    carLifeLatest,
                    carLifeBase,
                    includeArtwork,
                    mediaSessionPackage = session.pkg,
                    sessionTitle = session.title,
                    sessionArtist = session.artist,
                )
            }
            // 联唱场景：CarLife 只报联唱名单的第一位，普通三条门过不去，
            // 但歌词其实属于当前曲目——歌名仍用 MediaSession 的，歌词单独挂上去。
            val lyricLine =
                if (carLifeLatest != null && carLifeBase != null) {
                    NowPlayingSourcePolicy.lyricForMultipleArtists(
                        nowMillis = now,
                        lastMediaInfoAtMillis = carLifeAt,
                        latest = carLifeLatest,
                        base = carLifeBase,
                        sessionTitle = session.title,
                        sessionArtist = session.artist,
                        sessionDurationMs = session.durationMs,
                    )
                } else {
                    null
                }
            return CarPlayNowPlaying(
                title = session.title,
                artist = session.artist,
                album = session.album?.takeIf { it.isNotBlank() },
                durationMs = session.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                status =
                    if (session.playing) {
                        Iap2NowPlaying.STATUS_PLAYING
                    } else {
                        Iap2NowPlaying.STATUS_PAUSED
                    },
                elapsedMs =
                    session
                        .displayPositionAt(android.os.SystemClock.elapsedRealtime())
                        .coerceAtMost(Int.MAX_VALUE.toLong())
                        .toInt(),
                appName = session.pkg,
                artworkId =
                    if (includeArtwork && !Iap2ArtworkSupport.unsupported) {
                        // 键按**图**算，不按 title 算：播放器把逐行歌词写进 title 时，
                        // 拿 title 当键等于每句歌词换一张封面（见 [ArtworkDedupe]）。
                        ensureArtwork()
                    } else {
                        null
                    },
                itemId = persistentIdOf(carLifeBase?.songId),
                queueCount = carLifeBase?.playlistNum?.takeIf { it > 0 },
                trackNumber = session.trackNumber,
                trackCount = session.trackCount,
                discNumber = session.discNumber,
                genre = session.genre?.takeIf { it.isNotBlank() },
                composer = session.composer?.takeIf { it.isNotBlank() },
                appBundleId = session.pkg,
                appDisplayName = mediaAppLabel(session.pkg),
                lyricTrack =
                    lyricLine?.let {
                        CarPlayNowPlaying.LyricTrack(session.title, session.artist, it)
                    },
            )
        }
        val info = carLifeLatest ?: return null
        return carLifeNowPlaying(info, carLifeBase, includeArtwork)
    }

    /**
     * CarLife 侧（0x10035）的 0x5001 载荷。
     *
     * 歌词行只借它的 `song` 当标题，**画家/专辑/时长一律取真实歌曲那条**——否则车机上
     * 画家一栏会显示 `总有春风为你而来 (女版)-悠禾` 这种拼接串。
     * 封面继续取系统媒体会话的图，不让 CarLife 的歌词行改变封面编号。
     *
     * [sessionTitle]/[sessionArtist] 来自系统媒体会话（CarLife 分支外那层），
     * 用来给歌词分阶段提供一个「真实曲目名」；[mediaSessionPackage] 供订阅了包名的
     * 车机认播放器。
     */
    private fun carLifeNowPlaying(
        info: CarLifeMediaInfo,
        base: CarLifeMediaInfo?,
        includeArtwork: Boolean,
        mediaSessionPackage: String? = null,
        sessionTitle: String? = null,
        sessionArtist: String? = null,
    ): CarPlayNowPlaying {
        val lyric = LyricLines.isLyricLine(info, base)
        val source = if (lyric) base else null
        val artist = source?.artist ?: info.artist
        val album = source?.album ?: info.album
        val duration = source?.duration?.takeIf { it > 0 } ?: info.duration
        val real = source ?: info
        // 只有**归属已校验**的歌词行才挂 lyricTrack：没校验的一律按老路径直接把歌词
        // 当 title 发出去，行为与改动前逐字节一致（宁可保持原样，也不拿未证实的歌词
        // 去顶掉真实歌名）。
        val verified = if (lyric) base?.takeIf { LyricLines.matchesSong(info, it) } else null
        val lyricTrack =
            verified?.let {
                CarPlayNowPlaying.LyricTrack(
                    title = sessionTitle?.takeUnless { s -> s.isBlank() } ?: it.song,
                    artist = sessionArtist?.takeUnless { s -> s.isBlank() } ?: it.artist,
                    line = info.song.takeIf { s -> s.isNotBlank() },
                )
            }
        return CarPlayNowPlaying(
            title = info.song.takeIf { it.isNotBlank() },
            artist = artist.takeIf { it.isNotBlank() },
            album = album.takeIf { it.isNotBlank() },
            durationMs = duration,
            status = Iap2NowPlaying.STATUS_PLAYING, // CarLife 推歌名即视为播放中
            // 必须是真实位置：填 0 时车机「已播放」永远停在 0:00、进度条一动不动。
            elapsedMs = currentElapsedMs(),
            appName = info.source.takeIf { it.isNotBlank() },
            artworkId =
                if (includeArtwork && !Iap2ArtworkSupport.unsupported) {
                    ensureArtwork()
                } else {
                    null
                },
            itemId = persistentIdOf(real.songId),
            queueCount = real.playlistNum.takeIf { it > 0 },
            appBundleId = mediaSessionPackage,
            appDisplayName = mediaAppLabel(mediaSessionPackage),
            lyricTrack = lyricTrack,
        )
    }

    /**
     * CarLife `songId` → `0x5001` 的曲目持久 ID。
     *
     * 数字串直接转；非数字串退化为 32 位无符号哈希（同一条 songId 每次算出来一样，
     * 车机只需「同曲同 ID」）。掩到 32 位是为了不把负号扩成 `0xFFFFFFFF........`，
     * 那种值在车机侧看着像一整个地址空间。
     */
    private fun persistentIdOf(songId: String?): Long? {
        val raw = songId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return raw.toLongOrNull() ?: (raw.hashCode().toLong() and 0xFFFF_FFFFL)
    }

    /** 包名 → 应用可读名（车机媒体卡上显示哪个播放器）。取不到就不发。 */
    private fun mediaAppLabel(packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null
        val pm = appContext?.packageManager ?: return null
        return runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
                .takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /** 追加一行日志：logcat + 文件 + 进程级缓冲 + 挂屏渲染（增量行直送）。任意线程可调。 */
    fun appendLog(message: String) {
        // NUL 会写进日志文件：文本编辑器/文件管理器打不开（Read 工具也会判为二进制），
        // 用户反馈日志时等于白导。0x4301 的定长地址字段曾原样打印出多个 NUL
        // （2026-10-18 实测 216 个），这里替换成可见占位符——顺带让「字符串里有脏字节」
        // 在日志上直接可见，而不是隐形成 InetSocketAddress 的解析失败。
        val clean = if (message.indexOf('\u0000') >= 0) message.replace("\u0000", "␀") else message
        android.util.Log.i("CarPlaySender", clean)
        appContext?.let {
            DebugFileLog
                .append(it, clean)
        }
        if (!logEnabled) return
        val line =
            synchronized(logLock) {
                val stamped = '[' + timestamp.format(Date()) + "] " + clean + '\n'
                logBuilder.append(stamped)
                if (logBuilder.length > 40_000) logBuilder.delete(0, logBuilder.length - 20_000)
                // 关键行另存一份：文件日志会滚动、内存缓冲只留 20k 字符，
                // 而「音频档位/自检/音量」这些一锤定音的行往往在会话开头（见 CriticalEvents）。
                CriticalEvents.note(stamped)
                stamped
            }
        // 增量行直送 UI：此前每行 toString 整个缓冲再 setText 全文，
        // 高频日志（触摸/帧）下是 UI 线程与 GC 的双重放大器
        logListener?.invoke(line)
    }

    fun logText(): String = synchronized(logLock) { logBuilder.toString() }

    /**
     * 派发系统媒体键。桌面音乐卡的按钮与车机/方向盘媒体键（Consumer HID）共用这一路径。
     *
     * 三条路，按顺序：
     * 1. **直投当前活跃音乐会话的 `transportControls`**（不依赖焦点路由，精确命中手机音乐
     *    App，避开 CarPToCarL 自身 AudioTrack 抢占焦点导致的「暂停不生效」）；
     * 2. **只有播放/暂停类**交给 CarLife `0x68008` 硬键（见 [MediaKeyRoute.carLifeHardKeyTakes]）；
     * 3. 回退 `AudioManager` 系统焦点路由（交给持有媒体焦点的音乐 App，**不需要通知使用权**）。
     *
     * **切歌（上一曲/下一曲）绝不能走第 2 条**——1.2.42 把 NEXT/PREVIOUS 也塞进硬键，
     * 方控因此彻底失灵，1.2.57 撤回。硬键在这台车机的引擎上是「写出成功、没有回执」：
     * 2026-11-16 那份日志里 9 次 `CARLIFE: 车机硬键 0x10/0x0F` 之后，没有任何 `0x10035`
     * 媒体信息、没有新的音频格式宣告、PCM 电平也不变。而 [SourceRouter.sendMediaKey]
     * 的返回值只是「socket 写成功」，却被当成「已接管」直接 `return`，把第 3 条——通知
     * 使用权坏掉（`requestRebind` 在某些 ROM 上无效）时**唯一还能用**的那条路——挡死了。
     *
     * 前两步现在住在 [consumeMediaKeyByCar] 里，入口有两条且**互斥**：
     * 装配了协议门面就走 [ProtocolRegistry] 的 FIRST_MATCH 能力路由（CarLifeModule
     * 委托回同一个函数），没装配就直接调本地函数。互斥是为了让同一次按键只被消费一次。
     */
    fun dispatchMediaKey(keyCode: Int) {
        val handled =
            if (ProtocolRegistry.hasConsumer(Capability.MEDIA_KEY)) {
                ProtocolRegistry
                    .route(
                        ProtocolEvent.MediaKey(keyCode = keyCode, from = ProtocolId.SYSTEM),
                        Delivery.FIRST_MATCH,
                    ).handled
            } else {
                consumeMediaKeyByCar(keyCode)
            }
        if (handled) return
        // 回退：无活跃会话 / 动作不受支持时走系统焦点路由
        val ctx = appContext ?: return
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        // 这一行是「按键最终落到哪」的唯一凭据：只有直投与硬键都没接管才会出现。
        // 缺席即代表直投生效；出现且用户仍说没反应，才该去查系统焦点归属。
        appendLog("MEDIA: 直投未生效 → 系统焦点路由 ${MediaKeyRoute.label(keyCode)}")
    }

    /**
     * 媒体键的两级原生消费：先让系统媒体会话直投，再让 CarLife 硬键接管。
     *
     * 这是 [dispatchMediaKey] 第三段兜底之前的全部逻辑，抽出来是为了让
     * 「未装配协议门面的本地路径」与「CarLifeModule 的委托」共用**同一份实现**——
     * 两处各写一遍必然分叉，而这段代码的每一行都对应过一次回归（见 [dispatchMediaKey] 的 KDoc）。
     *
     * @return true 表示已接管，调用方不应再走系统焦点路由。
     */
    private fun consumeMediaKeyByCar(keyCode: Int): Boolean {
        val action = MediaSessionsState.transportActionFor(keyCode)
        if (action >= 0 && MediaSessionsState.dispatchTransport(action)) return true
        return MediaKeyRoute.carLifeHardKeyTakes(keyCode) && SourceRouter.sendMediaKey(keyCode)
    }

    /**
     * 语音键硬键下发。由 [VoiceKeyRouter] 在判定出「起/停识别」后调用，
     * 已经在 `carlife-cmd` 队列线程上——这里不再切线程。
     *
     * **通道（2026-11-30 按用户规格改动）**：`0x68008` 统一走 **touch 通道（9340）**，
     * 不再走 command 通道（7240）。依据同旋钮：开源车机端用 `writeCarlifeTouchMessage`
     * 发硬键，而 command 通道在这台车机上实测「写出成功、引擎零反应」。
     *
     * 与 [dispatchMediaKey] 同一套互斥双路径：装配了协议门面就走 Registry 的
     * FIRST_MATCH（`CarLifeModule.onVoiceKey` 委托回 [sendVoiceHardKeyOnTouch]），
     * 未装配直接调本地函数；两路共用同一份实现，不会重复下发。
     *
     * 日志里的「已入队 / 未入队」只表示是否写进 touch worker 队列，**不代表引擎已接受**；
     * 唯一的凭据是引擎自己回的 `65574 … 语音=1`（见 [CarLifeProtocol.Module]）。
     */
    private fun dispatchVoiceHardKey(keycode: Int) {
        val ok =
            if (ProtocolRegistry.hasConsumer(Capability.VOICE_KEY)) {
                ProtocolRegistry
                    .route(
                        ProtocolEvent.VoiceKey(keyCode = keycode, from = ProtocolId.CARPLAY),
                        Delivery.FIRST_MATCH,
                    ).handled
            } else {
                sendVoiceHardKeyOnTouch(keycode)
            }
        appendLog(
            "CARLIFE: 车机语音键 0x%02X → 0x68008 touch 通道".format(keycode) +
                if (ok) " 已入队" else " 未入队（CarLife 未接管）",
        )
    }

    /** 语音硬键的唯一实现：门面委托与未装配路径都落在这里（touch 通道 9340）。 */
    private fun sendVoiceHardKeyOnTouch(keycode: Int): Boolean =
        SourceRouter.sendVoiceKeyOnTouch(keycode)

    /**
     * 800ms 兜底：`VR_START` 发完没等到引擎 `语音=1` 时补一条 `0x10066`。
     *
     * 与硬键分两条通道是有意的——硬键走 touch（9340），语音控制走 command（7240），
     * 引擎对两条通道的处置不同，互补才能覆盖「硬键被引擎判无效」的历史问题
     * （见 [CarLifeProtocol.HU_VOICE_CONTROL] 注释）。
     */
    private fun sendVoiceControlFallback() {
        val ok =
            SourceRouter.startVoiceControl()
        appendLog(
            "CARLIFE: 语音键 800ms 兜底 0x10066 command=${CarLifeProtocol.VoiceControl.START_COMMAND}" +
                " opt=${CarLifeProtocol.VoiceControl.START_OPT} " +
                if (ok) "已送达（等引擎「语音=1」）" else "未送达——控制通道不可用",
        )
    }

    // ---- 旋钮原生硬键实验（默认关，见 KnobHardKeyOption）----

    /**
     * 旋钮硬键专用单线程池。不复用 [carLifeCommandSender]：那条只有 2 槽 + DiscardOldest，
     * 快速连转时绝大多数格会被丢；旋钮要「每格一次」才能验证引擎是否逐格响应。
     * 这里同样不在收帧线程直接写本地 socket——引擎卡住时会阻塞 iAP2 ACK。
     */
    private val knobHardKeySender =
        java.util.concurrent.ThreadPoolExecutor(
            1,
            1,
            0L,
            java.util.concurrent.TimeUnit.MILLISECONDS,
            java.util.concurrent.LinkedBlockingQueue(64),
            { runnable -> Thread(runnable, "knob-hardkey").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy(),
        )

    /**
     * 旋钮与独立返回键 → CarLife 原生硬键 0x68008。
     *
     * 反编译实证的键码：6=顺时针 / 7=逆时针 / 20=按下确认 / 14=返回。
     * 前两项在 CarLife+ 内部有 `MultiScreenManager.isRemoteAlive()` 前置门——
     * 本 debug 就是用来验证那道门在普通连接下是否已经置位。
     * 发送失败**不回退触摸**：两种动作叠加会让实车日志无法判读。
     */
    private fun dispatchKnobHardKey(keycode: Int) {
        knobHardKeySender.execute {
            // 2026-11-28 定谳：0x68008 是 touch 通道（9340）消息，开源车机端用
            // writeCarlifeTouchMessage 发。此前走 command 通道 socket 写成功但引擎不理，
            // 这正是「已送达却不动」的根因。改走 SourceRouter.sendKnobHardKey（touch 通道）。
            // 不经 sendVoiceHardKey：那条走 command 通道，且会被语音路由截走。
            val ok = SourceRouter.sendKnobHardKey(keycode)
            appendLog(
                "KNOB: 硬键 0x%02X → 0x68008 touch 通道".format(keycode) +
                    if (ok) " 已入队（看焦点是否随 6/7 移动）" else " 未入队（CarLife 未接管）",
            )
        }
    }

    /** 车机定位样本合并器：GGA/RMC/GSA 分条到达，必须拼成一份完整快照再下发。 */
    private val carNmea = NmeaAssembler()

    /** 无定位样本的日志计数（车机 1Hz 推，别刷屏）。 */
    private var carGpsNoFixFrames = 0

    /**
     * CarLife 控制命令（GPS / 语音键）走独立单线程，队列只留 2 条、满了丢最旧的。
     *
     * 为什么不能在收帧线程直接 `send`：那是一笔**本地 socket 写**，一旦 CarLife 引擎
     * 卡住，写会阻塞 iAP2 收帧线程——而 iAP2 控制通道靠「及时回 ACK」续命（漏 ACK
     * 车机 10 秒就关通道）。GPS 每秒一条、语音键一次，都是可丢弃/可延迟的数据，
     * 绝不能让它有能力卡住链路。
     */
    private val carLifeCommandSender =
        java.util.concurrent.ThreadPoolExecutor(
            1,
            1,
            0L,
            java.util.concurrent.TimeUnit.MILLISECONDS,
            java.util.concurrent.ArrayBlockingQueue(2),
            { runnable -> Thread(runnable, "carlife-cmd").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy(),
        )

    /**
     * 车机语音键 → CarLife 语音的状态机。
     *
     * 入口两路：AirPlay 事件通道 `requestSiri`（`2`=按下 / `3`=松开，`1` 预热忽略），
     * 以及 HID 消费页 `0xCF` 兜底；两路都收进同一个 [VoiceKeyRouter]。
     *
     * 2026-11-30 按用户规格：按下立即启动（不再等 500ms）、语音活跃时再按 = 关闭、
     * 松手只在 1.5s～15s 的 PTT 区间才发停止；`0x68008` 走 touch 通道（9340），
     * START 后 800ms 未见引擎 `语音=1` 再补 `0x10066`。
     */
    private val voiceKey =
        VoiceKeyRouter(
            // 这里拿到的已经是「判定完的动作」（VR_START/VR_STOP 硬键码），只负责下发。
            send = { keycode -> carLifeCommandSender.execute { dispatchVoiceHardKey(keycode) } },
            // 800ms 兜底：0x10066 走命令通道，和硬键分两条路。
            sendVoiceControl = {
                carLifeCommandSender.execute { sendVoiceControlFallback() }
            },
            log = ::appendLog,
            onVoiceEnd = {
                // 等助手回答播完再重建音频（不能松手就拆，否则回答被掐掉）。
                audioRestartWorker.execute {
                    Thread.sleep(1_200)
                    if (!appStateReporter.engineVoiceActive()) {
                        restartAudioNow("方控语音键松开——助手回答结束")
                    }
                }
            },
        )

    // ---- 语音麦克风桥（只有手机麦一条路）----

    /** 9242 写回器；引擎请求麦克风时创建。 */
    @Volatile
    private var carMicWriter: AmcarMicWriter? = null

    /**
     * 引擎请求（`0x10024`）/ 结束（`0x10023`）语音麦克风。
     *
     * 2026-11-30 实车定谳，车机麦这条路整体放弃：
     * - AirPlay `input=true` 是**假接受**——5 次 SETUP 全回 200 但没有 `streamID`，
     *   `dataPort` 被换成车机自己的端口，8 秒内 `packets=0`，第 6 次直接 500；
     * - 引擎自己也从不打开录音机——语音态期间 `dumpsys audio` 的 Recording Activity
     *   里没有它一条记录。
     *
     * 所以只保留手机麦：引擎发 `0x10024` → 本机录 16k 单声道 PCM → 按 `0x58001`
     * 写回 9242（复用视频那条连接）。`0x10023` 或引擎「语音=0」都会停麦。
     */
    private fun onCarMicRequest(active: Boolean) {
        if (!active) {
            stopPhoneMic()
            return
        }
        if (connectCancelled) return
        startPhoneMic()
    }

    /** 手机麦顶替的录音源；只在引擎语音态（`0x10024` ~ `0x10023`）之间存活。 */
    private var phoneMic: PhoneMicCapture? = null

    /** 手机麦开麦时刻（[android.os.SystemClock.elapsedRealtime]），用于过滤陈旧「语音=0」。 */
    @Volatile
    private var phoneMicStartedAt = 0L

    /**
     * 手机麦克风就是唯一的语音输入源。
     *
     * 2026-11-30 实车定谳：车机侧不推麦（AirPlay 输入流假接受、`packets=0`），引擎自己
     * 也不开录音机（`dumpsys audio` 无记录），语音态 3.6 秒后自动放弃。既然引擎要的是
     * 「外部 PCM」，那就把手机麦录的 PCM 按 `0x58001` 喂进去——16kHz 单声道 PCM16LE，
     * 20ms/帧。
     *
     * 不依赖 AirPlay 会话：只要 CarLife 引擎在线、9242 写通道能打开就能工作。
     */
    private fun startPhoneMic() {
        if (phoneMic != null) return
        // 开麦前先确认「带 microphone 类型的前台服务」在不在：不在的话进程一退后台，
        // 系统会把录音数据换成全 0（不报错），这正是语音键「有时失灵」的表现。
        appendLog("CAR-MIC: 前台服务状态=${foregroundServiceState()}")
        appContext?.let { ensureForegroundService(it, "语音开麦") }
        val writer =
            carMicWriter ?: CarLifeHijack.openMicWriter(
                closeSocket = { carMicWriter = null },
                failed = { appendLog("CAR-MIC: 语音下游 socket 卡死，手机麦克风随之中止") },
            )?.also { carMicWriter = it }
        if (writer == null) {
            appendLog("CAR-MIC: VR(9242) 写回通道未就绪——手机麦克风无法接入")
            return
        }
        val capture =
            PhoneMicCapture(
                context = appContext,
                onFrame = { pcm -> writer.offer(pcm) },
                log = ::appendLog,
                onError = { reason ->
                    appendLog("CAR-MIC: $reason")
                    // 读线程自己报错时不能在本线程 join 自己（close 会等 300ms），丢到后台收尾。
                    Bg.run("phone-mic-stop") { stopPhoneMic() }
                },
            )
        // 先置录制态再起采：AmcarMicWriter.offer 只收 recording=true 的帧，
        // 顺序反过来会白丢开头几十毫秒（20ms/帧）。
        writer.record(true)
        if (!capture.start()) {
            capture.close()
            writer.record(false)
            return
        }
        phoneMic = capture
        phoneMicStartedAt = android.os.SystemClock.elapsedRealtime()
        appendLog("CAR-MIC: ✓ 手机麦克风已接入 CarLife 9242（0x58001）")
    }

    private fun stopPhoneMic() {
        val capture = phoneMic ?: return
        phoneMic = null
        phoneMicStartedAt = 0L
        capture.close()
        carMicWriter?.record(false)
        appendLog("CAR-MIC: 结束识别——关闭手机麦克风")
    }

    /**
     * 本应用前台服务的当前状态（只用于日志判定）。
     *
     * 录音全 0 时最需要的判据就是它：**服务根本没起来**，还是**起来了但没带 microphone 类型**
     * （[CarPlayService] 会在启动被拒时另行落一行 types）。`getRunningServices` 在新系统上
     * 只返回调用方自己的服务，正好够用。
     */
    @Suppress("DEPRECATION")
    private fun foregroundServiceState(): String {
        val context = appContext ?: return "未知（无 Context）"
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            ?: return "未知（拿不到 ActivityManager）"
        val info =
            runCatching { manager.getRunningServices(Int.MAX_VALUE) }.getOrNull()
                ?.firstOrNull { it.service.className == CarPlayService::class.java.name }
                ?: return "未运行——后台录音会被系统静音"
        return if (info.foreground) "前台运行中 pid=${info.pid}" else "已启动但不在前台 pid=${info.pid}"
    }

    /** 手机麦已开多久；未开时为 [Long.MAX_VALUE]（视为不陈旧）。 */
    private fun phoneMicAge(): Long =
        if (phoneMicStartedAt == 0L) {
            Long.MAX_VALUE
        } else {
            android.os.SystemClock.elapsedRealtime() - phoneMicStartedAt
        }

    /** 会话退役时一并收掉语音麦克风桥（手机麦 + 9242 写通道）。 */
    private fun closeAmcarMicBridge() {
        stopPhoneMic()
        carMicWriter?.close()
        carMicWriter = null
    }

    /**
     * 重启音频专用线程。
     *
     * 不复用 [carLifeCommandSender]：那条队列只有 2 个槽位且丢弃最旧，一次 SETUP+RECORD
     * 可能占几百毫秒，会把用户按下的语音键/切歌命令挤掉。也不占 iAP2 事件线程——那里
     * 卡住会连带 keepAlive 迟到、车机直接撤会话。
     */
    private val audioRestartWorker =
        java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "audio-restart").apply { isDaemon = true }
        }

    /** 车机持有/借用主音频时收到的重启请求：等它归还后再补做重建。 */
    @Volatile
    private var pendingAudioRebuild: String? = null

    /**
     * 车机定位 → CarLife（0x18010 `CarlifeCarGps`）。
     *
     * 开关见 [CarGpsOption]（设置里「使用车机 GPS」，默认开）。关掉后**一个字节都不发**，
     * CarLife 继续用手机自己的定位——这是默认行为，也是开关要能回去的状态。
     *
     * 只有 [NmeaLocation.Fix.hasPosition] 为真才发：车机在地库/隧道里会持续推一条
     * 没有经纬度的样本（奥迪就是 `$PASCD,…,C,D,0,…`，fix=0）。把这种样本发给引擎
     * 会让地图飘到 (0,0)，比不给更糟。
     */
    private fun onCarLocation(sentences: List<String>) {
        if (!CarGpsOption.enabled) return
        for (sentence in sentences) carNmea.feed(sentence)
        val merged = carNmea.snapshot() ?: return
        if (!merged.hasPosition) {
            carGpsNoFixFrames++
            if (carGpsNoFixFrames <= 3 || carGpsNoFixFrames % 60 == 0) {
                appendLog(
                    "GPS: 车机定位样本无经纬度（${merged.source}，fix=${merged.fixQuality}）" +
                        "——本次不发 0x18010，CarLife 继续用手机定位" +
                        if (merged.source == "PASCD") {
                            "（该车机只发 Apple 私有 \$PASCD，实测形态不含坐标）"
                        } else {
                            ""
                        },
                )
            }
            return
        }
        val carFix = toCarGpsFix(merged)
        carLifeCommandSender.execute { CarLifeHijack.sendCarGps(carFix) }
    }

    /** NMEA 快照 → CarLife 的单位约定；UTC 日期缺失时用当前 UTC 补（CarLife 只用来标记时刻）。 */
    private fun toCarGpsFix(fix: NmeaLocation.Fix): CarGpsFix {
        val now = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
        return CarGpsFix(
            latitude = fix.latitude ?: 0.0,
            longitude = fix.longitude ?: 0.0,
            altitudeMeters = fix.altitudeMeters,
            speedKmh = fix.speedKmh,
            headingDeg = fix.headingDeg,
            fixQuality = fix.fixQuality,
            satellitesUsed = fix.satellitesUsed,
            satellitesVisible = maxOf(fix.satellitesVisible, fix.satellitesUsed),
            hdop = fix.hdop,
            pdop = fix.pdop,
            vdop = fix.vdop,
            utcYear = if (fix.utcYear > 0) fix.utcYear else now.year,
            utcMonth = if (fix.utcMonth > 0) fix.utcMonth else now.monthValue,
            utcDay = if (fix.utcDay > 0) fix.utcDay else now.dayOfMonth,
            utcHour = if (fix.utcYear > 0 || fix.utcHour > 0) fix.utcHour else now.hour,
            utcMinute = if (fix.utcYear > 0 || fix.utcMinute > 0) fix.utcMinute else now.minute,
            utcSecond = if (fix.utcYear > 0 || fix.utcSecond > 0) fix.utcSecond else now.second,
        )
    }

    /**
     * 清空进程级日志缓冲（UI 刷新是调用方的事：显式 `renderConsole(logText())`）。
     * 历史上这里靠 `logListener?.invoke("")` 通知 UI——那是「每行全量 setText」时代的
     * 语义；改为增量 appendConsole 后空串等于追加空行，UI 原地不动（「清除按钮点了
     * 没反应」根因，2026-10-16）。不要恢复该调用：空串与真实日志行无法区分。
     */
    fun clearLog() {
        synchronized(logLock) { logBuilder.setLength(0) }
    }

    // ---- 会话对象（进程级所有权；Activity 重建不影响）----

    private var wifiConnector: WifiCarPlayConnector? = null

    /**
     * 当前已绑定到哪个车机热点（bindCarWifiAndRegister 成功后写入）。
     * 端点交接时若已绑定到同一 SSID，跳过二次 bindCurrentWifi——它内部先
     * release() 解绑，会打断刚注册好的 ctrl mDNS 广播并白等系统重连。
     */
    @Volatile
    private var boundCarSsid: String? = null

    /** 本次进程内已就「是否清除系统保存热点」询问过的 SSID（避免重试时重复弹窗）。 */
    private val forgetPromptHandled =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<String>()

    /** WiFi 绑定互斥：auto-join 与端点交接两条路径可能同时绑定同一热点。 */
    private val wifiBindLock = Any()

    /**
     * 「入网请求」互斥与去重（见 [WifiJoinGate] 与 [WIFI_JOIN_DEDUPE_MS]）。
     *
     * 两条路径（0x5703 / 0x4301）会在同一瞬间各发一次入网，而
     * `joinCarPlayNetwork` 第一行就是 `release()`——后发的会把先发的注销掉。
     */
    private val wifiJoinGate = WifiJoinGate(WIFI_JOIN_DEDUPE_MS)

    /**
     * 静默入网（WiFi 建议自动关联）的尝试预算，见 [SilentJoinPolicy]。
     * 建议未授权时每轮会白等，用预算把「白等」限制成最多两次。
     */
    private val silentJoinPolicy = SilentJoinPolicy(SILENT_JOIN_MAX_MISSES)

    /** DCL 双检锁的可发布字段（无 volatile 的双检锁是坏发布——虽然当前仅主线程调用，别留隐患）。 */
    @Volatile
    private var bluetoothServer: Iap2BluetoothServer? = null
    private var bluetoothClient: Iap2BluetoothClient? = null
    private var ctrlAdvertiser: CarPlayCtrlAdvertiser? = null

    /**
     * 蓝牙监听是「兼容模式的常开挂机」而不是「本轮连接拉起来的」。
     *
     * 只影响 [isSessionRunning] 的判定——不能让它冒充「有会话在跑」，
     * 否则 `maybeAutoConnect` 会以为自己已经在连、通知栏会写成「蓝牙已连上车机」。
     * 一旦真有设备连进来（[Iap2BluetoothServer] 的 onPeerConnected）立刻清零。
     */
    @Volatile
    private var idleListening = false

    /**
     * 用户在本轮里**手动断过**（或关掉了开关）：常开监听不再自动复活。
     *
     * 没有这一位的话，「断开」之后 30 秒看门狗又会把监听拉起来——用户明确叫停的东西
     * 自己回来了，车机在旁边时还会重新握手。下一次点「启动连接」或重新打开开关才清。
     */
    @Volatile
    private var compatSuppressed = false
    private var btCompatWatchdogStarted = false

    /**
     * 常驻 `_airplay._tcp` 发现器（对照 catplay 的常驻 Bonjour cache）。
     * 加入热点即开始后台发现，交接端点时地址多半已就绪，不再现查现等。
     */
    private var endpointBrowser: CarPlayServiceBrowser? = null

    @Volatile
    var videoSender: VideoSender? = null

    /**
     * 仪表屏/副屏（Alt Screen）视频发送端：仅当车机声明 `altScreen` 且 `/info displays[]`
     * 提供第二块带 uuid 的屏时存在；与主屏共用同一路 CarLife H.264 帧（见 [videoSink]）。
     */
    @Volatile
    private var clusterVideoSender: VideoSender? = null

    /** 主屏 + 仪表屏扇出：每次调用都取当前字段，会话中替换发送器/开关仪表屏立即生效。 */
    val videoSink: VideoSink = MirrorVideoSink(primary = { videoSender }, mirror = { clusterVideoSender })

    @Volatile
    private var resourceStreams: CarPlayResourceStreams? = null

    // ---- 「显示」运行时生效值（会话建立时快照；英雄卡展示运行时值而非偏好值）----

    /**
     * 本会话目标帧率：车机 `/info displays[0].maxFPS` 有值就跟随，没声明按 60
     * （判定见 [StreamFps]）。会话建立前是 60，SETUP 之后才是最终值。
     */
    @Volatile
    var activeTargetFps: Int = StreamFps.DEFAULT_FPS

    // ---- 本会话分辨率（英雄卡 / 显示卡片展示，均为会话建立时的快照）----

    /** 车机通告的屏幕宽（`/info displays[0].widthPixels`；0 = 还没连过）。 */
    @Volatile
    var activeCarWidth: Int = 0

    /** 车机通告的屏幕高。 */
    @Volatile
    var activeCarHeight: Int = 0

    /**
     * 车机分辨率是否真的来自车机。
     *
     * false = 车机没回 `/info` displays，[activeCarWidth]/[activeCarHeight] 是手机横屏兜底值，
     * UI 必须照实标注——把兜底值当车机参数展示，会让人误判「车机就是竖屏/小屏」。
     */
    @Volatile
    var activeCarResolutionFromCar: Boolean = false

    /** 本会话真正上线的码流宽（直通模式下取 CarLife 引擎实际编码尺寸）。 */
    @Volatile
    var activeStreamWidth: Int = 0

    /** 本会话真正上线的码流高。 */
    @Volatile
    var activeStreamHeight: Int = 0

    @Volatile
    var audioSender: AudioSender? = null

    /**
     * 导航播报的**独立音频流**（**101 AltAudio / `default`**）。
     *
     * 真 CarPlay 的导航提示音就走这条：它是一条独立的 alt audio 通道，车机自己把它当
     * 「导航/提示」类音频，要不要压低媒体由车机决定。1.2.72 把手机侧混音器删掉之后，
     * 9241 的 TTS 只能投这里；这条流建不起来时导航就没有声音（日志会说明原因）。
     *
     * null = 车机没声明 `default` 档（或 SETUP 失败、发送端起不来）。
     *
     * 这条流**不需要额外的 RECORD**：RECORD 激活的是整个会话（空 plist），不是某条流，
     * 所以它刻意在第一次 RECORD **之前** SETUP，一次 RECORD 覆盖两条——宝马车机收到
     * 第二次 RECORD 会关掉自己的 AirPlay 服务（1.2.45 现场结论），这条红线不能碰。
     */
    @Volatile
    var navAudioSender: AudioSender? = null

    /**
     * 导航播报压低状态机。只在 101 导航流真建起来时创建——没有那条流时发 duck
     * 只会把音乐压低、却拿不到导航补偿。会话退役时 close() 保证恢复音量。
     */
    @Volatile
    private var navigationDucking: NavigationDucking? = null

    /** 本会话导航独立流实际用的档位（诊断用；null = 没建）。 */
    @Volatile
    var activeNavAudioProfile: AudioProfile? = null

    /**
     * 车机麦克风上行监听（收包 + 解密 + 落 wav）。
     *
     * 与 [audioSender] 成对存在：端口在音频 SETUP 里声明，所以必须先有 [MicUplink] 才能建流；
     * 流的生命周期与音频流一致（换流/断会话时 stop）。
     */
    @Volatile
    var micUplink: MicUplink? = null

    @Volatile
    var currentClient: AirPlayClient? = null

    /** 通话状态看门狗线程（音频会话期间每秒看一次 AudioManager.mode）。 */
    private var callWatcher: Thread? = null

    /** 当前会话的共享密钥与接收端地址：投影授权晚于连接时，动态补启音频用。 */
    @Volatile
    var currentSharedSecret: ByteArray? = null

    @Volatile
    var currentAudioHost: String? = null

    /** 本次会话是否在车机侧播放声音（2026-10-24 起默认恒 true，不再有开关）。 */
    @Volatile
    var audioEnabledForSession: Boolean = true

    /**
     * 「开启声音（兼容档）」：候选里把非 media 档（compatibility 等）排前面。
     * 2026-10-19 Honda HFT 实测——media 档只声明 44.1k，该车机音频通路只吃得下 48k，
     * 走默认档会「上线几秒后整车机拆链」。
     */
    @Volatile
    var audioPreferCompat: Boolean = false

    /** 本轮真正用上的音频档位（拆链归因与记忆回写用；null = 本次没有音频）。 */
    @Volatile
    private var activeAudioProfile: AudioProfile? = null

    /**
     * 当前媒体音频流的 `streamConnectionID`（0 = 没有/已拆）。
     *
     * 重建音频流时必须**先按这个 id TEARDOWN 旧流**：宝马车机对同一
     * `(type, audioType)` 上的第二条流一律 `400 Bad Request`（1.2.81 现场连按 4 次
     * 「立即重启一次」全是 400），旧流不拆就永远建不起来。
     */
    @Volatile
    private var activeAudioConnectionId: Long = 0L

    /**
     * 当前发给车机的音频档采样率（Hz）；0 = 本次没有音频流。
     *
     * 与 [CarLifeHijack.mediaSourceSampleRate]（引擎输出率）并列显示，可判断有无重采样。
     */
    val activeAudioSampleRate: Int
        get() = activeAudioProfile?.sampleRate ?: 0

    /**
     * 当前音频流是否处在**通话场景**（`audioType=telephony` 档）。
     *
     * 通话与媒体在接收端是两条**不同的输出设备**：车机收到 telephony 档的流才会打开
     * 通话增益与麦克风通路。所以进/出通话都要换一次流，只调音量是没用的。
     */
    @Volatile
    private var audioInCallMode: Boolean = false

    /** 本次通话真正切上的通话档（null = 没切过 / 车机未声明 telephony）。 */
    @Volatile
    private var activeCallProfile: AudioProfile? = null

    /**
     * 已被拒过的通话档键：同一次通话里不重复撞同一档。
     * SETUP 往返最长 8 秒，撞两遍就白等 16 秒——而通话场景本来就只有几十秒。
     */
    @Volatile
    private var rejectedCallProfileKey: String? = null

    /** 音频档位记忆的键（车机身份文本，见 [AirPlayClient.receiverIdentity]）。 */
    @Volatile
    private var activeAudioReceiverKey: String = ""

    /** 音频通道真正开始推流的时刻（uptimeMillis）；0 = 未开始。 */
    @Volatile
    private var activeAudioStartedAt: Long = 0L

    private val audioIntent = CarPlayAudioIntent()

    /**
     * 主音频归属变化 → 起/停音频流（资源流工作线程调用；与通话换档、重建共用对象锁）。
     * @return 此后音频流是否仍在推
     */
    @Synchronized
    private fun applyAudioOwnership(
        context: Context,
        client: AirPlayClient,
        secret: ByteArray?,
        owned: Boolean,
    ): Boolean {
        if (currentClient !== client || client.cancelled) return false
        if (owned) {
            if (audioSender?.isRunning == true) return true
            if (!startAudioChannel(context, client, secret, currentAudioHost)) return false
            // 流在 RECORD 之后加入：补发 RECORD 纳入已激活的会话（见 startAudioChannel 注释）
            if (!client.record()) {
                endClientSession(client, "主音频资源取得后 RECORD 激活失败")
                return false
            }
            onRecordedAll()
            return true
        }
        // 导航借用归还时若正在通话，通话流不拆
        if (audioInCallMode && client.phoneOwnsAudio) return audioSender?.isRunning == true
        navigationDucking?.close()
        navigationDucking = null
        val type = activeCallProfile?.streamType ?: activeAudioProfile?.streamType
        // 导航独立流的类型可能和主音频不同（例如语音档落在 101 上就是 101/100 各一条），
        // 拆链要按各自类型分别 TEARDOWN，漏掉的那条只能等车机自己超时回收。
        val navType = activeNavAudioProfile?.streamType
        audioSender?.stop()
        audioSender = null
        navAudioSender?.stop()
        navAudioSender = null
        activeNavAudioProfile = null
        micUplink?.stop()
        micUplink = null
        activeAudioStartedAt = 0L
        audioInCallMode = false
        activeCallProfile = null
        if (type != null) client.teardownStream(type)
        if (navType != null && navType != type) client.teardownStream(navType)
        appendLog("RESOURCE: 音频传输已退役；主屏状态不变")
        return false
    }

    private fun handleCarAudioTransfer(
        client: AirPlayClient,
        transfer: AirPlayResourceState.CarAudioTransfer,
    ) {
        if (currentClient !== client || client.cancelled) return
        when (
            audioIntent.onCarAudioTransfer(
                transfer,
                MediaSessionsState.nowPlaying?.playing == true,
                inCall = audioInCallMode || isCallMode(currentAudioMode()),
            )
        ) {
            CarPlayAudioIntent.MediaCommand.PAUSE -> {
                appendLog("RESOURCE: 车机接管/静音借用主音频（$transfer）——暂停本机媒体播放")
                // 媒体流待发的 PCM 一并丢掉：静音后不再漏出一截音乐
                audioSender?.clearPcm()
                // 只有临时借用（静音键/原车通话）才给门禁开「超时自恢复」出口：车机常在
                // 100ms 内就把主音频还回来却漏发归还通知，永久拦会让再播一直无声。
                // 永久接管（切原车 FM）保持真让出——否则 PCM 会与车机原生音源双声。
                CarLifeHijack.pauseMediaFromCar(
                    "车机接管/静音借用主音频",
                    autoRelease = transfer == AirPlayResourceState.CarAudioTransfer.BORROWED_CONSTRAINED,
                )
            }

            CarPlayAudioIntent.MediaCommand.RESUME -> {
                appendLog("RESOURCE: 车机归还主音频（解除静音/结束借用）——恢复此前被暂停的媒体播放")
                if (!CarLifeHijack.resumeMediaFromCar("车机解除静音归还主音频")) dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                // 三连击时车机正借用主音频、我们挂起了一次重建：现在接力做掉。
                val pending = pendingAudioRebuild
                if (pending != null) {
                    pendingAudioRebuild = null
                    appendLog("AUDIO: 车机已归还主音频 → 补做挂起的音频流重建（$pending）")
                    audioRestartWorker.execute { restartAudioNow("车机归还后补做（$pending）") }
                }
            }

            CarPlayAudioIntent.MediaCommand.NONE -> {
                if (transfer != AirPlayResourceState.CarAudioTransfer.UNBORROWED_TO_PHONE) {
                    appendLog("RESOURCE: 车机变更主音频归属（$transfer），当前无活跃媒体播放需暂停")
                }
            }
        }
    }

    /**
     * 音频「存活窗口」（ms）：超过它才认为该档位可用。
     * 依据 2026-10-19 实测：拆链发生在音频起流后 6.5s；取 20s 留足车机音频通路初始化
     * 与首个欠载周期的余量。
     */
    private const val AUDIO_PROFILE_PROBE_MS = 20_000L

    /**
     * 音频 SETUP 之前等隧道控制会话（MFi）就绪的上限（ms）。
     *
     * 2026-11-06 实车：抢在 MFi 前发音频，车机 5097ms 才回、期间 MFi 20B/32B 挑战
     * 连续静默；对齐之后（同源项目在 CL39 上）音频 SETUP 往返只有 172ms。
     * 取 6s 覆盖正常的 16B/20B 挑战 + 一次重试；等不到就照发，不能因为音频拖死主链路。
     */
    private const val AUDIO_CONTROL_SESSION_WAIT_MS = 6_000L

    /** 车机没起 AirPlay 服务时「叫醒」的最大次数（每 10s 最多一次，见 AirPlayClient.onPortRefused）。 */
    private const val CARPLAY_WAKE_MAX_TIMES = 3

    /** 两次「叫醒」的最小间隔（ms）：比 AirPlay 端口重试节奏慢，避免把 iAP2 会话喂成噪声。 */
    private const val CARPLAY_WAKE_GAP_MS = 10_000L

    /** 连上后先等这么久再判「没有 CarLife 画面」（给缓存回放/引擎首帧一点时间，正常 <1s）。 */
    private const val NOTICE_FIRST_DELAY_MS = 1_200L

    /** 车机仍然没画面时提示帧的重推间隔（ms）：车机偶尔丢帧，切屏回来也要能看到。 */
    private const val NOTICE_REPEAT_MS = 5_000L

    /** 提示帧最多推这么多次（≈60s），之后交给首帧门与视频看门狗。 */
    private const val NOTICE_MAX_PUSHES = 12

    /** 首帧门判「刚推过提示」的窗口（ms）：窗口内不重复推，避免两套文案互相覆盖。 */
    private const val NOTICE_RECENT_MS = 8_000L

    /**
     * 屏幕接管门等首帧的上限（ms）。
     *
     * 首帧都没送到就交给 first-frame-gate（那里的分类更准），这里不重复报。
     * 个人版（VIVO-CarPlay 0.1）由 20s 放宽到 45s：2026-12-17 宝马车机实测首帧
     * 从 SETUP 到送达 17~18 秒，20s 余量不足，会和首帧门/接管门一起误判「无画面」。
     */
    private const val HANDOVER_FIRST_FRAME_WAIT_MS = 45_000L

    /**
     * 首帧送达后给车机的观察窗（ms）：这段时间内车机若一条事件命令都没有，
     * 就基本可以判定它没把这条流当屏流解码。
     *
     * 12 秒是「正常车机早已回落 forceKeyFrame/changeModes」与「不拖太久才出日志」
     * 的折中；车机自己的 `badFramesThreshold=4`、~4 帧坏帧就会开口要 I 帧，20fps 下
     * 不到 1 秒。
     */
    private const val HANDOVER_QUIET_MS = 12_000L

    /**
     * 通话结束后多久重建音频流（ms）。
     * 车机从「通话」切回「媒体」自身有 1~3 秒的资源仲裁过渡，立刻重建会和它抢音频通路，
     * 取 2.5 秒让车机先把通话通路收干净。
     */
    private const val AUDIO_REBUILD_DELAY_MS = 2_500L

    /** 兼容模式常开监听的复检间隔：监听/占位记录掉了多久之内必须被发现。 */
    private const val BT_COMPAT_REVIVE_MILLIS = 30_000L

    /** 端口探测超时（本机回环 / 车机同网段，都不该慢）。 */
    private const val PROBE_TIMEOUT_MILLIS = 800L

    /**
     * 「邀请先到、端点未就绪」的有效期（ms）。
     *
     * 车机邀请与 0x4301/mDNS 谁先谁后没有保证；超过这个时间还没等到端点，
     * 就当那次邀请已过期，别让上一轮的旧信号误触发新一轮会话。
     */
    private const val PENDING_INVITE_TTL_MS = 30_000L

    /**
     * 会话建立闸门（端点交接 → 配对 → 推流全程只允许一条）。
     *
     * 从裸 `AtomicBoolean` 换成记账的 [SessionAttemptGate]：编号、来源、耗时、被拦次数
     * 都进日志。以前只有一句「已有会话在处理中」，卡住时完全看不出是哪一轮、
     * 从哪儿来、跑了多久（2026-11-11 别克那几晚全是靠这个「猜」）。
     */
    private val attemptGate = SessionAttemptGate(log = { line -> appendLog(line) })

    /** 是否有会话正在处理中（对外语义不变：Activity / 靠近触发用它避免重复启动）。 */
    val sessionStarting: Boolean get() = attemptGate.isActive

    /**
     * 会话收尾的唯一执行者。
     *
     * 断开（主线程）、通知栏动作、BT 链路关闭（BT 线程）、车机要求重建（Bg 线程）
     * 会同时要求收尾；并发拆解会让「新一代刚绑好的 WiFi 被上一代的 release 拆掉」，
     * 日志里表现为「连上了又没了」。这里让第一个请求者执行，其余并掉。
     */
    private val sessionStop = AsyncSessionStop(log = { line -> appendLog(line) })
    private val sessionLifecycleLock = Any()
    private val connectionAttempt = AtomicInteger(0)

    private fun ownsAttempt(attempt: Int): Boolean = connectionAttempt.get() == attempt && !connectCancelled

    private fun requireAttempt(attempt: Int) {
        if (!ownsAttempt(attempt)) throw InterruptedException("连接轮次已取消或替换")
    }

    private fun releaseAttempt(attempt: Int) {
        synchronized(sessionLifecycleLock) {
            if (connectionAttempt.get() != attempt) return
            attemptGate.end("启动流程结束 generation=$attempt")
        }
    }

    private fun endClientSession(
        client: AirPlayClient,
        reason: String,
        attributeAudio: Boolean = false,
    ) {
        synchronized(sessionLifecycleLock) {
            if (currentClient !== client) return
            val wasEstablished = client.wasSessionEstablished
            val settledAuthKey = authReceiverKey
            authReceiverKey = null
            if (attributeAudio) attributeAudioTeardown()
            videoSessionEnded = true
            phaseHint = "CarPlay 会话已结束：$reason"
            connectionAttempt.incrementAndGet()
            currentClient = null
            client.cancelled = true
            client.close()
            // 旋钮的锚点是「上一笔真触摸的位置」，跨会话残留会让新会话的第一次转动
            // 落在上轮的用户停手处；顺手把积压动作丢掉（此时已经没有触摸通道可走）。
            KnobRouter.reset()
            // 硬键按钮位的边沿状态同理：跨会话残留会让新会话第一帧误判成「刚按下」。
            lastKnobPressed = false
            lastKnobBackPressed = false
            // 挂起的「等车机归还后重启音频」属于上一轮会话，不能带进下一轮。
            pendingAudioRebuild = null
            retireSessionResources()
            attemptGate.end(reason)
            SessionTrace.sessionEnd(reason)
            connectBudget.end(cause = reason, keywords = "控制 / 事件 / 视频通道")
            if (wasEstablished) {
                settledAuthKey?.let { freshAuthPolicy.onResult(it, true) }
                // 已建立的会话由车机侧关闭（如车机界面点击断开 CarPlay）：不发起主动重连风暴，
                // 同时记录对端断链避让窗口，交由车机主动回连或下发新的连接邀请。
                BtSessionGate.noteRemoteSessionEnded()
                synchronized(connectionIntentLock) { pendingInviteAtMs = 0L }
                reconnectGate.reset("已建立会话由对端结束")
                phaseHint = "车机已断开本次会话，等待车机重连邀请…"
                appendLog("SESSION: 已建立会话由对端结束（$reason）——转入被动等待车机邀请或蓝牙回连")
            if (B233Identity.sessionConfirmed && sessionWanted && !connectCancelled) {
                // 被动等待的同时做有限次「可用性轻推」（避开 15s 被动避让窗口后每 10s 一次、最多 3 次）：
                // 车机只是切窗口/倒车或偶发关会话时，帮它尽快把 0x4301 发回来。
                Bg.run("session-end-carplay-nudge") {
                    for (i in 1..3) {
                        sleepQuietly(if (i == 1) 16_000L else 10_000L)
                        if (connectCancelled || !sessionWanted) return@run
                        val stillIdle = synchronized(sessionLifecycleLock) { currentClient == null }
                        if (!stillIdle) return@run
                        val nudged =
                            bluetoothServer?.nudgeCarPlayAvailability("远端会话结束后自动唤醒") == true ||
                                bluetoothClient?.nudgeCarPlayAvailability("远端会话结束后自动唤醒") == true
                        appendLog("SESSION: 远端断开后自动唤醒 CarPlay（第 $i/3 次，nudged=$nudged）")
                    }
                }
            }
            } else {
                scheduleConnectRetry(reason)
            }
        }
    }

    /**
     * 「音频流加入后补发的那次 RECORD」之后的怀疑窗口。
     *
     * 2026-11-13 宝马 MGU-81：8 轮会话里 5 轮在补发 RECORD 后 **1.79~2.19s** 被车机
     * 整链拆掉（随后 mDNS 消失、热点掉线 = 用户说的「车机重启」）。命中就记成
     * 「这台车机对重复 RECORD 过敏」，下一轮改音频优先（全程只发一次 RECORD），
     * 并且**不把这次拆链算到音频档位头上**——同一个档位当晚被误记 4 次「不兼容」，
     * 却在另一轮里连续跑了 8.6 分钟。
     */
    private val postRecordWatch = PostRecordWatch()

    /**
     * 交接流程已在跑、但 AirPlayClient 尚未创建时收到的晚到端点（0x4301）。
     * 配对线程起步时取用一次后清空——此刻没有 client 可更新，丢了就白等到下一轮。
     */
    @Volatile
    private var pendingEndpointUpdate: Iap2SenderSession.CarPlayEndpoint? = null

    /** 用户取消连接：配对线程在关键检查点看到后中止（mDNS/配对等待无法中途打断，粒度秒级）。 */
    @Volatile
    var connectCancelled: Boolean = false

    /**
     * 本轮会话是否已经被**真实结束**（车机关掉事件通道 / 推流线程收尾）。
     *
     * 2026-11-09 宝马 G38：车机在 `EVENT: 通道关闭（EOF）` 之后整机重启，而「等首帧」
     * 那道 20 秒的门还在跑，到点照样打「20s 内车机未收到本会话任何视频帧…**会话本身
     * 已建立，不需要重连车机**」——会话 17 秒前就没了，这句话把用户直接引去点重连，
     * 而这 17 秒里车机正在重启。门必须能被会话结束打断，文案也要分开。
     *
     * 由 [startFirstFrameGate] 在进入时置 false，onEnded 回调里置 true。
     */
    @Volatile
    private var videoSessionEnded: Boolean = false

    /**
     * 空端点等待观察者的**代际**：每新起一个就自增，旧观察者看到代际变化即退出。
     *
     * 2026-10-26 别克 E2LB 日志：车机每 ~40 秒把链路掐掉一次（收到 0x4300 后停止 ACK，
     * 我方重传看门狗拆链），每次重连都新起一个观察者而旧的只认 connectCancelled——
     * 于是 5 轮之后同一时刻有 5 个观察者在跑，日志里同时出现「已等 30s / 61s / 122s /
     * 153s」，看起来像时间倒流。
     */
    private val pendingWatchGeneration = AtomicInteger(0)

    /**
     * 一次「启动连接」内的等待预算起点（[PENDING_START_SESSION_WAIT_MS] 从这次点击算起）。
     *
     * 不能每轮会话重置：车机反复断链重连时，旧实现每轮重新计 5 分钟，等于**永不超时**，
     * 用户看到的「最多等 5 分钟」是假的，连接会一直原地打转。
     */
    @Volatile
    private var pendingWaitBudgetStartedAt: Long = 0L

    /** 本周期的等待预算已耗尽：后续观察者不再重复拆链/刷日志，等用户重新点「启动连接」。 */
    @Volatile
    private var pendingWaitGaveUp: Boolean = false

    /**
     * 最后一次拿到完整热点信息的端点（SSID / 密码 / 地址）。
     *
     * 解冻恢复要靠它重走整轮交接：`onCarPlayEndpoint` 认的只有这条报文里的东西，
     * 而车机不会因为「手机刚从冻结里出来」再补发一遍 0x4301。
     */
    @Volatile
    private var lastGoodEndpoint: Iap2SenderSession.CarPlayEndpoint? = null

    /**
     * 本轮 0x4301 下发的车机地址（热点网关就是车机，如 192.168.137.1）。
     *
     * 专供 SSID 读不到时的入网复用兜底：读不到 SSID 就判 ABSENT、重新发 specifier
     * 会把系统已经关联好的热点 release 掉（2026-12-22 荣耀 Magic7 Pro 一直卡在等待入网）。
     * 只用本轮真凭据下发的地址，不拿缓存冒充；新轮次在 [onCarPlayEndpoint] 里覆盖。
     */
    @Volatile
    private var currentCarGateway: String? = null

    private data class NetworkSessionTarget(
        val endpoint: Iap2SenderSession.CarPlayEndpoint,
        val onCurrentWifi: Boolean,
    )

    @Volatile
    private var lastSessionTarget: NetworkSessionTarget? = null

    // ctrl 回调必须尽快返回 HTTP 应答，不与会话的网络或媒体资源收尾共锁。
    private val connectionIntentLock = Any()

    /**
     * 「邀请先到、端点未就绪」的待决时间戳（uptimeMillis，0 = 无待决）。
     *
     * catplay `CarPlayCtrlServer::process_invite` 在 Bonjour 缓存里还找不到车机
     * `_airplay._tcp` 条目时**不丢弃邀请**，而是置 cache_miss，等条目晚到后自动
     * unglitch。我们的等价场景：车机邀请到达时 `lastGoodEndpoint` 还是 null
     * （当前 WiFi 也合成不出端点），旧实现直接 return 把信号丢了——此后
     * 0x4301/mDNS 晚到时不会再把它算作触发源，表现为「邀请明明来过却没连」。
     *
     * 端点就绪（[onCarPlayEndpoint]）与等邀请窗口（[awaitCtrlInvite]）里消费，
     * 超过 [PENDING_INVITE_TTL_MS] 自动作废。
     */
    private var pendingInviteAtMs: Long = 0L

    /** 手动发起或接受车机回连后保持连接，直到用户断开或离车收尾。 */
    @Volatile
    private var sessionWanted: Boolean = false

    /**
     * 当前连接阶段的一句话提示（英雄卡副标题用，详细过程看日志）。
     * 由各阶段显式设置；null 时 UI 显示默认文案。
     *
     * **读的时候做一次事实校正**（2026-11-15 用户反馈「App 显示正在加入车机热点，
     * 但其实已经连上了」，1.2.46 / 1.2.48 / 1.2.50 都碰到）：
     * 文案只在入网流程**返回之后**才由各分支重写，而系统 `onAvailable` 往往早好几秒
     * （21:34:41 网络已通 `.105`，21:34:47 流程才结束），`WifiJoinGate` 的 Wait 分支
     * 最长还要再等 40 秒。这段空窗里网络完全可用，车机的 ctrl 邀请甚至已经打进来，
     * 唯独这句话还写着「正在加入」。这里在网络确实可用时直接改口，任何走到
     * 「加入车机热点」分支而网络已通的路径都被覆盖，不必逐个分支去补。
     */
    var phaseHint: String?
        get() = phaseHintValue?.let { correctedPhaseHint(it) }
        set(value) {
            phaseHintValue = value
        }

    @Volatile
    private var phaseHintValue: String? = null

    /** 入网类文案（「正在加入 / 正在自动加入 / 正在重试加入车机热点」）在网络已通时改口。 */
    private fun correctedPhaseHint(hint: String): String {
        if (!HotspotHint.isJoining(hint)) return hint
        val connector = wifiConnector ?: return hint
        if (connector.currentUsableNetwork() == null) return hint
        return HotspotHint.ready(connector.localIpv4Address())
    }

    /** 取消「连接中」：停链路 + 置取消标志，卡在错误网络/等待回连时用户可主动脱身。 */
    fun cancelConnecting(context: Context) {
        connectCancelled = true
        appendLog("SESSION: 用户取消连接——正在停止蓝牙/WiFi 链路")
        disconnect(context)
        // 强制释放互斥：配对流程线程可能阻塞在不可中断的连接/mDNS 等待上（如手机
        // 不在热点网段时连热点 IP），finally 遥遥无期——用户显式取消即强制解锁，
        // 否则英雄卡永久「正在连接」（旧流程产出已被 retireSession 清理，无冲突）
        attemptGate.end("用户取消连接——强制释放闸门")
        phaseHint = "已取消连接"
    }

    /**
     * 发送端 BT 链路断开（保活泵退出）。配对进行中（未推流）时本轮已注定失败——
     * 立即释放「会话处理中」互斥并唤醒卡住的等待。
     *
     * 为什么必须做（上游 0.1.14 奥迪 3315 真机定谳，别克 E2LB 同症）：车机 15s 看门狗
     * 拆链后**立刻回连**并完整重走 Phase 1，新端点却被上一轮还卡在 WiFi 加入里的
     * 僵尸轮次挡住（「已有会话在处理中」），于是只剩 keep-alive 干等到用户放弃。
     *
     * 置 [connectCancelled] 让卡在 WiFi 加入等分片检查的配对线程在 ≤200ms 内退场；
     * **不停 BT 组件**（车机大概率立刻回连，监听必须留着）。新轮次起步处会清掉本标志。
     */
    fun onSenderLinkClosed(ownsLink: () -> Boolean) {
        synchronized(sessionLifecycleLock) {
            if (!ownsLink()) return
            // 无线 CarPlay 交接到 WiFi 后车机会正常断开蓝牙 RFCOMM（包括倒车雷达借屏暂停视频期间），
            // 只要 AirPlay 会话已建立或屏幕/资源流仍在生命周期内，绝不能误杀 WiFi 会话。
            if (videoSender?.isRunning == true ||
                resourceStreams != null ||
                currentClient?.controlSessionAlive == true ||
                currentClient?.sessionEstablished == true
            ) {
                return
            }
            if (attemptGate.end("蓝牙链路断开，未进入推流")) {
                connectCancelled = true
                connectionAttempt.incrementAndGet()
                retireSessionResources()
                appendLog(">>> 本轮蓝牙链路断开——释放「会话处理中」，等待车机重连端点接手")
                // 未推流就断链 = 这一轮没连上：报文快照落盘（成功过的轮次在 markLinked 时已丢弃）
                SessionTrace.sessionEnd("蓝牙链路断开，未进入推流")
            }
        }
    }

    /**
     * 保活服务的心跳发现进程刚被系统冻结过（[frozenMillis] 毫秒）——自检并自动重建。
     *
     * ## 为什么冻结后必须主动收拾
     *
     * 冻结期间本进程一帧没送、一次 keepAlive 也没回，车机那边的判定只有一个：超时。
     * 实测（2026-10-30 奥迪 MIB3 日志）冻 133 秒后车机先关 AirPlay 控制通道、
     * 再撤 `_airplay._tcp`、最后断蓝牙 iAP2，一条不留。等它自己回来是等不到的——
     * 因为车机认为「这台手机已经走了」。
     *
     * 判据用 [sessionWanted]（用户意图）而不是 [connectCancelled]：链路一断
     * [onSenderLinkClosed] 就会把后者置 true，那正是冻结后的常态，用它等于永不恢复。
     *
     * 冻结不足 [FreezeWatch.RECOVER_MIN_FROZEN_MS] 的只落日志不动手（多半是主线程跑重活，
     * 会话没受伤，重建反而多拆一次链）。
     */
    fun onProcessResumed(frozenMillis: Long) {
        if (!sessionWanted) {
            appendLog("PROC: 解冻后用户已断开——不自动恢复")
            return
        }
        Bg.run("freeze-recovery") {
            try {
                recoverAfterFreeze(frozenMillis)
            } catch (error: Exception) {
                appendLog("PROC: 解冻恢复异常 - ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    /**
     * 解冻后的恢复流程：先给积压的帧一点时间自己缓过来，仍无画面才交给 [reconnectGate]。
     *
     * 车机撤会话后要先关旧会话、再重新开放 AirPlay 端口，紧贴着重连只会被
     * Connection refused 打回来。退避与互斥统一由 [ReconnectGate] 负责，与建链失败
     * 重试共用同一份预算——两套并行会让 MGU-81 每 10~20 秒重连一次。
     */
    private fun recoverAfterFreeze(frozenMillis: Long) {
        val seconds = frozenMillis / 1_000
        // 解冻瞬间大量积压回调正在涌出，先让渲染/推流线程把这口气喘完再判定
        sleepQuietly(1_500)
        if (isStreaming()) {
            appendLog("PROC: 解冻 ${seconds}s 后画面仍在推（CarLife 直通没断）——无需重建")
            return
        }
        val endpoint = lastGoodEndpoint
        val carLifeAlive = probeLocalPort(CarLifeProtocol.PORT_CMD)
        val airPlayAlive = endpoint != null && probeEndpoint(endpoint)
        appendLog(
            "PROC: 解冻 ${seconds}s 自检——CarLife:${CarLifeProtocol.PORT_CMD}=" +
                (if (carLifeAlive) "在监听" else "已不在（引擎被一起冻掉/退出了）") +
                "，车机 AirPlay=" +
                when {
                    endpoint == null -> "没有端点记录（本轮还没走到热点这一步）"
                    airPlayAlive -> "端口仍可达"
                    else -> "不可达（多半已被车机撤掉会话）"
                } +
                "，推流=" + (if (isStreaming()) "在" else "已断"),
        )
        if (endpoint == null || lastSessionTarget == null) {
            // 还没有热点凭据：重连只能靠车机重新下发 0x4301，先把蓝牙监听拉起来等
            appendLog("PROC: 无端点可重走——重新拉起蓝牙链路，等车机回连")
            restartBluetoothForRecovery()
            return
        }
        // 冻结期间 onSenderLinkClosed 会把取消标志置真；判据是用户意图（sessionWanted），
        // 用户没断开就把它清掉，否则统一的重试入口会把自己拦下来。
        connectCancelled = false
        // 上一轮可能卡在「会话处理中」：冻结后它已不可能再推进，强释放让恢复进场。
        if (attemptGate.isActive) {
            appendLog("PROC: 上一轮仍占着闸门——" + attemptGate.describe())
            attemptGate.end("解冻后自动恢复——强制释放上一轮")
        }
        // 退避、互斥、令牌作废全部交给 scheduleConnectRetry（建链失败也走同一条路）。
        // 以前这里另有一套 3/6/12/24 秒循环，与建链失败重试叠加成每 10~20 秒一轮的
        // 重连风暴（MGU-81 日志 17:43~17:47）；两套必须合一。
        scheduleConnectRetry("解冻后自动恢复（冻结 ${seconds}s）")
    }

    /** 恢复前把蓝牙组件拉起来（已运行则空操作）。真车/测试台两条路径都拉，判断交给组件自身。 */
    private fun restartBluetoothForRecovery() {
        if (bluetoothClient?.isRunning == true && bluetoothServer?.isRunning == true) return
        runCatching { bluetoothClient?.start() }
        runCatching { bluetoothServer?.start() }
        appendLog("PROC: 蓝牙链路已重新拉起（等车机重新下发 0x4301）")
    }

    /**
     * 「车机只认苹果设备」兼容模式（[BtCompatPrefs]，默认关）：挂机监听 + 占位 SDP 记录。
     *
     * 场景（2026-11-07 宝马 iD6）：车机在蓝牙设备列表里直接给本机打
     * `设备不支持 Apple CarPlay`。这句判定发生在 iAP2 之前，改 0x4300 之类全都无效——
     * 它看的是发现层（EIR 有没有 iPhone 的 CarPlay UUID、SDP 里有没有对应服务）。
     * Android 应用层写不了 EIR，能做的只有多注册两条占位 SDP 记录，
     * 并**在 App 一启动就把服务发布出去**（按「先配对、后开 App」的顺序操作时，
     * 车机那一瞥看不到任何服务，很容易把设备记成「不支持」）。
     *
     * 关掉只撤占位记录，不动已经在跑的控制链路——这一刀的语义是「别再声明苹果身份」，
     * 不是「断开连接」。
     *
     * [fromUser] 区分「用户刚拨了开关」和「Activity 重建时按偏好补齐」：前者要解除
     * 手动断开留下的抑制，后者不能——否则用户点过「断开」，回到界面又被挂上监听。
     */
    fun applyBtCompat(
        enabled: Boolean,
        fromUser: Boolean = false,
    ) {
        val server = bluetoothServer ?: return
        // AA 协议下只允许关、不允许开——防止任何路径把 CarPlay 监听悄悄拉回来。
        if (!enabled || LinkRouter.current != LinkProtocol.CARPLAY) {
            idleListening = false
            server.stopProbe()
            return
        }
        if (fromUser) compatSuppressed = false
        if (compatSuppressed) return
        if (!server.hasPermission()) {
            // 首次启动还没授权：不刷屏，等授权后由看门狗在 30 秒内自己挂上
            return
        }
        Bg.run("bt-compat-listen") {
            if (isSessionRunning() || sessionStarting) {
                // 正在连/已在跑：start() 幂等，顺带把占位记录同步到当前开关状态
                server.start()
                return@run
            }
            idleListening = true
            if (server.start()) {
                appendLog("BT: 兼容模式——蓝牙监听常开（iAP2 + CarPlay 占位 SDP）")
            } else {
                idleListening = false
            }
        }
    }

    /** 兼容模式看门狗：常开的监听死了（accept 异常退出、蓝牙被关又打开）就自己拉回来。 */
    private fun startBtCompatWatchdog() {
        if (btCompatWatchdogStarted) return
        btCompatWatchdogStarted = true
        Thread({
            while (true) {
                try {
                    Thread.sleep(BT_COMPAT_REVIVE_MILLIS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                val ctx = appContext ?: continue
                if (LinkRouter.current != LinkProtocol.CARPLAY) continue
                if (!BtCompatPrefs.enabled(ctx) || compatSuppressed) continue
                // 连接流程/推流中由它们自己维护监听，这里不插手
                if (sessionStarting || isStreaming()) continue
                val server = bluetoothServer ?: continue
                if (server.isRunning && server.isProbeRunning) continue
                if (!server.hasPermission()) continue
                if (server.isRunning) {
                    // 监听在但占位没了（极少见：注册被系统拒过）：只补挂记录
                    server.start()
                    continue
                }
                idleListening = true
                if (server.start()) {
                    appendLog("BT: 兼容模式——常开监听已自动恢复")
                } else {
                    idleListening = false
                }
            }
        }, "bt-compat-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * 车机麦克风上行探针（**诊断**，只在本轮测试包里开）。
     *
     * 目的只有一个：搞清「车机到底会不会把麦克风音频推向手机」。`/info` 里四路音频档都
     * 声明了输入位图，但那只是**声明**，从没实建过 `input=true` 的流（旧
     * `microphoneCandidates()` 只打日志）。这一步不成立，后面「解密 → PCM → 灌进 CarLife
     * 的 9242 VR 通道」全是白工。
     *
     * 组合按「车机声明里最像语音的三档」排，第一组命中就停（不浪费车机的资源仲裁）。
     * 监听窗口 6 秒 × 最多 4 组，全程只跑一次、在后台线程，不影响推流。
     */
    private fun runMicProbe(client: AirPlayClient) {
        Thread(
            {
                runCatching { Thread.sleep(MIC_PROBE_DELAY_MS) }
                appendLog("MIC: 开始上行探针（只数数据报，不解密不识别）")
                var hit = false
                for (combo in MIC_PROBE_COMBOS) {
                    val received =
                        try {
                            client.probeMicrophoneInput(
                                audioType = combo.audioType,
                                formatBit = combo.formatBit,
                                sampleRate = combo.sampleRate,
                                listenMillis = MIC_PROBE_LISTEN_MS,
                            )
                        } catch (error: Exception) {
                            appendLog("MIC: 探针异常（${combo.label}）- ${error.message}")
                            0
                        }
                    when {
                        received > 0 -> {
                            appendLog(
                                "MIC: ✓ ${combo.label} 收到 $received 个数据报" +
                                    "——车机在推麦克风，此路可走",
                            )
                            hit = true
                        }

                        received < 0 -> {
                            appendLog("MIC: ${combo.label} 被车机拒绝（SETUP 非 200）→ 不再试其它组合")
                            break
                        }

                        else -> appendLog("MIC: ${combo.label} ${MIC_PROBE_LISTEN_MS}ms 内无数据报")
                    }
                    if (hit) break
                }
                appendLog(
                    if (hit) {
                        "MIC: 结论——车机愿意把麦克风推给手机；下一步做「解密 + PCM + 9242 注入」"
                    } else {
                        "MIC: 结论——本轮所有组合都没数据报（车机不接受输入流 / 或只在语音激活时才推）"
                    },
                )
            },
            "mic-probe",
        ).apply { isDaemon = true }.start()
    }

    /** 一组麦克风上行探针参数（audioType + 车机声明的输入格式位 + 采样率）。 */
    private data class MicProbeCombo(
        val audioType: String,
        val formatBit: Long,
        val sampleRate: Int,
    ) {
        val label: String
            get() = "$audioType/0x${formatBit.toString(16)}/${sampleRate}Hz"
    }

    /** 音频配置守卫是否在跑（一轮 connect 只拉一条线程）。 */
    private val audioGuardRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    /** P1 主动取主音频每轮只排一次；随会话退役复位。 */
    private val proactiveAudioScheduled = AtomicBoolean(false)

    /** 连上后主动取一次主音频的延迟（ms）：等首帧出屏、控制会话就绪后再动，别让车机看门狗盯空屏。 */
    private const val PROACTIVE_AUDIO_DELAY_MS = 1_500L

    /**
     * 音频配置守卫：会话期间**持续**断开目标车机的 HFP/A2DP（2026-11-08 按宝马 fork 移植）。
     *
     * 实车依据（fork 在 BMW 94841 / G38 NBT EVO 上验证）：车机在蓝牙配置文件
     * 在线时不开放 iAP2 窗口；我们一次性断开后，车机那一侧的蓝牙栈会自己把
     * HFP/A2DP 再拉起来，于是又回到「连得上但车机不理」的状态。表现为握手期
     * 2~4 分钟的连/断循环——守卫在工作，但用户看着像「蓝牙坏了」，所以日志里
     * 每次重断都写一行，便于事后区分「守卫在干活」与「真的在抖」。
     *
     * 退出条件（任一命中）：用户断开、**本轮 RFCOMM 已连入**、iAP2 bring-up、
     * CarPlay 端点拿到、已经开始推流、或盯满 [AudioProfileGuardPolicy.MAX_MILLIS]。
     *
     * 2026-11-21 收紧：原先用 `iap2Ready`（完整 bring-up）作退出条件，别克卡在
     * `0x4300` ACK 时它就一直不来——08:17 那轮连踢 6 次、跨 90 秒，而踢 HFP 会带
     * ACL 一起断。改为「车机一连入 `…caff` 就停」（bmw134 的收敛结论），并用
     * 本轮连入计数区分上一轮残留；RFCOMM 后另留 1 次上限兜竞态。
     *
     * 2026-11-19 收紧：会话一旦激活就**连一轮都不跑**（以前是先起线程、下一拍才发
     * 现该停，这中间仍可能把刚连上的 HFP/A2DP 掐一次），断开动作前还会二次确认，
     * 收工时把「因为哪个条件停的」写进日志——见 [AudioGuardGate]。
     */
    private fun startAudioProfileGuard() {
        // 用户开关（[BtAudioHoldOption]，默认关）：打开后建链期完全不碰车机的
        // HFP/A2DP。2026-11-26 的 MBUX issue：守卫在车机还没连入时反复断配置文件，
        // 车机把整条 ACL 一起拽掉，HyperOS 在这种异常断链下丢链路密钥，下一轮
        // 加密失败 → `bond-loss reason: 2`。日志里守卫自己也写着「再踢只会把 ACL
        // 一起打掉」。做成开关而不是按车型门控：建链早期还拿不到可靠的车型串。
        if (BtAudioHoldOption.enabled) {
            appendLog(
                "BT-GUARD: 「建链期不断开音频配置文件」开关已打开——本轮不盯 HFP/A2DP" +
                    "（奔驰 MBUX 等连上就断的车机用这个）",
            )
            return
        }
        // 快照必须在起线程前取：否则上一轮残留的 RFCOMM 会被误判成本轮连入。
        val connectCountAtStart = BtSessionGate.controlConnectCount
        guardStopReason(connectCountAtStart)?.let { reason ->
            appendLog(
                "BT-GUARD: $reason——会话已激活，" +
                    "本轮不再盯音频配置文件（不主动断开 HFP/A2DP）",
            )
            return
        }
        if (!audioGuardRunning.compareAndSet(false, true)) return
        Thread({
            val ctx = appContext
            try {
                if (ctx == null) return@Thread
                val appCtx = ctx.applicationContext
                val controlConnected = { BtSessionGate.controlConnectCount > connectCountAtStart }
                val drops =
                    BtProfiles.guardAudioProfiles(
                        appCtx,
                        addressProvider = {
                            BtSessionGate.activePeerAddress
                                ?: TargetDevicePrefs.get(appCtx)?.address
                        },
                        shouldStop = { guardStopReason(connectCountAtStart) != null },
                        onEvent = { line -> appendLog(line) },
                        stopLabel = { guardStopReason(connectCountAtStart) ?: "会话状态已变化" },
                        controlConnected = controlConnected,
                    )
                appendLog("BT-GUARD: 守卫线程结束（共断开 $drops 次）")
            } catch (error: Throwable) {
                appendLog("BT-GUARD: 守卫异常 - ${error.message ?: error.javaClass.simpleName}")
            } finally {
                audioGuardRunning.set(false)
            }
        }, "bt-audio-guard").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * 守卫收工原因。
     *
     * [connectCountAtStart] = 本轮守卫启动时 RFCOMM 连入计数；之后计数变大才说明是
     * **本轮**车机连进来了，不能用上一轮残留的连接状态误判（那会让新一轮守卫根本不启动）。
     */
    private fun guardStopReason(connectCountAtStart: Long = -1): String? =
        AudioGuardGate.stopReason(
            sessionWanted = sessionWanted,
            iap2Ready = BtSessionGate.iap2Ready,
            sessionActive = BtSessionGate.sessionActive,
            streaming = isStreaming(),
            controlConnected =
                connectCountAtStart >= 0 && BtSessionGate.controlConnectCount > connectCountAtStart,
        )

    /**
     * 一轮建链失败后的自动重试（3s / 10s / 30s 三档）。
     *
     * 旧实现失败即收工：2026-11-02 日志里 18:01:17 失败后到 18:12:47 整整 11 分钟
     * 零动作，而车机在这期间发了 5 次 ctrl 邀请。车机侧「半握手」状态（SETUP 回 200
     * 却立刻 FIN、事件口 ECONNREFUSED）多半只是上一轮被硬断后没清干净——它自己会好，
     * 我们不去试就永远连不上。
     *
     * 三次用完就停：还在失败说明是车机侧真的坏了（需要重启车机侧 CarPlay），
     * 继续怼只会刷屏并把 CarLife 引擎反复踢下线。
     */
    private fun scheduleConnectRetry(reason: String) {
        if (connectCancelled || !sessionWanted || isStreaming()) return
        val target = lastSessionTarget ?: return
        // 排队位、退避序号与作废令牌在同一把锁里一次性取到（见 ReconnectGate）
        val reserved = reconnectGate.reserve(reason) ?: return
        Bg.run("connect-retry") {
            try {
                appendLog(
                    "RETRY: $reason——${reserved.delayMillis / 1_000}s 后自动重试" +
                        "（第 ${reserved.attempt + 1}/${reconnectGate.maxAttempts} 次）",
                )
                sleepQuietly(reserved.delayMillis)
                if (reconnectGate.isStale(reserved)) {
                    appendLog("RETRY: 等待期间已有新一轮接手（车机邀请/用户操作）——本次重试作废")
                    return@run
                }
                if (connectCancelled || !sessionWanted || isStreaming() || sessionStarting) {
                    appendLog("RETRY: 条件已变（取消/正在连/已出画面）——跳过本次重试")
                    return@run
                }
                reconnectGate.noteStarted(reserved)
                appendLog("RETRY: 发起第 ${reserved.attempt + 1} 次自动重试（$reason · 端点 ${target.endpoint.ssid}）")
                // 解冻恢复也走这里：重连前先确保 BT 监听还活着（已运行则空操作）
                restartBluetoothForRecovery()
                onCarPlayEndpoint(
                    target.endpoint,
                    "自动重试 #${reserved.attempt + 1}（$reason）",
                    onCurrentWifi = target.onCurrentWifi,
                )
            } finally {
                reconnectGate.finish()
            }
        }
    }

    private fun onBluetoothPeerConnected(context: Context) {
        val promoted =
            synchronized(connectionIntentLock) {
                if (compatSuppressed) return
                val wasIdle = idleListening
                if (wasIdle) {
                    // 已接受的车机回连与手动启动一样可以接收 ctrl 邀请。
                    sessionWanted = true
                    idleListening = false
                }
                wasIdle
            }
        if (promoted) appendLog("BT: 兼容模式的挂机监听已转为正式会话")
        // 车机主动连入不经过 startConnection，仍需要前台服务来获得录音权限。
        ensureForegroundService(context, "车机主动连入")
    }

    /**
     * 车机 ctrl 邀请到达（车机已发现手机、AirPlay 窗口已开）。
     *
     * 空闲态收到邀请 = 对方正在等我们连，比任何退避计时器都权威：立刻把挂着的重试
     * 作废、马上起一轮。
     *
     * 推流中的邀请只记录、不重建（见 [onCtrlInviteWhileStreaming]）。
     */
    private fun onCtrlInvite(receiverId: String?) {
        val streaming =
            synchronized(connectionIntentLock) {
                if (!sessionWanted || connectCancelled) return
                isStreaming().also {
                    if (!it) pendingInviteAtMs = android.os.SystemClock.uptimeMillis()
                }
            }
        if (streaming) {
            onCtrlInviteWhileStreaming(receiverId)
            return
        }
        val target = lastSessionTarget
        if (target == null) {
            appendLog(
                "CTRL: 车机邀请到达（receiver=${receiverId ?: "?"}）——但还没有热点端点；" +
                    "已挂起待决邀请（catplay cache_miss 自愈），端点晚到时直接接续，不再空等",
            )
            return
        }
        if (sessionStarting) {
            appendLog("CTRL: 车机邀请到达——本轮已有会话在处理中，交给它（不并行再起一轮）")
            return
        }
        // 邀请比退避计时器权威：令牌 +1，挂在睡眠里的旧重试醒来就作废
        val exhausted = reconnectGate.invalidateForInvite()
        if (exhausted) {
            appendLog(
                "CTRL: 车机仍在邀请（本轮共 ${ctrlAdvertiser?.inviteCount ?: 0} 次），" +
                    "但已连续失败 ${reconnectGate.maxAttempts} 轮——不再自动重连；" +
                    "请重启车机侧 CarPlay 后手动点「启动连接」",
            )
            return
        }
        appendLog("CTRL: 车机邀请到达（receiver=${receiverId ?: "?"}）且当前空闲——立即发起一轮连接")
        Bg.run("ctrl-invite-connect") {
            if (connectCancelled || !sessionWanted || isStreaming()) return@run
            onCarPlayEndpoint(target.endpoint, "车机 ctrl 邀请触发", onCurrentWifi = target.onCurrentWifi)
        }
    }

    /**
     * 推流中收到车机 ctrl 邀请：只记录，不重建。
     *
     * 邀请只表示车机的连接窗口开着：宝马 iD8 在健康推流期间也会每 18 秒左右重发一次，
     * 按邀请主动重建会把正常会话拆掉。
     */
    private fun onCtrlInviteWhileStreaming(receiverId: String?) {
        val now = android.os.SystemClock.uptimeMillis()
        val seen = ++streamingInviteCount
        val sincePrev = if (lastStreamingInviteAt == 0L) -1L else now - lastStreamingInviteAt
        lastStreamingInviteAt = now
        appendLog(
            "CTRL: 推流中收到车机邀请（receiver=${receiverId ?: "?"}，本流第 $seen 次" +
                (if (sincePrev >= 0) "，距上次 ${sincePrev}ms" else "，本次推流首次") +
                "）——保留当前会话",
        )
    }

    /** 本机端口是否在监听（CarLife 引擎 7240）。600ms 足够，本机回环不会慢。 */
    private fun probeLocalPort(port: Int): Boolean =
        try {
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress("127.0.0.1", port), PROBE_TIMEOUT_MILLIS.toInt())
                true
            }
        } catch (_: Exception) {
            false
        }

    /** 车机 AirPlay 端口是否还能连（默认 7000）。只用来定性，连不上也照样尝试重建。 */
    private fun probeEndpoint(endpoint: Iap2SenderSession.CarPlayEndpoint): Boolean {
        val port = if (endpoint.airPlayPort > 0) endpoint.airPlayPort else 7000
        val host =
            endpoint.ipAddresses.firstOrNull { EndpointHosts.isIpv4(it) }
                ?: endpoint.ipAddresses.firstOrNull()
                ?: return false
        return try {
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress(host, port), PROBE_TIMEOUT_MILLIS.toInt())
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun sleepQuietly(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * 最近一次 0x5703 的热点密码（仅内存，不落盘）。
     * 「车机热点 → 去连接」按钮复制到剪贴板用（手动加入兜底场景）。
     */
    @Volatile
    var lastWifiPsk: String? = null

    /**
     * 最近一次 0x5703 的**完整**热点凭据：应用专属网络被系统被动断开时用它原地重绑。
     *
     * 只存密码不够——重绑要重新走 `WifiNetworkSpecifier`，需要 SSID/安全类型/BSSID。
     * 与 [lastWifiPsk] 一样只在内存里，不落盘。
     */
    @Volatile
    private var lastCarWifi: Iap2SenderSession.WifiConfiguration? = null

    /**
     * 本轮会话中 wlan0 是否丢过（被动断开或我们自己的 release）。
     *
     * 存在的理由：网络一断，走它的 socket 已经随网络销毁，**本轮会话不会自愈**。
     * 重绑只能把网络拉回来（让 CarLife 引擎与下一轮建链能用），不能救当前这一轮；
     * 建链层据此把日志写清楚，而不是让用户对着「已连接」却黑屏的界面猜。
     */
    @Volatile
    var wifiLinkLost: Boolean = false
        private set

    /** 自动重绑闸门：ROM 抖动会连发多次 onLost，不设间隔会形成重绑风暴。 */
    private val wifiRebindLock = Any()
    private var lastWifiRebindAt = 0L

    /** wlan0 状态心跳：断链后靠它回答「那一刻 WiFi 到底动没动」。 */
    private var wifiWatchdog: WifiLinkWatchdog? = null

    /** 挂屏 UI 钩子：SSID 变化时通知当前 Activity 回填输入框（可空）。 */
    @Volatile
    var ssidSink: ((String) -> Unit)? = null

    /** 挂屏 UI 钩子：重要连接提示（WiFi 未开启/热点加入限制等）弹给用户看。 */
    @Volatile
    var uiHintSink: ((String) -> Unit)? = null

    /** 弹窗规格（加入热点确认等两按钮询问）。 */
    data class DialogSpec(
        val title: String,
        val message: String,
        val positive: String,
        val negative: String,
    )

    /**
     * 挂屏 UI 钩子：两按钮确认弹窗。
     * onChoice：true=positive；false=negative；null=无人应答/被关闭（调用方兜底）。
     */
    @Volatile
    var dialogSink: ((DialogSpec, onChoice: (Boolean?) -> Unit) -> Unit)? = null

    private fun ensureSessionObjects(context: Context) {
        if (bluetoothServer != null) return
        synchronized(this) {
            if (bluetoothServer != null) return
            wifiConnector =
                WifiCarPlayConnector(context) { line -> appendLog(line) }.also { connector ->
                    // 应用专属网络被系统断开（车机熄火/离开范围/ROM 踢关联）：
                    // 除了告知用户，还要**原地重绑一次**——网络没了，走它的 socket 已随
                    // 网络销毁，不重绑的话连 CarLife 引擎都会一直断着（实测重绑后 8 秒
                    // 内引擎会掉线一次，重绑回来它才自己恢复）。
                    connector.onNetworkLost = { ssid, isCurrentLoss -> onCarWifiLost(ssid, isCurrentLoss) }
                    // 网络一就绪就改口：入网流程还要收尾（绑定后的 ctrl 广播重注册、
                    // 门闸记账），但「连没连上热点」这一刻就有答案了。见 phaseHint 注释。
                    connector.onReady = { ssid, _, ip ->
                        if (HotspotHint.isJoining(phaseHintValue)) {
                            phaseHint = HotspotHint.ready(ip)
                            appendLog(
                                "WIFI: 网络已就绪 \"$ssid\"（IP=${ip ?: "未取到"}）——" +
                                    "文案切到「已连上」，入网流程仍在收尾",
                            )
                        }
                    }
                }
            wifiWatchdog =
                WifiLinkWatchdog(
                    context = context,
                    log = { line -> appendLog(line) },
                    carNetwork = { wifiConnector?.currentNetwork },
                    boundSsid = { boundCarSsid },
                )
            val wifiCredentialHook: (Iap2SenderSession.WifiConfiguration) -> Unit =
                { wifi -> onWifiCredentials(wifi) }
            // 目标车机动态读取：选择后下一轮连接尝试/下一次连入即生效，无需重启链路
            val targetProvider: () -> TargetDevicePrefs.Target? = {
                appContext?.let { TargetDevicePrefs.get(it) }
            }
            // 0x5001 NowPlayingUpdate 数据源（蓝牙链路）：优先系统媒体会话（第三方播放器），
            // 兜底 CarLife 内置播放器 0x10035。部分接收端（WinPlay/DiPlay 测试台）在蓝牙
            // bring-up 后即发 0x5000 订阅，歌名必须在这条蓝牙链路上应答；读不到（null）时
            // 静默不回应。
            // 蓝牙 iAP2 链路（Iap2SenderSession）**没有文件传输实现**，因此不声明封面编号：
            // 声明了却不传图，车机会一直等那张图。
            val nowPlayingProvider: () -> CarPlayNowPlaying? = { buildNowPlaying(includeArtwork = false) }
            bluetoothServer =
                Iap2BluetoothServer(
                    context,
                    log = { line -> appendLog(line) },
                    onEndpoint = { endpoint -> onCarPlayEndpoint(endpoint, "车机回连") },
                    onWifiCredentials = wifiCredentialHook,
                    onEndpointUpdate = { endpoint -> onLateEndpoint(endpoint, "车机回连") },
                    targetProvider = targetProvider,
                    nowPlayingProvider = nowPlayingProvider,
                    onLinkClosed = ::onSenderLinkClosed,
                    onPeerConnected = { onBluetoothPeerConnected(context) },
                )
            bluetoothClient =
                Iap2BluetoothClient(
                    context,
                    log = { line -> appendLog(line) },
                    onEndpoint = { endpoint -> onCarPlayEndpoint(endpoint, "主动连车机") },
                    onWifiCredentials = wifiCredentialHook,
                    onEndpointUpdate = { endpoint -> onLateEndpoint(endpoint, "主动连车机") },
                    targetProvider = targetProvider,
                    nowPlayingProvider = nowPlayingProvider,
                    onLinkClosed = ::onSenderLinkClosed,
                )
            ctrlAdvertiser =
                CarPlayCtrlAdvertiser(context) { line -> appendLog(line) }.also { advertiser ->
                    // 空闲态收到邀请 = 车机正在等我们连（会话失败后唯一的恢复入口）。
                    // 回调本身只入队，真正的建链在后台线程做——它会占用应答窗口。
                    advertiser.onInvite = { receiverId -> onCtrlInvite(receiverId) }
                }
            endpointBrowser =
                CarPlayServiceBrowser(
                    context,
                    log = { line -> appendLog(line) },
                    accept = { info ->
                        // 手机双归属（连车机热点 + 自己开热点共享给电脑）时 mDNS 会跨网
                        // 发现电脑的 AirPlay 接收器（macOS 自带）——2026-10-11 实测把
                        // MacBook 当成车机连了 120s。非本网段一律不算车机。
                        // 地址判定统一走 EndpointHosts：IPv4 按 /24 前缀，链路本地 IPv6
                        // 天然只在本链路，全局 IPv6 按 /64 比对。旧实现只认 IPv4，会把
                        // 只广播 fe80:: 的奥迪 4xxx 直接丢掉（2026-10-19）。
                        val ip = info.host?.hostAddress ?: return@CarPlayServiceBrowser false
                        EndpointHosts.isSameNetwork(
                            ip,
                            wifiConnector?.localIpv4Address(),
                            wifiConnector?.localIpv6Addresses().orEmpty(),
                        )
                    },
                )
        }
    }

    /** 状态行文本（Activity 渲染 statusText 用）。 */
    fun statusLine(): String =
        "wifi=${wifiConnector?.currentNetwork != null} " +
            "bt=${bluetoothServer?.isRunning == true} ctrl=${(ctrlAdvertiser?.port ?: -1) > 0}"

    /**
     * 首页「连接阶段」卡片的一次只读取样（每 1s 由 MainActivity 调用）。
     *
     * 这里只集合已经存在的事实，不改任何会话状态：
     *  - RECORD / SETUP / 归属取当前 AirPlayClient；
     *  - 视频帧取 VideoSender 与 CarLife 引擎已送达帧；
     *  - 计时取 TimingServer 的请求/应答计数；
     *  - TCP 的 ack/队列/重传本机无采样，卡片显示「—」而不是伪造 0。
     */
    fun connectionStageSnapshot(): ConnectionStageSnapshot {
        val client = currentClient
        val video = videoSender
        val audio = audioSender
        val timing = client?.timingStats
        val carW = activeCarWidth
        val carH = activeCarHeight
        val streamW = activeStreamWidth
        val streamH = activeStreamHeight
        return ConnectionStageSnapshot(
            active = isSessionEstablished() || sessionStarting,
            hint = phaseHint ?: (connectBudget.currentStage?.label ?: "尚未发起连接"),
            stage = connectBudget.currentStage?.label ?: if (isStreaming()) "推流中" else "空闲",
            recordAccepted = client?.recordAccepted == true,
            resourcesAccepted = client?.wasSessionEstablished == true,
            controlReady = client?.controlSessionAlive == true,
            wifiReady = BtSessionGate.iap2Ready || client?.sessionEstablished == true ||
                wifiConnector?.currentNetwork != null && video?.isRunning == true,
            videoChannelReady = video?.isRunning == true,
            audioChannelReady = audio?.isRunning == true,
            screenOwnedByPhone = client?.phoneOwnsScreen,
            displaySize = if (carW > 0 && carH > 0) "${carW}×${carH}" else null,
            videoFormat = if (streamW > 0 && streamH > 0) "${streamW}×${streamH} H.264" else null,
            writtenFrames = video?.framesSentTotal ?: 0L,
            sourceFrames = CarLifeHijack.framesDelivered,
            uiRequests = resourceStreams?.screenLossCount?.toLong() ?: 0L,
            screenRebuilds = resourceStreams?.screenResumeCount?.toLong() ?: 0L,
            audioPackets = audio?.packetsSentTotal ?: 0L,
            signalPackets = audio?.nonSilentPacketsTotal ?: 0L,
            timingRequests = timing?.requests ?: 0L,
            timingReplies = timing?.replies ?: 0L,
            timingReplyAgeMs = timing?.lastReplyAgeMs,
        )
    }

    /** 会话是否活跃（推出流进程或 BT 任一在跑）。 */
    fun isSessionRunning(): Boolean =
        videoSender?.isRunning == true ||
            // 「兼容模式」下监听常开：只是挂着等服务 ≠ 有会话。算进去会让自动连接
            // 被自己挡掉、通知栏写成「蓝牙已连上车机」、靠近触发也判成已在跑。
            (bluetoothServer?.isRunning == true && !idleListening) ||
            bluetoothClient?.isRunning == true

    /**
     * 拉起带 `microphone` 类型的前台服务（幂等，重复调用只是多一次 onStartCommand）。
     *
     * **为什么每个会话入口都得调**：AppOps 对 `RECORD_AUDIO` 的模式是 `foreground`，
     * 只有带 microphone 类型的前台服务才能让进程在**后台**继续拿到真实录音。
     * 没有它时录音不报错、只返回全 0——语音键表现为「拉起了、引擎也进了语音态，
     * 但一个字都听不见」，而把 App 切到前台又立刻正常，这就是「有时候失灵」的来源。
     *
     * 2026-11-30 日志实证：23:04 那次会话是车机主动连入（兼容模式挂机监听转正式会话），
     * 全程没有 `CarPlayService`，`dumpsys audio` 的 AppOps 记着 `rejectTime` 与之对齐；
     * 同一进程里 23:01 那几次（App 刚好在前台）峰值=1145 正常。
     *
     * 后台被拒不会抛给调用方（[CarPlayService.start] 自己吞并落日志）；
     * 界面可见时再调一次就成（[MainActivity.onResume]），那是 Android 14
     * while-in-use 限制最宽松的窗口。
     */
    fun ensureForegroundService(
        context: Context,
        reason: String,
    ) {
        appendLog("SVC: 补拉前台服务（$reason）")
        runCatching { CarPlayService.start(context) }
            .onFailure { appendLog("SVC: 补拉前台服务失败（$reason）——${it.javaClass.simpleName}") }
    }

    /**
     * 是否**真的在推流**（画面已经在车机上跑）。
     *
     * 与 [isSessionRunning] 的区别很关键：后者在「点过启动连接、蓝牙服务正监听等
     * 车机回连」时也是 true，可能持续几分钟；而这里只认「画面真的在送」。
     * 车机远离后的收摊判定用这个——否则永远判为「会话还在跑」，收摊永不生效。
     *
     * AA（有线 AOA）走 [isAaSessionLive] 那条分支：它的画面不经过 `videoSender`，
     * 也不是 AirPlay 的 `resourceStreams`，漏判的后果是收摊逻辑把正在投屏的会话杀掉。
     */
    fun isStreaming(): Boolean =
        videoSender?.isRunning == true ||
            (resourceStreams != null && currentClient?.controlSessionAlive == true) ||
            // AA 有线：画面由 AapLinkManager 经 AAP 视频通道送到车机，既没有 videoSender，
            // 也没有 AirPlay 的 resourceStreams。漏掉这一条，「车机远离 30 秒收摊」会把正在
            // 投屏的 AA 会话判成「没在推流」→ 杀进程 → 表现为 App 自己重启（2026-12-11 日志
            // 08:59:40 IDLE → 08:59:42 进程启动）。只在当前协议是 AA 时生效，
            // CarPlay 路径的判定结果逐字节不变。
            (LinkRouter.current == LinkProtocol.AA && isAaSessionLive())

    /**
     * 手机当前是否仍连着已知车机热点（供 [io.github.shaonialife.carptocar.bt.CarIdleGuard] 判活）。
     *
     * 车机切窗/倒车引发链路重启时，蓝牙 ACL 可能先断而热点还在或正在自恢复；只要当前
     * Wi-Fi SSID 属于本车（内存端点/绑定 SSID/历史成功记忆），就不该按「车机远离」收摊进程。
     */
    fun isOnKnownCarWifi(): Boolean {
        val ctx = appContext ?: return false
        val ssid = frameworkWifiStatus().second ?: return false
        if (ssid == boundCarSsid || ssid == lastGoodEndpoint?.ssid) return true
        return NetworkMemory.candidates(ctx).any { it.endpoint.ssid == ssid }
    }

    /**
     * 用户是否仍希望保持这场会话（未手动断开、未处于纯空闲监听、连接未取消）。
     * 用于空闲收摊豁免：会话还在自动重连时，30 秒蓝牙静默绝不等价于「人走远了」。
     */
    fun isAutoConnectWanted(): Boolean =
        sessionWanted && !idleListening && !connectCancelled

    /** AA 会话是否 RUNNING（由 `AapLinkManager` 维护，只在协议选中 AA 时才有意义）。 */
    private fun isAaSessionLive(): Boolean =
        io.github.shaonialife.carptocar.aap.AapLinkManager.isConnected()

    /**
     * 是否**真的建起了会话**（iAP2 链路已就绪或画面已在送）——不是「正在重试」。
     *
     * [isSessionRunning] 把「蓝牙客户端线程在跑」也算作有会话，可那个线程会一路
     * 退避重试到 `stop()` 为止。2026-11-14 一加 15 日志里车机没开无线 CarPlay，
     * App 整场都在重试，靠近唤醒却被自己判成「已有会话」永久失效；30 秒收摊计时
     * 也被每次抖动回连撤销，整场 0 条 IDLE 日志。所以「有没有会话」必须单独判。
     */
    fun isSessionEstablished(): Boolean =
        isStreaming() || BtSessionGate.sessionActive || BtSessionGate.iap2Ready

    /**
     * 车机靠近等外部信号：让蓝牙重试循环提前结束本轮退避（限流见实现）。
     *
     * 返回 false = 当前没有在跑的重试循环，或刚催过一次（60 秒内）。
     */
    fun requestImmediateRetry(reason: String): Boolean =
        bluetoothClient?.requestImmediateRetry(reason) ?: false

    /**
     * 音频流此刻在不在推。只读、无副作用——[io.github.shaonialife.carptocar.service.CarPlayService]
     * 的保活循环每 3 秒取一次，只为了把 MediaSession 置成 PLAYING/PAUSED。
     */
    val audioStreamingNow: Boolean
        get() = audioSender?.isRunning == true

    /**
     * 通知栏的一句话状态（[io.github.shaonialife.carptocar.service.CarPlayService] 每 3 秒取一次）。
     *
     * 后台自动连接时用户面前没有界面，通知栏是唯一可见的界面——那里若只写
     * 「运行中」等于什么都没说。这里把当前阶段摊开：已出画面 / 正在连 / 连上了但
     * 还在等车机下发信息 / 空转，用户一眼能判断「要不要点断开」。
     */
    fun notificationSummary(): String {
        // AA 会话由 AapLinkManager 管；别再拿 CarPlay 的 phaseHint 冒充当前协议状态。
        if (LinkRouter.current == LinkProtocol.AA) {
            val aap = io.github.shaonialife.carptocar.aap.AapLinkManager
            return when {
                aap.isConnected() -> "Android Auto 已连接成功（点「断开」可停止）"
                aap.isConnecting() -> "Android Auto 正在连接车机…"
                else -> "Android Auto 协议——等待车机连入"
            }
        }
        val hint = phaseHint
        return when {
            videoSender?.isRunning == true -> "已连上车机，正在镜像手机画面（点「断开」可停止）"
            sessionStarting -> hint ?: "正在连接车机…"
            isSessionRunning() -> hint ?: "蓝牙已连上车机，等待它下发连接信息…"
            else -> hint ?: "空闲——等待车机靠近，或点「打开界面」查看"
        }
    }

    /**
     * 「启动连接」主体（权限检查由 Activity 完成后调用）：前台保活服务 + 双向蓝牙。
     * 幂等：已有会话时 BT 组件的 start() 自行短路，不会双开。
     */
    fun startConnection(context: Context) {
        // 协议门闸：AA 下绝不启动 CarPlay/iAP2/AirPlay 链路。
        // 只切 LinkRouter 不够——蓝牙兼容监听、自动拉起、通知栏都会汇到这里。
        if (LinkRouter.current != LinkProtocol.CARPLAY) {
            appendLog("SESSION: 当前协议=${LinkRouter.current.prefKey}，跳过 CarPlay 连接入口")
            uiHintSink?.invoke("当前为 Android Auto 协议，已跳过 CarPlay 连接")
            return
        }
        connectCancelled = false
        // 新一轮 = 新的一致性审计：清空上一轮的问题清单，并把输出口接到本控制器的
        // appendLog（logcat + 文件 + 界面三路都走它，用户导出日志即带走整份清单）。
        ProtocolAudit.reset()
        ProtocolAudit.sink = ::appendLog
        // 车机声明快照同样按轮清空：上一台车的「可收清单」绝不能拿来裁这一台
        // （清单是 MIB3 突发两条专用消息的裁剪判据，串轮次会误裁）。
        AccessoryDeclaration.reset()
        // 导航订阅是链路级状态：上一轮车机的 0x5200 声明不能带到这一轮
        Iap2RouteGuidance.reset()
        stopRouteGuidanceHeartbeat()
        auditSummarizedCount = -1
        // RTSP 全量报文落盘（files/rtsp-YYYYMMDD.log）
        io.github.shaonialife.carptocar.util.RtspDump.init(context.filesDir)
        synchronized(connectionIntentLock) {
            sessionWanted = true
            compatSuppressed = false
            idleListening = false
        }
        // 新一次点击 = 新的重试预算（上一轮用完的三次不该算到这一轮头上）；
        // 令牌 +1 让还在退避睡眠里的旧线程作废，避免与手动这一轮并行交接
        reconnectGate.reset("新一轮手动启动连接")
        // 新一轮 = 新的链路状态：上一轮丢过的 wlan0 不影响这一轮的判定
        wifiLinkLost = false
        wifiWatchdog?.start()
        // 报文录制分界：一次点击 = 一段独立对话，事后按这行切分
        SessionTrace.sessionStart("用户点击启动连接")
        // 连接前体检（只读，不弹框）：与 MainActivity 的前置检查共用一个入口，
        // 同类结论 20 秒内只留一行摘要。这一轮日志里因此能直接看到「位置服务开没开」
        // 「本机蓝牙地址是不是占位」这些以前只能靠猜的东西。
        ConnectionPreflight.log(context) { line -> appendLog(line) }
        // 闸门 / 收尾状态各一行：如果有僵尸轮次或上一轮拆解没结束，这里立刻看得见，
        // 而不是等到几秒后只冒出一句「已有会话在处理中」。
        appendLog(attemptGate.describe())
        appendLog(sessionStop.describe())
        // 新一次用户点击 = 新的 5 分钟等待预算（断链重连不再重置，见 pendingWaitBudgetStartedAt）
        pendingWaitBudgetStartedAt = 0L
        pendingWaitGaveUp = false
        phaseHint = "蓝牙就绪，等待车机回连…"
        // 新会话 = 新的 NowPlaying 上下文：清去重键，否则同一首歌重连后不会被重推
        resetNowPlayingDedupe()
        ensureForegroundService(context, "连接启动")
        // 能力发布先于连接（catplay 的做法：CarPlayCtrlServer 在会话一开始就常驻广播
        // `_carplay-ctrl._tcp`，之后每 1s force_announce，收到车机邀请才建 AirPlay）。
        // 我们此前要等 0x5703 才注册，导致「车机发现手机」这一步总落在热点绑定之后，
        // 每轮多花 1~3 秒；现在启动连接即发布，换网时 ensureForNetwork 会自动重注册。
        ctrlAdvertiser?.resetInviteCount()
        BtSessionGate.clearRemoteDisconnectGrace()
        // 后台发布：start() 首次要读真实蓝牙 MAC（可能走 shell），不能在主线程做
        Bg.run("ctrl-publish") { ctrlAdvertiser?.start() }
        // 热点凭据预热（2026-12-22，见 docs/current/wifi-hotspot-prewarm-plan.md）：
        // 用上次成功建链的记忆，**只登记 WiFi 建议**（幂等/不弹框/不碰当前网络），
        // 让系统在蓝牙握手期间就把手机关联到车机热点。等真凭据（0x5703/0x4301）到达时，
        // autoJoinCarWifi 的 adoptIfAlreadyConnected 就能秒级复用，省掉 15s+20s 阶梯等待。
        // 不发 requestNetwork：凭据未确认前它可能连错热点/弹框/release 当前网络。
        Bg.run("wifi-prewarm") {
            if (!sessionWanted || connectCancelled) return@run
            val cached = NetworkMemory.pick(context)
            if (cached == null) {
                appendLog("WIFI 预热：无历史凭据，跳过（本轮等真凭据）")
                return@run
            }
            val ep = cached.endpoint
            if (!NetworkMemory.isCacheable(ep)) return@run
            val ok = wifiConnector?.registerSuggestion(ep.ssid, ep.passphrase, ep.securityType) == true
            appendLog(
                "WIFI 预热：登记 \"${ep.ssid}\" 的建议（${NetworkMemory.describeAge(cached.savedAtMillis)}成功过）" +
                    " → ${if (ok) "已登记，等系统后台关联" else "登记失败，沿用原流程"}",
            )
        }
        // 真车路径：手机主动连车机（SDP …caff 配件服务）
        // 测试台路径：监听手机侧 iPhone UUID，等 DiPlay/xcertplay 回连
        bluetoothClient?.start()
        bluetoothServer?.start()
        // 诊断（奥迪实测：手机与车机「蓝牙已连接」时车机不开放 CarPlay）：
        // 连之前把目标设备的蓝牙配置文件状态打出来，失败时一眼看出是不是这个原因。
        Bg.run("bt-profile-diag") {
            val target = appContext?.let { TargetDevicePrefs.get(it) } ?: return@run
            val connected = BtProfiles.connectedNames(context.applicationContext, target.address)
            appendLog(
                "BT-PROFILE: 连接前「${target.name}」的蓝牙配置文件状态=" +
                    (connected.takeIf { it.isNotEmpty() }?.joinToString("/") ?: "未连接"),
            )
        }
        // 音频配置守卫（2026-11-08，按宝马 fork 移植）：车机只要看到 HFP/A2DP 在线就
        // 不开放 iAP2 窗口，而我们断开之后它自己又会把配置文件拉回来——一次性断不够，
        // 得在整段建链期反复复查。iAP2 会话一并建立（或用户断开）就收工。
        startAudioProfileGuard()
    }

    /**
     * 测试台直连：把 PC 上跑的 `tools/mock/mock_carplay_sink.py` 当成一台「车机」，
     * 跳过蓝牙 iAP2 与热点入网，直接走 AirPlay 配对 → SETUP → 推流。
     *
     * 为什么需要（2026-11-11）：别克那几轮每次排障都要上车、等车机、还要被车机的
     * 状态干扰；而「我方发送端是否健全」本来就与车机无关。有了这条入口，怀疑手机侧
     * 时在办公室用一台电脑就能钉死——日志里 `[测试台]` 这一段不含任何车机噪声。
     *
     * 前提：手机与那台电脑在同一个局域网。这里只把进程绑到当前 WiFi（[WifiCarPlayConnector.adoptCurrentWifi]），
     * **不加入任何热点**——测试台既不发 0x4301，也没有热点可入。
     *
     * 不做的事：不注册 ctrl 广播、不跑蓝牙、不写 lastGoodEndpoint（那条快照只给真车机用，
     * 写进去会让后续「自动重绑」去连一个不存在的热点）。
     */
    fun connectTestSink(
        context: Context,
        host: String,
        port: Int,
    ) {
        val targetHost = host.trim()
        if (targetHost.isEmpty() || port !in 1..65_535) {
            appendLog("测试台: 地址无效——需要「IP:端口」，例如 192.168.1.11:7000（当前输入 \"$host:$port\"）")
            return
        }
        ensure(context)
        connectCancelled = false
        synchronized(connectionIntentLock) {
            sessionWanted = true
            compatSuppressed = false
            idleListening = false
        }
        pendingWaitBudgetStartedAt = 0L
        pendingWaitGaveUp = false
        phaseHint = "测试台：直连 $targetHost:$port…"
        SessionTrace.sessionStart("测试台直连")
        CarPlayService.start(context)
        Bg.run("test-sink-connect") {
            val bound = wifiConnector?.adoptCurrentWifi()
            if (bound == null) {
                appendLog(
                    "测试台: ⚠ 没绑定到任何 WiFi——测试台直连要求手机与那台电脑在同一局域网。" +
                        "请先连上同一个 WiFi 再点一次",
                )
                return@run
            }
            appendLog(
                "测试台: 目标 $targetHost:$port（已绑定当前 WiFi，跳过蓝牙与热点入网）" +
                    "——接下来是纯 AirPlay：OPTIONS → /info → pair-verify → SETUP → 推流",
            )
            val endpoint =
                Iap2SenderSession.CarPlayEndpoint(
                    ssid = CURRENT_WIFI_LABEL,
                    passphrase = "",
                    channel = 0,
                    securityType = 0,
                    airPlayPort = port,
                    deviceIdentifier = null,
                    publicKey = null,
                    sourceVersion = null,
                    ipAddresses = listOf(targetHost),
                )
            onCarPlayEndpoint(endpoint, "测试台", onCurrentWifi = true)
        }
    }

    /**
     * 「断开连接」（可在任意 Activity 实例上调用——操作的是真管线对象）。
     *
     * 收尾只允许一个执行者（[sessionStop]）：用户双击断开、通知栏动作与 BT 线程同时
     * 要求收尾时，第二个请求直接返回，不会把上一代的 `wifiConnector.release()` 拖到
     * 新一代刚绑好的网络上。真正的拆解在 [disconnectNow]。
     */
    fun disconnect(context: Context) {
        if (!sessionStop.request("用户断开")) {
            appendLog("STOP: 另一次收尾正在进行（${sessionStop.reason ?: "?"}）——本次不再重复拆解")
            return
        }
        try {
            disconnectNow(context)
        } finally {
            sessionStop.finish("用户断开")
        }
    }

    private fun disconnectNow(context: Context) {
        val hadProjection = CarPlayService.mediaProjection != null
        synchronized(connectionIntentLock) {
            // 不让已取消的会话被迟到的车机回连或上一轮邀请重新拉起。
            sessionWanted = false
            compatSuppressed = true
            idleListening = false
            pendingInviteAtMs = 0L
        }
        // 记下这一刀的时刻：车机固件 `mediaDisconnectTimeout=15000ms`，设备没被判
        // 「已移除」之前它只重开旧会话、不启动 AirPlay。出站循环据此强制冷却
        // （见 BtSessionGate.REACTIVATE_COOLDOWN_MILLIS）——否则用户断开后立刻
        // 再点「启动连接」，就会稳稳落在「给热点凭据但不开 7000 端口」的那条路上。
        BtSessionGate.noteManualStop()
        // 用户终态同样作废排队中的自动重试——它醒来第一件事就是检查 sessionWanted，
        // 但先让令牌变一次，日志就能明确写出「用户已断开，本次重试作废」
        reconnectGate.reset("用户手动断开")
        SessionTrace.sessionEnd("用户手动断开")
        pendingEndpointUpdate = null
        retireSession()
        // BT 控制会话只在这里（用户终态）退役，socket close 让保活读循环立刻退出：
        // 否则它阻塞到对端超时（实测 ~24s）才结束，用户取消后英雄卡持续转圈。
        // 配对中绝不能断——DiPlay 在隧道 iAP2 就绪前看到 RFCOMM 断开即判
        // bring-up failed 并拆整轮无线栈（含推流中的 AirPlay 会话，2026-10-16 实测）。
        detachActiveBtSessions()
        phaseHint = null
        CarPlayService
            .stop(context)
        bluetoothServer?.stop()
        bluetoothClient?.stop()
        ctrlAdvertiser?.stop()
        endpointBrowser?.stop()
        wifiConnector?.release()
        wifiWatchdog?.stop()
        boundCarSsid = null
        if (hadProjection) {
            // Android 14+：MediaProjection 与保活服务（mediaProjection FGS 类型）绑定，
            // 停服务会连带失效授权——下次连接需重新点「申请投屏权限」
            appendLog("已手动断开并停止保活服务（常亮已恢复）；投屏授权已随服务停止失效，下次连接如需声音请重新申请")
        } else {
            appendLog("已手动断开并停止保活服务（常亮已恢复）")
        }
    }

    /** 上次打出审计汇总时的条目数（-1 = 本轮还没打过；用于「只在有新问题时补一行」）。 */
    private var auditSummarizedCount = 0

    /**
     * 把「本轮发现的协议不一致」汇总成一行。
     *
     * 实时逐条输出由 [ProtocolAudit.sink] 负责（每条问题当场进日志），这里只补**汇总**——
     * 用户反馈「连不上」时最想一眼看到的是「这一轮到底有几处不对、都是哪几类」，
     * 而不是在几百行日志里翻 `PROTO!`。按条目数去重，因此 [retireSession] 在每轮配对
     * 起步时也会被调用也不会刷屏（那时条目数没变）。
     */
    private fun flushProtocolAudit(reason: String) {
        val total = ProtocolAudit.snapshot().size
        if (total == auditSummarizedCount) return
        auditSummarizedCount = total
        if (total == 0) {
            appendLog(ProtocolAudit.summary())
        } else {
            appendLog("PROTO 审计（$reason）：${ProtocolAudit.summary()}")
        }
    }

    /** 会话结束/新周期开始前彻底退役上一代会话（旧管线泄漏会累积编码器/虚拟显示器，最终 dequeueBuffer -19）。 */
    fun retireSession() {
        synchronized(sessionLifecycleLock) {
            connectionAttempt.incrementAndGet()
            retireSessionResources()
            attemptGate.end("会话退役")
        }
    }

    private fun retireSessionResources() {
        val retired = currentClient
        currentClient = null
        proactiveAudioScheduled.set(false)
        resourceStreams?.close()
        resourceStreams = null
        retired?.cancelled = true
        callWatcher?.interrupt()
        callWatcher = null
        // 只断车机视频通道，不拆 CarLife 劫持本身：本方法在每轮配对起步也会执行，
        // 而 CarLife 连接与 GOP 缓存要跨会话保留（用户可以在会话中途才进「无线连接」）。
        SourceRouter.detachVideo()
        // 回调属于上一轮会话（捕获了旧的 appendLog 语境），退役时一并摘掉。
        CarLifeHijack.onActualStreamSize = null
        // 注意：onNaviSourceDisconnected 不再在这里置 null。它在 init 里进程级注册，
        // 且每轮配对起步都会 retire——一旦置空就再没人重装，引擎断开事件会永久丢失。
        // 跨轮误触发改由 onCarLifeNavSourceDisconnected 内部的活跃态守卫拦截。
        // 导航引导心跳/订阅状态同样按轮清理：留着会在断开后继续打 10s 空转节拍，
        // 新一轮车机若重新订阅 0x5200 还会收到上一轮的旧诱导快照。
        stopRouteGuidanceHeartbeat()
        Iap2RouteGuidance.reset()
        videoSender?.stop()
        videoSender = null
        clusterVideoSender?.stop()
        clusterVideoSender = null
        audioSender?.stop()
        audioSender = null
        // 导航独立流（实验）随会话一起收：留着会在下一轮被当成「已建好」而跳过重建
        navAudioSender?.stop()
        navAudioSender = null
        activeNavAudioProfile = null
        navigationDucking?.close()
        navigationDucking = null
        // 麦克风上行跟着音频流一起收：车机那边流一停就不会再推，留着端口空转没意义。
        // stop() 里会落 wav 并打一行 `MIC: 结论——…`，所以必须在会话日志收尾之前调。
        micUplink?.stop()
        micUplink = null
        closeAmcarMicBridge()
        // 通话场景标记必须随会话清掉：留着的话下一轮会被当成「已经在通话档」，
        // 进入通话时 switchAudioScene 直接返回 true，一条通话流都不会建。
        audioInCallMode = false
        activeCallProfile = null
        rejectedCallProfileKey = null
        currentSharedSecret = null
        currentAudioHost = null
        // 本机应用态静默收尾（此刻会话正在拆，补发没人收，只会在日志里留一条发送失败）
        appStateReporter.stop(publishFinal = false)
        retired?.let {
            // 规范第 9~10 步：先按条拆流、再拆会话，最后才关 TCP。只有真正建过流的会话
            // 才值得走这条路——配对阶段就失败的会话没有任何东西可拆，直接关 socket 最快。
            if (it.hasActiveStreams) {
                appendLog("CTRL: 会话仍在——按规范先拆流/拆会话（TEARDOWN）再关控制通道")
                it.closeGracefully()
            } else {
                it.close()
            }
        }
        // 注意：这里绝不能 detach BT 控制会话。本方法在每轮配对起步时也会执行，
        // 而 DiPlay 在 WiFi 隧道就绪前看到 RFCOMM 断开即判 bring-up failed、
        // closeWirelessStack 拆掉整轮无线栈（Bonjour/热点/AirPlay 服务），把已建立
        // 甚至正在推流的 AirPlay 会话一起拆掉——「连上约 3 秒即断」循环的根因
        // （2026-10-16 实测）。BT 退役只在用户终态做，见 disconnect()。
        // 解除会话静默：出站探测恢复（下次会话建立时会再次置位）
        BtSessionGate.sessionActive = false
        BtSessionGate.clearBluetoothHandedOff()
        // 协议一致性汇总：放在最后一行，拆链原因与问题清单一前一后，反馈日志时最上面、
        // 最下面各有一条结论，不用翻中间过程。
        flushProtocolAudit("会话退役")
    }

    /** 会话已建立且投影就绪、但音频尚未启动时，动态补启（投影授权晚于连接的场景）。 */
    @Synchronized
    fun maybeStartAudioNow(context: Context) {
        val client =
            currentClient ?: run {
                appendLog("MODE: 投屏已就绪（当前无会话——下次连接时自动启用音频）")
                return
            }
        val secret = currentSharedSecret
        if (secret == null) {
            appendLog("MODE: 明文会话（未配对）无共享密钥——不补启音频")
            return
        }
        if (audioSender?.isRunning == true) return
        appendLog("MODE: 会话进行中，动态补启音频通道…")
        if (startAudioChannel(context, client, secret, currentAudioHost) && client.record()) {
            onRecordedAll()
        }
    }

    /**
     * 源端播放状态：登记播放周期，具体资源与音频流切换统一在会话工作线程执行。
     *
     * 与控制事件同一套互斥双路径：装配了协议门面就走 Registry 的 FIRST_MATCH
     * （`CarPlayModule.onPlaybackIntent` 委托回 [applyPlaybackIntent]），
     * 未装配直接调本地函数；两路共用同一份实现，不会重复调和资源。
     */
    fun onSourceAudioPlayback(
        media: Boolean,
        navigation: Boolean,
        newMediaIntent: Boolean = false,
    ) {
        applyNavigationDucking(navigation)
        if (ProtocolRegistry.hasConsumer(Capability.PLAYBACK_INTENT)) {
            ProtocolRegistry.route(
                ProtocolEvent.PlaybackIntent(
                    media = media,
                    navigation = navigation,
                    newMediaIntent = newMediaIntent,
                    from = ProtocolId.CARLIFE,
                ),
                Delivery.FIRST_MATCH,
            )
            return
        }
        applyPlaybackIntent(media, navigation, newMediaIntent)
    }

    /**
     * 导航播报压低：TTS 边沿的**汇聚点**（9240/9241 两条路都经 onSourceAudioPlayback）。
     * 放在路由之前，协议门面装配与否都生效。只在 101 导航流真在跑时发——否则
     * 给一条不存在的流发 duck 只会把音乐压低却没有导航补偿。
     */
    private fun applyNavigationDucking(navigation: Boolean) {
        val ducking = navigationDucking ?: return
        if (navigation) {
            ducking.begin()
        } else {
            ducking.end()
        }
    }

    /** 播放意图的唯一实现：门面委托与未装配路径都落在这里。 */
    private fun applyPlaybackIntent(
        media: Boolean,
        navigation: Boolean,
        newMediaIntent: Boolean,
    ) {
        audioIntent.setPlayback(media, navigation, newMediaIntent)
        resourceStreams?.reconcile()
    }

    /**
     * 0x5703 到达（拿到车机热点凭据）立即执行——真车 0x4301 的前置条件：
     * 车机在 WiFi 网络上发现手机的 `_carplay-ctrl._tcp`（TXT id=真实蓝牙 MAC）后
     * 主动发 `GET /ctrl-int/1/connect` 邀请，邀请被接受才发 0x4301。
     * 因此这里必须：绑车机 WiFi → 广播 ctrl；晚于 0x4300 则双方互等死锁（Audi 实测）。
     */
    fun onWifiCredentials(wifi: Iap2SenderSession.WifiConfiguration) {
        // 会话推流中收到的 0x5703 是冗余凭据（DiPlay 控制器周期重连会重发一轮
        // Phase 1，2026-10-15 实测「连上后自动断开」循环的推手之一）：此时再走绑定
        // 流程会 release+重绑进程网络（扰动正在推流的 socket）、force 重注册 ctrl
        // mDNS（DiPlay 视为手机重新上线、再拉一轮 RFCOMM）。只刷新密码缓存。
        if (videoSender?.isRunning == true) {
            lastWifiPsk = wifi.passphrase
            lastCarWifi = wifi
            appendLog("0x5703 冗余凭据（会话推流中）——保持现有 WiFi 绑定与 ctrl 广播不变")
            return
        }
        ssidSink?.invoke(wifi.ssid)
        lastWifiPsk = wifi.passphrase
        // 完整凭据留给「网络被动断开后自动重绑」用（见 onCarWifiLost）
        lastCarWifi = wifi
        phaseHint = "拿到车机热点凭据，绑定 WiFi…"
        appendLog(">>> 拿到车机热点凭据（0x5703）——立即绑定 WiFi + 广播 _carplay-ctrl")
        // ctrl 广播已在 startConnection 时发布（catplay：连接前保持发布能力在线）。
        // 这里登记 SSID 并让注册对齐一次（手机若已手动连在车机热点上、自动加入不可用
        // 时这是唯一一次重注册机会）；加入热点后 bindCarWifiAndRegister 还会 force
        // 重注册，把组播落到车机所在网络（真车实测必需）。
        ctrlAdvertiser?.ensureForNetwork(wifi.ssid)
        appendLog("CTRL: 广播已在启动连接时发布，此处对齐到热点 ${wifi.ssid}")
        // 预热命中校验（2026-12-22）：不能只比缓存 SSID 字符串就宣称"可走复用快路"——
        // 荣耀 Magic7 Pro 上读不到 SSID，字符串对上了复用判定仍会误判 ABSENT，
        // 预热登记的建议反而被下一轮 release 拆掉。这里查真实网络状态（含按网关网段认领），
        // 只有确实可复用才记"命中"，否则如实说明还要走判定。
        appContext?.let { NetworkMemory.pick(it) }?.let { cached ->
            val ssidMatched = cached.endpoint.ssid == wifi.ssid
            val reusable =
                wifiConnector?.let { connector ->
                    val observation =
                        CarNetworkReadiness.inspect(
                            connector.networkSnapshot(wifi.ssid, currentCarGateway),
                        )
                    NetworkReusePolicy.decide(observation) !is NetworkReusePolicy.Decision.Rejoin
                } == true
            appendLog(
                when {
                    !ssidMatched ->
                        "WIFI 预热未命中：缓存 ${cached.endpoint.ssid} ≠ 本轮 ${wifi.ssid}——以真凭据为准"
                    reusable ->
                        "WIFI 预热命中：${wifi.ssid} 已真实可复用（含按网关网段认领），本轮可走复用快路"
                    else ->
                        "WIFI 预热建议已登记但网络尚未就绪——本轮仍按真实网络判定入网"
                },
            )
        }
        // 绑定与切换统一走自动加入流程：bindCurrentWifi 是「任意 WiFi 即成功」的盲绑，
        // 手机连着公司 WiFi 时会误判已在车机热点（ctrl 广播落在错误网络 → 双方互等死锁），
        // 必须先核对真实 SSID 再决定绑定或切换
        autoJoinCarWifi(wifi)
    }

    /**
     * 车机热点**被动断开**后的处置：留痕、告知、原地重绑一次。
     *
     * 旧实现只做前三件里的两件（改提示 + 写日志），不重绑。后果在 2026-11-01 日志里
     * 看得很清楚：断链后 8 秒重绑发生、再 8 秒 CarLife 引擎报「7240 未监听」——
     * 引擎在等网络回来，而旧代码从来不会把网络拉回来，只能等下一轮连接流程重建。
     *
     * 重绑的范围刻意收窄：**只把网络拉回来**，不主动重建 CarPlay 会话。会话重建要
     * 重新配对/建链，会把 CarLife 引擎再踢一次（它比 AirPlay 更脆），风险远大于收益。
     * 因此这里明确写进日志：本轮会话仍需重建，重绑只是让下一次能连上。
     */
    private fun onCarWifiLost(
        ssid: String,
        isCurrentLoss: () -> Boolean,
    ) {
        synchronized(sessionLifecycleLock) {
            if (!isCurrentLoss()) return
            val label = ssid.ifBlank { "车机热点" }
            boundCarSsid = null
            wifiLinkLost = true
            currentClient?.let { active ->
                endClientSession(active, "车机热点已断开")
            }
            if (BtSessionGate.passiveGraceRemainingMillis() > 0L) {
                appendLog("WIFI: 车机热点 \"$label\" 随会话结束断开——保持被动等待车机重连，不立即发起入网重试")
                return
            }
            phaseHint = "车机热点已断开（$label）"
            appendLog(">>> 车机热点 \"$label\" 已断开——走它的 socket 已随网络销毁，本轮会话不会自愈")
            val target = lastCarWifi
            if (target == null) {
                // 本轮压根没拿到过凭据（0x5703 与 0x4301 都没到 / 用户手动连的）：
                // 没有密码就发不出入网请求，只能提示
                appendLog("WIFI: 本轮没有热点凭据（0x5703/0x4301 都未到）——无法自动重绑")
                uiHintSink?.invoke("车机热点 \"$label\" 已断开——请重新启动连接")
                return
            }
            if (!sessionWanted) {
                appendLog("WIFI: 用户已主动断开——不自动重绑")
                return
            }
            val now = android.os.SystemClock.uptimeMillis()
            synchronized(wifiRebindLock) {
                if (now - lastWifiRebindAt < WIFI_REBIND_MIN_INTERVAL_MS) {
                    appendLog("WIFI: ${WIFI_REBIND_MIN_INTERVAL_MS / 1_000}s 内已重绑过一次——跳过这次抖动")
                    return
                }
                lastWifiRebindAt = now
            }
            uiHintSink?.invoke("车机热点 \"$label\" 已断开——正在自动重绑")
            appendLog("WIFI: 自动重绑车机热点 \"${target.ssid}\"——只恢复网络，本轮 CarPlay 会话仍需重建")
            autoJoinCarWifi(target, isCurrentLoss)
        }
    }

    /**
     * 校对真实 WiFi 并加入车机热点——**全程不要求用户点任何东西**。
     *
     * 入网分三层（详见 [WifiCarPlayConnector] 类注释），由 [joinCarWifiOnce] 落地：
     *  1. 复用它已连上的那条热点（零交互）；
     *  2. 登记 WiFi 建议后等系统自己关联（零交互，授权过一次后长期有效）；
     *  3. `WifiNetworkSpecifier` 应用专属网络（唯一会弹系统确认框的一层，只作兜底）。
     *
     * 各环节检查 [connectCancelled]——用户取消后不得继续跑（否则 phaseHint 被覆盖、
     * ctrl 广播被重新拉起，表现为「取消不了」）。
     */
    private fun autoJoinCarWifi(
        wifi: Iap2SenderSession.WifiConfiguration,
        stillWanted: () -> Boolean = { true },
    ) {
        Bg.run("wifi-auto-join") {
            if (!stillWanted()) return@run
            // Shizuku 已移除：没有 shell 特权，直接走「应用专属网络」路径（无需特权）。
            val shellReady = false
            // 1) WLAN 开关。shell 不可用时跳过检查——requestNetwork 会以 Unavailable 反馈。
            if (shellReady && shellWifiDisabled() && !waitForWifiEnabled()) return@run
            if (connectCancelled) return@run
            // 1.5) 先登记 WiFi 建议（幂等，不弹框）：登记越早，系统越可能在我们要用时
            // 就已经把手机连上热点。授权过一次后系统进范围自动关联，这是无人点屏的
            // 唯一可行路径（BMW iD9 只给 27s，人来不及点就断链）。
            wifiConnector?.registerSuggestion(wifi.ssid, wifi.passphrase, wifi.securityType)
            if (!stillWanted()) return@run
            // 2) 入网（复用 → 静默 → 确认框，见 joinCarWifiOnce）
            when (val result = joinCarWifiSpecifier(wifi, shellReady)) {
                is WifiCarPlayConnector.JoinResult.Joined -> Unit

                WifiCarPlayConnector.JoinResult.Unsupported -> {
                    appendLog("WIFI: 热点安全类型 ${wifi.securityType} 无法用应用专属网络表达——退回系统级加入")
                    legacyJoinCarWifi(wifi, shellReady)
                }

                WifiCarPlayConnector.JoinResult.Unavailable -> retryJoinSpecifierSilently(wifi, shellReady)
            }
        }
    }

    /**
     * 入网入口（三层策略见 [joinCarWifiOnce]）：成功后进程网络已绑定、ctrl 广播已重注册。
     *
     * 系统里保存过同名热点时**只记日志、不删除、不询问**——保留它对「静默自动连」有利，
     * 详见 [noteSavedNetworkIfAny]。
     */
    private fun joinCarWifiSpecifier(
        wifi: Iap2SenderSession.WifiConfiguration,
        shellReady: Boolean,
        force: Boolean = false,
    ): WifiCarPlayConnector.JoinResult {
        val connector = wifiConnector ?: return WifiCarPlayConnector.JoinResult.Unavailable
        if (shellReady) {
            noteSavedNetworkIfAny(wifi.ssid)
            if (connectCancelled) return WifiCarPlayConnector.JoinResult.Unavailable
        }
        phaseHint = "正在加入车机热点 ${wifi.ssid}…（不影响移动数据）"
        val result = joinCarWifiOnce(connector, wifi, force)
        if (result is WifiCarPlayConnector.JoinResult.Joined) {
            boundCarSsid = wifi.ssid
            if (wifiLinkLost) {
                // 会话已经死过一次，重绑成功也不代表它能自己活过来——只把状态摆正
                wifiLinkLost = false
                appendLog("WIFI: 车机热点已重新绑定——网络恢复，本轮会话需重建后才生效")
            }
            phaseHint = "已加入车机热点"
            // 关键时机：bindProcessToNetwork 完成后再注册，车机才能看到 ctrl 广播
            ctrlAdvertiser?.ensureForNetwork(wifi.ssid, force = true, network = connector.currentNetwork)
            appendLog(">>> WiFi 已就位（车机热点），ctrl 广播已重新注册，等待车机 ctrl 邀请")
        } else {
            // 取消态也必须留痕：旧实现用 `if (!connectCancelled)` 把失败日志挡掉，
            // 于是「车机 27s 超时掐断 BT → 本轮加入被静默取消」在日志里完全消失，
            // 现场只剩「发起加入」一行、后面什么都没有，根本无从判断卡在哪一步。
            appendLog(
                "WIFI: 应用专属网络加入未成功（${result.javaClass.simpleName}）" +
                    if (connectCancelled) "——本轮已被取消（车机链路已断开），下一轮重来" else "",
            )
        }
        return result
    }

    /**
     * 「这条热点还能不能直接复用」的唯一判定入口（[NetworkReusePolicy] 落地处）。
     *
     * 为什么不再用 `boundCarSsid == ssid && currentNetwork != null`：那是**我们自己记的账**。
     * 系统在下面悄悄换过网络（热点掉了、被 ROM 踢回家里那条）时，账本还写着车机热点、
     * `currentNetwork` 也非空，于是「复用」的其实是家里那条 WiFi——之后 mDNS、ctrl 广播、
     * 建链全打在错的网络上，日志里却只有一句「已绑定车机热点，跳过重复绑定」。
     *
     * 三种「网络在」的形态要分开处置（这正是 2026-11-11 那晚 `手机提前挂在车机热点上`
     * 这个疑点一直说不清的原因——旧日志里它们全是同一句「绑定失败」）：
     *  - 已绑定且有地址 → 直接复用；
     *  - 系统已关联、进程没绑 → 补一次 `bindProcessToNetwork`（零交互）；
     *  - 关联上了但没地址（DHCP 未完成）→ **等地址**，绝不重新发 specifier
     *    （`joinCarPlayNetwork` 第一行就是 `release()`，会把正在建立的网络拆掉）。
     *
     * @param waitForAddress 允许为「网络在但没地址」等一小会儿。**调用方在 BT 回调线程上
     *   时必须传 false**：那里阻塞的是车机链路的读循环，等地址该交给后台入网线程。
     * @return 可用的网络；null = 真的不可用（或必须是别的热点），调用方走完整入网
     */
    private fun tryReuseCarNetwork(
        connector: WifiCarPlayConnector,
        expectedSsid: String,
        where: String,
        waitForAddress: Boolean = true,
        expectedGateway: String? = null,
    ): android.net.Network? {
        val observation =
            CarNetworkReadiness.inspect(connector.networkSnapshot(expectedSsid, expectedGateway))
        val decision = NetworkReusePolicy.decide(observation)
        if (NetworkReusePolicy.shouldLog(decision)) {
            appendLog("WIFI[$where] " + NetworkReusePolicy.describe(decision))
        }
        return when (decision) {
            is NetworkReusePolicy.Decision.Reuse -> connector.currentUsableNetwork()
            is NetworkReusePolicy.Decision.AdoptNow -> {
                // 两种证据都只差一次 bind：SSID 能读到走精确认领，读不到走本轮网关同 /24 认领。
                val bound =
                    if (observation.state == CarNetworkReadiness.State.ADOPT_BY_SUBNET) {
                        connector.adoptByGateway(observation.snapshot.expectedGateway)
                    } else {
                        connector.adoptAssociated(expectedSsid)
                    }
                if (bound != null) {
                    boundCarSsid = expectedSsid
                    appendLog("WIFI[$where] 只补了一次绑定就可用（零交互）——没有重新入网")
                }
                bound
            }
            is NetworkReusePolicy.Decision.WaitForAddress -> {
                if (!waitForAddress) {
                    // 在 BT 回调线程上不能睡：交给后台入网流程按同一份判定继续等
                    appendLog("WIFI[$where] 网络在但没地址——交给后台入网流程等它就绪（这里不睡）")
                    return null
                }
                appendLog(
                    "WIFI[$where] 等 DHCP 给出地址（最多 ${decision.waitMillis}ms）——" +
                        "期间不发 specifier（那会 release 掉正在建立的这条网络）",
                )
                val waited = connector.awaitAssociation(expectedSsid, decision.waitMillis) { connectCancelled }
                if (waited != null) {
                    boundCarSsid = expectedSsid
                    appendLog("WIFI[$where] 地址已到——\"$expectedSsid\" 直接复用，本轮没有重新入网")
                } else {
                    appendLog("WIFI[$where] ${decision.waitMillis}ms 内仍未就绪——按「不可用」处理，重新入网")
                }
                waited
            }
            is NetworkReusePolicy.Decision.Rejoin -> null
        }
    }

    /**
     * 真正发起一次入网请求——**同一 SSID 全程只允许一次在跑**。
     *
     * 为什么必须互斥：`WifiCarPlayConnector.joinCarPlayNetwork` 第一行是 `release()`
     * （注销回调 + 解绑进程网络）。两个线程同时要同一个 SSID 时，后来的那次会把
     * 先发的那次**就地注销**：先发的永远等不到 onAvailable（白等 15s 超时），
     * `onNetworkLost` 也随回调一起消失（于是自动重绑整条链路失效）。
     * 2026-11-02 日志里「06.581 / 06.586 两行加入 + 28 秒才连上 + 断网时没有任何
     * 断开日志」就是它，三处症状是同一个 bug。
     *
     * @param force 用户显式点了「重试」——绕过 [WIFI_JOIN_DEDUPE_MS] 去重窗口
     *   （那次失败是用户面前的，重试是他明确要求的动作）。
     */
    private fun joinCarWifiOnce(
        connector: WifiCarPlayConnector,
        wifi: Iap2SenderSession.WifiConfiguration,
        force: Boolean,
    ): WifiCarPlayConnector.JoinResult {
        // 复用判定（不再只看 `boundCarSsid` 这本账，见 tryReuseCarNetwork）：
        // 「已绑定且就绪」「已关联只差绑定」都算复用成功；「关联了但没地址」会先等一小会儿；
        // 只有「真的掉了」或「绑着的不是这条」才往下走完整入网。
        tryReuseCarNetwork(connector, wifi.ssid, "入网前", expectedGateway = currentCarGateway)?.let { reused ->
            appendLog("WIFI: 应用专属网络已在位——跳过重复加入（只复用网络，认证照常重做）")
            return WifiCarPlayConnector.JoinResult.Joined(reused)
        }
        return when (val decision = wifiJoinGate.decide(wifi.ssid, android.os.SystemClock.uptimeMillis(), force)) {
            is WifiJoinGate.Decision.Skip -> {
                appendLog(
                    "WIFI: \"${wifi.ssid}\" ${decision.sinceMillis / 1_000}s 前刚加入失败——" +
                        "${WIFI_JOIN_DEDUPE_MS / 1_000}s 去重窗口内不重复请求" +
                        "（再发一次会把可能在跑的那次 release 掉）",
                )
                WifiCarPlayConnector.JoinResult.Unavailable
            }

            is WifiJoinGate.Decision.Wait -> {
                appendLog(
                    "WIFI: \"${wifi.ssid}\" 已有一次入网请求在跑——等它的结果，" +
                        "不重复请求（再发一次会把在跑的那次 release 掉）",
                )
                val ok = decision.ticket.await(SPECIFIER_JOIN_TIMEOUT_MS + SPECIFIER_JOIN_GRACE_MS + 5_000L)
                val network = connector.currentUsableNetwork()
                if (ok == true && network != null) {
                    appendLog("WIFI: 等到的结果是「已加入」——直接复用那条网络（$network）")
                    WifiCarPlayConnector.JoinResult.Joined(network)
                } else {
                    WifiCarPlayConnector.JoinResult.Unavailable
                }
            }

            is WifiJoinGate.Decision.Run -> {
                // **顺序与 1.0.7 一致：复用 → specifier → 建议兜底**，全程无弹框。
                //  1) 复用：系统已连在该热点上 → 只 bindProcessToNetwork，零交互；
                //  2) specifier：1.0.7 唯一的一条路。既有授权/关联记录还在时系统会
                //     静默满足、不弹框，实测整车链路 6 秒内完成；
                //  3) 建议：只有 specifier 真进不来才登记，等系统自己关联（授权过一次
                //     后长期有效）。排在最后是因为它会让快路先白等一轮。
                val adopted = connector.adoptIfAlreadyConnected(wifi.ssid)
                if (adopted != null) {
                    // 参考实现 OcarPlay 的 CURRENT_WIFI_REUSE 语义：
                    // `verified_previous_transport=true / fresh_authentication_required=true /
                    //  network_switch=false` —— 复用的只是**网络**（L2 已关联），
                    // 认证/会话状态一律不继承，本轮照常从配对重新做一遍。
                    // 写这一行是为了让「复用」在日志里不再等于「沿用上次结果」。
                    appendLog(
                        "WIFI: 复用系统已连热点 \"${wifi.ssid}\"（$adopted）——只复用网络，" +
                            "认证不继承：本轮仍重新做一遍配对/会话认证",
                    )
                }
                val result =
                    if (adopted != null) {
                        WifiCarPlayConnector.JoinResult.Joined(adopted)
                    } else {
                        joinSpecifierThenSuggestion(connector, wifi)
                    }
                wifiJoinGate.finish(
                    decision.ticket,
                    result is WifiCarPlayConnector.JoinResult.Joined,
                    android.os.SystemClock.uptimeMillis(),
                )
                result
            }
        }
    }

    /**
     * specifier 与建议通道的先后：**先 specifier（1.0.7 原样），失败才退回建议**。
     *
     * 这条顺序是被实车纠正过一次的：1.2.30/1.2.31 一版曾把「建议」放到 specifier 之前，
     * 依据是 2026-10-29 宝马 iD9 日志里「specifier 每次都要人在系统确认框上点连接」。
     * 但用户对 1.0.7 的实测是**纯 specifier 一路静默**（1.0.7 里根本没有建议通道）——
     * 说明系统对该热点的授权/关联记录还在时，`requestNetwork` 会被**静默满足、不弹框**；
     * 而建议层排在前面反而每轮先白等 12 秒，把快路挤掉。
     *
     * 所以现在：specifier 先上（本机不弹框、有既有授权时毫秒级满足），只有它真的
     * 进不来（`Unavailable`）才登记建议、等系统自己关联——两种机型都被覆盖，
     * 且「不需要点」这一点与 1.0.7 完全一致。
     */
    private fun joinSpecifierThenSuggestion(
        connector: WifiCarPlayConnector,
        wifi: Iap2SenderSession.WifiConfiguration,
    ): WifiCarPlayConnector.JoinResult {
        appendLog(
            ">>> 以应用专属网络加入 \"${wifi.ssid}\"（不保存为系统 WiFi，其它应用继续走 4G/5G）",
        )
        val specifier =
            try {
                connector.joinCarPlayNetwork(
                    ssid = wifi.ssid,
                    passphrase = wifi.passphrase,
                    securityType = wifi.securityType,
                    timeoutMillis = SPECIFIER_JOIN_TIMEOUT_MS,
                    graceMillis = SPECIFIER_JOIN_GRACE_MS,
                    isCancelled = { connectCancelled },
                )
            } catch (error: Exception) {
                appendLog("WIFI: 入网请求异常 - ${error.message ?: error.javaClass.simpleName}")
                WifiCarPlayConnector.JoinResult.Unavailable
            }
        if (specifier is WifiCarPlayConnector.JoinResult.Joined) return specifier
        if (specifier is WifiCarPlayConnector.JoinResult.Unsupported) return specifier
        if (connectCancelled) return specifier

        // specifier 没进来：登记建议（后台生效，系统自己关联，全程不出确认框）。
        // 连续失败两次就说明本机这条通道不可用/未授权，不再每轮白等。
        if (!silentJoinPolicy.shouldTrySilently(wifi.ssid)) {
            appendLog(
                "WIFI: \"${wifi.ssid}\" 建议通道已连续 ${SILENT_JOIN_MAX_MISSES} 次未成" +
                    "（本机不可用或未授权）——本轮到此为止，不弹任何框",
            )
            return specifier
        }
        phaseHint = "正在自动加入车机热点 ${wifi.ssid}…（无需操作）"
        appendLog(
            ">>> specifier 未进来，改登记热点建议让系统自己关联" +
                "（不弹确认框，最多 ${SUGGESTION_SILENT_WAIT_MS / 1_000}s）",
        )
        val silent =
            connector.joinSilentlyBySuggestion(
                ssid = wifi.ssid,
                passphrase = wifi.passphrase,
                securityType = wifi.securityType,
                timeoutMillis = SUGGESTION_SILENT_WAIT_MS,
                isCancelled = { connectCancelled },
            )
        silentJoinPolicy.recordResult(wifi.ssid, silent != null)
        if (silent != null) {
            appendLog(">>> 静默入网成功：\"${wifi.ssid}\" 已由系统自动连上并绑定（全程无弹框）")
            return WifiCarPlayConnector.JoinResult.Joined(silent)
        }
        return specifier
    }

    /**
     * 系统里已保存同名热点时**只记一行日志，不再问用户**（2026-11-08 起）。
     *
     * 旧实现弹「清除保存 / 保留」——而「保留」其实对我们更有利：系统保存了它，进入范围
     * 就会自动连上，`adoptIfAlreadyConnected` 直接复用绑定，正是「静默自动连」最省事的
     * 一条路。删除只影响「系统会不会全局自动连」，与本轮连接无关，却要人点一下。
     *
     * 所以现在一律保留、一律不打扰：问也不问，删也不删。每个 SSID 只记一次日志。
     */
    private fun noteSavedNetworkIfAny(ssid: String) {
        if (!forgetPromptHandled.add(ssid)) return
        val ids = savedNetworkIds(ssid)
        if (ids.isEmpty()) return
        appendLog(
            "WIFI: 系统里已保存热点 \"$ssid\"（netId=${ids.joinToString(",")}）" +
                "——保留它（进范围会自动连上，正好走静默复用），不删除、不再询问",
        )
    }

    /** 查系统已保存的、SSID 与目标完全一致的网络 id（`cmd wifi list-networks`）。 */
    private fun savedNetworkIds(ssid: String): List<Int> {
        val listing = SysShell.exec("cmd wifi list-networks", 5_000L)
        if (!listing.ok) {
            appendLog("WIFI: 无法读取系统已保存网络（exit=${listing.exitCode}）——跳过检查")
            return emptyList()
        }
        return WifiSavedNetworks.idsOf(listing.output, ssid)
    }

    /** WiFi 未开启时的引导与等待；true = 已开启可继续。 */
    private fun waitForWifiEnabled(): Boolean {
        val open =
            askWifiJoinChoice(
                DialogSpec(
                    title = "WiFi 未开启",
                    message = "连接车机热点需要打开手机 WLAN。是否打开 WLAN 设置？",
                    positive = "打开 WLAN 设置",
                    negative = "取消",
                ),
            )
        if (connectCancelled) return false
        when (open) {
            true -> {
                openWlanSettings()
                uiHintSink?.invoke("请在 WLAN 设置中打开 WiFi 开关")
            }

            false -> {
                phaseHint = "已取消——连接车机热点需要开启 WLAN"
                appendLog("WIFI: 用户取消——自动加入中止（WiFi 未开启）")
                return false
            }

            null -> {
                phaseHint = "WiFi 未开启——连接车机热点需要开启 WLAN"
                appendLog("WIFI: 弹窗无人应答——自动加入中止（WiFi 未开启）")
                return false
            }
        }
        var waited = 0
        while (shellWifiDisabled() && waited < WLAN_WAIT_TIMEOUT_MS && !connectCancelled) {
            if (waited == 0) {
                phaseHint = "等待打开 WLAN（最长 120 秒，取消连接可中止）"
                appendLog("WIFI: 等待用户打开 WLAN（最长 120 秒，取消连接可中止）")
            }
            Thread.sleep(2_000)
            waited += 2_000
        }
        if (connectCancelled) {
            phaseHint = "已取消连接"
            return false
        }
        if (shellWifiDisabled()) {
            phaseHint = "WiFi 未开启——无法连接车机热点"
            appendLog("WIFI: 等待超时 WiFi 仍未开启——自动加入中止，请打开 WLAN 后重新连接")
            return false
        }
        return true
    }

    /**
     * 应用专属网络被系统拒绝/超时：**不再弹窗问用户**，自己静默再试几轮。
     *
     * 旧实现在这里弹「重试 / 打开 WLAN 设置」：车上没人点屏，90 秒后按无人应答中止，
     * 用户回来只看到「未能加入车机热点」。可「点重试」和「自动再试一次」做的事完全
     * 一样，唯一区别是要人点——所以直接自动做，用次数兜住（热点不在范围时别无限怼）。
     *
     * @return true = 重试中连上了
     */
    private fun retryJoinSpecifierSilently(
        wifi: Iap2SenderSession.WifiConfiguration,
        shellReady: Boolean,
    ): Boolean {
        for (attempt in 1..SPECIFIER_AUTO_RETRY_TIMES) {
            if (connectCancelled) return false
            phaseHint = "正在重试加入车机热点 ${wifi.ssid}…（无需操作）"
            appendLog(
                "WIFI: 自动重试加入 \"${wifi.ssid}\"（第 $attempt/${SPECIFIER_AUTO_RETRY_TIMES} 次，无需操作）",
            )
            sleepQuietly(SPECIFIER_RETRY_GAP_MS)
            if (connectCancelled) return false
            // force：绕过 5 秒去重窗口——这一轮本来就该重发
            when (val retry = joinCarWifiSpecifier(wifi, shellReady, force = true)) {
                is WifiCarPlayConnector.JoinResult.Joined -> return true
                WifiCarPlayConnector.JoinResult.Unsupported -> {
                    legacyJoinCarWifi(wifi, shellReady)
                    return false
                }
                WifiCarPlayConnector.JoinResult.Unavailable -> Unit
            }
        }
        phaseHint = "未能加入车机热点——下一轮连接会自动再试"
        appendLog(
            "WIFI: 自动重试 ${SPECIFIER_AUTO_RETRY_TIMES} 次仍未加入 \"${wifi.ssid}\"——" +
                "本轮到此为止，不打扰用户（下次连接会重新走「复用 → specifier → 建议」）",
        )
        return false
    }

    /**
     * 旧路径（WEP 等 specifier 无法表达的安全类型）：`cmd wifi connect-network`
     * 系统级保存并切换。注意这会保存热点为系统网络——无互联网时可能影响移动数据，
     * 只作为兼容兜底。
     *
     * 没有 shell 权限时这里**不再跳 WLAN 设置页**（那是纯手动操作，2026-11-08 起取消），
     * 只把「为什么连不上」写进日志与提示，交给下一轮静默路径重试。
     */
    private fun legacyJoinCarWifi(
        wifi: Iap2SenderSession.WifiConfiguration,
        shellReady: Boolean,
    ) {
        if (!shellReady) {
            phaseHint = "热点安全类型较旧，自动加入不可用——下一轮会再试"
            appendLog(
                ">>> 热点 \"${wifi.ssid}\" 的安全类型无法用应用专属网络表达，且当前无 shell 权限" +
                    "（WEP 等旧加密）——本轮不跳设置页、不要求手动操作，等下一轮静默路径重试",
            )
            return
        }
        val current = shellWifiStatus().second
        if (current == wifi.ssid) {
            appendLog("WIFI: 手机已在车机热点 \"$current\"——直接绑定")
            bindCarWifiAndRegister(wifi.ssid)
            return
        }
        if (connectCancelled) return
        phaseHint = "正在自动加入车机热点 ${wifi.ssid}…"
        appendLog(
            ">>> 手机当前 WiFi: ${current ?: "未连接"}（非车机热点）——" +
                "已自动切换到 \"${wifi.ssid}\"",
        )
        if (connectCancelled) return
        val security =
            if (wifi.passphrase.isEmpty()) "open" else "wpa2 ${shellQuote(wifi.passphrase)}"
        val result =
            SysShell
                .exec("cmd wifi connect-network ${shellQuote(wifi.ssid)} $security", 10_000L)
        if (!result.ok) {
            phaseHint = "自动加入热点失败——请到 WLAN 设置加入 ${wifi.ssid}"
            appendLog(
                "WIFI: connect-network 失败（${result.output.take(80).ifEmpty { "exit=${result.exitCode}" }}）" +
                    "——请到 系统设置>WLAN 手动加入（密码可点「去连接」复制）",
            )
            return
        }
        phaseHint = "正在加入车机热点 ${wifi.ssid}…若被切回原 WiFi，请在 WLAN 中手动连接"
        appendLog("WIFI: connect-network 已发起（自动保存网络，等待切换…）")
        // 系统切换是异步的（断开当前网/扫描/关联/DHCP，2-10 秒）：轮询 SSID 确认。
        repeat(20) {
            if (connectCancelled) {
                appendLog("WIFI: 自动加入已取消（用户断开）")
                return
            }
            val ssid = shellWifiStatus().second
            if (ssid == null) {
                // status 命令不可用（非 AOSP 系统）：退化为直接尝试绑定（无 SSID 校验）
                bindCarWifiAndRegister(wifi.ssid)
                return
            }
            if (ssid == wifi.ssid) {
                appendLog("WIFI: 已切到车机热点 ${wifi.ssid}")
                bindCarWifiAndRegister(wifi.ssid)
                return
            }
            Thread.sleep(800)
        }
        phaseHint = "未能在热点驻留——请到 WLAN 设置手动连接 ${wifi.ssid}"
        uiHintSink?.invoke("未能在热点驻留——请到 WLAN 设置中主动连接 ${wifi.ssid}")
        appendLog(
            ">>> WiFi 自动加入超时（可能被系统切回原 WiFi）——" +
                "请到 系统设置>WLAN 手动连接 \"${wifi.ssid}\"（手动连接不会被自动切回）",
        )
    }

    /**
     * 绑定当前 WiFi（应为车机热点）并重注册 ctrl 广播；绑定超时给出指引。
     *
     * 绑定动作用 [wifiBindLock] 串行化：auto-join 线程与端点交接线程都可能触发，
     * 并发调用 bindCurrentWifi 会互相 release（解绑瞬间 mDNS 广播直接失效）。
     *
     * 等待窗口 [WIFI_BIND_WAIT_S] 必须够长：`requestNetwork(WIFI)` 的 onAvailable
     * 在「手机还没连上任何 WiFi、用户正在系统设置里手动加入热点」时，要等到真正
     * 关联+DCHP 完成才回调。旧值 5s 在奥迪实测中是致命竞态——20:02:09.352 判定
     * 「不在热点」放弃整轮会话，20:02:09.467（**116ms 后**）onAvailable 就到了并
     * 绑定成功；用户被迫多等一轮 BT 重连（+13s）。宁可可中断地多等，也不要假失败。
     *
     * @return 进程网络是否绑定成功
     */
    private fun bindCarWifiAndRegister(ssid: String): Boolean {
        var bound = false
        synchronized(wifiBindLock) {
            // 另一个路径已经绑定同一热点：别再走一遍 release+requestNetwork
            if (boundCarSsid == ssid && wifiConnector?.currentUsableNetwork() != null) {
                bound = true
            } else {
                val latch = java.util.concurrent.CountDownLatch(1)
                wifiConnector?.bindCurrentWifi { ok ->
                    bound = ok
                    latch.countDown()
                }
                // 分片等待：期间用户取消要能立刻退出，不必等满窗口
                val deadline = android.os.SystemClock.uptimeMillis() + WIFI_BIND_WAIT_S * 1_000
                while (!connectCancelled &&
                    bound.not() &&
                    android.os.SystemClock.uptimeMillis() < deadline
                ) {
                    if (latch.await(200, java.util.concurrent.TimeUnit.MILLISECONDS)) break
                }
                if (bound) boundCarSsid = ssid
            }
        }
        if (bound && !connectCancelled) {
            phaseHint = "已加入车机热点"
            // 关键时机：bindProcessToNetwork 完成后再注册，车机才能看到 ctrl 广播
            ctrlAdvertiser?.ensureForNetwork(ssid, force = true, network = wifiConnector?.currentNetwork)
            appendLog(">>> WiFi 已绑定车机热点，ctrl 广播已重新注册，等待车机 ctrl 邀请（随后才回 0x4301）")
        } else if (!connectCancelled) {
            phaseHint = "手机不在车机热点——请到 WLAN 设置加入 $ssid"
            appendLog(
                ">>> 等待 ${WIFI_BIND_WAIT_S}s 仍未绑定到 \"$ssid\"——" +
                    "请在 系统设置>WLAN 手动加入该热点后重新连接",
            )
        }
        return bound
    }

    /**
     * 弹窗询问用户（阻塞调用线程直到选择/关闭/90 秒超时）：
     * true=positive；false=negative；null=无人应答（调用方决定兜底）。
     */
    private fun askWifiJoinChoice(spec: DialogSpec): Boolean? {
        val latch = java.util.concurrent.CountDownLatch(1)
        var choice: Boolean? = null
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val sink = dialogSink
            if (sink == null) {
                // 无 UI 宿主（Activity 销毁窗口）：宁可中止也不默认替用户决定加入
                latch.countDown()
                return@post
            }
            sink(spec) { result ->
                choice = result
                latch.countDown()
            }
        }
        latch.await(JOIN_DIALOG_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
        return choice
    }

    private fun openWlanSettings() {
        appContext?.let { ctx ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching {
                    ctx.startActivity(
                        android.content
                            .Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        }
    }

    /** 只记一次「SSID 读不到」，避免 5 秒一次的轮询把日志刷满。 */
    @Volatile
    private var wifiSsidUnreadableLogged = false

    /**
     * WiFi 开关与当前连接的 SSID。
     *
     * 两条来源，**先 shell 后框架**：
     *  1. `cmd wifi status`（要有 shell 身份，Shizuku/root 在时才有），输出形如
     *     `Wifi is enabled` + `Wifi is connected to "Redmi K40"`；
     *  2. [frameworkWifiStatus]：不需要任何特权，只要给了定位 / 附近设备权限。
     *
     * 为什么必须补第 2 条（2026-11-07 别克 E2LB 现场）：Shizuku 移除后 `cmd wifi status`
     * 一律失败，于是这里永远返回「已开、SSID=null」，日志里一直写「Wi-Fi=已开但未连接任何
     * 网络」——而手机其实挂在 192.168.9.15 上。后果不只是日志难看：「手动连车机热点」那条
     * 兜底路径靠 SSID 非空才会弹窗，读不到 SSID 等于这条路根本走不到（空等 5 分钟超时）。
     */
    private fun shellWifiStatus(): Pair<Boolean, String?> {
        val result = SysShell.exec("cmd wifi status", 5_000L)
        if (result.ok) {
            val enabled = !result.output.contains("Wifi is disabled")
            // 老 ROM 写 `connected to "X"`，新 ROM（13+）写 `SSID: "X"`——两种都收。
            val ssid =
                Regex("connected to \"(.*)\"").find(result.output)?.groupValues?.get(1)
                    ?: Regex("SSID: \"(.*)\"").find(result.output)?.groupValues?.get(1)
            if (!ssid.isNullOrEmpty()) return enabled to ssid
            if (!enabled) return false to null
        }
        val (enabled, ssid) = frameworkWifiStatus()
        if (ssid == null && enabled && !wifiSsidUnreadableLogged) {
            wifiSsidUnreadableLogged = true
            appendLog(
                "WIFI: 读不到当前 SSID（无 shell 权限，且定位/附近设备权限不足）——" +
                    "「已连网络是否就是车机热点」这一步需要它；请到系统设置给本应用「位置」或「附近的设备」权限",
            )
        }
        return enabled to ssid
    }

    /**
     * 框架侧读取 WiFi 状态（无特权）。
     *
     * SSID 走 [android.net.NetworkCapabilities.transportInfo]：Android 12 起
     * `wifiManager.connectionInfo` 对应用专属网络常常报 `<unknown ssid>`，而 transportInfo
     * 在所有已连网络上都有。读不到（没权限 / 未连接）返回 null——**不猜**，猜错会把进程
     * 绑到家里的 WiFi 上（AirPlay 必然连不上，其它应用还会瞬间断网）。
     */
    private fun frameworkWifiStatus(): Pair<Boolean, String?> {
        val ctx = appContext ?: return true to null
        val wifiManager =
            runCatching { ctx.getSystemService(android.net.wifi.WifiManager::class.java) }.getOrNull()
        @Suppress("DEPRECATION")
        val enabled = runCatching { wifiManager?.isWifiEnabled == true }.getOrDefault(true)
        val connectivityManager =
            runCatching {
                ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            }.getOrNull() ?: return enabled to null
        val ssid =
            runCatching {
                connectivityManager.allNetworks.firstNotNullOfOrNull { network ->
                    val caps = connectivityManager.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
                    if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                        return@firstNotNullOfOrNull null
                    }
                    plainSsid((caps.transportInfo as? android.net.wifi.WifiInfo)?.ssid)
                        ?: runCatching {
                            @Suppress("DEPRECATION")
                            plainSsid(wifiManager?.connectionInfo?.ssid)
                        }.getOrNull()
                }
            }.getOrNull()
        return enabled to ssid
    }

    /** 去掉系统给的双引号，把「读不到」的占位值统一成 null。 */
    private fun plainSsid(raw: String?): String? {
        val plain = raw?.removePrefix("\"")?.removeSuffix("\"") ?: return null
        return if (plain.isEmpty() || plain == UNKNOWN_SSID) null else plain
    }

    /** 没权限读 SSID 时系统给的占位值（与 WifiCarPlayConnector 里的同名常量同义）。 */
    private const val UNKNOWN_SSID = "<unknown ssid>"

    private fun shellWifiDisabled(): Boolean = !shellWifiStatus().first

    /** 单引号包裹的 POSIX shell 字面量（SSID/密码可能含空格与特殊字符）。 */
    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** 复现「BT 控制已结束」状态：断开当前任一路径的 iAP2 控制会话（DiPlay 只在此状态应答 RTSP）。 */
    private fun detachActiveBtSessions() {
        bluetoothServer?.detachCurrentSession()
        bluetoothClient?.detachCurrentSession()
    }

    /**
     * 保活期在当前 WiFi 里找一次车机的 AirPlay 服务（`_airplay._tcp`）。
     *
     * 为什么值得单独做：车机不下发 `0x4301` 时，我们唯一还能自己动的线索就是 WiFi 侧——
     * 它的 AirPlay 接收端起没起、地址端口是多少。找到了就能直接连（真 iPhone 也是这么定位
     * 接收端的）；找不到则证明「车机没起 AirPlay 服务」，把问题稳稳地留在车机侧，
     * 不必再猜是不是我们的 iAP2 帧发错了。
     *
     * 绑定当前 WiFi 是必须的：mDNS 组播跟随进程默认网络，手机同时挂着蜂窝/另一条 WiFi 时
     * 不绑就发不出去，也收不到应答。
     *
     * @param ssid 真实 SSID；null/空 = 读不到（没给「附近的设备 / 位置」权限），此时只按
     *   「当前挂着的那条 WiFi」绑定，探测照做——不能因为读不到名字就整段跳过。
     * @return 发现的 `_airplay._tcp`；null = 没绑定成功或车机没起 AirPlay 服务
     */
    private fun probeAirplayOnCurrentWifi(
        ssid: String?,
        attempt: Int,
    ): android.net.nsd.NsdServiceInfo? {
        val connector = wifiConnector ?: return null
        val label = if (ssid.isNullOrEmpty()) CURRENT_WIFI_LABEL else "\"$ssid\""
        appendLog("PROBE #$attempt: 在 $label 里找车机 _airplay._tcp（最多等 ${PROBE_TIMEOUT_MS / 1000}s）")
        // 绑定：知道 SSID 就按 SSID 精确绑定（手机双归属时泛匹配会绑到家里那条）；
        // 读不到 SSID 也不能跳过——那等于把「车机到底有没有起 AirPlay」这个问题
        // 从日志里彻底抹掉（2026-11-11 别克 E2LB：网关 10.128.57.1，整轮 0 次探测）。
        val bound =
            if (ssid.isNullOrEmpty()) {
                connector.adoptCurrentWifi()?.also {
                    appendLog(
                        "PROBE #$attempt: 已绑定当前 WiFi（本机 ${connector.localIpv4Address() ?: "无地址"}" +
                            " / 网关 ${connector.gatewayAddress() ?: "无"}）",
                    )
                }
            } else {
                // 只绑「确实连在目标 SSID 上」的那条网络：以前这里是 bindCurrentWifiBlocking
                // （泛匹配 TRANSPORT_WIFI），手机同时挂着家里 WiFi 时会绑错，mDNS 自然什么也发现不了。
                connector.awaitAssociation(ssid, 4_000L) { connectCancelled }
            }
        if (bound == null) {
            // 「没绑上」有三种完全不同的现场，以前它们都只写一句「手机没挂在任何 WiFi 上」，
            // 事后根本分不清是热点关了、还是网在但 DHCP 没走完（后者再等两秒就好），
            // 还是系统挂在别的网络上。这里让状态自己说话（[CarNetworkReadiness]）。
            val observation = CarNetworkReadiness.inspect(connector.networkSnapshot(ssid, currentCarGateway))
            appendLog(
                "PROBE #$attempt: 绑定当前 WiFi 失败——${CarNetworkReadiness.summarize(observation)}" +
                    "；跳过本轮探测（蓝牙保活不受影响）",
            )
            return null
        }
        // 广播跟着同一条网络走，车机才可能发出 ctrl 邀请。
        // **这一步比 mDNS 结果更关键**：车机要看到 `_carplay-ctrl._tcp` 才会下发 0x4301，
        // 而旧实现在 SSID 读不到时连广播都没挪过来，等于双方互相等（别克 E2LB 5 分钟空等）。
        ctrlAdvertiser?.ensureForNetwork(ssid ?: CURRENT_WIFI_LABEL, force = true, network = bound)
        endpointBrowser?.resetCache()
        endpointBrowser?.start()
        val info = endpointBrowser?.awaitEndpoint(PROBE_TIMEOUT_MS)
        if (info == null) {
            endpointBrowser?.stop()
            appendLog(
                "PROBE #$attempt: $label 里 ${PROBE_TIMEOUT_MS / 1000}s 内没有 _airplay._tcp ——" +
                    "车机的 AirPlay 接收端没起来（不是我们 iAP2 帧的问题）；" +
                    "请确认车机上已打开无线 CarPlay / 点过本机图标",
            )
            return null
        }
        appendLog(
            "PROBE #$attempt: ✓ 发现 _airplay._tcp ${info.host?.hostAddress}:${info.port}" +
                "（${info.serviceName}）——车机 AirPlay 已就绪",
        )
        return info
    }

    /**
     * 空端点等待期（车机声明会发 0x4301 但迟迟未到）的观察任务。
     *
     * 1. 每 5s 轮询当前 WiFi——用户手动连上车机热点后弹窗确认，确认即以该 SSID 合成
     *    端点重走 [onCarPlayEndpoint]（无端口 → mDNS/网关兜底）；同时每 30s 在当前
     *    WiFi 里找一次车机的 `_airplay._tcp`（见 [probeAirplayOnCurrentWifi]）。
     * 2. 晚到 0x4301 触发新一轮交接（sessionStarting 重新置位）时让位退出；
     * 3. 超过 [PENDING_START_SESSION_WAIT_MS] 无进展：记日志并拆掉保活链路，让 BT
     *    重连循环接管（与旧「8s 拆链」的区别只在窗口长度）。
     *
     * 为什么需要第 1 条：GM/Cinemo 这类车机（凯迪拉克 CT5/A2LL 实测）的 0x4301 以
     * 「车机在 Wi-Fi 上看到手机的 _carplay-ctrl 并邀请」为前提，而它又不下发 0x5703
     * 凭据——手机进不了它的网络就永远等不到 0x4301。车主在车机上能看到热点名与密码，
     * 手动连上即可打破死锁；这一步就是把「用户已经连上了」这件事告诉主控。
     */
    private fun watchForPendingStartSession(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        source: String,
    ) {
        // 代际：新观察者一起，前面所有观察者作废（每次断链重连都会新起一个）。
        val generation = pendingWatchGeneration.incrementAndGet()
        val attempt = connectionAttempt.get()
        Bg.run("pending-start-session-watch") {
            if (pendingWaitGaveUp) {
                // 本周期的预算已耗尽，不重复刷日志/重复拆链（旧实现会在此无限循环）。
                return@run
            }
            // 英雄卡副标题同步：否则界面一直显示默认的「蓝牙 iAP2 握手 → …」，
            // 用户看到的是「一直在握手」，实际早已连上、在等车机下发凭据。
            phaseHint = "已连上车机，正在等它下发热点信息（最多 ${PENDING_START_SESSION_WAIT_MS / 60_000} 分钟）· 请保持 Wi-Fi 开启"
            appendLog(
                ">>> [$source] 进入保活等待：车机声明会发 0x4301 但窗口内未到。" +
                    "蓝牙链路保持（最多 ${PENDING_START_SESSION_WAIT_MS / 60_000} 分钟，从点「启动连接」算起），" +
                    "期间请保持手机 Wi-Fi 开启；车机多数要看到手机进入它自己的网络后才会下发凭据。" +
                    "若车机屏幕上有「车辆热点 / 热点名称」，抄下 SSID 与密码在系统 WLAN 里手动连上" +
                    "（提示无法上网时选「保持连接」），App 检测到入网会自动接着走 mDNS",
            )
            var promptedSsid: String? = null
            // 保活期每轮 mDNS 探测的状态：换了网络重置；同一网络里最多探 6 次（每 30s 一次），
            // 车机的 AirPlay 服务常常是在「车机屏幕被点了/它自己醒了」之后才起来的。
            var probedSsid: String? = null
            var probeCount = 0
            var lastProbeAt = 0L
            // 预算从**用户点击**算起：车机反复断链重连时不能每轮重新计 5 分钟（否则永不超时）。
            if (pendingWaitBudgetStartedAt == 0L) pendingWaitBudgetStartedAt = android.os.SystemClock.uptimeMillis()
            val watchStartedAt = pendingWaitBudgetStartedAt
            val deadline = watchStartedAt + PENDING_START_SESSION_WAIT_MS
            var tick = 0
            while (ownsAttempt(attempt) && android.os.SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(5_000)
                tick++
                if (!ownsAttempt(attempt)) return@run
                if (pendingWatchGeneration.get() != generation) return@run
                // 晚到 0x4301 已触发新一轮交接——观察任务让位。
                if (sessionStarting) return@run
                val (wifiEnabled, currentSsid) = shellWifiStatus()
                // 每 30s 落一行：没有它，等待期在日志里只剩车机心跳，用户/排查都看不出在等什么。
                if (tick % 6 == 0) {
                    val waited = (android.os.SystemClock.uptimeMillis() - watchStartedAt) / 1_000
                    appendLog(
                        ">>> [$source] 仍在等 0x4301（已等 ${waited}s · 上限 " +
                            "${PENDING_START_SESSION_WAIT_MS / 60_000} 分钟）· Wi-Fi=" +
                            when {
                                !wifiEnabled -> "已关闭（请打开——车机看不到手机就不会下发凭据）"
                                currentSsid.isNullOrEmpty() ->
                                    "已开，SSID 读不到（未连网络，或缺定位/附近设备权限）" +
                                        "——仍在按当前 WiFi 探测 AirPlay"
                                else -> "\"$currentSsid\""
                            },
                    )
                }
                val ssid = if (wifiEnabled) currentSsid else null
                // ---- 保活期的 mDNS 探测 ----
                // 2026-11-07 12:39 那轮：手机已经挂在车机热点（10.154.116.159）上，蓝牙链路
                // 也正常，可我们整轮既没找过 `_airplay._tcp`、也没发过任何 WiFi 侧的包——
                // 「车机到底有没有把 AirPlay 服务起起来」这个问题在日志里完全查不到。
                // 这里每 30s 在当前 WiFi 里找一次：找到就直接走 AirPlay（不依赖 0x4301），
                // 找不到也至少留下一条「它没起服务」的硬证据，不用再靠猜。
                //
                // **判据是「Wi-Fi 开着」而不是「SSID 读得到」**（2026-11-11 别克 E2LB 纠正）：
                // 用户没给「附近的设备/位置」权限时 SSID 恒为 null，旧写法于是把整段探测
                // 跳过了 5 分钟一次没探、ctrl 广播也没挪到车机热点上——车机看不到我们，
                // 我们也看不到它，纯粹对等空等。SSID 只用来做精确绑定，不是探测的前提。
                if (wifiEnabled) {
                    val probeKey = ssid ?: CURRENT_WIFI_LABEL
                    if (probedSsid != probeKey) {
                        probedSsid = probeKey
                        probeCount = 0
                        lastProbeAt = 0L
                    }
                    val now = android.os.SystemClock.uptimeMillis()
                    if (probeCount < PROBE_MAX_TIMES && now - lastProbeAt >= PROBE_INTERVAL_MS) {
                        probeCount++
                        lastProbeAt = now
                        val found = probeAirplayOnCurrentWifi(ssid, probeCount)
                        val foundHost = found?.host?.hostAddress
                        if (found != null && !foundHost.isNullOrEmpty()) {
                            if (!connectCancelled && !sessionStarting) {
                                val label = if (ssid.isNullOrEmpty()) CURRENT_WIFI_LABEL else "\"$ssid\""
                                appendLog(
                                    ">>> [$source] $label 里已有车机 AirPlay 服务（$foundHost:${found.port}）——" +
                                        "以该网络合成端点重走连接（不再等 0x4301）",
                                )
                                // SSID 读得到时**只补 ssid、不带地址**：探测可能是在「家里那条 WiFi」
                                // 上做的（手机还没加入车机热点），把它的地址带过去就是错地址。
                                // 交给交接流程在车机热点里重新发现一次才安全。
                                // SSID 读不到时相反：网络就是探测时绑的那条，地址与 TXT
                                // （pk/deviceid/srcvers/features）全都现成，直接并进端点；
                                // 入网那一段由 onCurrentWifi 跳过。
                                val discovered =
                                    if (ssid.isNullOrEmpty()) {
                                        mergeBrowserEndpoint(
                                            endpoint.copy(
                                                ssid = CURRENT_WIFI_LABEL,
                                                airPlayPort = found.port,
                                            ),
                                            found,
                                            "$source/热点探测",
                                            needPort = false,
                                        )
                                    } else {
                                        endpoint.copy(ssid = ssid)
                                    }
                                onCarPlayEndpoint(
                                    discovered,
                                    "$source/热点探测",
                                    onCurrentWifi = ssid.isNullOrEmpty(),
                                )
                            }
                            return@run
                        }
                        // 探测会把进程默认网络绑到 WiFi 上；已经确认车机没有 AirPlay 服务时，
                        // 仍保留蓝牙保活，继续等 0x4301 与用户确认。
                    }
                }
                // 手机上挂了某条网络、但车机始终没下发 0x4301 时，**不再弹「是否把它当车机
                // 热点」问用户**（2026-11-08 起）：上面那轮 mDNS 探测已经在无人工干预的
                // 情况下把「真车机热点」认出来了并直接放行；探测不到就说明它不是车机热点，
                // 问了也只是让人点一下「继续等待」。这里只留一行日志。
                if (ssid.isNullOrEmpty() || promptedSsid == ssid) continue
                promptedSsid = ssid
                appendLog(
                    ">>> [$source] 手机当前挂在 \"$ssid\" 上，但里面没有 _airplay._tcp —— " +
                        "不当作车机热点（不打扰用户），继续蓝牙保活等车机下发 0x4301",
                )
            }
            if (ownsAttempt(attempt) && !sessionStarting && pendingWatchGeneration.get() == generation) {
                pendingWaitGaveUp = true
                phaseHint = "车机未下发热点信息（0x4301），本轮已停止重试"
                appendLog(
                    ">>> [$source] 空端点等待 ${PENDING_START_SESSION_WAIT_MS / 60_000} 分钟超时——" +
                        "车机始终未下发 0x4301（0x4300 各种报文体都试过了，见上方「0x4300 报文体形态」与" +
                        "「⚠ 零反馈」两行）。先拆掉保活链路停止空转；确认车机开了无线 CarPlay 后再点" +
                        "「启动连接」，并把日志发出来",
                )
                // 等待预算耗尽 = 这一轮确定连不上：先落一条「卡在哪」的结论行（幂等），
                // 否则日志里只有「本轮开始」、没有收尾，用户不知道该看哪一段。
                connectBudget.end(
                    cause = "车机在 ${PENDING_START_SESSION_WAIT_MS / 60_000} 分钟内始终未下发 0x4301",
                    keywords = "0x4300 报文体形态 / ⚠ 零反馈 / 仍在等 0x4301",
                )
                detachActiveBtSessions()
                // 等待预算耗尽 = 这一轮确定连不上：把内存里的报文快照落盘（独立文件）
                SessionTrace.sessionEnd("等待 0x4301 超时（车机未下发热点信息），本轮放弃")
            }
        }
    }

    /**
     * 等车机 ctrl 邀请（`GET /ctrl-int/1/connect`）——catplay 的连接触发点。
     *
     * 邀请意味着「车机已在 WiFi 上发现我们，且已把 AirPlay 端口打开」，此时连
     * AirPlay 才不会被 Connection refused。旧实现用固定 sleep 1.6s 赌邀请已到：
     * 车机快时白等，慢时又不够。这里事件驱动，并且若 mDNS 已发现 `_airplay._tcp`
     * （端口确定可连）也立即放行，避免旧机型不发邀请时白等满窗口。
     *
     * 声明 CARPLAY_CONTROL 的车机（[receiverControlled]）只认本轮新到的邀请：累计邀请数在
     * 被动等待后仍大于 0，拿它放行会抢在车机打开 AirPlay 窗口前连接；发现 `_airplay._tcp` 也不放行。
     *
     * @return true = 收到邀请 / 已发现端点；false = 等待窗口耗尽
     */
    /**
     * 消费「邀请先到、端点未就绪」的待决标记。
     *
     * 返回 true = 车机在更早的时候已经邀请过我们，只是当时拿不到端点；
     * 现在这轮连接不必再空等一次邀请窗口，直接放行。过期或没有待决都返回 false。
     */
    private fun consumePendingInvite(source: String): Boolean {
        val at = synchronized(connectionIntentLock) { pendingInviteAtMs.also { pendingInviteAtMs = 0L } }
        if (at == 0L) return false
        val age = android.os.SystemClock.uptimeMillis() - at
        if (age > PENDING_INVITE_TTL_MS) {
            appendLog("CTRL: [$source] 待决邀请已过期（${age}ms）——不接续，按正常流程走")
            return false
        }
        appendLog("CTRL: [$source] 接续 ${age}ms 前先到的车机邀请——直接放行，不再空等邀请窗口")
        return true
    }

    private fun awaitCtrlInvite(
        ssid: String,
        timeoutMillis: Long,
        receiverControlled: Boolean,
        endpointToProbe: Iap2SenderSession.CarPlayEndpoint,
    ): Boolean {
        val advertiser = ctrlAdvertiser
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMillis
        val startedAt = android.os.SystemClock.uptimeMillis()
        var lastLogAt = startedAt
        var reannounced = false
        // bit37 车机端口探测：只在声明了「车机发起」却迟迟不邀请时做，且只探一次——
        // 每次 TCP connect 最长 PROBE_TIMEOUT_MILLIS(800ms)，不能每 50ms 一次。
        var probedOnce = false
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (connectCancelled) return false
            val invites = advertiser?.inviteCount ?: 0
            if (invites > 0 && !receiverControlled) {
                appendLog(
                    "CTRL: ✓ 收到车机邀请（${android.os.SystemClock.uptimeMillis() - startedAt}ms，第 $invites 次）" +
                        "——立即连接 AirPlay",
                )
                return true
            }
            // 邀请更早到过、只是当时端点未就绪（catplay cache_miss 自愈）：直接接续。
            if (consumePendingInvite("等邀请窗口")) return true
            val nowForProbe = android.os.SystemClock.uptimeMillis()
            // 门控降级（2026-11-17 BMW 28041）：声明 bit37 但从不下发 0x4301/邀请的车机，
            // 只要 mDNS 端点此刻 TCP 可连就放行——端口可连即「车机 AirPlay 窗口已开」，
            // 不会抢跑；连不上则继续等邀请，保留 c12d30e 防「窗口没开就连」的语义。
            // 探测放在 1.2s 后（给真会邀请的车机先发邀请的机会），且只探一次——
            // 此刻连不上多半是窗口还没开，多探也是同样结果；后续邀请到了会被正常处理。
            if (
                receiverControlled &&
                invites == 0 &&
                !probedOnce &&
                nowForProbe - startedAt >= CTRL_FALLBACK_PROBE_FIRST_MS
            ) {
                probedOnce = true
                val reachable = probeEndpoint(endpointToProbe)
                if (
                    AirPlaySessionPolicy.allowReceiverControlledFallback(
                        receiverControlled = receiverControlled,
                        endpointReachable = reachable,
                    )
                ) {
                    appendLog(
                        "CTRL: ✓ 车机声明 bit37 但 ${nowForProbe - startedAt}ms 仍无邀请——mDNS 端点 " +
                            "${endpointToProbe.ipAddresses.firstOrNull()}:${endpointToProbe.airPlayPort} " +
                            "TCP 可连（车机窗口已开），按旧版行为放行直连；" +
                            "端口不可连则继续等邀请，不抢跑",
                    )
                    return true
                }
                appendLog(
                    "CTRL: 车机声明 bit37、无邀请，mDNS 端点 " +
                        "${endpointToProbe.ipAddresses.firstOrNull()}:${endpointToProbe.airPlayPort} " +
                        "TCP 暂不可连——继续等本轮邀请（窗口未开不抢跑）",
                )
            }
            val browserInfo = endpointBrowser?.awaitEndpoint(0)
            if (browserInfo != null && !receiverControlled) {
                // bit37 CARPLAY_CONTROL = 车机声明「由它主动发起连接」。catplay 的
                // AirPlayFeature 位域同款；没声明的老车机只会等手机来连，死等邀请是白等。
                // 保持既有「发现 _airplay._tcp 就放行」的行为不变，只是把判定依据写进日志，
                // 让「这台车到底会不会发邀请」在排查时一眼可见，不再靠固件串猜代际。
                val control =
                    AirPlayFeatures.supportsCarPlayControl(
                        AirPlayFeatures.parse(txtValue(browserInfo, "features")),
                    )
                appendLog(
                    when (control) {
                        false ->
                            "CTRL: 车机未声明 CARPLAY_CONTROL(bit37)——按 catplay legacy 行为" +
                                "（车机不主动发起），不等邀请直接连 AirPlay"
                        true ->
                            "CTRL: 已发现 _airplay._tcp（bit37 已声明，车机会主动发起）——直接连接 AirPlay"
                        null ->
                            "CTRL: 已发现 _airplay._tcp（features 未知，按旧机型行为）——直接连接 AirPlay"
                    },
                )
                return true
            }
            val now = android.os.SystemClock.uptimeMillis()
            // catplay 实测：iPhone 的 Bonjour 公告常被车机丢弃——它在每次邀请前都
            // force_announce。这里在等待中途补发一次，覆盖「绑网瞬间公告丢失」的情况。
            if (!reannounced && now - startedAt >= 2_000) {
                reannounced = true
                appendLog("CTRL: 2s 未收到邀请——强制重新公告一次（catplay 同款 force_announce）")
                ctrlAdvertiser?.ensureForNetwork(ssid, force = true, network = wifiConnector?.currentNetwork)
            }
            if (now - lastLogAt > 1_200) {
                appendLog("CTRL: 等待车机 ctrl 邀请…（已等 ${now - startedAt}ms）")
                lastLogAt = now
            }
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                return false
            }
        }
        appendLog("CTRL: ${timeoutMillis}ms 未收到邀请——按超时继续连接（可能车机走旧发现路径）")
        return false
    }

    // ---- 以下方法体自 MainActivity 原样迁入（会话逻辑不依赖 Activity）----

    /** 资源归属变更仅启停对应媒体流，不关闭 AirPlay 控制会话。 */
    private fun createResourceStreams(
        context: Context,
        client: AirPlayClient,
        secret: ByteArray?,
        setup: AirPlayClient.SetupInfo,
        initial: VideoSender?,
        factory: (AirPlayClient.ScreenStreamInfo) -> VideoSender,
        /** 第 2 屏是否投：用户开关 AND 车机 altScreen 能力（本轮会话开始时算一次）。 */
        clusterAllowed: Boolean,
        initialAlt: VideoSender? = null,
        altFactory: ((AirPlayClient.ScreenStreamInfo) -> VideoSender)? = null,
    ): CarPlayResourceStreams = CarPlayResourceStreams(
        client = client,
        sessionKey = secret,
        displayUuid = setup.displayUuid,
        audioIntent = audioIntent,
        initialSender = initial,
        createSender = factory,
        // 仪表屏投屏：用户开关 + 车机声明 altScreen + /info 第二块屏 uuid，三者缺一不投
        altDisplayUuid = setup.altScreenUuid?.takeIf { clusterAllowed },
        initialAltSender = initialAlt,
        createAltSender = altFactory,
        onAltSenderChanged = { sender -> clusterVideoSender = sender },
        onScreenPaused = { streamKept ->
            synchronized(sessionLifecycleLock) {
                if (currentClient === client) {
                    // 「这次给屏 → 被抢」之间我们到底送出去几帧、活了多久：车机抢屏若恒定落在
                    // 首帧后 100~300ms，就是它一收到我们的帧就出问题，与用户操作无关。
                    val frames = CarLifeHijack.framesDelivered - videoSessionFrameBase
                    val aliveMs =
                        if (screenResumedAtMs == 0L) {
                            -1L
                        } else {
                            android.os.SystemClock.elapsedRealtime() - screenResumedAtMs
                        }
                    // 实验开关：保留视频流时**不能 detach**——采集端一连断开，编码器就没帧可送，
                    // 「不拆流」也就名存实亡。
                    if (!streamKept) SourceRouter.detachVideo()
                    phaseHint =
                        if (streamKept) {
                            "车机暂时持有主屏资源——视频流保留，归还后立即恢复"
                        } else {
                            "车机暂时持有主屏资源，等待显示请求或归还"
                        }
                    appendLog(
                        if (streamKept) {
                            "RESOURCE: 主屏暂由车机持有；视频流保留（实验开关，未 TEARDOWN）" +
                                " · 本次已送 $frames 帧" +
                                if (aliveMs >= 0) " / 已存活 ${aliveMs}ms" else ""
                        } else {
                            "RESOURCE: 主屏暂由车机持有；保留控制会话，等待 requestUI 或资源归还" +
                                " · 本次送流 $frames 帧" +
                                if (aliveMs >= 0) " / 存活 ${aliveMs}ms" else ""
                        },
                    )
                }
            }
        },
        onScreenResumed = { sender, soft ->
            synchronized(sessionLifecycleLock) {
                if (currentClient !== client || client.cancelled || !client.phoneOwnsScreen) {
                    false
                } else {
                    videoSender = sender
                    videoSessionFrameBase = CarLifeHijack.framesDelivered
                    screenResumedAtMs = android.os.SystemClock.elapsedRealtime()
                    if (soft) {
                        // 沿用现有流：不重新 SETUP，但车机会把 HID 输入模式复位（触摸静默失效），
                        // 所以必须重发 hidSetInputMode；画面靠补关键帧让解码器立刻出图。
                        hidDeclaredUuids.forEach { uuid ->
                            runCatching { client.sendHidSetInputMode(uuid, 0) }
                        }
                        sender.requestKeyFrame()
                        appendLog(
                            "RESOURCE: 主屏归还——沿用现有视频流（实验开关），补关键帧 + 重武装 HID" +
                                "（${hidDeclaredUuids.size} 个设备）",
                        )
                    } else {
                        // 源的数据投递口走协议路由（默认委托回 sender，逐字节旧行为）；
                        // 切换协议后这里不变，路由层自动把帧转给新协议的 sink。
                        SourceRouter.attachVideo(::appendLog)
                        appendLog("RESOURCE: 主屏归还，已重新 SETUP/RECORD 并恢复视频（音频所有权独立）")
                    }
                    phaseHint = "主屏资源已归还，CarPlay 视频恢复"
                    startCarlifeWaitNotice()
                    startFirstFrameGate()
                    startScreenHandoverGate(client)
                    true
                }
            }
        },
        onAudioOwnership = { owned -> applyAudioOwnership(context, client, secret, owned) },
        onFailure = { reason -> endClientSession(client, reason) },
        log = ::appendLog,
        canPlayNavigationAudio = {
            // 音频兼容实验 A 跳过导航流后，即使车机 /info 声明了 default 档也不要为导航
            // 临时借用主音频——否则只是把原车音源掐成静音却无播报声。
            !AudioCompatExperiment.current.skipNav &&
                (navAudioSender?.isRunning == true || client.supportsAudioType(NAV_AUDIO_TYPE))
        },
    )

    /**
     * 麦克风上行端口的**唯一出口**：只给「车机自己对这一档声明了输入位」的流用。
     *
     * 判据是 `/info` 里该 `(type, audioType)` 的 `audioInputFormats`——**不是 `audioType`
     * 的名字**。这一点被两台实车钉死了：
     *
     *  - 宝马 G38（2026-11-09，`#norecord` 包）：`t102/media` 声明 `audioInputFormats=0x0`，
     *    我们仍把本地端口塞进 SETUP，200 之后 17ms 车机关掉事件通道、整机重启；同一台车、
     *    同一档、同一 SETUP，用户旧构建（不声明麦克风）连发 4 次 RECORD 稳跑 12 分钟。
     *  - 奥迪 MIB3H（3873/3874）：媒体通路 `t100/media`，`audioType` 同样叫 media，
     *    但它自己声明了输入位。若按名字判，这条真能用的上行通路会被一起误杀。
     *
     * 所以这里只认位图：`0` = 车机明说这条流没有输入（不声明）；`null` = `/info` 没给
     * （保守不声明）；其余（含非 0）= 车机声明了输入能力，照旧挂端口。
     */
    private fun micPortFor(candidate: AudioProfile, uplink: MicUplink?): Int {
        if (!MIC_UPLINK_ENABLED) return 0
        val bound = uplink ?: return 0
        return when (candidate.micInputDeclared) {
            true -> bound.localPort
            false, null -> 0
        }
    }

    /** `micPortFor` 返回 0 的原因，只用于那一行日志（每个会话最多打一次）。 */
    private fun micSkipReason(candidate: AudioProfile): String =
        when (candidate.micInputDeclared) {
            false ->
                "车机对这一档声明的 audioInputFormats 就是 0x0（纯下行），塞端口会让它关通道"
            null ->
                "车机 /info 没给这一档的 audioInputFormats，保守不声明"
            true -> ""
        }

    /**
     * 音频 SETUP 的**唯一入口**：先等隧道控制会话（MFi）就绪，再真正协商音频。
     *
     * 为什么必须先等（2026-11-06 实车）：抢在 MFi 之前发，车机要 5097ms 才回应，
     * 同期 MFi 20B/32B 挑战连续静默，控制会话晚 6 秒才起来，6011 同步包还被 ICMP 拒。
     * 同源项目在 CL39 上就是「控制会话就绪——允许音频 SETUP」之后才发，往返只有 172ms。
     * 等不到也不拆链：照常发，超时兜底。
     *
     * 「音频优先」与「RECORD 优先」两条路径都从这里进，保证等待逻辑只有一份。
     */
    private fun startAudioChannelAndLog(
        client: AirPlayClient,
        sharedSecret: ByteArray?,
        host: String?,
        context: Context,
    ): Boolean {
        if (sharedSecret != null) {
            val ready = client.awaitControlSession(AUDIO_CONTROL_SESSION_WAIT_MS)
            appendLog(
                if (ready) {
                    "AUDIO: 控制会话已就绪——开始音频 SETUP（不再抢在 MFi 前）"
                } else {
                    "AUDIO: 等控制会话就绪超时（${AUDIO_CONTROL_SESSION_WAIT_MS}ms）" +
                        "——照常音频 SETUP（不拆链）"
                },
            )
        }
        return startAudioChannel(context, client, sharedSecret, host)
    }

    /**
     * 音频通道（手机 → 车机，RTP over UDP）：SETUP type=100 协商 → 直通 PCM → ChaCha 封包推流。
     *
     * 2026-10-24 起画面来源唯一化为 CarLife 本地劫持，音频随之改为**直通**：CarLife 引擎
     * 的裸 PCM 直接喂给 [AudioSender.feedPcm]，不再依赖 MediaProjection 播放捕获授权，
     * 也不需要「本机播放 + 采集」中转。点击「启动连接」默认带声音（不再有开关）。
     *
     * @return 音频通道是否真正启动（调用方据此决定是否补发 RECORD 激活新加入的流）
     */
    fun startAudioChannel(
        context: Context,
        client: AirPlayClient,
        sharedSecret: ByteArray?,
        host: String?,
    ): Boolean {
        // 车机持有主音频（如原车收音机在播）时不抢：有播放意图时由 CarPlayResourceStreams 申请后再起流
        if (!client.phoneOwnsAudio) {
            appendLog("AUDIO: 主音频由车机持有——等播放意图再申请")
            return false
        }
        if (sharedSecret == null) {
            // 明文会话（et=NONE）没有共享密钥可派生 DataStream 输出密钥：
            // 推出去的 RTP 车机无法解密。宁可不推，也不要制造「有包无声」的假象。
            appendLog("AUDIO: 明文会话（未配对）无共享密钥——跳过音频通道")
            return false
        }
        if (host == null) {
            appendLog("AUDIO: 无接收端可用地址，跳过音频通道")
            return false
        }
        return try {
            // 车机身份 → 只用于「本车机哪些音频档位踩过雷」的持久化记忆。
            val identity = client.receiverIdentity()
            // 音频封装参数已定案（见 AudioTuning），不再提供切换
            val tuning = AudioTuning.RAW_SPF
            val entry = AudioProfileMemory.load(context.applicationContext, identity)
            if (entry.disabled) {
                // 以前「全部档位都导致拆链」会自动退成只推视频，并要用户去弹窗里手点
                // 「清除记忆」。现在音频通路已换成 AAC-LC 且实测能稳定跑满 147s，
                // 旧结论不再可信：用户既然主动选了「开启声音」，就直接清记忆重试。
                AudioProfileMemory.clearAll(context.applicationContext)
                appendLog("AUDIO: 本车机（$identity）有「全部档位拆链」的旧记忆，已自动清除并重试")
            }
            // 采样率：跟随车机（引擎最近一次宣告的实际输出率）/ 显式 48k / 44.1k。
            // 排序在生成候选时就一次做完（只重排不删除），这里只留一行日志，
            // 方便和 SETUP 实际协商出来的频率对照。
            val ratePref = io.github.shaonialife.carptocar.carplay.media.audio.AudioRatePreference.load(appContext)
            val announcedRate = io.github.shaonialife.carptocar.carplay.media.audio.AudioRatePreference.announcedMediaRate(appContext)
            val preferRate = ratePref.preferredRate(announcedRate)
            appendLog(
                if (ratePref == io.github.shaonialife.carptocar.carplay.media.audio.AudioRatePreference.AUTO) {
                    "AUDIO: 采样率=跟随车机（引擎最近宣告 ${announcedRate?.let { "${it}Hz" } ?: "未知"}）" +
                        "——优先 ${preferRate}Hz 档"
                } else {
                    "AUDIO: 采样率偏好=${ratePref.label}——优先 ${preferRate}Hz 档"
                },
            )
            val candidates = client.audioCandidates(preferCompat = audioPreferCompat, preferRate = preferRate)
            var ordered = AudioProfileMemory.order(candidates, entry)
            // 直通（1.2.72 起音频只有这一条路径）没有混音器可利用两路，也尽量不编码：
            // PCM 档优先，让引擎的 PCM 原样封包发走；车机只声明 AAC 时才被迫编码。
            val pcmFirst = ordered.sortedBy { if (it.codec == io.github.shaonialife.carptocar.carplay.media.audio.AudioCodec.PCM) 0 else 1 }
            if (pcmFirst.none { it.codec == io.github.shaonialife.carptocar.carplay.media.audio.AudioCodec.PCM }) {
                appendLog(
                    "AUDIO: 车机没有声明 PCM 档，媒体流只能走 AAC-LC 编码" +
                        "（这不影响导航提示音；候选=${ordered.map { it.label }}）",
                )
            } else if (pcmFirst.first() !== ordered.first()) {
                appendLog("AUDIO: 直通模式——PCM 档优先，AAC 仅作兜底")
            }
            ordered = pcmFirst
            val beforeMediaGuard = ordered
            ordered = AudioProfileMemory.prioritizeMedia48k(ordered, entry.rejected, preferRate)
            if (ordered.firstOrNull()?.key != beforeMediaGuard.firstOrNull()?.key && ordered.isNotEmpty()) {
                appendLog(
                    "AUDIO: 选档加固——未被否掉的 t100/media PCM48k 已提到 compatibility 之前" +
                        "（避免接收端把媒体流按 realtime 100ms 缓冲）",
                )
            }
            if (ordered.isEmpty()) {
                appendLog("AUDIO: 没有可用音频档位（候选=${candidates.map { it.label }}）——仅推视频")
                return false
            }
            appendLog(
                "AUDIO: 音频档位候选=${ordered.map { it.label }}" +
                    "（本车机记忆：${AudioProfileMemory.describe(entry)}；" +
                    "封装=${tuning.detail}）",
            )
            // SETUP 失败不会扰动会话（车机只是不接这条流的请求），所以本会话内就把候选
            // 试完，不必等下一次连接。这一点对当前场景很关键：102/AAC-LC 与 100/PCM 是
            // 两条完全不同的通路，前者不被接受时应当立刻退到后者，而不是让用户白连一次。
            var chosen: AudioProfile? = null
            var streamInfo: AirPlayClient.AudioStreamInfo? = null
            // 麦克风上行：端口必须**在 SETUP 之前**绑好——车机就是照这个端口往我们这边推麦，
            // 建流后再绑就没有声明的机会了。绑不上（极少）就退回纯下行，不影响现有功能。
            val uplink =
                if (MIC_UPLINK_ENABLED) {
                    MicUplink(
                        channels = 1,
                        log = { line -> appendLog(line) },
                        dumpWav = { data, rate, ch -> MicDumpWriter.writeWav(context.applicationContext, data, rate, ch) },
                    ).takeIf { it.open() }
                } else {
                    null
                }
            var micSkipLogged = false
            try {
                for (candidate in ordered) {
                    val micPort = micPortFor(candidate, uplink)
                    if (uplink != null && micPort == 0 && !micSkipLogged) {
                        appendLog(
                            "MIC: 本档 ${candidate.label} 不声明上行端口——" + micSkipReason(candidate),
                        )
                        micSkipLogged = true
                    }
                    val result = client.runAudioStream(sharedSecret, candidate, tuning, micPort = micPort)
                    if (result != null) {
                        chosen = candidate
                        streamInfo = result
                        break
                    }
                    // SETUP 被拒不等于「车机不兼容」：可能只是资源仲裁/网络抖动，
                    // 不能据此把整台车机的音频判死（置 disabled 只认「拆链」证据）。
                    AudioProfileMemory.recordRejected(
                        context.applicationContext,
                        identity,
                        candidate.key,
                        ordered.map { it.key }.toSet(),
                        markExhausted = false,
                    )
                    appendLog("AUDIO: 档位 ${candidate.label} 协商失败——本会话继续试下一档")
                }
            } catch (error: Exception) {
                uplink?.stop()
                throw error
            }
            val profile = chosen
            val audio = streamInfo
            if (profile == null || audio == null) {
                // 没有音频流就没人往那个端口推麦，收尾掉（会打一行「一包没收到」）
                uplink?.stop()
                appendLog("AUDIO: 全部候选档位协商失败（共 ${ordered.size} 档）——本次仅推视频")
                return false
            }
            if (uplink != null) {
                // 密钥的盐是这条流的 streamConnectionID，必须用建流后返回的那个值
                uplink.start(sharedSecret, audio.streamConnectionId, audio.sampleRate)
                micUplink = uplink
            }
            activeAudioProfile = profile
            activeAudioConnectionId = audio.streamConnectionId
            activeAudioReceiverKey = identity
            activeAudioStartedAt = android.os.SystemClock.uptimeMillis()
            val sender =
                AudioSender(
                    host = host,
                    dataPort = audio.dataPort,
                    streamKey = audio.streamKey,
                    log = { line -> appendLog(line) },
                    context = context.applicationContext,
                    sampleRate = audio.sampleRate,
                    codec = profile.codec,
                    streamType = profile.streamType,
                    adtsFrames = tuning.adts,
                    // 同步包目标端口：车机在 SETUP 应答里下发。缺了它就没有 RTP↔NTP 锚点，
                    // 接收端只能「按到达时刻猜」，严格的实现干脆不排播（2026-10-20 实测）。
                    controlPort = audio.controlPort,
                    channelCount = profile.channels,
                    // 队列治理（默认关）：只有媒体流做欠载加深 + 静音关流。
                    isMedia = true,
                    queueGovernorEnabled = AudioQueueOption.enabled,
                )
            audioSender = sender
            if (!sender.startPassthrough()) {
                audioSender = null
                activeAudioProfile = null
                activeAudioConnectionId = 0L
                activeAudioStartedAt = 0L
                false
            } else {
                // 导航播报独立流（101 AltAudio/default）：必须在第一次 RECORD **之前**
                // SETUP，一次会话级 RECORD 才能覆盖两条流。宝马车机收到第二次 RECORD 会关掉
                // 自己的 AirPlay 服务（1.2.45 现场结论），这条红线不能碰。
                startNavAudioChannel(client, sharedSecret, host, context)
                startCallWatcher()
                true
            }
        } catch (error: Exception) {
            appendLog("AUDIO: 通道启动异常 - ${error.message}")
            audioSender = null
            activeAudioProfile = null
            activeAudioConnectionId = 0L
            activeAudioStartedAt = 0L
            false
        }
    }

    /**
     * 给导航播报单独建一条音频流：**101 AltAudio / `default`**。
     *
     * 为什么是这条（1.2.72）：
     *  - 混音器被整体删掉了（定拍泵、duck、水位裁剪、补静音一起删），导航不能再混进媒体流；
     *  - 真 CarPlay 的导航提示音本来就落在这条 alt audio 通道上，车机按提示音处理，
     *    要不要压低媒体由它自己决定——两路都给它，比在手机侧混音更符合协议；
     *  - `audioType=default` 是这条通道上常见的那一档（不是 media）。
     *
     * 失败无害：车机没声明该档、SETUP 被拒、发送端起不来，都只打一行日志并让
     * `navAudioSender` 保持 null。此时导航播报**没有声音**（明确的取舍：混音已经不存在），
     * 但媒体音频照常——绝不把导航塞回媒体流，那等于把删掉的混音偷偷加回来。
     *
     * 两个刻意为之的约束：
     *  1. `micPort = 0`：输入端口只属于 media 档。挂到提示音档上，宝马车机会关掉这条流
     *     甚至重启整机（2026-11-09 G38 `102/media input=0x0` 的现场结论）。
     *  2. 不在这里发 RECORD：RECORD 激活的是整个会话（空 plist），不是某一条流。本流在
     *     第一次 RECORD 之前 SETUP，由 [onRecordedAll] 与主音频一起激活。
     */
    @Synchronized
    private fun startNavAudioChannel(
        client: AirPlayClient,
        sharedSecret: ByteArray?,
        host: String,
        context: Context,
    ) {
        val audioType = NAV_AUDIO_TYPE
        // 音频兼容实验 A：只建媒体流，不建 t101/default 导航独立流。
        // 对所有车型生效；OFF 时照常建流，逐字节不变。
        if (AudioCompatExperiment.current.skipNav) {
            appendLog("AUDIO: 导航流（101/$audioType）—— 音频兼容实验 A 生效：跳过导航独立流（媒体流照常）")
            return
        }
        val secret =
            sharedSecret ?: run {
                appendLog("AUDIO: 导航流（101/$audioType）—— 没有会话密钥，导航播报将无声")
                return
            }
        val profile =
            client.audioProfileForType(audioType) ?: run {
                appendLog(
                    "AUDIO: 导航流（101/$audioType）—— 车机 /info 未声明该档，导航播报将无声" +
                        "（媒体音频不受影响）",
                )
                return
            }
        val info =
            try {
                // 3s 超时：第二条流自己慢不要紧，但它挡住的是后面那次 RECORD——
                // 而 RECORD 必须等两条流都 SETUP 完才发（补发 RECORD 会弄死宝马车机）
                client.runAudioStream(
                    secret,
                    profile,
                    AudioTuning.RAW_SPF,
                    micPort = 0,
                    fixVolume = false,
                    setupTimeoutMillis = 3_000,
                )
            } catch (error: Exception) {
                appendLog("AUDIO: 导航流协商异常 - ${error.message} —— 导航播报将无声")
                null
            }
        if (info == null) {
            appendLog("AUDIO: 导航流（101/$audioType）SETUP 失败 —— 导航播报将无声")
            return
        }
        val nav =
            AudioSender(
                host = host,
                dataPort = info.dataPort,
                streamKey = info.streamKey,
                log = { line -> appendLog(navLogLine(line)) },
                context = context.applicationContext,
                sampleRate = info.sampleRate,
                codec = profile.codec,
                streamType = profile.streamType,
                adtsFrames = AudioTuning.RAW_SPF.adts,
                controlPort = info.controlPort,
                channelCount = profile.channels,
                // 导航流：不启用静音关流（播报有大段空白）与欠载加深。
                isMedia = false,
                queueGovernorEnabled = AudioQueueOption.enabled,
            )
        if (!nav.startPassthrough()) {
            appendLog("AUDIO: 导航流（101/$audioType）发送端启动失败 —— 导航播报将无声")
            return
        }
        navAudioSender = nav
        activeNavAudioProfile = profile
        // 导航流建好后才启用压低：车机只有看到 101 上有独立流 + duckAudio 才把它当导航音轨。
        // 捕获 client 快照，会话切换后旧状态机的命令不会打到新连接。
        navigationDucking?.close()
        navigationDucking =
            NavigationDucking(
                send = { duck -> currentClient === client && client.postNavigationDucking(duck) },
                log = ::appendLog,
            )
        appendLog(
            "AUDIO: ✓ 导航播报已独立成流 t${profile.streamType}/$audioType —— ${profile.label} " +
                "dataPort=${info.dataPort} controlPort=${info.controlPort}；" +
                "9241 的 TTS 直投这条（车机按提示音处理，压低音乐由它决定），等会话 RECORD 一起激活",
        )
    }

    /** 第二条流的日志统一加前缀，免得和主音频那几百行混在一起分不清是谁打的。 */
    private fun navLogLine(line: String): String =
        if (line.startsWith("AUDIO: ")) {
            "AUDIO[导航流]: " + line.removePrefix("AUDIO: ")
        } else {
            "AUDIO[导航流]: $line"
        }

    /**
     * 用户手动「重启音频」——方向盘语音键短按三次触发（[io.github.shaonialife.carptocar.carlife.VoiceKeyGesture]）。
     *
     * ## 为什么需要它
     *
     * 2026-11-17 两份实车日志里，「画面还在、音乐没了」至少有三种成因：CarLife 引擎退出后
     * 只恢复了视频、车机侧音频输出设备被释放（`sampleTime` 照涨、喇叭全静）、泵线程被 park
     * 到时间轴错位。过去唯一的解法是停车熄火重连，代价是整个 CarPlay 会话重建（十几秒、
     * 可能再触发一轮握手失败）。三连击把它压到 1~2 秒，且**不用看屏幕**。
     *
     * ## 做三件事，按「代价从小到大」
     *
     * 1. **重置泵**（[io.github.shaonialife.carptocar.carplay.media.audio.AudioSender.restartPipeline]）：
     *    清缓冲、重排定拍原点。RTP 时间轴不动，所以哪怕后面两步都没做，这一步也不会更糟。
     * 2. **恢复播放**：语音键会让车机借走主音频并暂停本机媒体，只重建流不会让播放器重新开始。
     * 3. **重建音频流**（[rebuildAudioChannel]）：新建一条流逼车机重开输出通路。
     *    **先建新的、成功了才停旧的**——SETUP 被拒时旧流仍在推，绝不把「有声音」变「没声音」。
     *
     * 车机此刻持有/借用主音频（`phoneOwnsAudio=false`）时不抢：抢会把车机的借用栈重置掉，
     * 它归还时反而找不到自己的借用。挂起到它归还后再建（见 [handleCarAudioTransfer]）。
     *
     * 入口有两个，共用同一套动作：方向盘语音键短按三次（[VoiceKeyGesture]）与界面上的
     * 「立即重启一次」按钮。两者都是**异步、立即返回**——SETUP/RECORD 会阻塞几百毫秒，
     * 不能在主线程或 iAP2 事件线程上做。
     */
    fun requestAudioRestart(reason: String) {
        audioRestartWorker.execute { restartAudioNow(reason) }
    }

    /**
     * 真正干活的重启（[requestAudioRestart] 与音频自愈共用）。
     *
     * @param resumePlayback 顺带恢复媒体播放。用户手动触发时为 true（三连击的语义就是
     *   「我要声音回来」）；**自动自愈必须为 false**——用户可能自己按了暂停，
     *   自动恢复播放属于「把用户没要的东西塞回去」。
     * @return 是否「已经处理」（重建成功，或已挂起等车机归还主音频）；
     *   false = 这条音频流没建起来，调用方（自愈看门狗）据此决定退避重试。
     */
    private fun restartAudioNow(
        reason: String,
        resumePlayback: Boolean = true,
    ): Boolean {
        // 2026-12-11：AA 会话不走 iAP2、没有 currentClient，过去这里会直接拒绝
        // （日志「重启音频被忽略——当前没有在线的 CarPlay 会话」）。AA 的音视频都由
        // AapLinkManager 经 AAP 通道送出，音频恢复走 AA 自己的入口。先分流再判 CarPlay client。
        if (LinkRouter.current == LinkProtocol.AA &&
            io.github.shaonialife.carptocar.aap.AapLinkManager.isConnected()
        ) {
            val ok = io.github.shaonialife.carptocar.aap.AapLinkManager.restartAaAudio(reason)
            appendLog("AUDIO: AA 会话重启音频（$reason）→ ${if (ok) "已执行" else "会话不在线"}")
            uiHintSink?.invoke(if (ok) "音频已重启（AA）" else "AA 会话不在线，无法重启音频")
            return ok
        }
        val client = currentClient
        if (client == null || client.cancelled || !client.controlSessionAlive) {
            appendLog("AUDIO: 重启音频（$reason）被忽略——当前没有在线的 CarPlay 会话")
            uiHintSink?.invoke("没有在线会话，无法重启音频")
            return false
        }
        val sender = audioSender
        val pipelineReset = audioSender?.restartPipeline(reason) ?: false
        navAudioSender?.restartPipeline(reason)
        // 手动重启的语义就是「我要声音回来」：**无条件**先解掉车机侧暂停门禁。
        // 旧实现只在「手机上那条媒体会话不是播放态」时才恢复播放，于是「音乐在播 + 门禁卡死」
        // 这一支（通话被车机永久接管后最常见的形态）重启完仍然按原样丢包，用户看到的是
        // 「按了重启也不行」。这里只解门禁，不补发播放键。
        if (resumePlayback) CarLifeHijack.releaseCarPauseGate("手动重启音频（$reason）")
        if (resumePlayback && MediaSessionsState.nowPlaying?.playing != true) {
            // 三连击的语义就是「我要声音回来」，所以这里无条件恢复一次播放；
            // 用户若本来就想暂停，自己再按一次暂停即可（比「重建完依然静音」可接受）。
            CarLifeHijack.resumeMediaFromCar("重启音频后恢复播放（$reason）")
        }
        if (!client.phoneOwnsAudio) {
            pendingAudioRebuild = reason
            appendLog("AUDIO: 车机当前持有/借用主音频——先不抢，等它归还后再重建音频流（$reason）")
            uiHintSink?.invoke("音频已重置，等车机归还主音频后自动重建")
            return true
        }
        pendingAudioRebuild = null
        if (pipelineReset && sender != null && sender.isRunning) {
            val rebuilt = rebuildAudioChannel(reason)
            appendLog(
                if (rebuilt) {
                    "AUDIO: ✓ 重启音频完成（新流已建、旧流已停）"
                } else {
                    "AUDIO: 重启音频只完成了一半——泵已重置，音频流重建失败（旧流仍在推）"
                },
            )
            uiHintSink?.invoke(if (rebuilt) "音频已重启" else "音频已重置（流重建失败，旧流仍在推）")
            return rebuilt
        }
        // 流根本没在推（引擎退出后没恢复、上一轮拆流没建回来、发包失败被 stop）：
        // 这不是「重建」而是「补建」，走与「资源取得」完全相同的路径，顺带把 RECORD 补上。
        appendLog("AUDIO: 发送端没在运行（$reason）→ 按补建处理：整条音频流重建")
        val context = appContext?.applicationContext
        val secret = currentSharedSecret
        val started =
            context != null && secret != null &&
                applyAudioOwnership(context, client, secret, true)
        appendLog(
            if (started) {
                "AUDIO: ✓ 重启音频完成（原本没有在推的流，已重新建立并激活）"
            } else {
                "AUDIO: 重启音频失败——音频流没能建立（车机未声明可用音频档或 SETUP 被拒）"
            },
        )
        uiHintSink?.invoke(if (started) "音频已重启" else "音频重启失败，详见日志")
        return started
    }

    /**
     * 会话 RECORD 成功后激活**所有**音频发送端。
     *
     * 收成一处的原因是：RECORD 有 5 条成功路径（首次、资源取得后、主屏归还、看门狗补发…），
     * 每条都手写一遍 `audioSender?.onRecorded()` 时，漏掉第二条流就会表现成
     * 「导航流 SETUP 成功、车机一声不出」——这种漏很难在日志里看出来。
     */
    private fun onRecordedAll() {
        audioSender?.onRecorded()
        navAudioSender?.onRecorded()
        maybeScheduleProactiveAudio(currentClient)
    }

    /**
     * P1（开关 `proactive_audio_on_link`，默认关）：会话建好后主动取一次主音频。
     *
     * 宝马 MGU-50-J 的脾气是「没有音频会话就不交屏」：视频和 ACK 都正常，车机停在
     * 自己的主页，只有用户放首歌才切进 CarPlay。开关打开后，1.5 秒后（首帧已出、
     * 控制会话已就绪）若无音频流且主音频不在手机手里，就置一次播放意图并走既有
     * `modesChanged → SETUP → RECORD`。**未实车验证的通用化能力**——不按车机指纹
     * 判定，由用户在设置里按车型自行开启。
     */
    private fun maybeScheduleProactiveAudio(client: AirPlayClient?) {
        if (client == null || !DisplayPrefs.proactiveAudioOnLink(appContext ?: return)) return
        if (!proactiveAudioScheduled.compareAndSet(false, true)) return
        Thread({
            try {
                Thread.sleep(PROACTIVE_AUDIO_DELAY_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (currentClient !== client || client.cancelled || connectCancelled) return@Thread
            if (audioSender?.isRunning == true) return@Thread
            if (client.phoneOwnsAudio) return@Thread
            appendLog("AUDIO: 主动申请主音频（实验开关开）——无播放意图也取一次，专治「视频在送但车机不交屏」")
            audioIntent.setPlayback(media = true, navigation = false, newMediaIntent = true)
            resourceStreams?.reconcile()
        }, "proactive-audio").apply { isDaemon = true }.start()
    }

    // ---- 音频自愈（2026-11-21）----

    /** 自愈看门狗是否已启动（幂等，跟随进程而不是会话）。 */
    private var audioSelfHealStarted = false

    /** 连续「引擎在推 PCM、音频流已停」多久才动手（防抖，别让一次拆链收尾就触发重建）。 */
    private const val AUDIO_HEAL_DEAD_MS = 3_000L

    /** 每一轮最多重建几次；再失败就只提示用户（继续硬试只会 SETUP 风暴）。 */
    private const val AUDIO_HEAL_MAX_ATTEMPTS = 5

    /** 自愈看门狗节拍。 */
    private const val AUDIO_HEAL_TICK_MS = 5_000L

    /** 本轮自愈已尝试次数 / 下一次允许尝试的时刻（uptimeMillis）。 */
    private var audioHealAttempts = 0
    private var audioHealNextAt = 0L
    private var audioHealGaveUp = false

    /** 上一拍看到的丢弃计数（判断「还在持续丢」而不是「丢过就完了」）。 */
    private var audioHealLastDropSeen = 0

    /** 连续丢弃的开始时刻；0 = 当前没有在丢。 */
    private var audioDeadSinceAt = 0L

    /**
     * 音频自愈看门狗：**音频流被 stop 掉之后，只要引擎还在推 PCM，就自动重建。**
     *
     * ## 为什么必须有（2026-11-21 实车日志）
     *
     * 17:27:14 与 17:37:14 各一次 `Message too long`（内核 `EMSGSIZE`），`AudioSender`
     * 当场 `stop()` 整条音频通路。此后 10 分钟里引擎照常每 10 秒推 PCM、每 10 秒被丢弃，
     * 日志喊了 60 遍「音频流已停」——**没有任何人接手**：
     * 视频流的反复重协商（`type=110` TEARDOWN/SETUP）不带音频；
     * 界面「重启一次」按钮在 `restartPipeline` 里被 `!running` 直接挡掉；
     * 真正能重建的 RTSP SETUP 那一刻又被车机 reset 的控制通道拒成 400。
     * 结果就是「画面正常、歌名在滚、就是没声音，必须重连」。用户要的是一个能自己好起来的东西。
     *
     * ## 判据为什么是这三个一起
     *
     * 1. `audioSender != null && !isRunning`——**建成过又停了**。`sender == null` 是
     *    「本轮没要声音」（用户没勾音频），那是意图不是故障，绝不能自动重建；
     * 2. `CarLifeHijack.audioDeadDrops` 还在涨——引擎真的在推 PCM（不是用户按了暂停、
     *    也不是还没开始播）；连续涨满 [AUDIO_HEAL_DEAD_MS] 才算数，避免和收尾路径抢；
     * 3. `client.phoneOwnsAudio`——车机借走主音频时抢建会把它的借用栈重置，
     *    它归还时反而找不到自己的借用（既有路径会在归还后补做）。
     *
     * ## 退避
     *
     * 1 分钟 → 2 → 3 → 4 → 5 分钟，5 次失败后只打一行「请重启 App 或让车机重连」。
     * 音频流一旦真的跑起来（`isRunning`）账本立刻清零——包括车机重连后新会话自带的流。
     *
     * 自愈走的恢复动作与用户手动「重启一次」完全一致（[restartAudioNow] 的补建分支），
     * 唯一区别是**不恢复媒体播放**：用户可能自己按了暂停，自动把播放塞回去属于越权。
     */
    private fun startAudioSelfHealWatchdog() {
        if (audioSelfHealStarted) return
        audioSelfHealStarted = true
        Thread({
            while (true) {
                try {
                    Thread.sleep(AUDIO_HEAL_TICK_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                runCatching { audioSelfHealTick() }
                    .onFailure { appendLog("AUDIO: 音频自愈看门狗异常 - ${it.message}") }
            }
        }, "audio-self-heal").apply {
            isDaemon = true
            start()
        }
    }

    private fun audioSelfHealTick() {
        val sender = audioSender
        // 音频在推 = 一切正常：账本清零（含「上一轮放弃」的标记，下次故障重新给机会）
        if (sender != null && sender.isRunning) {
            if (audioHealAttempts > 0 || audioHealGaveUp) {
                appendLog("AUDIO: 音频流已恢复运行——自愈计账清零（此前尝试 $audioHealAttempts 次）")
            }
            audioHealAttempts = 0
            audioHealGaveUp = false
            audioHealNextAt = 0L
            audioDeadSinceAt = 0L
            audioHealLastDropSeen = 0
            CarLifeHijack.resetAudioDeadDrops()
            return
        }
        // 本轮还没建过音频流（没要声音 / 尚未协商出档位）：不折腾
        if (sender == null) return
        val client = currentClient
        if (client == null || client.cancelled || !client.controlSessionAlive) return
        // 通话中音频由 callWatcher 换档管理，别在这里抢
        if (audioInCallMode) return

        val now = android.os.SystemClock.uptimeMillis()
        val drops = CarLifeHijack.audioDeadDrops
        if (drops == audioHealLastDropSeen) {
            // 这一拍没有任何新丢弃：引擎停了（用户暂停）或已经不在推 → 连续窗口断开
            audioDeadSinceAt = 0L
            return
        }
        audioHealLastDropSeen = drops
        if (audioDeadSinceAt == 0L) audioDeadSinceAt = now
        if (now - audioDeadSinceAt < AUDIO_HEAL_DEAD_MS) return
        if (!client.phoneOwnsAudio) return
        if (now < audioHealNextAt) return
        if (audioHealAttempts >= AUDIO_HEAL_MAX_ATTEMPTS) {
            if (!audioHealGaveUp) {
                audioHealGaveUp = true
                appendLog(
                    "AUDIO: 音频自愈已放弃（连续 ${AUDIO_HEAL_MAX_ATTEMPTS} 次重建失败）——" +
                        "请重启 App 或让车机重连后再试",
                )
            }
            return
        }

        audioHealAttempts++
        // 退避：第 1 次立刻试，之后 2/3/4/5 分钟（单位都是分钟）
        audioHealNextAt = now + audioHealAttempts.coerceAtMost(5) * 60_000L
        appendLog(
            "AUDIO: 音频自愈（第 $audioHealAttempts/$AUDIO_HEAL_MAX_ATTEMPTS 次）——" +
                "引擎仍在推 PCM，但音频流已停，自动重建整条流",
        )
        val healed = restartAudioNow("音频自愈（引擎在推 PCM 但音频流已停）", resumePlayback = false)
        if (healed) {
            audioDeadSinceAt = 0L
            audioHealLastDropSeen = 0
            CarLifeHijack.resetAudioDeadDrops()
            appendLog("AUDIO: ✓ 音频自愈成功——声音应已恢复")
        } else {
            appendLog("AUDIO: 音频自愈本次没成功——${audioHealNextAt - now}ms 后再试")
        }
    }

    /**
     * 通话结束后**重建整条音频流**（新的 streamConnectionID / 新端口 / 新编码器）。
     *
     * 2026-10-26 实测（1.0.5 · 奥迪 MIB3 + WinPlay 车机盒）：微信来电挂断后
     * `/feedback` 的 `sampleTime` 仍按 **1.00 倍**实时推进（接收端在正常解码排播），
     * 电平表同时证明推的是**真声音**（100%，非零 99%），车机却一点声都不出。
     * 两个「接收端在消费」的证据合起来只剩一种解释：**它的音频输出设备在通话期间
     * 被释放后没重新打开**——解码照旧、输出通路断开。
     *
     * 这类卡死下改音量（本机 `GET_PARAMETER volume` 返回空 body，车机不支持查询，
     * `SET_PARAMETER` 也无效果）和补同步包都不能救，因为本机侧时钟与内容都是正常的。
     * 唯一在 App 侧能做的、也正是「重连一次就好」在音频层的等价物：
     * 让接收端**新建一条音频流**，逼它重新打开输出通路。
     *
     * 顺序刻意是「**先协商新的、成功了才停旧的**」：SETUP 被拒时旧流仍在推，
     * 绝不能把「本来还有声」搞成「彻底没声」。
     */
    @Synchronized
    fun rebuildAudioChannel(reason: String): Boolean {
        val client = currentClient ?: return false
        if (!client.phoneOwnsAudio) {
            // 旧实现这里直接 return false，一行日志都没有：通话结束后车机迟迟不还主音频时，
            // 日志里只剩「通话结束 2.5 秒后」这一条，看不出音频为什么没回来。
            appendLog("AUDIO: $reason → 车机仍持有主音频，暂不重建音频流（它归还后会自动恢复）")
            return false
        }
        val secret = currentSharedSecret ?: return false
        val host = currentAudioHost ?: return false
        val profile = activeAudioProfile ?: return false
        val context = appContext?.applicationContext ?: return false
        val old = audioSender ?: return false
        if (!old.isRunning) return false
        // 通话中在线的是通话档（activeCallProfile），这里按 activeAudioProfile 重建
        // 会把通话流拆掉换成媒体流——声音直接串台。挂断后的切回由 switchAudioScene 负责。
        if (audioInCallMode) {
            appendLog("AUDIO: $reason → 当前在通话档上，不重建媒体流（挂断后会自动切回）")
            return false
        }
        val oldConnId = activeAudioConnectionId
        appendLog(
            "AUDIO: $reason → 重建音频流（先 TEARDOWN 旧流 connId=$oldConnId、再 SETUP 新流：" +
                "同一 (type,audioType) 上不允许两条并存）",
        )
        // 1) 先停发包：TEARDOWN 之后旧流不该再有包打到已释放的端口
        old.stop()
        audioSender = null
        activeAudioStartedAt = 0L
        // 2) 拆旧流。宝马车机对同一 (type,audioType) 的第二条流一律 400，
        //    不拆就永远建不起来（1.2.81 现场连按 4 次「立即重启一次」全是 400）。
        if (!client.teardownStreamById(profile.streamType, oldConnId)) {
            appendLog("AUDIO: 旧流 TEARDOWN 未被接受（connId=$oldConnId）——仍尝试 SETUP：部分固件只回 ACK")
        }
        activeAudioConnectionId = 0L
        // 3) 再建新流
        val info =
            try {
                // 重建时把上行端口继续声明进去：不然车机以为手机不要麦了，通话里反而没上行
                client.runAudioStream(secret, profile, AudioTuning.RAW_SPF, micPort = micPortFor(profile, micUplink))
            } catch (error: Exception) {
                appendLog("AUDIO: 重建协商异常 - ${error.message}")
                null
            }
        if (info == null) {
            appendLog("AUDIO: 重建 SETUP 失败——旧流已拆，本条音频无法恢复（重连会话可恢复）")
            return false
        }
        activeAudioConnectionId = info.streamConnectionId
        // 新流的密钥盐变了，上行监听跟换
        micUplink?.updateKey(secret, info.streamConnectionId)
        // 看门狗线程跟随 audioSender 字段：换流后自动续上，所以这里**不该**置
        // callWatcher = null —— 那只丢引用、旧线程仍在跑，紧接着 startCallWatcher()
        // 再起一个就成双线程（两边同时切音频流）。startCallWatcher 自己有 isAlive 检查。
        val sender =
            AudioSender(
                host = host,
                dataPort = info.dataPort,
                streamKey = info.streamKey,
                log = { line -> appendLog(line) },
                context = context,
                sampleRate = info.sampleRate,
                codec = profile.codec,
                streamType = profile.streamType,
                adtsFrames = AudioTuning.RAW_SPF.adts,
                controlPort = info.controlPort,
                channelCount = profile.channels,
                // 重建的仍是媒体位置主音频流，队列治理参数与首次构造保持一致。
                isMedia = true,
                queueGovernorEnabled = AudioQueueOption.enabled,
            )
        audioSender = sender
        if (!sender.startPassthrough()) {
            audioSender = null
            activeAudioStartedAt = 0L
            activeAudioConnectionId = 0L
            appendLog("AUDIO: 音频流重建后启动失败——本次仅推视频（重连可恢复）")
            return false
        }
        activeAudioStartedAt = android.os.SystemClock.uptimeMillis()
        startCallWatcher()
        // 新流是在「会话已激活」之后加入的：按 AirPlay 语义必须补发 RECORD 纳入会话，
        // 否则车机对 SETUP 回 200、给端口，但不排播（见 startAudioChannel 同名注释）。
        if (client.record()) sender.onRecorded()
        appendLog(
            "AUDIO: 音频流重建完成（新 dataPort=${info.dataPort} " +
                "controlPort=${info.controlPort}）——若仍无声，说明卡在车机音源选择而非本机",
        )
        return true
    }

    /**
     * 按场景**换一条音频流**（媒体档 ↔ 通话档），先建新的、成功了才停旧的。
     *
     * 为什么必须换流而不是改参数：`audioType` 只在 SETUP 里出现一次，一条流建成后
     * 无法中途改变语义。车机把 media / telephony 当**两台不同的输出设备**——这也是
     * 通话在车机上没声音的根本原因（媒体流一直占着媒体通路，通话通路从没被打开）。
     *
     * 顺序沿用 [rebuildAudioChannel] 的约定：新流 SETUP 成功后才停旧流，SETUP 被拒时
     * 旧流仍在推，绝不把「本来有声音」搞成「彻底没声」。成功后补一次 RECORD，
     * 否则车机对后加入的流只给端口不排播。
     *
     * 音源**不变**：CarLife 引擎的 PCM 还是喂给 [AudioSender]，只是接收端换了输出通路
     * （[CarLifeAudioSink] 取的是 `SessionController.audioSender`，换字段即生效）。
     *
     * @return 是否真的切过去了（false = 保持原流，调用方据此决定兜底动作）
     */
    @Synchronized
    private fun switchAudioScene(
        inCall: Boolean,
        reason: String,
    ): Boolean {
        if (audioInCallMode == inCall) return true
        val client = currentClient ?: return false
        if (!client.phoneOwnsAudio) return false
        val secret = currentSharedSecret ?: return false
        val host = currentAudioHost ?: return false
        val context = appContext?.applicationContext ?: return false
        val old = audioSender ?: return false
        if (!old.isRunning) return false
        val target: AudioProfile? =
            if (inCall) {
                val candidates = client.callCandidates()
                if (candidates.isEmpty()) {
                    // 车机没声明 telephony：没有通话通路可切。这不是失败，是这台车就不支持
                    // ——硬用媒体档顶替只会得到怪声（见 AudioProfile 注释）。
                    appendLog("AUDIO: $reason → 车机未声明通话音频档（telephony），保持媒体流（通话声音仍在本机）")
                    return false
                }
                val chosen = candidates.firstOrNull { it.key != rejectedCallProfileKey } ?: candidates.first()
                // 上行能力只做**诊断**（2026-10-29）：真正的麦克风上行流要用我们自己的
                // UDP 监听端口换车机推流，端口/密钥语义与下行不同，没有车机日志无法确认
                // 方向。先把结论落到日志：有候选说明车机声明了 PCM 输入位，下一轮才有依据。
                val mic = client.microphoneCandidates()
                val micText =
                    if (mic.isEmpty()) {
                        "车机 telephony 档未声明 PCM 输入位（无上行流可建）"
                    } else {
                        mic.joinToString(" ") { it.label }
                    }
                appendLog("AUDIO: 麦克风上行能力=$micText；本次下行用 ${chosen.label}")
                chosen
            } else {
                activeAudioProfile
            }
        if (target == null) {
            appendLog("AUDIO: $reason → 没有可用的${if (inCall) "通话" else "媒体"}档，保持当前流")
            return false
        }
        appendLog(
            "AUDIO: $reason → 音频流切换 ${if (inCall) "媒体→通话" else "通话→媒体"}（${target.label}）",
        )
        val info =
            try {
                // 同理：换档（媒体↔通话）也是新流，上行端口继续声明，避免车机当手机不要麦
                client.runAudioStream(secret, target, AudioTuning.RAW_SPF, micPort = micPortFor(target, micUplink))
            } catch (error: Exception) {
                appendLog("AUDIO: 切换协商异常 - ${error.message}")
                null
            }
        if (info == null) {
            if (inCall) rejectedCallProfileKey = target.key
            appendLog("AUDIO: 切到 ${target.label} 失败——保持原音频流继续推（不降级成无声）")
            return false
        }
        micUplink?.updateKey(secret, info.streamConnectionId)
        // 跟随当前在线的那条流：切回媒体档后，「立即重启一次」要拆的就是它
        activeAudioConnectionId = info.streamConnectionId
        // 新流已就绪：停旧流。旧流不再有包，接收端会在超时后自行回收。
        old.stop()
        audioSender = null
        val sender =
            AudioSender(
                host = host,
                dataPort = info.dataPort,
                streamKey = info.streamKey,
                log = { line -> appendLog(line) },
                context = context,
                sampleRate = info.sampleRate,
                codec = target.codec,
                streamType = target.streamType,
                adtsFrames = AudioTuning.RAW_SPF.adts,
                controlPort = info.controlPort,
                channelCount = target.channels,
                // 切换档位后仍是媒体位置主音频流，队列治理参数与首次构造保持一致。
                isMedia = true,
                queueGovernorEnabled = AudioQueueOption.enabled,
            )
        audioSender = sender
        if (!sender.startPassthrough()) {
            audioSender = null
            appendLog("AUDIO: 切换后音频流启动失败——本段仅推视频（重连可恢复）")
            return false
        }
        audioInCallMode = inCall
        activeCallProfile = if (inCall) target else null
        if (!inCall) rejectedCallProfileKey = null
        // 新流是在「会话已激活」之后加入的：按 AirPlay 语义必须补发 RECORD 纳入会话，
        // 否则车机对 SETUP 回 200、给端口，但不排播。
        if (client.record()) sender.onRecorded()
        appendLog(
            "AUDIO: 音频流已切到 ${target.label}（dataPort=${info.dataPort} " +
                "controlPort=${info.controlPort}）——音源不变，只换了接收端输出通路",
        )
        // 通话档建好**之后**才告诉车机「正在通话」：顺序反了它会切到一条还没建的流上。
        if (inCall) runCatching { client.pushCallState() }
        return true
    }

    /**
     * 当前通话状态（iAP2 `CallState`），由 `AudioManager.mode` 反推。
     *
     * 只区分「正在通话」与「无通话」：这两种都不会误报。`RINGTONE` 与 `IN_CALL` 一起
     * 归为通话通路被占用——车机据此把音频路由让给 telephony 档。
     * 面板来电/去电的区分依赖 `READ_PHONE_STATE` + 通话 App，不在本层职责内。
     */
    private fun callStateOf(): Int {
        val manager =
            appContext?.applicationContext?.getSystemService(Context.AUDIO_SERVICE)
                as? android.media.AudioManager ?: return VirtualIap2Link.IAP2_CALL_STATE_NONE
        return when (manager.mode) {
            android.media.AudioManager.MODE_RINGTONE -> VirtualIap2Link.IAP2_CALL_STATE_INCOMING
            android.media.AudioManager.MODE_IN_CALL,
            android.media.AudioManager.MODE_IN_COMMUNICATION,
            -> VirtualIap2Link.IAP2_CALL_STATE_ACTIVE
            else -> VirtualIap2Link.IAP2_CALL_STATE_NONE
        }
    }

    /** 延迟 2.5 秒再重建：让车机先把通话通路的资源收干净，避免两边抢音频设备。 */
    private fun scheduleAudioRebuild() {
        val worker =
            Thread {
                try {
                    Thread.sleep(AUDIO_REBUILD_DELAY_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                runCatching { rebuildAudioChannel("通话结束 ${AUDIO_REBUILD_DELAY_MS / 1000} 秒后") }
                    .onFailure { appendLog("AUDIO: 重建异常 - ${it.message}") }
            }
        worker.isDaemon = true
        worker.name = "audio-rebuild"
        worker.start()
    }

    /**
     * 通话状态看门狗（音频会话期间每秒看一次 `AudioManager.mode`）。
     *
     * 2026-10-26 真机现象：微信来电接听后声音转到手机，挂断后车机**数据照收、`/feedback`
     * 的 sampleTime 还按 1.00 倍实时推进，就是没有声音**——说明接收端在正常消费，
     * 问题只能是「内容静音」或「接收端增益停在静音位」。
     *
     * 真 iPhone 会在会话中反复下发 `SET_PARAMETER volume`，我们只在音频 SETUP 时发过一次；
     * 车机若在通话期间把增益压到静音位，挂断后不会自己回来。所以通话结束
     * （IN_CALL / IN_COMMUNICATION / RINGTONE → NORMAL）时补两件事：
     * ① 重新核对并纠正车机音量；② 补一轮同步包重锚。两者都幂等，失败只记日志。
     */
    private fun startCallWatcher() {
        if (callWatcher?.isAlive == true) return
        val manager =
            appContext?.applicationContext?.getSystemService(Context.AUDIO_SERVICE)
                as? android.media.AudioManager ?: return
        callWatcher =
            Thread {
                // 已经**报给车机**的通话态。它与 [audioInCallMode]（通话音频档切没切成功）
                // 是两件完全不同的事，分支判据必须用这一个。
                //
                // 2026-12-01 实车定谳（AUDI 5810 / DELPHI，日志 10:36:14 → 10:37:43）：
                // 车机声明了 telephony 档但格式位对不上 → switchAudioScene 失败 →
                // audioInCallMode 恒为 false。旧代码拿 `inCall == audioInCallMode` 当短路条件，
                // 挂断时两边都是 false 直接 continue，于是「通话结束」整块**永远不执行**，
                // 包括 `appStateReporter.onCallActive(false)`。
                // 车机就此停在 appStates=2:1（PhoneCall=true），把媒体输出一直压着：
                // 数据照收、feedback 照走、送帧电平 91%~100%，车里就是没声音；按五次
                // 「重启音频」也没用——重启只换 RTP 流，appState 还是「通话中」。
                var reportedCall = false
                try {
                    var lastMode = manager.mode
                    // 起手先对齐一次：看门狗可能是在通话中途才起来的（切场景后重建 sender）。
                    // 上一只看门狗若在通话中断气，这里也会把陈旧的 PhoneCall=true 撤回来。
                    reportedCall = isCallMode(lastMode)
                    appStateReporter.onCallActive(reportedCall)
                    appendLog(
                        "AUDIO: 通话看门狗已启动（起始 mode=${audioModeName(lastMode)}" +
                            "，通话=${if (reportedCall) "是" else "否"}）",
                    )
                    // 目标状态与连续计数：mode 在通话建立/挂断的瞬间会抖几下（IN_CALL → NORMAL
                    // → IN_COMMUNICATION），只认「连续 2 秒同向」才动手，避免来回换流。
                    var pendingInCall = reportedCall
                    var pendingTicks = 0
                    var idleTicks = 0
                    while (true) {
                        try {
                            Thread.sleep(1_000)
                        } catch (_: InterruptedException) {
                            return@Thread
                        }
                        // 跟随字段而不是构造参数：换场景时 sender 会被整个换掉，
                        // 看门狗得继续盯新的那条流，否则切换后这个线程直接退出。
                        val sender = audioSender
                        if (sender == null) {
                            // 切换间隙（停旧 → 起新）也会短暂为 null：连续 3 次才算会话结束。
                            if (++idleTicks >= 3) return@Thread
                            continue
                        }
                        idleTicks = 0
                        if (!sender.isRunning) return@Thread
                        val mode = manager.mode
                        if (mode != lastMode) {
                            appendLog("AUDIO: 音频模式 ${audioModeName(lastMode)} → ${audioModeName(mode)}")
                            lastMode = mode
                        }
                        val inCall = isCallMode(mode)
                        // 判据是「报给车机的状态」，不是「音频档切没切上」：两者分开之后，
                        // 通话档切不上也不会再漏掉 PhoneCall=false。
                        if (inCall == reportedCall) {
                            pendingTicks = 0
                            continue
                        }
                        if (inCall != pendingInCall) {
                            pendingInCall = inCall
                            pendingTicks = 0
                            continue
                        }
                        if (++pendingTicks < 2) continue
                        pendingTicks = 0
                        reportedCall = inCall
                        if (inCall) {
                            appendLog("AUDIO: 进入通话（${audioModeName(mode)}）→ 报 PhoneCall=true 并尝试通话音频档")
                            // 车机的 PhoneCall 应用态：它据此切通话 UI 并压掉媒体输出
                            //（与我们切音频档是两件事，所以先报状态、再尽力切档）
                            appStateReporter.onCallActive(true)
                            val switched =
                                runCatching { switchAudioScene(true, "进入通话") }.getOrElse {
                                    appendLog("AUDIO: 切换通话档异常 - ${it.message}")
                                    false
                                }
                            if (!switched) {
                                appendLog("AUDIO: 通话档未切上——车机侧通话通路不会打开，通话声音仍在本机")
                            }
                        } else {
                            // ① 先撤 PhoneCall：车机收到 false 才会把被压掉的媒体输出放回来。
                            //    这一步不能省，也不能等音频档——实车上正是它丢了才永久没声。
                            appendLog("AUDIO: 通话结束——撤销 PhoneCall、重新核对车机音量并补同步包")
                            appStateReporter.onCallActive(false)
                            currentClient?.refreshVolume("通话结束")
                            sender.resyncAnchor("通话结束")
                            // 通话期间车机常把主音频整个接管，结束后只回 transferType=2（永久归属
                            // 还给手机）而不发借用结束帧。门禁虽然会在 5 秒后自恢复，但这里立刻确认
                            // 一次：主音频已经在我们手里，就没有「等它归还」的必要了。
                            if (currentClient?.phoneOwnsAudio == true && CarLifeHijack.isCarPauseHeldByCar()) {
                                CarLifeHijack.releaseCarPauseGate("通话结束，主音频已归还手机")
                            }
                            if (audioInCallMode) {
                                val switched =
                                    runCatching { switchAudioScene(false, "通话结束") }.getOrElse {
                                        appendLog("AUDIO: 切回媒体档异常 - ${it.message}")
                                        false
                                    }
                                if (switched) {
                                    runCatching { currentClient?.pushCallState() }
                                } else {
                                    // 切不回去就按老办法重建媒体流：接收端在为通话释放过
                                    // 音频输出设备后，只有新建流才会重新打开。
                                    scheduleAudioRebuild()
                                }
                            } else {
                                // 通话档从来没切上去（车机没声明 telephony / 切换失败）：
                                // 车机端从没为通话释放过音频输出设备，重建媒体流只会白丢 2.5 秒
                                // 声音——实车上连点五次「重启音频」都没救回来正是这个道理，
                                // 缺的是上面那条 PhoneCall=false，不是一条新流。
                                appendLog("AUDIO: 本轮未切通话档——不重建媒体流，仅重锚 RTP")
                            }
                        }
                    }
                } finally {
                    // 线程退出（会话收尾 / 音频流没了）时把「通话中」撤回来：
                    // 否则车机会把下一整轮会话都当成通话中，媒体永远没声。
                    if (reportedCall) {
                        appendLog("AUDIO: 通话看门狗退出——撤销 PhoneCall（避免车机停在通话态）")
                        runCatching { appStateReporter.onCallActive(false) }
                    }
                }
            }.apply {
                isDaemon = true
                name = "audio-call-watch"
                start()
            }
    }

    /** 当前 `AudioManager.mode`（取不到时按 NORMAL，宁可少做动作也不误判成通话）。 */
    private fun currentAudioMode(): Int =
        runCatching {
            (appContext?.applicationContext?.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)?.mode
                ?: android.media.AudioManager.MODE_NORMAL
        }.getOrDefault(android.media.AudioManager.MODE_NORMAL)

    private fun isCallMode(mode: Int): Boolean =
        mode == android.media.AudioManager.MODE_IN_CALL ||
            mode == android.media.AudioManager.MODE_IN_COMMUNICATION ||
            mode == android.media.AudioManager.MODE_RINGTONE

    private fun audioModeName(mode: Int): String =
        when (mode) {
            android.media.AudioManager.MODE_NORMAL -> "NORMAL"
            android.media.AudioManager.MODE_RINGTONE -> "RINGTONE"
            android.media.AudioManager.MODE_IN_CALL -> "IN_CALL"
            android.media.AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
            else -> "mode=$mode"
        }

    /**
     * 会话结束时的**音频拆链归因**（2026-10-19 Honda HFT / Alpine 实测新增）。
     *
     * 现象：选了「视频+音频」后会话能建立、视频也正常，但音频起流约 6s 后车机把整条
     * AirPlay 会话拆掉（`EVENT: 读取结束 - Connection reset`），只推视频则稳定。
     * 车机侧不会告诉我们「哪一档音频不兼容」，只能用存活时间反推：
     *  - 音频起流后**没跑满** [AUDIO_PROFILE_PROBE_MS] 就整链被拆 → 判该档位不兼容，
     *    记入本车机名单（全部档位都被判死则置 disabled，下次直接只推视频）；
     *  - 跑满了 → 记为该档位可用，下次连接直接首选。
     *
     * 注意只在「确实起过音频」时归因；纯视频会话结束不做任何记忆改写。
     */
    private fun attributeAudioTeardown() {
        // 用户自己按「断开」不归因：这条路径上的拆链与车机无关。尤其是「补发 RECORD
        // 过敏」这条结论会改掉下一轮的**整体时序**（改音频优先），代价远大于档位记忆，
        // 不能靠猜。用户刚连上就放弃的情况（画面不对，3 秒内就断开）正好落在窗口里。
        if (connectCancelled) {
            postRecordWatch.clear()
            return
        }
        // 0) 「音频流加入后补发的那次 RECORD」之后 3.5s 内整链被拆 —— 先判这一条，而且
        //    必须排在档位归因之前。
        //
        //    2026-11-13 宝马 MGU-81 一夜 8 轮会话：5 轮死在补发 RECORD 后 1.79~2.19s，
        //    另外 3 轮同一步骤活着。同一步骤、同一档位、同样的报文，一半死一半活，
        //    说明死因是接收端内部那次竞态，不是「档位不兼容」。旧逻辑把它记成档位不兼容，
        //    那一晚同一个 AAC-LC 48k 档被误记 4 次，而它在另一轮里连续跑了 8.6 分钟——
        //    再连两轮就会把唯一能用的档位拉黑，用户只会看到「越修越没声音」。
        //
        //    归因结果直接交给 StreamOrderMemory：这台车机下一轮走音频优先，全程只发一次
        //    RECORD（先 SETUP 音频，再一次 RECORD 同时激活视频+音频）。
        postRecordWatch.take()?.let { hit ->
            StreamOrderMemory.notePostRecordRejected(appContext, hit.identity)
            appendLog(
                "AUDIO: 补发 RECORD 后 ${hit.elapsedMillis}ms 整链被车机拆掉——判定为该车机对" +
                    "「流后补 RECORD」过敏（不是音频档位问题，档位记忆不变）。" +
                    "下一轮改为音频优先：先 SETUP 音频、再一次 RECORD 同时激活",
            )
            uiHintSink?.invoke("车机在补发 RECORD 后断开——下次连接改为只发一次 RECORD")
            activeAudioProfile = null
            activeAudioConnectionId = 0L
            activeAudioStartedAt = 0L
            return
        }
        val profile = activeAudioProfile ?: return
        val startedAt = activeAudioStartedAt
        val identity = activeAudioReceiverKey
        // 通话中拆链不能算到媒体档头上：这段时间上线的是通话档（audioType=telephony），
        // 两条流在接收端是不同设备，把责任记到媒体档会让它下次被跳过。
        if (audioInCallMode) {
            appendLog(
                "AUDIO: 通话档在线期间会话被拆——不归因到媒体档 ${profile.label}" +
                    (activeCallProfile?.let { "（通话档 ${it.label}）" } ?: ""),
            )
            activeAudioProfile = null
            activeAudioConnectionId = 0L
            activeAudioStartedAt = 0L
            return
        }
        // 冻结过就别怪音频档（2026-11-06 实车）：冻结期间不送帧、不回 keepAlive，车机按超时
        // 撤会话，和档位毫无关系。旧实现只看「存活 < 20s」就记名单，把刚提到首选的 48K AAC
        // 永久排到队尾，界面还会弹「该档位导致断开」——一次 3 秒冻结就能毁掉后续所有选档。
        val nowUptime = android.os.SystemClock.uptimeMillis()
        if (ProcFreeze.suspect(nowUptime)) {
            appendLog(
                "AUDIO: 会话在进程冻结后 ${ProcFreeze.sinceLast(nowUptime) / 1000}s 被拆——" +
                    "不归因到音频档 ${profile.label}（冻结期间不回 keepAlive，车机按超时撤会话；" +
                    "档位记忆保持不变）",
            )
            activeAudioProfile = null
            activeAudioConnectionId = 0L
            activeAudioStartedAt = 0L
            return
        }
        val lived = if (startedAt > 0) android.os.SystemClock.uptimeMillis() - startedAt else -1L
        // 本轮记忆很快失效：下次连接重新按最新记忆选档
        activeAudioProfile = null
        activeAudioConnectionId = 0L
        activeAudioStartedAt = 0L
        if (startedAt == 0L || identity.isBlank()) return
        val ctx = appContext?.applicationContext
        if (lived >= AUDIO_PROFILE_PROBE_MS) {
            AudioProfileMemory.recordWorking(ctx, identity, profile.key)
            appendLog("AUDIO: 档位 ${profile.label} 存活 ${lived / 1000}s——记为本车机可用档位")
            return
        }
        val allKeys = audioCandidateKeys(identity)
        AudioProfileMemory.recordRejected(ctx, identity, profile.key, allKeys)
        val after = AudioProfileMemory.load(ctx, identity)
        appendLog(
            "AUDIO: ⚠ 档位 ${profile.label} 起流 ${lived / 1000}s 后整条会话被车机拆掉——" +
                "判定为本车机不兼容档位（已记入名单）。" +
                if (after.disabled) {
                    "全部档位均不兼容：下次连接将自动只推视频（车机侧无声音）。"
                } else {
                    "下次点「启动连接」会自动换用下一档；也可直接选「开启声音（兼容档）」。"
                },
        )
        uiHintSink?.invoke(
            if (after.disabled) {
                "本车机音频不兼容，下次连接将自动只推视频"
            } else {
                "该音频档位导致断开，已记录；重连会自动换档"
            },
        )
    }

    /** 该车机上「所有可能用到的档位键」——用于判断是否已全部试穿。 */
    private fun audioCandidateKeys(identity: String): Set<String> =
        runCatching {
            val client = currentClient ?: return@runCatching emptySet()
            val preferred = client.audioCandidates(preferCompat = audioPreferCompat).map { it.key }
            val alternate = client.audioCandidates(preferCompat = !audioPreferCompat).map { it.key }
            (preferred + alternate).toSet()
        }.getOrDefault(emptySet())

    /**
     * 车机 ctrl 邀请的来源地址（若仍可信）。
     *
     * 三道关：不是占位/回环地址、是近 [INVITE_PEER_TTL_MS] 内收到的、与本机在同一网段。
     * 三条都过才是「本车此刻的地址」；任何一条不成立就返回 null，让调用方走 mDNS/网关，
     * 不要拿一个可能是上一台车的地址去连（连错机器的代价是整轮 120s 配对窗口空转）。
     */
    private fun invitePeerHost(): String? {
        val peer = ctrlAdvertiser?.lastInvitePeer ?: return null
        if (EndpointHosts.isPlaceholder(peer)) return null
        val age = android.os.SystemClock.uptimeMillis() - (ctrlAdvertiser?.lastInvitePeerAtMillis ?: 0L)
        if (age > INVITE_PEER_TTL_MS) return null
        val local = wifiConnector?.localIpv4Address()
        if (!EndpointHosts.isSameNetwork(peer, local)) return null
        return peer
    }

    /**
     * 端点补全：优先吸收 mDNS 解析出的地址，再决定是否等待/兜底。
     *
     * 关键（2026-10-19 奥迪 4851 实车日志）：0x4301 只给了
     * `fe80::3ca8:64ff:fe7c:293e`（IPv6 链路本地），而 `_airplay._tcp` 解析出的是
     * `10.174.189.1:7000`——车机实际用 IPv4 通的。**不能因为 0x4301 带了 IPv6 就不看
     * mDNS**：那样会把唯一验证过的 IPv4 路径丢掉。这里先做一次「零等待」缓存合并，
     * 拿到 IPv4 就按 EndpointHosts 的优先级（IPv4 → IPv6）使用；缓存没命中才按需等。
     */
    private fun resolveEndpointHost(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        source: String,
    ): Iap2SenderSession.CarPlayEndpoint {
        var effective = endpoint
        val cached = endpointBrowser?.awaitEndpoint(0)
        if (cached != null) {
            effective = mergeBrowserEndpoint(effective, cached, source, needPort = effective.airPlayPort <= 0)
        }
        // ctrl 邀请来源地址：车机亲手连过我们，这是链路里唯一「它活着且我们知道它在哪」
        // 的一手证据。放在 mDNS 之后、网关之前——mDNS 是本轮新鲜解析，更可信；但当
        // mDNS 已经失效（Android 不会为已知服务补发回调）而网关又是占位值 0.0.0.0 时，
        // 这个地址就是救回整轮连接的唯一候选（2026-11-11 宝马 iD8 实测）。
        invitePeerHost()?.let { peer ->
            if (effective.ipAddresses.none { EndpointHosts.stripScope(it) == EndpointHosts.stripScope(peer) }) {
                effective = effective.copy(ipAddresses = listOf(peer) + effective.ipAddresses)
                appendLog(">>> [$source] 车机 ctrl 邀请来源地址 $peer 作为候选（车机刚从这里连过我们）")
            }
        }
        val needHost = !EndpointHosts.hasUsable(effective.ipAddresses)
        val needPort = effective.airPlayPort <= 0
        if (!needHost && !needPort) return effective

        phaseHint = "mDNS 解析车机地址…"
        appendLog(">>> [$source] 0x4301 端点不完整（port=${effective.airPlayPort} ips=${effective.ipAddresses}），取 mDNS 车机 _airplay._tcp…")
        // 用常驻发现器的缓存（绑网时已开始后台发现，通常此时已命中）。
        // 此前现起一次发现并硬重试 3×6s：车机 mDNS 稳定时白等，不稳定时又拖满 18s。
        // 网段过滤（防误连同网 macOS 接收器）由 browser 的 accept 统一做。
        //
        // allowStale = true：本轮没新结果时沿用上一轮解析到的地址。NsdManager 不会为
        // 已发现的服务补发 onServiceFound，缓存清掉就再也回不来（宝马 iD8 第 2 轮起
        // 永远「未发现」）。旧地址可能过期，但作为候选试一次远好过退回占位网关。
        val info =
            endpointBrowser?.awaitEndpoint(ENDPOINT_RESOLVE_WAIT_MS, allowStale = true) ?: run {
                // 兜底：热点场景车机 IP = 网关（Audi 实测 .1，但取网关更通用）。
                // mDNS 在部分网络/机型上不稳定（2026-10-11 实测车机 mDNS 时有时无）；
                // 网关地址 + 默认端口 7000 直接连，AirPlay 端口是固定约定。
                //
                // **必须收全部默认网关，不能只取一条**：2026-11-04 奥迪 4910 实测
                // 默认路由里排第一的是 IPv6 链路本地 fe80::1086:…，只取首条就等于
                // 把唯一验证过的 IPv4 10.174.189.1 丢掉——那一轮 8 次重连全超时。
                // EndpointHosts 会按 IPv4 → 全局 IPv6 → 链路本地重排。
                val gateways = EndpointHosts.candidates(wifiConnector?.gatewayAddresses().orEmpty())
                if (gateways.isNotEmpty()) {
                    appendLog(
                        ">>> [$source] mDNS 未发现，兜底使用网关地址 ${gateways.joinToString(" / ")}:7000" +
                            "（车机热点网关=车机，${gateways.size} 个候选按 IPv4 优先）",
                    )
                    return effective.copy(
                        ipAddresses = gateways + effective.ipAddresses,
                        airPlayPort = if (needPort) 7000 else effective.airPlayPort,
                    )
                }
                appendLog(">>> [$source] mDNS 未发现车机 AirPlay 服务（车机可能尚未启动无线会话）")
                return effective
            }
        return mergeBrowserEndpoint(effective, info, source, needPort)
    }

    /**
     * 把一次 mDNS 解析结果并入端点：地址**追加到最前**（EndpointHosts 会按
     * IPv4 → 全局 IPv6 → 链路本地 IPv6 重排，顺序只影响同类型内部）。
     * 其余字段只在缺失时补（0x4301 的权威值不覆盖）。
     */
    private fun mergeBrowserEndpoint(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        info: android.net.nsd.NsdServiceInfo,
        source: String,
        needPort: Boolean,
    ): Iap2SenderSession.CarPlayEndpoint {
        var result = endpoint
        val address = info.host?.hostAddress
        if (address != null &&
            EndpointHosts.candidates(listOf(address)).isNotEmpty() &&
            result.ipAddresses.none { EndpointHosts.stripScope(it) == EndpointHosts.stripScope(address) }
        ) {
            result = result.copy(ipAddresses = listOf(address) + result.ipAddresses)
            appendLog(">>> [$source] mDNS 解析到车机地址 $address:${info.port}")
        }
        if (needPort && info.port > 0) {
            result = result.copy(airPlayPort = info.port)
        }
        // TXT 公钥兜底（pair-verify 校验用；0x4301 缺失时只能从这里拿）
        if (result.publicKey == null) {
            txtValue(info, "pk")?.let { result = result.copy(publicKey = it) }
        }
        if (result.deviceIdentifier == null) {
            txtValue(info, "deviceid")?.let { result = result.copy(deviceIdentifier = it) }
        }
        if (result.sourceVersion == null) {
            txtValue(info, "srcvers")?.let { result = result.copy(sourceVersion = it) }
        }
        if (result.advertisedFeatures == null) {
            AirPlayFeatures.parse(txtValue(info, "features"))?.let {
                result = result.copy(advertisedFeatures = it)
            }
        }
        return result
    }

    /**
     * Phase 1 之后车机补发 0x4301（CarPlay 窗口晚开）时的热更新入口。
     *
     * 三种归属：
     *  - 正在推流：冗余端点，忽略（与 [onCarPlayEndpoint] 同一防护，避免拆掉健康会话）；
     *  - 交接/配对进行中：热更新当前 AirPlayClient 的端点，配对循环下一轮即用新地址；
     *    若 client 尚未创建（还在绑网/等邀请）先暂存，配对线程起步时并入；
     *  - 上一轮已失败（无会话在跑）：按新端点重走一轮完整交接——Audi MMI 0000
     *    实测 0x4301 在 120s 配对窗口耗尽后 28s 才到，旧实现把它当日志垃圾丢掉，
     *    车机等 15s 无人连入即拆链，表现为「连上后自动断开」。
     */
    private fun onLateEndpoint(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        source: String,
    ) {
        if (connectCancelled) {
            appendLog(">>> [$source] 0x4301 晚到（已取消连接）——忽略")
            return
        }
        if (videoSender?.isRunning == true) {
            appendLog(">>> [$source] 0x4301 晚到（推流中）——忽略冗余端点")
            return
        }
        val client = currentClient
        if (sessionStarting) {
            if (client != null && client.pairingInProgress) {
                // 合并而非替换：0x4301 可能不带 IPv4（Audi MMI 0000 实测端点解析依赖
                // mDNS/网关），直接替换会把已解析到的地址抹掉，配对循环反而连不上。
                val merged = preferEndpoint(endpoint, client.currentEndpoint)
                val changed = client.updateEndpoint(merged, "0x4301 晚到")
                appendLog(
                    if (changed) {
                        ">>> [$source] 0x4301 晚到（配对进行中）——端点已热更新，下一轮重试用新地址"
                    } else {
                        ">>> [$source] 0x4301 晚到（配对进行中）——端点无变化，忽略"
                    },
                )
            } else {
                pendingEndpointUpdate = endpoint
                appendLog(">>> [$source] 0x4301 晚到（交接尚未创建配对客户端）——暂存，配对起步时采用")
            }
            return
        }
        // 用户已断开（BT 组件已停）时不得用晚到消息复活会话
        if (bluetoothClient?.isRunning != true && bluetoothServer?.isRunning != true) {
            appendLog(">>> [$source] 0x4301 晚到（蓝牙链路已退役）——忽略")
            return
        }
        appendLog(">>> [$source] 0x4301 晚到（上一轮已结束）——按新端点重走一轮连接")
        onCarPlayEndpoint(endpoint, "$source/0x4301 晚到")
    }

    /** 把交接期间暂存的晚到端点并入新建的客户端（建 client 与收到 0x4301 的竞态窗口）。 */
    private fun drainPendingEndpoint(client: AirPlayClient) {
        val late = pendingEndpointUpdate ?: return
        pendingEndpointUpdate = null
        if (client.updateEndpoint(preferEndpoint(late, client.currentEndpoint), "交接期间晚到 0x4301")) {
            appendLog("AIRPLAY: 交界窗口的 0x4301 端点已并入配对客户端")
        }
    }

    /**
     * 配对循环的端点刷新器（非阻塞）：只读浏览器缓存的 `_airplay._tcp`，
     * 有则并入 IP/端口/公钥等字段。返回 null = 无新信息（配对循环继续用当前端点）。
     */
    private fun enrichEndpointFromBrowser(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        source: String,
    ): Iap2SenderSession.CarPlayEndpoint? {
        val info = endpointBrowser?.awaitEndpoint(0) ?: return null
        var result = endpoint
        val address = info.host?.hostAddress
        if (address != null &&
            EndpointHosts.candidates(listOf(address)).isNotEmpty() &&
            result.ipAddresses.none { EndpointHosts.stripScope(it) == EndpointHosts.stripScope(address) }
        ) {
            result = result.copy(ipAddresses = listOf(address) + result.ipAddresses)
        }
        if (result.airPlayPort <= 0 && info.port > 0) {
            result = result.copy(airPlayPort = info.port)
        }
        if (result.publicKey == null) {
            txtValue(info, "pk")?.let { result = result.copy(publicKey = it) }
        }
        if (result.deviceIdentifier == null) {
            txtValue(info, "deviceid")?.let { result = result.copy(deviceIdentifier = it) }
        }
        if (result.sourceVersion == null) {
            txtValue(info, "srcvers")?.let { result = result.copy(sourceVersion = it) }
        }
        if (result.advertisedFeatures == null) {
            AirPlayFeatures.parse(txtValue(info, "features"))?.let {
                result = result.copy(advertisedFeatures = it)
            }
        }
        if (result == endpoint) return null
        appendLog(
            ">>> [$source] 配对期间 mDNS 刷新端点 → " +
                "${result.ipAddresses.firstOrNull()}:${result.airPlayPort}",
        )
        return result
    }

    private fun txtValue(
        info: android.net.nsd.NsdServiceInfo,
        key: String,
    ): String? =
        info.attributes[key]
            ?.toString(Charsets.UTF_8)
            ?.trimEnd { it.code == 0 }
            ?.takeIf { it.isNotEmpty() }

    /**
     * 晚到端点优先：车机明确告知的端口/公钥优先于 mDNS 合成值，
     * 但 IP 列表取并集（0x4301 可能不带 IPv4，Audi MMI 0000 实测即如此）。
     */
    private fun preferEndpoint(
        late: Iap2SenderSession.CarPlayEndpoint,
        fallback: Iap2SenderSession.CarPlayEndpoint,
    ): Iap2SenderSession.CarPlayEndpoint =
        late.copy(
            airPlayPort = if (late.airPlayPort > 0) late.airPlayPort else fallback.airPlayPort,
            ipAddresses = (late.ipAddresses + fallback.ipAddresses).distinct(),
            publicKey = late.publicKey ?: fallback.publicKey,
            deviceIdentifier = late.deviceIdentifier ?: fallback.deviceIdentifier,
            sourceVersion = late.sourceVersion ?: fallback.sourceVersion,
            advertisedFeatures = late.advertisedFeatures ?: fallback.advertisedFeatures,
        )

    /**
     * 初始 SETUP（带重连重试）。
     *
     * 已配对路径：配对循环刚连通过，SETUP 一次即可（失败就是真失败，交给降级/收尾）。
     * 明文会话路径：车机的 AirPlay 端口可能要到「用户点车机图标」后才开，
     * catplay 同样是「收到邀请才连」；这里在 [INITIAL_SETUP_WINDOW_MS] 内每 2s
     * 重连一次并重试 SETUP，避免端口晚开 1~2 秒就整轮失败。
     */
    private fun runInitialSetup(
        client: AirPlayClient,
        plainSession: Boolean,
        noPairing: Boolean,
    ): AirPlayClient.SetupInfo? {
        val first = client.runSetup()
        if (first != null || !plainSession) return first
        val deadline = android.os.SystemClock.uptimeMillis() + INITIAL_SETUP_WINDOW_MS
        var attempt = 1
        while (android.os.SystemClock.uptimeMillis() < deadline && !connectCancelled) {
            attempt++
            appendLog("AIRPLAY: 明文 SETUP 第 ${attempt - 1} 次未通过——2s 后重连重试（车机 AirPlay 端口可能尚未开放）")
            try {
                Thread.sleep(2_000)
            } catch (_: InterruptedException) {
                return null
            }
            if (connectCancelled) return null
            client.close()
            if (!client.reconnect(2_000)) continue
            val retried = client.runSetup()
            if (retried != null) {
                appendLog("AIRPLAY: ✓ 明文 SETUP 在第 $attempt 次尝试成功")
                return retried
            }
            // 端口开了但 SETUP 仍被拒：TXT 判断可能错了，交给调用方的加密升级路径
            if (!noPairing) return null
        }
        return null
    }

    /**
     * 连上就立刻给反馈：会话已激活、但 CarLife 还没出画面时，**马上**把提示推到车机屏幕。
     *
     * 2026-11-06 用户要求：不要对着黑屏等 20 秒首帧门超时才发现「原来是 CarLife 没在出画面」。
     *
     * 提示帧本身是一帧 H.264（SPS/PPS+IDR，见 [VideoSender.pushNotice]），推上去之后空闲保活
     * 会每秒重发它——所以文字会一直挂在车机上，直到 CarLife 的真实 IDR 到达（真实帧会替换
     * `lastIdrNals`，提示自动消失）。
     *
     * 判据用 [videoSessionFrameBase]（attach **之前**取的累计送达数）：
     *  - 本次会话一帧都没送出去 → 提示；
     *  - 缓存回放/真实帧已经有增长 → 不提示（否则会拿提示帧盖掉刚显示的页面）。
     */
    private fun startCarlifeWaitNotice() {
        Bg.run("carlife-wait-notice") {
            // 先给「缓存回放 / 引擎首帧」一点时间：正常车机 <1s 就有画面，不能一上来就盖提示
            sleepQuietly(NOTICE_FIRST_DELAY_MS)
            if (connectCancelled) return@run
            var pushed = 0
            while (pushed < NOTICE_MAX_PUSHES) {
                if (connectCancelled || videoSender?.isRunning != true) return@run
                if (CarLifeHijack.framesDelivered > videoSessionFrameBase) {
                    if (pushed > 0) {
                        appendLog("CARLIFE: 画面已接上——车机侧提示帧会被真实画面替换")
                    }
                    return@run
                }
                // 两种「没画面」要说清：源在出帧但没送达（链路/配置），还是源压根没出帧
                // （CarLife 没进无线连接）。用 sourceActive（带新鲜度）而不是 isStreaming。
                val lines =
                    if (CarLifeHijack.sourceActive) {
                        listOf("已连接，但车机还没收到画面", "请在车机上重连或重启 CarLife+ 无线连接")
                    } else {
                        listOf("已连接，但没有 CarLife 画面", "请在手机上打开 CarLife+ →「无线连接」")
                    }
                val sent = videoSender?.pushNotice(lines) == true
                pushed++
                carlifeNoticePushedAt = android.os.SystemClock.uptimeMillis()
                if (pushed == 1) {
                    appendLog(
                        "STAGE: 车机已连接但还没有 CarLife 画面——已立即推送提示帧到车机屏幕" +
                            (if (sent) "" else "（送出失败，仅日志兜底）") +
                            "；CarLife 出画面后提示会被真实帧替换",
                    )
                }
                sleepQuietly(NOTICE_REPEAT_MS)
            }
        }
    }

    /**
     * 记住「这一轮真的出过画面」的端点，供车机下次不发 0x4301 时复用（[NetworkMemory]）。
     *
     * 只在**首帧到达后**调用：配对成功但没出画面的一轮（SETUP 500、重建协商失败等）
     * 不应该写进记忆——那种端点多半正是坏的，记下来只会让下次复用照样失败。
     */
    private fun rememberNetworkEndpoint() {
        val ctx = appContext ?: return
        val endpoint = lastSessionTarget?.endpoint ?: return
        if (!NetworkMemory.isCacheable(endpoint)) return
        NetworkMemory.record(ctx, endpoint)
        appendLog(
            "NET: 已记住本轮网络信息（SSID=${endpoint.ssid}、" +
                "${endpoint.ipAddresses.firstOrNull() ?: "(无地址)"}:${endpoint.airPlayPort}）" +
                "——下次车机不发 0x4301 时可直接复用",
        )
    }

    /**
     * 首帧门：SETUP 成功之后等首帧，超时**只报告不拆链**。
     *
     * 等的是「车机真的收到首帧」（`CarLifeHijack.framesDelivered` 相对本次会话起点有增长），
     * **不是** `CarLifeHijack.isStreaming`（CarLife 单方面在推流）。
     * 后者为 true 只代表 CarLife 把帧扔进了劫持层，不代表帧进了车机通道——一旦 SPS/VideoConfig、
     * 重连等待新 IDR、或 socket 任一处卡住，`submitH264` 会返回 false，车机永远等不到画面，
     * 但 isStreaming 早已为 true。旧逻辑只判断 isStreaming，于是「连接上却一直等视频」时立刻
     * return，把故障当成正常，也不弹任何提示（用户实测：CarPlay 已连、App 显示「已劫持」、
     * 车机却一直等视频、且不提示「未劫持」）。
     *
     * 注意 framesDelivered 是跨会话累加、从不归零的，必须用「本次会话起点」的差值判断，
     * 否则会把上一次成功会话的帧数误当成已送达（CarLifeHijack 侧的 startFirstFrameWatchdog
     * 也是同一套 baseline 思路）。
     *
     * 为什么不拆：拆链由视频看门狗与冻结恢复负责，再叠一套超时就是两套语义互相打架
     * （这台项目历史上反复踩过）。这里要的只是「把没有画面这件事说清楚」——
     * 旧日志在「SETUP 成功」之后就断片了，到底是黑屏、还是 CarLife 没在投，
     * 事后完全无从判断（2026-11-01 日志 090105 就缺这一段）。
     */
    /**
     * 本轮会话**第一次**确认车机收到视频帧：置位 [videoReadyThisSession]，
     * 开关打开时在这里清零重连计数（[VideoReadyGateOption]）。
     *
     * 幂等，且只由首帧门调用——它观察的是 `framesDelivered` 相对本会话基准的增长，
     * 即「帧真的写进了车机数据口」，不是 `VideoSender.isRunning` 那种「起了就算」的判据。
     */
    private fun markVideoReady() {
        if (videoReadyThisSession) return
        videoReadyThisSession = true
        if (VideoReadyGateOption.enabled) {
            reconnectGate.clearAttempt()
            appendLog("RETRY: ✓ 本轮已确认车机收到画面——重连计数清零（下次断链重新从最短退避起算）")
        }
    }

    private fun startFirstFrameGate() {        Bg.run("first-frame-gate") {
            videoSessionEnded = false
            // 门开即「本轮视频尚未就绪」。放在这里而不是各个 attach 点：初次挂屏与主屏归还
            // 都会重新起这道门，一处重置即可覆盖两条路径。
            videoReadyThisSession = false
            // 基准取 attach **之前**的累计送达数（videoSessionFrameBase）：缓存回放成功时
            // framesDelivered 在 attach 里已经涨过，若在这里重新取基准，会把「已经回放了画面」
            // 误判成「20s 没帧」，然后用提示帧把真实画面盖掉。
            val base = videoSessionFrameBase
            val budget = ConnectStage.FIRST_FRAME.budgetMs
            val deadline = android.os.SystemClock.uptimeMillis() + budget
            while (android.os.SystemClock.uptimeMillis() < deadline) {
                if (CarLifeHijack.framesDelivered > base) {
                    markVideoReady()
                    connectBudget.markStreaming()
                    rememberNetworkEndpoint()
                    return@run
                }
                // 只在「会话被整体收掉」（retireSession 会把 videoSender 置空）或用户取消时退出；
                // 不用 isRunning 当条件——它在这条通道刚起时可能还是 false，会让门直接失效。
                // 主屏让给车机（倒车影像等）期间没帧是正常的，归还时会重新起门
                if (connectCancelled || videoSender == null || resourceStreams?.screenPaused == true) return@run
                // 会话已经真实结束（车机关通道 / 推流收尾）：再等下去毫无意义，而且到点那句
                // 「会话本身已建立，不需要重连车机」会把用户引去在车机重启期间点重连。
                if (videoSessionEnded) {
                    appendLog(
                        "STAGE: 车机会话在首帧到达前就结束了——不再等首帧。" +
                            "若是车机自己关的通道，请等它重启完成、重新广播后再点「启动连接」",
                    )
                    return@run
                }
                sleepQuietly(250)
            }
            if (CarLifeHijack.framesDelivered > base) {
                markVideoReady()
                connectBudget.markStreaming()
                rememberNetworkEndpoint()
                return@run
            }
            // 超时仍没有任何帧送进车机通道。按「源侧最近是否真出过帧」区分两种失败
            // （sourceActive 带新鲜度；不用 isStreaming——hasVideo 一旦置位就挂着，
            // 源停摆时会误判。判定一律以真实视频流为准，不认 CarLife 进程状态）：
            //  - 源没出帧：CarLife 没劫持到画面，沿用原提示；
            //  - 源在出帧但帧没送达：连接已好、CarLife 也在投，是链路/配置问题
            //    （典型如 SPS/VideoConfig 卡住或重连后等不到新 IDR，submitH264 返回 false）。
            val carlifePushing = CarLifeHijack.sourceActive
            val noticeLines = if (carlifePushing) {
                listOf("已连接但车机未收到画面", "请在车机重连或重启 CarLife+ 无线连接")
            } else {
                listOf("未劫持到手机车联画面", "请在手机 CarLife+ 进入「无线连接」")
            }
            // 「没有 CarLife 画面」的提示已经由 startCarlifeWaitNotice 在**连上那一刻**推过了
            // （2026-11-06 用户要求：不要对着黑屏等 20 秒）。这里只在确实没提示过时才补推，
            // 避免两套文案互相覆盖、并把提示帧反复刷新。
            val recentlyNoticed =
                android.os.SystemClock.uptimeMillis() - carlifeNoticePushedAt < NOTICE_RECENT_MS
            val pushed =
                !recentlyNoticed &&
                    videoSender?.isRunning == true &&
                    (videoSender?.pushNotice(noticeLines) ?: false)
            appendLog(
                "STAGE: ⚠ ${ConnectStage.FIRST_FRAME.label}超时（${budget / 1000}s 内车机未收到本会话任何视频帧，" +
                    "CarLife推流=$carlifePushing，累计送达=${CarLifeHijack.framesDelivered - base} 帧）——" +
                    (if (carlifePushing) {
                        "CarLife 在推流但帧未送达车机（检查 SPS/VideoConfig 或重连车机）"
                    } else {
                        "画面来自本机 CarLife+：确认它处于「无线连接」且引擎在推流（7240）"
                    }) +
                    "；会话本身已建立，不需要重连车机" +
                    when {
                        pushed -> "；已向车机屏幕推送提示"
                        recentlyNoticed -> "；提示帧已在连上时推送（本次不重复）"
                        else -> ""
                    },
            )
            if (pushed) {
                // 车机偶尔会丢掉首帧：每 5s 重推一次，最多 60s；本会话一旦收到帧或会话结束即停。
                var repeats = 0
                while (videoSender?.isRunning == true &&
                    CarLifeHijack.framesDelivered <= base &&
                    !connectCancelled &&
                    repeats < 12
                ) {
                    sleepQuietly(5_000)
                    if (CarLifeHijack.framesDelivered > base || connectCancelled) break
                    val linesNow = if (CarLifeHijack.sourceActive) {
                        listOf("已连接但车机未收到画面", "请在车机重连或重启 CarLife+ 无线连接")
                    } else {
                        listOf("未劫持到手机车联画面", "请在手机 CarLife+ 进入「无线连接」")
                    }
                    videoSender?.pushNotice(linesNow)
                    repeats++
                }
            }
        }
    }

    /**
     * 屏幕接管门：首帧真的送进车机之后，看车机有没有「反应」。
     *
     * 判据来自 4580 固件的显示契约（`docs/mib3-carplay-display-contract.md`、
     * `docs/carplay-no-projection-conditions.md` 门 5）：手机发帧 → 车机解码
     * （`Video state=active`）→ 资源仲裁 → HMI 交屏。车机在解不出画面时会主动回落
     * 事件命令：`forceKeyFrame`（要 I 帧）、`changeModes`（抢/让资源）、`requestUI`。
     *
     * 2026-11-06 奥迪 CL3D（AUDI 3810）那轮实车：帧 20fps 连送 37 秒、
     * SPS = 车机画布 = 1412×654、RECORD 与 MFi 全绿，车机**一条事件命令都没发过**，
     * 屏依旧全黑。也就是说问题不在手机侧的码流/分辨率/VideoConfig 头——那条线今天
     * 四种组合全试过了。把这条结论自动写进日志，下一轮就不用再靠人工比对推。
     *
     * 对照组（为什么「零事件」可以当判据）：2026-11-03 奥迪 Q4（`AUDI 3162` / DELPHI，
     * 1.2.18-switchpool，出画面）那场会话在同一条事件通道上收到过 `changeModes`×5、
     * `requestUI`×2——车机真接管屏幕时是会说话的。
     *
     * 只观察、不改状态：真没有画面时收尾仍由视频看门狗与冻结恢复负责（这里不拆链，
     * 拆链由两套超时管着就够了，历史上叠第三套必打架）。
     *
     * 判据从此有两条腿：**事件通道有没有回落** + **车机侧实收帧率**（`/feedback` 的
     * `statsDictionary.rfps`，见 `AirPlayReceiverStats`）。两条一起看才能分清
     * 「帧根本没到车机」「到了但没解码」「解码了但 HMI 没交屏」。
     */
    private fun startScreenHandoverGate(client: AirPlayClient) {
        Bg.run("screen-handover-gate") {
            val frameBase = CarLifeHijack.framesDelivered
            val waitDeadline = android.os.SystemClock.uptimeMillis() + HANDOVER_FIRST_FRAME_WAIT_MS
            while (android.os.SystemClock.uptimeMillis() < waitDeadline) {
                if (connectCancelled || videoSender == null) return@run
                if (CarLifeHijack.framesDelivered > frameBase) break
                sleepQuietly(250)
            }
            val delivered = CarLifeHijack.framesDelivered - frameBase
            // 首帧都没送到：这是「帧没进车机」而不是「车机不认屏流」，
            // first-frame-gate 的分类比这里准，交给它，不重复刷屏。
            if (delivered <= 0) return@run
            val eventsAtFrame = carEventCount
            sleepQuietly(HANDOVER_QUIET_MS)
            if (connectCancelled || videoSender?.isRunning != true) return@run
            val events = carEventCount - eventsAtFrame
            // 车机侧实收帧率（可能为 null：固件不回报统计）
            val receive = client.screenReceiveSummary()
            val receiveLine = receive ?: "车机未回报收帧统计（该固件没有 statsDictionary）"
            if (events > 0) {
                appendLog(
                    "STAGE: 车机接管屏幕有回落信号（首帧后 ${HANDOVER_QUIET_MS / 1000}s 内 ${events} 条事件命令：" +
                        carEventTypes.joinToString("、") + "；$receiveLine）",
                )
                hidDiagnosticLine()?.let { appendLog("EVENT: $it") }
                return@run
            }
            // 零事件时再用收帧率把两种完全不同的故障切开：
            //  - 车机没收到帧（rfps 缺失/0）→ 传输/加密/数据口问题，看我们的 VideoSender；
            //  - 车机收到了却不说话（rfps≈我们送的帧率）→ 解码/HMI 交屏，看车机侧日志。
            val verdict =
                when {
                    receive == null ->
                        "⚠ 车机没回报收帧统计，无法判断帧是否到达；先看 `VIDEO: 送帧统计` 与车机侧日志"
                    client.screenReceiveFps == null || (client.screenReceiveFps ?: 0.0) < 1.0 ->
                        "⚠ 车机侧实收帧率≈0：帧没进车机前级（数据口写入成功≠车机收到）——查加密/数据口/端口"
                    else ->
                        "车机确实在收帧（$receiveLine）却不回落任何命令：帧到了但没被当屏流解码/交屏，" +
                            "**不是手机侧码流/分辨率问题**——别再调 VideoConfig"
                }
            appendLog(
                "STAGE: ⚠ 车机对画面无任何回落信号（首帧后 ${HANDOVER_QUIET_MS / 1000}s 内事件通道 0 条命令，" +
                    "已送达 $delivered 帧 ${activeStreamWidth}×${activeStreamHeight}；$receiveLine）\n" +
                    "  ↳ $verdict。\n" +
                    "  ↳ 对照：2026-11-03 奥迪 Q4（AUDI 3162）出画面那轮，同一条通道上收到过 " +
                    "changeModes×5、requestUI×2；要抓的是车机侧 CDSICarplayImpl 的 " +
                    "`<SCREEN> State changed` / `Video state=active|inactive` / " +
                    "`Failed to overtake the screen: \"<reason>\"`",
            )
            hidDiagnosticLine()?.let { appendLog("EVENT: $it") }
        }
    }

    /** BT 会话交接点：拿到 0x5703/0x4301 后两条路径流程一致——绑 WiFi → AirPlay 配对 → SETUP → 推流。 */
    private fun onCarPlayEndpoint(
        endpointIn: Iap2SenderSession.CarPlayEndpoint,
        source: String,
        /**
         * true = 这个端点是「手机已经挂在当前 WiFi 上、我们从这条网络里实际发现的服务」
         * 合成的，网络已经绑好，**不要再走加入热点那一段**（[bindToCarPlayNetwork]）。
         *
         * 只由保活期的热点探测在「读不到 SSID」时传（2026-11-11 别克 E2LB）：
         * 那种情况下合成端点里的 `ssid` 是 [CURRENT_WIFI_LABEL] 这个标签，不是真 SSID，
         * 拿它去 `joinCarWifiSpecifier` 只会一直失败，把刚发现的好端点浪费掉。
         */
        onCurrentWifi: Boolean = false,
    ) {
        var endpoint = endpointIn
        val context = appContext ?: return
        if (currentClient?.controlSessionAlive == true && resourceStreams?.screenPaused == true) {
            appendLog(">>> [$source] 主屏暂让给车机，控制会话仍活跃——忽略冗余端点")
            return
        }
        // 冗余端点防护：接收端控制器（DiPlay 实测）在我们配对推流后才完成既有的
        // RFCOMM 重连并重发 0x4301。此时重启配对会 retireSession 掉健康会话
        // （编码器 stop 竞态 = 「连上后自动断开」循环的根因）。推流中的端点一律忽略；
        // 真断连时推流自行终止（isRunning=false），下一个端点自然接续重连。
        if (videoSender?.isRunning == true) {
            appendLog(">>> [$source] 会话推流中——忽略冗余端点（接收端周期重连的重复 0x4301）")
            return
        }
        // 车机没下发 0x4301（空端点）时，先尝试复用「它上次真出过画面时给的网络信息」。
        //
        // 依据：同一台车机的热点 SSID/密码/信道/端口是固定的——2026-11-21 别克 BUICK_6369
        // 四次 0x4301 的无线组参数逐字节相同，而 08:17 那轮整轮零下发，只能干等 90 秒后拆链。
        // 缺的那一环是持久化：内存快照 [lastGoodEndpoint] 进程一重启就归零，所以落一份盘
        // （[NetworkMemory]）。只有真正出过首帧的端点才会被记录，见 [startFirstFrameGate]。
        //
        // 复用失败（入网失败 / 密码已变）会 [NetworkMemory.forget] 掉该条并回退到原来的
        // 「等车机下发 0x4301」流程，绝不会反复拿坏凭据撞墙。
        val originalEndpoint = endpoint
        var reusedFrom: NetworkMemory.Entry? = null
        if (endpoint.ssid.isEmpty() && !onCurrentWifi) {
            val cached = NetworkMemory.pick(context)
            if (cached != null) {
                reusedFrom = cached
                endpoint = cached.endpoint
                appendLog(
                    ">>> [$source] 车机未下发 0x4301——复用上次成功建链的网络信息：" +
                        "SSID=${cached.endpoint.ssid}（${NetworkMemory.describeAge(cached.savedAtMillis)}成功过，" +
                        "端点 ${cached.endpoint.ipAddresses.firstOrNull() ?: "(无地址)"}:${cached.endpoint.airPlayPort}）",
                )
            }
        }
        val attempt =
            synchronized(sessionLifecycleLock) {
                if (attemptGate.begin(source) == null) {
                    appendLog(">>> [$source] 已有会话在处理中，忽略本次端点（等待上一轮结束）")
                    return
                }
                // 新轮次起步清取消标志：上一轮可能因「BT 链路断开」置位退出（见
                // onSenderLinkClosed）——能走到这里说明 BT 组件仍在运行（用户取消路径会
                // 停组件、被上方守卫拦截），该标志属于已退场的旧轮次，不清会误伤本轮。
                connectCancelled = false
                val owner = connectionAttempt.incrementAndGet()
                lastSessionTarget = NetworkSessionTarget(endpoint, onCurrentWifi)
                audioIntent.reset(mediaPlaying = MediaSessionsState.nowPlaying?.playing == true)
                retireSessionResources()
                owner
            }
        // 新一轮交接开始：清掉上一轮（可能中途失败）遗留的晚到端点暂存，
        // 否则它会在本轮的 drain 阶段覆盖掉本会话刚解析出的端点。
        pendingEndpointUpdate = null
        // 阶段计时清零：从这里开始算「这次连接一共多久」。
        connectBudget.begin(source)
        // 新一轮推流：邀请计数归零（日志里"本流第 N 次"才读得懂）。
        // 注意**不清 [lastInviteRebuildAt]**：防抖必须跨会话生效，否则重建出来的新会话
        // 一收到邀请就再拆一次，会变成"永远在重建、永远出不了画面"。
        streamingInviteCount = 0
        lastStreamingInviteAt = 0L
        // 空端点 = 新协议车机（GM/Cinemo 等）声明会发 0x4301 但窗口内未到。
        // Iap2SenderSession 已不再为此拆链，保活泵会把晚到的 0x4301 经 onLateEndpoint
        // 送回本函数重走完整流程。这里**不占 sessionStarting**（晚到端点要走「上一轮
        // 已结束」分支），改为进入等待态：期间轮询手机 WiFi，用户手动连上车机热点
        // （密码在车机设置里可见，凯迪拉克 CT5 实测）后确认即可用该 SSID 合成端点，
        // 走 mDNS/网关兜底路径；超时再拆链让重连循环接管。
        //
        // onCurrentWifi 例外：端点虽然带着 [CURRENT_WIFI_LABEL] 这个假 SSID，但它来自
        // 「在当前 WiFi 上真的收到了 `_airplay._tcp`」——直接往下走配对，别再回去等。
        if (endpoint.ssid.isEmpty() && !onCurrentWifi) {
            appendLog(
                ">>> [$source] 端点无 AP 信息（车机未在窗口内下发 0x4301）——蓝牙保持保活等待晚到 0x4301；" +
                    "检测到手机已连 WiFi 时会询问是否按车机热点继续",
            )
            phaseHint = "等待车机下发连接信息（0x4301）…"
            releaseAttempt(attempt)
            watchForPendingStartSession(endpoint, source)
            return
        }
        appendLog(
            ">>> [$source] " +
                if (onCurrentWifi) {
                    "车机 AirPlay 在${endpoint.ssid}上就绪（${endpoint.ipAddresses.firstOrNull()}:${endpoint.airPlayPort}）——" +
                        "网络已绑好，跳过入网直接配对"
                } else {
                    "拿到接收端热点：SSID=${endpoint.ssid}；" +
                        "密码=${if (endpoint.passphrase.isEmpty()) "(空)" else "已获取"}"
                },
        )
        // 记下这一轮的完整端点：进程被系统冻结后车机不会再补发 0x4301，
        // 解冻恢复只能靠这份快照重走交接（见 onProcessResumed）。
        // onCurrentWifi 的端点不能存：里面的 ssid 是标签，解冻后拿去入网必然失败。
        if (!onCurrentWifi) {
            lastGoodEndpoint = endpoint
            // 本轮网关证据：只取 0x4301/缓存里真的下发的 IPv4，不猜
            currentCarGateway =
                endpoint.ipAddresses.firstOrNull { EndpointHosts.isIpv4(it) && !EndpointHosts.isPlaceholder(it) }
        }
        // 认证归属：先按端点算一次（配对前就失败的轮次——没入网、端口没开——也要能计数，
        // 否则「连不上两次」这类最常见的失败根本进不了认证重做的判据）。
        // 口径与配对阶段一致（[PairingMemory.receiverKey]），那边拿到 mDNS 的 pk 后会覆盖。
        authReceiverKey =
            PairingMemory.receiverKey(endpoint.publicKey, endpoint.deviceIdentifier, endpoint.ssid)
        if (!ownsAttempt(attempt)) return
        phaseHint = "蓝牙已连上车机，解析热点地址…"
        // 标签不是 SSID：把它写进 ssidSink 会让首页「WiFi」按钮/自动重绑去连一个
        // 不存在的网络（"(" 开头的字符串不可能出现在真实 SSID 里）。
        if (!onCurrentWifi) ssidSink?.invoke(endpoint.ssid)
        // 0x4301 同样带热点密码（BMW iD9 不发 0x5703，AP 信息只走这条路）。
        // 不缓存的话首页「WiFi」按钮会判成「尚未拿到热点密码」，用户连手动加入
        // 都做不了——2026-10-29 日志里连着出现三次这条误导性提示，根因就是这里。
        if (endpoint.passphrase.isNotEmpty()) lastWifiPsk = endpoint.passphrase
        // 诊断（老车机排查必看）：地址是 IPv4 还是只有 IPv6、TXT features 是否声明配对能力。
        // 奥迪 4xxx 两种「连不上」都源于这里——旧版日志里完全没有这两项。
        val addresses = endpoint.ipAddresses
        val hasIpv4 = addresses.any { EndpointHosts.isIpv4(it) }
        // 车机画像（信号收口点）：mDNS 侧信号到达——era 判定 + wifiGen 沿用 0x1D01 的结论
        // （本处没有收/发清单，classify 会给 UNKNOWN；代际快照的 merge 负责「保留已知」，
        //  所以同一台车「先 0x1D01 后 mDNS」的到达顺序不会被误判成换代）。
        val endpointProfile =
            ReceiverProfile.classify(
                ReceiverProfile.Signals(
                    features = endpoint.advertisedFeatures,
                    srcvers = endpoint.sourceVersion,
                ),
            )
        val pairingPolicy = endpointProfile.pairingPolicy
        appendLog(
            ">>> [$source] 端点诊断：地址=${addresses.ifEmpty { listOf("(无)") }}" +
                "（${if (hasIpv4) {
                    "IPv4"
                } else if (addresses.isEmpty()) {
                    "无地址"
                } else {
                    "仅 IPv6"
                }}）" +
                " features=" + (endpoint.advertisedFeatures?.let { "0x${it.toString(16)}" } ?: "未知") +
                " HomeKit配对=" + pairingPolicy.label,
        )
        appendLog(ReceiverProfile.describe(endpointProfile))
        // 一句话分派结论：0x1D01 与 mDNS 两个信号都到齐了，这时才说得清「本轮按哪一代跑」
        appendLog(ReceiverProfile.dispatchSummary(endpointProfile))
        // 代际快照（mDNS 侧）：AirPlay 特性位翻转（例如换固件后开始/停止声明 bit38）
        // 同样算换代——必须重算并作废旧 MFi 档，否则新一轮会卡在上代参数上。
        ProtocolGeneration
            .observe(
                appContext,
                endpointProfile.identityKey,
                endpointProfile,
                srcvers = endpoint.sourceVersion,
                features = endpoint.advertisedFeatures,
            )?.let { change ->
                appendLog(ProtocolGeneration.describe(change))
                ProtocolAudit.record(
                    ProtocolAudit.Code.ERA_SWITCHED,
                    detail = "${change.from.era}/${change.from.wifiGen}" +
                        " → ${change.to.era}/${change.to.wifiGen}",
                    evidence = "mDNS features=${change.to.featuresHex ?: "未知"} srcvers=${change.to.srcvers ?: "未知"}",
                )
            }
        // 先绑网络再解析端点：mDNS 组播跟随 bindProcessToNetwork 的网络，解析放前面
        // 只会拿到旧网络的结果（此前靠 resolveEndpointHost 内部重试掩盖，白等数秒）。
        // 绑定完成后再并行做三件事：ctrl 广播针对新网络重注册、后台发现 _airplay._tcp、
        // 等车机 ctrl 邀请（车机已发现我们的权威信号）。
        val continueWithNetwork: (Boolean) -> Unit = proceed@{ bound ->
            if (!ownsAttempt(attempt)) return@proceed
            if (!bound) {
                // 复用来的凭据入网失败：大概率车机换了热点密码（固件更新 / 恢复出厂）。
                // 清掉这条记忆并回退到「等车机下发 0x4301」的原流程——不能反复拿坏凭据撞墙。
                if (reusedFrom != null) {
                    NetworkMemory.forget(context, reusedFrom.endpoint.ssid)
                    appendLog(
                        ">>> [$source] 复用上次网络信息失败（SSID=${reusedFrom.endpoint.ssid}，可能已改密码）" +
                            "——已清除该条缓存，改为等车机下发 0x4301",
                    )
                    phaseHint = "等待车机下发连接信息（0x4301）…"
                    synchronized(sessionLifecycleLock) {
                        if (!ownsAttempt(attempt)) return@proceed
                        releaseAttempt(attempt)
                    }
                    watchForPendingStartSession(originalEndpoint, source)
                    return@proceed
                }
                phaseHint = "手机不在车机热点——请到 WLAN 设置加入 ${endpoint.ssid}"
                appendLog(">>> [$source] 手机当前不在该热点——请到 设置>WLAN 加入 \"${endpoint.ssid}\" 后断开重连")
                // 这一轮到此为止（没有配对线程会接手），必须自己收尾，否则只有「本轮开始」。
                connectBudget.end(
                    cause = "手机没加入车机热点 \"${endpoint.ssid}\"",
                    keywords = "手机当前不在该热点 / 入网",
                )
                synchronized(sessionLifecycleLock) {
                    if (!ownsAttempt(attempt)) return@proceed
                    releaseAttempt(attempt)
                }
                return@proceed
            }
            // 网络绑定完成：ctrl 广播重新注册（落到车机所在网络），同时开始后台 mDNS 发现。
            // 两者都发生在等邀请期间，不额外占用时间。
            ctrlAdvertiser?.ensureForNetwork(endpoint.ssid, force = true, network = wifiConnector?.currentNetwork)
            endpointBrowser?.resetCache()
            endpointBrowser?.start()
            // 0x4301 自带完整地址+端口 = 接收端已明确告知「连这里」，无需等邀请
            // （DiPlay 测试台路径：本轮直接配对，省掉固定等待）。
            // IPv6 也算地址：奥迪 4xxx 的 0x4301 常只给 fe80::（旧判据只看 IPv4，
            // 会把这类端点当成「不完整」，白等 ctrl 邀请再退回网关兜底）。
            val endpointSelfContained =
                endpoint.airPlayPort > 0 && EndpointHosts.hasUsable(endpoint.ipAddresses)
            Bg.run("airplay-pairing") {
                authReceiverKey = null
                try {
                    if (!ownsAttempt(attempt)) {
                        appendLog("AIRPLAY: 用户已取消——中止配对")
                        releaseAttempt(attempt)
                        return@run
                    }
                    var effectiveEndpoint = resolveEndpointHost(endpoint, source)
                    // 交接流程起步期间车机补发的 0x4301（比 mDNS 合成更权威）在此并入。
                    pendingEndpointUpdate?.let { late ->
                        pendingEndpointUpdate = null
                        effectiveEndpoint = preferEndpoint(late, effectiveEndpoint)
                        appendLog(
                            "AIRPLAY: 并入交接期间晚到的 0x4301 端点 → " +
                                "${effectiveEndpoint.ipAddresses.firstOrNull()}:${effectiveEndpoint.airPlayPort}",
                        )
                    }
                    lastSessionTarget = NetworkSessionTarget(effectiveEndpoint, onCurrentWifi)
                    // 端点解析放在邀请之前：CARPLAY_CONTROL 特性位来自 mDNS，0x4301 不带
                    val receiverControlled =
                        AirPlayFeatures.supportsCarPlayControl(effectiveEndpoint.advertisedFeatures) == true
                    if (endpointSelfContained && !receiverControlled) {
                        appendLog("AIRPLAY: 0x4301 端点完整（${endpoint.ipAddresses.firstOrNull()}:${endpoint.airPlayPort}）——直接配对，不等 ctrl 邀请")
                    } else {
                        // 等 ctrl 邀请（catplay CarPlayCtrlServer：邀请=车机已发现手机且
                        // AirPlay 窗口已开，收到即刻连接）。此前是「固定睡 1.6s 赌它已到」，
                        // 快的时候白等、慢的时候不够；改为事件驱动。
                        if (
                            !awaitCtrlInvite(
                                endpoint.ssid,
                                CTRL_INVITE_WAIT_MS,
                                receiverControlled,
                                effectiveEndpoint,
                            ) && receiverControlled
                        ) {
                            // 没等到本轮新邀请就不连：保留发现与蓝牙监听，等车机邀请或回连再起一轮
                            phaseHint = "等待车机发出新的连接邀请"
                            connectBudget.end(cause = "CARPLAY_CONTROL 车机尚未发出本轮新邀请", keywords = "ctrl-int / 新邀请")
                            releaseAttempt(attempt)
                            return@run
                        }
                    }
                    if (!ownsAttempt(attempt)) {
                        appendLog("AIRPLAY: 用户已取消——中止配对")
                        releaseAttempt(attempt)
                        return@run
                    }

                    // 车机没起 AirPlay 服务时的「叫醒」：端口连续拒绝 → 重发 0x4e0e + 0x4300
                    // 并重新公告 ctrl。限 3 次、每次间隔 ≥10s。
                    // 2026-11-06 19:31 现场：凭据拿到、入网成功、0x4300 也发了，但 7000 连续
                    // 15 次 ECONNREFUSED、ctrl 邀请 0 次、0x4301 不回——整轮 39 秒除了重试日志
                    // 什么都没做，车机也就一直停在「等 IAP2 信息」里没起投影。
                    var wakeCount = 0
                    var lastWakeAt = 0L
                    val wakeCarPlayWindow: (Int) -> Unit = { refused ->
                        requireAttempt(attempt)
                        val now = android.os.SystemClock.uptimeMillis()
                        if (wakeCount < CARPLAY_WAKE_MAX_TIMES && now - lastWakeAt >= CARPLAY_WAKE_GAP_MS) {
                            lastWakeAt = now
                            wakeCount++
                            val reason = "7000 已连续拒绝 $refused 次"
                            val nudged = bluetoothServer?.nudgeCarPlayAvailability(reason) == true ||
                                bluetoothClient?.nudgeCarPlayAvailability(reason) == true
                            ctrlAdvertiser?.ensureForNetwork(
                                endpoint.ssid,
                                force = true,
                                network = wifiConnector?.currentNetwork,
                            )
                            appendLog(
                                "AIRPLAY: 7000 已连续拒绝 $refused 次（车机没起 AirPlay 服务）——" +
                                    "第 $wakeCount/$CARPLAY_WAKE_MAX_TIMES 次叫醒：" +
                                    (if (nudged) "重发 0x4e0e+0x4300 + " else "iAP2 会话已不在，只能") +
                                    "重新公告 ctrl；若仍不开，请在车机上点本机图标或重启 CarPlay",
                            )
                        }
                    }

                    fun newClient() =
                        AirPlayClient(
                            effectiveEndpoint,
                            log = { line -> appendLog(line) },
                            context = context.applicationContext,
                            onTransportClosed = { failed, reason ->
                                if (failed.cancelled) endClientSession(failed, reason)
                            },
                            endpointRefresher = { current ->
                                requireAttempt(attempt)
                                enrichEndpointFromBrowser(current, source)
                            },
                            onPortRefused = wakeCarPlayWindow,
                            retryTick = { retryNumber ->
                                requireAttempt(attempt)
                                // 配对重试期间车机仍可能没探测到 ctrl（Bonjour 漏掉首次公告）：
                                // 周期性强制重播一次，并把 mDNS 现状写进日志——否则排查时
                                // 只看得到「端口未开」的重试刷屏，无法判断是车机没邀请还是
                                // 地址不对（2026-10-19 奥迪 0.1.7 日志就缺这两条信息）。
                                ctrlAdvertiser?.ensureForNetwork(
                                    endpoint.ssid,
                                    force = true,
                                    network = wifiConnector?.currentNetwork,
                                )
                                val invites = ctrlAdvertiser?.inviteCount ?: 0
                                val found = endpointBrowser?.awaitEndpoint(0)
                                val stale = if (found == null) endpointBrowser?.lastKnownEndpoint() else null
                                appendLog(
                                    "AIRPLAY: 重试 #$retryNumber —— 已重新公告 ctrl；" +
                                        "车机邀请=$invites 次，mDNS _airplay._tcp=" +
                                        (
                                            found?.let { "${it.host?.hostAddress}:${it.port}" }
                                                // 本轮没新结果但上轮有：写出来，否则「未发现」会盖掉
                                                // 「其实有旧地址可用」这个事实（宝马 iD8 第 2 轮起）。
                                                ?: stale?.let { "本轮无新结果，沿用上轮 ${it.host?.hostAddress}:${it.port}" }
                                                ?: "未发现"
                                        ),
                                )
                            },
                        ).also { created ->
                            // 欠载反馈（队列治理，默认关）：惰性转发给当前媒体流发送端。
                            // 它可能在回调注入时还没建好、或已重建多次，所以不能持有旧实例；
                            // 同时用连接代次校验，避免上一轮会话的迟到的 feedback 加深新流队列。
                            // 开关关闭时不挂回调：trackFeedbackClock 直接跳过，连时钟表都不写。
                            if (AudioQueueOption.enabled) {
                                created.onAudioUnderflow = {
                                    // 只认当前 client：重连重建后旧 client 的迟到 feedback
                                    // 不能加深新流的队列。audioSender 惰性读取，天然拿到最新实例。
                                    if (currentClient === created) audioSender?.noteUnderflow()
                                }
                            }
                            // 车机媒体键（iAP2 0x6802 通路）：方向盘/面板的上一曲、下一曲。
                            // 放在这里而不是调用点，保证重连重建 client 时也挂得上。
                            created.onMediaKey = { keyCode ->
                                if (keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) {
                                    // 少数车机确实把 Voice Command 放在 HID 0x6802 的
                                    // Consumer 0xCF 上；留作兜底，和 requestSiri 共用一个状态机。
                                    voiceKey.onHidDown("iAP2 0x6802 0xCF")
                                } else {
                                    dispatchMediaKey(keyCode)
                                    appendLog("EVENT: 车机媒体键（iAP2 0x6802）→ keyCode=$keyCode 已注入")
                                }
                            }
                            // 0x6802 是状态式报告：松手时给空集合，语音键长按靠这个补 VR_STOP。
                            created.onHidKeysReleased = { usages ->
                                if (usages.any { ConsumerKeys.keyCodeFor(it) == KeyEvent.KEYCODE_VOICE_ASSIST }) {
                                    voiceKey.onHidUp("iAP2 0x6802 0xCF")
                                }
                            }
                            // 车机定位（0xFFFB）→ CarLife 0x18010。只在开关打开且
                            // 车机真的给了经纬度时才发（见 onCarLocation）。
                            created.onLocationSamples = { sentences -> onCarLocation(sentences) }
                            // 新一轮会话：清掉上一轮的定位，别把停车前的位置当成本次定位；
                            // 语音键的按下状态也别跨会话带过来。
                            carNmea.reset()
                            carGpsNoFixFrames = 0
                            voiceKey.reset()
                            // 0x5001 NowPlayingUpdate 的数据源：优先系统媒体会话，兜底 CarLife
                            // 0x10035。读不到（null）时虚拟链路自动退化为空态。
                            created.nowPlayingSource = { buildNowPlaying() }
                            val navigation = NavigationNowPlaying(::buildNowPlaying, ::ensureNavigationArtwork)
                            created.nowPlayingOverride = { navigation.displayOverride(nowPlayingGuideForCard()) }
                            // 封面字节：iAP2 文件传输（session 12）按 0x5001 里声明的 id 来取图。
                            // 分别按编号查当前箭头和音乐封面，拿不到的旧编号直接丢弃。
                            created.artworkSource = { id ->
                                navigationArtwork?.takeIf { it.id == id }?.bytes
                                    ?: musicArtwork.bytesFor(id)
                            }
                            // 车机取消在途封面：箭头和音乐分别处理，只为仍有额度的当前图片分配新编号。
                            created.onArtworkCancelled = { id -> onArtworkCancelled(created, id) }
                            // 0x4155 CallStateUpdate 的数据源：车机订阅通话状态时按真实值应答，
                            // 否则它认定这台手机永远不打电话，通话时不切音频通路。
                            created.callStateSource = { callStateOf() }
                            created.onCarAudioTransfer = { transfer ->
                                handleCarAudioTransfer(created, transfer)
                            }
                        }
                    var client =
                        synchronized(sessionLifecycleLock) {
                            requireAttempt(attempt)
                            retireSessionResources()
                            // 会话静默降噪（2026-10-10）：从交接点起暂停其它接收端的出站连接探测
                            // （典型：连着 DiPlay 测试台时不再噪音式探测 Audi）。会话结束/断开时解除。
                            BtSessionGate.sessionActive = true
                            // 第一阶段：保持 BT 在位直接配对 + SETUP（协议上正确的形态）
                            phaseHint = "AirPlay 配对中…"
                            connectBudget.enter(ConnectStage.PAIRING)
                            newClient().also { currentClient = it }
                        }
                    // 本机应用态上报（Speech/PhoneCall）：收发都在后台线程，这里只是起收敛线程。
                    // 初始归属那一轮（assertModes）会把当前状态一并带上，不会再单独发一遍。
                    appStateReporter.start()
                    appendLog("APPSTATE: ${appStateReporter.describe()}")
                    drainPendingEndpoint(client)
                    // 候选地址全打出来：0x4301 与 mDNS 给的可能既不同族也不同值，
                    // 两者都只是候选，**身份判定靠 pair-verify 的 pk 签名**。连错屏/连不上时
                    // 这一行就是唯一能看出「按什么顺序试了哪些地址」的证据。
                    appendLog(
                        "AIRPLAY: 连接候选 ${EndpointHosts.describeCandidates(client.currentEndpoint.ipAddresses)}" +
                            "（身份判定只看 pk，与地址无关）",
                    )
                    // pre-HomeKit 老车机（CarPlay 210.81 时代，奥迪 4xxx 固件）在
                    // `_airplay._tcp` 里**不声明** HK_PAIRING_AND_ENCRYPT：它们只接受
                    // 明文 SETUP（et=NONE）+ AES-CTR 屏幕流，走 pair-setup 必然失败。
                    // catplay 的接收端分类 1 即此形态；旧实现会在这里空转 120s 配对窗口，
                    // 用户看到的就是「连不上」。
                    //
                    // **判据只认画像**（[ReceiverProfile.PairingPolicy]）：端点可能在配对前
                    // 被 0x4301 热更新过，所以按当前端点重新分类一次；不要再这里直接读 bit38，
                    // 否则「画像说老车机、这里说新」的下一处分叉迟早出现（SPEC §3.3）。
                    val pairingPolicy =
                        ReceiverProfile
                            .classify(
                                ReceiverProfile.Signals(
                                    features = client.currentEndpoint.advertisedFeatures,
                                    srcvers = client.currentEndpoint.sourceVersion,
                                ),
                            ).pairingPolicy
                    val txtNoPairing = pairingPolicy == ReceiverProfile.PairingPolicy.PLAINTEXT_ONLY
                    // 短期记忆：上次被车机确定性拒绝配对（Error=2 这类），本轮直接跳过
                    // pair-setup——它会一直回同一个码，120s 窗口纯属白等（日志 221747）。
                    // 记忆只影响「要不要再试一次重复动作」，不影响明文会话，也不影响
                    // 明文 SETUP 失败后的补配对（见下方 retryWithPairing）。
                    val pairingReceiverKey =
                        PairingMemory.receiverKey(
                            client.currentEndpoint.publicKey,
                            client.currentEndpoint.deviceIdentifier,
                            endpoint.ssid,
                        )
                    authReceiverKey = pairingReceiverKey
                    freshAuthPolicy.onAttempt(pairingReceiverKey)
                    // 连续两轮没建立起会话 → 本轮认证重做：先清掉「上次被车机确定性拒绝」
                    // 的记忆，再强制走完整 pair-setup。复用网络只代表 L2 通了，不代表车机
                    // 还是上次那个状态（它可能已删掉本机配对记录 / 自己的状态机复位过）。
                    val redoAuth = freshAuthPolicy.consumeRedo(pairingReceiverKey)
                    if (redoAuth) {
                        PairingMemory.clear(context)
                        PairingMemory.clearPaired(context, pairingReceiverKey)
                        appendLog(
                            "AUTH: 同一车机连续 ${FreshAuthPolicy.DEFAULT_FAILURE_THRESHOLD} 轮未建立会话" +
                                "——本轮强制重做认证（清掉配对记忆与已配对标记，不再跳过 pair-setup）",
                        )
                    }
                    val pairingGate =
                        if (redoAuth) {
                            PairingGate.NORMAL
                        } else {
                            PairingMemory.decide(
                                PairingMemory.read(context),
                                pairingReceiverKey,
                                System.currentTimeMillis(),
                            )
                        }
                    val noPairing = txtNoPairing || pairingGate == PairingGate.SKIP_SETUP
                    val preferVerifyFirst = !noPairing && !redoAuth && PairingMemory.isPaired(context, pairingReceiverKey)
                    appendLog(
                        "PROTO 配对策略=$pairingPolicy" +
                            (when {
                                noPairing -> "（本轮跳过 pair-setup）"
                                preferVerifyFirst -> "（已配对，优先直通 pair-verify）"
                                else -> "（本轮先配对）"
                            }) +
                            "；依据：端点 features=" +
                            (client.currentEndpoint.advertisedFeatures?.let { "0x${it.toString(16)}" } ?: "未知"),
                    )
                    var keys: PairVerifyClient.ControlKeys? =
                        if (noPairing) {
                            if (pairingGate == PairingGate.SKIP_SETUP) {
                                client.skipPairing(
                                    "上次连接被车机确定性拒绝配对（15 分钟内不重复尝试；" +
                                        "配对成功或过期后自动恢复）",
                                )
                            } else {
                                client.skipPairing("TXT features 未声明 HK_PAIRING_AND_ENCRYPT")
                            }
                            client.reconnect()
                            null
                        } else {
                            client.runPairing(
                                preferVerifyFirst = preferVerifyFirst,
                                onFastVerifyRejected = { PairingMemory.clearPaired(context, pairingReceiverKey) },
                            )
                        }
                    requireAttempt(attempt)
                    // 审计：画像说「该配对」，接收端却根本没有 /pair-setup（404/不可用）。
                    // 这是 SPEC §3.3 特征位与实测不符的硬证据（多见于自称新代的老固件），
                    // 记下来才能解释「为什么每轮都白等配对窗口」。
                    if (client.pairingUnsupported && !txtNoPairing) {
                        ProtocolAudit.record(
                            ProtocolAudit.Code.PAIRING_POLICY_MISMATCH,
                            detail = "画像判 $pairingPolicy（应配对），接收端不提供 /pair-setup",
                            evidence = "features=" +
                                (client.currentEndpoint.advertisedFeatures?.let { "0x${it.toString(16)}" } ?: "未知"),
                        )
                    }
                    if (!ownsAttempt(attempt) || client.cancelled) {
                        client.cancelled = true
                        client.close()
                        releaseAttempt(attempt)
                        return@run
                    }
                    // 配对失败后的兜底路径（纯函数决策，真机抓包场景由 PairingFallbackTest 钉死）
                    val fallbackAfterFirstRound =
                        pairingFallback(
                            keysEstablished = keys != null,
                            noPairing = noPairing,
                            pairSetupRejected = client.pairSetupRejected,
                            pairingForbidden = client.pairingForbidden,
                            attemptedPairing = client.attemptedPairing,
                            pairingUnsupported = client.pairingUnsupported,
                            pairingTerminal = client.pairingTerminal,
                        )
                    if (fallbackAfterFirstRound.useBtRetireHack &&
                        !client.pairingIntegrityFailed &&
                        !client.cancelled &&
                        ownsAttempt(attempt)
                    ) {
                        // 第二阶段（仅测试台 DiPlay）：复现「BT 控制已结束」状态再试一次。
                        // 真车（Audi）绝不能断 BT——真无线 CarPlay 的 BT 控制通道全程保活，
                        // 断开会让车机拆掉整轮 AirPlay 窗口（实车实测）。
                        // pairingForbidden（任意段 403，含 verify/认证段——2026-10-21 真机
                        // sysdiagnose 定谳：首连被 403 是车机固有状态，它 18~20s 后自动
                        // 重邀、第二次即成）时同样禁用：断 BT 会让车机整栈重建、恰好错过
                        // 即将到来的重邀窗口。
                        // 门槛：仅当本轮真的连上过接收端 RTSP（attemptedPairing）才用此 hack；
                        // 端点未解析（无 IP）/端口未开时绝不值得断 BT（2026-10-11 踩过：
                        // mDNS 失败也触发 detach，白白拆掉车机窗口）。
                        synchronized(sessionLifecycleLock) {
                            requireAttempt(attempt)
                            client.cancelled = true
                            client.close()
                            detachActiveBtSessions()
                            client = newClient()
                            currentClient = client
                        }
                        drainPendingEndpoint(client)
                        keys = client.runPairing()
                        if (!ownsAttempt(attempt) || client.cancelled) {
                            client.cancelled = true
                            client.close()
                            releaseAttempt(attempt)
                            return@run
                        }
                    }
                    // keys == null 时仍有合法路径：**catplay 的 et=NONE 明文会话**。
                    //  - 接收端明确不支持配对（pre-HomeKit / TXT 无 HK_PAIRING_AND_ENCRYPT）；
                    //  - 配对彻底失败但 RTSP 确实连上过（有些车只认明文会话，
                    //    pair-setup/pair-verify 全拒——catplay 正是「先试明文、失败才配对」，
                    //    我们反过来：优先配对（保住 DiPlay/已知车机），失败后降级明文兜底）。
                    //  - **403 证据（pairingForbidden）除外**（真机抓包 2026-10-21 定谳，决策
                    //    见 pairingFallback）：车机在等自身就绪、~20s 后重邀即成——明文必被
                    //    拒且消耗重邀窗口，不降级。
                    // hack 段可能已重跑拿到 keys：决策以重跑后的状态为准。
                    val plainSession =
                        !client.pairingIntegrityFailed &&
                            !client.cancelled &&
                            ownsAttempt(attempt) &&
                            pairingFallback(
                                keysEstablished = keys != null,
                                noPairing = noPairing,
                                pairSetupRejected = client.pairSetupRejected,
                                pairingForbidden = client.pairingForbidden,
                                attemptedPairing = client.attemptedPairing,
                                pairingUnsupported = client.pairingUnsupported,
                                pairingTerminal = client.pairingTerminal,
                            ).usePlainSession
                    if (plainSession) {
                        phaseHint = "建立明文会话…"
                        appendLog(
                            "AIRPLAY: 配对不可用（${if (client.pairingUnsupported) "接收端不支持" else "配对失败"}）" +
                                "——改用 et=NONE 明文会话 + AES-CTR 屏幕流（catplay 接收端分类 1/2）",
                        )
                        if (client.pairingTerminal) {
                            // 把「画面能用、但为什么没声音」写在连接当场，而不是等用户来问。
                            // 旧日志对这类会话的说法是「加密 SETUP 被拒（403）」/「弹窗里没勾声音」，
                            // 两条都是假线索（1.1.2 起 `audioEnabledForSession` 默认就是 true）。
                            appendLog(
                                "AIRPLAY: ⚠ 本会话无共享密钥（车机拒绝配对）：画面正常，**音频与触摸不可用**。" +
                                    "要恢复声音需在车机侧删掉本机的配对记录后重连",
                            )
                        }
                        // 配对循环结束时 socket 已关/状态机不可用：SETUP 前必须重连一次。
                        // 失败不直接判死：车机 AirPlay 端口可能还没开，下面会按窗口重试。
                        if (!client.reconnect()) {
                            appendLog("AIRPLAY: 明文会话首次重连未成功——继续按窗口重试 SETUP")
                        }
                        requireAttempt(attempt)
                    }
                    // keys 是 lambda 内的可变捕获变量：Kotlin 无法智能转换，先固化成不可变值。
                    val pairedKeys = keys
                    // 把配对结果落成「短期记忆」：确定性拒绝则记住（下轮省掉 120s 白等），
                    // 成功则立刻清除（车机侧删过配对记录后能自己恢复，不用等 TTL）。
                    client.pairingTrouble?.let { trouble ->
                        if (trouble.deterministic) {
                            PairingMemory.record(context, pairingReceiverKey, trouble.stage, trouble.rawCode)
                            uiHintSink?.invoke("配对失败：${trouble.advice}")
                            appendLog(
                                "AIRPLAY: 车机确定性拒绝配对（${trouble.text}）——已记录，15 分钟内不再重复尝试。" +
                                    "建议：${trouble.advice}",
                            )
                        }
                    }
                    if (pairedKeys != null) {
                        PairingMemory.clear(context)
                        PairingMemory.markPaired(context, pairingReceiverKey)
                    }
                    if (pairedKeys != null || plainSession) {
                        phaseHint = if (pairedKeys != null) "配对完成，建立 CarPlay 会话…" else "建立明文会话…"
                        if (pairedKeys != null) {
                            appendLog(
                                "AIRPLAY: ✓ 配对完成 writeKey=" +
                                    pairedKeys.phoneWriteKey.joinToString("") { "%02x".format(it) }.take(16) + "… " +
                                    "readKey=" + pairedKeys.phoneReadKey.joinToString("") { "%02x".format(it) }.take(16) + "…",
                            )
                            client.runAuthSetup()
                            requireAttempt(attempt)
                        }
                        // 已配对 → 共享密钥；明文会话 → null（流加密降级为 AES-CTR 零密钥）
                        var sessionKey = pairedKeys?.sharedSecret
                        connectBudget.enter(ConnectStage.SETUP)
                        var setup = runInitialSetup(client, plainSession, noPairing)
                        requireAttempt(attempt)
                        if (setup == null && plainSession && noPairing) {
                            // catplay 的「加密升级」路径：只有在**我们主动跳过配对**（TXT 未声明
                            // HK_PAIRING_AND_ENCRYPT）且明文 SETUP 仍失败时才补做。
                            // 反过来（配对先试过且失败）再试一次没有意义，只会多等 30s。
                            val upgraded = client.retryWithPairing(PAIRING_UPGRADE_WINDOW_MS)
                            requireAttempt(attempt)
                            if (upgraded != null) {
                                // 补配对真的成了：说明「上次确定性拒绝」的记录已经过时，
                                // 立刻清掉，下一轮不必再走明文。
                                PairingMemory.clear(context)
                                PairingMemory.markPaired(context, pairingReceiverKey)
                                client.runAuthSetup()
                                requireAttempt(attempt)
                                sessionKey = upgraded.sharedSecret
                                setup = client.runSetup()
                                requireAttempt(attempt)
                            }
                        }
                        if (setup == null && pairedKeys != null && client.lastSetupStatusLine?.contains("403") == true) {
                            // 反向兜底（2026-10-24 WinPlay 实测）：接收端能完成
                            // pair-setup/pair-verify，却对带 et 的 SETUP 回 **403**——
                            // 典型是只支持 AirPlay 1 明文会话的自制/PC 端接收端。
                            // 只有真实 403 才降级明文；500 时降级 et=NONE 同样会被拒，只会白拆控制连接。
                            client.retryWithoutEncryption("配对已完成但 SETUP 返回 ${client.lastSetupStatusLine}")
                            if (client.reconnect(5_000)) {
                                sessionKey = null
                                setup = client.runSetup()
                                requireAttempt(attempt)
                                if (setup != null) {
                                    appendLog("AIRPLAY: ✓ 明文会话建立成功——接收端不接受加密会话")
                                }
                            } else {
                                appendLog("AIRPLAY: 明文降级重连失败——接收端可能已关闭该连接")
                            }
                        }
                        // SETUP 500 / 503（车机上一轮 AirTunes 会话未清干净或 HMI 切换中）：换全新
                        // AirPlayClient 重新 pair-verify → /auth-setup → SETUP（close()+reconnect 会把
                        // cipher 清成明文，所以必须换新 client 重跑配对），退避 4/6/8s 最多 3 次。
                        if (setup == null && pairedKeys != null) {
                            val setupRetryDelays = longArrayOf(4_000L, 6_000L, 8_000L)
                            for ((idx, delayMs) in setupRetryDelays.withIndex()) {
                                if (connectCancelled || !ownsAttempt(attempt) || !sessionWanted) break
                                appendLog(
                                    "AIRPLAY: 初始 SETUP 未通过（${client.lastSetupStatusLine ?: "无响应"}）——" +
                                        "${delayMs / 1_000}s 后换全新加密连接重试（第 ${idx + 1}/${setupRetryDelays.size} 次）",
                                )
                                try {
                                    Thread.sleep(delayMs)
                                } catch (_: InterruptedException) {
                                    break
                                }
                                requireAttempt(attempt)
                                if (connectCancelled || !ownsAttempt(attempt) || !sessionWanted) break
                                val oldClient = client
                                val freshClient = newClient()
                                synchronized(sessionLifecycleLock) {
                                    requireAttempt(attempt)
                                    oldClient.cancelled = true
                                    client = freshClient
                                    currentClient = freshClient
                                }
                                oldClient.close()
                                val freshKeys =
                                    client.runPairing(
                                        windowMillis = 30_000L,
                                        preferVerifyFirst = true,
                                        onFastVerifyRejected = { PairingMemory.clearPaired(context, pairingReceiverKey) },
                                    )
                                requireAttempt(attempt)
                                if (freshKeys == null) continue
                                client.runAuthSetup()
                                requireAttempt(attempt)
                                val retriedSetup = client.runSetup()
                                requireAttempt(attempt)
                                if (retriedSetup != null) {
                                    sessionKey = freshKeys.sharedSecret
                                    setup = retriedSetup
                                    appendLog("AIRPLAY: ✓ 全新加密连接 SETUP 在第 ${idx + 1} 次重试成功")
                                    break
                                }
                            }
                        }
                        if (setup != null) {
                            connectBudget.enter(ConnectStage.FIRST_FRAME)
                            // 记录会话凭据：投影授权晚于连接时用于动态补启音频。
                            // 用 client.currentEndpoint 而非 effectiveEndpoint：配对期间
                            // mDNS 刷新过端点时，真正连上的是 client 里的地址（2026-10-18：
                            // 0x4301 的定长 IP 字段带 NUL，mDNS 给的是干净地址，取旧值
                            // 会让视频端口/keepAlive 用脏地址 → 一律解析失败）。
                            val activeSetup = setup
                            // 交接延迟测试的帧数基准：在注册回调前取，避免 RECORD 200 早已到达时
                            // 回调原子补发、而 videoSessionFrameBase 尚未赋值的时序竞态。
                            val handoffFrameBase = CarLifeHijack.framesDelivered
                            client.onFirstRecordAccepted {
                                // RECORD 200 OK 后按 Table 23-26 通知接收端交接蓝牙控制通道到 Wi-Fi，
                                // 同时以被动优先窗口等待主动发起 Wi-Fi iAP2 的车机（超时再补发 DETECT，不与车机抢跑）。
                                if (activeSetup.bluetoothIds.isNotEmpty() && !client.cancelled) {
                                    Bg.run("wifi-iap-handoff") {
                                        if (!ownsAttempt(attempt) || currentClient !== client || client.cancelled) {
                                            return@run
                                        }
                                        val delivered =
                                            (CarLifeHijack.framesDelivered - handoffFrameBase).coerceAtLeast(0L)
                                        val waitMs = BtHandoffDelayPolicy.delayMs(BtHandoffDelayOption.enabled, delivered)
                                        if (waitMs > 0) {
                                            val deadline = android.os.SystemClock.uptimeMillis() + waitMs
                                            appendLog(
                                                "BT-HANDOFF: 延迟关闭蓝牙测试——本会话 CarLife 已送达 $delivered 帧" +
                                                    "（≤ ${BtHandoffDelayPolicy.FRAME_FAST_PATH}），" +
                                                    "等 ${waitMs}ms 或送达 > ${BtHandoffDelayPolicy.FRAME_FAST_PATH} 帧后按原版交接",
                                            )
                                            while (true) {
                                                if (!ownsAttempt(attempt) || currentClient !== client || client.cancelled) {
                                                    return@run
                                                }
                                                val nowDelivered =
                                                    (CarLifeHijack.framesDelivered - handoffFrameBase).coerceAtLeast(0L)
                                                if (nowDelivered > BtHandoffDelayPolicy.FRAME_FAST_PATH) {
                                                    appendLog(
                                                        "BT-HANDOFF: CarLife 已送达 $nowDelivered 帧" +
                                                            "（> ${BtHandoffDelayPolicy.FRAME_FAST_PATH}）——提前按原版交接",
                                                    )
                                                    break
                                                }
                                                if (android.os.SystemClock.uptimeMillis() >= deadline) break
                                                sleepQuietly(100)
                                            }
                                        }
                                        if (!ownsAttempt(attempt) || currentClient !== client || client.cancelled) {
                                            return@run
                                        }
                                        if (client.postDisableBluetooth(activeSetup.bluetoothIds)) {
                                            synchronized(sessionLifecycleLock) {
                                                if (ownsAttempt(attempt) && currentClient === client && !client.cancelled) {
                                                    BtSessionGate.markBluetoothHandedOff()
                                                }
                                            }
                                        }
                                    }
                                }
                                if (ownsAttempt(attempt) && currentClient === client && !client.cancelled) {
                                    client.scheduleMib3VirtualLink()
                                }
                            }
                            synchronized(sessionLifecycleLock) {
                                requireAttempt(attempt)
                                currentSharedSecret = sessionKey
                                currentAudioHost =
                                    client.activeHost
                                        ?: EndpointHosts.candidates(client.currentEndpoint.ipAddresses).firstOrNull()
                            }
                            val pendingScreenRequestFromCarUi = AtomicBoolean(false)
                            val steeringPads = setup.hidDescriptors.filterValues { SteeringTouchPad.supports(it) }
                                .mapValues { SteeringTouchPad() }
                            val steeringPhones = setup.hidDescriptors.filterValues { SteeringPhoneButtons.supports(it) }
                                .mapValues { SteeringPhoneButtons() }
                            val heldBackKeys = mutableSetOf<String>()
                            // 事件通道独立重连成功后重武装 HID 输入模式（车机可能已复位输入模式）。
                            client.onEventChannelReconnected = {
                                hidDeclaredUuids.forEach { uuid ->
                                    runCatching { client.sendHidSetInputMode(uuid, 0) }
                                }
                                appendLog("EVENT: 事件通道已重连——重发 hidSetInputMode（${hidDeclaredUuids.size} 个设备）")
                            }
                            val eventChannelOk =
                                client.connectEventChannel(sessionKey, setup) { command ->
                                    if (!ownsAttempt(attempt) || currentClient !== client) return@connectEventChannel
                                // 车机侧「有反应」计数：屏幕接管门（startScreenHandoverGate）用它
                                // 区分「车机压根没把这条流当屏流」与「只是画面还没上屏」。
                                command["type"]?.toString()?.let { type ->
                                    carEventCount++
                                    carEventTypes.add(type)
                                    lastCarEventAtUptime = android.os.SystemClock.uptimeMillis()
                                }
                                // 仪表 type111 协商证据（2026-12-22 借鉴 hypercar）：车机在副屏发
                                // showUI/stopUI 就证明它认了这块屏并切到（或离开）地图页。
                                // 只记日志、不改推流——我们是原样镜像，何时显示由车机 HMI 决定。
                                if (!DisplayPrefs.CLUSTER_VIDEO_DISABLED) {
                                    ClusterDisplayNegotiation.parseSelection(command)?.let { selection ->
                                        val key = "${selection.command}|${selection.displayUuid}|${selection.mapOptions}"
                                        if (clusterSelectionLog.add(key)) {
                                            appendLog(
                                                "VIDEO[仪表]: 车机 ${selection.command}" +
                                                    " uuid=${selection.displayUuid ?: "-"}" +
                                                    " 内容=${selection.mapPath ?: "非地图页"}" +
                                                    (selection.mapOptions?.let { " 地图选项=0x${it.toString(16)}" } ?: ""),
                                            )
                                        }
                                    }
                                }
                                when (command["type"]) {
                                    "hidSendReport" -> {
                                        val uuid = command["uuid"]?.toString()
                                        val report = command["hidReport"] as? ByteArray
                                        // 哪台设备真的在说话：uuid 计数 + 每台首次一行画像。
                                        // 方向盘媒体键与触摸可能是两个不同 uuid，车机只在
                                        // 「它声明的那个设备」上发报——这台车没有媒体键设备
                                        // 时，这里永远不会出现第二个 uuid（MGU-81 就是 0 条）。
                                        val uuidKey = uuid ?: "?"
                                        hidReportCounts.merge(uuidKey, 1, Int::plus)
                                        if (hidReportFirstLogged.add(uuidKey)) {
                                            val profile =
                                                setup.hidDescriptors[uuidKey]?.let {
                                                    HidDescriptorSummary.describe(it).text()
                                                } ?: "车机没给描述符"
                                            appendLog(
                                                "EVENT: HID 报告首次来自 uuid=$uuidKey → $profile" +
                                                    "（报告 ${report?.size ?: 0}B）",
                                            )
                                        }
                                        val steeringPad = steeringPads[uuidKey]
                                        val steeringPhone = steeringPhones[uuidKey]
                                        if (report != null && steeringPad != null) {
                                            steeringPad.onReport(report)?.let { direction ->
                                                appendLog("EVENT: 方向盘触控板 uuid=$uuidKey → ${direction.name}")
                                                KnobRouter.onSwipe(direction)
                                            }
                                            return@connectEventChannel
                                        }
                                        if (report != null && steeringPhone != null) {
                                            steeringPhone.onReport(report)?.let { action ->
                                                appendLog("EVENT: 车机电话键 uuid=$uuidKey → ${action.name}")
                                                appContext?.let { app ->
                                                    app.mainExecutor.execute {
                                                        if (ownsAttempt(attempt) && currentClient === client) {
                                                            SteeringPhoneButtons.dispatch(app, action, ::appendLog)
                                                        }
                                                    }
                                                }
                                            }
                                            return@connectEventChannel
                                        }
                                        // 车机媒体键（Consumer Control）走 hidSendReport 通路，
                                        // 判定**以设备描述符为准**（不按 uuid、不按车机型号写死）：
                                        // 描述符声明了 Consumer 页(0x0C)的设备才当媒体键，报告字节是
                                        // Usage 数组下标（HID Array 语义）。触摸/旋钮/电话设备的描述符
                                        // 分别是 Digitizer/GenericDesktop/Telephony 页，一律不走这里——
                                        // DiPlay 的 knob(4B) 与 telephony(1B) 报告长度与媒体键重叠，
                                        // 只靠长度会误判（如 telephony usage 0xB3 会误发「快进」）。
                                        val descriptor = uuid?.let { setup.hidDescriptors[it] }
                                        val keyMap =
                                            descriptor?.let(ConsumerKeys::parseDescriptor)
                                        // 旋钮（iDrive 旋钮/滚轮）：描述符声明 Generic Desktop/Wheel。
                                        // 触摸(Digitizer)/媒体键(Consumer)/电话(Telephony) 描述符都没有
                                        // Wheel，所以这个判据不会误伤——与 ConsumerKeys 一样按描述符
                                        // 判定，不按型号或 uuid 写死（见 KnobReports 的 KDoc）。
                                        val knobLayout = descriptor?.let(KnobReports::parseLayout)
                                        val consumerUsages =
                                            if (keyMap != null && report != null) keyMap.usagesFor(report) else emptyList()
                                        val backPressed = knobLayout == null && ConsumerKeys.AC_BACK in consumerUsages
                                        if (backPressed) {
                                            if (heldBackKeys.add(uuidKey)) {
                                                appendLog("EVENT: 车机返回键 uuid=$uuidKey → CarLife")
                                                dispatchKnobHardKey(CarLifeProtocol.HardKey.KNOB_BACK)
                                            }
                                        } else {
                                            heldBackKeys.remove(uuidKey)
                                        }
                                        val rawValue =
                                            report
                                                ?.takeIf { it.isNotEmpty() }
                                                ?.let { it[0].toInt() and 0xFF }
                                        val consumerUsage =
                                            when {
                                                // 有描述符：只有 Consumer 设备才解析（非 Consumer → null）。
                                                // **必须用 usagesFor 而不是 usageFor**：报告语义有两套，
                                                //  - Array（`81 00`）：字节值是 usages 下标，usageFor 才对；
                                                //  - Variable/位图（`81 02`）：每个 usage 占 1 bit，整个字节是
                                                //    位图，直接当 usage ID 会得到 1/2/4 这种「未知键」。
                                                // 宝马 G38 NBT Evo 的 ButtonInput 正是位图：
                                                // `09 b5 09 b6 09 b0 … 81 02` → 按下一首报 0x01、
                                                // 上一首报 0x02、播放报 0x04。1.2.52 之前这三个值全被
                                                // 判成「未知(0x01)」丢掉，表现就是方向盘切歌完全没反应。
                                                descriptor != null -> consumerUsages.firstOrNull { !backPressed || it != ConsumerKeys.AC_BACK }
                                                // 描述符缺失（未知车机）：保守回退——仅 1 字节报告，
                                                // 值当 Usage ID 直读
                                                report != null && report.size == 1 -> rawValue?.takeIf { it != 0 }
                                                else -> null
                                            }
                                        // 触摸格式按设备描述符判定（Digitizer 页 + 单指/多槽），
                                        // 描述符不可用时按报文长度回退——不依赖车机型号或 uuid
                                        val touchFormat =
                                            descriptor?.let(TouchReports::formatFromDescriptor)
                                        val contacts =
                                            if (consumerUsage == null && report != null) {
                                                TouchReports.parse(report, touchFormat)
                                            } else {
                                                null
                                            }
                                        if (knobLayout != null && report != null) {
                                            // 旋钮：转动 → 竖向滑动，按下 → 点一下。
                                            // CarLife+ 没有焦点引擎，只能把旋钮翻译成触摸
                                            // （为什么不是硬键，见 KnobRouter 的 KDoc）。
                                            val knob = KnobReports.parse(report, knobLayout)
                                            // 返回键单独按下时 steps=0/pressed=false——旧条件会把它整条
                                            // 吞掉，日志里看不到「返回=true」，排查时误以为用户没按。补上。
                                            if (knob.steps != 0 || knob.pressed == true ||
                                                knob.backPressed == true
                                            ) {
                                                appendLog(
                                                    "EVENT: 旋钮 uuid=$uuid steps=${knob.steps}" +
                                                        " 按下=${knob.pressed} 返回=${knob.backPressed}",
                                                )
                                            }
                                            // knobby: 实验开关打开时改走 CarLife 原生硬键
                                            // （0x68008 的 6/7/20），关闭时逐字节回到触摸翻译。
                                            val useHardKey =
                                                KnobHardKeyOption.enabled && SourceRouter.isActive
                                            if (useHardKey) {
                                                if (knob.steps != 0) {
                                                    // 2026-11-28 实车：这台车 Wheel 的 steps>0（顺时针）在
                                                    // CarLife+ 里是「上一项」，与直觉相反。用开关决定方向：
                                                    // invert=true（默认，修正后）顺时针=下一项 0x06；
                                                    // invert=false 保留原始映射。只作用于硬键分支，
                                                    // 触摸翻译（KnobRouter）方向已验证可用，不受影响。
                                                    val clockwiseNext = KnobHardKeyOption.invertWheelDirection
                                                    val key =
                                                        if (knob.steps > 0) {
                                                            if (clockwiseNext) {
                                                                CarLifeProtocol.HardKey.KNOB_CLOCKWISE
                                                            } else {
                                                                CarLifeProtocol.HardKey.KNOB_ANTI_CLOCKWISE
                                                            }
                                                        } else {
                                                            if (clockwiseNext) {
                                                                CarLifeProtocol.HardKey.KNOB_ANTI_CLOCKWISE
                                                            } else {
                                                                CarLifeProtocol.HardKey.KNOB_CLOCKWISE
                                                            }
                                                        }
                                                    val repeat = kotlin.math.abs(knob.steps).coerceAtMost(16)
                                                    repeat(repeat) { dispatchKnobHardKey(key) }
                                                    appendLog(
                                                        "EVENT: 旋钮 steps=${knob.steps} → 硬键 0x%02X ×$repeat"
                                                            .format(key),
                                                    )
                                                }
                                                // 按钮位是电平，只在 false→true 边沿发一次，避免按住连发。
                                                val pressedNow = knob.pressed == true
                                                if (pressedNow && !lastKnobPressed) {
                                                    dispatchKnobHardKey(CarLifeProtocol.HardKey.KNOB_OK)
                                                }
                                                lastKnobPressed = pressedNow
                                                // Consumer 页 0x0224（AC Back）返回键：解析得出但此前只打日志，
                                                // 现在按边沿发 CarLife KEYCODE_BACK(0x0E)。
                                                val backNow = knob.backPressed == true
                                                if (backNow && !lastKnobBackPressed) {
                                                    dispatchKnobHardKey(CarLifeProtocol.HardKey.KNOB_BACK)
                                                }
                                                lastKnobBackPressed = backNow
                                            } else {
                                                if (knob.steps != 0) KnobRouter.onSteps(knob.steps)
                                                if (knob.pressed == true) KnobRouter.onPress()
                                            }
                                        } else if (consumerUsage != null) {
                                            val keyCode = ConsumerKeys.keyCodeFor(consumerUsage)
                                            lastConsumerUsage = consumerUsage
                                            if (keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) {
                                                // 1.2.21 漏了这条通路：事件通道 hidSendReport
                                                // 直接调 dispatchMediaKey，语音键会被当成系统键
                                                // 注入而不是转给 CarLife。和 requestSiri 统一收口。
                                                voiceKey.onHidDown("hidSendReport 0xCF")
                                            } else if (keyCode != 0) {
                                                dispatchMediaKey(keyCode)
                                                    appendLog(
                                                    "EVENT: 车机媒体键 ${ConsumerKeys.nameOf(consumerUsage)}" +
                                                        "（uuid=$uuid usage=0x%02x → keyCode=$keyCode）"
                                                            .format(consumerUsage),
                                                )
                                            } else {
                                                appendLog(
                                                    "EVENT: 车机媒体键 ${ConsumerKeys.nameOf(consumerUsage)}" +
                                                        "（uuid=$uuid usage=0x%02x）无对应 Android 键，忽略"
                                                            .format(consumerUsage),
                                                    )
                                                }
                                        } else if (keyMap != null && report != null) {
                                            // Consumer 设备的「无按键」/释放报文（值为 0 或下标越界）：
                                            // 静默计数，避免释放事件刷屏
                                            consumerReleaseCount++
                                            // 但**非 0 的越界值**必须留痕：车机确实按了键、只是这个
                                            // usage 不在描述符里（语音键 0xCF 常是这种）。以前全静默，
                                            // 表现是「按了语音键日志一个字都没有」，分不清谁的问题。
                                            val unmapped = rawValue ?: 0
                                            if (!backPressed && unmapped != 0 && consumerUnknownCount < UNKNOWN_CONSUMER_LOG_LIMIT) {
                                                consumerUnknownCount += 1
                                                appendLog(
                                                    "EVENT: HID 报告 uuid=$uuid 值=0x%02x 映射不到 usage"
                                                        .format(unmapped) +
                                                        "（描述符声明 ${keyMap.usages.size} 项：" +
                                                        keyMap.usages.joinToString(" ") { "0x%02x".format(it) } +
                                                        "）——车机按了键但我们没声明这项",
                                                )
                                                }
                                            if (lastConsumerUsage?.let(ConsumerKeys::keyCodeFor) ==
                                                KeyEvent.KEYCODE_VOICE_ASSIST
                                            ) {
                                                voiceKey.onHidUp("hidSendReport 0xCF")
                                            }
                                            lastConsumerUsage = null
                                        } else if (contacts != null) {
                                            // 限频只压 MOVE（拖拽时每秒上百条）；
                                            // **抬起永远记录**——排查手势卡死时最需要看的就是
                                            // 「UP 到底有没有从车机发过来」。
                                            // 只看 slot 0：多槽格式里 slot 1 常驻 (0,0)↑ 占位。
                                            if (touchLogCount == 0) {
                                                // 双指能不能用，第一眼看这里：单指绝对坐标的
                                                // 报文里根本没有第二个触点的位置，双指无从谈起。
                                                appendLog(
                                                    "EVENT: 触摸格式 " +
                                                        when (touchFormat) {
                                                            TouchReports.Format.MULTI_SLOT -> "多槽（最多 2 指）"
                                                            TouchReports.Format.SINGLE_ABSOLUTE -> "单指绝对坐标（车机只报一个触点）"
                                                            null -> "未知（按报文长度 ${report?.size} B 回退）"
                                                        },
                                                )
                                            }
                                            val hasRelease = contacts.any { it.slot == 0 && !it.down }
                                            if (hasRelease || touchLogCount <= 30 || touchLogCount % 50 == 0) {
                                                appendLog(
                                                    "EVENT: 触摸 " +
                                                            contacts.joinToString { contact ->
                                                                val mark = if (contact.down) "↓" else "↑"
                                                                "#${contact.slot}(${contact.xPixels},${contact.yPixels})$mark"
                                                        },
                                                )
                                            }
                                            touchLogCount++
                                            contacts.forEach {
                                                // 旋钮动作以「用户最后一次真触摸点」为锚：
                                                // 用户一般是先点一下列表再转旋钮，锚点跟着手走
                                                // 比固定屏幕中心好用得多（见 KnobRouter）。
                                                if (it.down) KnobRouter.noteTouch(it.xPixels, it.yPixels)
                                                TouchRouter.onContact(it)
                                            }
                                        } else if (report != null) {
                                                appendLog(
                                                "EVENT: 其他 HID 报告 uuid=$uuid bytes=${report.size}" +
                                                    " hex=${report.joinToString(" ") { "%02x".format(it) }}",
                                                )
                                            }
                                        }

                                    "iAPSendMessage" -> {
                                        // 事件通道上的 iAP2 虚拟链路字节（车机先发 marker 开场）。
                                        // 喂给链路引擎：握手 → 触摸 HID（EA 车机控制已移除）。
                                        val params = command["params"] as? Map<*, *>
                                        val data = params?.get("data") as? ByteArray
                                        if (data == null) {
                                            appendLog("EVENT: iAPSendMessage 无 data（params=$params）")
                                        } else {
                                            iapEventMessageCount++
                                            client.onIapEventBytes(data)
                                        }
                                    }

                                    "requestSiri" -> {
                                        // 方向盘的语音键（2026-11-03 08:52 手机日志实测）：
                                        // 车机在事件通道发 type=requestSiri，params.siriAction =
                                        // 1 Prewarm（预热）/ 2 ButtonDown / 3 ButtonUp
                                        // —— 来自 Apple AirPlayCommon.h 的 AirPlaySiriAction。
                                        // 它**不走** 0x6802 HID 0xCF，所以 1.2.21 那条语音键
                                        // 链路在这台车上是死代码；这里才是真正的入口。
                                        val params = command["params"] as? Map<*, *>
                                        val raw = params?.get("siriAction")
                                        val action =
                                            when (raw) {
                                                is Number -> raw.toInt()
                                                else -> raw?.toString()?.trim()?.toIntOrNull()
                                            }
                                        voiceKey.onSiriAction(action)
                                    }

                                    "forceKeyFrame" -> {
                                        // 车机解不出画面时会要 I 帧。必须立即响应：
                                        // 拖到下一个周期 I 帧（1s）车机可能一直卡在等帧状态。
                                        val forced = videoSender?.requestKeyFrame() == true
                                        appendLog(
                                            "EVENT: 车机请求关键帧（forceKeyFrame）→ " +
                                                if (forced) "已强制编码 I 帧" else "编码器未就绪，等周期 I 帧",
                                        )
                                    }

                                    "setNightMode" -> {
                                        // 车机（配件侧）下发的昼夜状态。xcertplay/DiPlay 实测报文：
                                        //   POST /command, plist { type=setNightMode,
                                        //     params={ nightMode=<bool> } }
                                        // 不回第二轮应答（事件通道的 /command 已经由
                                        // AirPlayClient.respondEventRequest 回 200）。
                                        val params = command["params"] as? Map<*, *>
                                        val raw = params?.get("nightMode") ?: command["nightMode"]
                                        val night = CarNightMode.parse(raw)
                                        if (night == null) {
                                            appendLog(
                                                "EVENT: setNightMode 参数无法识别" +
                                                    "（raw=$raw params=$params）",
                                            )
                                        } else {
                                            CarNightMode.apply(night, "AirPlay /command")
                                            // 送进手机 CarLife+ 引擎（0x18078 主题切换）：
                                            // 走专用命令线程池，绝不在 iAP2 事件线程做本地 socket 写。
                                            carLifeCommandSender.execute {
                                                val sent = CarLifeHijack.sendThemeChange(night)
                                                appendLog(
                                                    "EVENT: 车机日夜模式 → ${if (night) "夜间" else "日间"}" +
                                                        " → CarLife+ 引擎 0x18078 " +
                                                        if (sent) "已送达" else "未送达（引擎未连接）",
                                                )
                                            }
                                        }
                                    }

                                    // 车机请求资源仲裁。回的是**当前实际归属**，不是「手机接管」：
                                    // 车机接管/归还/借用是三种不同语义，一律回「屏永远是我的」
                                    // 等于答非所问（旧实现如此）。真车会发：奥迪 4260 在
                                    // 2026-11-09 09:38/09:42/09:43 共发 7 次 changeModes + 1 次 requestUI。
                                    // requestUI 是同一套仲裁里的「把界面交回手机」，走同一个出口。
                                        "changeModes" -> resourceStreams?.reconcile()

                                        "requestUI" -> {
                                            pendingScreenRequestFromCarUi.set(true)
                                            // 完整 params：车机「请把界面交回手机」时带的 url/其它字段
                                            // 是它唯一一次主动示好的报文，换车排查全靠这行。
                                            appendLog(
                                                "RESOURCE: 收到车机 requestUI，解除借用限制并申请取回主屏 · params=" +
                                                    AirPlayResourceState.paramsText(command["params"]) +
                                                    " · 当前 ${client.resourceDescription}",
                                            )
                                            // 宝马 MGU-50-J：车机点 CarPlay 图标时发 requestUI，但此时主屏
                                            // 本来就在手机手里、视频也在推——applyScreen 会直接 return，
                                            // 车机等的是「一次新的画面激活」，我们却什么都没给它。
                                            // 强制关键帧 + 复述归属即可（幂等）；刻意不重发 RECORD，
                                            // 这台车对重复 RECORD 过敏（补发后 1.79~2.03s 拆链）。
                                            if (client.phoneOwnsScreen && videoSender?.isRunning == true) {
                                                val forced = videoSender?.requestKeyFrame() == true
                                                client.republishModes()
                                                appendLog(
                                                    "RESOURCE: requestUI 时主屏已在本机——已强制关键帧并复述资源归属" +
                                                        "（forced=$forced，不重发 RECORD）",
                                                )
                                            }
                                            resourceStreams?.requestScreen(fromRequestUi = true)
                                        }

                                    else ->
                                        appendLog(
                                            // 未识别的命令必须带参数：车机的私有命令（如 requestUI）
                                            // 到底要什么，全在 params 里——只打 type 等于没打。
                                            "EVENT: 命令 type=${command["type"]} " +
                                                command.entries
                                                    .filter { it.key?.toString() != "type" }
                                                    .joinToString(" ") { (key, value) ->
                                                        "$key=" +
                                                            when (value) {
                                                                is ByteArray -> value.joinToString("") { "%02x".format(it) }
                                                                else -> value.toString().take(240)
                                                            }
                                                    }.take(600),
                                        )
                                    }
                            }
                            requireAttempt(attempt)
                            // 「半握手」判定（2026-11-02 MBUX 两轮实测）：
                            // SETUP 回了 200，但 /info 一条 displays 都没给、事件通道还连不上——
                            // 车机只是答应了前半段，后面什么都不通。此时按手机屏幕尺寸
                            // 兜一个画布硬推没有任何意义（屏上不会出现画面，触摸也没通路），
                            // 只会把「连不上」演成「连上了但黑屏」。
                            //
                            // 前提是**确实有事件口可连**：接收端压根没下发 eventPort 时
                            // `connectEventChannel` 是「没试过」而不是「连不上」，把它当证据
                            // 会误判一台本来能用的车（这类固件正是画布兜底要照顾的对象）。
                            val eventChannelRejected = setup.eventPort != 0 && !eventChannelOk
                            if (!setup.displayFromCar && eventChannelRejected) {
                                appendLog(
                                    "AIRPLAY: ⚠ 车机侧 CarPlay 服务半握手——SETUP 回了 200，" +
                                        "但 /info 无 displays 且事件口连不上（端口 ${setup.eventPort}）",
                                )
                                appendLog(
                                    "AIRPLAY: 本轮不再按手机尺寸兜底硬推——请重启车机侧 CarPlay" +
                                        "（中控把 CarPlay 关掉再打开，或熄火重上电）后重连",
                                )
                                phaseHint = "车机侧 CarPlay 服务异常，请重启车机"
                                uiHintSink?.invoke(
                                    "车机侧 CarPlay 服务异常（只答应了 SETUP，事件口/信息口都不通）——" +
                                        "请在车机上把 CarPlay 关掉再打开后重试",
                                )
                                runCatching { client.close() }
                                return@run
                            }
                            if (!setup.displayFromCar) {
                                appendLog(
                                    "AIRPLAY: ⚠ /info 没有 displays——画布按本机横屏兜底，" +
                                        "比例与触摸映射都可能不准（事件口" +
                                        when {
                                            eventChannelOk -> "已连上，先按兜底画布继续"
                                            setup.eventPort == 0 -> "接收端未下发，先按兜底画布继续"
                                            else -> "也没连上"
                                        } +
                                        "）",
                                )
                            }
                            if (!eventChannelOk) {
                                appendLog(
                                    "AIRPLAY: ⚠ 事件通道未建立——触摸/车机媒体键/资源仲裁本轮都收不到" +
                                        "（视频与音频仍可继续）",
                                )
                            }
                            // 资源声明（must）：真车对未声明资源的屏幕流 SETUP 直接 400。
                            // 主屏按需申请：车机占着（如倒车影像）时只复述归属，保留控制会话，归还后再建视频流
                            val screenAcquired = client.acquireScreenResource()
                            if (!screenAcquired) {
                                client.assertModes()
                                appendLog("RESOURCE: 初始主屏被占用；保持控制会话，归还后再建视频流")
                            }
                            // HID 输入模式武装：/info hidDevices（奥迪字符串 "0"/"1"，触摸="1"）。
                            // display features=0x08（高保真触摸）已声明，缺这步车机不发 hidSendReport。
                            setup.hidDeviceUuids.forEach { uuid ->
                                client.sendHidSetInputMode(uuid, mode = 0)
                            }
                            // 新一轮 /info：HID 计数与「首次来自 uuid」标记都属于上一轮，清零
                            hidReportCounts.clear()
                            hidReportFirstLogged.clear()
                            clusterSelectionLog.clear()
                            hidDeclaredUuids = setup.hidDeviceUuids
                            hidHasMediaKeyDevice = setup.hasMediaKeyHid
                            val screen = if (screenAcquired) client.runScreenStream(sessionKey, setup.displayUuid) else null
                            // 第 2 屏必须「用户开关开」AND「车机声明 altScreen + 第二块屏 uuid」；
                            // 默认关，避免车机恰好声明能力时未经用户同意就往仪表推流。
                            val clusterUserEnabled = DisplayPrefs.clusterVideo(context)
                            val clusterAllowed =
                                DisplayPrefs.clusterVideoAllowed(clusterUserEnabled, setup.altScreenSupported)
                            appendLog(
                                if (DisplayPrefs.CLUSTER_VIDEO_DISABLED) {
                                    "VIDEO[仪表]: 第二屏出画已整体屏蔽（总闸），本轮只投主屏"
                                } else if (clusterAllowed) {
                                    "VIDEO[仪表]: 第 2 屏已开启（开关开 + 车机声明 altScreen）"
                                } else if (!clusterUserEnabled) {
                                    "VIDEO[仪表]: 第 2 屏未开启——设置开关关闭（默认关），本轮只投主屏"
                                } else {
                                    "VIDEO[仪表]: 第 2 屏未开启——车机未声明 altScreen 或 /info 没有第二块屏 uuid"
                                },
                            )
                            // 仪表屏流（type=111）：只在两道门都开时协商；
                            // 失败只丢仪表屏，不影响主屏链路（SETUP 内部已记原因日志）。
                            val clusterScreen =
                                if (screen != null && clusterAllowed) {
                                    client.runAltScreenStream(sessionKey, setup.altScreenUuid).also {
                                        if (it == null) {
                                            appendLog("VIDEO[仪表]: 仪表屏流 SETUP 失败——本轮只投主屏")
                                        }
                                    }
                                } else {
                                    null
                                }
                            requireAttempt(attempt)
                            if (screen != null || !screenAcquired) {
                                // 地址取 client 真正连通的那个（配对期间可能被 mDNS 刷新过）：
                                // 视频数据端口与 keepAlive 都按它建 socket；IPv6 端点也算
                                // 可用地址（EndpointHosts 统一排序：IPv4 → 全局 IPv6 → 链路本地 IPv6）。
                                val host = client.activeHost ?: EndpointHosts.candidates(client.currentEndpoint.ipAddresses).firstOrNull()
                                // 心跳双保险（缺失任一都会被车机 ~10s 看门狗拆会话，2026-10-11 实测）：
                                //   keepAlive UDP ping（车机 SETUP 返回的 keepAlivePort，10s 周期）
                                //   + RTSP POST /feedback（1s 周期，catplay FEEDBACK_INTERVAL）
                                if (host != null && setup.keepAlivePort != null) {
                                    client.startKeepAlive(host, setup.keepAlivePort!!)
                                }
                                client.startFeedbackLoop()
                                // iAP 隧道（type-130）：车机→手机的 iAP2 数据（触摸 HID 载体）。
                                // 建立失败不阻塞会话（触摸不可用但视频照常）。
                                val tunnel = client.runIapTunnel(sessionKey, setup.enabledFeatures)
                                requireAttempt(attempt)
                                tunnel?.onIapMessage = { frame ->
                                    // iAP2 0x6803 STOP_HID：车机要求停 HID 上报。
                                    // 只静默清按住态，**不当作松开**——那不是用户松手，
                                    // 在这里补一条 VR_STOP 会把正在说的语音掐掉。
                                    if (frame.messageId == Iap2MessageIds.STOP_HID) {
                                        voiceKey.onStopHid()
                                    }
                                    // 触摸证据采集：先全量记录，格式确认后接 TouchRouter
                                    if (frame.messageId != 0x0000) {
                                        val hex = frame.body.joinToString(" ") { "%02x".format(it) }
                                        appendLog(
                                            "TUNNEL: rx 0x${frame.messageId.toString(16)} " +
                                                "(${Iap2MessageIds.nameOf(
                                                    frame.messageId,
                                                )}) ${frame.body.size}B" +
                                                if (frame.body.isNotEmpty()) " hex=${hex.take(120)}" else "",
                                        )
                                    }
                                }
                                // 关键时序（2026-10-17 奥迪定谳）：屏幕 SETUP 后必须尽快连上
                                // dataPort——车机有 ~2s 看门狗。音频 SETUP 实测要 ~2.1s，
                                // 若排在前面，端口连接迟到即触发车机 reset 控制通道
                                // （日志特征：`音频 SETUP 往返 2091ms` 与 `EVENT 读取结束
                                // - Connection reset` 同一毫秒）。故先建 VideoSender 并
                                // openDataPort()，再协商音频，最后 RECORD + 启动编码器。
                                var initialScreenAttached = false
                                if (host != null) {
                                    // 申请尺寸 = 车机 /info 通告画布，偶数对齐（H.264 要求）。
                                    // 直通模式下真正的码流由 CarLife 引擎决定，这里只是申请值；
                                    // 非劫持兜底路径才用它当构造尺寸。2026-11-26 移除缩放滑条：
                                    // 缩放值不影响画布声明、不影响码流，只是历史遗留。
                                    val streamW = ((setup.displayWidth.coerceAtLeast(320)) / 2) * 2
                                    val streamH = ((setup.displayHeight.coerceAtLeast(180)) / 2) * 2
                                    // 目标帧率：车机 `/info displays[0].maxFPS` 说了算，
                                    // 车机没声明按 60（判定见 video/StreamFps.kt）。
                                    val sessionTargetFps = StreamFps.resolve(setup.maxFps)
                                    activeTargetFps = sessionTargetFps
                                    // 记录「车机通告分辨率」原值：英雄卡与「显示」卡片如实展示。
                                    activeCarWidth = setup.displayWidth
                                    activeCarHeight = setup.displayHeight
                                    activeCarResolutionFromCar = setup.displayFromCar
                                    // CarLife 劫持链路用自己的坐标映射（车机视图 → 手机视频），
                                    // 这里只需把车机通告的视图尺寸交给它
                                    CarLifeHijack.setViewSize(setup.displayWidth, setup.displayHeight)
                                    // B233 触摸 HID 逻辑上限（如 3082×814）与画布（1972×520）不一致时按描述符缩放。
                                    // 其它车型传 0 保持原有触摸坐标映射逐像素不变。
                                    if (B233Identity.sessionConfirmed) {
                                        val touchHidMax =
                                            setup.hidDescriptors.values.firstNotNullOfOrNull { desc ->
                                                if (TouchReports.formatFromDescriptor(desc) != null) {
                                                    TouchReports.logicalMaxFromDescriptor(desc)
                                                } else {
                                                    null
                                                }
                                            }
                                        CarLifeHijack.setTouchHidDomain(
                                            touchHidMax?.first ?: 0,
                                            touchHidMax?.second ?: 0,
                                        )
                                    } else {
                                        CarLifeHijack.setTouchHidDomain(0, 0)
                                    }
                                    // 同时把车机真实分辨率转给 CarLife 引擎（98311 width/height），
                                    // 让引擎按车机画布编码——取代此前写死的 1920×1080 白申请。
                                    // 只转「车机真正通告过」的画布：displayFromCar=false 是手机
                                    // 横屏兜底的假画布，转过去会让引擎按手机尺寸编码，还会被
                                    // CarCanvasMemory 当成车机画布记下来，越记越偏。
                                    if (setup.displayFromCar) {
                                        // 2026-12-02 自定义分辨率实机测试：车机画布到达时强制走一次
                                        // 98386+98311 完整重建（而不是被「尺寸没变」的幂等吃掉）。
                                        // 复用上次缓存的画布后首条 98311 可能已按同尺寸发过，
                                        // 只有 force 才能让引擎在编码器已建立的情况下真正重建一次。
                                        // 日志判据：随后应出现「主动推送 98386」+「二次/重建 98311」，
                                        // 再看 65544 回显与 SPS 是否等于这个画布。
                                        CarLifeHijack.setRequestedResolution(
                                            setup.displayWidth,
                                            setup.displayHeight,
                                            force = true,
                                        )
                                    }
                                    // 直通模式下码流分辨率由 CarLife 决定（默认 1280×720，引擎
                                    // 白名单还会把非标尺寸降档）：这里的构造值只是**兜底**，
                                    // VideoConfig 真正声明的是车机画布（见 canvasSize），
                                    // 不能用码流尺寸反过来改写声明——那会让车机按比屏幕小的
                                    // 画布建解码器，整屏黑（2026-11-04 奥迪 3810 实测）。
                                    val hijackMode = context != null && CarLifeHijack.isEnabled(context)
                                    val streamOutW: Int
                                    val streamOutH: Int
                                    if (hijackMode) {
                                        val (carW, carH) = CarLifeHijack.videoSize
                                        streamOutW = ((carW.coerceAtLeast(320)) / 2) * 2
                                        streamOutH = ((carH.coerceAtLeast(180)) / 2) * 2
                                    } else {
                                        streamOutW = streamW
                                        streamOutH = streamH
                                    }
                                    // 真正上线的码流尺寸（直通模式下与申请值可能不同）：
                                    // 英雄卡与「显示」卡片显示的就是它，不是申请值。
                                    activeStreamWidth = streamOutW
                                    activeStreamHeight = streamOutH
                                    appendLog(
                                        "DISPLAY: 车机 ${setup.displayWidth}×${setup.displayHeight}" +
                                            (if (setup.displayFromCar) {
                                                "（/info 通告）"
                                            } else {
                                                "（车机未通告·手机横屏兜底）"
                                            }) +
                                            " → 流 ${streamOutW}×${streamOutH}" +
                                            "@${sessionTargetFps}fps（${StreamFps.describe(setup.maxFps)}）",
                                    )
                                    if (streamOutW != streamW || streamOutH != streamH) {
                                        appendLog(
                                            "DISPLAY: 码流尺寸由 CarLife 引擎决定（申请 " +
                                                "${streamW}×$streamH，建链时刻 ${streamOutW}×$streamOutH）" +
                                                "——引擎收到车机分辨率后会重建编码器，实际尺寸以界面显示为准",
                                        )
                                    }
                                    // 落盘：下次还没连上时，界面也能显示「上次车机分辨率」，
                                    // 而不是一片空白（用户问的就是「分辨率能不能从车机端看到」）。
                                    appContext?.let { ctx ->
                                        DisplayPrefs.recordSession(
                                            ctx,
                                            setup.displayWidth,
                                            setup.displayHeight,
                                            setup.displayFromCar,
                                            streamOutW,
                                            streamOutH,
                                        )
                                    }
                                    appendLog("VIDEO: VideoConfig 尺寸声明 = ${VideoCanvasMode.describe()}")
                                    // 车机画布（/info 通告值）：既是「声明画布」模式的 params[1]，
                                    // 也是「分离声明」模式的视口（params[3]/params[4]）。
                                    val carCanvas: Pair<Int, Int>? =
                                        if (setup.displayFromCar &&
                                            setup.displayWidth > 0 &&
                                            setup.displayHeight > 0
                                        ) {
                                            setup.displayWidth to setup.displayHeight
                                        } else {
                                            null
                                        }
                                    // 仪表屏（Alt Screen）画布：/info 里第二块屏自己的分辨率。
                                    // 码流仍是主屏那一路（原样镜像，不重编码），但解码器画布按仪表屏声明，
                                    // 与主屏「画布 1412×654、码流 1280×720」是同一套模式。
                                    val clusterCanvas: Pair<Int, Int>? =
                                        if (clusterAllowed &&
                                            setup.altScreenWidth > 0 &&
                                            setup.altScreenHeight > 0
                                        ) {
                                            setup.altScreenWidth to setup.altScreenHeight
                                        } else {
                                            null
                                        }
                                    fun buildSender(
                                        negotiatedScreen: AirPlayClient.ScreenStreamInfo,
                                        senderCanvas: Pair<Int, Int>?,
                                        cluster: Boolean,
                                    ): VideoSender {
                                        var created: VideoSender? = null
                                        val senderLog: (String) -> Unit =
                                            if (cluster) {
                                                { line ->
                                                    appendLog(
                                                        if (line.startsWith("VIDEO:")) {
                                                            "VIDEO[仪表]:" + line.removePrefix("VIDEO:")
                                                        } else {
                                                            line
                                                        },
                                                    )
                                                }
                                            } else {
                                                { line -> appendLog(line) }
                                            }
                                        return VideoSender(
                                            host = host,
                                            dataPort = negotiatedScreen.dataPort,
                                            frameCipher = negotiatedScreen.cipher,
                                            width = streamOutW,
                                            height = streamOutH,
                                            targetFps = sessionTargetFps,
                                            log = senderLog,
                                            keepAliveWithStats = setup.keepAliveSendStatsAsBody,
                                            // VideoConfig 头声明的画布 = 车机 /info 通告的画布。
                                            // 真车按它建解码器与 surface，与画布不符就黑屏
                                            // （2026-11-04 奥迪 3810：画布 1412×654、直通码流
                                            // 被引擎降档成 1280×720，照码流声明 → 整屏黑）。
                                            canvasSize =
                                                if (cluster) {
                                                    // 仪表屏始终按真实码流尺寸声明解码器（params[1] 跟 SPS），
                                                    // 不套用主屏的画布实验档；与副屏面板不一致时由
                                                    // fitToDisplay 写等比居中视口（见下方）。
                                                    null
                                                } else if (VideoCanvasMode.sizeFromCanvas) {
                                                    // 只有 car 档把解码尺寸写成车机画布。
                                                    senderCanvas?.let { size -> { size } }
                                                } else {
                                                    // raw / stream 档：params[1] 交给码流尺寸（下方 liveSize）。
                                                    null
                                                },
                                            // 视口（params[3] 原点 / params[4] 宽高）。
                                            // 默认 raw 档**不写**：参考 AMCar（explicitVideoGeometry=false），
                                            // 只声明解码尺寸、视口整段留 0，少一个字段就少一处与车机固件
                                            // 理解不一致的风险。stream 档才写车机画布做 A/B。
                                            // 仪表屏不写全屏拉伸视口，统一交给 fitToDisplay 做等比适配。
                                            viewAreaSize =
                                                if (cluster) {
                                                    null
                                                } else if (VideoCanvasMode.writeViewport) {
                                                    senderCanvas?.let { size -> { size } }
                                                } else {
                                                    null
                                                },
                                            // 仪表屏分辨率/比例与主屏码流不一致时的方案：
                                            // 码流原样镜像不重编码，VideoConfig 里按副屏面板尺寸算出
                                            // 等比居中的显示视口（含黑边偏移），由车机解码器缩放。
                                            fitToDisplay =
                                                if (cluster && clusterCanvas != null) {
                                                    { clusterCanvas }
                                                } else if (!cluster && B233Identity.sessionConfirmed && senderCanvas != null) {
                                                    // B233：码流比例与车机画布不一致时按画布算等比居中视口，避免整屏拉宽。
                                                    { senderCanvas }
                                                } else {
                                                    null
                                                },
                                            // 直通模式：码流实际尺寸（98311 上报值），**仅作兜底**——
                                            // 没有画布信息时才用它；有画布时不能用，否则画布会被
                                            // 码流带偏（同理见 canvasSize 注释）。
                                            liveSize =
                                                if (hijackMode) {
                                                    { CarLifeHijack.videoSize }
                                                } else {
                                                    null
                                                },
                                            onEnded =
                                                if (cluster) {
                                                    {
                                                        Bg.run("video-cluster-ended") {
                                                            synchronized(sessionLifecycleLock) {
                                                                if (clusterVideoSender === created) {
                                                                    clusterVideoSender = null
                                                                    appendLog(
                                                                        "VIDEO[仪表]: 仪表屏视频通道已终止" +
                                                                            "（主屏不受影响）",
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                } else {
                                                    {
                                                        Bg.run("video-session-ended") {
                                                            synchronized(sessionLifecycleLock) {
                                                                if (currentClient === client &&
                                                                    videoSender === created
                                                                ) {
                                                                    if (B233Identity.sessionConfirmed &&
                                                                        client.controlSessionAlive &&
                                                                        !client.cancelled
                                                                    ) {
                                                                        // B233 切窗口/倒车时视频 TCP 口可能短暂关闭：只要控制会话
                                                                        // 还活着，就只重建屏幕流，不拆整轮 CarPlay。
                                                                        appendLog(
                                                                            "VIDEO: 视频数据通道断开但控制会话仍存活——原地恢复屏幕流",
                                                                        )
                                                                        resourceStreams?.recoverScreenStream("视频数据通道断开")
                                                                    } else if (resourceStreams?.screenPaused != true) {
                                                                        endClientSession(
                                                                            client,
                                                                            "视频通道终止",
                                                                            attributeAudio = true,
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                },
                                        ).also { created = it }
                                    }
                                    val makeSender: (AirPlayClient.ScreenStreamInfo) -> VideoSender = { info ->
                                        buildSender(info, carCanvas, false)
                                    }
                                    val initialSender = screen?.let(makeSender)
                                    val initialClusterSender =
                                        if (clusterScreen != null) {
                                            buildSender(clusterScreen, clusterCanvas, true)
                                        } else {
                                            null
                                        }
                                    val clusterFactory: ((AirPlayClient.ScreenStreamInfo) -> VideoSender)? =
                                        if (clusterAllowed) {
                                            { info -> buildSender(info, clusterCanvas, true) }
                                        } else {
                                            null
                                        }
                                    // 会话起步时按落盘设置武装「车机占屏策略」：没有 Activity
                                    // （开机自启、被冻结后自动恢复）也必须生效，所以读在这里而不是界面里。
                                    CarPlayResourceStreams.keepScreenStreamOnTake =
                                        DisplayPrefs.keepScreenStreamOnTake(context) || B233Identity.sessionConfirmed
                                    appendLog(
                                        "MODE: 车机占屏策略=" +
                                            if (CarPlayResourceStreams.keepScreenStreamOnTake) {
                                                "保留视频流（实验开关开：不 TEARDOWN，归还后补关键帧）"
                                            } else {
                                                "常规（TEARDOWN 后重建）"
                                            },
                                    )
                                    if (AudioCompatExperiment.enabled) {
                                        appendLog(
                                            "AUDIO: 音频兼容实验档=${AudioCompatExperiment.current.label}" +
                                                " · 接收端=${client.receiverIdentity()}" +
                                                "（A 跳过导航流=${AudioCompatExperiment.current.skipNav}" +
                                                " / B 借用主音频=${AudioCompatExperiment.current.borrowAudio}）",
                                        )
                                    }
                                    synchronized(sessionLifecycleLock) {
                                        requireAttempt(attempt)
                                        videoSender = initialSender
                                        clusterVideoSender = initialClusterSender
                                        resourceStreams =
                                            createResourceStreams(
                                                context,
                                                client,
                                                sessionKey,
                                                setup,
                                                initialSender,
                                                makeSender,
                                                clusterAllowed,
                                                initialClusterSender,
                                                clusterFactory,
                                            )
                                    }
                                    if (pendingScreenRequestFromCarUi.get()) {
                                        resourceStreams?.requestScreen(fromRequestUi = true)
                                    }
                                    CarLifeHijack.replayAudioPlayback()
                                    val target = videoSender
                                    // 先连端口（车机看门狗），编码器等 RECORD 后再启动
                                    if (screen != null && (target == null || !target.openDataPort())) {
                                        endClientSession(client, "视频数据端口连接失败")
                                    }
                                    // 仪表屏数据口同样要在 RECORD 前连上（车机看门狗）；
                                    // 连不上就放弃仪表屏，主屏不受影响。
                                    clusterVideoSender?.let { cluster ->
                                        if (!cluster.openDataPort()) {
                                            appendLog(
                                                "VIDEO[仪表]: 仪表屏数据口未连通——关闭仪表屏投屏，仅保留主屏",
                                            )
                                            cluster.stop()
                                            if (clusterVideoSender === cluster) clusterVideoSender = null
                                        }
                                    }
                                    requireAttempt(attempt)
                                }
                                // 先 RECORD 激活会话并起视频，再协商音频（2026-10-17 奥迪定谳）：
                                // 车机在「屏幕流 SETUP 之后」有约 2s 看门狗，等不到 RECORD/数据流即
                                // 拆掉整轮会话。音频 SETUP 实测本身要 ~2.05-2.16s（车机侧音频通路
                                // 初始化），排在 RECORD 之前必然超时——日志里 reset 与音频 SETUP
                                // 返回同一毫秒、且 5 次实测全部复现。故顺序改为：
                                //   屏幕 SETUP → 连数据端口 → RECORD → 起编码器（出帧）→ 音频 SETUP
                                // 音频 SETUP 失败只丢声音，视频会话保持。
                                //
                                // 但有一类接收端反着来（issue #14 JYBOX-80 / Magic-Car-Link）：
                                // 音频流后补 RECORD 直接 500，并顺手关掉自己的 AirPlay 服务，
                                // 整轮作废。对它们改用「音频优先」——先 SETUP 音频，再一次
                                // RECORD 同时激活视频+音频。顺序按接收端学，默认不动
                                // （见 StreamOrderMemory）。
                                //
                                // 2026-11-26 再加一个用户开关 [AudioFirstOption]：奔驰 MBUX
                                // （MB_D-M-6）在补发 RECORD 的同一毫秒就 control EOF，归因链
                                // 来不及记录，自动学习永远学不出来——这类车机只能由用户显式
                                // 指定音频优先。开关压过型号快路径与本机记忆。
                                val receiverIdentity = client.receiverIdentity()
                                val orderLearned = StreamOrderMemory.readLearned(appContext, receiverIdentity)
                                val forcedAudioFirst = AudioFirstOption.enabled
                                val streamOrder =
                                    StreamOrderMemory.resolve(orderLearned, receiverIdentity, forcedAudioFirst)
                                appendLog(
                                    "STREAM: 顺序 = " +
                                        StreamOrderMemory.describe(
                                            streamOrder,
                                            orderLearned,
                                            receiverIdentity,
                                            forcedAudioFirst,
                                        ),
                                )
                                // 会话级 RECORD 只该有一次：对「重复 RECORD 过敏」的接收端，第二次
                                // RECORD 会让它关掉自己的 AirPlay 服务（宝马 iD6：一放声音车机重启；
                                // JYBOX-80：0x4301 直接置 0）。判定口径与顺序记忆同一套——已知型号
                                // 快路径，或已经学过「音频优先」。收紧后，只有 RECORD 确认成功才
                                // 省略后续 RECORD；奥迪 MIB3 不受影响。
                                val avoidRepeatRecord =
                                    forcedAudioFirst ||
                                        StreamOrderMemory.matchesKnown(receiverIdentity) ||
                                        orderLearned == StreamOrderMemory.Learned.AUDIO_FIRST
                                client.restrictSingleRecord = avoidRepeatRecord
                                if (avoidRepeatRecord) {
                                    appendLog(
                                        "STREAM: 本车机只需一次 RECORD——后续音频加入/主屏归还都不再补发" +
                                            "（第二次 RECORD 会让它重启 AirPlay 服务）",
                                    )
                                }
                                var audioStartedBeforeRecord = false
                                if (streamOrder == StreamOrderMemory.Order.AUDIO_FIRST) {
                                    // 音频 SETUP 要 ~2s，这里先做完再把 RECORD 一次发出去。
                                    // 视频数据端口已在上面 openDataPort() 连上，2s 看门狗
                                    // 不会因为「没连端口」而拆链（这是奥迪那条结论的前提）。
                                    // 2026-12-18 个人版优化：主音频还在车机手里（phoneOwnsAudio=false）时，
                                    // startAudioChannel 第一道门禁就会直接 return false、不会发任何音频 SETUP；
                                    // 此时若先 awaitControlSession(6000) 等于白等 6 秒——宝马 MGU-81 这类车机的
                                    // iAP2 控制会话要等 RECORD 之后车机回 DETECT 才协商，RECORD 之前永远等不到。
                                    // 直接走 startAudioChannel 立即返回，首帧整体提前约 6 秒；phoneOwnsAudio=true
                                    // 的接收端仍走原路径（先等控制会话就绪，再真正建音频）。
                                    audioStartedBeforeRecord =
                                        if (client.phoneOwnsAudio) {
                                            startAudioChannelAndLog(client, sessionKey, host, context)
                                        } else {
                                            startAudioChannel(context, client, sessionKey, host)
                                        }
                                    requireAttempt(attempt)
                                    if (!audioStartedBeforeRecord) {
                                        appendLog("AUDIO: 音频优先档未建立音频流——本轮仅推视频（RECORD 照发）")
                                    }
                                }
                                val firstRecordOk = client.record()
                                if (!firstRecordOk && streamOrder == StreamOrderMemory.Order.AUDIO_FIRST) {
                                    // 音频优先时连第一次 RECORD 都非 200：不是「补发 RECORD 过敏」，
                                    // 记回 RECORD 优先，别把这台接收端永久锁在错误顺序上
                                    // （已知型号快路径也会被这条压过去）。
                                    // 用户开关强制的那一轮不写记忆：开关本身就是显式选择，
                                    // 写进去会让关掉开关后的下一轮也被这条记忆带走。
                                    if (forcedAudioFirst) {
                                        appendLog(
                                            "STREAM: 音频优先（开关强制）下首次 RECORD 也非 200" +
                                                "——不改本机记忆；若持续失败请关掉「音频优先」开关",
                                        )
                                    } else {
                                        StreamOrderMemory.noteRecordFirstForced(appContext, receiverIdentity)
                                        appendLog(
                                            "STREAM: 音频优先下首次 RECORD 也非 200" +
                                                "——记住该接收端用 RECORD 优先，下一轮回退",
                                        )
                                    }
                                }
                                // 补发 assertModes + RECORD：**整段已移除**（2026-11-09）。
                                //
                                // 它本是给 4580（AUDI 3810 / DELPHI MIB3）加的：那台固件的
                                // `CCarPlayTestController` 在 iAP2 控制会话（链路 NORMAL + MFi 应答）
                                // 就绪前一直停在 "Waiting for required IAP2 information"，此时收到的
                                // RECORD 它不认，表现是「会话全绿、码流在送、屏幕全黑」。所以当时
                                // 做成「RECORD 后若控制会话未就绪，等 ≤2.5s 再补一次激活」。
                                //
                                // 宝马 G38 NBT Evo 上这条分支**每轮必进**（它的隧道控制会话要等车机
                                // 自己连发 SYN marker 才起来，比 RECORD 晚 1.4~1.9 秒），而它随后就死：
                                //   16:01:16.610 补发 RECORD 完成 → 16:01:16.613 事件通道 EOF（3ms）
                                //   11-07 用户版          → 4ms；  15:22 那次 → 2.4 秒后整机掉线
                                // 三次的共同点是：**首次 RECORD 之后车机一直正常，死的总是第二次**。
                                // 这与 1.2.29 并入宝马 fork 时删掉「首帧后补发 RECORD」是同一条结论
                                // （docs/bmw-fork-port-20261108.md 第 3 条）——这台车对重复 RECORD 过敏。
                                //
                                // 没有改成「按品牌跳过」的原因有两个：
                                // ① 1.0.7 从来没有这段（连 `controlSessionReady` 这个概念都不存在），
                                //    它在这台车上能跑通；
                                // ② 保留那段 `awaitControlSession` 等待，会把首帧往后推 1.4 秒，
                                //    而等待期间什么都不做，等于纯粹拖慢出画面。
                                //
                                // 原实现（复现即接回）：
                                //   if (streamOrder != AUDIO_FIRST && !client.controlSessionReady) {
                                //       if (client.awaitControlSession(2_500L)) {
                                //           client.assertModes()
                                //           client.record()
                                //           setup.hidDeviceUuids.forEach { client.sendHidSetInputMode(it, 0) }
                                //       }
                                //   }
                                // RECORD 成功 = 会话活着。此刻丢弃报文缓冲：用户要的是
                                // 「连不上」的现场，正常连接不需要快照（省空间也省导出体积）。
                                SessionTrace.markLinked()
                                if (host != null) {
                                    // CarLife 本地劫持是**唯一**画面来源（2026-10-24 用户要求
                                    // 移除 CarPToCarL 自己的隐形屏画面）：手机原生 CarLife+ 的
                                    // H.264 直接送进车机通道，不做 GL 合成、不重编码。
                                    // 码流在 App 启动时（CarLifeHijack.prewarm）就已开始接收并
                                    // 缓存 GOP，这里只需把数据端口接上再把缓存帧灌进去。
                                    val target = videoSender
                                    if (target == null) {
                                        appendLog("RESOURCE: 主屏尚未归还，视频流将在取得资源后启动")
                                    } else if (target.startPassthrough()) {
                                        appendLog("MODE: CarLife 直通（车机画面 = 本机 CarLife+）")
                                        // 仪表屏镜像：同一路 CarLife H.264 原样转发（不重编码）。
                                        // 必须在 attachVideo **之前**启动，缓存回放帧才会两边都收到。
                                        val cluster = clusterVideoSender
                                        if (cluster != null) {
                                            if (cluster.startPassthrough()) {
                                                appendLog(
                                                    "VIDEO[仪表]: 仪表屏投屏已启动" +
                                                        "（type=111，原样镜像主画面）",
                                                )
                                            } else {
                                                appendLog(
                                                    "VIDEO[仪表]: 仪表屏直通启动失败" +
                                                        "——关闭仪表屏投屏，仅保留主屏",
                                                )
                                                cluster.stop()
                                                if (clusterVideoSender === cluster) {
                                                    clusterVideoSender = null
                                                }
                                            }
                                        }
                                        // 引擎**实编**尺寸只有 SPS 说得准：98311 申请值/65544
                                        // 回包值都只是「谈定的档位」，引擎会按白名单降档
                                        // （申请 1412×654 实编 1280×720，2026-10-29 实测）。
                                        // 界面与落盘一律跟真值走，否则「码流同尺寸」是假的。
                                        CarLifeHijack.onActualStreamSize = { w, h ->
                                            activeStreamWidth = w
                                            activeStreamHeight = h
                                            appContext?.let { ctx ->
                                                DisplayPrefs.updateLastStream(ctx, w, h)
                                            }
                                            val negotiated = activeCarWidth > 0 &&
                                                (w != activeCarWidth || h != activeCarHeight)
                                            appendLog(
                                                "DISPLAY: 实际码流 ${w}×$h" +
                                                    if (negotiated) {
                                                        "（引擎降档，车机画布 " +
                                                            "${activeCarWidth}×${activeCarHeight}）"
                                                    } else {
                                                        ""
                                                    },
                                            )
                                        }
                                        // attach 之前取累计送达基准：「本次会话有没有送出过帧」以它为准。
                                        // 缓存回放（FirstFramePolicy）会在这里之后立刻 +N 帧，
                                        // 于是「已回放画面」不会被误判成「没有 CarLife 画面」。
                                        videoSessionFrameBase = CarLifeHijack.framesDelivered
                                        // 源数据口走协议路由（默认委托回 target，逐字节旧行为）。
                                        SourceRouter.attachVideo { line -> appendLog(line) }
                                        initialScreenAttached = true
                                    } else {
                                        appendLog("MODE: 数据端口未就绪，直通启动失败")
                                        clusterVideoSender?.let { cluster ->
                                            cluster.stop()
                                            if (clusterVideoSender === cluster) clusterVideoSender = null
                                        }
                                    }
                                    if (!CarLifeHijack.isStreaming) {
                                        appendLog(
                                            "MODE: 尚未收到 CarLife 画面——先在 CarLife+ 里进入" +
                                                "「无线连接」，画面会自动接上（无需重连车机）",
                                        )
                                    }
                                    // 连上就立刻给车机屏幕一个反馈（不等 20s 首帧门超时）
                                    startCarlifeWaitNotice()
                                    startFirstFrameGate()
                                    startScreenHandoverGate(client)
                                }
                                resourceStreams?.activate(initialScreenAttached)
                                // 音频通道（可选）：SETUP type=100 → UDP RTP 推流。
                                // 失败不影响视频主链路。
                                if (streamOrder == StreamOrderMemory.Order.AUDIO_FIRST) {
                                    // 音频已在本轮 RECORD 之前 SETUP 完成：那次 RECORD 就是
                                    // 同时纳入视频+音频的那一次，**绝不能再补发**——JYBOX-80
                                    // 对「流后补 RECORD」直接 500 并关掉 AirPlay 服务（issue #14）。
                                    if (audioStartedBeforeRecord && firstRecordOk) {
                                        onRecordedAll()
                                        appendLog("AUDIO: 音频已随本次 RECORD 一同激活（未补发 RECORD）")
                                    }
                                    if (MIC_PROBE_ENABLED && audioStartedBeforeRecord) runMicProbe(client)
                                } else {
                                    val audioStarted =
                                        startAudioChannelAndLog(client, sessionKey, host, context)
                                    if (audioStarted && POST_RECORD_REACTIVATE_ENABLED) {
                                        // 流在 RECORD 之后加入：AirPlay 语义要求再发一次 RECORD
                                        // 把新流纳入已激活的会话。缺这一步时车机对 SETUP 回 200
                                        // 并给 dataPort，但不会真正播放（2026-10-17 奥迪实测：
                                        // 音频包持续发送、采集内容非零，车机无声）。
                                        appendLog("AUDIO: 音频流已加入——补发 RECORD 激活（流后加入会话）")
                                        // 先挂表再发：往返延迟也算进怀疑窗口（宝马那 5 次
                                        // 都在 1.79~2.19s 之间，窗口 3.5s 够容差）
                                        postRecordWatch.mark(receiverIdentity)
                                        if (client.record()) {
                                            onRecordedAll()
                                        } else {
                                            // 这台接收端受不了「流后补 RECORD」：记住它，下一轮
                                            // 改走音频优先（先 SETUP 音频再一次 RECORD）。本轮
                                            // 已经废了（它多半会顺手关掉 AirPlay 服务），没有
                                            // 在轮内换序的意义。
                                            StreamOrderMemory.notePostRecordRejected(appContext, receiverIdentity)
                                            appendLog(
                                                "STREAM: 补发 RECORD 被拒——已记住该接收端要用音频优先，" +
                                                    "下一轮改为「先 SETUP 音频再一次 RECORD」",
                                            )
                                        }
                                        if (MIC_PROBE_ENABLED) runMicProbe(client)
                                    } else if (audioStarted) {
                                        if (firstRecordOk) onRecordedAll()
                                        // P1 单变量实验（2026-11-09）：不补发那一次 RECORD。
                                        // 宝马 G38/F22 三份日志（18:19 / 18:22 / 18:24）100%
                                        // 复现同一形态——音频 SETUP 200、补发 RECORD 完成，
                                        // 16/25/36ms 后车机关掉控制通道并 EOF，pi 每次都变
                                        // （AirPlay 服务重启）。这一版只摘掉这一次发送，其余
                                        // （音频档、MIB3 突发、空态回包、0xFFFA）一律不动。
                                        appendLog(
                                            "AUDIO: 音频流已加入——本版**不补发 RECORD**（P1 单变量实验：验证崩溃是否" +
                                                "由这次重发引起）。若车机侧无声，属预期，不是新问题",
                                        )
                                        if (MIC_PROBE_ENABLED) runMicProbe(client)
                                    }
                                }
                                resourceStreams?.activateAudio(audioSender?.isRunning == true)
                            } else {
                                // 屏幕流 SETUP 失败：会话已经死了，但旧实现到这里什么都不说，
                                // 日志只剩一行「本轮小结」——用户看到的却是「连上了又断」。
                                appendLog(
                                    "AIRPLAY: 主屏流 SETUP 失败——本轮不会有画面（事件口" +
                                        (if (eventChannelOk) "已连上" else "不通") +
                                        "、/info " + (if (setup.displayFromCar) "有 displays" else "无 displays") +
                                        "）；若反复如此请在车机上重启 CarPlay",
                                )
                                phaseHint = "车机拒绝了屏幕流（SETUP）"
                                uiHintSink?.invoke("车机拒绝了屏幕流（SETUP）——若反复如此请重启车机侧 CarPlay")
                                runCatching { client.close() }
                            }
                        } else {
                            // 会话级 SETUP 被拒（典型：接收端按设备过滤回 403，见
                            // AirPlayClient.runSetup 的 deviceID 说明）。主动关闭控制通道：
                            // 否则接收端要等约 45s 视频超时才拆 BT 链路，用户只看到
                            // 「连上之后自动断开」，无从判断是会话建立失败。
                            phaseHint = "接收端拒绝了会话建立（SETUP 未通过）"
                            appendLog("AIRPLAY: 会话建立失败——主动关闭控制通道，本轮结束")
                            uiHintSink?.invoke("接收端拒绝了会话建立（SETUP）——请查看日志中的 deviceID 提示")
                            runCatching { client.close() }
                        }
                    }
                } catch (error: Throwable) {
                    if (!ownsAttempt(attempt) || error is InterruptedException) return@run
                    // 配对线程任何异常都不能留下「已有会话在处理中」的卡死状态
                    appendLog("AIRPLAY: 配对线程异常 - ${error.message ?: error.javaClass.simpleName}")
                } finally {
                    // 阶段汇总：成功也打——「这次连接一共多久、花在哪」是用户最常问的问题
                    // （2026-11-01 日志 090105 就是靠人工掐时间才拆出 29.7s 的构成）。
                    // 没推起来的一轮改用 end()：多一行「✗ 卡在哪个阶段」的结论，并把计时器
                    // 关掉（避免保活/重试路径上又打一次同一份小结）。推流中则保持计时，
                    // 由后续失败/结束时再收尾。
                    synchronized(sessionLifecycleLock) {
                        if (ownsAttempt(attempt)) {
                            val sessionLive =
                                videoSender?.isRunning == true ||
                                    resourceStreams?.screenPaused == true ||
                                    currentClient?.wasSessionEstablished == true
                            if (!sessionLive) {
                                connectBudget.end(
                                    cause = phaseHint ?: "",
                                    keywords = "SETUP / /info / 配对 / 事件通道",
                                )
                            } else {
                                appendLog(connectBudget.summary())
                            }
                            releaseAttempt(attempt)
                            // 认证轮次结算（「只复用网络、认证重做」的判据来源）。
                            // 用户主动取消 / 被新一轮顶掉不算车机失败——拿它推「认证重做」
                            // 只会在本来能连的车机上白多花一轮 120s 配对窗口。
                            val settledKey = authReceiverKey
                            authReceiverKey = null
                            settledKey?.let { key ->
                                when {
                                    sessionLive -> freshAuthPolicy.onResult(key, true)
                                    !connectCancelled ->
                                        if (freshAuthPolicy.onResult(key, false)) {
                                            appendLog(
                                                "RETRY: 同一车机已连续 ${FreshAuthPolicy.DEFAULT_FAILURE_THRESHOLD} 轮" +
                                                    "未建立会话——下一轮认证重做（不再沿用上一次的配对结论）",
                                            )
                                        }
                                }
                            }
                            if (!sessionLive) {
                                // 配对未成功建立推流（fail/异常/start 失败提前退出）时解除静默降噪，
                                // 否则 BT-C 会永久停在门闸外、连真车路径失效。
                                // 推流活跃时保持关闭，由 VideoSender.onEnded（推流终止）负责解除。
                                val failure = phaseHint ?: "本轮未建立推流"
                                retireSessionResources()
                                SessionTrace.sessionEnd(failure)
                                BtSessionGate.sessionActive = false
                                BtSessionGate.clearBluetoothHandedOff()
                                // 收尾竞态：晚到 0x4301 若恰好在「配对已失败、互斥尚未释放」的
                                // 窗口内到达，会被暂存但没人消费。此处补投一次——车机等 15s
                                // 无人连入就拆链，错过这一投就是整轮失败（2026-10-18 分析）。
                                val pending = pendingEndpointUpdate
                                if (pending != null && !connectCancelled) {
                                    pendingEndpointUpdate = null
                                    appendLog(">>> 收尾时发现暂存的晚到 0x4301——立即按新端点重走一轮")
                                    Bg.run("late-endpoint-retry") {
                                        onCarPlayEndpoint(pending, "0x4301 晚到（本轮收尾补投）")
                                    }
                                } else {
                                    // 既没连上、也没有晚到端点可补投：按退避自动重试
                                    // （旧实现到此就收工，等用户自己再点一次——MBUX 那 11 分钟
                                    // 零动作就是这么来的）
                                    scheduleConnectRetry("本轮未建立会话")
                                }
                            } else if (VideoReadyGateOption.shouldClearAttempt(videoReadyThisSession)) {
                                // 起来了：重试计数归零，下次断链重新从 3s 起算
                                reconnectGate.clearAttempt()
                            } else {
                                // 开关打开 + 会话建立但本轮还没有画面送达：先保留失败计数。
                                // 真出画面时由 startFirstFrameGate 清零；一直黑屏则计数自然累加，
                                // 退避按 3s→10s→30s 爬升后停下，不再无限重连拖住车机。
                                appendLog(
                                    "RETRY: 会话已建立但本轮尚无画面送达——重连计数暂不清零" +
                                        "（车机真收到首帧后才归零；若这是黑屏假成功，下一轮退避会正常加长）",
                                )
                            }
                        }
                    }
                }
            }
        }
        // 已绑定过网络（autoJoinCarWifi 刚绑好并重注册过）就不要再走一遍加入流程：
        // WifiCarPlayConnector 内部先 release() → bindProcessToNetwork(null)，
        // 会把刚注册好的 ctrl mDNS 广播打断，再等系统重建绑定。
        val wifiConfig =
            Iap2SenderSession.WifiConfiguration(
                endpoint.ssid,
                endpoint.passphrase,
                endpoint.channel,
                endpoint.securityType,
            )
        // 被动断开后的自动重绑要的是「完整凭据」，而 0x4301 里就有一份（BMW iD9 /
        // 通用车机根本不发 0x5703，AP 信息只走这条路）。旧实现只在 onWifiCredentials
        // 里记 lastCarWifi —— 这类车型上 onCarWifiLost 永远走「没凭据，只能提示」，
        // 1.2.10 加的自动重绑对它们等于不存在（只有 0x5703 车型才生效）。
        if (!onCurrentWifi) lastCarWifi = wifiConfig
        // 保活期探测合成的端点：手机已经挂在当前 WiFi 上、网络也在探测里绑好了。
        // 这里的 ssid 是 [CURRENT_WIFI_LABEL] 标签，绝不能拿去入网。
        if (onCurrentWifi) {
            val network = wifiConnector?.currentUsableNetwork() ?: wifiConnector?.adoptCurrentWifi()
            appendLog(">>> [$source] 当前 WiFi ${if (network != null) "已就绪" else "暂未就绪"}，跳过热点入网")
            continueWithNetwork(network != null)
            return
        }
        // 复用判定与 joinCarWifiOnce 共用一套（见 tryReuseCarNetwork）。这一处尤其关键：
        // 「手机提前挂在车机热点上」时系统那张关联表已经在了，旧代码只要 `boundCarSsid`
        // 没记上就重新发 specifier，把现成的关联连同回调一起 release 掉——白等一轮超时，
        // 现场表现成「明明连着热点却连不上」。
        wifiConnector?.let { connector ->
            // 这里跑在 BT 回调线程上：不许阻塞等地址（waitForAddress = false），
            // 只做「已就绪 / 已关联」两种零等待复用。
            if (
                tryReuseCarNetwork(
                    connector,
                    endpoint.ssid,
                    source,
                    waitForAddress = false,
                    expectedGateway = currentCarGateway,
                ) != null
            ) {
                appendLog(">>> [$source] 复用就绪的车机热点 ${endpoint.ssid}（认证照常重做）")
                continueWithNetwork(true)
                return
            }
        }
        // 端点先于 0x5703 到达（或上一轮换网失败）：同样走应用专属网络。
        // 不能再用「按 TRANSPORT_WIFI 盲绑当前任意 WiFi」——切网途中会绑到旧网络，
        // AirPlay 必然连不上，且会把无互联网热点留在系统默认网络里。
        connectBudget.enter(ConnectStage.WIFI)
        Bg.run("wifi-join-on-endpoint") {
            // 第一步永远是登记「WiFi 建议」——幂等、不等结果、不弹框。
            // 用户授权过一次之后，系统会在进入范围时自动关联车机热点，
            // 届时下面那条 specifier 请求会立刻拿到 onAvailable（网络已存在，
            // 系统不再要求确认），整条链路才能真正做到「上车即连」。
            val connector = wifiConnector
            connector?.registerSuggestion(wifiConfig.ssid, wifiConfig.passphrase, wifiConfig.securityType)
            while (ownsAttempt(attempt)) {
                // Shizuku 已移除：没有 shell 特权。
                val shellReady = false
                when (val result = joinCarWifiSpecifier(wifiConfig, shellReady)) {
                    is WifiCarPlayConnector.JoinResult.Joined -> {
                        continueWithNetwork(true)
                        return@run
                    }

                    WifiCarPlayConnector.JoinResult.Unsupported -> {
                        // WEP 等无法用 specifier 表达：等系统自己关联上（无人工操作）
                        waitForAssociationThenContinue(wifiConfig) { bound ->
                            continueWithNetwork(bound)
                        }
                        return@run
                    }

                    WifiCarPlayConnector.JoinResult.Unavailable -> {
                        // 三层路径（复用 → 静默建议 → 确认框）都没成：静默再试几轮。
                        // 旧实现在这里弹「重试 / 打开 WLAN 设置」问用户，车上没人点屏
                        // 就按无人应答中止——现在改成自动做，只是限次。
                        retryJoinSpecifierSilently(wifiConfig, shellReady)
                        if (boundCarSsid == wifiConfig.ssid && wifiConnector?.currentUsableNetwork() != null) {
                            continueWithNetwork(true)
                        } else {
                            releaseAttempt(attempt)
                        }
                        return@run
                    }
                }
            }
            releaseAttempt(attempt)
        }
    }

    /**
     * specifier 表达不了的安全类型（WEP）时的兜底：**等系统自己关联**上目标热点，而后绑定。
     *
     * 2026-11-08 起不再跳 WLAN 设置页、不再提示「请手动加入」——那条路要人点，与「静默
     * 自动连」相反。这里只安静轮询：手机若已在热点上（手动连过 / 系统自动连）就绑上继续，
     * 否则超时后交给下一轮。
     */
    private fun waitForAssociationThenContinue(
        wifi: Iap2SenderSession.WifiConfiguration,
        onBound: (Boolean) -> Unit,
    ) {
        val deadline = android.os.SystemClock.uptimeMillis() + CAR_WIFI_BIND_WAIT_MS
        var lastHintAt = android.os.SystemClock.uptimeMillis()
        while (android.os.SystemClock.uptimeMillis() < deadline && !connectCancelled) {
            val current = shellWifiStatus().second
            if (current == wifi.ssid) {
                onBound(bindCarWifiAndRegister(wifi.ssid))
                return
            }
            if (android.os.SystemClock.uptimeMillis() - lastHintAt > 5_000) {
                lastHintAt = android.os.SystemClock.uptimeMillis()
                phaseHint = "等待手机加入车机热点 ${wifi.ssid}…（无需操作）"
                appendLog("WIFI: 仍在等手机关联车机热点（当前 ${current ?: "未连接"}）…")
            }
            Thread.sleep(1_000)
        }
        if (!connectCancelled) {
            phaseHint = "手机不在车机热点——下一轮连接会自动再试"
            appendLog(">>> 等待车机热点超时（该热点安全类型较旧，无法主动请求关联）")
        }
        onBound(false)
    }

    /** 触摸/隧道事件低频计数（迁移自 MainActivity 字段，保持日志节流行为一致）。 */
    @Volatile
    private var touchLogCount = 0

    /** 车机媒体键「释放」报文计数（值为 0 的 1 字节报告，静默丢弃，仅计数备查）。 */
    @Volatile
    private var consumerReleaseCount = 0

    /**
     * 「车机发了报告、但我们映射不出 usage」的计数（限流打日志用）。
     *
     * 语音键排查最需要这条：报告值非 0 却映射不到 usage，只有两种原因——描述符里没声明
     * 这一项（下标越界），或该设备的报文不是 Array 语义。以前这里完全静默，症状是
     * 「按了语音键，日志一个字都没有」，既分不清「车机没发」还是「我们没认」。
     */
    @Volatile
    private var consumerUnknownCount = 0

    /**
     * `hidSendReport` 通路最近一次按下的 Consumer usage（1.2.22）。
     *
     * 释放报文只有一个 0x00，不带 usage；语音键的 VR_STOP 收尾要靠它判断
     * 「刚才松开的是不是语音键」，否则松开「下一首」也会把语音识别掐掉。
     */
    @Volatile
    private var lastConsumerUsage: Int? = null

    /**
     * 旋钮「确认」与「返回」两个按钮位的上一帧电平（2026-11-28）。
     *
     * HID 按钮位是电平：按住期间每帧都报 true，必须只在 **false→true 边沿**发一次硬键，
     * 否则一次按压会打出十几条 0x14/0x0E。与 Wheel 的相对位移（每格一次）分开处理。
     */
    @Volatile
    private var lastKnobPressed = false

    @Volatile
    private var lastKnobBackPressed = false

    @Volatile
    private var iapEventMessageCount = 0

    /**
     * 车机事件通道收到的命令条数（任何 `type` 都算）。
     *
     * 用途见 [startScreenHandoverGate]：车机解不出画面时会主动回落 `forceKeyFrame`，
     * 0 条命令就说明它连「解码」这一步都没进——这是判断「黑屏在车机侧还是在码流侧」
     * 最省事的一条证据，2026-11-06 那轮全靠人工比对才看出来。
     */
    @Volatile
    private var carEventCount = 0

    /** 车机发过的事件命令 `type` 集合（去重，仅日志诊断用）。 */
    private val carEventTypes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 每个 HID 设备（`/info hidDevices[].uuid`）本轮收到过多少条 `hidSendReport`。
     *
     * 方向盘切歌排查的分水岭：**哪个 uuid 真的在说话**。宝马 MGU-81（2026-11-16）整场
     * 4 个会话里 uuid=1（触摸）有几百条、uuid=0（iDrive 旋钮）**0 条**——把这件事写成
     * 一行数字，比翻 400 条 `EVENT:` 才能确认要快得多。
     */
    private val hidReportCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** 已打过「首次来自 uuid=X」log 的设备（每种一行，不刷屏）。 */
    private val hidReportFirstLogged = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 仪表 type111 的 showUI/stopUI 选择已记过日志的键（命令+屏+选项），每种一行不刷屏。
     * 会话重建时清空，见 [hidReportFirstLogged] 旁边的清理点。
     */
    private val clusterSelectionLog = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 本轮 `/info` 声明的 HID 设备 uuid（空 = 车机没声明，触摸/按键都走不了 HID 通路）。 */
    @Volatile
    private var hidDeclaredUuids: List<String> = emptyList()

    /** 本轮 `/info` 里有没有能承载方向盘媒体键的设备（画像见 [HidDescriptorSummary]）。 */
    @Volatile
    private var hidHasMediaKeyDevice = false

    /**
     * 一行 HID 体检结论：哪个 uuid 在说话、哪个一句没说、媒体键有没有承载通路。
     *
     * 只在「首帧后 12 秒」这个既有观察点打一次（见 [startScreenHandoverGate]）——
     * 再密的日志也没人看，而这三个事实足以判定「按键不来」是车机没发还是我们没解。
     */
    private fun hidDiagnosticLine(): String? {
        val declared = hidDeclaredUuids
        if (declared.isEmpty()) return null
        val counts = declared.joinToString(" ") { uuid -> "uuid=$uuid:${hidReportCounts[uuid] ?: 0}条" }
        val silent = declared.filter { (hidReportCounts[it] ?: 0) == 0 }
        return "HID 体检 —— 声明 ${declared.size} 个设备（$counts）" +
            if (silent.isEmpty()) {
                "；都有报告"
            } else {
                "；从没发过报告=${silent.joinToString("/")}" +
                    (if (hidHasMediaKeyDevice) "" else "，且本轮无媒体键设备（方向盘切歌只能靠 iAP2 0x6800/0x6802）")
            }
    }

    /** 最近一次收到车机事件命令的 `uptimeMillis`（0 = 从没收到）。 */
    @Volatile
    private var lastCarEventAtUptime = 0L

    /**
     * 本次视频会话「送出第一帧」的累计基准（attach **之前**取）。
     *
     * `CarLifeHijack.framesDelivered` 跨会话累加、从不归零，所以「本次有没有送出过帧」
     * 只能用「当前值 - 本基准」判断。缓存回放（[io.github.shaonialife.carptocar.video.FirstFramePolicy]）
     * 也会让它增长，因此基准必须在 attach 之前取——否则会拿提示帧盖掉刚回放出来的画面。
     */
    @Volatile
    private var videoSessionFrameBase = 0L

    /**
     * **本轮会话**是否真的把视频送进了车机通道（[VideoReadyGateOption] 打开时才被使用）。
     *
     * 与 `currentClient.wasSessionEstablished`（RECORD 成功）的区别：后者只要 RTSP 回 200
     * 就为 true，而车机可能一个字节都不消费（奥迪 4580 / 宝马 MGU-81 的黑屏假成功）。
     * 这里只由首帧门在观察到 `framesDelivered` 相对 [videoSessionFrameBase] 增长时置位。
     *
     * 关闭开关时这个字段不参与任何判定，纯粹是摆设。
     */
    @Volatile
    private var videoReadyThisSession = false

    /** 本次主屏流重新挂载成功的时刻（`uptimeMillis`；0 = 还没挂过）。只用于日志里的存活时长。 */
    @Volatile
    private var screenResumedAtMs = 0L

    /** 最近一次向车机推送「没有 CarLife 画面」提示的时刻（`uptimeMillis`；0 = 没推过）。 */
    @Volatile
    private var carlifeNoticePushedAt = 0L
}

/** 配对失败后的兜底路径决策（纯函数，真机抓包场景由 PairingFallbackTest 钉死）。 */
internal data class PairingFallback(
    /** 「断 BT 复现控制结束再试」二段 hack（仅测试台 DiPlay 形态）。 */
    val useBtRetireHack: Boolean,
    /** et=NONE 明文会话降级（pre-HomeKit 老车机 / 配对全拒但 RTSP 连上过的兜底）。 */
    val usePlainSession: Boolean,
)

/**
 * 决策依据（2026-10-21 真机 sysdiagnose，docs/PROTOCOL-NOTES.md §13a）：
 * 任意阶段 403 = 「iAP2 信任已建立的车机在等自身就绪」——首连被拒是车机固有状态，
 * 它 18~20s 后自动重邀、第二次即成。此状态下断 BT（整栈重建 30~40s，恰好错过重邀
 * 窗口）与明文降级（必被拒且空耗重邀窗口）都是反向操作，两条兜底一律禁用；
 * 配对循环以 5s 退避在窗口内原地重试（见 pairingRetryBackoffMs）。
 */
internal fun pairingFallback(
    keysEstablished: Boolean,
    noPairing: Boolean,
    pairSetupRejected: Boolean,
    pairingForbidden: Boolean,
    attemptedPairing: Boolean,
    pairingUnsupported: Boolean,
    /**
     * 车机**确定性**拒绝配对（TLV `{Error:2}` 这类，见 [PairingPolicy]）。
     *
     * 影响只有一条：禁止「断 BT 二段 hack」。那个 hack 的前提是「换个链路层状态可能就好」，
     * 而确定性拒绝是车机侧的判断——断 BT 只会再失败一次，真车还会顺手拆掉 BT 控制通道
     * （即空间接失效）。明文会话照旧兜底，因为画面不需要共享密钥。
     */
    pairingTerminal: Boolean = false,
): PairingFallback {
    if (keysEstablished) return PairingFallback(useBtRetireHack = false, usePlainSession = false)
    val useBtRetireHack =
        !pairingTerminal && !noPairing && !pairSetupRejected && !pairingForbidden && attemptedPairing
    val usePlainSession = !pairingForbidden && (pairingUnsupported || attemptedPairing)
    return PairingFallback(useBtRetireHack = useBtRetireHack, usePlainSession = usePlainSession)
}

/**
 * `pushNowPlayingAll` 的内容身份键（纯函数，逐行歌词不换键）。
 *
 * iAP2 没有歌词字段，歌词靠顶替 title 出场，所以 [CarPlayNowPlaying.title] 每行都在变。
 * 但只要这条信息带着**已校验**的 [CarPlayNowPlaying.lyricTrack]，真实曲目身份就在
 * `lyricTrack.title/artist` 里——拿它当键，逐行歌词就会命中「歌名没变、仅歌词推进」
 * 的轻量分支；拿 `np.title` 当键则每行都被当成换歌，走 WiFi + 两条蓝牙的全量推送，
 * 一秒数帧把宝马 G38 车机的媒体信息打死（2026-12-02 实车日志实证）。
 *
 * 没有歌词行时保持老键 `title|artist`，老路径逐字节不变。
 */
internal fun nowPlayingDedupeKey(np: CarPlayNowPlaying): String =
    np.lyricTrack?.let { "${it.title}|${it.artist}" }
        ?: "${np.title}|${np.artist}"
