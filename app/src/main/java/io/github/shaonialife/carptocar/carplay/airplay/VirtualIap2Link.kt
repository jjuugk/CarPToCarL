package io.github.shaonialife.carptocar.carplay.airplay

import android.content.Context
import io.github.shaonialife.carptocar.carplay.iap2.AccessoryDeclaration
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkProtocolOption
import io.github.shaonialife.carptocar.carplay.iap2.CarPlayNowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.Iap2ArtworkSupport
import io.github.shaonialife.carptocar.carplay.iap2.Iap2ArtworkTransfer
import io.github.shaonialife.carptocar.carplay.iap2.Iap2CapabilityReport
import io.github.shaonialife.carptocar.carplay.iap2.Iap2Csm
import io.github.shaonialife.carptocar.carplay.iap2.Iap2LinkEngine
import io.github.shaonialife.carptocar.carplay.iap2.Iap2MessageIds
import io.github.shaonialife.carptocar.carplay.iap2.Iap2NowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance
import io.github.shaonialife.carptocar.carplay.iap2.Iap2SubscriptionReplies
import io.github.shaonialife.carptocar.carplay.iap2.MfiLengthMemory
import io.github.shaonialife.carptocar.carplay.iap2.NmeaLocation
import io.github.shaonialife.carptocar.carplay.iap2.NowPlayingFireAndForgetOption
import io.github.shaonialife.carptocar.input.ConsumerKeys
import io.github.shaonialife.carptocar.util.DeviceIdentity
import io.github.shaonialife.carptocar.util.SessionTrace
import java.security.SecureRandom
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 事件通道上的虚拟 iAP2 链路（AirPlay 会话之上的「WiFi 隧道」），一条实现服务三种形态：
 *
 *  - **DiPlay（type-130 隧道）**：出站写隧道 TCP；链路协商用「回显先行」语义
 *    （对端引擎硬性期望，见 [Iap2LinkEngine.echoFirst]）；
 *  - **Audi MIB3（事件通道 + 控制通道 POST）**：真机时序（AADisplay 以 Frida 挂
 *    越狱 iPhone mediaserverd 抓包确认）——**屏幕流 SETUP 成功后由手机主动发一次
 *    DETECT（经控制通道 POST /command 的 iAPSendMessage）→ 车机回 SYN（事件通道）
 *    → 手机回 SYN|ACK（控制通道）**，随后控制会话整段重跑：0x1D00 → 0x1D01 →
 *    0x1D02+0xAA00 →（0xAA06 → 0xAA00）→ 0xAA02 挑战 20B → 0xAA03 → 0xAA05 →
 *    手机突发消息 → 应答车机订阅。**只回显空 ACK 的话 MIB3 约 10~12 秒整链拆除**
 *    （本仓库 2026-10-19 两轮实车日志 10.2s 复现，此前误判为心跳缺失）；
 *  - **旧事件形态 / 明文会话**：marker 一问一答回显（保持历史行为）。
 *
 * 车机→手机的链路字节统一从事件通道 iAPSendMessage 进来（[onCarBytes]）；
 * 手机→车机按形态分流（隧道 TCP / 控制通道 POST <-- 默认）。**方向不能对调**：
 * 出站写在事件通道上车机不读（Frida 结论；2026-10-20 Honda HFT 实测复现——
 * 出站改到事件通道后，车机 20 分钟内一条 FF5A 同步包都没回，只按 1Hz 重发 marker）。
 */
class VirtualIap2Link(
    private val log: (String) -> Unit,
    /** 事件通道 iAPSendMessage 出站（旧形态兜底）。 */
    private val sendEventIap: (ByteArray) -> Boolean,
    /** 控制通道 iAPSendMessage 出站（附带当前链路周期有效性谓词）。 */
    private val sendControlIap: (ByteArray, () -> Boolean) -> Unit,
    /** DiPlay type-130 隧道写入口（每次出站动态取用，可为 null）。 */
    private val tunnelWriter: () -> TunnelWriter?,
    /** 节拍线程存活条件（宿主控制连接未关）。 */
    private val alive: () -> Boolean,
    /** MFi 长度记忆的持久化上下文；null = 进程内记忆（单测）。 */
    private val mfiContext: Context? = null,
    /** 时钟（单测可注入）。 */
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    /**
     * 「正在播放」信息提供者（歌名/歌手/专辑/播放状态）。
     *
     * 0x5000（StartNowPlayingUpdates）订阅到达时调用：返回非 null 就发带真实歌名的
     * 0x5001 NowPlayingUpdate，否则退化为空态（车机存活前置）。由 SessionController
     * 注入（数据源 = CarLife 内置播放器经 0x10035 推来的歌名，见 CarLifeHijack）。
     */
    private val nowPlayingProvider: (() -> CarPlayNowPlaying?)? = null,
    /**
     * 当前通话状态提供者（iAP2 `CallState`：0=无通话、1=来电、2=拨出、3=通话中）。
     *
     * 0x4154（StartCallStateUpdates）订阅到达时用它回**真实值**。恒回 0 的后果不是
     * 「少一个功能」而是「车机认定这台手机永远不打电话」——通话时它不会切通话 UI，
     * 也不会把音频通路让给 telephony 档（2026-10-29 通话适配）。
     *
     * 由 SessionController 注入（数据源 = `AudioManager.mode`，见 `callStateOf`）。
     */
    private val callStateProvider: (() -> Int)? = null,
    /**
     * 封面字节提供者：入参是 `0x5001` 里声明的 `artworkId`，返回 JPEG/PNG 原始字节。
     *
     * 返回 null 表示「这张图取不到了」——那就只声明编号、不发起传输（车机封面位
     * 留空，不会卡住链路）。真正的传输在 session 12 上走 [Iap2ArtworkTransfer]。
     */
    private val artworkProvider: ((Int) -> ByteArray?)? = null,
    private val nowPlayingOverride: (() -> CarPlayNowPlaying?)? = null,
    /** 当前 AirPlay 会话是否已启用加密控制通道（明文 pre-HomeKit 会话为 false，不启用控制通道被动协商）。 */
    private val controlChannelEnabled: () -> Boolean = { true },
    /** 跨蓝牙/Wi-Fi 一致的设备 UUID 提供者（0x4E0C）；为 null 时退回随机 UUID（单测默认）。 */
    private val deviceUuidProvider: (() -> String?)? = null,
    /** 已确认的同首歌词在间奏时继续显示，由 /info 车型启用。 */
    private val holdLyricsDuringGaps: Boolean = false,
    /** 0x4E09 自报设备名提供者：按手机蓝牙名称走（null = 从 mfiContext 解析，纯 JVM 单测回退应用名）。 */
    private val deviceNameProvider: (() -> String?)? = null,
) {
    fun interface TunnelWriter {
        fun writeIapBytes(bytes: ByteArray): Boolean
    }

    private val lock = Any()

    /**
     * D1：宿主回调不在持 [lock] 时执行。
     *
     * provider 在进入锁之前取快照；媒体键/定位等回调先入队，出锁后由
     * [flushHostActions] 派发。这样交互只发生在「锁外 → 锁内」单方向，
     * 不会再出现持锁回调宿主、宿主再拿 `SessionController` 的 `@Synchronized` 锁的锁序反转。
     */
    private val pendingHostActions = ArrayDeque<() -> Unit>()
    private var snapshotNowPlaying: CarPlayNowPlaying? = null
    private var snapshotOverride: CarPlayNowPlaying? = null
    private var snapshotCallState: Int = IAP2_CALL_STATE_NONE
    private var snapshotArtworkId: Int = 0
    private var snapshotArtworkBytes: ByteArray? = null

    /** 在拿 [lock] 之前调用：provider 全部在这里读，锁内只读快照。 */
    private fun refreshHostSnapshots() {
        val override = runCatching { nowPlayingOverride?.invoke() }.getOrNull()
        val main = runCatching { nowPlayingProvider?.invoke() }.getOrNull()
        snapshotOverride = override
        snapshotNowPlaying = main
        snapshotCallState = readCallState()
        val id = override?.artworkId ?: main?.artworkId
        snapshotArtworkId = id ?: 0
        snapshotArtworkBytes = if (id != null) runCatching { artworkProvider?.invoke(id) }.getOrNull() else null
    }

    /** 在释放 [lock] 之后调用：把锁内收集到的宿主回调派发出去。 */
    private fun flushHostActions() {
        while (true) {
            val action =
                synchronized(lock) {
                    if (pendingHostActions.isEmpty()) null else pendingHostActions.removeFirst()
                } ?: return
            runCatching { action() }
        }
    }

    /** 链路周期：重启或关闭后，排队中的旧周期控制通道发送与应答一律丢弃。 */
    @Volatile
    private var epoch = 0L

    @Volatile
    private var linkClosed = false
    private val engine = Iap2LinkEngine(reliableTransport = true, declaredWindow = 32)
    private var parser = Iap2Csm.Parser()
    private var frameCount = 0
    private var started = false

    // ---- DiPlay 隧道路径状态 ----
    private var tunnelCsmStarted = false
    private var tunnelIdentified = false

    /** 同步回显待投递（隧道门闸：回显真正写进隧道 TCP 后才允许发 0x1D00）。 */
    private var pendingEchoFlush = false
    private var tunnelEchoDelivered = false

    // ---- MIB3 路径状态 ----
    private var mib3Armed = false
    private var pendingDeferredArmAtMs: Long? = null
    private var peerNegotiationSeen = false
    private var mib3DetectAttempts = 0
    private var pacerThread: Thread? = null
    private var mib3SynAckQueued = false
    private var mib3CsmStarted = false
    private var mib3Identified = false
    private var mib3AuthStage = 0
    private var mib3WirelessSessionId: String? = null
    private var peerDetectCount = 0
    private var lastDetectResponseAtMs: Long? = null

    // ---- 0x5000 订阅后的周期补推（歌名晚于订阅到达时唯一能自愈的路径）----
    /** 车机是否订阅过 0x5000；没订阅不主动推 0x5001，避免改变既有会话形态。 */
    private var nowPlayingSubscribed = false
    private var nowPlayingOverrideSubscribed = false
    private var callStateSubscribed = false
    private var deferredPowerUpdates = false
    // Each pre-auth subscription replaces its prior request; route subscriptions are per component.
    private val deferredSubscriptions = linkedMapOf<Int, Iap2Csm.Frame>()
    private val deferredRouteComponents = linkedSetOf<Int>()

    /** 上次实际发出的 0x5001 内容键；订阅应答 / 事件补推 / 周期补推三条路径共用。 */
    private var lastPushedNowPlayingKey: String? = null

    /** 上次周期查询时刻（[nowMillis] 时钟）；0 = 还没查过。 */
    private var lastNowPlayingPollMs = 0L

    /**
     * 车机 `0x5000` 订阅里点名的字段：组号 → 字段 ID 集合。
     *
     * 空 = 没解析到掩码（旧接收端发空订阅体）。此时 `0x5001` 只发原本那九项，
     * 报文字节与旧版完全一致——已跑通车型一个字节都不变。
     */
    private var requestedNowPlayingFields: Map<Int, Set<Int>> = emptyMap()

    /** 歌词分阶段的当前曲目：歌名/歌手先亮相，满 [LYRIC_TITLE_HOLD_MILLIS] 再让歌词上位。 */
    private data class LyricStage(
        val title: String,
        val artist: String?,
        val packageName: String?,
        val firstSeenAtMs: Long,
        val line: String? = null,
        val album: String? = null,
        val durationMs: Int = 0,
        val itemId: Long? = null,
        val holdingLine: Boolean = false,
    )

    private var lyricStage: LyricStage? = null

    // ---- 封面文件传输（session 12）状态 ----
    /** 正在传的封面 id；0 = 没有在传。 */
    private var artworkPendingId = 0
    private var artworkPendingIsNavigation = false
    private var navigationArtworkUnavailable = false

    /** 正在传的封面字节 —— 等车机回 START 之后才按块发出去。 */
    private var artworkPendingBytes: ByteArray? = null

    /** 已传完或被拒的封面 id：同一张图不重传（车机自己也会用缓存 id 直接回 SUCCESS）。 */
    private var artworkDeliveredId = 0

    /**
     * 车机主动 CANCEL 过的封面 id：此后的 0x5001 不再宣告该编号。
     *
     * 按 id 记账而不是全局关掉封面：这一张车机不要了，下一首的新 id 照常可传。
     */
    private val cancelledArtworkIds = mutableSetOf<Int>()

    /**
     * `SETUP` 发出的时刻（[nowMillis] 时钟）；0 = 当前没有待确认的传输。
     *
     * 用途：车机**既不 START 也不 FAILURE** 时（奥迪 MIB3 就是这样），必须有个兜底判断，
     * 否则每一帧 0x5001 都在替它挂一张永远不来的图。超时只作废当前 id，不再全局拉黑。
     */
    private var artworkSetupAtMs = 0L

    /**
     * 传输开始时刻（`FT_START` 到达时重置），用于总超时。
     *
     * 旧实现只有 `artworkSetupAtMs`，收到 START 就清零，于是 SUCCESS 永远不来时
     * 没有任何兜底——分块发完就再没人管这张图（2026-11-28 深审）。
     */
    private var artworkTotalStartedAtMs = 0L

    /** 「接收方发起」形态下已记过一行「还在等车机要图」，别每拍刷屏。 */
    private var artworkWaitLogged = false

    // ---- 封面协议 v2（默认关，见 ArtworkProtocolOption） ----
    /** 15ms 分片泵的当前任务；只在 v2 开关下非空。 */
    private var activeArtworkPump: ArtworkPump? = null
    private var artworkPumpThread: Thread? = null
    private var artworkPaused = false
    private var artworkHeartbeatAtMs = 0L

    private class ArtworkPump(
        val id: Int,
        val session: Int,
        val chunks: List<ByteArray>,
    ) {
        val cancelled = AtomicBoolean(false)
        var index: Int = 0
        var paused: Boolean = false
    }

    /**
     * 事件通道链路模式（2026-10-20 Honda HFT 实测新增）。
     *
     * 车机在**事件通道**上以发起方姿态反复发 SYN marker（`FF 55 02 00 EE 10`，
     * 每秒一次、连续上百次），等的是我们对它回一个 marker 才会继续发同步包。
     * 而 [armMib3] 的 detect 走的是**控制通道**——车机看不到，于是永远重发。
     *
     * 连续第 [EVENT_LINK_MARKER_THRESHOLD] 个 marker 起判定它确实在等回应，
     * 切到本模式：出入站都走事件通道，marker 应答 + 同步包协商即可建链。
     * 链路建立后车机才会发 0x5000（NowPlaying 订阅）、0x6800（StartHID）、
     * 0x6802（HID 报告 = 方向盘/面板媒体键）——切歌按键的载体就在这里。
     */
    private var eventLinkArmed = false
    private var eventCsmStarted = false

    /**
     * 控制通道协商轮次（2026-10-20 Honda HFT 定案后新增）。
     *
     * 车机的 marker 从**事件通道入站**，但它的 iAP2 栈只从**控制通道**（RTSP
     * POST /command 的 iAPSendMessage）读我们发的字节——项目原有 Frida 结论就写着
     * 「写在事件通道上时车机根本不读」。r5/r6 把出站也挪到事件通道后，车机连一条
     * FF5A 同步包都不回、1Hz 重发 marker 到天亮，正是这一条被踩中。
     *
     * 现在出站回归控制通道：每轮 [armMib3] / [restartControlNegotiation] 发一次
     * 「marker + 本表会话表」，引擎内部按 500ms/1s 重发；[CONTROL_SYN_ROUND_MILLIS]
     * 无进展就进入下一轮，最多 [MAX_CONTROL_SYN_ROUNDS] 轮，之后停在 NEGOTIATING
     * 静默等待（不再打点，避免把车机栈刷懵）。
     */
    private var controlSynRounds = 0
    private var controlSynRoundStartedAtMs = 0L
    private var controlSynGaveUp = false

    /** 未处理的控制会话消息计数（媒体键排查的观测点，见 [maybeRespondControlCsmLocked]）。 */
    private var unknownCsmIds = 0

    /** 上一次记录过的链路状态（只在对日志里出现一次状态迁移）。 */
    private var lastLinkState = Iap2LinkEngine.State.IDLE
    /** 逐帧摘要日志计数（每方向每链路周期；SYN/EAK/RST/裸ACK 始终记录）。 */
    private var rxFrameLogs = 0
    private var txFrameLogs = 0

    // ---- 车机 HID 媒体键（0x6802）状态 ----
    /** 上一次报文里按下的 Usage 集合（用于判定「新按下」，松开后自动清空）。 */
    private var lastHidUsages: Set<Int> = emptySet()

    /** 当前这批按键的起始时刻（连续同一按键超过 [HID_HOLD_REPEAT_MILLIS] 才允许连发）。 */
    private var hidHoldStartedAtMs = 0L

    /** 已打印的参数明细帧数（只打前几帧，之后按需打动作）。 */
    private var hidReportFrames = 0

    // ---- MIB3 隧道 MFi 挑战（按车机持久化记忆；与蓝牙链路**独立记**——同一台车
    // 两条链路的认证后端可能不同，实测 MMI 0000 蓝牙认 32B 而 Frida 隧道是 20B） ----
    private var mfiIdentity: String? = null
    private var mfiMemory = MfiLengthMemory.Entry()
    private var mfiOrder: List<Int> = emptyList()
    private var mfiPosition = -1
    private var mfiCurrentLength = 0
    private var mfiWindowMillis = 0L
    private var mfiChallengeSentAtMs = 0L
    private var mfiFinished = false

    /** 车机证书公钥是 ECDSA P-256（AuthV3）：冷启动基线改为 32B 优先。 */
    private var mfiEcdsa = false

    /**
     * 从 0xAA01 证书识别出的首选挑战长度（协议核 OID 规则或参数总长兜底，见 [io.github.shaonialife.carptocar.carplay.iap2.MfiCertificateLength]）。
     * null = 未识别 → 沿用原「ECDSA 基线 + 车机记忆 + 逐档试探」；非 null 也只插队首，失败照原顺序退。
     */
    private var mfiRecognizedLength: Int? = null

    /** 证书 X.509 Apple 扩展 OID 明确认证的挑战长度（不含参数总长粗判兜底）；链路意外重置时不得将其记为硬拒绝。 */
    private var mfiOidRecognizedLength: Int? = null
    private var mfiChallengePending = false

    /**
     * iAP2 控制会话是否真正就绪：链路进入 NORMAL **且** MFi 挑战已应答完。
     *
     * 4580（AUDI 3810 / DELPHI MIB3）的 HMI 判定链（固件 `CDeviceDetection`
     * → `CCarPlayTestController`）要等 `required IAP2 information` 齐了才激活
     * CarPlay；在那之前收到的 RECORD 会被当成「会话还没起来」。
     * 屏幕激活必须排在这之后（见 `SessionController` 的 MIB3 二次激活）。
     */
    val controlSessionReady: Boolean
        get() = synchronized(lock) { !linkClosed && engine.state == Iap2LinkEngine.State.NORMAL && mfiFinished }

    private fun businessReadyLocked(): Boolean = !linkClosed && mfiFinished

    init {
        engine.onSynchronizationEchoSent = { pendingEchoFlush = true }
        engine.onPeerDetect = { handlePeerDetectLocked() }
        registerLinkDiagnostics()
        // 封面文件传输（session 12）：车机在 START 时说「可以发」，收到数据后回 SUCCESS。
        // 链路确认不依赖回调；这里把已确认的文件数据交给封面状态机。
        engine.onFileTransferData = { bytes ->
            synchronized(lock) { handleFileTransferLocked(bytes) }
        }
        // 非 DETECT 的握手应答（车机侧 sendLackOfBackwardCompatibility 就在这一族）：
        // 旧实现把它当杂字节丢掉，日志里只剩「协商无进展」，只能等预算耗尽。
        engine.onPeerHandshake = { handshake ->
            log(
                "IAPLINK: 对端握手应答（非 DETECT）raw=${handshake.hex()} " +
                    "载荷长度=${handshake.declaredPayloadLength}（累计 ${engine.peerHandshakeRejections} 次）",
            )
        }
        synchronized(lock) {
            ensurePacerLocked()
        }
    }

    private fun ensurePacerLocked() {
        if (linkClosed || pacerThread != null || !alive()) return
        val thread =
            Thread(
                {
                    try {
                        while (alive() && !linkClosed) {
                            try {
                                Thread.sleep(200)
                            } catch (_: InterruptedException) {
                                return@Thread
                            }
                            refreshHostSnapshots()
                            synchronized(lock) {
                                if (linkClosed) return@Thread
                                engine.advanceTime(nowMillis())
                                drainLocked()
                            }
                            flushHostActions()
                        }
                    } finally {
                        synchronized(lock) {
                            if (pacerThread === Thread.currentThread()) {
                                pacerThread = null
                            }
                        }
                    }
                },
                "iap-link-pacer",
            ).apply {
                isDaemon = true
            }
        pacerThread = thread
        thread.start()
    }

    private fun epochPredicate(): (() -> Boolean)? {
        if (linkClosed) return null
        val current = epoch
        return { !linkClosed && epoch == current }
    }

    /** 使异步排队中的控制通道写与应答立即失效；若对端在 MFi 挑战期间拆链则同步记录硬拒绝。 */
    fun close() {
        val wasOpen = !linkClosed
        linkClosed = true
        val pacer =
            synchronized(lock) {
                pendingDeferredArmAtMs = null
                cancelArtworkPumpLocked()
                resetMfiLocked(interrupted = wasOpen && !alive())
                pacerThread.also { pacerThread = null }
            }
        pacer?.interrupt()
    }

    /** 事件形态启动：服务端待命（收到 marker 回 marker，等车机 SYN）。 */
    fun begin() {
        synchronized(lock) {
            ensurePacerLocked()
            if (started) return
            started = true
            engine.enterNegotiating()
        }
    }

    /**
     * MIB3 布防：主动向**控制通道**发一次 DETECT，兼容等待手机首发 DETECT 的接收端。
     * 注意这里**只发裸 marker**：时序是「对端回 SYN → 本端回 SYN|ACK」，
     * 提前把会话表拍过去反而会打乱状态机；对端若反复重发 marker，才由
     * [startControlRoundLocked] 升级成「marker + 本表会话表」并重试。
     */
    fun armMib3() {
        synchronized(lock) {
            pendingDeferredArmAtMs = null
            ensurePacerLocked()
            armMib3Locked()
        }
    }

    /**
     * 被动优先布防：在 `RECORD` 后先留出 [delayMs] 窗口等待主动发 DETECT/SYN 的接收端自行建链；
     * 仅当窗口到期仍未收到任何对端协商字节且链路尚未进入 NORMAL 时，才主动经控制通道补发一次 DETECT
     * （兼容依赖手机首发 DETECT 的接收端），避免 0ms 抢发与对端主动协商撞车。
     */
    fun scheduleMib3Arm(delayMs: Long = PASSIVE_PEER_GRACE_MS) {
        synchronized(lock) {
            if (linkClosed || !controlChannelEnabled() || tunnelWriter() != null) return
            ensurePacerLocked()
            begin()
            if (peerNegotiationSeen || mib3DetectAttempts > 0 || mib3Armed || engine.state == Iap2LinkEngine.State.NORMAL) {
                pendingDeferredArmAtMs = null
                return
            }
            val clampedDelay = delayMs.coerceAtLeast(0L)
            val target = nowMillis() + clampedDelay
            val existing = pendingDeferredArmAtMs
            if (existing == null || target < existing) {
                pendingDeferredArmAtMs = target
            }
            if (clampedDelay == 0L) {
                maybeFireDeferredArmLocked()
            }
        }
    }

    private fun maybeFireDeferredArmLocked() {
        val deadline = pendingDeferredArmAtMs ?: return
        if (nowMillis() < deadline) return
        pendingDeferredArmAtMs = null
        if (linkClosed || !controlChannelEnabled() || tunnelWriter() != null) return
        if (peerNegotiationSeen || engine.state == Iap2LinkEngine.State.NORMAL) return
        if (mib3DetectAttempts >= MIB3_DETECT_MAX_ATTEMPTS) return
        armMib3Locked(allowRetry = true)
    }

    private fun armMib3Locked(allowRetry: Boolean = false) {
        val isCurrentEpoch = epochPredicate() ?: return
        begin()
        // 已识别到对端发起的 DETECT/SYN 或链路已进入 NORMAL：无需再主动发 DETECT 干扰协商。
        if (peerNegotiationSeen || engine.state == Iap2LinkEngine.State.NORMAL) {
            if (!mib3Armed && tunnelWriter() == null && controlChannelEnabled()) {
                mib3Armed = true
            }
            pendingDeferredArmAtMs = null
            return
        }
        if (!allowRetry && mib3Armed) return
        if (mib3DetectAttempts >= MIB3_DETECT_MAX_ATTEMPTS) return
        mib3Armed = true
        mib3DetectAttempts++
        sendControlIap(Iap2LinkEngine.MARKER, isCurrentEpoch)
        log(
            "IAPLINK: MIB3 detect 已发（第 $mib3DetectAttempts/$MIB3_DETECT_MAX_ATTEMPTS 次，" +
                "控制通道 iAPSendMessage）——等待车机 SYN",
        )
        if (allowRetry && mib3DetectAttempts < MIB3_DETECT_MAX_ATTEMPTS) {
            pendingDeferredArmAtMs = nowMillis() + MIB3_DETECT_RETRY_DELAYS_MS[mib3DetectAttempts - 1]
        }
    }

    /**
     * 主动推送一次 0x5001 NowPlayingUpdate（歌名变化时由宿主调用）。
     *
     * 车机只在订阅（0x5000）时收到一次 0x5001；而歌名是用户开始播放音乐后才经
     * CarLife 0x10035 到达的——若订阅先于歌名，就会停在空态。所以歌名就绪后必须
     * 由外部主动补推一次。链路尚未建立（MIB3 未识别）时静默忽略。
     */
    /**
     * @param quiet 播放位置逐秒补推：照常发包，但不刷日志（否则每秒一行）。
     * @param lyricOnly 只在「有已校验歌词行」时才发：宿主发现歌名没变、仅歌词推进时走这条，
     *   源里没有歌词则静默返回，不产生多余帧。
     * @return 是否真的发出了一帧（链路未识别 / 无内容 / 被去重时为 false）。 */
    fun pushNowPlaying(
        quiet: Boolean = false,
        lyricOnly: Boolean = false,
    ): Boolean {
        refreshHostSnapshots()
        synchronized(lock) {
            if (!businessReadyLocked() || (!mib3Identified && !tunnelIdentified)) return false
            if (!nowPlayingSubscribed &&
                AccessoryDeclaration.declaresSend(Iap2MessageIds.START_NOW_PLAYING_UPDATES) == true
            ) {
                return false
            }
            val nowPlaying = displayNowPlaying() ?: return false
            if (lyricOnly && nowPlaying.lyricTrack?.line.isNullOrBlank()) return false
            if (!sendNowPlayingLocked(nowPlaying)) return false
            if (!quiet) {
                log(
                    "IAPLINK: 主动补推 0x5001（歌名=${nowPlaying.title ?: "?"}" +
                        " 歌手=${nowPlaying.artist ?: "?"}）",
                )
            }
            return true
        }
    }

    /**
     * 0x5001 内容键：**排除 elapsedMs**（播放进度每拍都在变，算进去等于每 1.5s 重推一次）。
     *
     * 只要歌名/歌手/专辑/来源/状态/时长/播放模式任一变化就认为该重推；逐行歌词被
     * 某些播放器写进 title，也属于「内容变化」，与宿主 `pushNowPlayingAll` 的
     * `title|artist` 去重语义一致。
     */
    internal fun nowPlayingKey(np: CarPlayNowPlaying): String =
        listOf(
            np.title,
            np.artist,
            np.album,
            np.appName,
            np.status,
            np.durationMs,
            np.shuffleMode,
            np.repeatMode,
            // 封面编号也算内容：歌名不变但从「无封面」变成「有封面」时，
            // 不带它的 key 会让这次变化被去重吞掉，仪表永远停在占位图。
            np.artworkId,
        ).joinToString("|")

    /**
     * 车机订阅 0x5000 之后，按 [NOW_PLAYING_POLL_MILLIS] 周期主动查一次歌名。
     *
     * 存在的理由：0x5000 应答是**一次性**的，空态之后车机不会再来问；而补推原本
     * 完全依赖 MediaSession / CarLife 的**变化事件**。若歌名先于订阅就存在（音乐
     * 早就在放），或通知监听器晚绑定（vivo Android 17 上 requestRebind 常不生效），
     * 就再也不会有事件 → 仪表永久空白，且手机侧日志一条错误都没有。
     *
     * 这里只查不猜：provider 返回 null 就静默等下一拍，绝不伪造歌名；内容键与
     * 上次发出的一致也不重发。挂在既有 200ms 节拍上，不新增线程、不额外唤醒。
     */
    private fun maybePollNowPlayingLocked() {
        if (!businessReadyLocked() || !nowPlayingSubscribed || (!mib3Identified && !tunnelIdentified)) return
        val now = nowMillis()
        if (lastNowPlayingPollMs != 0L && now - lastNowPlayingPollMs < NOW_PLAYING_POLL_MILLIS) return
        lastNowPlayingPollMs = now
        val np = displayNowPlaying() ?: return
        if (!sendNowPlayingLocked(np, onlyIfChanged = true)) return
        log(
            "IAPLINK: 0x5000 订阅后周期补推 0x5001（歌名=${np.title ?: "?"}" +
                " 歌手=${np.artist ?: "?"} 状态=${np.status}）",
        )
    }

    /**
     * 外部（CarLife 0x10030 到达时）主动推导航引导。
     *
     * 不在这里判断订阅：判断放在 [Iap2RouteGuidance.nextFramesFor]，它对每条链路
     * 各自记账，避免业务层用「当前客户端是否存在」误判成车机已订阅。
     */
    fun pushRouteGuidance() {
        synchronized(lock) { maybePushRouteGuidanceLocked() }
    }

    /**
     * 导航心跳：只重发最近一帧 0x5201，刷新 DiPlay 的 30s 陈旧计时器。
     * 与 [pushRouteGuidance] 分开，避免把同一版 0x5202 maneuver 反复刷给车机。
     */
    fun pushRouteGuidanceHeartbeat() {
        synchronized(lock) {
            if (!businessReadyLocked() || (!mib3Identified && !tunnelIdentified)) return
            if (AccessoryDeclaration.acceptsRouteGuidance() == false) return
            for (frame in Iap2RouteGuidance.nextHeartbeatsFor(Iap2RouteGuidance.Link.TUNNEL)) {
                sendCsmLocked(frame.first, frame.second)
                log("IAPLINK: 心跳 0x5201（${frame.second.size}B，刷新 DiPlay 30s 导航超时）")
            }
        }
    }

    /** 把尚未发过的 0x5201/0x5202 帧推给已订阅链路；挂在 200ms 节拍上，不新增线程。 */
    private fun maybePushRouteGuidanceLocked() {
        if (!businessReadyLocked() || (!mib3Identified && !tunnelIdentified)) return
        if (AccessoryDeclaration.acceptsRouteGuidance() == false) return
        val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
        for ((messageId, body) in frames) {
            sendCsmLocked(messageId, body)
            log("IAPLINK: 主动推 0x${messageId.toString(16)}（${body.size}B，CarLife 导航引导）")
        }
    }

    /**
     * 通话状态变化时主动补推 0x4155。
     *
     * 调用时机有讲究（[SessionController.switchAudioScene] 负责顺序）：**先把 telephony
     * 音频档 SETUP 好，再推状态**。车机收到「通话中」会立刻把音频路由切到通话通路，
     * 此时若通话流还没建，它切过去只能拿到一条空的媒体流——「车机显示通话中却没有声音」
     * 正是这个顺序错的典型症状。
     */
    fun pushCallState() {
        // 快照必须在拿锁之前刷新：provider 会回调宿主，锁内回调会造成锁序反转。
        // 不刷新就会拿上一轮的值——「挂断后推的还是通话中」正是这么来的。
        val state = readCallState()
        synchronized(lock) {
            if (!businessReadyLocked() || (!mib3Identified && !tunnelIdentified)) return
            if (!callStateSubscribed &&
                (tunnelIdentified || AccessoryDeclaration.declaresSend(Iap2MessageIds.START_CALL_STATE_UPDATES) == true)
            ) {
                return
            }
            sendCallStateLocked(state)
            log("IAPLINK: 主动补推 0x4155（通话状态=$state）")
        }
    }

    /** 当前通话状态（provider 缺省或越界一律回「无通话」，绝不发未知值给车机）。 */
    private fun readCallState(): Int =
        runCatching { callStateProvider?.invoke() ?: IAP2_CALL_STATE_NONE }
            .getOrDefault(IAP2_CALL_STATE_NONE)
            .coerceIn(IAP2_CALL_STATE_NONE, IAP2_CALL_STATE_ACTIVE)

    /** 发一条 0x4155（订阅应答与主动补推共用，保证两条路径的参数形态完全一致）。 */
    private fun sendCallStateLocked(state: Int) {
        sendCsmLocked(CALL_STATE_UPDATE, Iap2Csm.param(CALL_STATE_PARAM, byteArrayOf(state.toByte())))
    }

    /**
     * 开一轮控制通道协商：marker + 本表同步包（会话 10/11/12），刷新引擎重发节拍。
     */
    private fun startControlRoundLocked(reason: String) {
        val now = nowMillis()
        controlSynRounds++
        controlSynRoundStartedAtMs = now
        engine.initiate(now)
        log(
            "IAPLINK: 控制通道 marker + 本表同步包（第 $controlSynRounds/$MAX_CONTROL_SYN_ROUNDS 轮，$reason）" +
                "——等车机同步包（FF5A）",
        )
    }

    /** 由链路引擎解析出的完整 DETECT 触发，不受单次传输包切分边界影响。 */
    private fun handlePeerDetectLocked() {
        if (!mib3Armed && tunnelWriter() == null) {
            // 明文 pre-HomeKit 会话无加密控制通道 iAP2 语义，不回应预布防前的 marker；
            // 加密无线 CarPlay 会话在事件通道打开后即被动就绪，车机发 DETECT 时直接进入控制通道协商。
            if (!controlChannelEnabled()) return
            mib3Armed = true
            log("IAPLINK: 收到车机主动 DETECT，被动进入控制通道协商")
        }
        peerNegotiationSeen = true
        pendingDeferredArmAtMs = null
        if (engine.state == Iap2LinkEngine.State.NORMAL) {
            if (linkClosed) return
            epoch++
            engine.restartResponder()
            parser = Iap2Csm.Parser()
            resetMfiLocked(interrupted = true)
            tunnelCsmStarted = false
            tunnelIdentified = false
            tunnelEchoDelivered = false
            pendingEchoFlush = false
            mib3SynAckQueued = false
            mib3CsmStarted = false
            mib3Identified = false
            mib3WirelessSessionId = null
            eventCsmStarted = false
            eventLinkArmed = false
            // 新链路 = 新的文件传输上下文：编号、待确认状态、已交付记录全部作废，
            // 否则第一首歌会拿着上一条链路的 id 让车机走缓存，封面永远不来。
            artworkPendingId = 0
            artworkPendingBytes = null
            artworkDeliveredId = 0
            cancelledArtworkIds.clear()
            cancelArtworkPumpLocked()
            artworkSetupAtMs = 0L
            artworkTotalStartedAtMs = 0L
            artworkHeartbeatAtMs = 0L
            nowPlayingSubscribed = false
            nowPlayingOverrideSubscribed = false
            callStateSubscribed = false
            artworkPendingIsNavigation = false
            navigationArtworkUnavailable = false
            artworkWaitLogged = false
            lastPushedNowPlayingKey = null
            lastNowPlayingPollMs = 0L
            requestedNowPlayingFields = emptyMap()
            lyricStage = null
            // 导航订阅是链路级状态：对端重发 DETECT 后必须重收 0x5200 才再推
            Iap2RouteGuidance.onUnsubscribe(Iap2RouteGuidance.Link.TUNNEL)
            lastHidUsages = emptySet()
            hidDescriptor = null
            peerDetectCount = 0
            lastDetectResponseAtMs = null
            rxFrameLogs = 0
            txFrameLogs = 0
            log("IAPLINK: 对端重发 DETECT 重启链路——旧识别与认证状态已作废")
        }
        val now = nowMillis()
        val previous = lastDetectResponseAtMs
        if (previous != null && now - previous < DETECT_RESPONSE_INTERVAL_MS) return
        lastDetectResponseAtMs = now
        peerDetectCount++
        if (tunnelWriter() != null) {
            engine.respondToDetect()
            return
        }
        // 车机反复发 SYN marker = 它还没拿到我们的会话表。链路字节**必须**走
        // 控制通道（事件通道它不读），所以这里不是换通道，而是按轮次重开协商。
        when {
            !eventLinkArmed &&
                peerDetectCount >= EVENT_LINK_MARKER_THRESHOLD &&
                !controlSynGaveUp &&
                controlSynRounds < MAX_CONTROL_SYN_ROUNDS -> {
                eventLinkArmed = true
                startControlRoundLocked("对端连续发 DETECT 未带 SYN")
            }
            eventLinkArmed &&
                !controlSynGaveUp &&
                now - controlSynRoundStartedAtMs >= CONTROL_SYN_ROUND_MILLIS &&
                controlSynRounds < MAX_CONTROL_SYN_ROUNDS -> {
                startControlRoundLocked("对端仍在重发 DETECT")
            }
            else -> engine.respondToDetect()
        }
    }

    /** 车机链路字节流入口（支持半包/粘包及控制通道应答内嵌链路帧）。 */
    fun onCarBytes(
        bytes: ByteArray,
        isCurrentEpoch: (() -> Boolean)? = null,
    ) {
        refreshHostSnapshots()
        synchronized(lock) {
            if (linkClosed || isCurrentEpoch?.invoke() == false) return
            ensurePacerLocked()
            if (!started && bytes.isNotEmpty() && tunnelWriter() == null && controlChannelEnabled()) {
                begin()
            }
            // A5（增强开关）：裸 0x4040 CSM 隧道形态——链路引擎只认 FF5A/FF55，
            // 喂进去会被逐字节丢弃。旁路到 CSM 解析器，同时关闭封面传输：
            // 这种形态没有协商出 File Transfer Session，宣告编号只会让车机一直等图。
            if (AirPlayTransportOption.enhanced &&
                bytes.size >= 2 &&
                bytes[0] == 0x40.toByte() &&
                bytes[1] == 0x40.toByte()
            ) {
                Iap2ArtworkSupport.markUnsupported("裸 0x4040 CSM 隧道形态，无文件传输会话")
                val pending = artworkPendingId
                if (pending != 0) {
                    engine.dropArtworkTransfer(pending)
                    cancelArtworkPumpLocked()
                    artworkPendingId = 0
                    artworkPendingBytes = null
                    artworkSetupAtMs = 0L
                    artworkTotalStartedAtMs = 0L
                }
                log("IAPLINK: 检测到裸 0x4040 CSM 隧道——旁路链路层，封面传输已关闭")
                handleFrameLocked(bytes)
                drainLocked()
                // D1：只退出锁块，宿主回调交给锁外的 flushHostActions() 派发
                return@synchronized
            }
            // type-130 隧道存在时切换「回显先行」协商语义（对端引擎硬性期望）
            engine.echoFirst = tunnelWriter() != null
            engine.feed(bytes, nowMillis())
            if (engine.peerSynchronization != null || engine.state == Iap2LinkEngine.State.NORMAL) {
                peerNegotiationSeen = true
                pendingDeferredArmAtMs = null
                if (!mib3Armed && tunnelWriter() == null && controlChannelEnabled()) {
                    mib3Armed = true
                    log("IAPLINK: 收到车机主动 SYN，被动进入控制通道协商")
                }
            }
            drainLocked()
        }
        flushHostActions()
    }

    /**
     * 引擎出站字节落盘：SYN|ACK 真正投递到对应通道后才允许启动 CSM——
     * 对端引擎未见到 SYN|ACK 前收到裸 ACK 会直接 die（DiPlay 实测）。
     *
     * **分工是固定的**：车机的链路字节从事件通道 `iAPSendMessage` **入站**，我们的
     * 出站字节只能写控制通道——写在事件通道上时车机不读（Frida 结论，2026-10-20
     * Honda HFT 再次实测：出站挪到事件通道后，车机 20 分钟里一条 FF5A 都没回）。
     */
    private fun flushOutputLocked() {
        val isCurrentEpoch = epochPredicate() ?: return
        val tunnel = tunnelWriter()
        var echoDelivered = false
        while (true) {
            if (!isCurrentEpoch()) return
            val frame = engine.pollOutputFrame() ?: break
            val delivered =
                when {
                    tunnel != null -> tunnel.writeIapBytes(frame)
                    mib3Armed || eventLinkArmed -> {
                        sendControlIap(frame, isCurrentEpoch)
                        true
                    }
                    else -> sendEventIap(frame)
                }
            if (pendingEchoFlush &&
                frame.size >= Iap2LinkEngine.HEADER_BYTES &&
                frame[1] == 0x5A.toByte() &&
                (frame[4].toInt() and 0xC0) == 0xC0
            ) {
                echoDelivered = delivered
            }
        }
        if (!pendingEchoFlush || !echoDelivered) return
        pendingEchoFlush = false
        when {
            tunnel != null -> tunnelEchoDelivered = true
            mib3Armed || eventLinkArmed -> mib3SynAckQueued = true
        }
        log("IAPLINK: ✓ SYN|ACK 已排入控制会话帧之前出站")
    }

    private fun drainLocked() {
        while (true) {
            when (val event = engine.pollEvent()) {
                null -> break
                is Iap2LinkEngine.Event.Control ->
                    handleFrameLocked(event.bytes)

                is Iap2LinkEngine.Event.Dead -> {
                    epoch++
                    resetMfiLocked(interrupted = true)
                    // RST / 链路终止：引擎已清队列与 ACK 账本，这里同步清封面槽，
                    // 不等下一次 DETECT 重同步（否则残留 artworkPendingId 会挡住新歌）。
                    val pendingId = artworkPendingId
                    if (pendingId != 0) {
                        engine.dropArtworkTransfer(pendingId)
                        cancelArtworkPumpLocked()
                        artworkPendingId = 0
                        artworkPendingBytes = null
                        artworkSetupAtMs = 0L
                        artworkTotalStartedAtMs = 0L
                        artworkWaitLogged = false
                    }
                    cancelledArtworkIds.clear()
                    artworkDeliveredId = 0
                    lastPushedNowPlayingKey = null
                    log("IAPLINK: 虚拟链路终止 - ${event.reason ?: "EOF"}（封面状态已清）")
                    return
                }
            }
        }
        if (engine.state == Iap2LinkEngine.State.NEGOTIATING &&
            controlSynRounds > 0 &&
            nowMillis() - controlSynRoundStartedAtMs >= CONTROL_SYN_ROUND_MILLIS
        ) {
            engine.stopNegotiationRetries()
            if (controlSynRounds >= MAX_CONTROL_SYN_ROUNDS) controlSynGaveUp = true
        }
        noteLinkStateLocked()
        maybeFireDeferredArmLocked()
        // 先冲刷（回显必须先行送达对端），再启动 CSM；超时换档可能新排队帧，最后再冲一次
        flushOutputLocked()
        maybeStartControlCsmLocked()
        checkMfiTimeoutLocked()
        checkArtworkTimeoutLocked()
        // 订阅后的歌名补推要赶在同一次 flush 出去，否则要白等下一拍
        maybePollNowPlayingLocked()
        maybeSendArtworkHeartbeatLocked()
        // 导航引导是事件驱动的，挂在节拍上只为兜底：订阅先于诱导时的 0x5202 补发
        maybePushRouteGuidanceLocked()
        flushOutputLocked()
    }

    /** 链路状态迁移只在日志里出现一次（IDLE→NEGOTIATING→NORMAL 是按键通路是否打通的分水岭）。 */
    private fun noteLinkStateLocked() {
        val state = engine.state
        if (state == lastLinkState) return
        lastLinkState = state
        log("IAPLINK: 链路状态 → $state（NORMAL 才可能收到车机 0x6800/0x6802 媒体键）")
    }

    /** MFi 挑战静默超时：记入该车机的记忆并换下一档重试（节拍线程每 200ms 驱动一次）。 */
    private fun checkMfiTimeoutLocked() {
        val identity = mfiIdentity ?: return
        if (mfiFinished || mfiCurrentLength == 0) return
        if (nowMillis() - mfiChallengeSentAtMs < mfiWindowMillis) return
        val failed = mfiCurrentLength
        MfiLengthMemory.recordSilent(mfiContext, identity, failed)
        log("IAPLINK: 隧道 MFi ${failed}B 静默 ${mfiWindowMillis}ms——记入记忆，换下一档重试")
        mfiChallengePending = false
        mfiCurrentLength = 0
        startNextMfiChallengeLocked()
    }

    /**
     * 封面传输双超时看门狗（200ms 节拍驱动）。
     *
     * - **空闲超时** [ARTWORK_IDLE_TIMEOUT_MILLIS]：`SETUP` 发出后迟迟没有 `START`。
     * - **总超时** [ARTWORK_TOTAL_TIMEOUT_MILLIS]：`FT_START` 之后迟迟没有 `SUCCESS`。
     *   旧实现收到 START 就把 `artworkSetupAtMs` 清零，之后再无兜底，这一条是新增的。
     *
     * 两者都只作废**当前 id**（写进 [cancelledArtworkIds]，后续 0x5001 不再宣告），
     * 不再走 `Iap2ArtworkSupport.markUnsupported()` 的进程级全局拉黑——同一台车机
     * 下一首歌的新 id 必须照常可传（2026-11-28 深审结论）。
     *
     * 接收端主导形态（奥迪）停在 `AWAIT_START` 时豁免两条超时：真 iPhone 抓包里
     * 32.6s 宣告、49.2s 才传完（`iphone-ref-1015` §3.4），判死比慢一拍更糟。
     */
    private fun checkArtworkTimeoutLocked() {
        val id = artworkPendingId
        if (id == 0) return
        val now = nowMillis()
        val idleStart = artworkSetupAtMs
        if (idleStart != 0L && now - idleStart >= ARTWORK_IDLE_TIMEOUT_MILLIS) {
            if (engine.peerFileTransferSession == null) {
                if (!artworkWaitLogged) {
                    artworkWaitLogged = true
                    log(
                        "IAPLINK: 封面 id=$id 已等 ${now - idleStart}ms，车机还没在会话 ${engine.artworkSessionId} " +
                            "上要图——继续等（接收端主导形态豁免超时）",
                    )
                }
                return
            }
            failArtworkTransferLocked(id, "SETUP 后 ${now - idleStart}ms 没有 START")
            return
        }
        val totalStart = artworkTotalStartedAtMs
        if (totalStart != 0L && now - totalStart >= ARTWORK_TOTAL_TIMEOUT_MILLIS) {
            failArtworkTransferLocked(id, "START 后 ${now - totalStart}ms 没有 SUCCESS")
        }
    }

    /** 失败收尾：只作废这一张，撤回链路队列，后续新 id 不受影响。 */
    private fun failArtworkTransferLocked(id: Int, reason: String) {
        engine.dropArtworkTransfer(id)
        val navigation = artworkPendingIsNavigation
        clearPendingArtworkLocked()
        cancelledArtworkIds.add(id)
        artworkDeliveredId = id
        lastPushedNowPlayingKey = null
        if (navigation) {
            navigationArtworkUnavailable = true
            log("IAPLINK: 导航封面失败（$reason）——本链路改用文字指引")
        } else {
            log("IAPLINK: 封面 id=$id 失败（$reason）——只作废这一张，后续新 id 照常传")
        }
    }

    private fun clearPendingArtworkLocked() {
        cancelArtworkPumpLocked()
        artworkPendingId = 0
        artworkPendingIsNavigation = false
        artworkPendingBytes = null
        artworkSetupAtMs = 0L
        artworkTotalStartedAtMs = 0L
        artworkWaitLogged = false
    }

    /** 作废当前分片泵（切歌 / CANCEL / SUCCESS / FAILURE / 超时 / 链路重置）。 */
    private fun cancelArtworkPumpLocked() {
        activeArtworkPump?.cancelled?.set(true)
        activeArtworkPump = null
        artworkPaused = false
    }

    /** 15ms 分片泵：每次只在锁内做「取一片 + 入队」，sleep 在锁外，避免持锁等待。 */
    private fun runArtworkPump() {
        while (!linkClosed) {
            val pump = synchronized(lock) { activeArtworkPump }
            if (pump == null || pump.cancelled.get()) {
                Thread.sleep(15)
                continue
            }
            if (pump.paused) {
                Thread.sleep(15)
                continue
            }
            var windowHeld = false
            synchronized(lock) {
                if (activeArtworkPump !== pump || pump.cancelled.get()) return@synchronized
                if (!businessReadyLocked()) return@synchronized
                // 窗口满时退避 5ms，把控制帧（媒体键/0x5001）让出去；sleep 必须在锁外
                if (!engine.canSendFileNow()) {
                    windowHeld = true
                    return@synchronized
                }
                if (pump.index < pump.chunks.size) {
                    val chunk = pump.chunks[pump.index++]
                    engine.sendOnSession(
                        chunk,
                        pump.session,
                        nowMillis(),
                        awaitAck = false,
                        retransmitLimit = ARTWORK_RETRANSMIT_LIMIT,
                        dropWhenExhausted = true,
                    )
                }
            }
            Thread.sleep(if (windowHeld) 5L else 15L)
        }
    }

    private fun ensureArtworkPumpLocked() {
        if (artworkPumpThread != null) return
        val thread =
            Thread({ runArtworkPump() }, "iap-art-pump").apply { isDaemon = true }
        artworkPumpThread = thread
        thread.start()
    }

    /** 450ms 进度心跳：只发 playback 组，绝不带封面编号（v2 开关下才启用）。 */
    private fun maybeSendArtworkHeartbeatLocked() {
        if (!businessReadyLocked() || !ArtworkProtocolOption.enabled || !nowPlayingSubscribed) return
        if (!mib3Identified && !tunnelIdentified) return
        val np = displayNowPlaying() ?: return
        val now = nowMillis()
        if (artworkHeartbeatAtMs != 0L && now - artworkHeartbeatAtMs < ARTWORK_HEARTBEAT_MILLIS) return
        artworkHeartbeatAtMs = now
        sendRawCsmLocked(Iap2NowPlaying.encodeHeartbeat(np))
    }

    /**
     * 下一档 MFi 挑战（顺序=按车机记忆重排；冷启动基线 RSA 证书 20B 优先——Frida 真机值，ECDSA 证书 32B 优先）。
     * 全部档位无应答时与蓝牙路径同语义：跳过校验直接 0xAA05，由车机后续行为判定。
     */
    private fun startNextMfiChallengeLocked() {
        val identity = mfiIdentity ?: return
        if (mfiOrder.isEmpty()) {
            mfiMemory = MfiLengthMemory.load(mfiContext, identity)
            val baseline = MfiLengthMemory.orderAttempts(if (mfiEcdsa) TUNNEL_MFI_ECDSA_BASELINE else TUNNEL_MFI_BASELINE, mfiMemory)
            // Apple 扩展 OID 明确认证的长度优先放队首（可自愈外部断链误写入的旧 hardRejected 记忆）；
            // 参数总长兜底仅走 prefer（不覆盖已有记忆裁剪）。失败后原顺序照常回退。
            val oidLength = mfiOidRecognizedLength
            mfiOrder =
                if (oidLength != null) {
                    listOf(oidLength) + baseline.filter { it != oidLength }
                } else {
                    io.github.shaonialife.carptocar.carplay.iap2.MfiCertificateLength.prefer(baseline, mfiRecognizedLength)
                }
            log(
                "IAPLINK: 隧道 MFi 证书公钥=${if (mfiEcdsa) "ECDSA-P256" else "RSA/其他"}，" +
                    "车机记忆：${MfiLengthMemory.describe(mfiMemory)} → 本轮顺序 ${mfiOrder.joinToString("/")}B" +
                    if (mfiRecognizedLength != null) "（含证书识别首选）" else "",
            )
        }
        mfiPosition += 1
        if (mfiPosition >= mfiOrder.size) {
            log("IAPLINK: 隧道 MFi 挑战全部无应答——跳过校验直接 0xaa05（由车机后续行为判定）")
            finishMfiLocked(mib3 = true)
            return
        }
        mfiCurrentLength = mfiOrder[mfiPosition]
        val base = TUNNEL_MFI_WINDOWS[mfiCurrentLength] ?: TUNNEL_MFI_SILENT_WINDOW_MS
        mfiWindowMillis =
            if (mfiCurrentLength in mfiMemory.silent && mfiCurrentLength != mfiMemory.succeeded) {
                minOf(base, TUNNEL_MFI_SILENT_WINDOW_MS)
            } else {
                base
            }
        mfiChallengeSentAtMs = nowMillis()
        val challenge = ByteArray(mfiCurrentLength).also { SecureRandom().nextBytes(it) }
        sendCsmLocked(Iap2MessageIds.MFI_REQUEST_CHALLENGE, Iap2Csm.param(0, challenge))
        mfiChallengePending = true
        mib3AuthStage = 3
    }

    /** 挑战等待应答期间链路被对端重置/关闭：该长度记为硬拒绝（推翻可能误记的旧结论），并清空本轮 MFi 状态。 */
    private fun resetMfiLocked(interrupted: Boolean) {
        val identity = mfiIdentity
        if (interrupted && identity != null && !mfiFinished && mfiCurrentLength > 0) {
            if (mfiCurrentLength == mfiOidRecognizedLength) {
                log("IAPLINK: 隧道 MFi ${mfiCurrentLength}B 挑战期间链路中断——该长度由证书 Apple OID 明确认证，不记硬拒绝")
            } else {
                MfiLengthMemory.recordHardRejected(mfiContext, identity, mfiCurrentLength)
                log("IAPLINK: 隧道 MFi ${mfiCurrentLength}B 挑战期间链路中断——记入硬拒绝记忆")
            }
        }
        mfiIdentity = null
        mfiMemory = MfiLengthMemory.Entry()
        mfiOrder = emptyList()
        mfiPosition = -1
        mfiCurrentLength = 0
        mfiChallengePending = false
        mfiFinished = false
        deferredPowerUpdates = false
        deferredSubscriptions.clear()
        deferredRouteComponents.clear()
        mfiRecognizedLength = null
        mfiOidRecognizedLength = null
        mib3AuthStage = 0
    }

    private fun finishMfiLocked(mib3: Boolean) {
        mfiFinished = true
        sendCsmLocked(Iap2MessageIds.MFI_AUTHENTICATION_SUCCEEDED)
        if (mib3) {
            mib3AuthStage = 4
            sendMib3BurstLocked()
        } else {
            log("IAPLINK: 隧道 MFi 完成——等待对端订阅（随后其标记隧道就绪）")
        }
        if (deferredPowerUpdates) {
            deferredPowerUpdates = false
            sendPowerUpdatesLocked()
        }
        for (frame in deferredSubscriptions.values) {
            log("IAPLINK: MFi 完成，补办 0x${frame.messageId.toString(16)} 订阅")
            maybeRespondControlCsmLocked(frame)
        }
        deferredSubscriptions.clear()
        if (deferredRouteComponents.isNotEmpty()) {
            val body = deferredRouteComponents.fold(ByteArray(0)) { bytes, id -> bytes + Iap2Csm.u16(0, id) }
            deferredRouteComponents.clear()
            log("IAPLINK: MFi 完成，补办 0x5200 导航订阅")
            maybeRespondControlCsmLocked(Iap2Csm.Frame(Iap2MessageIds.START_ROUTE_GUIDANCE_UPDATES, body))
        }
    }

    /** Returns true for subscription messages consumed or coalesced before MFi completes. */
    private fun deferBusinessSubscriptionLocked(frame: Iap2Csm.Frame): Boolean {
        val ids = Iap2MessageIds
        when (frame.messageId) {
            ids.START_NOW_PLAYING_UPDATES, ids.START_CALL_STATE_UPDATES,
            ids.START_COMMUNICATIONS_UPDATES, ids.START_LIST_UPDATES,
            -> {
                if (deferredSubscriptions.put(frame.messageId, frame) == null) {
                    log("IAPLINK: 0x${frame.messageId.toString(16)} 订阅早于认证到达——延后应答")
                }
                return true
            }

            ids.START_ROUTE_GUIDANCE_UPDATES -> {
                val components = Iap2RouteGuidance.parseComponentIds(frame.body)
                    .ifEmpty { listOf(Iap2RouteGuidance.DEFAULT_COMPONENT_ID) }
                val wasEmpty = deferredRouteComponents.isEmpty()
                for (id in components) {
                    if (deferredRouteComponents.size == Iap2RouteGuidance.MAX_COMPONENTS_PER_LINK) break
                    deferredRouteComponents.add(id)
                }
                if (wasEmpty) log("IAPLINK: 0x5200 导航订阅早于认证到达——延后应答")
                return true
            }

            Iap2SubscriptionReplies.STOP_ROUTE_GUIDANCE_UPDATES -> {
                val previousSize = deferredRouteComponents.size
                val components = Iap2RouteGuidance.parseComponentIds(frame.body)
                if (components.isEmpty()) deferredRouteComponents.clear() else deferredRouteComponents.removeAll(components)
                if (deferredRouteComponents.size != previousSize) log("IAPLINK: 0x5203 取消认证前的挂起导航订阅")
                return true
            }
        }
        val startId =
            when (frame.messageId) {
                ids.STOP_NOW_PLAYING_UPDATES -> ids.START_NOW_PLAYING_UPDATES
                ids.STOP_CALL_STATE_UPDATES -> ids.START_CALL_STATE_UPDATES
                ids.STOP_COMMUNICATIONS_UPDATES -> ids.START_COMMUNICATIONS_UPDATES
                ids.STOP_LIST_UPDATES -> ids.START_LIST_UPDATES
                else -> return false
            }
        if (deferredSubscriptions.remove(startId) != null) {
            log("IAPLINK: 0x${frame.messageId.toString(16)} 取消认证前的挂起订阅")
        }
        return true
    }

    /**
     * 控制会话启动（隧道/MIB3 两形态）：链路 NORMAL 且 SYN|ACK 已投递后，主动发
     * 0x1D00 StartIdentification。缺此步时对端控制端 5 分钟窗口超时即拆掉整条链路
     * （DiPlay 2026-10-11 实测根因；MIB3 的拆除窗口短得多，~10s）。
     */
    private fun maybeStartControlCsmLocked() {
        if (engine.state != Iap2LinkEngine.State.NORMAL) return
        val onTunnel = tunnelWriter() != null
        if (onTunnel) {
            if (tunnelCsmStarted || !tunnelEchoDelivered) return
            tunnelCsmStarted = true
        } else if (eventLinkArmed) {
            // 车机发起方形态：出站走控制通道，只要已采纳对端会话表即可开工
            if (eventCsmStarted || engine.peerSynchronization == null) return
            eventCsmStarted = true
        } else {
            if (!mib3Armed || mib3CsmStarted || !mib3SynAckQueued) return
            mib3CsmStarted = true
        }
        sendCsmLocked(Iap2MessageIds.START_IDENTIFICATION)
    }

    private fun canSendCsmLocked(messageId: Int): Boolean {
        if (linkClosed) return false
        if (!mfiFinished) {
            when (messageId) {
                Iap2MessageIds.START_IDENTIFICATION,
                Iap2MessageIds.IDENTIFICATION_ACCEPTED,
                Iap2MessageIds.MFI_REQUEST_CERTIFICATE,
                Iap2MessageIds.MFI_REQUEST_CHALLENGE,
                -> Unit
                else -> return false
            }
        }
        return messageId < 0 || AccessoryDeclaration.noteSend(messageId, "tunnel", log)
    }

    private fun enqueueCsmLocked(frame: ByteArray, awaitAck: Boolean = true): Boolean {
        val limit = engine.maxPayloadBytes
        val ok = engine.sendControl(frame, nowMillis(), awaitAck = awaitAck)
        if (ok && frame.size > limit) {
            log("IAPLINK: CSM ${frame.size}B 按协商载荷上限 ${limit}B 分片")
        }
        return ok
    }

    /** 链路上的 CSM 发送（进入引擎 backlog，由引擎按发送窗口 flush）。 */
    private fun sendCsmLocked(
        messageId: Int,
        body: ByteArray = ByteArray(0),
    ) {
        // 与蓝牙侧同一把尺子：越权只记 WARN；0xA100/0xFFF0 按车机可收清单裁掉。
        if (!canSendCsmLocked(messageId)) return
        val frame = Iap2Csm.encode(messageId, body)
        val ok = enqueueCsmLocked(frame)
        log(
            "IAPLINK: 隧道 tx 0x${messageId.toString(16)} " +
                "(${Iap2MessageIds.nameOf(messageId)}) ${frame.size}B ok=$ok",
        )
        SessionTrace.csm(SessionTrace.Dir.TX, "tunnel", messageId, body, if (ok) "" else "send-failed")
    }

    /** 直接投递完整 CSM 帧（Frida 抓的逐字节常量，勿重新编码）。 */
    private fun sendRawCsmLocked(frame: ByteArray) {
        // 帧头：0..1 起始字、2..3 总长度、4..5 messageId、6.. body。
        // 旧实现从 2..3 取 ID（那是长度），日志里的「隧道 tx 0x0100」全是假 ID。
        val messageId =
            if (frame.size >= Iap2Csm.HEADER_BYTES) {
                ((frame[4].toInt() and 0xFF) shl 8) or (frame[5].toInt() and 0xFF)
            } else {
                -1
            }
        // 必须在写进引擎 backlog **之前**判：MIB3 突发里的 0xFFF0 就是走这条出口，
        // 车机没声明可收时要整帧丢掉，不能只丢日志。
        if (!canSendCsmLocked(messageId)) return
        // 0x5001 的 ACK 策略由开关决定：关=现状（占窗口），开=发后不管（注释一直声称的行为）
        val fireAndForget =
            messageId == Iap2MessageIds.NOW_PLAYING_UPDATE && NowPlayingFireAndForgetOption.enabled
        val ok = enqueueCsmLocked(frame, awaitAck = !fireAndForget)
        log(
            "IAPLINK: 隧道 tx 0x${messageId.toString(16)} " +
                "(${Iap2MessageIds.nameOf(messageId)}) ${frame.size}B raw ok=$ok" +
                if (fireAndForget) "（发后不管）" else "",
        )
        if (messageId >= 0) {
            SessionTrace.csm(
                SessionTrace.Dir.TX,
                "tunnel",
                messageId,
                frame.copyOfRange(Iap2Csm.HEADER_BYTES, frame.size),
                if (ok) "raw" else "raw,send-failed",
            )
        }
    }

    /**
     * 控制会话应答（隧道与 MIB3 共用识别/MFi 骨架，MIB3 另有突发与订阅应答）：
     *   0x1D01 → 0x1D02 + 0xAA00；0xAA06 → 再发 0xAA00；
     *   0xAA01 → 0xAA02 挑战（MIB3 20B / DiPlay 32B）；0xAA03 → 0xAA05（MIB3 随发突发）。
     * 两种承载都响应订阅：0x4157→0x4158、0x4154→0x4155、0x4170→0x4171；0x5000 的空态按承载处理。
     * 0xEA02（requestAppLaunch）/0xA101（VehicleStatus）/0xFFFB（PASCD 定位样本 ~1Hz）
     * 只链路 ACK（引擎自动）——**0xFFFB 漏 ACK 车机同样 ~10s 后关控制通道**（Frida 结论）。
     */
    private fun maybeRespondControlCsmLocked(frame: Iap2Csm.Frame) {
        val onTunnel = tunnelWriter() != null
        // 车机发起方形态复用 MIB3 那套识别/MFi 骨架（出站同样走控制通道）
        val mib3 = (mib3Armed || eventLinkArmed) && !onTunnel
        if (linkClosed || (!onTunnel && !mib3)) return
        if (!mfiFinished && deferBusinessSubscriptionLocked(frame)) return
        val ids = Iap2MessageIds
        when (frame.messageId) {
            ids.IDENTIFICATION_INFORMATION -> {
                val identified = if (onTunnel) tunnelIdentified else mib3Identified
                if (identified) return
                if (onTunnel) tunnelIdentified = true else mib3Identified = true
                val params =
                    Iap2Csm
                        .parseParams(frame.body)
                        .associateBy { it.id }
                log(
                    "IAPLINK: 隧道 rx 0x1d01 接收端身份 " +
                        "name=${params[0]?.value?.decodeToString()?.trimEnd('\u0000')} " +
                        "model=${params[1]?.value?.decodeToString()?.trimEnd('\u0000')}",
                )
                // 参 6/7 = 车机声明「它会发 / 它可收」的消息清单。三层输出见 Iap2CapabilityReport
                // （原始清单 / 按子系统分组 / 目录里没有的陌生 ID）：
                //   · 媒体键排查看**发送清单**里有没有 0x6800/0x6802；
                //   · 投仪表/HUD 看**可收清单**里有没有导航引导 0x52xx（MIB3 4398 起）。
                // 清单汇入跨链路的 AccessoryDeclaration：MIB3 突发的裁剪判据可能来自
                // 蓝牙侧早到的那帧 0x1D01，两条链路共用同一把尺子。
                val sends = params[6]?.value?.let(::u16List)
                val receives = params[7]?.value?.let(::u16List)
                val components = AccessoryDeclaration.parseComponents(frame.body)
                AccessoryDeclaration.onIdentification(sends?.toSet(), receives?.toSet(), components, "tunnel")
                log(AccessoryDeclaration.describe())
                sends?.let { ids ->
                    Iap2CapabilityReport.report(log, "IAPLINK: ", "发送清单", ids, isReceiveList = false)
                    if (!ids.contains(Iap2MessageIds.START_HID)) {
                        log(
                            "IAPLINK: 发送清单无 0x6800 StartHID → 这台车机不用 iAP2 HID 送按键，" +
                                "不必在这条通路耗（改查蓝牙/AVRCP 侧）",
                        )
                    }
                }
                receives?.let { ids ->
                    Iap2CapabilityReport.report(
                        log,
                        "IAPLINK: ",
                        "可收清单",
                        ids,
                        isReceiveList = true,
                    )
                }
                if (!components.isEmpty) {
                    log(
                        "IAPLINK: 0x1d01 组件声明 语言=${components.currentLanguage ?: "未提供"}" +
                            " 无线CarPlay(参24)=${components.wirelessCarPlayDeclared}" +
                            " 导航显示(参30)=${components.navigationDisplayDeclared}",
                    )
                }
                if (mib3) {
                    // 记忆键 = 车机身份 + " tunnel"：与蓝牙链路的记忆互不污染
                    mfiIdentity = mfiIdentityOf(params) + " tunnel"
                }
                sendCsmLocked(ids.IDENTIFICATION_ACCEPTED)
                // 声明会发 0xAA06 的车机（如宝马 iD8/MGU WLAN）首帧 0xAA00 要带空参数 0：先取序列号，再拉完整证书
                val serialFirst = sends?.contains(MFI_AUTH_SERIAL) == true
                sendCsmLocked(ids.MFI_REQUEST_CERTIFICATE, if (serialFirst) Iap2Csm.param(0, ByteArray(0)) else ByteArray(0))
                mib3AuthStage = 1
            }

            MFI_AUTH_SERIAL -> {
                if (!mib3 || mib3AuthStage != 1) return
                sendCsmLocked(ids.MFI_REQUEST_CERTIFICATE)
                mib3AuthStage = 2
                log("IAPLINK: MIB3 0xaa06（auth serial）→ 再发 0xaa00")
            }

            ids.MFI_AUTHENTICATION_FAILED -> {
                if (!mib3 || mfiFinished) return
                mfiIdentity?.let { MfiLengthMemory.recordRejected(mfiContext, it, mfiCurrentLength) }
                log("IAPLINK: 隧道 MFi ${mfiCurrentLength}B 被拒（0xaa04）——记入记忆，换下一档")
                mfiChallengePending = false
                mfiCurrentLength = 0
                startNextMfiChallengeLocked()
            }

            ids.MFI_CERTIFICATE -> {
                if (mib3) {
                    val certificate =
                        Iap2Csm.parseParams(frame.body).firstOrNull { it.id == 0 && it.value.isNotEmpty() }?.value
                    if (certificate == null) {
                        log("IAPLINK: 忽略空载荷 0xaa01，继续等待有效证书")
                        return
                    }
                    // 长度按车机记忆（冷启动基线见 startNextMfiChallengeLocked）
                    mfiEcdsa = containsEcdsaPublicKeyOid(certificate)
                    // 协议核逆向回灌：证书扩展区 Apple OID → 首选长度（失败后原顺序照试）
                    mfiOidRecognizedLength = io.github.shaonialife.carptocar.carplay.iap2.MfiCertificateLength.recognize(certificate)
                    mfiRecognizedLength = mfiOidRecognizedLength
                    if (mfiRecognizedLength != null) {
                        log("IAPLINK: 隧道 MFi 证书识别 → 首选 ${mfiRecognizedLength}B（协议核 OID 规则；失败自动回退试探）")
                    } else if (io.github.shaonialife.carptocar.carplay.iap2.MfiCertBytesOption.enabled) {
                        val fallback =
                            io.github.shaonialife.carptocar.carplay.iap2.MfiCertificateLength.fallbackByParamBytes(certificate.size)
                        mfiRecognizedLength = fallback
                        log(
                            "IAPLINK: 隧道 MFi 证书无可识别 OID → 按参数总长 " +
                                "${certificate.size + io.github.shaonialife.carptocar.carplay.iap2.MfiCertificateLength.PARAM_HEADER_BYTES}B " +
                                "兜底首选 ${fallback}B（猜错自动回退）",
                        )
                    }
                    startNextMfiChallengeLocked()
                } else {
                    // DiPlay CARLINKIT 身份只接受精确 32B（长度不符直接断链）
                    val challenge =
                        ByteArray(32).also { SecureRandom().nextBytes(it) }
                    sendCsmLocked(ids.MFI_REQUEST_CHALLENGE, Iap2Csm.param(0, challenge))
                    mfiChallengePending = true
                    mib3AuthStage = 3
                }
            }

            ids.MFI_RESPONSE -> {
                val signature =
                    Iap2Csm.parseParams(frame.body).firstOrNull { it.id == 0 && it.value.isNotEmpty() }?.value
                if (!mfiChallengePending || signature == null) {
                    log(
                        "IAPLINK: 忽略无效 0xaa03（pending=$mfiChallengePending sigBytes=${signature?.size ?: 0} body=${frame.body.size}B）",
                    )
                    return
                }
                mfiChallengePending = false
                if (mib3) {
                    mfiIdentity?.let { MfiLengthMemory.recordSuccess(mfiContext, it, mfiCurrentLength) }
                    log("IAPLINK: 隧道 rx=0xaa03 签名 ${signature.size}B（${mfiCurrentLength}B 挑战成功，已记忆）")
                    mfiCurrentLength = 0
                }
                finishMfiLocked(mib3)
            }

            0xAD00 -> {
                if (mib3 && mfiFinished) sendCsmLocked(0xAD01, Iap2Csm.param(0, byteArrayOf(1)))
            }

            Iap2MessageIds.START_POWER_UPDATES -> {
                if (!mfiFinished) {
                    deferredPowerUpdates = true
                    log("IAPLINK: 0xae00 电源订阅早于认证到达——延后至认证完成后应答")
                    return
                }
                sendPowerUpdatesLocked()
            }

            Iap2SubscriptionReplies.STOP_POWER_UPDATES -> {
                deferredPowerUpdates = false
                log("IAPLINK: 0xae02 车机停止电源状态订阅")
            }

            ids.START_COMMUNICATIONS_UPDATES -> {
                val body = Iap2SubscriptionReplies.communicationsUpdateBody(frame.body)
                sendCsmLocked(Iap2SubscriptionReplies.COMMUNICATIONS_UPDATE, body)
                log("IAPLINK: 0x4157 → 0x4158（空态 ${body.size}B）")
            }

            // 车机点名要 CarPlay 导航引导数据（MIB3 4398/CL3B 投仪表/HUD 的入口）。
            // 车机可收清单里明确没有 0x52xx 时不登记也不回；有数据时回真载荷，
            // 没数据时只登记订阅、不发 0 字节空 0x5201（缺必填 ComponentIdentifier 会在部分车机触发断链/重启）。
            Iap2MessageIds.START_ROUTE_GUIDANCE_UPDATES -> {
                if (AccessoryDeclaration.acceptsRouteGuidance() == false) {
                    log("IAPLINK: 0x5200 订阅但可收清单未声明导航引导 → 不回 0x5201（按声明裁剪）")
                    return
                }
                val body = Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL, frame.body)
                if (body.isEmpty()) {
                    log("IAPLINK: 0x5200 导航订阅已登记（尚无导航诱导，待导航开始再发 0x5202/0x5201）")
                } else {
                    sendCsmLocked(Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE, body)
                    log("IAPLINK: 0x5200 → 0x5201（${body.size}B，导航引导已就绪）")
                    // 订阅应答只能带 0x5201；0x5202 详情由下面同一拍的推帧逻辑补上
                    maybePushRouteGuidanceLocked()
                }
            }

            Iap2SubscriptionReplies.STOP_ROUTE_GUIDANCE_UPDATES -> {
                Iap2RouteGuidance.onUnsubscribe(Iap2RouteGuidance.Link.TUNNEL, frame.body)
                log("IAPLINK: 0x5203 车机停止导航引导订阅")
            }

            START_CALL_STATE_UPDATES -> {
                callStateSubscribed = true
                // 车机会一直把订阅时的答案当「当前状态」，之后靠主动补推更新。
                val state = snapshotCallState
                sendCallStateLocked(state)
                log(
                    "IAPLINK: 0x4154 → 0x4155（通话状态=$state" +
                        (if (state == IAP2_CALL_STATE_NONE) " 无通话" else "") + "）",
                )
            }

            Iap2MessageIds.STOP_CALL_STATE_UPDATES -> {
                callStateSubscribed = false
            }

            ids.START_LIST_UPDATES -> {
                val body = Iap2SubscriptionReplies.listUpdateBody(frame.body)
                sendCsmLocked(LIST_UPDATE, body)
                log("IAPLINK: 0x4170 → 0x4171（空列表 ${body.size}B）")
            }

            Iap2MessageIds.START_NOW_PLAYING_UPDATES -> {
                // 这条订阅可能带**字段掩码**（宝马 / MBUX 实测 180B）：车机点名它要哪些字段。
                // 我们只按它点名的补发可选字段（曲目 ID、队列长度、包名等）；
                // 空订阅体（旧接收端）一个可选字段都不加，报文与旧版逐字节一致。
                requestedNowPlayingFields = parseNowPlayingSubscription(frame.body)
                if (requestedNowPlayingFields.isNotEmpty()) {
                    log(
                        "IAPLINK: 0x5000 订阅字段 " +
                            requestedNowPlayingFields.entries.joinToString(" ") { (gid, ids) ->
                                "组$gid=" + ids.sorted().joinToString(",") { "0x%02x".format(it) }
                            } +
                            "（body=${frame.body.size}B）",
                    )
                }
                // 隧道链路（非 MIB3）也要把覆盖层挂上。此前这里直接 return，导致
                // `nowPlayingOverrideSubscribed` 只在 MIB3 会话里为真——隧道车的车机
                // 明明订阅了「正在播放更新」，导航文字却永远上不了媒体卡片
                // （2026-11-24 实机：0x5000 到达，仪表 0x5201 正常，卡片整程只有歌曲）。
                // 注意只开户、不主动发空态：隧道车此前的形态是「订阅后等媒体事件」，
                // 多发一帧空态属于改变既有行为。
                if (!mib3) {
                    if (onTunnel) {
                        nowPlayingSubscribed = true
                        nowPlayingOverrideSubscribed = true
                        lastPushedNowPlayingKey = null
                        lastNowPlayingPollMs = nowMillis()
                        lyricStage = null
                        // 订阅那一刻若已有导航/歌曲，直接给一帧，不必等下一次变化。
                        displayNowPlaying()?.let {
                            sendNowPlayingLocked(it)
                            log(
                                "IAPLINK: 隧道 0x5000 → 0x5001（歌名=${it.title ?: "?"}" +
                                    " 歌手=${it.artist ?: "?"} 状态=${it.status}）",
                            )
                        }
                    }
                    return
                }
                // 每次（重）订阅都是全新上下文：清掉上次的内容键，允许同歌再推一次；
                // 同时挂起周期补推——空态不是终点，歌名晚到时由节拍自愈。
                nowPlayingSubscribed = true
                nowPlayingOverrideSubscribed = true
                lastPushedNowPlayingKey = null
                lastNowPlayingPollMs = nowMillis()
                lyricStage = null
                val nowPlaying = displayNowPlaying()
                if (nowPlaying != null) {
                    sendNowPlayingLocked(nowPlaying)
                    log(
                        "IAPLINK: MIB3 0x5000 → 0x5001（歌名=${nowPlaying.title ?: "?"}" +
                            " 歌手=${nowPlaying.artist ?: "?"} 状态=${nowPlaying.status})",
                    )
                } else {
                    sendRawCsmLocked(MIB3_NOW_PLAYING_UPDATE_IDLE)
                    log("IAPLINK: MIB3 0x5000 → 0x5001（空态，无正在播放；已挂起周期补推）")
                }
            }

            Iap2MessageIds.STOP_NOW_PLAYING_UPDATES -> {
                // 退订必须同时停上报与停传输。旧实现只关导航覆盖层、不清 nowPlayingSubscribed，
                // 于是 1.5s 轮询还会继续推 0x5001，车机已经不看了却仍收到封面编号。
                nowPlayingSubscribed = false
                nowPlayingOverrideSubscribed = false
                lyricStage = null
                val pending = artworkPendingId
                if (pending != 0) {
                    engine.dropArtworkTransfer(pending)
                    cancelArtworkPumpLocked()
                    artworkPendingId = 0
                    artworkPendingBytes = null
                    artworkSetupAtMs = 0L
                    artworkTotalStartedAtMs = 0L
                    artworkWaitLogged = false
                    lastPushedNowPlayingKey = null
                    log("IAPLINK: 0x5002 退订——取消在途封面 id=$pending，停止 0x5001 补推")
                }
            }

            ids.START_HID -> {
                // 车机声明「我要开始发 HID 报告了」，通常带描述符（决定报告字节语义）
                val params = Iap2Csm.parseParams(frame.body)
                val descriptor = params.map { it.value }.firstOrNull { it.size > 8 }
                if (descriptor != null) {
                    hidDescriptor = descriptor
                    log(
                        "IAPLINK: 车机 0x6800 StartHID 描述符 ${descriptor.size}B hex=" +
                            descriptor.joinToString(" ") { "%02x".format(it) }.take(120),
                    )
                } else {
                    log("IAPLINK: 车机 0x6800 StartHID（无描述符）参数=${params.map { it.id }}")
                }
            }

            ids.ACCESSORY_HID_REPORT -> {
                // 方向盘/面板媒体键。
                //
                // 2026-10-20 本田 HFT 实测帧（11B）：
                //   00 06 00 00 00 03 | 00 05 00 01 04
                //   param id=0 值 00 03（报告类型/描述，恒定）← 之前被当成报告值
                //   param id=1 值 04（真正的 HID 报文）
                // 旧代码取「第一个 1~8 字节的 param」→ 永远拿到 00 03，位图里一位都不置，
                // 于是日志一直打 `usage=无 keyCode=0`，按键到了却点不出任何动作。
                val params = Iap2Csm.parseParams(frame.body)
                val report = hidReportFromParams(params)
                val keyMap = hidDescriptor?.let(ConsumerKeys::parseDescriptor)
                val usages =
                    when {
                        report == null -> emptyList()
                        keyMap != null -> keyMap.usagesFor(report)
                        // 无描述符：退化为「单字节即 Usage ID」
                        else -> listOf(report[0].toInt() and 0xFF).filter { it != 0 }
                    }
                if (hidReportFrames < HID_REPORT_VERBOSE_FRAMES) {
                    hidReportFrames++
                    log(
                        "IAPLINK: 车机 0x6802 params=" +
                            params.joinToString(",") { "${it.id}=" + it.value.joinToString("") { b -> "%02x".format(b) } } +
                            " 报告=" + (report?.joinToString(" ") { "%02x".format(it) } ?: "空") +
                            " 位图=" + (keyMap?.isArray?.let { if (it) "Array" else "Variable" } ?: "无描述符"),
                    )
                }
                fireHidKeysLocked(usages)
            }

            ids.LOCATION_INFORMATION -> {
                // 车机定位样本（~1Hz）。以前这条落进「未处理的 CSM」分支，日志里只有
                // 一行 hex，既看不出是不是坐标、也白白刷满 20 条上限。
                //
                // 注意：**必须继续让引擎回链路 ACK**（漏 ACK 车机 ~10s 后关控制通道），
                // 这条分支只做观测量解析，不改变应答行为。
                val sentences = NmeaLocation.splitSentences(frame.body)
                locationFrames++
                if (locationFrames <= 3 || locationFrames % 60 == 0) {
                    log(
                        "IAPLINK: 车机定位样本 #$locationFrames " +
                            (sentences.joinToString(" | ").ifEmpty { "（报文体里没有 ASCII 句子）" }) +
                            " 原始=" + frame.body.joinToString(" ") { "%02x".format(it) }.take(80),
                    )
                }
                if (sentences.isNotEmpty()) {
                    pendingHostActions.add { onLocationSamples?.invoke(sentences) }
                }
            }

            else -> {
                // 未处理的消息也留痕：车机若用非常规 ID 下发媒体键/按键，这里能第一时间
                // 在日志里看到对应消息号（切歌按键排查的关键观测点）。
                // 带全量 hex：宝马 iD9 的 0xad00/0xad02/0xad03 家族既不在 Apple 公开表里，
                // 也没有参考实现的命名——只能靠报文体结构反推它是不是输入（触摸/HID）通路。
                unknownCsmIds++
                val navFrame =
                    Iap2CapabilityReport.groupOf(frame.messageId) == Iap2CapabilityReport.Group.NAVIGATION
                when {
                    // 导航引导单独一支：不设条数上限、不截断。车机若主动下发 0x52xx
                    // （MIB3 4398/CL3B 起可能为投仪表而订阅），报文体就是最直接的样本——
                    // 参数编号、字节序、是否带 maneuver 字段，全在这行里。
                    navFrame -> {
                        val navParams = Iap2Csm.parseParams(frame.body)
                        log(
                            "IAPLINK: ★ 导航引导 CSM 0x${frame.messageId.toString(16)} " +
                                "(${Iap2MessageIds.nameOf(frame.messageId)}) ${frame.body.size}B " +
                                "params=" + navParams.joinToString(",") {
                                    "#${it.id}=" + it.value.joinToString("") { b -> "%02x".format(b) }
                                } +
                                " hex=" + frame.body.joinToString(" ") { "%02x".format(it) },
                        )
                    }
                    unknownCsmIds <= 20 -> {
                        log(
                            "IAPLINK: 未处理的 CSM 0x${frame.messageId.toString(16)} " +
                                "(${Iap2MessageIds.nameOf(frame.messageId)}) ${frame.body.size}B hex=" +
                                frame.body.joinToString(" ") { "%02x".format(it) },
                        )
                    }
                }
            }
        }
    }

    /**
     * 把一批「本次按下的 Usage」转成 Android 媒体键注入。
     *
     * 车机的 HID 报告是**状态式**的：按住会以 ~10Hz 连推同一个位图，松开推 0x00。
     * 因此只在「新出现」时触发一次（边沿触发），否则一次长按会跳掉几十首歌；
     * 只有在同一按键持续按住超过 [HID_HOLD_REPEAT_MILLIS] 时才允许再触发，
     * 保持方向盘长按「连续切歌」的手感。
     */
    private fun fireHidKeysLocked(usages: List<Int>) {
        val now = nowMillis()
        if (usages.isEmpty()) {
            val released = lastHidUsages
            lastHidUsages = emptySet()
            hidHoldStartedAtMs = 0L
            // 真松手才回调（按住期间的重复报告不会走到这里）。只对「刚才有按键」
            // 的那一次给事件，避免车机空闲时持续推 0x00 把上层刷爆。
            if (released.isNotEmpty()) {
                pendingHostActions.add { onHidKeysReleased?.invoke(released) }
            }
            return
        }
        val fresh = usages.filter { it !in lastHidUsages }
        val repeat =
            fresh.isEmpty() &&
                hidHoldStartedAtMs > 0 &&
                now - hidHoldStartedAtMs >= HID_HOLD_REPEAT_MILLIS
        lastHidUsages = usages.toSet()
        if (fresh.isNotEmpty()) hidHoldStartedAtMs = now
        if (fresh.isEmpty() && !repeat) return
        if (repeat) hidHoldStartedAtMs = now
        val firing = if (fresh.isNotEmpty()) fresh else usages
        for (usage in firing) {
            val keyCode = ConsumerKeys.keyCodeFor(usage)
            log(
                "IAPLINK: 车机媒体键 ${ConsumerKeys.nameOf(usage)}(0x%02x) → keyCode=".format(usage) +
                    (if (keyCode != 0) "$keyCode 已注入" else "无对应 Android 键（忽略）"),
            )
            if (keyCode != 0) {
                pendingHostActions.add { onMediaKey?.invoke(keyCode) }
            }
        }
    }

    /**
     * 0xAA05 后的突发（Frida：真机在认证成功后立即发这一批，先于车机的订阅请求）。
     *
     * **只发按字段编出来的四条**（0x4E0C / 0x4E0A / 0x4E0B / 0x4E09）。这三条不再发：
     * 0xA100（AUX 状态）、0xFFFA（StartLocationInformation）、0xFFF0（GPRMC 状态）。
     *
     * 停发依据（2026-11-11 三份别克实车日志 + 11-09 宝马对照）：
     * ```
     * 别克 13:38:14.96  tx 0x4e0c 0xa100 0x4e0a 0x4e0b 0x4e09 0xfffa
     *       13:38:22.97  EVENT 读取结束 - Connection reset   车机 8s 后重置整条 AirPlay
     * 宝马 16:01:16.575 tx 0x4e0c 0x4e0a 0x4e0b 0x4e09 0xfffa（0xa100/0xfff0 按清单已裁）
     *       16:01:16.613  通道关闭 EOF                     40ms 后就断
     * ```
     * 两台的唯一交集就是 0xFFFA：它是一段 Frida 抓到的**奥迪固件字节常量**
     * （`4040 0032 fffa 0008 …`），不是按字段编出来的。车机在 0x1D01 里声明「可收 0xfffa」
     * 只说明它认得这个消息号，**不代表它吃得下这段布局**——收到就把 WiFi/CarPlay
     * 组件重置掉，症状正是「出画面后卡一下、然后连不上」。
     *
     * 这三条对我们的功能零贡献：它们是**向车机索要**车辆位置/状态，回复我们从不消费。
     * 奥迪 MIB3 是这套字节的原始采集对象，若它出现回归，再按画像单独恢复。
     */
    private fun sendMib3BurstLocked() {
        val sessionId =
            mib3WirelessSessionId
                ?: deviceUuidProvider?.invoke()?.takeIf { it.isNotBlank() }?.also {
                    mib3WirelessSessionId = it
                }
                ?: UUID.randomUUID().toString().uppercase().also {
                    mib3WirelessSessionId = it
                }
        // iAP2 字符串参数必须 NUL 结尾（与蓝牙路径一致）；语言按车机 0x1D01 声明协商，不写死
        val language = AccessoryDeclaration.deviceLanguage("zh")
        sendCsmLocked(WIRELESS_SESSION_ID, Iap2Csm.string(0, sessionId))
        sendCsmLocked(DEVICE_LANGUAGE, Iap2Csm.string(0, language))
        sendCsmLocked(DEVICE_TIME, mib3DeviceTimeParams())
        val deviceName = DeviceIdentity.deviceNameOr(mfiContext, deviceNameProvider?.invoke())
        sendCsmLocked(DEVICE_INFORMATION_UPDATE, Iap2Csm.string(0, deviceName))
        log(
            "IAPLINK: MIB3 突发已发（会话标识 $sessionId，语言=$language）" +
                "——等待车机订阅；已停发 0xA100/0xFFFA/0xFFF0；" +
                AccessoryDeclaration.describe(),
        )
    }

    private fun sendPowerUpdatesLocked() {
        val battery = Iap2SubscriptionReplies.readBatterySnapshot(mfiContext)
        val body = Iap2SubscriptionReplies.powerUpdateBody(battery)
        sendCsmLocked(Iap2SubscriptionReplies.POWER_UPDATE, body)
        log("IAPLINK: 0xae00 → 0xae01（${body.size}B 电源状态 level=${battery.chargeLevel}% charging=${battery.chargingState}）")
    }

    /**
     * 构造 0x5001 NowPlayingUpdate 完整帧（带真实歌名/歌手/专辑/播放状态）。
     * 字段布局见 [Iap2NowPlaying]，与空态常量 [MIB3_NOW_PLAYING_UPDATE_IDLE] 同构。
     *
     * 只有车机在 `0x5000` 里点名订阅了某字段，才补发那些可选字段；没解析到掩码时
     * 只发原本九项，已通车型的字节不变。
     */
    private fun buildNowPlayingUpdate(np: CarPlayNowPlaying): ByteArray =
        Iap2NowPlaying.encode(np, requestedNowPlayingFields.takeIf { it.isNotEmpty() })

    /** 锁内只读锁外快照；provider 调用见 [refreshHostSnapshots]。 */
    private fun displayNowPlaying(): CarPlayNowPlaying? {
        if (holdLyricsDuringGaps && snapshotNowPlaying == null) lyricStage = null
        val overlay = if (nowPlayingOverrideSubscribed) snapshotOverride else null
        if (overlay == null) return snapshotNowPlaying
        return if (overlay.navigationArtwork && navigationArtworkUnavailable) {
            overlay.copy(artworkId = null)
        } else {
            overlay
        }
    }

    /** 解析 `0x5000` 订阅体里的字段掩码；空体 / 解析失败返回空表（= 按旧九项发）。 */
    private fun parseNowPlayingSubscription(body: ByteArray): Map<Int, Set<Int>> {
        if (body.isEmpty()) return emptyMap()
        return runCatching {
            Iap2Csm.parseParams(body)
                .mapNotNull { group ->
                    val ids =
                        runCatching { Iap2Csm.parseParams(group.value).map { it.id }.toSet() }
                            .getOrDefault(emptySet())
                    if (ids.isEmpty()) null else group.id to ids
                }.toMap()
        }.getOrDefault(emptyMap())
    }

    /**
     * 把「真实曲目 + 歌词行」编排成这一帧要显示的 title/artist。
     *
     * 两个阶段（iAP2 没有歌词字段，歌词只能顶替 title）：
     * - 换曲后的 [LYRIC_TITLE_HOLD_MILLIS] 内：title = 歌名，artist = 歌手；
     * - 之后：title = 当前歌词行，artist = 歌名。
     *
     * 开启间奏保留时，当前曲目仍在播放且元数据匹配才沿用上一行；导航覆盖层独立显示。
     */
    private fun stagedNowPlaying(
        np: CarPlayNowPlaying,
        now: Long,
    ): Pair<CarPlayNowPlaying, LyricStage?> {
        val lyric = np.lyricTrack
        if (np.navigationOverlay) return np to null
        if (lyric == null) {
            if (!holdLyricsDuringGaps || np.status != Iap2NowPlaying.STATUS_PLAYING) return np to null
            val previous = lyricStage ?: return np to null
            val line = previous.line ?: return np to null
            // 歌词来源过了新鲜期，入参改用 MediaSession 的真实歌名。用曲目元数据重新核对归属。
            if (previous.title != np.title?.trim() ||
                previous.artist != np.artist?.trim()?.takeIf { it.isNotEmpty() } ||
                previous.packageName != np.appBundleId ||
                (previous.album != null && np.album != null && previous.album != np.album.trim()) ||
                (previous.durationMs > 0 && np.durationMs > 0 &&
                    kotlin.math.abs(previous.durationMs - np.durationMs) >= 1_000) ||
                (previous.itemId != null && np.itemId != null && previous.itemId != np.itemId) ||
                now - previous.firstSeenAtMs < LYRIC_TITLE_HOLD_MILLIS
            ) {
                return np to null
            }
            if (!previous.holdingLine) log("IAPLINK: 0x5001 间奏保留上一句（歌名=「${previous.title}」）")
            return np.copy(title = line, artist = previous.title) to previous.copy(holdingLine = true)
        }
        val songTitle = lyric.title?.trim()?.takeIf { it.isNotEmpty() } ?: return np to null
        val songArtist = lyric.artist?.trim()?.takeIf { it.isNotEmpty() }
        val packageName = np.appBundleId
        // 同一首曲目：歌名相同，且歌手/包名两边都有值时必须一致。
        // 歌词行和 CarLife 曲目 ID 都会变，不能拿它们认曲目。
        val known =
            lyricStage?.takeIf {
                it.title == songTitle &&
                    (it.artist == null || songArtist == null || it.artist == songArtist) &&
                    (it.packageName == null || packageName == null || it.packageName == packageName)
            }
        val stage =
            (known ?: LyricStage(songTitle, songArtist, packageName, now, lyric.line)).copy(
                artist = songArtist ?: known?.artist,
                packageName = packageName ?: known?.packageName,
                line = lyric.line ?: known?.line,
                album = np.album?.trim()?.takeIf { it.isNotEmpty() },
                durationMs = np.durationMs,
                itemId = np.itemId,
                holdingLine = false,
            )
        if (known == null) {
            log("IAPLINK: 0x5001 歌词分阶段（歌名=「$songTitle」歌手=「${stage.artist ?: "?"}」）")
        }
        val line = stage.line?.takeIf { now - stage.firstSeenAtMs >= LYRIC_TITLE_HOLD_MILLIS }
        val display =
            if (line == null) {
                np.copy(title = stage.title, artist = stage.artist ?: np.artist)
            } else {
                np.copy(title = line, artist = stage.title)
            }
        return display to stage
    }

    /**
     * 发 `0x5001`，并在带封面编号时紧接着发起 session 12 文件传输。
     *
     * **顺序不能反**：必须先把编号告诉车机，它才知道「这个 id 对应哪张图」；
     * 反过来先发 SETUP，车机回 START 之后也没有可显示的位置，等于白传一轮。
     *
     * 三处发 0x5001 的地方（订阅应答 / 事件补推 / 周期补推）全部走这里，
     * 否则会出现「某条路径带了歌名却漏了封面」这种只有在特定时机才复现的怪相。
     *
     * @param onlyIfChanged 内容键与上次发出一致时不发（周期补推用）。歌词分阶段期间
     *   仍会把最新歌词行记进 [lyricStage]，窗口一到就顶上去。
     * @return 是否真的发出了帧。
     */
    private fun sendNowPlayingLocked(
        np: CarPlayNowPlaying,
        onlyIfChanged: Boolean = false,
    ): Boolean {
        if (!businessReadyLocked()) return false
        // Advertise only IDs the peer can actually request and receive on this link.
        val artworkId = np.artworkId?.takeUnless { it in cancelledArtworkIds }
        val fileSession = if (artworkId != null) engine.peerFileTransferSession else null
        val minPayload =
            when {
                artworkId == null -> 0
                fileSession != null -> Iap2ArtworkTransfer.setupSize(fileSession.version)
                else -> 3 // Receiver-initiated transfer: ID, command, and at least one image byte.
            }
        val artworkFits = minPayload <= engine.maxPayloadBytes
        val source = if (np.artworkId != null && (artworkId == null || !artworkFits)) np.copy(artworkId = null) else np
        val (display, stage) = stagedNowPlaying(source, nowMillis())
        if (stage != null || (holdLyricsDuringGaps && !source.navigationOverlay)) lyricStage = stage
        val key = nowPlayingKey(display)
        if (onlyIfChanged && key == lastPushedNowPlayingKey) return false
        if (artworkId != null && !artworkFits) {
            log("IAPLINK: 封面 id=$artworkId 需要 ${minPayload}B，协商载荷上限 ${engine.maxPayloadBytes}B——0x5001 不宣告编号")
        }
        sendRawCsmLocked(buildNowPlayingUpdate(display))
        lastPushedNowPlayingKey = key
        val id = display.artworkId ?: return true
        if (id == artworkDeliveredId || id == artworkPendingId) return true
        startArtworkTransferLocked(id, np.navigationArtwork, fileSession)
        return true
    }

    /**
     * 把图放进待发槽，等车机回 `START` 再按块发。
     *
     * **发不发 SETUP 取决于对端形态**（[Iap2LinkEngine.peerFileTransferSession]）：
     *
     * - 对端声明了文件传输会话（测试台 WinPlay/DiPlay：`10/k0 11/k2 12/k1`）→ 照旧先发
     *   `SETUP(编号, 总字节, 类型)`，这是台架上验证过的一整套；
     * - 对端没有声明（奥迪 MIB3：只声明 `1/control 2/data`）→ **不发 SETUP**，只把编号
     *   交给 0x5001，等车机在它的数据会话上主动要图。真 iPhone 在奥迪上正是这个形态：
     *   抓包里奥迪侧一条 SETUP 都没有，只有车机先发的 `80 01` / `81 01`
     *   （`iphone-ref-1015` §3.4）。
     *
     * 以前两条都按「发 SETUP + 等 START」走，而 SETUP 发在写死的 12 号会话上——奥迪
     * 从没声明过 12 号，于是 19 次 SETUP 一次回声都没有，封面永远到不了车机。
     */
    private fun startArtworkTransferLocked(
        id: Int,
        navigation: Boolean,
        fileSession: Iap2LinkEngine.SessionDescriptor?,
    ) {
        if (engine.state != Iap2LinkEngine.State.NORMAL) {
            log("IAPLINK: 封面 id=$id 想传但链路未就绪（${engine.state}）——本轮跳过")
            return
        }
        // 锁外快照；id 与字节在 refreshHostSnapshots() 里成对读取，避免持锁回调宿主
        val bytes =
            if (snapshotArtworkId == id) snapshotArtworkBytes else null
        if (bytes == null || bytes.isEmpty()) {
            log("IAPLINK: 封面 id=$id 无字节 —— 只发 0x5001 的编号，不发起传输")
            return
        }
        if (bytes.size > Iap2ArtworkTransfer.MAX_ARTWORK_BYTES) {
            log("IAPLINK: 封面 id=$id 过大（${bytes.size}B > 16MB）——跳过")
            return
        }
        val setup = fileSession?.let { Iap2ArtworkTransfer.setup(id, bytes.size, it.version) }
        val previousId = artworkPendingId
        val session = fileSession?.id ?: engine.artworkSessionId
        if (previousId != 0 && previousId != id && artworkPendingBytes != null) {
            // 先把旧 id 尚未发出的分块从 backlog/unacknowledged 撤掉，再排 CANCEL 帧。
            // 顺序反过来就会让旧分片排在 CANCEL 前面照发——HYDRA 车机每收一块都再回一次
            // CANCEL（2026-11-28 日志连回 8 次）。接收端主导模式（奥迪）不发 CANCEL
            // 字节，但同样要撤本地队列，避免把上一首的图补发给已经切歌的车机。
            engine.dropArtworkTransfer(previousId)
            cancelArtworkPumpLocked()
            if (fileSession != null) {
                val cancelQueued =
                    engine.sendOnSession(
                        byteArrayOf(previousId.toByte(), Iap2ArtworkTransfer.CMD_CANCEL.toByte()),
                        session,
                        nowMillis(),
                        awaitAck = false,
                    )
                log("IAPLINK: 封面传输 CANCEL id=$previousId 会话=$session（已被新封面 id=$id 取代，已排队=$cancelQueued）")
            } else {
                log("IAPLINK: 封面 id=$previousId 被新封面 id=$id 取代——撤回本地分块（接收端主导模式不发 CANCEL）")
            }
        }
        artworkPendingId = id
        artworkPendingIsNavigation = navigation
        artworkPendingBytes = bytes
        artworkSetupAtMs = nowMillis()
        artworkTotalStartedAtMs = 0L
        artworkWaitLogged = false
        if (setup == null) {
            log(
                "IAPLINK: 封面 id=$id ${bytes.size}B 等车机在会话 $session 上要图" +
                    "（对端未声明文件传输会话，不发 SETUP）",
            )
            return
        }
        val queued =
            engine.sendOnSession(
                setup,
                session,
                nowMillis(),
                retransmitLimit = ARTWORK_RETRANSMIT_LIMIT,
                dropWhenExhausted = true,
            )
        log(
            "IAPLINK: 封面传输 SETUP id=$id ${bytes.size}B 会话=$session v${fileSession?.version}" +
                "（${setup.size}B，已排队=$queued，等车机 START）",
        )
    }

    /** 处理车机在文件传输会话上的应答：START → 发块；SUCCESS/FAILURE → 收尾。 */
    private fun handleFileTransferLocked(datagram: ByteArray) {
        if (!businessReadyLocked()) return
        val response = Iap2ArtworkTransfer.parseResponse(datagram) ?: return
        val id = response.transferId
        if (id != artworkPendingId) {
            // BMW MGU-81 在 SUCCESS 后也会发 CANCEL 收尾（曾连发 203 次耗尽封面编号）；
            // 即使下一张图已经开始，也不能作废已收图或停掉新图的分片泵。
            if (response.isCancel && id == artworkDeliveredId) {
                log("IAPLINK: 封面 id=$id 在 SUCCESS 后收到 CANCEL——按收尾处理，图保留")
            } else if (!response.isCancel) {
                log(
                    "IAPLINK: 封面传输收到未知 id=$id" +
                        "（${response.describe()}）——忽略（可能是上一张图的迟到应答）",
                )
            }
            return
        }
        when {
            response.isCancel -> {
                // 与节拍的超时判定一致：CANCEL 到达时即使还没跑节拍，也不能重启已过期的图。
                checkArtworkTimeoutLocked()
                if (id != artworkPendingId) return
                // HYDRA 取消后如果还有分块发出，每收到一块又会回一次 CANCEL。
                log("IAPLINK: 封面传输 id=$id 被车机 CANCEL——撤回剩余分块，本轮不再宣告该封面")
                engine.dropArtworkTransfer(id)
                clearPendingArtworkLocked()
                cancelledArtworkIds.add(id)
                lastPushedNowPlayingKey = null
                // D1：锁外派发，不持本链路锁去拿 SessionController 的锁。
                val transferEpoch = epoch
                pendingHostActions.add {
                    if (!linkClosed && epoch == transferEpoch) onArtworkCancelled?.invoke(id)
                }
            }

            response.isStart -> {
                // 车机答应了：idle 判定结束，总超时从这一刻重新起算
                artworkSetupAtMs = 0L
                artworkTotalStartedAtMs = nowMillis()
                val bytes = artworkPendingBytes
                if (bytes == null) {
                    // 编号是我们宣告的、车机也来要了，但本地已经没有这张图的字节
                    // （链路重置/换歌抢先清槽）。只能放弃这一次传输，车机会自己收尾。
                    log("IAPLINK: 车机要封面 id=${response.transferId}，但本地无待发字节——跳过")
                    return
                }
                val session = engine.artworkSessionId
                val paced = ArtworkProtocolOption.enabled
                // FT chunks are datagrams: leave room for their transfer ID and command.
                val rawChunkLimit = engine.maxPayloadBytes - 2
                val chunkLimit = minOf(rawChunkLimit, if (paced) ARTWORK_V2_CHUNK_LIMIT else Iap2ArtworkTransfer.CHUNK_BYTES)
                if (chunkLimit <= 0) {
                    cancelledArtworkIds.add(id)
                    engine.dropArtworkTransfer(id)
                    clearPendingArtworkLocked()
                    if (rawChunkLimit == 0) {
                        engine.sendOnSession(
                            byteArrayOf(id.toByte(), Iap2ArtworkTransfer.CMD_CANCEL.toByte()),
                            session,
                            nowMillis(),
                            awaitAck = false,
                        )
                    }
                    log("IAPLINK: 封面 id=$id 的 MTU 只够 ${rawChunkLimit + 2}B——中止传输")
                    return
                }
                if (paced) {
                    val existing = activeArtworkPump
                    if (existing != null && existing.id == response.transferId && existing.paused) {
                        // FT_PAUSE 之后的 FT_START：从原 offset 续传，不重排已发分块
                        existing.paused = false
                        log("IAPLINK: 封面 id=${response.transferId} 从 offset=${existing.index} 续传")
                        return
                    }
                    val chunks = Iap2ArtworkTransfer.chunks(response.transferId, bytes, chunkLimit)
                    activeArtworkPump?.cancelled?.set(true)
                    activeArtworkPump = ArtworkPump(response.transferId, session, chunks)
                    ensureArtworkPumpLocked()
                    log(
                        "IAPLINK: 封面传输 START id=${response.transferId} 会话=$session → " +
                            "v2 分片泵 ${chunks.size} 块 / 每块 ≤$chunkLimit B",
                    )
                    return
                }
                val chunks = Iap2ArtworkTransfer.chunks(response.transferId, bytes, chunkLimit)
                var queuedChunks = 0
                var queuedBytes = 0
                for (chunk in chunks) {
                    if (!engine.sendOnSession(
                            chunk,
                            session,
                            nowMillis(),
                            retransmitLimit = ARTWORK_RETRANSMIT_LIMIT,
                            dropWhenExhausted = true,
                        )
                    ) {
                        break
                    }
                    queuedChunks++
                    queuedBytes += chunk.size - 2
                }
                log(
                    "IAPLINK: 封面传输 START id=${response.transferId} 会话=$session → " +
                        "已排队 $queuedChunks 块 / $queuedBytes B" +
                        if (queuedChunks < chunks.size) "（⚠ 链路拒绝，剩余放弃）" else "",
                )
            }

            response.isSuccess -> {
                log("IAPLINK: 封面传输 SUCCESS id=${response.transferId}（车机已收图）")
                artworkDeliveredId = id
                clearPendingArtworkLocked()
                if (ArtworkProtocolOption.enabled) {
                    // v2：原样回发，完成握手闭环；老车机路径不发这一帧
                    engine.sendOnSession(
                        byteArrayOf(response.transferId.toByte(), Iap2ArtworkTransfer.CMD_SUCCESS.toByte()),
                        engine.artworkSessionId,
                        nowMillis(),
                        awaitAck = false,
                    )
                    log("IAPLINK: 封面 id=${response.transferId} 回发 FT_SUCCESS（v2 握手闭环）")
                }
            }

            response.isFailure -> {
                // 车机拒收（格式不支持/超限/超时）。标记成「已处理」，避免同一张图无限重试。
                log("IAPLINK: 封面传输 FAILURE id=${response.transferId}（车机拒收，本轮放弃）")
                artworkDeliveredId = id
                clearPendingArtworkLocked()
            }

            response.isPause && ArtworkProtocolOption.enabled -> {
                val pump = activeArtworkPump
                if (pump != null && pump.id == response.transferId) {
                    pump.paused = true
                    log("IAPLINK: 封面 id=${response.transferId} 收到 FT_PAUSE——停在 offset=${pump.index} 等 START 续传")
                } else {
                    log("IAPLINK: 封面 id=${response.transferId} 收到 FT_PAUSE，但本地无对应分片泵——忽略")
                }
            }

            else -> log("IAPLINK: 封面传输 id=${response.transferId} ${response.describe()}")
        }
    }

    /** 0x4E0B：u64 秒 + s16 时区偏移(分) + u8 夏令时。 */
    private fun mib3DeviceTimeParams(): ByteArray {
        val now = System.currentTimeMillis()
        val zone = TimeZone.getDefault()
        val offsetMin = zone.getOffset(now) / 60_000
        val dst = if (zone.inDaylightTime(java.util.Date(now))) 1 else 0
        val seconds = ByteArray(8)
        for (i in 0 until 8) {
            seconds[i] = (now / 1000L ushr ((7 - i) * 8)).toByte()
        }
        val tz =
            byteArrayOf(
                (offsetMin shr 8).toByte(),
                offsetMin.toByte(),
            )
        return Iap2Csm.param(0, seconds) + Iap2Csm.param(1, tz) + Iap2Csm.param(2, byteArrayOf(dst.toByte()))
    }

    /** 大端 u16 数组（识别信息里的消息 ID 清单）。 */
    private fun u16List(bytes: ByteArray): List<Int> =
        (0 until bytes.size / 2).map {
            ((bytes[it * 2].toInt() and 0xFF) shl 8) or (bytes[it * 2 + 1].toInt() and 0xFF)
        }

    /** 0x1D01 身份参数（name/model/manufacturer）→ 记忆键素材（NUL 去净、空档跳过）。 */
    private fun mfiIdentityOf(params: Map<Int, Iap2Csm.Param>): String =
        listOf(0, 1, 2)
            .mapNotNull { id ->
                params[id]
                    ?.value
                    ?.decodeToString()
                    ?.trimEnd('\u0000')
                    ?.takeIf { it.isNotBlank() }
            }.joinToString(" ")

    private fun handleFrameLocked(bytes: ByteArray) {
        frameCount++
        val frames = parser.offer(bytes)
        for (frame in frames) {
            val hex = frame.body.joinToString(" ") { "%02x".format(it) }
            if (frameCount <= 30 || frameCount % 100 == 0) {
                log(
                    "IAPLINK: rx 0x${frame.messageId.toString(16)} " +
                        "(${Iap2MessageIds.nameOf(frame.messageId)}) ${frame.body.size}B hex=${hex.take(160)}",
                )
            }
            // 摘要行按条数抽样（上），录制行全量（下）：事后分析拆链时，被抽掉的那几条
            // 往往正是关键（例如某条订阅的应答没发）。
            SessionTrace.csm(SessionTrace.Dir.RX, "tunnel", frame.messageId, frame.body)
            maybeRespondControlCsmLocked(frame)
        }
        if (frames.isEmpty() && frameCount <= 10) {
            log("IAPLINK: rx ${bytes.size}B（非 CSM）hex=" + bytes.joinToString(" ") { "%02x".format(it) }.take(160))
            SessionTrace.mark("隧道 rx ${bytes.size}B 非 CSM: " + bytes.joinToString(" ") { "%02x".format(it) }.take(400))
        }
    }

    /**
     * 引擎回调：iAP2 控制会话下发的 HID 报告解析出的 Android 媒体键。
     *
     * 车机方向盘/面板的上一曲、下一曲在 CarPlay 里走 `0x6802 AccessoryHIDReport`，
     * 只有 iAP2 链路真正建立后才会来（见 [eventLinkArmed]）。
     */
    var onMediaKey: ((Int) -> Unit)? = null

    /**
     * 引擎回调：HID 报告从「有按键」变成「全松开」时，本次释放的 usage 集合。
     *
     * 1.2.22 新增，给语音键长按 PTT 的 `KEYCODE_VR_STOP` 收尾用。这是状态式报告的
     * **边沿**：按住时 ~10Hz 连推同一个 usage，只有真正松开才会给空集合，不会刷屏。
     */
    var onHidKeysReleased: ((Set<Int>) -> Unit)? = null

    /**
     * 引擎回调：车机定位样本（0xFFFB LocationInformation）里的 NMEA 句子。
     *
     * 车机每秒推一条，报文体是 `[len][id=0][ASCII]`，可能是 `$PASCD`（奥迪，无经纬度）
     * 也可能是标准 `$GPGGA/$GPRMC/$GPGSA`（有经纬度）。解析在 [NmeaLocation]，
     * 这里只负责「把句子捞出来交出去」并做低频日志，不猜任何语义。
     */
    var onLocationSamples: ((List<String>) -> Unit)? = null

    /**
     * 仅在车机 CANCEL 仍待确认的传输时回调（入参 = 被取消的 transferId）。
     * 链路不再宣告该编号，宿主可用新编号重试当前图片（2026-11-29 宝马 G38 实车：
     * CANCEL id=7/9/1 后封面都不再显示）。已完成、超时或被替换的传输不回调。
     * 回调经 [pendingHostActions] 在锁外派发，不在持 [lock] 时回调宿主。
     */
    var onArtworkCancelled: ((Int) -> Unit)? = null

    /** 已收到的定位报文数（日志抽样用）。 */
    private var locationFrames = 0

    /** 车机在 0x6800 StartHID 里给出的 HID 描述符（解析报告用；null = 未提供）。 */
    private var hidDescriptor: ByteArray? = null

    private fun registerLinkDiagnostics() {
        engine.onPeerSynchronizationAdopted = { sync ->
            val zeroAck = sync.noAck
            log(
                "IAPLINK: 采纳对端会话表 maxOutgoing=${sync.maxOutgoing} maxLen=${sync.maxLength} " +
                    "rto=${sync.retransmissionTimeoutMillis}ms ack=${sync.acknowledgementTimeoutMillis}ms " +
                    "maxRetrans=${sync.maxRetransmissions} maxAck=${sync.maxAcknowledgements} " +
                    "zeroAck=$zeroAck sessions=" +
                    sync.sessions.joinToString { "${it.id}/k${it.kind}/v${it.version}" },
            )
        }
        engine.onUnknownSessionData = { sessionId, size ->
            log("IAPLINK: 丢弃未知会话 $sessionId 的数据帧（$size 字节）")
        }
        engine.onFrameAbandoned = { detail ->
            log("IAPLINK: ⚠ $detail")
        }
        engine.onSendWindowHold = { peerMax, effective, backlog ->
            log(
                "IAPLINK: 对端窗口 $peerMax 帧（本端声明 ${engine.declaredSendWindow}）→ 按 $effective 发，" +
                    "其余 $backlog 帧 holding 等 ACK",
            )
        }
        engine.onSendWindowReleased = { effective, heldMillis ->
            log("IAPLINK: 对端窗口放行（窗口 $effective，停发 ${heldMillis}ms）")
        }
        engine.onSendWindowStalled = { heldMillis, backlog ->
            log("IAPLINK: ⚠ 车机 ${heldMillis}ms 没推进 ACK（发送窗口仍满，积压 $backlog 帧）")
        }
        engine.onFrameReceived = { control, sequence, ack, sessionId, size ->
            if (shouldLogLinkFrame(rxFrameLogs, control, size)) {
                rxFrameLogs++
                log(
                    "IAPLINK rx: ctl=0x${"%02x".format(control)} seq=$sequence ack=$ack " +
                        "session=$sessionId len=$size",
                )
            }
        }
        engine.onFrameSent = { control, sequence, ack, sessionId, size ->
            if (shouldLogLinkFrame(txFrameLogs, control, size)) {
                txFrameLogs++
                log(
                    "IAPLINK tx: ctl=0x${"%02x".format(control)} seq=$sequence ack=$ack " +
                        "session=$sessionId len=$size",
                )
            }
        }
    }

    private fun shouldLogLinkFrame(
        logged: Int,
        control: Int,
        size: Int,
    ): Boolean {
        if (logged < FRAME_LOG_LIMIT) return true
        val isBareAck = control == 0x40 && size == 0
        val isControlSignal = (control and 0xB0) != 0 // SYN(0x80) | EAK(0x20) | RST(0x10)
        return isBareAck || isControlSignal
    }

    companion object {
        /**
         * 封面数据报的重传上限（帧自身的，不走链路级的 10 次）。
         *
         * 配合 `dropWhenExhausted = true`：一张封面分十几块传，某一块车机没 ACK 时
         * **绝不能用「重传到链路级上限 → die」的语义**——为一张图把整条 iAP2 会话拆掉，
         * 车机会当成手机掉线重新走一遍配对。丢块的后果只是这张图花掉，下一首歌重传即可。
         */
        private const val ARTWORK_RETRANSMIT_LIMIT = 5

        /**
         * 封面 `SETUP` 等 `START` 的空闲超时。
         *
         * 5 秒：真机 START 一般 100ms 内；等待过久时每帧 0x5001 都在替车机挂一张
         * 永远不来的图，媒体卡一直像在等封面（2026-11-15 奥迪 MIB3 就是这样）。
         * 旧值是 8s，且超时会全局关掉封面；现在只作废当前 id。
         */
        internal const val ARTWORK_IDLE_TIMEOUT_MILLIS = 5_000L

        /** 旧名保留给既有测试引用；语义等同空闲超时。 */
        internal const val ARTWORK_START_TIMEOUT_MILLIS = ARTWORK_IDLE_TIMEOUT_MILLIS

        /**
         * `FT_START` 之后等 `FT_SUCCESS` 的总超时。旧实现 START 一到就停表，
         * SUCCESS 永远不来也没有任何兜底，这里补上。
         */
        internal const val ARTWORK_TOTAL_TIMEOUT_MILLIS = 30_000L

        /** 封面协议 v2 的进度心跳周期（仅开关打开时生效）。 */
        internal const val ARTWORK_HEARTBEAT_MILLIS = 450L

        /** 封面协议 v2 的分片数据体上限（外部规范值）。 */
        internal const val ARTWORK_V2_CHUNK_LIMIT = 1_800

        /**
         * 车机订阅 0x5000 后主动查歌名的周期。
         *
         * 真机时序里订阅常**早于**歌名：通知监听器晚绑定、音乐早就在放（歌名先于
         * 订阅存在，不会再有 metadata 事件）时，事件驱动的补推永远不触发，车机就
         * 一直停在 0x5001 空态。1.5s 既能让歌名及时补上，又不会给控制链路刷帧
         * （只有内容键变化才真正发，见 [nowPlayingKey]）。
         */
        const val NOW_PLAYING_POLL_MILLIS = 1_500L

        /**
         * 换曲后「先显示歌名/歌手」的停留时长。
         *
         * 歌词行通常 1~2 秒一行，如果它一到就顶掉 title，车机根本来不及画曲目信息，
         * 用户看到的第一眼是半句歌词。1.5 秒 ≈ 一行歌词的间隔：够读完歌名，
         * 又不会让歌词明显延迟。只对**确实有歌词行**的源生效。
         */
        internal const val LYRIC_TITLE_HOLD_MILLIS = 1_500L

        /**
         * 隧道 MFi 冷启动基线（Frida 真机 20B 优先；顺序会被按车机记忆重排）。
         *
         * 档位数值 20/32/16 与协议核 `libcardeck_protocol.so` 一致（逆向 @0x22520 查表
         * `[20,32,-1,16]`）。选用机制原先不同：协议核 `nativeMfiChallengeSizeForCertificate`
         * (@0x9addc) 从 0xAA01 证书**扩展区**的 Apple OID（解析函数 @0xf8a58，不是公钥算法 OID）
         * 直接识别长度，我们靠 ECDSA 公钥 OID 调优先级 + 逐档试探 + [MfiLengthMemory] 按车机记忆。
         *
         * 2026-11-22 已把协议核的证书识别回灌为 `MfiCertificateLength`：识别结果只插到尝试
         * 顺序队首，失败后仍按本基线 + 车机记忆逐档退路。基线本身是实车迭代结果，保留不动。
         */
        val TUNNEL_MFI_BASELINE = listOf(20, 32, 16)

        /** ECDSA P-256 证书（AuthV3 芯片）冷启动 32B 优先。 */
        val TUNNEL_MFI_ECDSA_BASELINE = listOf(32, 20, 16)
        val TUNNEL_MFI_WINDOWS = mapOf(20 to 6_000L, 32 to 3_000L, 16 to 3_000L)
        const val TUNNEL_MFI_SILENT_WINDOW_MS = 1_500L

        /** ANSI X9.62 `id-ecPublicKey`（1.2.840.10045.2.1）的 DER 编码。 */
        private val ECDSA_PUBLIC_KEY_OID = byteArrayOf(0x06, 0x07, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x02, 0x01)

        private fun containsEcdsaPublicKeyOid(der: ByteArray): Boolean =
            (0..der.size - ECDSA_PUBLIC_KEY_OID.size).any { start ->
                ECDSA_PUBLIC_KEY_OID.indices.all { der[start + it] == ECDSA_PUBLIC_KEY_OID[it] }
            }

        private const val DETECT_RESPONSE_INTERVAL_MS = 200L

        /** `RECORD` 后先被动等待车机主动发 Wi-Fi iAP2 DETECT/SYN 的宽限窗口；超时无入站才补发一次 DETECT。 */
        const val PASSIVE_PEER_GRACE_MS = 800L

        /** 车机在宽限期后仍静默时，最多有限补发 3 次 DETECT（+800ms / +2.5s / +5.5s），一旦收到对端字节立刻停止。 */
        internal const val MIB3_DETECT_MAX_ATTEMPTS = 3
        internal val MIB3_DETECT_RETRY_DELAYS_MS = longArrayOf(1_700L, 3_000L)

        /**
         * 车机在事件通道上连续发到第几个 SYN marker 才判定「它在等我们回 marker」。
         * 真机（MIB3）在我们主动 detect 后就不再重发；Honda HFT 实测连发上百次，
         * 取 2 既能避开 MIB3 的一次探测重发，又不会让车机白等太久。
         */
        const val EVENT_LINK_MARKER_THRESHOLD = 2

        /**
         * 控制通道协商：每轮多久无进展就重开下一轮，最多几轮。
         * 车机 marker 是 1Hz，4s 一轮 ⇒ 每轮能收到 4 次重发机会；5 轮 ≈ 20s，
         * 之后停手静默等待（它真发 0x1D01 仍会被正常处理）。
         */
        const val CONTROL_SYN_ROUND_MILLIS = 4_000L
        const val MAX_CONTROL_SYN_ROUNDS = 5

        /**
         * 0x6802 AccessoryHIDReport 的报文参数号。
         *
         * 本田 HFT 实测：param 0 = 报告类型/描述（`00 03`，永远不变），
         * param 1 = 真正的 HID 报文（如 `04` = 下一首）。取错参数号等于所有按键都解码成「无」。
         */
        const val HID_REPORT_DATA_PARAM = 1

        /** 参数明细只打前几帧（之后每帧都会触发按键动作，日志已足够）。 */
        const val HID_REPORT_VERBOSE_FRAMES = 8

        /** 同一按键持续按住多久才允许再次触发（模拟长按连发，短按绝不重复）。 */
        const val HID_HOLD_REPEAT_MILLIS = 1_500L

        /**
         * 0x6802 的参数表 → HID 报文。
         *
         * 优先取 param [HID_REPORT_DATA_PARAM]；缺省（个别车机只给一个参数）时退回
         * 「最后一个 1~8 字节的参数」——注意**不能取第一个**：本田 HFT 的 param 0 恒为
         * `00 03`（报告类型），当成报文值会让所有按键都解成「无」。
         */
        fun hidReportFromParams(params: List<Iap2Csm.Param>): ByteArray? =
            params.firstOrNull { it.id == HID_REPORT_DATA_PARAM }?.value?.takeIf { it.isNotEmpty() }
                ?: params.lastOrNull { it.value.isNotEmpty() && it.value.size <= 8 }?.value

        // ---- MIB3 消息号（无正式名/未入 Iap2MessageIds 的小集合） ----
        const val MFI_AUTH_SERIAL = 0xAA06
        const val WIRELESS_SESSION_ID = 0x4E0C
        const val DEVICE_TIME = 0x4E0B
        const val DEVICE_LANGUAGE = 0x4E0A
        const val DEVICE_INFORMATION_UPDATE = 0x4E09
        /** 0xA100 AUX 状态。**已停发**（见 [sendMib3BurstLocked]），常量保留备恢复。 */
        const val AUX_STATUS_NOTIFICATION = 0xA100
        const val CALL_STATE_UPDATE = 0x4155
        const val START_CALL_STATE_UPDATES = 0x4154

        /** 0x4155 里承载通话状态的参数号（MIB3 空态实测就是这个号，值 1 字节）。 */
        const val CALL_STATE_PARAM = 0x0002

        /** iAP2 CallState：无通话。 */
        const val IAP2_CALL_STATE_NONE = 0

        /** iAP2 CallState：来电（车机据此显示来电界面）。 */
        const val IAP2_CALL_STATE_INCOMING = 1

        /** iAP2 CallState：拨出。 */
        const val IAP2_CALL_STATE_OUTGOING = 2

        /** iAP2 CallState：通话已建立。 */
        const val IAP2_CALL_STATE_ACTIVE = 3
        const val LIST_UPDATE = 0x4171

        /** ---- 以下为 Frida 抓包的逐字节常量（MIB3 真机 iPhone → Audi MMI）---- */
        private val HEX_DIGITS = "0123456789abcdef"
        /** 常规数据帧逐帧日志上限（每方向每链路周期）；SYN/EAK/RST/裸ACK 始终记录。 */
        private const val FRAME_LOG_LIMIT = 80

        /**
         * 0xFFFA StartLocationInformation。
         *
         * **已停发**（2026-11-11）：纯 Frida 抓包常量，别克/宝马收到后数十毫秒到数秒内
         * 重置 WiFi/CarPlay 组件。保留字节仅供对照，别再接回 [sendMib3BurstLocked]——
         * 要恢复请先证明它在目标车机上不会引发连接重置。
         */
        internal val MIB3_START_LOCATION_INFORMATION: ByteArray =
            hex(
                "40400032fffa00080000000000140004000100088001000000fa" +
                    "0004000200088002000000fa000400040008800400000014",
            )

        /**
         * 0xFFF0 GPRMCDataStatusValuesNotification。**已停发**，理由同上。
         */
        internal val MIB3_GPRMC_DATA_STATUS: ByteArray =
            hex("4040000efff00004000000040001")

        /** 0x5001 NowPlayingUpdate 空态（无媒体/无播放）。 */
        internal val MIB3_NOW_PLAYING_UPDATE_IDLE: ByteArray =
            hex(
                "404000555001002a00000005000100000800040000000000050006000005000c0000" +
                    "0500100000050012000005001a8000250001000500000000080001000000000005" +
                    "000500000500060000050007000005001000",
            )

        /**
         * 0x4158 CommunicationsUpdate 空态。字节定义已收口到
         * [Iap2SubscriptionReplies]（蓝牙与隧道两条链路共用同一份），
         * 这里只留别名给既有单测，别再复制一份 hex。
         */
        internal val MIB3_COMMUNICATIONS_UPDATE_IDLE: ByteArray
            get() = Iap2SubscriptionReplies.COMMUNICATIONS_UPDATE_IDLE

        private fun hex(s: String): ByteArray {
            val clean = s.replace(" ", "")
            return ByteArray(clean.length / 2) { i ->
                val hi = HEX_DIGITS.indexOf(clean[i * 2])
                val lo = HEX_DIGITS.indexOf(clean[i * 2 + 1])
                ((hi shl 4) or lo).toByte()
            }
        }
    }
}
