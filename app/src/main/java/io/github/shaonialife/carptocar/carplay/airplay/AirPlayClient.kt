package io.github.shaonialife.carptocar.carplay.airplay

import android.content.Context
import android.os.SystemClock
import io.github.shaonialife.carptocar.audio.OpusEncoder
import io.github.shaonialife.carptocar.carplay.iap2.CarPlayNowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.CarPlayUplinkHealth
import io.github.shaonialife.carptocar.carplay.iap2.Iap2Csm
import io.github.shaonialife.carptocar.carplay.iap2.Iap2LinkPacket
import io.github.shaonialife.carptocar.carplay.iap2.Iap2MessageIds
import io.github.shaonialife.carptocar.carplay.iap2.Iap2SenderSession
import io.github.shaonialife.carptocar.carplay.media.audio.AmcarCarMicReceiver
import io.github.shaonialife.carptocar.carplay.media.audio.AmcarMicStreamFormat
import io.github.shaonialife.carptocar.carplay.media.audio.AudioCodec
import io.github.shaonialife.carptocar.carplay.media.audio.AudioProfile
import io.github.shaonialife.carptocar.carplay.media.audio.AudioRatePreference
import io.github.shaonialife.carptocar.carplay.media.audio.AudioSender
import io.github.shaonialife.carptocar.carplay.media.audio.AudioTuning
import io.github.shaonialife.carptocar.input.HidDescriptorSummary
import io.github.shaonialife.carptocar.net.EndpointHosts
import io.github.shaonialife.carptocar.net.TcpLiveness
import io.github.shaonialife.carptocar.protocol.ProtocolAudit
import io.github.shaonialife.carptocar.util.DeviceIdentity
import io.github.shaonialife.carptocar.util.SessionTrace
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AirPlay 客户端（Phase 2）：
 *  - /info 能力清单拉取与 bplist 解析
 *  - /pair-setup + /pair-verify 完整配对（持久 RTSP 连接上顺序 POST TLV8）
 * 控制器长期身份（ed25519 + 配对 ID）首次生成后存入 SharedPreferences。
 * 后续在此叠加 SETUP/RECORD 流媒体会话。
 */
class AirPlayClient(
    initialEndpoint: Iap2SenderSession.CarPlayEndpoint,
    private val log: (String) -> Unit,
    private val context: Context? = null,
    /**
     * 配对窗口内的端点刷新器（每轮重试前调用，必须非阻塞）：返回并入 mDNS 新结果后的
     * 端点，null = 无新信息。Audi MIB3 的 `_airplay._tcp` 常在首次解析之后才上线，
     * 早期实现只在配对前查一次，失败后只能对着网关兜底地址空转到 120s 窗口耗尽。
     */
    private val endpointRefresher: ((Iap2SenderSession.CarPlayEndpoint) -> Iap2SenderSession.CarPlayEndpoint?)? = null,
    /**
     * 配对重试期间的低频钩子（每 ~10s 一次，必须非阻塞）：主控用它重新公告 ctrl mDNS
     * 并报告 mDNS 发现状态。
     *
     * 为什么需要：2026-10-19 奥迪 0.1.7 日志里车机**始终没有探测 ctrl、也没广播
     * `_airplay._tcp`**，而我们在 4s 邀请窗口超时后只对着网关 `:7000` 空转 54s
     * （`ECONNREFUSED`），期间既不再公告、也不报告「mDNS 一条都没发现」。
     * 车机的 Bonjour 可能错过首次公告；周期性重播给它是真实 iPhone 的做法
     * （catplay 每 1s force_announce）。
     */
    private val retryTick: ((attempt: Int) -> Unit)? = null,
    /**
     * 接收端端口**连续拒绝**时的高频钩子（每 3 次拒绝调用一次，必须非阻塞）。
     *
     * 2026-11-06 19:31 现场：`0x5703` 热点凭据拿到了、入网成功、`0x4300` 也发了，但车机的
     * AirPlay 服务始终没起——`_airplay._tcp` 不广播、ctrl 邀请 0 次、7000 连续 15 次
     * `ECONNREFUSED`，整轮 39 秒白等。固件里 `trySendCarPlayStartSession` 的跳过条件之一
     * 就是 *"AirPlay server is not yet started"*：车机停在「设备还在场、等 IAP2 信息」的分支，
     * 而 Phase 1 之后我们不再敲它。
     *
     * 主控用它做「叫醒」：重发 `0x4e0e + 0x4300` 并重新公告 ctrl mDNS（限次、限频）。
     */
    private val onPortRefused: ((refused: Int) -> Unit)? = null,
    private val onTransportClosed: ((AirPlayClient, String) -> Unit)? = null,
) {

    /** 音频 SETUP 时用的车机地址（会话中途要重新核对音量时复用）。 */
    @Volatile
    private var lastAudioHost: String? = null

    /** AMcar 实验桥：本会话单独开的车机麦输入流（不挂主音频流）。 */
    @Volatile
    private var carMicrophone: AmcarCarMicReceiver? = null
    /**
     * 当前使用的接收端端点。0x4301 晚到 / mDNS 后上线时由主控热更新；
     * 配对循环每轮重试都重新读取，改动在下一轮即生效。
     */
    @Volatile
    private var endpoint: Iap2SenderSession.CarPlayEndpoint = initialEndpoint

    /** 端点代数：ensureConnected 用它检测「连接途中端点被换掉」，避免把新端点的请求发到旧地址。 */
    @Volatile
    private var endpointGeneration = 0

    @Volatile
    private var socket: Socket? = null
    private val transportLock = Any()

    @Volatile
    var sessionEstablished: Boolean = false
        private set

    /** 本实例生命周期内是否曾完成过会话级 SETUP（供对端断链收尾在传输清理后仍能识别已建立会话）。 */
    @Volatile
    var wasSessionEstablished: Boolean = false
        private set
    val controlSessionAlive: Boolean get() = !cancelled && socket?.isClosed == false
    private val modesPublicationLock = Any()

    @Volatile
    private var screenUuid: String? = null

    /** 仪表屏/副屏（type=111）流 SETUP 时指名的显示屏 uuid（TEARDOWN 要原样带回）。 */
    @Volatile
    private var altScreenUuid: String? = null
    private var connectionRefused = false
    private var cSeq = 0

    /**
     * 最近一次成功连上接收端时使用的地址（字符串形式，IPv6 链路本地地址带 `%<iface>`）。
     *
     * 车机（尤其奥迪）的 `_airplay._tcp` / 0x4301 常常只给 **IPv6 link-local**；
     * 旧实现只认 IPv4（`contains('.')`），这类端点会被当成「无地址」，退回
     * 网关:7000 兜底——4xxx 固件的车机网关/端口未必是 .1:7000，于是永远连不上。
     * 现在按 catplay 的做法直接使用 Bonjour/0x4301 给的地址，IPv4 优先、IPv6 兜底，
     * 并把**真正连通的地址**交给视频/音频/事件通道（它们必须与配对走同一地址）。
     */
    @Volatile
    var activeHost: String? = null
        private set

    /** 连通地址的解析结果（视频/音频端口复用同一 InetAddress，避免二次解析失败）。 */
    @Volatile
    private var activeAddress: InetAddress? = null

    /**
     * 计时服务（初始 SETUP 通告端口；车机 NTP ping 它同步媒体时钟）。
     * 懒启动、跨重试常驻（close() 不停它——UDP socket 无会话状态）。
     */
    private val timingServer = TimingServer(log)

    /** 连接阶段卡片只读：车机 timesync 请求/应答统计。 */
    val timingStats: TimingServer.Stats get() = timingServer.snapshot()

    /** pair-verify 之后启用：所有后续 RTSP 报文整体加密封装。 */
    private var cipher: ControlCipher? = null

    /** 握手阶段缓存的 /info（音频协商用：audioType/格式/延迟按车机声明选）。 */
    @Volatile
    private var negotiatedInfo: Map<*, *>? = null

    @Volatile
    private var recordBudget: RecordBudget? = null

    /** 当前控制连接上的 RECORD 是否拿到过 200。 */
    val recordAccepted: Boolean get() = recordBudget?.let { it.accepted && ownsRecordBudget(it) } == true

    /** 「Restoring LUM」初始接管只豁免一次，之后真让屏照常处理。 */
    @Volatile private var initialScreenTakeoverIgnored = false

    /** 会话级 SETUP 自报的本机真实蓝牙 MAC（供 disableBluetooth 复用同一身份）。 */
    @Volatile
    private var sessionDeviceId: String? = null

    /** 本会话是否已发送过 disableBluetooth（幂等：单会话至多一次）。 */
    private val disableBluetoothSent = AtomicBoolean(false)

    // 和连接关闭、确认激活共用 transportLock；回调本身在锁外执行。
    private var firstRecordCallbackDelivered = false
    private var firstRecordCallback: (() -> Unit)? = null

    /**
     * 注册「首个实际拿到 RTSP 200 的 RECORD」回调（跳过重复 RECORD 不触发，单会话至多一次）。
     * 若首个真实 200 早于注册到达，则注册时原子补发一次。
     */
    fun onFirstRecordAccepted(callback: () -> Unit) {
        val ready =
            synchronized(transportLock) {
                if (firstRecordCallbackDelivered) return
                firstRecordCallback = callback
                takeFirstRecordCallbackLocked()
            }
        ready?.invoke()
    }

    private fun takeFirstRecordCallbackLocked(): (() -> Unit)? {
        if (!recordAccepted) return null
        val callback = firstRecordCallback ?: return null
        firstRecordCallback = null
        firstRecordCallbackDelivered = true
        return callback
    }

    /**
     * RECORD 发的是空 bplist，激活的是整个会话，而不是某一条流。默认允许补发，是因为奥迪 MIB3
     * 在音频流事后 SETUP 加入会话时，需要再发一次 RECORD 当 nudge，否则不排播音频。
     *
     * 对重复 RECORD 敏感的接收端，首个 RECORD 成功后就不再补发，[record] 直接按成功返回：
     * - 宝马 iD6 / NBT Evo（`F49-NBTEvo-0716` / `G38-NBTEvo-0716`）：2026-11-14 现场日志
     *   `22:44:12.356 远端控制通道结束 - control EOF` → `22:44:18.485 NSD: 服务消失 CarPlay`；
     *   同一会话里第一次 RECORD 后视频稳跑了 106 秒，第二次才让 AirPlay 服务关闭。
     * - JYBOX-80 / Magic-Car-Link（issue #14）：补发 RECORD 回非 200，并把 0x4301 置 0。
     *
     * 由 [io.github.shaonialife.carptocar.carplay.SessionController] 解析流顺序后设置，口径与
     * [StreamOrderMemory] 一致（已知型号快路径、学到或手动选择「音频优先」）。
     */
    @Volatile
    var restrictSingleRecord: Boolean = false

    // ---- 对外流程 ----

    /** pair-setup 是否被 403 拒绝（真车特征）；主控据此决定是否使用 BT 退役 hack。 */
    @Volatile
    var pairSetupRejected: Boolean = false
        private set

    /**
     * 配对期间**任意阶段**出现 403（pair-setup / pair-verify / 认证段）。
     *
     * 真机抓包定谳（2026-10-21 奥迪 MMI 0000_5GHz sysdiagnose）：真 iPhone 首次
     * 连接在 pair-verify 通过后被车机 403 拒（MFi 认证段），车机 **18~20s 自行重发
     * ctrl 邀请、第二次即成**，全程不断蓝牙。所以任何 403 都意味着「iAP2 信任已
     * 建立的车机在等自己的状态机就绪」——此时断 BT 或降级明文会话都是反向操作，
     * 正确姿势是窗口内保持原流程重试（主控按本标志避开两条歧路）。
     */
    @Volatile
    var pairingForbidden: Boolean = false
        private set

    /** 本轮是否真正开始过配对（TCP 连上过接收端）。DiPlay 断链 hack 的启用条件。 */
    @Volatile
    var attemptedPairing: Boolean = false
        private set

    /**
     * 本轮配对失败的定性结果——**只有车机明确回了 TLV 错误码时才有值**。
     *
     * 与 [pairingForbidden]（403）、[pairingUnsupported]（404/405/501/455）并列：
     * 那两类是 HTTP 层面的拒绝，这一类是配对协议内部的 `{Error:N}`。
     * 三者不能混用：403 是「车机还没就绪，等它重邀」，Error=2 是「这台手机不被接受」。
     */
    @Volatile
    var pairingTrouble: PairingTrouble? = null
        private set

    /**
     * 车机**确定性**拒绝配对（[PairingTrouble.deterministic]）：本轮已停止重试。
     *
     * 依据是日志 221747 的现场：车机对 pair-setup 与 pair-verify 都回 `Error=2`，
     * 我们在 120s 窗口里每 2s 重试一次，每一次的结果都一模一样——纯等待，零收益。
     */
    @Volatile
    var pairingTerminal: Boolean = false
        private set

    /** 配对密码学完整性校验失败（SRP 证明/密钥异常，不可降级明文）。 */
    @Volatile
    var pairingIntegrityFailed: Boolean = false
        private set

    /**
     * 接收端**根本不支持** HomeKit 配对（/pair-setup 回 404/405/501 或 455）。
     *
     * 这类是 pre-HomeKit 老车机（CarPlay 210.81 时代，catplay 的接收端分类 1）：
     * 它们只接受 `et=NONE` 明文会话 + AES-CTR 屏幕流。继续在配对窗口里重试
     * 120 秒毫无意义——实测用户看到的就是「一直连不上」（2026-10-19 奥迪 4xxx）。
     */
    @Volatile
    var pairingUnsupported: Boolean = false
        private set

    /** 控制通道是否已加密（pair-verify 完成）。false = 明文会话（老车机 / 未配对）。 */
    val controlEncrypted: Boolean get() = cipher != null

    /**
     * 跳过 HomeKit 配对，直接走 `et=NONE` 明文会话（pre-HomeKit 老车机）。
     *
     * 依据是 `_airplay._tcp` TXT features 未声明 bit38 HK_PAIRING_AND_ENCRYPT
     * （catplay 的接收端分类 1：「pre-HomeKit: has no /pair-setup and no
     * HK_PAIRING_AND_ENCRYPT Bonjour flag (v210 era +/-)」）。
     * 不试 pair-setup 可以省掉注定失败的请求；若 TXT 判断有误，配对仍会在
     * SETUP 被拒后由调用方回退（不会比旧行为更差）。
     */
    fun skipPairing(reason: String) {
        pairingUnsupported = true
        log("AIRPLAY: 跳过 HomeKit 配对（$reason）——使用 et=NONE 明文会话 + AES-CTR 屏幕流")
    }

    /** 重新建立控制通道（配对失败/跳过配对后，SETUP 之前必须有一次新连接）。 */
    fun reconnect(timeoutMillis: Int = 5_000): Boolean = ensureConnected(timeoutMillis)

    /**
     * 明文 SETUP 被拒后的「加密升级」重试（catplay `handle_setup_result` 同义）：
     * 先按 pre-HomeKit 车机走 `et=NONE`，若 SETUP 被拒且此前没试过配对，
     * 就补做一次 pair-setup/pair-verify 再 SETUP。TXT features 判断错误时不至于直接失败。
     */
    fun retryWithPairing(windowMillis: Long = 30_000): PairVerifyClient.ControlKeys? {
        pairingUnsupported = false
        close()
        log("AIRPLAY: 明文 SETUP 未通过——尝试加密升级（补做 HomeKit 配对）")
        return runPairing(windowMillis)
    }

    /**
     * 加密 SETUP 被拒后的「明文降级」：丢掉配对派生的控制密钥，改用 `et=NONE`。
     *
     * 有些接收端（自制 / PC 端 AirPlay 实现）能完成 pair-setup/pair-verify，
     * 却对带 `et` 的 SETUP 一律回 403——它们只支持 AirPlay 1 明文会话。
     * 与 [retryWithPairing] 互为反向兜底，两者都是一次性尝试，不做循环。
     *
     * 调用后必须 [reconnect]：`et` 与实际通道密钥由连接建立时决定
     * （ensureConnected 会把 cipher 复位为 null）。
     */
    fun retryWithoutEncryption(reason: String) {
        pairingUnsupported = true
        // 必须真的把连接关掉：`et` 与通道密钥都在连接建立时确定，只置标志位
        // 而不 close() 的话，紧接着的 reconnect() 会因 socket 仍存活而直接返回
        // true，SETUP 依旧带着旧 cipher 发出去——2026-10-24 实测就是这么回事
        // （日志连打两次 SETUP，第二次仍显示「加密=是」，与未降级完全一致）。
        close()
        log("AIRPLAY: 加密 SETUP 被拒（$reason）——降级 et=NONE 明文会话重试一次")
    }

    /**
     * 配对：先试 pair-setup（注册长期公钥）→ pair-verify（派生控制密钥）；
     * 若 pair-setup 被 **403** 拒绝（真车 Audi MIB3 实测：iAP2 阶段已完成 MFi 信任，
     * 不接受匿名 SRP 配对窗口），则改走「已配对设备快路径」直接 pair-verify。
     * 每次重试都换全新 TCP 连接（部分接收端按连接维护状态机）。
     *
     * 不预热 /info：真车实测（2026-10-11）车机对未配对连接上的 /info 应答 455
     * 且此后同连接上的 pair-setup 被 403；Apple 客户端与 catplay 均直接进配对。
     * 配对请求头按 catplay PairingHelperTx 逐字对齐（X-Apple-HKP / X-Apple-PD）。
     */

    /** 取消标志（会话退役时置位）：配对重试循环立即退出，不再跑满等待窗口。 */
    @Volatile
    var cancelled: Boolean = false

    /** 配对重试循环是否仍在跑（主控据此判断「晚到端点」应热更新还是忽略）。 */
    @Volatile
    var pairingInProgress: Boolean = false
        private set

    /**
     * 本机 [close] **打断在飞请求**的累计次数（代次比较，不受时钟粒度影响）。
     *
     * 配对循环用它把「本机掐断」与「车机拒绝」分开：前者只重试同一阶段，后者才写进
     * [PairingMemory] 的 15 分钟记忆。2026-11-06 实车就是没分清这两种，把端点热更新
     * 造成的中断记成了「车机不认这台手机」，顺手锁死 15 分钟。
     */
    @Volatile
    private var localCloseGeneration = 0L

    /** 当前端点（主控合并晚到端点时用作兜底，避免 0x4301 不带 IP 时把可用地址抹掉）。 */
    val currentEndpoint: Iap2SenderSession.CarPlayEndpoint get() = endpoint

    /**
     * 热更新接收端端点（0x4301 晚到 / 配对期间 mDNS 新结果）。
     *
     * **只在没有交换在飞时关掉当前 TCP**：地址变了当然要按新地址重连，但绝不能把
     * 一次正在进行的 pair-setup / pair-verify 掐死。配对循环每轮起步前自己会
     * `close()`（见 [runPairingLoop]），所以配对期间只改字段、下一轮自然用新地址。
     *
     * 2026-11-06 16:46 实车就是这个坑：0x4301 在 pair-setup M1→M3 之间晚到，
     * 旧实现无条件 `close()` →
     * ```
     * 控制通道关闭——唤醒 1 个待响应请求
     * pair-setup 失败（控制通道已关闭（CSeq=2 POST /pair-setup））
     * → 车机要求退避（Error=3）→ 我们抢先做 pair-verify → Error=2（认证失败）
     * → 被记成「车机确定性拒绝配对」→ 锁 15 分钟 + 降级明文会话
     * ```
     * 一个晚到报文就把整轮连接废掉，还顺手把好端端的配对身份写成了「车机不认」。
     *
     * @return true = 端点确有变化（已切换）；false = 与当前一致，未做任何事
     */
    fun updateEndpoint(
        newEndpoint: Iap2SenderSession.CarPlayEndpoint,
        reason: String,
    ): Boolean {
        val old = endpoint
        val unchanged =
            old.ipAddresses == newEndpoint.ipAddresses &&
                old.airPlayPort == newEndpoint.airPlayPort &&
                old.publicKey == newEndpoint.publicKey &&
                old.deviceIdentifier == newEndpoint.deviceIdentifier
        if (unchanged) return false
        endpoint = newEndpoint
        endpointGeneration++
        val inFlight = pendingResponses.isNotEmpty()
        val deferClose = AirPlaySessionPolicy.deferEndpointClose(pairingInProgress, pendingResponses.size)
        log(
            "AIRPLAY: 端点更新（$reason）" +
                "${old.ipAddresses.firstOrNull()}:${old.airPlayPort} → " +
                "${newEndpoint.ipAddresses.firstOrNull()}:${newEndpoint.airPlayPort}" +
                if (deferClose) {
                    "（${if (inFlight) "请求在飞" else "配对进行中"}：不打断当前通道，下一轮重连生效）"
                } else {
                    "（配对循环下一轮使用新地址）"
                },
        )
        if (!deferClose) close()
        return true
    }

    fun runPairing(
        windowMillis: Long = PAIRING_WINDOW_MILLIS,
        preferVerifyFirst: Boolean = false,
        onFastVerifyRejected: (() -> Unit)? = null,
    ): PairVerifyClient.ControlKeys? {
        pairingInProgress = true
        try {
            return runPairingLoop(windowMillis, preferVerifyFirst, onFastVerifyRejected)
        } finally {
            pairingInProgress = false
        }
    }

    private fun runPairingLoop(
        windowMillis: Long,
        preferVerifyFirst: Boolean,
        onFastVerifyRejected: (() -> Unit)?,
    ): PairVerifyClient.ControlKeys? {
        val identity = loadOrCreateIdentity()
        log("AIRPLAY: 控制器身份 pairingId=${identity.pairingId}")
        // 车机 AirPlay 窗口是「用户点车机上的手机图标 / 收到 ctrl 邀请后才开」的
        // （Audi 实测：端口从 Connection refused 变为开放）。因此重试采用时限制：
        // 默认 120s 内每 2s 试一次——用户在车机上点一下的等待不会被提前放弃。
        val deadline = System.currentTimeMillis() + windowMillis
        var attempt = 0
        // 端口连续拒绝计数：每 [PORT_REFUSED_WAKE_EVERY] 次触发一次「叫醒车机」。
        var refusedStreak = 0
        // 「退避」只多给一次重试机会：够了（一次退避基本就是车机刚被上一次中断搅了状态机），
        // 又不会在一台「其实已配对、只是回退避码」的车机上把 120s 窗口空转掉。
        var backoffRetried = false
        var tryVerifyFirst = preferVerifyFirst
        while (System.currentTimeMillis() < deadline && !cancelled) {
            attempt++
            // 每轮重试前吸收一次 mDNS 新结果：网关兜底地址连不通时，车机的
            // _airplay._tcp 可能已经在后台发现到，及时换过去比空转 120s 强。
            endpointRefresher?.invoke(endpoint)?.let { refreshed ->
                updateEndpoint(refreshed, "配对期间 mDNS 刷新")
            }
            // 低频钩子：主控据此重新公告 ctrl mDNS（车机 Bonjour 可能漏掉首次公告）
            if (attempt == 1 || attempt % RETRY_TICK_ATTEMPTS == 0) {
                runCatching { retryTick?.invoke(attempt) }
            }
            close()
            if (!ensureConnected(2_000)) {
                // 端口连续拒绝：接收端根本还没起 AirPlay 服务。每 3 次给主控一次机会去「叫醒」
                // 车机（重发 0x4e0e + 0x4300 + 重新公告 ctrl），否则整轮就只是空转日志。
                //
                // **前提是「我们真的在连车机」**：端点为空/只有占位地址（如热点网关下发
                // `0.0.0.0` → 实际连 127.0.0.1）时失败的是我们自己，不是车机。把它计成
                // 「车机 7000 连续拒绝」会让主控反复去叫醒一个活得好好的车机，还掩盖了
                // 「我们根本没有地址」这个真问题（2026-11-11 宝马 iD8：四十多条连自己的
                // ECONNREFUSED，被读成车机没起 AirPlay 服务）。
                if (cancelled) return null
                if (EndpointHosts.candidates(endpoint.ipAddresses).isEmpty()) {
                    if (attempt == 1 || attempt % 5 == 0) {
                        log(
                            "AIRPLAY: 端点没有可用地址（${endpoint.ipAddresses.joinToString(" / ").ifEmpty { "空" }}）" +
                                "——等待 mDNS / ctrl 邀请来源地址，本轮不计「端口拒绝」",
                        )
                    }
                    Thread.sleep(2_000)
                    continue
                }
                refusedStreak = if (connectionRefused) refusedStreak + 1 else 0
                if (refusedStreak > 0 && refusedStreak % PORT_REFUSED_WAKE_EVERY == 0) {
                    runCatching { onPortRefused?.invoke(refusedStreak) }
                }
                if (attempt == 1 || attempt % 5 == 0) {
                    log("AIRPLAY: 车机 AirPlay 端口未开（等待你点车机上的手机图标 / 车机发 ctrl 邀请）…第 $attempt 次重试")
                }
                Thread.sleep(2_000)
                continue
            }
            refusedStreak = 0
            attemptedPairing = true
            // 本轮起点：用于判定失败到底是车机给的，还是我们自己 close() 掐断的。
            var localCloseAtStart = localCloseGeneration
            var transport = TlvTransport { path, body -> postPairing(path, body) }
            try {
                // 已配对接收端优先直通 /pair-verify（跳过重复 /pair-setup M1..M6，与真 iPhone / 盒子一致）；
                // 若车机已清配对记录或状态复位导致拒绝，则清除已配对标记并换新连接回退完整 /pair-setup。
                if (tryVerifyFirst) {
                    val fastVerifyResult =
                        try {
                            val receiverStaticKey = endpoint.publicKey?.let(::hexToBytes)
                            val keys = PairVerifyClient(identity, transport, log).run(receiverStaticKey)
                            cipher = ControlCipher(keys.phoneReadKey, keys.phoneWriteKey)
                            log("AIRPLAY: 控制通道加密已启用（已配对直通 pair-verify，跳过 pair-setup）")
                            pairingTrouble = null
                            return keys
                        } catch (invalid: PairingIntegrityException) {
                            throw invalid
                        } catch (rejected: PairingRejectedException) {
                            if (localCloseGeneration != localCloseAtStart) {
                                log("AIRPLAY: 已配对直通 pair-verify 被本机打断（${rejected.message}）——不计入车机拒绝，重试")
                                pairingTrouble = null
                                continue
                            }
                            rejected.message ?: "error=${rejected.rawCode}"
                        } catch (error: IOException) {
                            if (localCloseGeneration != localCloseAtStart) {
                                log("AIRPLAY: 已配对直通 pair-verify 被本机打断（${error.message}）——不计入车机拒绝，重试")
                                pairingTrouble = null
                                continue
                            }
                            val message = error.message.orEmpty()
                            if (PAIRING_UNSUPPORTED_STATUS.any { message.contains(it) }) {
                                pairingUnsupported = true
                                log("AIRPLAY: 接收端不提供 HomeKit 配对通道（$message）——转明文会话")
                                close()
                                return null
                            }
                            message
                        }
                    tryVerifyFirst = false
                    onFastVerifyRejected?.invoke()
                    log("AIRPLAY: 已配对直通 pair-verify 未通过（$fastVerifyResult）——换新连接回退 pair-setup")
                    close()
                    if (!ensureConnected(2_000)) continue
                    localCloseAtStart = localCloseGeneration
                    transport = TlvTransport { path, body -> postPairing(path, body) }
                }
                val setupStatus =
                    try {
                        PairSetupClient(identity, transport, log).run()
                        null
                    } catch (invalid: PairingIntegrityException) {
                        throw invalid
                    } catch (rejected: PairingRejectedException) {
                        // 车机明确回了错误码：这是**协议层**的拒绝，不是「端口没开」。
                        // 先落一条带错误码的日志（旧代码这里只有「M4 缺少 proof」这种误导文案），
                        // 再按错误语义决定「改走已配对快路径」还是「本轮到此为止」。
                        val trouble = troubleOf(rejected)
                        pairingTrouble = trouble
                        log("AIRPLAY: ${trouble.text}——${trouble.advice}")
                        // 分派规则见 [pairSetupNext]：退避要先重试同一阶段，绝不能顺着往下
                        // 做 pair-verify（那里只会回 Error=2，把好身份误记成「车机不认」）。
                        when (pairSetupNext(rejected.code, backoffRetried)) {
                            PairSetupNext.PAIRED_FAST_PATH -> "403"
                            PairSetupNext.TERMINAL -> "terminal"
                            PairSetupNext.RETRY_SAME_STAGE -> "backoff"
                            PairSetupNext.CONTINUE_VERIFY -> "failed"
                        }
                    } catch (error: IOException) {
                        // 被本机打断（端点热更新 / 重连 / 用户取消）：错误码不是车机给的，
                        // 既不能退避也不能据此判「车机拒绝」，直接重来一轮。
                        if (localCloseGeneration != localCloseAtStart) {
                            log(
                                "AIRPLAY: pair-setup 被本机打断（${error.message}）" +
                                    "——不计入车机拒绝，重试",
                            )
                            pairingTrouble = null
                            continue
                        }
                        val message = error.message.orEmpty()
                        val forbidden = message.contains("403")
                        if (forbidden) {
                            pairSetupRejected = true
                            pairingForbidden = true
                        }
                        val unsupported = PAIRING_UNSUPPORTED_STATUS.any { message.contains(it) }
                        log(
                            "AIRPLAY: pair-setup " +
                                when {
                                    forbidden -> "被 403 拒绝（车机不接受匿名配对——iAP2 已完成信任）→ 转已配对快路径"
                                    unsupported -> "不被支持（$message）——该接收端是 pre-HomeKit 老车机，转明文会话"
                                    else -> "失败（$message）"
                                },
                        )
                        if (unsupported) {
                            pairingUnsupported = true
                            close()
                            return null
                        }
                        if (forbidden) "403" else "failed"
                    }
                if (setupStatus == "terminal") {
                    // pair-setup 被确定性拒绝且不值得走快路径（例如 MAX_PEERS / MAX_TRIES）：
                    // 继续在本轮重试只会拿到同一个错误码，直接交还调用方。
                    pairingTerminal = true
                    close()
                    return null
                }
                // 403 后旧连接的状态机不可用：换全新连接走快路径
                if (setupStatus == "403") {
                    close()
                    if (!ensureConnected(2_000)) continue
                    val fastPathTransport = TlvTransport { path, body -> postPairing(path, body) }
                    val receiverStaticKey = endpoint.publicKey?.let(::hexToBytes)
                    val keys = PairVerifyClient(identity, fastPathTransport, log).run(receiverStaticKey)
                    cipher = ControlCipher(keys.phoneReadKey, keys.phoneWriteKey)
                    log("AIRPLAY: 控制通道加密已启用（已配对快路径）")
                    // 快路径成功 = 车机其实认得我们：pair-setup 那次拒绝只是「不用再注册」，
                    // 清掉记录，避免下游把这次会话当失败去做退避。
                    pairingTrouble = null
                    return keys
                }
                if (setupStatus == "backoff") {
                    // 车机要求退避（常见于上一次 pair-setup 被打断、它刚清过 SRP 状态机）。
                    // 此时**不能**顺着往下做 pair-verify：那一步只会回 Error=2，而 Error=2 在
                    // PairingPolicy 里是「确定性失败」，会把好身份记成「车机不认」并锁 15 分钟。
                    backoffRetried = true
                    close()
                    log(
                        "AIRPLAY: pair-setup 要求退避——${PAIR_SETUP_BACKOFF_MS}ms 后重试同一阶段" +
                            "（不抢先做 pair-verify：那里只会回 Error=2，把好身份误记成「车机不认」）",
                    )
                    Thread.sleep(PAIR_SETUP_BACKOFF_MS)
                    continue
                }
                val receiverStaticKey = endpoint.publicKey?.let(::hexToBytes)
                val keys = PairVerifyClient(identity, transport, log).run(receiverStaticKey)
                // pair-verify 之后双方立即启用加密（接收端在 M4 应答后开启）
                cipher = ControlCipher(keys.phoneReadKey, keys.phoneWriteKey)
                log("AIRPLAY: 控制通道加密已启用")
                pairingTrouble = null
                return keys
            } catch (invalid: PairingIntegrityException) {
                pairingIntegrityFailed = true
                pairingTerminal = true
                pairingTrouble = null
                log("AIRPLAY: 配对完整性校验失败（${invalid.message}）——本轮终止认证，保持加密要求")
                close()
                return null
            } catch (rejected: PairingRejectedException) {
                // 走到这里的是 pair-verify 段的拒绝（pair-setup 段的在里层单独处理），
                // 典型现场：`pair-verify` M4 回 `{Error:2, State:4}` —— 车机不认这台手机的
                // 配对身份。旧代码把它当成功，于是派生出两把对不上的密钥，加密 SETUP 被
                // 静默丢弃 10s，最后降级明文（无共享密钥 → 没有声音、没有触摸）。
                // 但**本机打断**（端点热更新 / 重连）造成的失败不是车机的结论：尤其不能
                // 把随之而来的 Error=2 记成「确定性拒绝」（那会锁 15 分钟 + 降级明文）。
                if (localCloseGeneration != localCloseAtStart) {
                    log("AIRPLAY: pair-verify 被本机打断（${rejected.message}）——不计入车机拒绝，重试")
                    pairingTrouble = null
                    continue
                }
                val trouble = troubleOf(rejected)
                pairingTrouble = trouble
                log("AIRPLAY: 配对第 $attempt 次尝试失败 - ${trouble.text}")
                if (rejected.deterministic) {
                    pairingTerminal = true
                    log("AIRPLAY: 车机确定性拒绝配对（${trouble.text}）——本轮停止重试：${trouble.advice}")
                    close()
                    return null
                }
                // 非确定性（BACKOFF/BUSY/未知码）：让车机喘一口，别 2s 一次猛刷它的状态机。
                Thread.sleep(if (rejected.code == PairingErrorCode.BACKOFF) 5_000L else 1_000L)
            } catch (error: IOException) {
                val message = error.message.orEmpty()
                if (localCloseGeneration != localCloseAtStart) {
                    log("AIRPLAY: 配对第 $attempt 次尝试被本机打断（$message）——不计入车机拒绝，重试")
                    pairingTrouble = null
                    continue
                }
                // verify/认证段的 403 与 pair-setup 403 同源（车机信任已建立），
                // 见 pairingForbidden 注释：标记后主控不再断 BT / 不降级明文
                if (message.contains("403")) pairingForbidden = true
                log("AIRPLAY: 配对第 $attempt 次尝试失败 - $message")
                if (PAIRING_UNSUPPORTED_STATUS.any { message.contains(it) }) {
                    pairingUnsupported = true
                    log("AIRPLAY: 接收端不提供 HomeKit 配对通道——停止重试，转明文会话（et=NONE）")
                    close()
                    return null
                }
                // 403 退避（真机抓包：车机首连被拒后需 18~20s 才进入可接受状态，
                // 期间高频重试除徒增车机负载外可能一直重置其就绪状态机）；
                // 其余失败维持快速轮询等端口开放
                Thread.sleep(pairingRetryBackoffMs(message))
            }
        }
        log("AIRPLAY: 配对最终失败（接收端 RTSP 无应答）")
        return null
    }

    /**
     * 加密配对完成后、初始 SETUP 前执行一次 MFi-SAP `POST /auth-setup`（v1）。
     *
     * 部分车机（如 BMW MGU）在无线 CarPlay 交接前通过该接口完成 AirPlay 侧 MFi 握手；
     * 不提供该接口的车机返回 404/501 时保留已认证 HomeKit 会话继续推进，绝不替换 HomeKit 密钥。
     */
    fun runAuthSetup(): Boolean {
        if (cancelled) return false
        if (cipher == null) return true
        val keyPair = AirPlayCrypto.x25519Generate()
        val body = MfiAuthSetup.buildRequest(keyPair)
        val startedAt = System.nanoTime()
        return try {
            val (statusLine, responseBody) =
                request(
                    "POST",
                    "/auth-setup",
                    body,
                    timeoutMillis = 10_000,
                    contentType = "application/octet-stream",
                )
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            if (isStatus200(statusLine)) {
                try {
                    val parsed = MfiAuthSetup.decodeResponse(keyPair, responseBody)
                    log(
                        "AIRPLAY: ✓ /auth-setup 完成 cert=${parsed.certificateBytes}B " +
                            "sig=${parsed.decryptedSignature.size}B（${elapsedMs}ms）",
                    )
                } catch (error: IOException) {
                    log("AIRPLAY: /auth-setup 应答解析异常（${error.message}，${responseBody.size}B）——保留已认证 HomeKit 会话继续")
                }
            } else {
                log("AIRPLAY: /auth-setup 应答 [$statusLine]（${responseBody.size}B，${elapsedMs}ms）——保留已认证 HomeKit 会话继续")
            }
            true
        } catch (error: IOException) {
            log("AIRPLAY: /auth-setup 传输失败 - ${error.message}")
            false
        }
    }

    /** 把带错误码的拒绝翻译成「定性结果 + 一句人话」，日志与界面共用同一份文案。 */
    private fun troubleOf(error: PairingRejectedException): PairingTrouble =
        PairingTrouble(
            stage = error.stage,
            code = error.code,
            rawCode = error.rawCode,
            deterministic = error.deterministic,
            advice = PairingPolicy.advice(error.stage, error.code),
        )

    /** 拉取并解析 /info（注意：接收端在活跃会话期间可能不应答）。 */
    fun fetchInfo(timeoutMillis: Int = 5_000): Map<*, *>? {
        if (!ensureConnected()) return null
        return try {
            val (statusLine, body) = requestInfo(timeoutMillis)
            log("AIRPLAY: ✓ /info [$statusLine] body=${body.size} 字节")
            if (body.isEmpty()) return null
            val root = BinaryPlist.parse(body)
            if (root is Map<*, *>) {
                logInfoSummary(root)
                root
            } else {
                null
            }
        } catch (error: IOException) {
            log("AIRPLAY: /info 失败 - ${error.message}")
            null
        }
    }

    /**
     * KeepAlive UDP 心跳（对照 catplay KeepAliveClient）：向车机 keepAlivePort 发 4 字节
     * 随机 UDP；协议无应答。**缺失时车机 10s 看门狗拆整轮会话**。
     *
     * 间隔取 **5s** 而不是 catplay 的 10s：10s 与车机看门狗等长，`Thread.sleep` 的
     * 毫秒级抖动会让每次心跳都晚到 deadline 之后 1ms（2026-10-19 奥迪 3315 两轮实测：
     * ping #2 距 #1 恰好 10.001s，随后 213~247ms 内整轮被 reset，RECORD 后 10.2s）。
     * catplay 的 10s 只适用于它自家接收端；对真车必须留出至少一半的余量。
     */
    fun startKeepAlive(
        host: String,
        port: Int,
    ) {
        if (port <= 0) return
        Thread({
            var udp: java.net.DatagramSocket? = null
            try {
                udp = java.net.DatagramSocket()
                val address = java.net.InetAddress.getByName(host)
                var sent = 0
                var lastSentAt = 0L
                while (isSessionAlive() && udp?.isClosed == false) {
                    val now = SystemClock.uptimeMillis()
                    val gap = if (lastSentAt == 0L) 0L else now - lastSentAt
                    lastSentAt = now
                    val payload = ByteArray(4).also(java.security.SecureRandom()::nextBytes)
                    udp.send(java.net.DatagramPacket(payload, payload.size, address, port))
                    sent++
                    if (sent <= 3 || sent % 60 == 0) {
                        log("AIRPLAY: keepAlive ping #$sent → $host:$port（间隔 ${gap}ms）")
                    }
                    Thread.sleep(KEEPALIVE_INTERVAL_MS)
                }
            } catch (_: InterruptedException) {
            } catch (error: IOException) {
                log("AIRPLAY: keepAlive 结束 - ${error.message}")
            } finally {
                udp?.close()
            }
        }, "airplay-keepalive").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * RTSP /feedback 心跳（对照 catplay FEEDBACK_INTERVAL=1000ms）：每秒 POST 空体
     * /feedback——接收端的活动看门狗。RTSP 事务由 [rtspLock] 串行化。
     */
    fun startFeedbackLoop() {
        Thread({
            var sent = 0
            var transportFailed = false
            while (isSessionAlive() && !transportFailed) {
                try {
                    val (status, body) =
                        request(
                            "POST",
                            "/feedback",
                            ByteArray(0),
                            timeoutMillis = if (AirPlayTransportOption.enhanced) 5_000 else 10_000,
                        )
                    sent++
                    // A6（增强开关）：非 200 视为控制通道失效，主动收掉 socket 让上层走重连。
                    // 关掉时保持旧行为——只记日志，不打断会话。
                    if (AirPlayTransportOption.enhanced && !isStatus200(status)) {
                        log("AIRPLAY: feedback 非 200 [$status]——关闭控制 socket")
                        transportFailed = true
                        break
                    }
                    if (sent <= 6 || sent % 30 == 0) {
                        log("AIRPLAY: feedback #$sent [$status]${if (body.isNotEmpty()) " body=${body.size}B" else ""}")
                    }
                    // 车机反馈里带各流状态（收没收到、是否欠载）：音频无声时这是最直接的
                    // 判据——能区分「车机没收到包」与「收到但不播」（2026-10-17）。
                    // 前 8 次全打（约覆盖起流后的 8s，正好是 6.5s 拆链看门狗窗口）：
                    // 音频流的 sampleTime 会不会从 0 往前走，是判断「包有没有被消费」的硬证据。
                    //
                    // 收帧统计（statsDictionary）**每次都解析**：它是屏幕接管门要用的实时量，
                    // 而 /feedback 每秒一次、bplist 只有几百字节，代价可忽略；
                    // 落日志仍按上一条的节流节奏走，不刷屏。
                    if (body.isNotEmpty()) {
                        val root = parseFeedbackBody(body)
                        if (root != null) {
                            updateScreenReceiveStats(root)
                            // 欠载判据每次都跑（只算数、不打日志）：1s 一次的频率正好覆盖
                            // 车机的消费时钟，挂在下面的日志节流后面会漏掉 29/30 的样本。
                            trackFeedbackClock(root)
                            if (sent <= 8 || sent % 30 == 0) logFeedbackBody(root)
                        }
                    }
                } catch (_: IOException) {
                    break // 连接已断（会话结束）
                }
                try {
                    Thread.sleep(1_000)
                } catch (_: InterruptedException) {
                    break
                }
            }
            if (transportFailed) runCatching { closeTransport(local = true) }
        }, "airplay-feedback").apply {
            isDaemon = true
            start()
        }
    }

    /** 解析并打印 /feedback 应答（bplist）。字段对照 catplay `StreamFeedback`：
     *  sr / type / streamConnectionID / sampleTime / timestamp / timestampRawNs
     *  （没有包计数——车机回的是自己侧的播放时钟，可据此判断音频流是否被推进）。 */
    private fun logFeedbackBody(root: Map<*, *>) {
        val streams = root["streams"] as? List<*>
        if (streams == null) {
            log("AIRPLAY: feedback 无 streams 键（keys=${root.keys}）全字段=$root")
            return
        }
        streams.forEachIndexed { index, entry ->
            val stream = entry as? Map<*, *> ?: return@forEachIndexed
            log(
                "AIRPLAY: feedback.stream[$index] type=${stream["type"]} sr=${stream["sr"]} " +
                    "connId=${stream["streamConnectionID"]} sampleTime=${stream["sampleTime"]} " +
                    "ts=${stream["timestamp"]} tsRawNs=${stream["timestampRawNs"]} 全字段=$stream",
            )
        }
    }

    /**
     * 按 streamConnectionID 跟踪车机侧的音频消费时钟，判欠载（队列治理的信号源）。
     *
     * 倍率 = ΔsampleTime / (sr × Δt)：≈1.00 说明车机在按时消费；停滞（Δ≤0）说明
     * 「收到但没在播」；低于 [RATE_ALERT_LOW] 才是欠载（高于 [RATE_ALERT_HIGH] 是
     * 追赶，加深队列反而更糟，不回调）。两种欠载情形都触发 [onAudioUnderflow]，
     * 由主控决定要不要加深媒体队列。回调为 null 时只记时钟，不做任何判断。
     */
    private fun trackFeedbackClock(root: Map<*, *>) {
        if (onAudioUnderflow == null) return
        val streams = root["streams"] as? List<*> ?: return
        for (entry in streams) {
            val stream = entry as? Map<*, *> ?: continue
            val connId = (stream["streamConnectionID"] as? Number)?.toLong() ?: continue
            val sampleTime = (stream["sampleTime"] as? Number)?.toDouble() ?: continue
            val rate = (stream["sr"] as? Number)?.toDouble()?.takeIf { it > 0 } ?: continue
            val nowMs = android.os.SystemClock.uptimeMillis()
            val previous = feedbackClocks.put(connId, FeedbackClock(sampleTime, nowMs, rate))
            if (previous == null) continue
            val elapsedMs = nowMs - previous.atMs
            if (elapsedMs <= 0) continue
            val ratio = (sampleTime - previous.sampleTime) / (rate * elapsedMs / 1000.0)
            if (sampleTime - previous.sampleTime <= 0 || ratio < RATE_ALERT_LOW) {
                runCatching { onAudioUnderflow?.invoke() }
            }
        }
    }

    /** 解析 /feedback 体；失败只在前几次留 hex 现场（不刷屏）。 */
    private fun parseFeedbackBody(body: ByteArray): Map<*, *>? {
        val root = runCatching { BinaryPlist.parse(body) as? Map<*, *> }.getOrNull()
        if (root == null) {
            if (feedbackParseFailures < 3) {
                log("AIRPLAY: feedback body 解析失败（${body.size}B）hex=${body.joinToString("") { "%02x".format(it) }}")
            }
            feedbackParseFailures++
        }
        return root
    }

    /**
     * 车机侧**实收帧率**（`/feedback` → `statsDictionary.rfps`，是我们送的屏幕流的接收端计数）。
     *
     * `null` = 车机没回统计（固件不支持，或 SETUP 里 `statsCollectionEnabled` 没开）。
     * 语义边界见 [AirPlayReceiverStats]：只证明帧进了接收端前级，不证明解码/交屏。
     */
    @Volatile
    var screenReceiveFps: Double? = null
        private set

    /** 最近一次拿到收帧统计的时刻（`uptimeMillis`；0 = 从没拿到）。 */
    @Volatile
    var screenReceiveStatsAt: Long = 0L
        private set

    /** 车机是否回过 `statsDictionary`（用来区分「没开探针」与「开了但车机不报」）。 */
    @Volatile
    var receiverStatsAvailable: Boolean = false
        private set

    @Volatile
    private var statsMissingLogged = false

    @Volatile
    private var statsNoScreenEntryLogged = false

    private var feedbackParseFailures = 0

    private var lastStatsLogAt = 0L

    private var lastLoggedFps: Double? = null

    /** 吸收一条 /feedback 的收帧统计（每秒调用一次）；日志按「首条 + 变化 ≥3fps + 每 10s」节流。 */
    private fun updateScreenReceiveStats(root: Map<*, *>) {
        if (!AirPlayReceiverStats.present(root)) {
            if (!statsMissingLogged) {
                statsMissingLogged = true
                log(
                    if (AirPlayReceiverStats.presentButUnexpected(root)) {
                        "AIRPLAY: statsDictionary 存在但不是字典" +
                            "（${root["statsDictionary"]?.javaClass?.simpleName}）——收帧统计解不动，按「没有统计」处理"
                    } else {
                        "AIRPLAY: /feedback 没有 statsDictionary——该固件不回报车机侧收帧统计" +
                            "（无法从手机侧判断帧是否到达；仍可看事件通道有没有回落命令）"
                    },
                )
            }
            return
        }
        receiverStatsAvailable = true
        val stats = AirPlayReceiverStats.screenStats(root)
        if (stats.isEmpty()) {
            if (!statsNoScreenEntryLogged) {
                statsNoScreenEntryLogged = true
                log(
                    "AIRPLAY: statsDictionary 里没有屏幕流条目（实有类型=" +
                        AirPlayReceiverStats.streamTypes(root) + "，屏幕应为 110/111）——" +
                        "说明接收端还没把这条流登记成屏幕流",
                )
            }
            return
        }
        val primary = stats.first()
        screenReceiveFps = primary.receiveFps
        val now = SystemClock.uptimeMillis()
        screenReceiveStatsAt = now
        val fps = primary.receiveFps
        val previous = lastLoggedFps
        val changed =
            if (fps == null || previous == null) {
                true
            } else {
                kotlin.math.abs(fps - previous) >= 3.0
            }
        if (changed || now - lastStatsLogAt >= 10_000) {
            lastStatsLogAt = now
            lastLoggedFps = fps
            log(
                "AIRPLAY: 车机收帧统计 " + stats.joinToString("；") { AirPlayReceiverStats.describe(it) } +
                    "（pre-decode：证明帧进了接收端前级，不能证明解码/交屏）",
            )
        }
    }

    /** 给门禁/界面用的一句话；null = 车机根本没回统计。 */
    fun screenReceiveSummary(): String? =
        when {
            !receiverStatsAvailable -> null
            screenReceiveFps == null -> "车机有统计但没有屏幕流条目"
            else -> "车机实收 " + AirPlayReceiverStats.describeFps(screenReceiveFps)
        }

    /** 心跳线程的存活判据：RTSP socket 仍连着。 */
    private fun isSessionAlive(): Boolean = socket?.isClosed == false

    // ---- 会话拆解（AIS 23.3.1 步骤 9~11：先拆流、再拆会话、最后关 TCP）----

    /**
     * 已协商成功的流：`connId → stream type`。
     *
     * 拆链时**必须按条拆**：单流 `TEARDOWN` 的 descriptor 由「type（整数）+ streamID」构成，
     * 少了 `type` 车机只能回 200 却**不释放那条 `audioType` 对应的资源**——紧接着的
     * `SETUP` 照样 400，甚至整条会话被 RST（1.0.35 踩过的坑）。
     */
    private val activeStreams = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    private fun noteStream(
        type: Long,
        connectionId: Long,
    ) {
        if (connectionId > 0L) activeStreams[connectionId] = type
    }

    /** 本会话建过流没有（决定收尾走「先 TEARDOWN 再关 socket」还是直接关）。 */
    val hasActiveStreams: Boolean get() = activeStreams.isNotEmpty()

    /**
     * 按规范顺序拆会话：逐条流 `TEARDOWN` → 整会话 `TEARDOWN`。
     *
     * 为什么以前可以不做：车机有 `mediaDisconnectTimeout`（实测 15s）会自己回收，
     * 所以「直接关 socket」在多数车机上看起来也能用。但在这 15 秒里它的 AirPlay 服务
     * 仍把旧会话当成「还在」，这正好对上现场反复出现的「断开后马上重连，车机给凭据
     * 却不开 7000 端口」。显式拆是规范第 9~10 步，成本只是两条短 RTSP。
     *
     * 失败一律只记日志：部分固件对 `TEARDOWN` 只回 ACK 或直接忽略，那不代表会话有问题。
     */
    fun teardownQuietly(): Boolean {
        val streams = activeStreams.entries.map { it.key to it.value }
        activeStreams.clear()
        var allAccepted = true
        streams.forEach { (id, type) ->
            allAccepted = teardownStreamDescriptor(type, id) && allAccepted
        }
        allAccepted = teardownSession() && allAccepted
        return allAccepted
    }

    private fun teardownStreamDescriptor(
        type: Long,
        connectionId: Long?,
        displayUuid: String? = null,
    ): Boolean =
        try {
            val stream = linkedMapOf<String, Any?>("type" to type)
            if (connectionId != null) stream["streamConnectionID"] = connectionId
            if (type == SCREEN_STREAM_TYPE || type == ALT_SCREEN_STREAM_TYPE) {
                // 主屏与仪表屏各自登记自己 SETUP 时指名的 uuid；displayUuid 参数作兜底
                val targetUuid =
                    if (type == ALT_SCREEN_STREAM_TYPE) {
                        altScreenUuid ?: displayUuid
                    } else {
                        screenUuid ?: displayUuid
                    }
                targetUuid?.let { stream["uuid"] = it }
            }
            val (statusLine, _) =
                request(
                    "TEARDOWN",
                    "/",
                    BinaryPlist.encode(mapOf("streams" to listOf(stream))),
                    timeoutMillis = STREAM_TEARDOWN_TIMEOUT_MILLIS,
                    contentType = "application/x-apple-binary-plist",
                )
            log("AIRPLAY: 流 TEARDOWN（type=$type connId=$connectionId）→ $statusLine")
            statusLine.contains("200")
        } catch (error: Exception) {
            log("AIRPLAY: 流 TEARDOWN 异常（type=$type connId=$connectionId）- ${error.message}")
            false
        }

    /** 整会话 `TEARDOWN`（空体，与单流拆解的报文形态不同）。 */
    fun teardownSession(): Boolean =
        try {
            val (statusLine, _) =
                request(
                    "TEARDOWN",
                    "/",
                    ByteArray(0),
                    timeoutMillis = SESSION_TEARDOWN_TIMEOUT_MILLIS,
                )
            log("AIRPLAY: 会话 TEARDOWN → $statusLine")
            statusLine.contains("200")
        } catch (error: Exception) {
            log("AIRPLAY: 会话 TEARDOWN 异常 - ${error.message}")
            false
        }

    /**
     * 优雅收尾：后台线程 `teardownQuietly()` 后再 [close]，另有一根看门狗在
     * [budgetMillis] 后强制关（`close()` 幂等）。
     *
     * **不能在调用方线程上做**：拆链经常发生在 BT 回调 / 事件通道读线程上，
     * 一次 1.2s 的等待就足以让配对或保活迟到。
     */
    fun closeGracefully(budgetMillis: Long = 3_000L) {
        cancelled = true
        Thread(
            {
                try {
                    teardownQuietly()
                } catch (error: Exception) {
                    log("AIRPLAY: 拆链异常 - ${error.message}")
                } finally {
                    close()
                }
            },
            "airplay-teardown",
        ).apply { isDaemon = true }.start()
        Thread(
            {
                try {
                    Thread.sleep(budgetMillis)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (socket != null) {
                    log("AIRPLAY: 拆链超过 ${budgetMillis}ms 未完成——强制关闭控制通道")
                    close()
                }
            },
            "airplay-teardown-deadline",
        ).apply { isDaemon = true }.start()
    }

    fun close() = closeTransport(local = true)

    private fun closeTransport(local: Boolean) {
        synchronized(transportLock) {
            // 先记下「这次关闭会不会打断某个在飞的请求」：会把等待中的 CSeq 判死，
            // 对配对来说这就是一次「本机打断」，不能算车机的结论。
            val inFlight = pendingResponses.isNotEmpty()
            runCatching { socket?.close() }
            socket = null
            recordBudget = null
            firstRecordCallback = null
            firstRecordCallbackDelivered = false
            activeHost = null
            activeAddress = null
            // 新连接总是从**明文**开始（pair-verify 成功后才切加密）：旧连接的 cipher 必须
            // 清掉，否则重连后的读线程会把明文应答当密文帧解，后续所有请求超时。
            cipher = null
            sessionEstablished = false
            screenUuid = null
            synchronized(rtspWriteLock) {
                readerSocket = null
                readerThread = null
                readerGeneration++
            }
            failAllPending("控制通道关闭")
            if (inFlight && local) {
                localCloseGeneration++
                if (pairingInProgress) {
                    log("AIRPLAY: 本次 close() 打断了在飞的配对交换——按「本机打断」处理，不计入车机拒绝")
                }
            }
            // 事件通道随控制通道一起收：旧事件读线程不能再向新会话派发车机命令
            runCatching { eventCommandSocket?.close() }
            eventCommandSocket = null
            synchronized(eventReconnectLock) {
                eventReconnectGeneration++
                lastEventSetup = null
            }
            iapLink?.close()
            runCatching { iapTunnel?.socket?.close() }
            iapTunnel = null
            iapLink = null
            // 注意：controlIapTx 不在这里 shutdown——close() 会被同实例的重试路径
            // （retryWithPairing 等）复用，杀掉执行器会废掉重连后的 MIB3 出站；
            // 守护线程常驻的代价可忽略（每客户端实例一根）
        }
    }

    private fun transportEnded(
        owner: Socket,
        event: Boolean,
        reason: String,
    ) {
        if (event) {
            // 事件通道与控制通道是两条独立 TCP。车机切原生窗口/倒车影像时事件桥可能单独
            // 断开重建——在这里直接 closeTransport 会把控制 socket、iAP2 隧道与整条会话一起关掉。
            // 只收事件 socket 并后台重连，控制会话、屏幕流与隧道全部保留。
            synchronized(transportLock) {
                if (cancelled || eventCommandSocket !== owner) return
                log("AIRPLAY: 事件通道结束 - $reason（保留控制会话与投屏，后台重连事件通道）")
                runCatching { eventCommandSocket?.close() }
                eventCommandSocket = null
                eventCommandCipher = null
            }
            scheduleEventChannelReconnect()
            return
        }
        synchronized(transportLock) {
            if (cancelled || socket !== owner) return
            log("AIRPLAY: 远端控制通道结束 - $reason")
            if (sessionEstablished) cancelled = true
            closeTransport(local = false)
        }
        onTransportClosed?.invoke(this, reason)
    }

    private fun scheduleEventChannelReconnect() {
        val gen =
            synchronized(eventReconnectLock) {
                ++eventReconnectGeneration
            }
        Thread({
            val delays = longArrayOf(1_000L, 2_000L, 3_000L, 3_000L, 4_000L, 5_000L, 6_000L, 8_000L)
            for ((index, delay) in delays.withIndex()) {
                try {
                    Thread.sleep(delay)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (gen != eventReconnectGeneration || cancelled || !controlSessionAlive) return@Thread
                synchronized(transportLock) {
                    if (cancelled || !controlSessionAlive || eventCommandSocket != null) return@Thread
                }
                val key = lastEventSessionKey
                val setup = lastEventSetup ?: return@Thread
                val handler = lastEventCommandHandler ?: return@Thread
                log("EVENT: 尝试重连事件通道（第 ${index + 1}/${delays.size} 次，不动控制会话）…")
                val ok = runCatching { openEventChannel(key, setup, handler, isReconnect = true) }.getOrDefault(false)
                if (gen != eventReconnectGeneration || cancelled || !controlSessionAlive) return@Thread
                if (ok) {
                    log("EVENT: ✓ 事件通道重连成功（第 ${index + 1} 次）——原 CarPlay 会话继续保持")
                    runCatching { onEventChannelReconnected?.invoke() }
                    return@Thread
                }
            }
            log("EVENT: 事件通道重连 ${delays.size} 次仍未成功——控制会话与投屏继续保持，等下一次事件恢复")
        }, "airplay-event-reconnect").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * 声明 HID 输入模式（hidSetInputMode，FromDevice 方向——手机→车机的触摸启用命令）。
     * 对照 catplay CommandHidSetInputMode {hidInputMode u8, uuid string}；
     * uuid 为 /info hidDevices[].uuid 的十六进制串（DiPlay sendHidReport 同款 uid.toString(16)）。
     * 奥迪 display features=0x08（高保真触摸）+ hidDevices 齐备，触摸无报文的最大嫌疑
     * 是缺这一步武装。
     */
    fun sendHidSetInputMode(
        deviceUuidHex: String,
        mode: Int = 0,
    ): Boolean {
        val sent =
            postEventCommand(
                linkedMapOf(
                    "type" to "hidSetInputMode",
                    "params" to
                        linkedMapOf<String, Any?>(
                            "hidInputMode" to mode.toLong(),
                            "uuid" to deviceUuidHex,
                        ),
                ),
            )
        log("AIRPLAY: hidSetInputMode(事件通道) uuid=$deviceUuidHex mode=$mode ok=$sent")
        return sent
    }

    /**
     * 声明资源归属（modesChanged）：手机持有主屏 + 主音频（对照 catplay assert_modes）。
     * 真车验证的顺序：modesChanged → 屏幕流 SETUP。跳过此声明时 Audi MIB3 对
     * 屏幕流 SETUP 直接 400（资源仲裁未通过）。appStates：话机/导航归 None（0）、
     * 语音 None（-1）；resources：主屏(1)/主音频(2)，entity=permanent=Controller(1)。
     */

    // ---- 事件通道命令发送（对照 DiPlay sendCommandLocked）----
    // 车机命令双向都走事件通道 socket 上的 POST /command（不是 RTSP 控制连接！）：
    // iAPSendMessage（虚拟链路字节）、hidSetInputMode、modesChanged 等。
    // 异步 fire-and-forget：不等应答（DiPlay 同款写法），独立 CSeq 计数。

    @Volatile
    private var eventCommandSocket: Socket? = null

    /** 事件通道独立重连：车机切窗口/倒车重建事件桥时不拆控制通道与投屏会话。 */
    private val eventReconnectLock = Any()

    @Volatile
    private var eventReconnectGeneration = 0

    private var lastEventSessionKey: ByteArray? = null
    private var lastEventSetup: SetupInfo? = null
    private var lastEventCommandHandler: ((Map<*, *>) -> Unit)? = null

    /** 事件通道重连成功后回调（上层用来重发 hidSetInputMode，避免触摸静默失效）。 */
    @Volatile
    var onEventChannelReconnected: (() -> Unit)? = null

    /** null = 明文事件通道（et=NONE 的老车机会话，catplay `EventsServer::unencrypted`）。 */
    @Volatile
    private var eventCommandCipher: ControlCipher? = null

    private val eventCommandLock = Any()
    private var eventCseq = 0

    /** 未知请求（非 /command 的合法请求）累计数：前 10 条留痕后静默。 */
    @Volatile
    private var unknownEventRequests = 0

    /** /command 里 plist 解不出来的累计数：前 8 条带原始 hex 留痕（排查车机命令通路）。 */
    @Volatile
    private var badEventCommands = 0

    /**
     * 解不出来的 /command 的「体型指纹」（长度 + 首 8 字节）。
     *
     * 车机一般每秒重发同一批命令，按指纹去重后只对**新出现**的体型做全文取证，
     * 既不刷屏又不会漏掉任何一类（此前只按条数截断，换个车型就只看到前 8 条）。
     */
    private val badEventSignatures = LinkedHashSet<String>()

    /**
     * 车机对我们 `/command` 的**非 200 应答**（状态行）去重集合 + 累计数。
     *
     * 为什么要记：`hidSetInputMode` / `iAPSendMessage` 都是发后不管——车机哪怕回
     * 400/422/455 我们也只是「发出去了」。2026-11-16 宝马 MGU-81 的方向盘按键排查里，
     * 「命令是否被接受」是唯一无法从日志回答的问题，补上这一行才能闭环。
     */
    private val eventRejectSignatures = LinkedHashSet<String>()

    @Volatile
    private var eventRejects = 0

    /**
     * 车机下发过的 `/command` 类型（每种只留痕一次）。
     *
     * 触摸/按键都走 `hidSendReport`，但**同一台车可能换别的 type**（例如只发
     * `hidReport`、或把按键塞进 `requestSiri` 之外的私有命令）。旧代码对未知 type
     * 只计数不落名，等于最关键的线索被静默吞掉。
     */
    private val eventCommandTypes = LinkedHashSet<String>()

    /** 事件通道建立后由 connectEventChannel 调用。cipher=null 表示明文通道。 */
    private fun registerEventCommandChannel(
        socket: Socket,
        cipher: ControlCipher?,
    ) {
        synchronized(transportLock) {
            if (eventCommandSocket !== socket) {
                runCatching { eventCommandSocket?.close() }
            }
            eventCommandSocket = socket
            eventCommandCipher = cipher
        }
    }

    /** 在事件通道上发 POST /command（通道加密时加密）。通道未就绪时返回 false。 */
    fun postEventCommand(command: Map<String, Any?>): Boolean {
        val socket = eventCommandSocket ?: return false
        val cipher = eventCommandCipher
        return try {
            synchronized(eventCommandLock) {
                eventCseq++
                val body = BinaryPlist.encode(command)
                val head =
                    "POST /command RTSP/1.0\r\n" +
                        "Content-Type: application/x-apple-binary-plist\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "CSeq: $eventCseq\r\n\r\n"
                val plaintext = head.toByteArray(Charsets.US_ASCII) + body
                io.github.shaonialife.carptocar.util.RtspDump.tx("POST /command", head, body)
                SessionTrace.rtsp(
                    SessionTrace.Dir.TX,
                    "airplay-event",
                    head + SessionTrace.binary(body),
                )
                val bytes = cipher?.encrypt(plaintext) ?: plaintext
                socket.getOutputStream().apply {
                    write(bytes)
                    flush()
                }
            }
            true
        } catch (error: IOException) {
            log("EVENT: 命令发送失败 - ${error.message}")
            false
        }
    }

    /**
     * 事件通道请求应答：只对**车机的请求**回 RTSP/1.0 200 OK，并 echo 其 CSeq
     * （DiPlay buildResponse 同款，对照 RtspMessage.kt:76）。踩坑记录（2026-10-11）：
     * 此前对一切入向消息都回 200——对"应答"回应答与 DiPlay 形成乒乓：DiPlay 把我们的
     * 多余应答解析成请求（"RTSP/1.0" 当 method 剥掉后 protocol 取到第三 token），
     * 回出畸形行 "OK 200 OK"；我们再回 → 无限回声，日志雪崩且空耗加密通道。
     * 通道写与 postEventCommand 共用一把锁，避免两线程加密帧交叉。
     */
    private fun respondEventRequest(
        cseq: String?,
        body: ByteArray = ByteArray(0),
    ) {
        val socket = eventCommandSocket ?: return
        val cipher = eventCommandCipher
        try {
            synchronized(eventCommandLock) {
                val head =
                    "RTSP/1.0 200 OK\r\nContent-Length: ${body.size}\r\n" +
                        (if (body.isNotEmpty()) "Content-Type: application/x-apple-binary-plist\r\n" else "") +
                        (cseq?.let { "CSeq: $it\r\n" } ?: "") + "\r\n"
                SessionTrace.rtsp(SessionTrace.Dir.TX, "airplay-event", head + SessionTrace.binary(body))
                val plaintext = head.toByteArray(Charsets.US_ASCII) + body
                socket.getOutputStream().apply {
                    write(cipher?.encrypt(plaintext) ?: plaintext)
                    flush()
                }
            }
        } catch (_: IOException) {
        }
    }

    /**
     * 资源归属（主屏 / 主音频 / 语音态）。
     *
     * 旧实现每次 `modesChanged` 都发同一段写死的常量（手机永久持有主屏+主音频），
     * 车机发来 `changeModes` 时也无条件照发——等于对「我要接管」「我要归还」都回答
     * 「屏永远是我的」。真车会发这条：奥迪 2026-11-09 日志 09:38/09:42/09:43 共 7 次
     * `changeModes`，外加一次 `requestUI`。语义与兜底策略见 [AirPlayResourceState]。
     */
    private val resourceState = AirPlayResourceState()

    /** 主屏当前是否归手机（供交接/UI 判定；车机没声明归属时恒为 true）。 */
    val phoneOwnsScreen: Boolean get() = resourceState.phoneOwnsScreen
    val phoneOwnsAudio: Boolean get() = resourceState.phoneOwnsAudio
    val phoneBorrowsAudio: Boolean get() = resourceState.phoneBorrowsAudio
    /** 屏幕申请重试的门控：车机还借着屏 / takeConstraint 不允许时不要再抢。 */
    val screenBorrowedByCar: Boolean get() = resourceState.screenBorrowedByCar
    val screenTakeBlocked: Boolean get() = resourceState.screenTakeBlocked
    val resourceDescription: String get() = resourceState.describe()

    /** 车机在 `changeModes` 中完成主音频永久接管、受限借用（如静音）或归还时回调。 */
    var onCarAudioTransfer: ((AirPlayResourceState.CarAudioTransfer) -> Unit)? = null

    // ---- 本机应用态上报（AIS 23.3.7.5 modesChanged.appStates）----

    /** 是否已经发出过第一轮 `modesChanged`（此前不需要单独上报：初始归属里已经带上）。 */
    @Volatile
    private var modesPublishedOnce = false

    private val appStateLock = Any()
    private var appStatePublisher: Thread? = null
    private var appStateVersion = 0
    private var appStatePublishedVersion = 0
    private var appStateReason = ""

    /**
     * 报告**本机**应用态：语音（None / Speaking / RecognizingSpeech）与通话。
     *
     * 只更新状态 + 排一次发送，不阻塞调用方——语音键来自事件通道读线程、通话状态来自
     * 通话看门狗，任何一处等 RTSP 应答都会把那条线程拖住最多 10 秒。
     *
     * @return 是否有状态真的变了
     */
    fun setOwnAppState(
        speech: AirPlaySpeechMode,
        phoneCall: Boolean,
    ): Boolean {
        val speechChanged = resourceState.setOwnSpeech(speech)
        val callChanged = resourceState.setOwnPhoneCall(phoneCall)
        if (!speechChanged && !callChanged) return false
        scheduleAppStatePublish(
            "语音态=${speech.name} 通话=${if (phoneCall) "是" else "否"}",
        )
        return true
    }

    private fun scheduleAppStatePublish(reason: String) {
        // 初始归属还没发过：assertModes 会把当前状态一并带上，这里不抢跑
        if (!modesPublishedOnce) return
        synchronized(appStateLock) {
            appStateVersion++
            appStateReason = reason
            if (appStatePublisher?.isAlive == true) return
            appStatePublisher =
                Thread({ appStatePublishLoop() }, "airplay-appstate").apply {
                    isDaemon = true
                    start()
                }
        }
    }

    /**
     * 合并窗口 + 发送。语音会话里「收音 → 说话 → 收音」常在百毫秒级连跳，
     * 每个边沿都发一条 `modesChanged` 只会让车机反复收/放自己的音源。
     */
    private fun appStatePublishLoop() {
        while (true) {
            try {
                Thread.sleep(APP_STATE_COALESCE_MILLIS)
            } catch (_: InterruptedException) {
                synchronized(appStateLock) { appStatePublisher = null }
                return
            }
            val version: Int
            val reason: String
            synchronized(appStateLock) {
                if (appStatePublishedVersion == appStateVersion) {
                    appStatePublisher = null
                    return
                }
                version = appStateVersion
                reason = appStateReason
            }
            // 阻塞式 RTSP：只允许在这条后台线程上等
            synchronized(modesPublicationLock) { publishModes("appState：$reason") }
            synchronized(appStateLock) { appStatePublishedVersion = version }
        }
    }

    // 手机侧申请与 appState 上报共用一把锁：两路 modesChanged 不交叉，车机看到的归属按序演进
    /**
     * 申请主屏。
     *
     * @param fromRequestUi 车机 `requestUI` 主动请回手机画面
     * @param respectBorrow 车机还借着屏时**不去抢**（实验开关 `keepScreenStreamOnTake`）：
     *   借用期间强抢只会被它在一个往返内判回去，白付一轮 SETUP/RECORD
     */
    fun acquireScreenResource(
        fromRequestUi: Boolean = false,
        respectBorrow: Boolean = false,
    ): Boolean =
        synchronized(modesPublicationLock) {
            resourceState.acquireScreen(fromRequestUi, respectBorrow) { publishModes("申请主屏", it) }
        }

    fun acquireAudioResource(
        priority: Int,
        temporary: Boolean,
    ): Boolean =
        synchronized(modesPublicationLock) {
            resourceState.acquireAudio(priority, temporary) { publishModes("申请主音频", it) }
        }

    fun releaseAudioBorrow(): Boolean =
        synchronized(modesPublicationLock) { resourceState.releaseAudioBorrow { publishModes("归还临时借用的主音频", it) } }

    /** 车机改判后复述当前归属；不走 [assertModes] 的初始回退（那会把车机正借着的屏抢回来）。 */
    fun republishModes(): Boolean = synchronized(modesPublicationLock) { publishModes("车机改判后复述") }

    /** 单流 `TEARDOWN`（只拆指定类型的流，不拆整条控制会话）。 */
    fun teardownStream(
        type: Long,
        displayUuid: String? = null,
    ): Boolean {
        val streams = activeStreams.entries.filter { it.value == type }.map { it.key }
        if (streams.isEmpty()) return teardownStreamDescriptor(type, null, displayUuid)
        var allAccepted = true
        for (id in streams) {
            val accepted = teardownStreamDescriptor(type, id, displayUuid)
            if (accepted) activeStreams.remove(id, type)
            allAccepted = accepted && allAccepted
        }
        return allAccepted
    }

    /**
     * 按 connectionId 拆**单条**流（音频重建专用）。
     *
     * [teardownStream] 是按 type 拆的——同一 type 上可能同时挂着媒体与通话两条流
     * （`audioType` 不同、`streamType` 相同），重建媒体流时不能把通话流一起拆掉。
     * 这里精确到 connId；`connectionId <= 0` 时退回按 type 拆（旧流没有登记 connId 的
     * 情况，例如上一版建的流）。
     *
     * @return 车机是否接受了 TEARDOWN。失败也继续 SETUP：部分固件对单流 TEARDOWN
     *   只回 ACK 或直接忽略，真正的判据是随后那条 SETUP 能不能过。
     */
    fun teardownStreamById(
        type: Long,
        connectionId: Long,
        displayUuid: String? = null,
    ): Boolean {
        if (connectionId <= 0L) return teardownStream(type, displayUuid)
        val accepted = teardownStreamDescriptor(type, connectionId, displayUuid)
        if (accepted) activeStreams.remove(connectionId, type)
        return accepted
    }

    fun assertModes(): Boolean =
        synchronized(modesPublicationLock) {
            // 主屏/主音频改为按需申请（acquireScreenResource / acquireAudioResource），这里只复述当前归属
            val initial = publishModes("当前归属")
            if (!initial) {
                // 车机不接受「按它给的归属复述」→ 这套仲裁在它身上不成立，退回改动前的行为
                // （主屏+主音频都声明手机永久持有）。保证最坏情况与 1.2.34 一致，不因本条改动退化。
                log("AIRPLAY: 车机不接受初始归属 → 回退为「声明手机持有主屏/主音频」")
                resourceState.claimAll()
                return@synchronized publishModes("回退：声明手机持有")
            }
            true
        }

    /**
     * 发布一次 `modesChanged`。
     *
     * 成功判定**不只看 RTSP 200**：车机会回 `200 OK` + `{status: -1}` 表示「收到了但不同意」。
     * 旧实现只看状态行，把这种拒绝当成功继续往下走，现场表现是「都成功了，过一会儿断」。
     */
    private fun publishModes(
        reason: String,
        command: Map<String, Any?> = resourceState.command(),
    ): Boolean =
        try {
            val (statusLine, body) =
                request(
                    "POST",
                    "/command",
                    BinaryPlist.encode(command),
                    contentType = "application/x-apple-binary-plist",
                )
            val accepted = commandAccepted(statusLine, body)
            // 只要车机答了话，`/command` 就是通的：之后本机应用态的变化可以单独上报
            // （初始那一轮已经把当前状态一起带上了，不重复发）
            modesPublishedOnce = true
            log("AIRPLAY: modesChanged（$reason）${resourceState.describe()} 接受=$accepted [$statusLine]")
            accepted
        } catch (error: IOException) {
            log("AIRPLAY: modesChanged（$reason）失败 - ${error.message}")
            false
        }

    /**
     * RTSP 200 **且**（报文体的 `status == 0`，或报文体没有 status 字段）才算成功。
     *
     * 报文体解析失败时按**成功**处理：老固件可能回非 plist 的短答复，此时没有拒绝证据，
     * 不能因为解析不了就判定车机不同意。
     */
    private fun isStatus200(statusLine: String): Boolean = STATUS_200_REGEX.containsMatchIn(statusLine)

    private fun commandAccepted(
        statusLine: String,
        body: ByteArray,
    ): Boolean {
        if (!isStatus200(statusLine)) return false
        if (body.isEmpty()) return true
        val response = runCatching { BinaryPlist.parseRecovered(body).value as? Map<*, *> }.getOrNull() ?: return true
        val status = response["status"] as? Number ?: return true
        return status.toDouble() == 0.0
    }

    /**
     * SETUP #1：发送会话信息，接收 eventPort/timingPort/enabledFeatures。
     *
     * features 必须发「完整 iPhone 能力清单」：接收端计算
     * enabledFeatures = 车机支持 ∩ 手机提议，**不在提议里的能力一律不启用**。
     * 2026-10-11 奥迪实测教训：只提议 ["videoPlayback"] 时车机返回
     * enabledFeatures=[]（视频管线未启用），随后的屏幕流 SETUP 被 400。
     * 清单对照 catplay（真车验证的发送端，含 viewAreas/uiContext 等视频必需项）。
     */
    /** 最近一次初始 SETUP 的状态行（如 `RTSP/1.0 500 Internal Server Error`）；IO 异常时为 `IO: ...`。 */
    @Volatile
    var lastSetupStatusLine: String? = null
        private set

    fun runSetup(): SetupInfo? {
        if (cancelled) return null
        lastSetupStatusLine = null
        // 计时端口：catplay 真车实现始终绑定真实 UDP timing server 通告给车机
        // （媒体时钟同步源）；timingPort=0 曾是我们的屏幕流 400 头号嫌疑。
        if (!timingServer.start()) {
            log("AIRPLAY: 计时服务未启动（继续，但媒体时钟无法同步）")
        }
        val deviceId = setupDeviceId()
        sessionDeviceId = deviceId
        val wifiMac = DeviceIdentity.wifiStationMac(socket?.localAddress)
        val macAddress = wifiMac ?: deviceId
        val body = buildSessionSetupBody(deviceId, timingServer.port, encrypted = cipher != null, macAddress = macAddress)
        log(
            "AIRPLAY: 初始 SETUP body=${body.size}B timingPort=${timingServer.port} " +
                "deviceID=$deviceId macAddress=$macAddress" +
                "（${if (wifiMac != null) "Wi-Fi实测" else "回退deviceID"}） " +
                "加密=${if (cipher != null) "是" else "否（et=NONE）"}",
        )
        val (statusLine, responseBody) =
            try {
                // 请求 URI 用相对路径 `/setup`（catplay AirPlayRtspClient::initial_setup 同款）：
                // 部分老固件（210.81 时代）只认相对 URI，发绝对 `rtsp://host:port/` 会 404/400。
                request(
                    "SETUP",
                    "/setup",
                    body,
                    contentType = "application/x-apple-binary-plist",
                )
            } catch (error: IOException) {
                lastSetupStatusLine = "IO: ${error.message ?: error.javaClass.simpleName}"
                log("AIRPLAY: SETUP 失败 - ${error.message}")
                return null
            }
        lastSetupStatusLine = statusLine
        if (!statusLine.contains("200")) {
            log("AIRPLAY: SETUP 应答 [$statusLine]（自报 deviceID=$deviceId）")
            // 接收端拒绝时**必须**把响应头与正文打出来：403 的成因（设备过滤 /
            // 不接受加密会话 / 已在会话中）只能从接收端的措辞区分，只打状态行
            // 等于把排障信息丢掉（2026-10-24 WinPlay 403 无法归因即此）。
            runCatching {
                log("AIRPLAY: SETUP 响应头 ${lastResponseHeadOfRequest()}")
                if (responseBody.isNotEmpty()) {
                    val text =
                        responseBody
                            .toString(Charsets.UTF_8)
                            .filter { it == '\n' || it == '\r' || it in ' '..'~' }
                            .take(300)
                    log(
                        "AIRPLAY: SETUP 响应体 ${responseBody.size}B 文本=" +
                            (text.ifBlank { "(非文本)" }) +
                            " hex=" + responseBody.take(96).joinToString(" ") { "%02x".format(it) },
                    )
                }
            }
            if (statusLine.contains("403")) {
                // 403 的两类成因按可能性排序：设备过滤（WinPlay 等「只接受指定
                // iPhone」）最常见，其次是接收端不接受的配对/信任状态。把本机
                // 蓝牙地址直接打出来，用户对照接收端设置即可自查。
                log(
                    "AIRPLAY: 403 排查——接收端若启用了设备过滤，请在接收端选择本机蓝牙地址 " +
                        "$deviceId" +
                        if (deviceId == DeviceIdentity.PLACEHOLDER_MAC) {
                            "（当前是占位值：未能解析真实蓝牙 MAC）"
                        } else {
                            ""
                        },
                )
            }
            return null
        }
        synchronized(transportLock) {
            if (!controlSessionAlive) return null
            sessionEstablished = true
            wasSessionEstablished = true
        }
        val root =
            try {
                BinaryPlist.parse(responseBody)
            } catch (error: IllegalArgumentException) {
                log("AIRPLAY: SETUP 应答 plist 解析失败（${responseBody.size} 字节）")
                null
            } as? Map<*, *>
        if (root == null) {
            log("AIRPLAY: SETUP 应答不是字典")
            return null
        }
        // 拉取主显示屏参数（跟随接收端屏幕方向；横屏车机应推横屏画面，触摸坐标也按此对齐）
        // 这一路**不能静默失败**：/info 挂掉意味着显示屏几何、HID 设备（触摸）、音频能力
        // 全部退回写死值。2026-10-20 宝马 iD9 就是在这里静默失败，日志只剩
        // `hidDevices uuids=[]` / `displayUuid=null` 两个结果，看不到原因。
        var infoRoot: Map<*, *>? = null
        val infoMap = loadInfoWithDiagnostics()
        infoRoot = infoMap
        // 资源归属的初始值由**车机**给：`/info.modes` 里就带 resources[].transferType。
        // 奥迪 4260 实测 `resourceID=1 transferType=1 takeConstraint=100`——即「主屏已被我接管，
        // 允许你在约束内拿回去」。旧实现无视这一段，上来就声明「主屏永久归手机」。
        // 语义与兜底见 AirPlayResourceState；车机没给 modes 时状态就是「手机持有」，与旧行为一致。
        resourceState.initialize(infoMap?.get("modes") as? Map<*, *>)
        log("AIRPLAY: 资源归属初始 ${resourceState.describe()}")
        // 初始快照也留一份原文：车机在这一刻写下的 transferType / 约束，是后面每一次
        // 「它凭什么抢/让」的基准；只记归结论断，事后无法复查它当时到底声明了什么。
        runCatching { log("AIRPLAY: /info.modes 原文=" + AirPlayResourceState.paramsText(infoMap?.get("modes"))) }
        // 候选屏全表。旧实现写死 `displays[0]`——多屏车机（大连屏/仪表）若先声明副屏，
        // 画面就被推到那块屏上，比例与触摸坐标全错，而日志里看不出选错了。
        // 选择规则与「只在车机声明 type 时才排序」的兼容性说明见 CarDisplayGeometry。
        val screens = CarDisplayGeometry.screens(infoMap)
        val selected = CarDisplayGeometry.select(screens)
        if (screens.size > 1) {
            log(
                "AIRPLAY: /info 共 ${screens.size} 块屏候选：${CarDisplayGeometry.describe(screens)}" +
                    " → 选中 displays[${selected?.index}]",
            )
        }
        // 仪表屏投屏（Alt Screen，type=111）：**必须车机自己声明支持**才启用。
        // 声明=SETUP 应答 enabledFeatures 里出现 altScreen（车机支持 ∩ 手机提议的结果），
        // 目标=/info displays[] 里主屏之外带 uuid 的另一块屏。两样缺一都不投。
        val enabledFeatures = (root["enabledFeatures"] as? List<*>)?.map { it.toString() }.orEmpty()
        val altScreenDeclared = enabledFeatures.any { it.equals("altScreen", ignoreCase = true) }
        val altScreen =
            if (altScreenDeclared) {
                CarDisplayGeometry.selectAlt(screens, selected).also { picked ->
                    if (picked != null) {
                        log(
                            "AIRPLAY: 车机声明 altScreen → 仪表屏投屏目标 displays[${picked.index}] " +
                                "${picked.text} uuid=${picked.uuid}",
                        )
                    } else {
                        log(
                            "AIRPLAY: 车机声明 altScreen，但 /info displays 里没有带 uuid 的第二块屏" +
                                "——不启用仪表屏投屏",
                        )
                    }
                }
            } else {
                if (screens.size > 1) {
                    log(
                        "AIRPLAY: /info 声明了 ${screens.size} 块屏，但车机 enabledFeatures 未包含 altScreen" +
                            "——不启用仪表屏投屏",
                    )
                }
                null
            }
        // 车机分辨率：`displays[].widthPixels/heightPixels`。宽容解析见 CarDisplayGeometry——
        // 这里一旦静默落空，整条链路（流画布 / CarLife 98311 / 触摸映射）就全部
        // 按手机分辨率跑，画面比例当场错，所以成功与失败都必须落一条日志。
        val carDisplay = selected?.let(CarDisplayGeometry::sizeOf)
        val fallbackDisplay = phoneFallbackSize()
        if (carDisplay == null) {
            log(
                "AIRPLAY: 车机未通告显示屏（/info displays 缺失或宽高非法）→ 兜底 " +
                    "${fallbackDisplay.first}×${fallbackDisplay.second}（手机横屏尺寸；车机侧可能拉伸/黑边）；" +
                    "HID 设备为空 → 车机不会发 hidSendReport（触摸不可用）",
            )
        } else {
            log(
                "AIRPLAY: 车机显示屏 ${carDisplay.text}（${carDisplay.source}）" +
                    if (screens.size > 1) "，${screens.size} 块候选中的主屏" else "",
            )
        }
        // /info 全量转储：找奥迪私有的数据流 UUID（type-130 的 clientTypeUUID 候选）、
        // HID 设备描述（触摸）、以及任何我们没实现的能力声明
        // uuid 原样保留（奥迪发字符串 "0"/"1"，DiPlay 用整数——hidSetInputMode 原样回传）
        val parsedHidUuids = ArrayList<String>()
        // uuid → HID 描述符（媒体键记录需按下标取 Usage，触摸记录不需要但一并留存）
        val parsedHidDescriptors = HashMap<String, ByteArray>()
        // 每台设备的画像（「触摸 / 媒体键 / 旋钮 / 电话键」）——方向盘切歌有没有承载通路，
        // 只看这一行就够，不必再去人肉翻描述符十六进制
        val hidVerdicts = ArrayList<Pair<String, HidDescriptorSummary.Verdict>>()
        infoRoot?.let { root ->
            val skipped = setOf("displays")
            val summary =
                root.entries.joinToString("; ") { (key, value) ->
                    if (key in skipped) "$key=[${(value as? List<*>)?.size ?: "?"}项]" else "$key=${value.toString().take(200)}"
                }
            log("AIRPLAY: /info 字段: $summary")
            // displays 已在 logInfoSummary 里逐条打印（含键值明细），此处不再重复
            // 音频能力逐条打印（整行 /info 被 take(200) 截断，audioFormats 恰好断在中间）：
            // 决定 audioType 只能靠这里——奥迪 type=100 到底声明了 compatibility 还是 media
            (root["audioFormats"] as? List<*>)?.forEachIndexed { index, entry ->
                val format = entry as? Map<*, *> ?: return@forEachIndexed
                val output = (format["audioOutputFormats"] as? Number)?.toLong() ?: 0L
                val input = (format["audioInputFormats"] as? Number)?.toLong() ?: 0L
                log(
                    "AIRPLAY: audioFormat[$index] type=${format["type"]} audioType=${format["audioType"]} " +
                        "output=0x${output.toString(16)} input=0x${input.toString(16)}" +
                        "（PCM44.1k/48k stereo=" +
                        "${if ((output and (1L shl 11)) != 0L) "✓" else "✗"}" +
                        "${if ((output and (1L shl 15)) != 0L) "✓" else "✗"}，" +
                        "AAC-LC 44.1k=${if ((output and (1L shl 22)) != 0L) "✓" else "✗"}）",
                )
            }
            (root["audioLatencies"] as? List<*>)?.forEachIndexed { index, entry ->
                val latency = entry as? Map<*, *> ?: return@forEachIndexed
                log(
                    "AIRPLAY: audioLatency[$index] type=${latency["type"]} audioType=${latency["audioType"]} " +
                        "in=${latency["inputLatencyMicros"]} out=${latency["outputLatencyMicros"]}",
                )
            }
            for (hidKey in listOf("hidDevices", "hids", "hid")) {
                (root[hidKey] as? List<*>)?.forEachIndexed { index, h ->
                    log("AIRPLAY: /info $hidKey[$index]=$h")
                    if (h is Map<*, *>) {
                        // 奥迪实测：uuid 是字符串 "0"/"1"（13:38 诊断 uuidClass=String）；
                        // DiPlay 是整数。统一转字符串，hidSetInputMode/hidSendReport 原样回传
                        val uuid =
                            when (val raw = h["uuid"]) {
                                is Number -> raw.toString()
                                is String -> raw
                                else -> null
                            }
                        if (uuid != null) parsedHidUuids += uuid
                        val descriptor = h["hidDescriptor"] as? ByteArray
                        if (descriptor != null) {
                            log(
                                "AIRPLAY: hidDescriptor[$index] ${descriptor.size}B hex=" +
                                    descriptor.take(96).joinToString(" ") { "%02x".format(it) },
                            )
                            // 媒体键（Consumer Control）的 Usage 数组顺序只能从描述符得到：
                            // Array 报告的字节是「下标」而非 Usage ID（见 ConsumerKeys 注释）
                            if (uuid != null) parsedHidDescriptors[uuid] = descriptor
                            // 一行画像：这台设备到底是触摸、媒体键、还是 iDrive 旋钮。
                            // 宝马 MGU-81（2026-11-16）两个设备都**没有**媒体键 Usage，
                            // 这就是「方向盘切歌没反应」在协议层的全部答案。
                            val verdict = HidDescriptorSummary.describe(descriptor)
                            val name = h["name"]?.toString() ?: "?"
                            log("AIRPLAY: hidDevices[$index] uuid=${uuid ?: "?"} name=$name → ${verdict.text()}")
                            if (uuid != null) hidVerdicts += uuid to verdict
                        } else {
                            log(
                                "AIRPLAY: hidDevices[$index] uuid=${uuid ?: "?"} name=${h["name"]} " +
                                    "→ 车机没给 hidDescriptor（报告语义只能按长度猜）",
                            )
                        }
                    }
                }
            }
        }
        log("AIRPLAY: hidDevices 解析结果 uuids=$parsedHidUuids")
        // 结论行：方向盘媒体键在这台车上到底有没有承载通路。
        // 没有媒体键设备 ≠ 一定收不到按键——车机还能走 iAP2 0x6800/0x6802（Cinemo HID 组件），
        // 但那条路要车机主动发 StartHID；两条都空的时候日志必须说得明白，别再让人猜。
        val mediaKeyUuids = hidVerdicts.filter { it.second.hasMediaKeys }.map { it.first }
        if (parsedHidUuids.isNotEmpty()) {
            val profiled =
                hidVerdicts.joinToString(" / ") { (uuid, verdict) ->
                    val kind =
                        when (verdict.kind) {
                            HidDescriptorSummary.Kind.MEDIA_KEYS -> "媒体键"
                            HidDescriptorSummary.Kind.TOUCH -> "触摸"
                            HidDescriptorSummary.Kind.KNOB -> "旋钮"
                            HidDescriptorSummary.Kind.TELEPHONY -> "电话键"
                            HidDescriptorSummary.Kind.NONE -> "未识别"
                        }
                    "uuid=$uuid $kind"
                }
            log("AIRPLAY: HID 设备画像 = $profiled")
            if (mediaKeyUuids.isEmpty()) {
                log(
                    "AIRPLAY: ⚠ HID 无媒体键设备——方向盘切歌只能靠 iAP2 0x6800/0x6802；" +
                        "车机不发 StartHID 这台车就永远收不到按键（不是 1.2.52 的位图解析问题）",
                )
            } else {
                log("AIRPLAY: ✓ HID 媒体键设备 uuid=${mediaKeyUuids.joinToString("/")}——方向盘切歌走事件通道 hidSendReport")
            }
        }
        val info =
            SetupInfo(
                eventPort = portOf(root["eventPort"]),
                timingPort = portOf(root["timingPort"]),
                keepAlivePort = root["keepAlivePort"]?.let(::portOf)?.takeIf { it != 0 },
                enabledFeatures = enabledFeatures,
                displayWidth = carDisplay?.width ?: fallbackDisplay.first,
                displayHeight = carDisplay?.height ?: fallbackDisplay.second,
                // 来源标记：UI 要据此区分「车机通告的」与「手机兜底的」，
                // 后者意味着车机没执行 /info，画面比例与触摸都可能不准。
                displayFromCar = carDisplay != null,
                // /info 主屏的显示屏 UUID（真实 iPhone 会把它回填进屏幕流 SETUP）。
                // 取**选中那块屏**的 uuid，不是 displays[0] 的——多屏车机上两者不是一回事，
                // 车机会校验这个 uuid 与它下发的一致性。
                displayUuid = selected?.uuid,
                // 0 = 车机没声明。**不能兜成 30**：以前这里写 `?: 30`，凭空给一个
                // 「车机要求 30fps」的画像，下游再也分不清「车机要 30」和「车机什么都没说」。
                // 目标帧率的判定是「车机说了跟车机、没说按 60」（见 video/StreamFps.kt），
                // 兜底值必须在源头保留「未声明」这一个状态。参考 CarVeX 的参数决策：
                // 取「接收端声明」与「宿主能力」的较小值，未声明就别替它编一个。
                maxFps = selected?.maxFps ?: 0,
                // 「这台车有没有能承载方向盘媒体键的 HID 设备」——由描述符画像判定。
                // 会话层据此在「一直没收到按键」时把结论写成实话（不是我们的解析问题）。
                hasMediaKeyHid = mediaKeyUuids.isNotEmpty(),
                hidDeviceUuids = parsedHidUuids,
                hidDescriptors = parsedHidDescriptors,
                // 奥迪 MMI 0000 声明 true：屏幕流 keepAlive 用 opcode=5 带 bplist 统计体
                keepAliveSendStatsAsBody = (infoRoot?.get("keepAliveSendStatsAsBody") as? Boolean) == true,
                // 仪表屏投屏目标（/info displays[] 中主屏之外的第二块屏）；null = 不可投
                altScreenUuid = altScreen?.uuid,
                altScreenWidth = altScreen?.width ?: 0,
                altScreenHeight = altScreen?.height ?: 0,
                altScreenMaxFps = altScreen?.maxFps ?: 0,
                // 声明类字段一律以 /info 为准（SETUP 响应里没有这几项）；infoRoot 为空
                // （没拉到 /info）时退回 SETUP 响应，最终还是 null = 未声明。
                extendedFeatures = CarCapabilityList.extendedFeatures(infoRoot ?: root),
                keepAliveLowPower = CarCapabilityList.supportsLowPowerKeepAlive(infoRoot ?: root),
                bluetoothIds = CarCapabilityList.bluetoothIds(infoRoot ?: root),
            )
        log(
            "AIRPLAY: ✓ SETUP 完成 eventPort=${info.eventPort} timingPort=${info.timingPort} " +
                "keepAlive=${info.keepAlivePort ?: "无"} features=${info.enabledFeatures} " +
                "display=${info.displayWidth}x${info.displayHeight}@" +
                (if (info.maxFps > 0) "${info.maxFps}fps" else "车机未声明fps") +
                (if (info.displayFromCar) "" else "（车机未通告·手机兜底）") +
                " displayUuid=${info.displayUuid}",
        )
        // 声明类字段单独一行：它决定「哪些可选键能发」，与上面那行混在一起会被截断。
        log("AIRPLAY: /info 声明 ${CarCapabilityList.summary(infoRoot ?: root)}")
        return info
    }

    /**
     * 拉 `/info` 并做完整取证（状态行 / body 长度 / 解析异常 / 原始 hex）。
     *
     * 此前的写法是 `catch (_: Exception) { null }`——车机一拒绝就彻底静默（2026-10-20
     * 宝马 iD9：`/info 字段` 那行日志根本没出现，只有 `uuids=[]` 和 `displayUuid=null`）。
     * 会话内被拒时再补一次**独立短连接**探测：接收端的 AirPlay 服务通常允许未绑定
     * 会话的 `/info`（能力查询），而活跃会话内的 `/info` 反而常被按 455/403 拒掉。
     */
    private fun loadInfoWithDiagnostics(): Map<*, *>? {
        var statusLine = "未请求"
        var body = ByteArray(0)
        try {
            val first = requestInfo()
            statusLine = first.first
            body = first.second
            if (!statusLine.contains("200") || body.isEmpty()) {
                log("AIRPLAY: /info 首次 [$statusLine] body=${body.size}B → 800ms 后重试一次")
                Thread.sleep(800)
                ensureConnected(2_000)
                val retry = requestInfo(5_000)
                log("AIRPLAY: /info 重试 [${retry.first}] body=${retry.second.size}B")
                if (retry.first.contains("200") && retry.second.isNotEmpty()) {
                    statusLine = retry.first
                    body = retry.second
                }
            }
        } catch (error: Exception) {
            log("AIRPLAY: /info 请求异常 - ${error.javaClass.simpleName}: ${error.message}")
        }
        parseInfoBody(statusLine, body)?.let { return it }
        scheduleSideProbe()
        return null
    }

    /**
     * 延后 [delayMillis] 再走侧信道 `/info`。
     *
     * 为什么不当场探：会话刚建立的头 20 秒正是最关键取证窗口（车机订阅、每秒 `/command`、
     * 隧道 CSM）。万一副连接让车机把主会话拆了，我们就丢掉整轮证据。延后探测即使出事，
     * 也能带着完整日志回来定位。
     *
     * 探到 HID 设备就立刻补发 `hidSetInputMode`——触摸可能当场生效（显示屏几何本轮已定，
     * 改不了，但输入通路可以不重建会话就补上）。
     */
    private fun scheduleSideProbe(delayMillis: Long = 25_000) {
        Thread(
            {
                runCatching { Thread.sleep(delayMillis) }
                val info = probeInfoOnSideConnection() ?: return@Thread
                val uuids =
                    (info["hidDevices"] as? List<*>).orEmpty().mapNotNull { entry ->
                        val hid = entry as? Map<*, *> ?: return@mapNotNull null
                        when (val raw = hid["uuid"]) {
                            is Number -> raw.toString()
                            is String -> raw
                            else -> null
                        }
                    }
                if (uuids.isEmpty()) {
                    log("AIRPLAY: 侧信道 /info 成功但车机未声明 HID 设备 → 触摸不走 AirPlay HID 通路")
                    return@Thread
                }
                log("AIRPLAY: 侧信道拿到 HID 设备 $uuids → 补发 hidSetInputMode（触摸可能立即生效）")
                uuids.forEach { uuid -> runCatching { sendHidSetInputMode(uuid, mode = 0) } }
            },
            "info-side-probe",
        ).apply { isDaemon = true }.start()
    }

    /** `/info` 报文 → 字典。失败时把原因与原始 hex 落日志，并缓存到 negotiatedInfo。 */
    private fun parseInfoBody(
        statusLine: String,
        body: ByteArray,
    ): Map<*, *>? {
        log("AIRPLAY: /info 应答 [$statusLine] body=${body.size}B")
        if (body.isEmpty()) return null
        val info =
            try {
                val result = BinaryPlist.parseRecovered(body)
                result.note?.let { log("AIRPLAY: /info $it") }
                result.value as? Map<*, *>
            } catch (error: IllegalArgumentException) {
                log("AIRPLAY: /info plist 解析失败 - ${error.message}")
                log("AIRPLAY: /info 原始体（${body.size}B）hex=" + hexDump(body, 320))
                null
            }
        if (info == null) return null
        logInfoSummary(info)
        negotiatedInfo = info
        return info
    }

    /**
     * 独立短连接探测 `/info`（不加密、不带会话）：会话内被拒时的兜底。
     *
     * 只新建一条 TCP，发 `GET /info` 读完一条报文就关闭——不碰控制通道的状态机，
     * 车机若不认（455/403/超时）只是白跑一趟，不会影响已经跑起来的视频流。
     */
    private fun probeInfoOnSideConnection(timeoutMillis: Int = 4_000): Map<*, *>? {
        val target = endpoint
        if (target.airPlayPort <= 0) return null
        val host =
            activeHost ?: EndpointHosts.candidates(target.ipAddresses).firstOrNull() ?: return null
        var probe: Socket? = null
        return try {
            log("AIRPLAY: /info 侧信道探测 → $host:${target.airPlayPort}（独立短连接，不碰会话）")
            probe =
                Socket().apply {
                    connect(InetSocketAddress(resolveAddress(host), target.airPlayPort), timeoutMillis)
                    soTimeout = timeoutMillis
                }
            val payload = BinaryPlist.encode(linkedMapOf<String, Any?>())
            val head =
                "GET /info RTSP/1.0\r\n" +
                    "CSeq: 1\r\n" +
                    "User-Agent: AirPlay/$SENDER_SOURCE_VERSION\r\n" +
                    "Content-Type: application/x-apple-binary-plist\r\n" +
                    "Content-Length: ${payload.size}\r\n\r\n"
            probe.getOutputStream().apply {
                write(head.toByteArray(Charsets.US_ASCII) + payload)
                flush()
            }
            val input = probe.getInputStream()
            val collected = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            var expected = -1
            while (true) {
                val count =
                    try {
                        input.read(chunk)
                    } catch (_: java.net.SocketTimeoutException) {
                        -1
                    }
                if (count < 0) break
                collected.write(chunk, 0, count)
                val bytes = collected.toByteArray()
                if (expected < 0) {
                    val separator = indexOf(bytes, HEAD_SEPARATOR)
                    if (separator >= 0) {
                        val (_, contentLength) =
                            parseRtspHead(String(bytes, 0, separator, Charsets.ISO_8859_1))
                        expected = separator + HEAD_SEPARATOR.size + contentLength
                    }
                }
                if (expected >= 0 && bytes.size >= expected) break
            }
            val bytes = collected.toByteArray()
            val separator = indexOf(bytes, HEAD_SEPARATOR)
            if (separator < 0) {
                log("AIRPLAY: /info 侧信道无有效应答（${bytes.size}B，车机可能只服务已绑定会话）")
                return null
            }
            val headText = String(bytes, 0, separator, Charsets.ISO_8859_1)
            val (line, contentLength) = parseRtspHead(headText)
            val bodyStart = separator + HEAD_SEPARATOR.size
            val infoBody = bytes.copyOfRange(bodyStart, minOf(bodyStart + contentLength, bytes.size))
            return parseInfoBody("侧信道 $line", infoBody)
        } catch (error: Exception) {
            log("AIRPLAY: /info 侧信道失败 - ${error.javaClass.simpleName}: ${error.message}")
            null
        } finally {
            runCatching { probe?.close() }
        }
    }

    class SetupInfo(
        val eventPort: Int,
        val timingPort: Int,
        val keepAlivePort: Int?,
        val enabledFeatures: List<String>,
        /** 主显示屏参数（/info displays[0]，跟随接收端当前屏幕方向）。 */
        val displayWidth: Int,
        val displayHeight: Int,
        /**
         * 宽高是否真的来自车机（/info displays[0]）。
         *
         * false = 车机没通告、按手机横屏兜底——此时「车机分辨率」无从谈起，
         * UI 必须照实标注，不能把兜底值当成车机参数展示。
         */
        val displayFromCar: Boolean = false,
        val displayUuid: String?,
        /**
         * 车机声明的解码帧率上限（`/info displays[0].maxFPS`）。
         *
         * **0 = 车机没声明**，不是「0fps」。目标帧率由 `video/StreamFps.kt` 判定：
         * 有值跟随、0 按 60 声明。
         */
        val maxFps: Int,
        /**
         * 车机有没有声明「能承载方向盘媒体键」的 HID 设备（画像判据见
         * [HidDescriptorSummary]）。false 表示这台车的媒体键只能走 iAP2
         * `0x6800`/`0x6802`——车机不发 StartHID 就永远收不到。
         */
        val hasMediaKeyHid: Boolean = false,
        /** /info hidDevices[].uuid 列表（0=触摸、1=旋钮；DiPlay 同款编号）。 */
        val hidDeviceUuids: List<String> = emptyList(),
        /**
         * uuid → HID 描述符。媒体键（Consumer Control）的 Array 报告字节是 Usage 数组下标，
         * 必须解析描述符才能得到正确映射（奥迪实测：按下「下一首」收 0x05=usages[5]=0xB5）。
         */
        val hidDescriptors: Map<String, ByteArray> = emptyMap(),
        /**
         * `/info.keepAliveSendStatsAsBody`：屏幕流 keepAlive 帧是否携带统计体
         * （true → opcode=5 + bplist；false → opcode=2 空帧）。奥迪 3315 为 true。
         */
        val keepAliveSendStatsAsBody: Boolean = false,
        /**
         * `/info.extendedFeatures` 扩展特性清单（AIS Table 23-33）。
         *
         * **null = 车机没声明这个键**（老固件/非无线），不是「什么都不支持」。
         * 判定统一走 [CarCapabilityList.supportsExtended] 的三态。
         */
        val extendedFeatures: List<String>? = null,
        /** 车机是否声明 `keepAliveLowPower`（23.3.2.7，无媒体流时只发 UDP 保活）。 */
        val keepAliveLowPower: Boolean = false,
        /** 车机蓝牙模块 MAC 清单（`bluetoothIDs`；`disableBluetooth` 的前置）。 */
        val bluetoothIds: List<String> = emptyList(),
        /**
         * 仪表屏/副屏投屏目标（`/info displays[]` 中主屏之外、带 uuid 的第二块屏）。
         * null = 不投仪表屏（车机未声明 altScreen 或没有第二块屏）。
         */
        val altScreenUuid: String? = null,
        val altScreenWidth: Int = 0,
        val altScreenHeight: Int = 0,
        val altScreenMaxFps: Int = 0,
    ) {
        /**
         * 车机是否声明并具备仪表屏投屏条件：SETUP 应答 `enabledFeatures` 含 `altScreen`
         *（车机支持 ∩ 手机提议）**且** `/info displays[]` 给出了带 uuid 的第二块屏。
         */
        val altScreenSupported: Boolean
            get() =
                altScreenUuid != null &&
                    enabledFeatures.any { it.equals("altScreen", ignoreCase = true) }
    }

    /** 屏幕流协商结果。 */
    class ScreenStreamInfo(
        val streamConnectionId: Long,
        val dataPort: Int,
        /** 帧加密方式：ChaCha20（已配对）或 AES-128-CTR（未配对会话）。 */
        val cipher: StreamFrameCipher,
    )

    /**
     * iAP 隧道（type-130 DataStream，对照 DiPlay IapTunnel）：现代 CarPlay 的 iAP2
     * EA 数据通道——**车机→手机的 iAP2 消息（含触摸 HID）走这条加密 TCP**，
     * 手机→车机走事件通道 iAPSendMessage 命令（[sendIap]）。
     * 线格式：ChaCha 帧（2B LE 长度作 AAD + 密文 + 16B tag，nonce=8B LE 计数器，
     * 密钥 = HKDF(shared, "DataStream-Salt$seed", "DataStream-Output-Encryption-Key")）
     * ⊃ APTransportPackage（4B BE 总长，32B 头，偏移 16 处 type="comm"）→ body = iAP2 消息。
     */
    inner class IapTunnelClient(
        val socket: Socket,
        private val readKey: ByteArray,
        private val logPrefix: String = "TUNNEL",
        private val writeKey: ByteArray = readKey,
    ) : VirtualIap2Link.TunnelWriter {
        @Volatile
        var messageCount = 0
            private set

        /** 车机→手机 iAP2 消息回调（CSM 帧字节）。 */
        var onIapMessage: ((Iap2Csm.Frame) -> Unit)? = null

        private val parser =
            Iap2Csm
                .Parser()

        private val writeLock = Any()
        private var writeCounter = 0L
        /** APTransportPackage 序号（增强开关下写在偏移 20..28），与 ChaCha nonce 计数独立。 */
        private var packageSequence = 1L
        private var writeFailureLogged = false
        /** 「一次写出里含多帧」只在首轮记一行：常态是否合并，一眼能看出来。 */
        @Volatile
        private var splitLogged = false

        /**
         * 手机→接收端方向（隧道）写入：DiPlay 的隧道链路引擎**只从 TCP socket 读**
         * （AirPlayIapTunnelStream 的 inbound=IapTunnel/TCP，outbound=事件通道），
         * 因此发送端必须把 iAP2 链路字节以「ChaCha 帧（2B LE 长度作 AAD + 密文 + 16B tag）
         * ⊃ APTransportPackage（4B BE 总长、偏移 16 处 type="comm"）」写进该 socket。
         * 密钥默认与读取方向同源（OUTPUT 标签 = 手机→接收端方向，2026-08 对照源码确认）；
     * 通道增强开关打开时改为 INPUT/OUTPUT 双密钥，见 [IapTunnelCompat.tunnelKeys]。
         * 返回是否写出（socket 关闭/异常返回 false，调用方仅记录一次）。
         */
        override fun writeIapBytes(bytes: ByteArray): Boolean {
            if (socket.isClosed || !socket.isConnected || bytes.isEmpty()) return false
            // **一帧一个传输单元**：链路引擎的输出缓冲里常常连着好几帧（SYN 标记 + 应答 +
            // 数据帧），合成一个包写出去会让按「一次传输一个 iAP2 包」解析的接收端错位，
            // 表现为投屏中途随机卡死（依据见 [Iap2LinkPacket.splitFrames]）。
            // 切不开时 splitFrames 原样返回一个元素，行为与旧实现一致。
            val frames = Iap2LinkPacket.splitFrames(bytes)
            if (frames.size <= 1) return writeIapPackage(bytes)
            if (!splitLogged) {
                splitLogged = true
                log("$logPrefix: 输出缓冲含 ${frames.size} 帧 → 已按帧拆成 ${frames.size} 个传输单元")
            }
            for (frame in frames) {
                if (!writeIapPackage(frame)) return false
            }
            return true
        }

        /** 把一段链路字节封成**一个** comm 包写出（[writeIapBytes] 的单包实现）。 */
        private fun writeIapPackage(bytes: ByteArray): Boolean = writeTransportPackage(bytes)

        /**
         * 32B APTransportPackage 统一封装。
         *
         * - 数据帧：偏移 16 写 `comm`；增强开关下偏移 20..28 写自增序号。
         * - 保活帧：偏移 4 写 `sync`/`rply`，偏移 16 全 0，20..28 回填对端序号。
         */
        private fun writeTransportPackage(
            payload: ByteArray,
            keepaliveTag: String? = null,
            echoSequence: ByteArray? = null,
        ): Boolean {
            if (socket.isClosed || !socket.isConnected) return false
            return try {
                val size = TUNNEL_PACKAGE_HEADER_BYTES + payload.size
                val plain = ByteArray(size)
                plain[0] = (size ushr 24).toByte()
                plain[1] = (size ushr 16).toByte()
                plain[2] = (size ushr 8).toByte()
                plain[3] = size.toByte()
                if (keepaliveTag != null) {
                    keepaliveTag.toByteArray(Charsets.US_ASCII).copyInto(plain, 4)
                } else {
                    "comm".toByteArray(Charsets.US_ASCII).copyInto(plain, 16)
                }
                if (AirPlayTransportOption.enhanced && plain.size >= 28) {
                    val sequence =
                        if (echoSequence != null && echoSequence.size >= 8) {
                            echoSequence.copyOfRange(0, 8)
                        } else {
                            ByteArray(8) { index -> (packageSequence ushr (56 - index * 8)).toByte() }
                        }
                    sequence.copyInto(plain, 20)
                    if (echoSequence == null) packageSequence++
                }
                payload.copyInto(plain, TUNNEL_PACKAGE_HEADER_BYTES)
                val aad =
                    byteArrayOf(
                        (size and 0xFF).toByte(),
                        ((size ushr 8) and 0xFF).toByte(),
                    )
                // 计数器自增必须与写 socket 同锁：ChaCha nonce 乱序 = 对端解密失败
                synchronized(writeLock) {
                    val sealed =
                        AirPlayCrypto.chachaSeal(
                            writeKey,
                            AirPlayCrypto.nonce64(writeCounter++),
                            plain,
                            aad,
                        )
                    val output = socket.getOutputStream()
                    output.write(aad)
                    output.write(sealed)
                    output.flush()
                }
                writeFailureLogged = false
                true
            } catch (error: IOException) {
                if (!writeFailureLogged) {
                    writeFailureLogged = true
                    log("$logPrefix: 写出失败 - ${error.message}")
                }
                false
            }
        }

        /** 收到 32B `sync` 保活包：原样带回 8B 序号并以 `rply` 回包。 */
        private fun writeKeepaliveReply(sequence: ByteArray) {
            if (writeTransportPackage(ByteArray(0), keepaliveTag = "rply", echoSequence = sequence)) {
                log("$logPrefix: 收到 sync 保活 → 回 rply（8B seq 原样带回）")
            }
        }

        fun startReading() {
            Thread({
                val input = socket.getInputStream()
                var pending = ByteArray(0)
                var plaintext = ByteArray(0)
                val buffer = ByteArray(16 * 1024)
                try {
                    while (socket.isClosed == false) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        pending += buffer.copyOf(count)
                        val decrypted = decryptFrames(pending)
                        pending = decrypted.second
                        plaintext += decrypted.first
                        plaintext = parsePackages(plaintext)
                    }
                    log("$logPrefix: 通道关闭（EOF），共 $messageCount 条 iAP2 消息")
                } catch (error: IOException) {
                    log("$logPrefix: 读取结束 - ${error.message}")
                }
            }, "iap-tunnel-reader").apply {
                isDaemon = true
                start()
            }
        }

        /** ChaCha 帧解密（与 ControlCipher 同帧格式，独立计数器/密钥）。 */
        private fun decryptFrames(buffer: ByteArray): Pair<ByteArray, ByteArray> {
            val output = ArrayList<ByteArray>()
            var offset = 0
            while (buffer.size - offset >= 2) {
                val length = (buffer[offset].toInt() and 0xFF) or ((buffer[offset + 1].toInt() and 0xFF) shl 8)
                val frameLength = 2 + length + 16
                if (buffer.size - offset < frameLength) break
                val aad = buffer.copyOfRange(offset, offset + 2)
                val sealed = buffer.copyOfRange(offset + 2, offset + frameLength)
                val plain =
                    AirPlayCrypto.chachaOpen(
                        readKey,
                        AirPlayCrypto.nonce64(tunnelReadCounter++),
                        sealed,
                        aad,
                    )
                output += plain
                offset += frameLength
            }
            val rest = buffer.copyOfRange(offset, buffer.size)
            return if (output.isEmpty()) ByteArray(0) to rest else output.reduce { a, b -> a + b } to rest
        }

        /** APTransportPackage 解析：4B BE 总长，32B 头，偏移 16 type="comm" → body=iAP2。 */
        private fun parsePackages(buffer: ByteArray): ByteArray {
            var offset = 0
            while (buffer.size - offset >= 32) {
                val size =
                    ((buffer[offset].toInt() and 0xFF) shl 24) or
                        ((buffer[offset + 1].toInt() and 0xFF) shl 16) or
                        ((buffer[offset + 2].toInt() and 0xFF) shl 8) or
                        (buffer[offset + 3].toInt() and 0xFF)
                if (size < 32 || buffer.size - offset < size) break
                if (AirPlayTransportOption.enhanced) {
                    val tag = String(buffer, offset + 4, 4, Charsets.US_ASCII)
                    if (tag == "sync") {
                        writeKeepaliveReply(buffer.copyOfRange(offset + 20, minOf(offset + 28, offset + size)))
                        offset += size
                        continue
                    }
                }
                val messageType = String(buffer, offset + 16, 4, Charsets.US_ASCII)
                if (messageType == "comm") {
                    val body = buffer.copyOfRange(offset + 32, offset + size)
                    onIapBytes(body)
                }
                offset += size
            }
            return buffer.copyOfRange(offset, buffer.size)
        }

        private fun onIapBytes(bytes: ByteArray) {
            messageCount++
            val frames = parser.offer(bytes)
            for (frame in frames) {
                // hex 格式化有成本：只在真要打日志的分支里做（此前每条消息都先算一遍）
                if (messageCount <= 20) {
                    val hex = bytes.joinToString(" ") { "%02x".format(it) }
                    log(
                        "$logPrefix: iAP2 msg #$messageCount id=0x${frame.messageId.toString(16)} " +
                            "(${Iap2MessageIds.nameOf(frame.messageId)}) body=${frame.body.size}B " +
                            "hex=${hex.take(160)}",
                    )
                } else if (messageCount % 100 == 0) {
                    log("$logPrefix: iAP2 msg #$messageCount id=0x${frame.messageId.toString(16)} body=${frame.body.size}B")
                }
                // 摘要只留前 20 条，录制全量：车机的订阅/状态推送正是靠这里进来
                SessionTrace.csm(SessionTrace.Dir.RX, "airplay-iap", frame.messageId, frame.body)
                onIapMessage?.invoke(frame)
            }
        }

        private var tunnelReadCounter = 0L
    }

    /**
     * SETUP type-130 iAP 隧道并连接车机 dataPort。失败返回 null（会话继续，触摸不可用）。
     * 手机→车机方向用 [sendIap]（事件通道 iAPSendMessage）。
     */
    fun runIapTunnel(
        sessionKey: ByteArray?,
        enabledFeatures: List<String>? = null,
    ): IapTunnelClient? {
        // 隧道 socket 用 DataStream 密钥加密，未配对会话没有共享密钥可派生 → 跳过。
        if (sessionKey == null) {
            log("TUNNEL: 未配对会话没有共享密钥——跳过 iAP 隧道（触摸不可用）")
            return null
        }
        val enhanced = AirPlayTransportOption.enhanced
        if (enhanced && !IapTunnelCompat.iapChannelAllowed(enabledFeatures, negotiatedInfo?.get("features"))) {
            log("TUNNEL: 能力协商明确不含 iAPChannel——按门控跳过 type-130 隧道")
            return null
        }
        val host = receiverHost() ?: return null
        val seed = (System.currentTimeMillis() % 0x7FFF_FFFFL) + 1L
        val connectionId = java.security.SecureRandom().nextLong() and Long.MAX_VALUE or 1L
        val streamSpec =
            linkedMapOf<String, Any?>(
                "type" to 130L,
                "clientTypeUUID" to IAP_DATASTREAM_UUID,
                "seed" to seed,
                "streamConnectionID" to connectionId,
            )
        if (enhanced) {
            // 外部规范补全的五个字段：只有开关打开时才发，老车机 SETUP 字节不变。
            streamSpec["controlType"] = 2L
            streamSpec["clientUUID"] = UUID.randomUUID().toString().uppercase()
            streamSpec["channelID"] = IapTunnelCompat.channelId(
                DeviceIdentity.cachedBluetoothMac() ?: DeviceIdentity.PLACEHOLDER_MAC,
            )
            streamSpec["wantsDedicatedSocket"] = true
            streamSpec["sendMessageAsIs"] = true
        }
        val body =
            BinaryPlist.encode(
                linkedMapOf(
                    "streams" to listOf(streamSpec),
                ),
            )
        val (statusLine, responseBody) =
            try {
                request("SETUP", "/", body, contentType = "application/x-apple-binary-plist")
            } catch (error: IOException) {
                log("TUNNEL: SETUP 失败 - ${error.message}")
                return null
            }
        if (!statusLine.contains("200")) {
            log("TUNNEL: SETUP 应答 [$statusLine]（响应头：${lastResponseHeadOfRequest()}）")
            return null
        }
        val root =
            try {
                BinaryPlist.parse(responseBody) as? Map<*, *>
            } catch (_: IllegalArgumentException) {
                null
            } ?: run {
                log("TUNNEL: SETUP 应答解析失败")
                return null
            }
        val streams = root["streams"] as? List<*>
        val stream = streams?.firstOrNull() as? Map<*, *>
        val dataPort = ((stream?.get("dataPort") as? Long) ?: 0L).toInt() and 0xFFFF
        if (dataPort == 0) {
            log("TUNNEL: SETUP 应答无 dataPort（streams=$streams）")
            return null
        }
        val sharedKey =
            AirPlayCrypto.hkdfSha512(
                sessionKey,
                "DataStream-Salt$seed".toByteArray(Charsets.US_ASCII),
                "DataStream-Output-Encryption-Key".toByteArray(Charsets.US_ASCII),
            )
        // 增强开关下收发各用独立密钥；关掉时依然共用 OUTPUT 密钥（旧行为）。
        val keys = if (enhanced) IapTunnelCompat.tunnelKeys(sessionKey, seed) else sharedKey to sharedKey
        val tcp =
            try {
                Socket()
            } catch (error: IOException) {
                return null
            }
        return try {
            tcp.tcpNoDelay = true
            tcp.connect(java.net.InetSocketAddress(host, dataPort), 5_000)
            if (AirPlayTransportOption.keepAlive) {
                TcpLiveness.configure(tcp, "iap-tunnel") { line -> log(line) }
            }
            log("TUNNEL: ✓ iAP 隧道已建立 $host:$dataPort（seed=$seed，增强=$enhanced）")
            val client = IapTunnelClient(tcp, keys.first, writeKey = keys.second)
            client.startReading()
            iapTunnel = client
            client
        } catch (error: IOException) {
            log("TUNNEL: TCP 连接失败 - ${error.message}")
            runCatching { tcp.close() }
            null
        }
    }

    /**
     * 隧道客户端引用（DiPlay 形态）：事件通道虚拟链路（[VirtualIap2Link]）的**出站方向**
     * 必须写进 type-130 TCP（DiPlay 的隧道链路引擎只从 TCP 读；其出站走事件通道，
     * 与我们被动接收一致）。无隧道（Audi 事件通道形态）时出站继续走事件通道 [sendIap]。
     */
    @Volatile
    private var iapTunnel: IapTunnelClient? = null

    private var sendIapCount = 0

    /**
     * 手机→车机 iAP2 消息：事件通道 iAPSendMessage 命令（对照 DiPlay sendIapMessage，
     * params 信封 + data 字节，catplay CommandIApSendMessage 同款）。
     */
    fun sendIap(data: ByteArray): Boolean {
        val sent =
            postEventCommand(
                linkedMapOf(
                    "type" to "iAPSendMessage",
                    "params" to linkedMapOf<String, Any?>("data" to data),
                ),
            )
        sendIapCount++
        if (sendIapCount <= 10) {
            log(
                "IAPLINK: tx(事件通道) ${data.size}B ok=$sent hex=" +
                    data.joinToString(" ") { "%02x".format(it) }.take(120),
            )
        }
        return sent
    }

    // ---- 事件通道上的虚拟 iAP2 链路 ----
    //
    // 奥迪实测（2026-10-11）：车机通过 iAPSendMessage 发来 iAP2 链路层 marker
    // （ff 55 02 00 ee 10）——它在事件通道上开了一条虚拟 iAP2 链路（type-130 TCP
    // 被车机拒绝：200 但无 dataPort）。EA 数据（触摸 HID）走这条链路。
    // 复用 [io.github.shaonialife.carptocar.carplay.iap2.Iap2LinkEngine] 完成握手与帧收发。

    @Volatile
    private var iapLink: VirtualIap2Link? = null

    /**
     * 车机媒体键回调（方向盘/面板的上一曲、下一曲）。
     *
     * 通路：事件通道 → iAPSendMessage → iAP2 控制会话 `0x6802 AccessoryHIDReport`
     * → [ConsumerKeys] 映射成 Android KeyEvent → 本回调。由 SessionController 注入
     * `dispatchMediaKey`（与 HID 直投那条路合并处理）。
     */
    var onMediaKey: ((Int) -> Unit)? = null

    /**
     * 车机 `/feedback` 报音频欠载时的回调（队列治理，默认 null）。
     *
     * 判据见 [trackFeedbackClock]：`sampleTime` 停滞或消费倍率 < [RATE_ALERT_LOW]。
     * 由 SessionController 注入，惰性转发给当前 audioSender（它可能还没建好或已重建）。
     * null 时跟踪逻辑完全跳过，不产生任何行为差异。
     */
    var onAudioUnderflow: (() -> Unit)? = null

    /**
     * 「能力清单已按 [FeatureTrimOption] 裁剪」只报一次（每个 client 实例一次）。
     *
     * SETUP 会为屏幕 / 音频 / 隧道各发一次，同一个裁剪结果没必要打三遍；但本轮到底裁没裁
     * 必须能从日志里查——否则排查「连上后某个功能半开」时无法确认是不是这项在起作用。
     */
    @Volatile
    private var featureTrimLogged = false

    /** 上一次 feedback 的音频流时钟（按 streamConnectionID 隔离，避免多流串台）。 */
    private val feedbackClocks = HashMap<Long, FeedbackClock>()

    private data class FeedbackClock(
        val sampleTime: Double,
        val atMs: Long,
        val rate: Double,
    )

    /**
     * 车机 HID 报告「全松开」时本次释放的 usage 集合（1.2.22）。
     *
     * 由 [VirtualIap2Link] 在状态式报告的下跳沿给出，SessionController 据此判断是否
     * 需要给语音键补 `KEYCODE_VR_STOP`（仅长按时）。
     */
    var onHidKeysReleased: ((Set<Int>) -> Unit)? = null

    /**
     * 车机定位回调（iAP2 `0xFFFB LocationInformation`，~1Hz）。
     *
     * 通路：隧道 iAP2 控制会话 → 0xFFFB → [VirtualIap2Link] 抽出 NMEA 句子 →
     * 本回调。由 SessionController 注入，转成 CarLife 的 0x18010 发给 CarLife+。
     * null = 只记日志、不转发。
     */
    var onLocationSamples: ((List<String>) -> Unit)? = null

    /**
     * 「正在播放」信息提供者（歌名/歌手/专辑/播放状态），供虚拟 iAP2 链路的 0x5001
     * NowPlayingUpdate 使用。由 SessionController 在会话建立时注入（数据源 = CarLife
     * 内置播放器经 0x10035 推来的歌名）。null = 始终发空态。
     */
    var nowPlayingSource: (() -> CarPlayNowPlaying?)? = null
    internal var nowPlayingOverride: (() -> CarPlayNowPlaying?)? = null

    /**
     * 封面字节提供者：入参是 `0x5001` 里声明的 `artworkId`，返回 JPEG 原始字节。
     *
     * 封面**不走 0x5001 的报文体**（那里只有一个单字节编号），而是在 iAP2 文件传输
     * 会话（session 12）上把图传过去，见 [io.github.shaonialife.carptocar.carplay.iap2.Iap2ArtworkTransfer]。
     * 由 SessionController 注入（图源 = 系统媒体会话的 album art，缩到车机落盘尺寸）。
     * null = 只发歌名，不传封面。
     */
    var artworkSource: ((Int) -> ByteArray?)? = null

    /**
     * 车机 CANCEL 封面传输的回调（入参 = transferId）。由 SessionController 注入，
     * 用于清掉那一侧的封面状态，让同一张图换新 id 重传。见
     * [VirtualIap2Link.onArtworkCancelled]。
     */
    var onArtworkCancelled: ((Int) -> Unit)? = null

    /**
     * 通话状态提供者（iAP2 `CallState`：0=无通话、1=来电、2=拨出、3=通话中），
     * 供虚拟 iAP2 链路的 0x4155 CallStateUpdate 使用。
     *
     * 由 SessionController 在会话建立时注入，数据源是 `AudioManager.mode`
     * （`IN_CALL`/`IN_COMMUNICATION` → 通话中，`RINGTONE` → 来电）。null = 恒报无通话。
     */
    var callStateSource: (() -> Int)? = null

    /** 虚拟链路唯一实例（出站路由/三形态语义见 [VirtualIap2Link]）。 */
    private fun obtainIapLink(): VirtualIap2Link =
        iapLink ?: synchronized(this) {
            iapLink
                ?: VirtualIap2Link(
                    log = { line -> log(line) },
                    sendEventIap = ::sendIap,
                    sendControlIap = ::postControlIap,
                    tunnelWriter = { iapTunnel },
                    alive = { socket?.isClosed == false },
                    mfiContext = context,
                    nowPlayingProvider = { nowPlayingSource?.invoke() },
                    nowPlayingOverride = { nowPlayingOverride?.invoke() },
                    callStateProvider = { callStateSource?.invoke() ?: 0 },
                    artworkProvider = { id -> artworkSource?.invoke(id) },
                    controlChannelEnabled = { cipher != null },
                    deviceUuidProvider = { DeviceIdentity.deviceUuid(sessionDeviceId ?: setupDeviceId()) },
                    holdLyricsDuringGaps =
                        (negotiatedInfo?.get("model") as? String).equals("MB_D-M-6", ignoreCase = true),
                ).also {
                    it.onMediaKey = { keyCode -> onMediaKey?.invoke(keyCode) }
                    it.onHidKeysReleased = { usages -> onHidKeysReleased?.invoke(usages) }
                    it.onLocationSamples = { sentences -> onLocationSamples?.invoke(sentences) }
                    it.onArtworkCancelled = { id -> onArtworkCancelled?.invoke(id) }
                    it.begin()
                    iapLink = it
                }
        }

    /** 车机 iAPSendMessage 字节入口（SessionController 事件命令处理器调用）。 */
    fun onIapEventBytes(data: ByteArray) {
        obtainIapLink().onCarBytes(data)
    }

    /**
     * iAP2 控制会话是否已就绪（链路 NORMAL **且** MFi 应答完成）。
     *
     * 未建链路时返回 false——不在这里 `obtainIapLink()`，否则一个只读判断会把
     * 链路提前创建出来，改变 `armMib3` 的布防时机。
     */
    val controlSessionReady: Boolean
        get() = iapLink?.controlSessionReady == true

    /**
     * 等 iAP2 控制会话就绪，最多 [timeoutMs]。
     *
     * 4580 的 HMI 要等 `required IAP2 information` 齐了才激活 CarPlay，在那之前
     * 发出去的 RECORD 它不认（固件 `CCarPlayTestController` 的
     * "Waiting for required IAP2 information"）。所以屏幕激活要能排到就绪之后。
     *
     * 返回 false 不代表出错，只代表「没等到」——调用方据此保持已发的激活，不重发。
     */
    fun awaitControlSession(timeoutMs: Long = 4_000): Boolean {
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (controlSessionReady) return true
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return controlSessionReady
    }

    /**
     * 主动补推一次 0x5001（见 [VirtualIap2Link.pushNowPlaying]）。
     * quiet = 播放位置逐秒补推：照常发包，但不刷日志。
     * lyricOnly = 只有歌词行推进时才补推（歌名没变、仅歌词换了下一句）。
     */
    fun pushNowPlaying(
        quiet: Boolean = false,
        lyricOnly: Boolean = false,
    ): Boolean = iapLink?.pushNowPlaying(quiet, lyricOnly) == true

    /**
     * 通话状态变化时主动补推一次 0x4155（见 [VirtualIap2Link.pushCallState]）。
     *
     * **必须在通话音频档 SETUP 成功之后调用**：车机收到「通话中」立刻切音频路由，
     * 那时通话流若还没建，它切过去只能拿到一条空流。
     */
    fun pushCallState() {
        iapLink?.pushCallState()
    }

    /**
     * CarLife 导航诱导到达时主动补推 iAP2 0x5201/0x5202（见 [VirtualIap2Link.pushRouteGuidance]）。
     * 是否真发由链路侧按「车机已订阅 0x5200」判断，这里只负责转发。
     */
    fun pushRouteGuidance() {
        iapLink?.pushRouteGuidance()
    }

    /** 导航心跳：只刷 0x5201，防止 DiPlay 30s 陈旧超时误清 HUD。 */
    fun pushRouteGuidanceHeartbeat() {
        iapLink?.pushRouteGuidanceHeartbeat()
    }

    /**
     * 被动优先的 MIB3 布防：`RECORD 200 OK` 激活会话后调用，先等待 [delayMs] 宽限窗口让主动发起
     * Wi-Fi iAP2 的接收端自行发 DETECT/SYN；仅在窗口内零协商入站时才主动补发一次 DETECT。
     */
    fun scheduleMib3VirtualLink(delayMs: Long = VirtualIap2Link.PASSIVE_PEER_GRACE_MS) {
        if (cipher == null) return
        if (iapTunnel != null) return
        obtainIapLink().scheduleMib3Arm(delayMs)
    }

    /** 构造 `POST /command disableBluetooth` 报文体（Apple CarPlay 规范 Table 23-26）。 */
    internal fun buildDisableBluetoothBody(deviceId: String): ByteArray =
        BinaryPlist.encode(
            linkedMapOf(
                "type" to "disableBluetooth",
                "params" to linkedMapOf<String, Any?>("deviceID" to deviceId),
            ),
        )

    /**
     * 通知车机退场经典蓝牙，把 iAP2 控制通道交接到 Wi-Fi（无线投屏控制协议 Table 23-26）。
     *
     * 仅在加密会话 `RECORD 200 OK` 后、`/info` 声明了 `bluetoothIDs` 且本机已解析出真实非占位
     * 蓝牙 MAC 时发送，每轮会话至多一次。
     */
    fun postDisableBluetooth(bluetoothIds: List<String>): Boolean {
        if (cancelled) return false
        val deviceId = sessionDeviceId ?: setupDeviceId()
        if (
            !AirPlaySessionPolicy.shouldSendDisableBluetooth(
                encryptedSession = cipher != null,
                bluetoothIds = bluetoothIds,
                deviceId = deviceId,
                placeholderMac = DeviceIdentity.PLACEHOLDER_MAC,
            )
        ) {
            return false
        }
        if (!disableBluetoothSent.compareAndSet(false, true)) return false
        val body = buildDisableBluetoothBody(deviceId)
        return try {
            val (statusLine, responseBody) =
                request(
                    "POST",
                    "/command",
                    body,
                    timeoutMillis = 2_000,
                    contentType = "application/x-apple-binary-plist",
                )
            val accepted = commandAccepted(statusLine, responseBody)
            val statusCode =
                if (responseBody.isNotEmpty()) {
                    runCatching { (BinaryPlist.parseRecovered(responseBody).value as? Map<*, *>)?.get("status") }.getOrNull()
                } else {
                    null
                }
            log(
                "AIRPLAY: disableBluetooth deviceID=$deviceId [$statusLine]" +
                    (if (statusCode != null) " status=$statusCode" else "") +
                    " 接受=$accepted",
            )
            accepted
        } catch (error: IOException) {
            log("AIRPLAY: disableBluetooth 失败 - ${error.message}")
            false
        }
    }

    /**
     * 导航播报压低 / 恢复（Apple CarPlay 规范 §23.3.7.1/.2）。
     *
     * 必须走**控制通道**的 POST /command：写在事件通道上奥迪 MIB3 根本不读
     * （与 [postControlIap] 同一条铁律）。**同步发送**——调用方必须先切到自己的
     * 后台线程（NavigationDucking 的 worker），绝不能在 9241 收帧线程上调用。
     *
     * @return true = 车机回 200；false = 明确拒绝或通道不可用。
     */
    fun postNavigationDucking(duck: Boolean): Boolean {
        val type = if (duck) "duckAudio" else "unduckAudio"
        val params = linkedMapOf<String, Any?>("durationMs" to 500L)
        if (duck) params["volume"] = -20.0
        val body = BinaryPlist.encode(linkedMapOf("type" to type, "params" to params))
        return try {
            val (statusLine, _) =
                request(
                    "POST",
                    "/command",
                    body,
                    timeoutMillis = 1_000,
                    contentType = "application/x-apple-binary-plist",
                )
            log("AIRPLAY: NAV-PROMPT $type [$statusLine]")
            statusLine.contains("200")
        } catch (error: IOException) {
            log("AIRPLAY: NAV-PROMPT $type 失败 - ${error.message}")
            false
        }
    }

    /**
     * 控制通道 iAPSendMessage 出站（MIB3）：手机侧 iAP2 链路帧**必须**走 RTSP 控制
     * 连接上的 POST /command——写在事件通道上时 MIB3 根本不读（DiPlay 宽容，奥迪
     * 不宽容；AADisplay Frida 结论）。串行执行器：不阻塞链路节拍线程，与
     * /feedback 心跳共用 request() 的 CSeq/写锁（线程安全设计见 AirPlayClient）。
     */
    private val controlIapTx =
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "mib3-iap-tx").apply { isDaemon = true }
        }
    private var controlIapCount = 0

    fun postControlIap(
        frame: ByteArray,
        isCurrentEpoch: () -> Boolean = { true },
    ) {
        controlIapTx.execute {
            try {
                // 每个链路包单独一次 iAPSendMessage：车机按 POST 边界取包，粘在一起的 9B 空 ACK 会被当成脏数据
                for (packet in Iap2LinkPacket.splitFrames(frame)) {
                    // 链路已重启/关闭：排队中的旧周期字节不再发出
                    if (!isCurrentEpoch()) return@execute
                    val body =
                        BinaryPlist.encode(
                            linkedMapOf(
                                "type" to "iAPSendMessage",
                                "params" to linkedMapOf<String, Any?>("data" to packet),
                            ),
                        )
                    val (statusLine, reply) =
                        request(
                            "POST",
                            "/command",
                            body,
                            contentType = "application/x-apple-binary-plist",
                        )
                    controlIapCount++
                    val head =
                        "IAPLINK: tx(控制通道) #$controlIapCount ${packet.size}B [$statusLine]" +
                            (if (reply.isEmpty()) "" else " resp=${reply.size}B hex=" + hexPrefix(reply))
                    if (controlIapCount <= 10 || controlIapCount % 50 == 0 || reply.isNotEmpty()) {
                        log(head)
                    }
                    // 车机可能把链路字节直接塞在应答体里（而不是另发事件通道）：认出来就喂给
                    // 链路引擎，别让它白躺在响应里。
                    if (reply.isNotEmpty() && looksLikeIapLink(reply)) {
                        log("IAPLINK: 控制通道应答内含链路字节 ${reply.size}B → 喂给链路引擎")
                        iapLink?.onCarBytes(reply, isCurrentEpoch)
                    }
                }
            } catch (error: IOException) {
                log("IAPLINK: 控制通道 POST 失败 - ${error.message}")
            }
        }
    }

    /** 应答体的十六进制前缀（诊断用，截断到 24 字节）。 */
    private fun hexPrefix(
        bytes: ByteArray,
        limit: Int = 24,
    ): String = bytes.take(limit).joinToString(" ") { "%02x".format(it) } + if (bytes.size > limit) "…" else ""

    /**
     * 报文全量十六进制（故障取证用）：默认最多 480 字节、每行 48 字节。
     * 排查车机 plist 解不出来时，只给 24 字节前缀看不到出错的对象，必须给全文。
     */
    private fun hexDump(
        bytes: ByteArray,
        limit: Int = 480,
        perLine: Int = 48,
    ): String {
        if (bytes.isEmpty()) return "（空）"
        val shown = minOf(bytes.size, limit)
        val builder = StringBuilder(shown * 3)
        var index = 0
        while (index < shown) {
            if (index > 0) builder.append("\n    ")
            val end = minOf(index + perLine, shown)
            for (position in index until end) {
                builder.append("%02x".format(bytes[position]))
                if (position != end - 1) builder.append(' ')
            }
            index = end
        }
        if (bytes.size > shown) builder.append(" …（共 ${bytes.size}B，只显示前 $shown）")
        return builder.toString()
    }

    /** 应答体是否是 iAP2 链路帧（marker 0xFF55 / 同步包 0xFF5A）。 */
    private fun looksLikeIapLink(bytes: ByteArray): Boolean =
        bytes.size >= 6 &&
            bytes[0] == 0xFF.toByte() &&
            (bytes[1] == 0x5A.toByte() || bytes[1] == 0x55.toByte())

    /** 音频流协商结果（RTP over UDP；密钥同视频流规则，盐用音频连接 ID）。 */
    class AudioStreamInfo(
        val streamConnectionId: Long,
        val dataPort: Int,
        val controlPort: Int,
        val streamKey: ByteArray,
        /** 协商出的采样率（Hz）：按车机声明选择，AudioSender 必须用同一值采集。 */
        val sampleRate: Int = 48_000,
    )

    /**
     * 端口解析：plist 端口是 u16，但部分固件按 2 字节有符号整数编码（>32767 读出为负），
     * 所以先取低 16 位再返回。
     *
     * **不能**借 [CarDisplayGeometry.positiveInt]：那个函数带 8192 上限（防分辨率字段
     * 解析错位），而 TCP 数据端口常态在 49152 以上，套上去会全变 0，视频口直接连不上。
     */
    private fun portOf(value: Any?): Int {
        val raw =
            when (value) {
                is Number -> value.toInt()
                is String -> value.trim().toIntOrNull() ?: 0
                else -> 0
            }
        return raw and 0xFFFF
    }

    /**
     * 车机没通告显示屏时的画布兜底：手机屏幕的**横屏**尺寸（长边为宽）。
     *
     * 旧代码写死 1080×2320——那是手机的**竖屏**分辨率，当成车机画布用必然比例全错
     * （画面转 90° 或被车机拉伸）。车机屏幕绝大多数是横向，按手机长边当宽至少能给出
     * 一个同数量级、同画幅比例的画布。注意这只是兜底，`displayFromCar=false` 时
     * UI 会明确标注，不能当成车机真实分辨率。
     */
    private fun phoneFallbackSize(): Pair<Int, Int> {
        val metrics = context?.resources?.displayMetrics
        val a = metrics?.widthPixels ?: 0
        val b = metrics?.heightPixels ?: 0
        if (a <= 0 || b <= 0) return 1280 to 720
        val wide = maxOf(a, b) / 2 * 2
        val short = minOf(a, b) / 2 * 2
        return wide to short
    }

    private companion object {
        val STATUS_200_REGEX = Regex("^(?:RTSP|HTTP)/[0-9.]+\\s+200(?:\\s|$)")
        /** 音频消费倍率告警下界（低于它算欠载，高于 [RATE_ALERT_HIGH] 是追赶不算）。 */
        const val RATE_ALERT_LOW = 0.95
        const val RATE_ALERT_HIGH = 1.05

        /**
         * RECORD 后多长内的 `Restoring LUM` 算「初始接管」而不是用户让屏（毫秒）。
         * 宝马 MGU-81 实测 1~15ms 到达；2 秒留足慢车机的事件通道延迟，又不会把
         * 用户随后切倒车影像的动作误吞。
         */
        const val INITIAL_TAKE_GRACE_MS = 2_000L

        /** 主屏视频流类型（对照接收端 STREAM_TYPE_MAIN_SCREEN；100 是音频、130 是数据/iAP 隧道）。 */
        const val SCREEN_STREAM_TYPE = 110L

        /** 仪表屏/副屏视频流类型（AltScreen；uuid 指名 /info displays[] 里那块副屏）。 */
        const val ALT_SCREEN_STREAM_TYPE = 111L

        /** 主音频流类型（DiPlay STREAM_TYPE_MAIN_AUDIO；PCM 通路）。 */
        const val AUDIO_STREAM_TYPE = 100L

        /** 本机应用态上报的合并窗口（同一窗口内只发最后一条 `modesChanged`）。 */
        private const val APP_STATE_COALESCE_MILLIS = 120L

        /** 单条流 TEARDOWN 的等待上限：车机不答也无所谓，别把收尾拖长。 */
        private const val STREAM_TEARDOWN_TIMEOUT_MILLIS = 1_200

        /** 整条会话 TEARDOWN 的等待上限（规范第 10 步：流拆完再拆会话）。 */
        private const val SESSION_TEARDOWN_TIMEOUT_MILLIS = 1_500

        /**
         * 高质量主音频流类型（catplay `StreamType::MainHighAudio`）。
         *
         * 部分车机（2026-10-20 Honda HFT / Alpine 8A250-30A 实测）的**真媒体通路**在这条：
         * `type=102 media` 只声明 AAC-LC，而 `type=100 media` 只声明 PCM——往 100 推 PCM
         * 时车机 SETUP 回 200、给 dataPort，却不消费（`/feedback` 的 sampleTime 恒 0），
         * 约 6.5s 后把整条会话拆掉。
         */
        const val AUDIO_STREAM_TYPE_MAIN_HIGH = 102L

        /**
         * 备用音频流类型（`101 AltAudio`）。
         *
         * 真 CarPlay 的**导航提示音**就走这条：独立的 alt audio 通道，车机自己把它
         * 当作「导航/提示」类音频，自己决定要不要压低媒体——不需要发送端混音。
         * 1.2.72 起 CarLife 的 TTS（9241）固定投这条，`audioType=default`。
         */
        const val AUDIO_STREAM_TYPE_ALT = 101L

        /** 音频格式位：PCM 48000Hz 16bit 立体声（catplay AudioFormat 定义 1<<15）。 */
        const val AUDIO_FORMAT_PCM_48K_STEREO = 1L shl 15

        /** 音频格式位：PCM 44100Hz 16bit 立体声（1<<11；48k 不可用时的回退）。 */
        const val AUDIO_FORMAT_PCM_44K_STEREO = 1L shl 11

        /**
         * 音频格式位：PCM 48000Hz 16bit **单声道**（1<<14）。
         *
         * 这条位不是可有可无：`101 AltAudio / default` 上，奥迪 MIB3 只声明单声道 PCM
         * （`0x40004400` = bit14/bit10/bit30）。发送端固定立体声就永远挑不到该档，
         * 导航播报也就没有通路（2026-11-19 复盘结论）。
         */
        const val AUDIO_FORMAT_PCM_48K_MONO = 1L shl 14

        /** 音频格式位：PCM 44100Hz 16bit 单声道（1<<10；与 bit11 的立体声版成对）。 */
        const val AUDIO_FORMAT_PCM_44K_MONO = 1L shl 10

        /** AAC-LC 44100Hz 立体声（1<<22；catplay `AAC_LC_44100_STEREO`）。 */
        const val AUDIO_FORMAT_AAC_LC_44K_STEREO = 1L shl 22

        /** AAC-LC 48000Hz 立体声（1<<23；catplay `AAC_LC_48000_STEREO`）。 */
        const val AUDIO_FORMAT_AAC_48K_STEREO = 1L shl 23

        /** Opus 48000Hz 单声道（1<<30 = 0x40000000，AltAudio 导航独立流用）。 */
        const val AUDIO_FORMAT_OPUS_48K_MONO = 1L shl 30

        /**
         * 媒体音频通道的 audioType（真 iPhone 媒体音频走这条）。
         * 具体选哪个由 [negotiateAudio] 按车机 /info 的 audioFormats 决定——这里只是
         * 「有 media 档时优先」的判据与其在 /info 缺失时的协议基线值。
         */
        const val AUDIO_TYPE_MEDIA = "media"

        /**
         * **通话音频**档位的 audioType（真 iPhone 通话走这条，2026-10-29 适配）。
         *
         * 与 [AUDIO_TYPE_MEDIA] 是**两条不同的接收端设备**：车机收到 telephony 档的流会把
         * 输出切到通话增益、并把麦克风纳入这条通路。媒体档与通话档不能互相顶替——
         * 媒体流推进 telephony 档得到怪声（见 [audioCandidates] 注释），通话时继续用媒体档
         * 则车机的通话通路永远不打开（挂断后还可能停在通话增益上）。
         */
        const val AUDIO_TYPE_TELEPHONY = "telephony"

        /**
         * 提示音/铃声档位的 audioType。目前**只用于诊断打印**：这一档是接收端自己播铃声用的，
         * 发送端往里推媒体声音同样是怪声（车机位图里也有 PCM48k，容易被误当成可用通路）。
         */
        const val AUDIO_TYPE_ALERT = "alert"

        /** 语音识别（Siri/语音助手）档位的 audioType，同样只用于诊断打印。 */
        const val AUDIO_TYPE_SPEECH = "speechRecognition"

        /**
         * 音频延迟兜底值（ms）：车机 /info 的 audioLatencies 里没给 outputLatencyMicros 时用。
         * catplay 注释：AirPlay 推流最低 250ms 才稳定（clamp 32..2000）——兜底取 250。
         *
         * 2026-11-26 起**只是兜底**，不再当作硬下限：车机声明多少就报多少
         * （32..2000 夹一下），见 `latencyFor()`。
         */
        const val AUDIO_LATENCY_FALLBACK_MS = 250L

        /** 车机声明值的合法区间（ms）：低于 32ms 是异常值，高于 2000ms 会拖到车机不等。 */
        const val AUDIO_LATENCY_MIN_MS = 32L
        const val AUDIO_LATENCY_MAX_MS = 2_000L

        /**
         * AirPlay RTP 音频的压缩类型（SETUP 的 `ct` 字段）。
         *
         * 取值对照 AirPlay RTP 音频规范（UxPlay / shairport 的 `ct` 枚举）：0=unknown、
         * 1=PCM、2=ALAC、4=AAC-LC、8=AAC-ELD。我们只产出 PCM 与 AAC-LC 两种。
         *
         * 只在音频 SETUP 被拒后的重试版里发（见 [runAudioStream]）：老车机忽略这个字段，
         * 但真 iPhone 一定带，严格实现可能因为它缺失直接 400。
         */
        private fun compressionTypeOf(codec: AudioCodec): Long =
            when (codec) {
                AudioCodec.PCM -> 1L
                AudioCodec.AAC_LC -> 4L
                AudioCodec.OPUS -> 32L
            }

        /** 车机音量 ≤ 这个值（dB）视为静音位（AirPlay 里 -144 约等于全静音）。 */
        private const val MUTE_THRESHOLD_DB = -100f

        /** 检测到静音位时抬到的音量（dB，0=单位增益不额外压增益）。 */
        private const val SAFE_VOLUME_DB = 0.0f

        /** 解析 `volume: -12.345678` 这类文本参数。 */
        private val VOLUME_REGEX = Regex("volume:\\s*(-?[0-9.]+)")

        /**
         * SETUP 里的 iPhone 能力清单（接收端按「车机支持 ∩ 提议」计算 enabledFeatures，
         * 缺失的能力整个功能被关——2026-10-11 奥迪实测：videoPlayback 单独提议时
         * 视频管线未启用、屏幕流 400）。清单对照 catplay 真车发送端。
         */
        val CONTROLLER_FEATURES =
            listOf(
                "uiContext",
                "viewAreas",
                "cornerMasks",
                "focusTransfer",
                "h.264Level5.1",
                "mainBuffered",
                "altScreen",
                "enhancedSiri",
                "hevc",
                "sessionManagement",
                "logTransfer",
                "iAPChannel",
                "vehicleStateProtocol",
                "videoPlayback",
            )

        /** 等车机打开 AirPlay 窗口的总时长（用户在车机上点手机图标的等待窗口）。 */
        private const val PAIRING_WINDOW_MILLIS = 120_000L

        /** 配对重试期间调用 [retryTick] 的间隔（次）：每轮回 2s，10 次 ≈ 每 20s 重新公告一次。 */
        private const val RETRY_TICK_ATTEMPTS = 10

        /**
         * 端口每连续拒绝这么多次，就请主控「叫醒」一次车机（约 6s 一次，主控另有 10s/3 次限流）。
         *
         * 只统计「有真实车机地址却连不上」的失败（见 [runPairingLoop] 里的候选判据）——
         * 端点为空/只有 `0.0.0.0` 时不计数，否则会把「我们自己没地址」误诊成车机没起服务。
         */
        private const val PORT_REFUSED_WAKE_EVERY = 3

        /**
         * pair-setup 回 `Error=3`（退避）后等多久再重试**同一阶段**。
         *
         * 5s 是 HomeKit 规范给的最小退避粒度，也够车机把被打断的 SRP 状态机收干净；
         * 关键是这段时间内**不要**改走 pair-verify（那条路只会回 Error=2）。
         */
        private const val PAIR_SETUP_BACKOFF_MS = 5_000L

        /**
         * 接收端明确回「没有这个接口」的 HTTP 状态。命中即判定为 pre-HomeKit 老车机，
         * 立刻转明文会话，不再把 120s 配对窗口空跑完。
         */
        private val PAIRING_UNSUPPORTED_STATUS = listOf("404", "405", "455", "501")

        /** 发送端自报的 AirPlay 版本（catplay 真车验证值，iOS 15.0.2 时代；勿用车机的版本）。 */
        private const val SENDER_SOURCE_VERSION = "566.25.21"

        /**
         * UDP keepAlive 间隔。catplay 用 10s，但那是它自家接收端的口径；真车（奥迪
         * MMI 0000）看门狗同为 10s，等长即必输（sleep 抖动让心跳晚 1ms 到）。
         */
        private const val KEEPALIVE_INTERVAL_MS = 5_000L

        /** 读线程结束/连接关闭时投递给等待者的哨兵状态行（非真实 RTSP 应答）。 */
        private const val RTSP_CLOSED_MARK = "__closed__"

        /** 屏幕流延迟（catplay c2a car_manager 实测值）。 */
        private const val SCREEN_LATENCY_MS = 25L

        /** iAP DataStream 的 clientTypeUUID（DiPlay IAP_DATASTREAM_UUID，真 iPhone 同款）。 */
        private const val IAP_DATASTREAM_UUID = "E9459FD0-BCAD-4C45-820F-1E72447EF2F2"

        /** 隧道 APTransportPackage 头长（4B BE 总长 + 12B 保留 + 4B type="comm" + 12B 保留）。 */
        private const val TUNNEL_PACKAGE_HEADER_BYTES = 32

        /** RTSP 报文头结束分隔符与头部字段正则（请求/应答两条重组路径共用，勿再内联）。 */
        private val HEAD_SEPARATOR = "\r\n\r\n".toByteArray(Charsets.US_ASCII)

        private val CONTENT_LENGTH_REGEX = Regex("Content-Length:\\s*(\\d+)", RegexOption.IGNORE_CASE)

        private val CSEQ_REGEX = Regex("CSeq:\\s*(\\d+)", RegexOption.IGNORE_CASE)

        /** 解析 RTSP 报文头：首行 + Content-Length（两条重组路径共用）。 */
        fun parseRtspHead(headText: String): Pair<String, Int> {
            val contentLength =
                CONTENT_LENGTH_REGEX
                    .find(headText)
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull() ?: 0
            val firstLine = headText.lineSequence().firstOrNull() ?: ""
            return firstLine to contentLength
        }

        fun indexOf(
            source: ByteArray,
            target: ByteArray,
        ): Int {
            outer@ for (index in 0..source.size - target.size) {
                for (offset in target.indices) {
                    if (source[index + offset] != target[offset]) continue@outer
                }
                return index
            }
            return -1
        }
    }

    /**
     * SETUP：协商主音频流（type 100，RTP over UDP）。
     *
     * 线格式与视频同族但传输不同：接收端在应答里开 **UDP** dataPort/controlPort，
     * 手机把 PCM 帧按 [AudioSender] 的格式发过去。密钥 = HKDF(shared,
     * "DataStream-Salt<音频 connId>", "DataStream-Output-Encryption-Key")。
     *
     * 字段按 catplay 发送端（`StreamDescriptionAudio::new`）对齐：
     *  - `audioLatencyMs` 必填（接收端会读；漏发会让严格实现拆会话）
     *  - `audioType` **按车机 /info 声明协商**（见 [negotiateAudio]）：媒体音频优先
     *    `media` 通道；曾经写死 `compatibility` 时车机接受 SETUP、给端口、照收包，
     *    但不接入播放通路（无声）——这是 2026-10-17 的主根因之一
     *  - `streamConnectionID` 用随机正 i64（catplay 同款 `rand::random::<u64>()`）：时间戳
     *    余数在短时间重连时会撞号
     *  - 不额外 GET /info（实测多花 ~2.5s；/info 已在握手阶段拉过并缓存复用）
     *
     * 格式：优先 PCM 48k 立体声（bit15），车机只声明 44.1k 时退 bit11；采样率下发给
     * [AudioSender] 保持一致。
     */
    fun runAudioStream(
        sharedSecret: ByteArray,
        profile: AudioProfile,
        tuning: AudioTuning = AudioTuning.RAW_SPF,
        /**
         * 麦克风上行：>0 = 把**我们自己的 UDP 端口**写进这条流的 `dataPort`，
         * 车机会把麦克风音频推到该端口（见 [MicUplink]）。0 = 纯下行（默认，行为不变）。
         */
        micPort: Int = 0,
        /**
         * 建完流后要不要顺手核对/纠正接收端音量（[probeAndFixVolume]）。
         *
         * 默认 true 保持老行为。同一会话的第二条流（导航播报独立流）要传 **false**：
         * 音量是会话级的，主音频那条流已经查过了；再查一次只是多两趟 RTSP 往返
         * （最长 4s×2），用户侧表现成「连上了、导航要等好几秒才出声」。
         */
        fixVolume: Boolean = true,
        /**
         * 首次 SETUP 的超时（毫秒）。默认 8s——奥迪音频 SETUP 实测可能 ~2.7s。
         *
         * 第二条流（导航独立流）要传短一些：它自己慢不要紧，但不能拖住后面那次 RECORD
         * ——RECORD 必须等两条流都 SETUP 完才发，否则后加入的流就得补发 RECORD，
         * 而那正是会弄死宝马车机的动作。
         */
        setupTimeoutMillis: Int = 8_000,
    ): AudioStreamInfo? {
        // 档位由调用方按「车机 /info 声明的候选 + 本车机历史记忆」选定后传进来：
        // 同一台车机上不同 audioType 档位的可用性完全不同（见 AudioProfile 注释），
        // 单档失败就换下一档，而不是每次连接都盲试同一档。
        val negotiation = profile
        // 随机正 i64：BinaryPlist 按有符号整数编码，掩掉符号位避免负数
        val connectionId = (SecureRandom().nextLong() and Long.MAX_VALUE).coerceAtLeast(1L)
        // spf 取值：AAC 一帧 1024 采样；PCM 与发送端每包 352 帧保持一致
        val spfValue =
            tuning.spf?.let {
                when (profile.codec) {
                    AudioCodec.AAC_LC -> it.toLong()
                    AudioCodec.OPUS -> OpusEncoder.FRAME_SAMPLES.toLong()
                    AudioCodec.PCM -> AudioSender.SAMPLES_PER_PACKET.toLong()
                }
            }
        log(
            "AIRPLAY: 音频协商 → audioType=${profile.audioType} " +
                "format=0x${profile.formatBit.toString(16)} ${profile.sampleRate}Hz " +
                "latency=${profile.latencyMs}ms（档位=${profile.label}，" +
                "封装=${tuning.detail}，codec=${profile.codec.name}，" +
                // 实际发出去的 spf：以前只打 tuning.detail（写死 1024），PCM 档其实发的是
                // 352，日志里看着像"PCM 也用 1024"，排障时误导过。
                "实际 spf=${spfValue ?: "不声明"}）",
        )
        // 请求体做两版（差别只在末尾的 ct/sr/vocoderInfo）。**默认发不带的那版**：
        // 奥迪/别克/宝马这些已跑通的车机第一次就 200，永远走不到重试，
        // 这次改动对它们零影响；ID7（Cinemo 组件）三档全 400 才需要第二版。
        fun buildAudioBody(withCodecFields: Boolean): ByteArray =
            BinaryPlist.encode(
                linkedMapOf(
                    "streams" to
                        listOf(
                            linkedMapOf<String, Any?>().apply {
                                put("type", profile.streamType)
                                put("streamConnectionID", connectionId)
                                put("audioFormat", negotiation.formatBit)
                                put("audioType", negotiation.audioType)
                                put("audioLatencyMs", negotiation.latencyMs)
                                // 麦克风上行（2026-11-08 修订）：真 iPhone 要麦时的做法不是另开一路
                                // input=true 的流，而是把**自己的输入端口**写进主音频流的 dataPort
                                // （shilapi/xcertplay 接收端的原话：input port，而非 downlink category，
                                // 才是「手机请求麦克风」的信号）。车机看到有效端口就往这里推麦。
                                // 端口方向与下行相反：这条我们只收不发。
                                if (micPort > 0) put("dataPort", micPort.toLong())
                                // 与 catplay 发送端（StreamDescriptionAudio::new）逐字段对齐：
                                // input = 这条流是不是**麦克风上行**（车机 → 手机）：
                                //   false（默认）只下行；true 用于通话上行流（见 microphoneCandidates）。
                                // supportsRTPPacketRedundancy=false（我们不打包冗余帧）。
                                // 缺这两个布尔时部分严格实现的接收端会按「未声明=不支持」处理，
                                // 在音频通路初始化阶段就放弃该流。
                                put("input", negotiation.isInput)
                                put("supportsRTPPacketRedundancy", false)
                                put("supportsHighAccuracyTimestamps", tuning.highAccuracyTimestamps)
                                // spf = 每包样本帧数：AAC 一帧 1024，PCM 走 352。
                                // 2026-10-20 Honda 实测：不声明 spf 时车机照样收包并按 44.1k
                                // 实时消费，但喇叭无声——「按固定 SPF 排播」的实现需要这个值。
                                spfValue?.let { put("spf", it) }
                                // ct = 压缩类型、sr = 采样率：真 iPhone 的音频 SETUP 一定带这两个，
                                // 我们此前一直没发（老车机忽略，严格的实现可能直接 400）。
                                // 只在重试版里出现，避免改变已通过车机的首次请求。
                                if (withCodecFields) {
                                    put("ct", compressionTypeOf(negotiation.codec))
                                    put("sr", negotiation.sampleRate.toLong())
                                    // vocoderInfo（Table 23-40 `Y`，Table 23-41）：通话流必填，
                                    // 车机据它决定通话播放要不要按窄带处理。我们不是蜂窝声码器，
                                    // 内容就是这条流本身的采样率，所以如实报 sampleRate——
                                    // 报 8000 会让它把满带宽音频当窄带优化。
                                    // **只放在重试版**：现有车机的通话流第一次 200，报文逐字节不变。
                                    // 发之前先看车机的 extendedFeatures（Table 23-33，无线必填项
                                    // "vocoderInfo"）：明确声明不含它就不发；整份清单没给（老固件）
                                    // 则维持原样照发——「清单缺失不等于不支持」。
                                    if (negotiation.audioType == AUDIO_TYPE_TELEPHONY &&
                                        CarCapabilityList.supportsExtended(
                                            negotiatedInfo,
                                            CarCapabilityList.VOCODER_INFO,
                                        ) != false
                                    ) {
                                        put(
                                            "vocoderInfo",
                                            linkedMapOf<String, Any?>(
                                                "sampleRate" to negotiation.sampleRate.toLong(),
                                            ),
                                        )
                                    }
                                }
                            },
                        ),
                ),
            )
        val host = receiverHost() ?: return null
        lastAudioHost = host
        val startedAt = SystemClock.uptimeMillis()
        var statusLine: String
        var responseBody: ByteArray
        var usedCodecFields = false
        try {
            val first =
                request(
                    "SETUP",
                    "rtsp://$host:${endpoint.airPlayPort}/",
                    buildAudioBody(false),
                    // 8s：奥迪音频 SETUP 实测可能耗时 ~2.7s（车机侧资源仲裁）；异步读线程
                    // 保证等待期间 feedback 心跳照常发送，长等待不再触发车机看门狗
                    timeoutMillis = setupTimeoutMillis,
                    contentType = "application/x-apple-binary-plist",
                )
            statusLine = first.first
            responseBody = first.second
            if (!statusLine.contains("200")) {
                // 400 = 请求体被拒（不是"格式不匹配"）。先按真 iPhone 的字段补齐再发一次：
                // ct（压缩类型）/ sr（采样率）是标准字段，缺了可能被严格实现直接否掉。
                log(
                    "AIRPLAY: 音频 SETUP 被拒 [$statusLine]——按真 iPhone 的写法补齐 " +
                        "ct=${compressionTypeOf(negotiation.codec)} sr=${negotiation.sampleRate} 后重试一次",
                )
                val retryStartedAt = SystemClock.uptimeMillis()
                val retry =
                    request(
                        "SETUP",
                        "rtsp://$host:${endpoint.airPlayPort}/",
                        buildAudioBody(true),
                        timeoutMillis = setupTimeoutMillis,
                        contentType = "application/x-apple-binary-plist",
                    )
                statusLine = retry.first
                responseBody = retry.second
                usedCodecFields = true
                log(
                    "AIRPLAY: 音频 SETUP 重试往返 ${SystemClock.uptimeMillis() - retryStartedAt}ms [$statusLine]" +
                        (if (statusLine.contains("200")) "（补齐 ct/sr 后通过）" else "（补齐 ct/sr 仍被拒）"),
                )
            }
        } catch (error: IOException) {
            log("AIRPLAY: 音频流协商失败 - ${error.message}")
            return null
        }
        log(
            "AIRPLAY: 音频 SETUP 往返 ${SystemClock.uptimeMillis() - startedAt}ms [$statusLine]" +
                (if (usedCodecFields) "（带 ct/sr 的重试版）" else ""),
        )
        if (!statusLine.contains("200")) {
            log("AIRPLAY: 音频流协商应答 [$statusLine]")
            return null
        }
        val root =
            try {
                BinaryPlist.parse(responseBody) as? Map<*, *>
            } catch (error: IllegalArgumentException) {
                null
            } ?: run {
                log("AIRPLAY: 音频流协商应答解析失败")
                return null
            }
        val streams =
            root["streams"] as? List<*> ?: run {
                log("AIRPLAY: 音频流协商应答缺少 streams")
                return null
            }
        // 应答里认**自己那条流**：同时存在媒体流与通话流时（通话中媒体流还活着，
        // 或切换瞬间两条并存），type 完全一样（都是 100/102），只按 type 取会拿到
        // 上一条流的 dataPort —— 包发到别人的端口上，症状是「SETUP 成功、车机全静音」。
        // 先按 streamConnectionID 精确匹配，回显缺失时才退回 type（旧固件行为）。
        val byConnectionId =
            streams
                .firstOrNull { entry ->
                    val map = entry as? Map<*, *> ?: return@firstOrNull false
                    (map["streamConnectionID"] as? Number)?.toLong() == connectionId
                } as? Map<*, *>
        val audio: Map<*, *> =
            byConnectionId
                ?: streams
                    .firstOrNull { entry ->
                        ((entry as? Map<*, *>)?.get("type") as? Long) == profile.streamType
                    } as? Map<*, *>
                ?: run {
                    log("AIRPLAY: 音频流被拒绝（streams=$streams）")
                    return null
                }
        if (byConnectionId == null) {
            log("AIRPLAY: 应答未回显 streamConnectionID，按 type=${profile.streamType} 取流（多流并存时可能取错）")
        }
        val dataPort = portOf(audio["dataPort"])
        if (dataPort == 0) {
            log("AIRPLAY: 音频流未返回 dataPort（$audio）")
            return null
        }
        val streamKey =
            AirPlayCrypto.hkdfSha512(
                sharedSecret,
                "DataStream-Salt$connectionId".toByteArray(Charsets.US_ASCII),
                "DataStream-Output-Encryption-Key".toByteArray(Charsets.US_ASCII),
            )
        log(
            "AIRPLAY: ✓ 音频流协商成功（type=${profile.streamType} ${negotiation.audioType} " +
                "format=0x${negotiation.formatBit.toString(16)} ${negotiation.sampleRate}Hz " +
                "latency=${negotiation.latencyMs}ms）" +
                "dataPort=$dataPort controlPort=${portOf(audio["controlPort"])} connId=$connectionId" +
                (if (micPort > 0) " 已声明麦克风上行 micPort=$micPort" else "") +
                " 全字段=$audio",
        )
        // 登记这条流：拆链时要按 (type, connId) 逐条 TEARDOWN
        noteStream(profile.streamType, connectionId)
        // 音频通路已建好，但「车机在收数据、喇叭没声」还剩一种很常见的原因：
        // 接收端的 AirPlay 音量处于静音位（-144dB）——真 iPhone 会主动 SET_PARAMETER
        // volume。这里先查一次（顺带把值记进日志），查到静音位就抬到 -25dB。
        // 第二条流（导航独立流）不重复查音量：音量是会话级的，主流已经查过，
        // 再查只会多两趟 RTSP 往返。
        if (fixVolume) probeAndFixVolume(host)
        return AudioStreamInfo(            streamConnectionId = connectionId,
            dataPort = dataPort,
            controlPort = portOf(audio["controlPort"]),
            streamKey = streamKey,
            sampleRate = negotiation.sampleRate,
        )
    }

    /**
     * 查询并纠正接收端音量（AirPlay 的 `GET_PARAMETER`/`SET_PARAMETER` + `volume`）。
     *
     * 为什么需要（2026-10-20 Honda 实测）：AAC-LC 通路建好后车机**在实时消费样本**
     * （`/feedback` 的 `sampleTime` 按 44.1k 走），但喇叭全静音。真 iPhone 在会话里
     * 会主动下发 `SET_PARAMETER volume`；接收端的 AirPlay 增益若停留在静音位
     * （-144dB），表现就正好是「数据在流、声音没有」。
     *
     * 这里只做两件事：① 把车机当前音量记进日志（这是判断「静音位」的直接证据）；
     * ② 若确实处于静音位（≤[MUTE_THRESHOLD_DB]），抬到 [SAFE_VOLUME_DB]。
     * 查询失败/车机不支持都不影响主链路。
     */
    /**
     * 会话中途重新核对并纠正车机音量（**幂等**，可随时调）。
     *
     * 用途（2026-10-26 真机）：接过一次微信电话后，车机侧数据照收、音频时钟按实时推进，
     * 但喇叭全静音——正是「接收端音量被通话接管后停在静音位」的典型表现。通话结束时
     * 由主控重新调一次这里，把它抬回可用档位。
     *
     * 阻塞（RTSP 往返，最长 4s×2），请从后台线程调用。
     */
    fun refreshVolume(reason: String) {
        val host = lastAudioHost ?: receiverHost() ?: return
        log("AIRPLAY: $reason → 重新核对车机音量（$host）")
        runCatching { probeAndFixVolume(host) }
    }

    private fun probeAndFixVolume(host: String) {
        val url = "rtsp://$host:${endpoint.airPlayPort}/"
        val volume: Float? =
            try {
                val (status, body) =
                    request(
                        "GET_PARAMETER",
                        url,
                        "volume\r\n".toByteArray(Charsets.US_ASCII),
                        timeoutMillis = 4_000,
                        contentType = "text/parameters",
                    )
                val text = body.toString(Charsets.UTF_8).trim()
                log("AIRPLAY: 车机音量查询 $status body=${text.take(160)}")
                VOLUME_REGEX
                    .find(text)
                    ?.groupValues
                    ?.get(1)
                    ?.toFloatOrNull()
            } catch (error: Exception) {
                log("AIRPLAY: 车机音量查询失败 - ${error.message}（忽略，不影响音频流）")
                null
            }
        // 查得到且不在静音位：尊重车机当前音量，不再覆盖。
        if (volume != null && volume > MUTE_THRESHOLD_DB) return
        // 查不到（Honda 实测返回 501 Not Implemented）时也要下发一次：
        // 原来的实现直接 return，等于整个会话从没设置过接收端音量——若车机 AirPlay
        // 增益停在静音位，症状就是「数据在流、喇叭无声」，而我们连日志都拿不到。
        try {
            // text/parameters 每行以 CRLF 收尾，避免部分车机判 456 Header Field Not Valid
            val payload = String.format(java.util.Locale.US, "volume: %.6f\r\n", SAFE_VOLUME_DB)
            val (status, body) =
                request(
                    "SET_PARAMETER",
                    url,
                    payload.toByteArray(Charsets.US_ASCII),
                    timeoutMillis = 4_000,
                    contentType = "text/parameters",
                )
            log(
                if (volume == null) {
                    "AIRPLAY: 车机不支持音量查询 → 仍下发音量 $SAFE_VOLUME_DB dB（$status ${body.size}B）"
                } else {
                    "AIRPLAY: 车机音量在静音位（$volume dB）→ 已设为 $SAFE_VOLUME_DB dB（$status ${body.size}B）"
                },
            )
        } catch (error: Exception) {
            log("AIRPLAY: 设置车机音量失败 - ${error.message}")
        }
    }

    /**
     * 按车机 `/info` 的 audioFormats / audioLatencies 生成**候选音频档位**（有序）。
     *
     * 与旧实现（只返回一个「协商结果」）的差别（2026-10-19 Honda HFT 实测）：
     * 车机常常「接受某档位的 SETUP、给 dataPort、照收 UDP 包，但内部音频通路起不来」，
     * 几秒后整条会话被拆。因此调用方必须能**换档重试**，这里返回全部合法档位。
     *
     * 规则：
     *  1. 只取 `type=100`（主音频）；
     *  2. 每个 `audioType` 档位按自己的 `audioOutputFormats` 位图匹配 PCM 格式
     *     （48k 立体声 bit15 优先，其次 44.1k 立体声 bit11）；
     *  3. 排序：默认 `media` 档优先（真 iPhone 媒体音频通路，奥迪实测唯一能出声的档）；
     *     [preferCompat]=true 时反过来把非 media（compatibility 等）排前面——
     *     部分车机 media 档只声明 44.1k 且其音频通路只吃 48k，只能用兼容档；
     *  4. 延迟取该 (type, audioType) 在 audioLatencies 的 outputLatencyMicros，
     *     取不到用 [AUDIO_LATENCY_FALLBACK_MS]。
     *  5. [preferRate] 非 null 时把该采样率的档整体提到最前（**只重排不删除**）：
     *     「跟随车机」策略下由 [AudioRatePreference] 传入引擎宣告率，避免 44.1↔48 重采样；
     *     null 保持旧顺序（48k → 44.1k）。
     * 拿不到 /info 时回退协议基线（media + PCM48k + 250ms），与改动前一致。
     */
    fun audioCandidates(
        preferCompat: Boolean = false,
        preferRate: Int? = null,
    ): List<AudioProfile> {
        val baseline =
            listOf(
                AudioProfile(AUDIO_TYPE_MEDIA, AUDIO_FORMAT_PCM_48K_STEREO, 48_000, AUDIO_LATENCY_FALLBACK_MS),
            )
        val info = negotiatedInfo ?: return baseline
        val declared =
            (info["audioFormats"] as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                .orEmpty()
        if (declared.isEmpty()) {
            log("AIRPLAY: 车机 /info 未声明 audioFormats → 按协议基线尝试")
            return baseline
        }

        // ---- 1) AAC-LC 通路：MainHighAudio(102) 优先，其次 type=100 ----
        // 车机若在 102/media 上声明 AAC-LC，说明它有一条独立的高质量媒体音频通路
        // （真 iPhone 媒体音频走这条）。往 100 推 PCM 的表现为：SETUP 回 200、给 dataPort、
        // 但 controlPort=0、/feedback 里 sampleTime 恒 0，约 6.5s 后整条会话被拆。
        val aac = mutableListOf<AudioProfile>()
        // 音频档位优先 48K AAC：CarLife 恒输出 48K PCM（MAX_RATE=48000），若选 44.1K AAC
        // 会被迫做一次 48K→44.1K 重采样，双晶振时钟域漂移在播放数分钟后累计成卡顿
        // （Audi Q4 3873 实车稳定复现：music 3~5 分钟开始逐渐卡顿）。把 48K 排前面，
        // 绝大多数同时声明两种 AAC 的车机直接走零重采样通路。
        val aacOptions =
            listOf(
                Triple(AUDIO_STREAM_TYPE_MAIN_HIGH, AUDIO_FORMAT_AAC_48K_STEREO, 48_000),
                Triple(AUDIO_STREAM_TYPE_MAIN_HIGH, AUDIO_FORMAT_AAC_LC_44K_STEREO, 44_100),
                Triple(AUDIO_STREAM_TYPE, AUDIO_FORMAT_AAC_48K_STEREO, 48_000),
                Triple(AUDIO_STREAM_TYPE, AUDIO_FORMAT_AAC_LC_44K_STEREO, 44_100),
            )
        aacOptions.forEach { (streamType, bit, rate) ->
            declared
                .filter { ((it["type"] as? Number)?.toLong()) == streamType }
                .forEach { channel ->
                    val output = (channel["audioOutputFormats"] as? Number)?.toLong() ?: 0L
                    if ((output and bit) == 0L) return@forEach
                    val audioType = (channel["audioType"] as? String)?.lowercase() ?: return@forEach
                    // 媒体音频只走 media 档；compatibility/default 是提示音/兼容场景
                    if (audioType != AUDIO_TYPE_MEDIA) return@forEach
                    aac +=
                        AudioProfile(
                            audioType = audioType,
                            formatBit = bit,
                            sampleRate = rate,
                            latencyMs = latencyFor(info, audioType, streamType),
                            streamType = streamType,
                            codec = AudioCodec.AAC_LC,
                            // 把这一档自己声明的输入位图带上：麦克风上行端口该不该挂在这条流上，
                            // 只有它说了算（宝马 102/media 是 0x0，奥迪 100/media 不是）。
                            inputFormats = (channel["audioInputFormats"] as? Number)?.toLong(),
                        )
                }
        }

        // ---- 2) PCM 通路（只存在于 type=100）----
        val formats = declared.filter { ((it["type"] as? Number)?.toLong()) == AUDIO_STREAM_TYPE }
        val pcm = mutableListOf<AudioProfile>()
        // 只考虑「媒体类」档位：车机还会声明 telephony / speechRecognition / alert 等档，
        // 它们位图里同样有 PCM48k，但把媒体流推进语音/提示音通路只会得到怪声或无声。
        // media / compatibility / default 这三档是收发两端都当作媒体通路的档位。
        val mediaTypes =
            formats.filter { channel ->
                val type = (channel["audioType"] as? String)?.lowercase()
                type == AUDIO_TYPE_MEDIA || type == "compatibility" || type == "default"
            }
        val pool = mediaTypes.ifEmpty { formats }
        // 外层按格式（48k → 44.1k），内层按车机声明顺序：同档位时 48k 自然排在前面
        listOf(AUDIO_FORMAT_PCM_48K_STEREO to 48_000, AUDIO_FORMAT_PCM_44K_STEREO to 44_100)
            .forEach { (bit, rate) ->
                pool.forEach { channel ->
                    val output = (channel["audioOutputFormats"] as? Number)?.toLong() ?: 0L
                    if ((output and bit) == 0L) return@forEach
                    val type = (channel["audioType"] as? String)?.lowercase() ?: return@forEach
                    pcm +=
                        AudioProfile(
                            audioType = type,
                            formatBit = bit,
                            sampleRate = rate,
                            latencyMs = latencyFor(info, type, AUDIO_STREAM_TYPE),
                            // 同上：输入位图逐档带出，供麦克风上行判断（奥迪 100/media 靠这个才不被误杀）
                            inputFormats = (channel["audioInputFormats"] as? Number)?.toLong(),
                        )
                }
            }
        // 媒体档最优先；其余按 compatibility → default 的熟悉度排序（组内保持 48k 先）
        val priority = { type: String ->
            when {
                type == AUDIO_TYPE_MEDIA && !preferCompat -> 0
                type == "compatibility" && !preferCompat -> 1
                type == "compatibility" && preferCompat -> 0
                type == AUDIO_TYPE_MEDIA && preferCompat -> 2
                else -> 3
            }
        }
        // 「兼容档」= 强制走 PCM 旧通路（跳过 AAC）：AAC-LC 在某些车机上会被 SETUP 直接
        // 拒掉，留一个人工入口，免得自动候选每次都先撞一次墙。
        val ordered =
            (if (preferCompat) emptyList() else aac.distinctBy { it.key }) +
                pcm.sortedBy { priority(it.audioType) }
        if (ordered.isEmpty()) {
            log(
                "AIRPLAY: 车机未声明可用的 AAC-LC / PCM 立体声格式" +
                    "（共 ${declared.size} 档）→ 仍按基线尝试",
            )
            return baseline
        }
        val dedup = ordered.distinctBy { it.key }
        // 采样率优先只重排不删除：车机若实际只接受另一率，后面的档仍作兜底，避免无声。
        val result = if (preferRate == null) dedup else AudioRatePreference.reorderCandidates(dedup, preferRate)
        log("AIRPLAY: 音频候选（按偏好）=${result.map { it.label }}")
        return result
    }

    /**
     * 按**指定的 audioType** 从 `/info` 声明里挑一条下行档位。
     *
     * 现在的唯一调用者是「导航播报独立流」：CarLife 的 TTS（9241）投 **101 AltAudio +
     * `default`**——真 CarPlay 的导航提示音就是这条，车机自己会把它当提示音处理
     * （要不要压低媒体由车机决定，发送端不混音）。
     *
     * 与 [audioCandidates] 的分工：那条是「媒体音频」的候选，只认 100/102 上的
     * media / compatibility / default；这里**只认调用方点名的那一档**，车机没声明就
     * 返回 null——绝不悄悄退回 media 顶替（那会让导航声音混进音乐流里）。
     *
     * 格式顺序：**101 优先**（导航的标准通路），PCM 优先于 AAC——导航播报对延迟敏感，
     * 而 AAC 多一次编码（一帧 1024 样本 ≈21ms）加编码器冷启动；真 iPhone 的 Siri 音频
     * 是 AAC-ELD，我们没有那个编码器，所以「照 iPhone 用 AAC」在这里不成立。
     * 位图里没有 PCM 才退到 AAC-LC。
     */
    fun audioProfileForType(audioType: String): AudioProfile? {
        val wanted = audioType.trim().lowercase()
        if (wanted.isEmpty()) return null
        val info =
            negotiatedInfo ?: run {
                log("AIRPLAY: 未拿到 /info，无法确认 audioType=$wanted 档 —— 不建独立流")
                return null
            }
        val declared =
            (info["audioFormats"] as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                .orEmpty()
        // 顺序即优先级：101 AltAudio 全组合（PCM 48k/44.1k × 立体声/单声道 → AAC-LC），
        // 再退到 100 MainAudio 的同名档——车机只在 100 上声明 default 时也能出声，
        // 但仍然是独立流，不进媒体那一条。
        //
        // **单声道必须排在对应立体声之后但同率之前**：奥迪 101/default 只有 mono 位，
        // 排太靠后会让 44.1k 立体声先命中（多一次重采样，甚至位图里根本没有）。
        val hit = pickDeclaredFormat(declared, wanted, audioTypeFormatOrder())
        if (hit == null) {
            val declaredTypes = declared.mapNotNull { (it["audioType"] as? String)?.lowercase() }.distinct()
            if (wanted in declaredTypes) {
                log(
                    "AIRPLAY: audioType=$wanted 档已声明，但位图里没有可用的 PCM 48k/44.1k 或 AAC-LC" +
                        "（该档 type/output=" +
                        declared
                            .filter { (it["audioType"] as? String)?.lowercase() == wanted }
                            .mapNotNull { (it["type"] as? Number)?.toLong() to (it["audioOutputFormats"] as? Number)?.toLong() } +
                        "）—— 不建独立流",
                )
            } else {
                log("AIRPLAY: 车机 /info 未声明 audioType=$wanted 档（已声明=$declaredTypes）—— 不建独立流")
            }
            return null
        }
        val (streamType, bit) = hit
        val (rate, codec, channels) =
            when (bit) {
                AUDIO_FORMAT_PCM_48K_STEREO -> Triple(48_000, AudioCodec.PCM, 2)
                AUDIO_FORMAT_PCM_48K_MONO -> Triple(48_000, AudioCodec.PCM, 1)
                AUDIO_FORMAT_PCM_44K_STEREO -> Triple(44_100, AudioCodec.PCM, 2)
                AUDIO_FORMAT_PCM_44K_MONO -> Triple(44_100, AudioCodec.PCM, 1)
                AUDIO_FORMAT_AAC_48K_STEREO -> Triple(48_000, AudioCodec.AAC_LC, 2)
                AUDIO_FORMAT_OPUS_48K_MONO -> Triple(48_000, AudioCodec.OPUS, 1)
                else -> Triple(44_100, AudioCodec.AAC_LC, 2)
            }
        val channel =
            declared.firstOrNull {
                ((it["type"] as? Number)?.toLong()) == streamType &&
                    (it["audioType"] as? String)?.lowercase() == wanted
            }
        val profile =
            AudioProfile(
                audioType = wanted,
                formatBit = bit,
                sampleRate = rate,
                latencyMs = latencyFor(info, wanted, streamType),
                streamType = streamType,
                codec = codec,
                // 单声道档（奥迪 101/default 的 bit14/bit10）必须原样告诉发送端：
                // 立体声负载推到单声道档上会被解成噪声或直接不出声。
                channels = channels,
                // 输入位图照原样带出仅供诊断：麦克风端口**绝不**挂这条流
                // （输入端口只属于 media 档，挂错会让车机关通道甚至重启整机）
                inputFormats = (channel?.get("audioInputFormats") as? Number)?.toLong(),
            )
        log("AIRPLAY: audioType=$wanted 档可用 → ${profile.label}")
        return profile
    }

    /**
     * 车机 `/info` 是否为指定 [audioType] 声明了本端可发送的音频档位（无日志副作用）。
     *
     * 供资源仲裁层在借用主音频前确认「导航独立流是否可能建起来」：例如车机 101/default 仅声明
     * Opus（当前未实现编码器）时返回 false，避免借用主音频把原车音源掐成静音却发不出导航声。
     */
    fun supportsAudioType(audioType: String): Boolean {
        val wanted = audioType.trim().lowercase()
        if (wanted.isEmpty()) return false
        val info = negotiatedInfo ?: return false
        val declared =
            (info["audioFormats"] as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                .orEmpty()
        return pickDeclaredFormat(declared, wanted, audioTypeFormatOrder()) != null
    }

    private fun audioTypeFormatOrder(): List<Pair<Long, Long>> =
        listOf(
            AUDIO_STREAM_TYPE_ALT to AUDIO_FORMAT_PCM_48K_STEREO,
            AUDIO_STREAM_TYPE_ALT to AUDIO_FORMAT_PCM_48K_MONO,
            AUDIO_STREAM_TYPE_ALT to AUDIO_FORMAT_PCM_44K_STEREO,
            AUDIO_STREAM_TYPE_ALT to AUDIO_FORMAT_PCM_44K_MONO,
            AUDIO_STREAM_TYPE_ALT to AUDIO_FORMAT_AAC_48K_STEREO,
            AUDIO_STREAM_TYPE_ALT to AUDIO_FORMAT_AAC_LC_44K_STEREO,
            AUDIO_STREAM_TYPE_ALT to AUDIO_FORMAT_OPUS_48K_MONO,
            AUDIO_STREAM_TYPE to AUDIO_FORMAT_PCM_48K_STEREO,
            AUDIO_STREAM_TYPE to AUDIO_FORMAT_PCM_48K_MONO,
            AUDIO_STREAM_TYPE to AUDIO_FORMAT_PCM_44K_STEREO,
            AUDIO_STREAM_TYPE to AUDIO_FORMAT_PCM_44K_MONO,
            AUDIO_STREAM_TYPE to AUDIO_FORMAT_AAC_48K_STEREO,
            AUDIO_STREAM_TYPE to AUDIO_FORMAT_AAC_LC_44K_STEREO,
        )

    /**
     * **通话音频**档位候选（`audioType=telephony`，2026-10-29 适配）。
     *
     * 为什么要单独一套候选：车机把 telephony 档当成**另一台输出设备**——切到它等于告诉
     * 接收端「现在要打电话」，它会打开通话增益与麦克风通路。媒体档（[audioCandidates]）
     * 无论怎么调都不会触发这件事，所以通话时必须换成这一档，挂断再换回去。
     *
     * 三条与媒体档不同的规则：
     *  1. **只认 telephony**：车机没声明这一档就返回**空**，绝不退回 media 顶替
     *     （退回 media 等于没适配，还会把「车机不支持」伪装成「已支持」）；
     *  2. **AAC 优先于 PCM**：真 iPhone 的通话音频是 AAC-LC，低延迟档也多为 AAC；
     *     PCM 只在 AAC 位缺失时兜底（通话对时序敏感，PCM 更容易被 WiFi 抖动打成欠载）；
     *  3. 不参与 [AudioProfileMemory] 的媒体档记忆——通话档踩雷不该影响下次媒体选档。
     *
     * 102（MainHighAudio）排在 100 前面：与媒体侧同一条实证规律（102 才是高质量音频通路）。
     */
    fun callCandidates(): List<AudioProfile> {
        val info = negotiatedInfo ?: return emptyList()
        val declared =
            (info["audioFormats"] as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                .orEmpty()
        if (declared.isEmpty()) return emptyList()
        val phone =
            declared.filter {
                (it["audioType"] as? String)?.lowercase() == AUDIO_TYPE_TELEPHONY
            }
        if (phone.isEmpty()) {
            log("AIRPLAY: 车机 /info 未声明 audioType=telephony → 通话档不切换（保持媒体档）")
            return emptyList()
        }
        // 候选顺序：AAC 48k → AAC 44.1k → PCM 48k → PCM 44.1k；每组内 102 先于 100
        val wanted =
            listOf(
                AUDIO_FORMAT_AAC_48K_STEREO to AudioCodec.AAC_LC,
                AUDIO_FORMAT_AAC_LC_44K_STEREO to AudioCodec.AAC_LC,
                AUDIO_FORMAT_PCM_48K_STEREO to AudioCodec.PCM,
                AUDIO_FORMAT_PCM_44K_STEREO to AudioCodec.PCM,
            )
        val result = mutableListOf<AudioProfile>()
        for ((bit, codec) in wanted) {
            for (streamType in listOf(AUDIO_STREAM_TYPE_MAIN_HIGH, AUDIO_STREAM_TYPE)) {
                val channel =
                    phone.firstOrNull { ((it["type"] as? Number)?.toLong()) == streamType } ?: continue
                val output = (channel["audioOutputFormats"] as? Number)?.toLong() ?: 0L
                if ((output and bit) == 0L) continue
                if (result.any { it.streamType == streamType && it.formatBit == bit }) continue
                result +=
                    AudioProfile(
                        audioType = AUDIO_TYPE_TELEPHONY,
                        formatBit = bit,
                        sampleRate = if (bit == AUDIO_FORMAT_PCM_44K_STEREO || bit == AUDIO_FORMAT_AAC_LC_44K_STEREO) {
                            44_100
                        } else {
                            48_000
                        },
                        latencyMs = latencyFor(info, AUDIO_TYPE_TELEPHONY, streamType),
                        streamType = streamType,
                        codec = codec,
                    )
            }
        }
        if (result.isEmpty()) {
            log(
                "AIRPLAY: 车机声明了 telephony 档但格式位不含 AAC-LC/PCM 立体声" +
                    "（$phone）→ 通话档不切换",
            )
            return emptyList()
        }
        log("AIRPLAY: 通话音频候选=${result.map { it.label }}")
        return result
    }

    /**
     * **麦克风上行**候选（`input=true`，车机麦克风 → 手机）。
     *
     * 只取 telephony 档且 `audioInputFormats` 声明了 PCM 立体声的那一条。上行不推流，
     * 我们只是按这条 SETUP 拿到端口后收车机发来的包——所以采样率是**接收**格式，
     * 与下行档无关（真 iPhone 通话上下行是两条独立的流）。
     *
     * 车机没声明输入位时返回空：此时连「车机有没有麦克风可给我们用」都无法确认，
     * 硬建一条只会换来 SETUP 被拒 + 多占一次接收端资源仲裁。
     */
    fun microphoneCandidates(): List<AudioProfile> {
        val info = negotiatedInfo ?: return emptyList()
        val declared =
            (info["audioFormats"] as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                .orEmpty()
        val phone =
            declared.filter {
                (it["audioType"] as? String)?.lowercase() == AUDIO_TYPE_TELEPHONY
            }
        if (phone.isEmpty()) return emptyList()
        val result = mutableListOf<AudioProfile>()
        listOf(AUDIO_FORMAT_PCM_48K_STEREO to 48_000, AUDIO_FORMAT_PCM_44K_STEREO to 44_100)
            .forEach { (bit, rate) ->
                for (streamType in listOf(AUDIO_STREAM_TYPE, AUDIO_STREAM_TYPE_MAIN_HIGH)) {
                    val channel =
                        phone.firstOrNull { ((it["type"] as? Number)?.toLong()) == streamType } ?: continue
                    val input = (channel["audioInputFormats"] as? Number)?.toLong() ?: 0L
                    if ((input and bit) == 0L) continue
                    if (result.any { it.streamType == streamType && it.formatBit == bit }) continue
                    result +=
                        AudioProfile(
                            audioType = AUDIO_TYPE_TELEPHONY,
                            formatBit = bit,
                            sampleRate = rate,
                            latencyMs = latencyFor(info, AUDIO_TYPE_TELEPHONY, streamType, input = true),
                            streamType = streamType,
                            codec = AudioCodec.PCM,
                            isInput = true,
                        )
                }
            }
        if (result.isEmpty()) {
            log("AIRPLAY: 车机 telephony 档未声明 PCM 输入位 → 无麦克风上行流")
            return emptyList()
        }
        log("AIRPLAY: 麦克风上行候选=${result.map { it.label }}")
        return result
    }

    /**
     * 车机麦克风上行**探针**：开一路 `input=true` 的音频流，只数数据报，不解密、不解码。
     *
     * 为什么先做探针而不是直接写全链路：车机 `/info` 的四路音频档都声明了输入位图
     * （compatibility `in=0x54`、default/telephony `in=0x30000050`、speechRecognition
     * `in=0x20000040`），只能证明它**声明愿意**把麦克风推给手机；**实际推不推**必须现场验。
     * 如果它根本不推，后面解密 / 解码 / 灌进 CarLife 的活全是白工。
     *
     * 输入流的端口方向与输出流**相反**：这一路是「车机 → 我们」，所以 `dataPort` /
     * `controlPort` 必须由我们在 SETUP 里声明自己的端口，车机照着这个端口往回发。
     * 也因此不能复用 [startAudioChannel]（那边我们是主动方，端口是车机给的）。
     *
     * @return 监听窗口内收到的数据报个数（0 = 车机没推）
     */
    fun probeMicrophoneInput(
        audioType: String,
        formatBit: Long,
        sampleRate: Int,
        listenMillis: Long = 6_000,
    ): Int {
        val host = receiverHost()
        if (host == null) {
            log("MIC: 无端点地址，跳过本次探针")
            return 0
        }
        val dataSocket = runCatching { DatagramSocket(0) }.getOrNull()
        if (dataSocket == null) {
            log("MIC: 本地 UDP 端口绑定失败，跳过本次探针")
            return 0
        }
        val controlSocket = runCatching { DatagramSocket(0) }.getOrNull()
        val connectionId = (SecureRandom().nextLong() and Long.MAX_VALUE).coerceAtLeast(1L)
        return try {
            dataSocket.soTimeout = 500
            runCatching { dataSocket.receiveBufferSize = 256 * 1024 }
            controlSocket?.let {
                it.soTimeout = 500
                runCatching { it.receiveBufferSize = 64 * 1024 }
            }
            val stream =
                linkedMapOf<String, Any>(
                    "type" to AUDIO_STREAM_TYPE,
                    "streamConnectionID" to connectionId,
                    "audioFormat" to formatBit,
                    "audioType" to audioType,
                    "audioLatencyMs" to 250L,
                    // 与下行相反：这一路是车机把麦克风推给我们
                    "input" to true,
                    "dataPort" to dataSocket.localPort.toLong(),
                    "supportsRTPPacketRedundancy" to false,
                    "supportsHighAccuracyTimestamps" to false,
                )
            controlSocket?.let { stream["controlPort"] = it.localPort.toLong() }
            val body = BinaryPlist.encode(linkedMapOf("streams" to listOf(stream)))
            log(
                "MIC: 试探输入流 audioType=$audioType format=0x${formatBit.toString(16)} " +
                    "${sampleRate}Hz 本机 dataPort=${dataSocket.localPort}" +
                    " controlPort=${controlSocket?.localPort}",
            )
            val (statusLine, responseBody) =
                request(
                    "SETUP",
                    "rtsp://$host:${endpoint.airPlayPort}/",
                    body,
                    timeoutMillis = 8_000,
                    contentType = "application/x-apple-binary-plist",
                )
            log("MIC: SETUP [$statusLine]")
            if (!statusLine.contains("200")) {
                // 车机拒绝输入流 = 此路彻底不通，不必再看下一组组合
                log("MIC: 车机拒绝输入流——$statusLine")
                return -1
            }
            val parsed = runCatching { BinaryPlist.parse(responseBody) as? Map<*, *> }.getOrNull()
            log("MIC: SETUP 应答=$parsed")

            val deadline = SystemClock.uptimeMillis() + listenMillis
            val buf = ByteArray(4_096)
            var datagrams = 0
            var totalBytes = 0L
            while (SystemClock.uptimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                if (runCatching { dataSocket.receive(packet) }.isFailure) continue
                datagrams += 1
                totalBytes += packet.length
                if (datagrams == 1) {
                    val head =
                        buf.copyOfRange(0, minOf(16, packet.length))
                            .joinToString(" ") { "%02x".format(it) }
                    log(
                        "MIC: 首个数据报 ${packet.length}B from " +
                            "${packet.address}:${packet.port} head=$head",
                    )
                }
            }
            if (datagrams == 0) {
                log("MIC: ${listenMillis}ms 内没有数据报——这一组车机没推")
            } else {
                log("MIC: ✓ ${listenMillis}ms 内收到 $datagrams 个数据报 / $totalBytes B——车机在推麦克风")
            }
            datagrams
        } catch (error: Exception) {
            log("MIC: 探针异常 - ${error.message}")
            0
        } finally {
            runCatching { dataSocket.close() }
            runCatching { controlSocket?.close() }
        }
    }

    // ---- 车机麦输入流（AMcar 实验桥；只有上层打开实验开关才会调用）----

    /** 车机 `/info` 有没有声明我们支持的输入档位（speechRecognition 的 LPCM 24k）。 */
    fun supportedCarMicFormat(): AmcarMicStreamFormat? = AmcarMicStreamFormat.select(negotiatedInfo)

    /**
     * 开一路 AirPlay 麦克风输入流（车机 → 手机），按 AMcar 的单档单次纪律移植。
     *
     * 3874 曾对连续多组 `input=true` SETUP 回 400 并在 0.1 秒内拆链，所以这里最多发一次
     * SETUP；明确被拒时只关本地 UDP socket，不发 TEARDOWN、不重试、不动主音频流。
     * `framesPerPacket` 与 `spf` 同值，RECORD 只当尽力而为（接收端可能已在推流）。
     */
    @Synchronized
    fun openCarMicrophone(
        secret: ByteArray,
        output: (ByteArray) -> Boolean,
        isCurrent: () -> Boolean = { true },
        onForwarding: () -> Unit = {},
        onFailure: (String) -> Unit = {},
        onPrepared: (AmcarCarMicReceiver) -> Boolean = { true },
        onReady: () -> Boolean = { true },
    ): AmcarCarMicReceiver? {
        if (!isCurrent() || cancelled || socket == null) {
            log("CAR-MIC: 会话未就绪，跳过输入流 SETUP")
            return null
        }
        carMicrophone?.takeIf { !it.ready }?.let { closeCarMicrophone(it) }
        if (carMicrophone != null) {
            log("CAR-MIC: 已有输入流，本次不重复 SETUP")
            return null
        }
        val format =
            supportedCarMicFormat() ?: run {
                log("CAR-MIC: /info 未声明 speechRecognition LPCM24k 输入位图——不开流")
                return null
            }
        val host = lastAudioHost ?: receiverHost() ?: return null
        val id = (SecureRandom().nextLong() and Long.MAX_VALUE).coerceAtLeast(1L)
        val receiver =
            try {
                AmcarCarMicReceiver.prepare(id, secret, output, log, onForwarding, onFailure)
            } catch (error: Exception) {
                log("CAR-MIC: 绑定 UDP 端口失败 - ${error.message}")
                return null
            }
        var setupSent = false
        return try {
            carMicrophone = receiver
            if (!onPrepared(receiver) || !isCurrent()) {
                receiver.close()
                carMicrophone = null
                return null
            }
            val description = format.description(id, receiver.dataPort, receiver.controlPort)
            log("CAR-MIC: SETUP format=$format fields=$description")
            setupSent = true
            val (status, body) =
                request(
                    "SETUP",
                    "rtsp://$host:${endpoint.airPlayPort}/",
                    BinaryPlist.encode(mapOf("streams" to listOf(description))),
                    timeoutMillis = 6_000,
                    contentType = "application/x-apple-binary-plist",
                )
            log("CAR-MIC: SETUP result=$status")
            if (!status.contains("200")) {
                receiver.close()
                carMicrophone = null
                return null
            }
            val response = BinaryPlist.parse(body) as? Map<*, *> ?: error("Invalid microphone SETUP body")
            // 诊断用（2026-11-30）：车机回 200 不等于真的开了采集。
            // 响应里带 streamID 才算「已分配」；streams 为空/无 ID 时，
            // 现象就是 200 + packets=0（车机只在协议层接受）。
            log(
                "CAR-MIC: SETUP 响应 keys=${response.keys} streams=" +
                    ((response["streams"] as? List<*>)?.joinToString(" | ") ?: "无"),
            )
            val stream =
                (response["streams"] as? List<*>)
                    ?.filterIsInstance<Map<*, *>>()
                    ?.firstOrNull { (it["type"] as? Number)?.toInt() == 100 }
            receiver.streamId = (stream?.get("streamID") as? Number)?.toLong()
            if (!isCurrent() || cancelled || !receiver.ready) {
                closeCarMicrophone(receiver)
                return null
            }
            log("CAR-MIC: ✓ 输入流已接受 streamID=${receiver.streamId} dataPort=${receiver.dataPort}")
            if (!record()) log("CAR-MIC: RECORD 未确认（接收端可能已在推流）——继续监听，不拆输入流")
            if (!isCurrent() || cancelled || !receiver.ready) {
                closeCarMicrophone(receiver)
                return null
            }
            if (!onReady()) {
                closeCarMicrophone(receiver)
                return null
            }
            receiver.start()
            log("CAR-MIC: transport ready; waiting for first authenticated RTP")
            receiver
        } catch (error: Exception) {
            log("CAR-MIC: SETUP 失败 ${error.javaClass.simpleName}: ${error.message}")
            if (setupSent && !cancelled && socket != null) {
                closeCarMicrophone(receiver)
            } else {
                receiver.close()
                carMicrophone = null
            }
            null
        }
    }

    /** 关掉输入流。只在确实发过 SETUP 且会话还活着时才补一个 TEARDOWN 释放资源。 */
    @Synchronized
    fun closeCarMicrophone(receiver: AmcarCarMicReceiver? = carMicrophone) {
        val current = receiver ?: return
        current.close()
        if (carMicrophone !== current) return
        if (cancelled || socket == null) {
            carMicrophone = null
            return
        }
        val host = lastAudioHost ?: receiverHost()
        val streamId = current.streamId
        if (host != null && streamId != null) {
            val descriptor =
                linkedMapOf<String, Any>(
                    "type" to 100L,
                    "streamID" to streamId,
                )
            runCatching {
                val (status, _) =
                    request(
                        "TEARDOWN",
                        "rtsp://$host:${endpoint.airPlayPort}/",
                        BinaryPlist.encode(mapOf("streams" to listOf(descriptor))),
                        timeoutMillis = 3_000,
                    )
                log("CAR-MIC: TEARDOWN result=$status")
            }.onFailure { log("CAR-MIC: TEARDOWN 未确认 - ${it.message}") }
        } else {
            log("CAR-MIC: 输入流无可确认 streamID，仅关闭本地接收，未发送通配 TEARDOWN")
        }
        carMicrophone = null
    }

    /** 该 (type, audioType) 档位声明的输出延迟（ms）；无有效值用兜底。 */
    private fun latencyFor(
        info: Map<*, *>,
        audioType: String,
        streamType: Long = AUDIO_STREAM_TYPE,
        input: Boolean = false,
    ): Long {
        val key = if (input) "inputLatencyMicros" else "outputLatencyMicros"
        val declaredMs =
            (info["audioLatencies"] as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                ?.firstOrNull {
                    ((it["type"] as? Number)?.toLong()) == streamType &&
                        (it["audioType"] as? String)?.lowercase() == audioType
                }?.let { (it[key] as? Number)?.toLong() }
                ?.takeIf { it > 0 }
                ?.let { it / 1000 }
        // 2026-11-26：**信任车机声明值**，250ms 只当拿不到声明时的兜底。
        //
        // 原先无条件 `coerceAtLeast(250)`（catplay 对 AirPlay 镜像取 max(声明值,250)），
        // 于是车机说 35ms、真 iPhone 发 75ms，我们一律报 250ms。MBUX issue 里这台车
        // 对不上号的延迟直接判「参数不可接受」——音频 SETUP 后 1~132ms 就 control EOF，
        // 整轮作废。改成信任声明值后 latency=75/35ms，SETUP 不再被拒。
        //
        // 仍有夹取：声明值 <32ms 视为固件报错（低于 AirPlay 单帧时长），>2000ms 会让
        // 车机等不到首包。两者都夹回区间，而不是回落到兜底——兜底只在**没有**声明时用。
        return declaredMs
            ?.coerceIn(AUDIO_LATENCY_MIN_MS, AUDIO_LATENCY_MAX_MS)
            ?: AUDIO_LATENCY_FALLBACK_MS
    }

    /**
     * 车机身份文本（音频档位记忆的键来源）：只用 /info 里稳定的 model + manufacturer，
     * 蓝牙名/固件串会随重连变化，不能进键。
     */
    fun receiverIdentity(): String {
        val info = negotiatedInfo ?: return "unknown"
        val manufacturer = (info["manufacturer"] as? String).orEmpty().trim()
        val model = (info["model"] as? String).orEmpty().trim()
        return "$manufacturer $model".trim().ifBlank { "unknown" }
    }

    /**
     * SETUP #2：协商主屏视频流（type 110；[streamType]=111 时为仪表屏/副屏 AltScreen）。
     * streamConnectionID 由客户端指定，两端各自按会话加密方式派生流密钥；接收端开 TCP
     * 数据端口并在应答里返回。
     *
     * [displayUuid]：目标显示屏 uuid（必须与接收端 `/info displays[].uuid` 一致）。
     * [streamType]：110 = 主屏（默认，保持所有既有调用不变）、111 = 仪表屏/副屏。
     * [sessionKey]：pair-verify 派生的共享密钥；null = 未配对会话（`et=NONE`），
     * 按 catplay 走 AES-128-CTR + 全零会话密钥。
     */
    fun runScreenStream(
        sessionKey: ByteArray?,
        displayUuid: String? = null,
        streamType: Long = SCREEN_STREAM_TYPE,
    ): ScreenStreamInfo? {
        val isAlt = streamType == ALT_SCREEN_STREAM_TYPE
        val label = if (isAlt) "仪表屏流(type=$streamType)" else "主屏流(type=$streamType)"
        // 对照 catplay（真车验证）：streamConnectionID = 随机 u64（+1 保证非零）
        val connectionId = java.security.SecureRandom().nextLong() and Long.MAX_VALUE or 1L
        val streamUuid =
            displayUuid ?: java.util.UUID
                .randomUUID()
                .toString()
        log(
            "AIRPLAY: $label SETUP uuid=$streamUuid " +
                if (displayUuid == null) {
                    "（⚠️ /info 未提供 displayUuid，只能用随机值——车机可能收下流却不绑到任何屏）"
                } else {
                    "（来自 /info displays[].uuid）"
                },
        )
        val body =
            BinaryPlist.encode(
                linkedMapOf(
                    "streams" to
                        listOf(
                            linkedMapOf<String, Any?>(
                                // 110 = 主屏，111 = 仪表屏/副屏（100 是音频，DiPlay 会开 UDP 端口）
                                "type" to streamType,
                                "streamConnectionID" to connectionId,
                                // 真实 iPhone / catplay 发送端：uuid 与 latencyMs 都必带。
                                // uuid 必须是接收端 /info displays[] 声明的显示屏 UUID（真车会校验；
                                // 随机值曾致 Audi 直接 400 拆会话）。latencyMs=25 为 catplay 实测值。
                                "uuid" to streamUuid,
                                "latencyMs" to SCREEN_LATENCY_MS,
                            ),
                        ),
                ),
            )
        // 请求路径与 catplay 完全一致：流 SETUP 走 "/"（初始 SETUP 走 "/setup"）。
        // 部分接收端（Audi 固件）对路径敏感，路径不符会整包 400。
        val (statusLine, responseBody) =
            try {
                request(
                    "SETUP",
                    "/",
                    body,
                    contentType = "application/x-apple-binary-plist",
                )
            } catch (error: IOException) {
                log("AIRPLAY: $label 协商失败 - ${error.message}")
                return null
            }
        if (!statusLine.contains("200")) {
            log(
                "AIRPLAY: $label 协商应答 [$statusLine]（响应头：${lastResponseHeadOfRequest()}）\n" +
                    "  ↳ 请求体(${body.size}B)=" + body.joinToString("") { "%02x".format(it) },
            )
            return null
        }
        val root =
            try {
                BinaryPlist.parse(responseBody) as? Map<*, *>
            } catch (error: IllegalArgumentException) {
                null
            } ?: run {
                log("AIRPLAY: $label 协商应答解析失败")
                return null
            }
        val streams =
            root["streams"] as? List<*> ?: run {
                log("AIRPLAY: $label 协商应答缺少 streams")
                return null
            }
        val screen = streams.firstOrNull() as? Map<*, *>
        val dataPort = portOf(screen?.get("dataPort"))
        if (screen == null || dataPort == 0) {
            log("AIRPLAY: $label 被拒绝（streams=$streams）")
            return null
        }
        val cipher =
            if (sessionKey != null) {
                StreamFrameCipher.ChaCha(AirPlayStreamKeys.chachaStreamKey(sessionKey, connectionId))
            } else {
                val (key, iv) = AirPlayStreamKeys.aesStreamKeys(AirPlayStreamKeys.ZERO_SESSION_KEY, connectionId)
                StreamFrameCipher.AesCtr(key, iv)
            }
        log(
            "AIRPLAY: ✓ $label 协商成功 dataPort=$dataPort connId=$connectionId " +
                "加密=${if (cipher is StreamFrameCipher.ChaCha) "ChaCha20" else "AES-128-CTR（未配对会话）"}",
        )
        // 登记这条流：拆链时要按 (type, connId) 逐条 TEARDOWN
        noteStream(streamType, connectionId)
        if (isAlt) {
            altScreenUuid = streamUuid
        } else {
            screenUuid = streamUuid
        }
        return ScreenStreamInfo(connectionId, dataPort, cipher)
    }

    /** SETUP #2b：仪表屏/副屏视频流（type 111）。只给车机声明支持 altScreen 时调用。 */
    fun runAltScreenStream(
        sessionKey: ByteArray?,
        displayUuid: String?,
    ): ScreenStreamInfo? = runScreenStream(sessionKey, displayUuid, ALT_SCREEN_STREAM_TYPE)

    /** RECORD：激活会话（接收端 onSessionActive）。路径用相对 `/`（catplay record() 同款）。 */
    fun record(): Boolean {
        val budget =
            synchronized(transportLock) {
                val owner = socket
                if (owner == null || cancelled || owner.isClosed) null
                else recordBudget?.takeIf { it.owner === owner } ?: RecordBudget(owner).also { recordBudget = it }
            }
        if (budget == null) {
            log("AIRPLAY: RECORD 失败 - 控制通道未连接")
            return false
        }

        var callback: (() -> Unit)? = null
        val accepted =
            budget.serialize {
                if (!ownsRecordBudget(budget)) return@serialize false
                if (restrictSingleRecord && budget.accepted) {
                    log("AIRPLAY: 跳过重复 RECORD（本车机对重复 RECORD 过敏）——会话已激活，按成功处理")
                    return@serialize true
                }
                budget.beginAttempt()
                val statusLine =
                    try {
                        request(
                            "RECORD",
                            "/",
                            BinaryPlist.encode(linkedMapOf<String, Any?>()),
                            contentType = "application/x-apple-binary-plist",
                            requestSocket = budget.owner,
                        ).first
                    } catch (error: IOException) {
                        budget.finishAttempt(accepted = false)
                        log("AIRPLAY: RECORD 失败 - ${error.message}")
                        return@serialize false
                    }
                val ok = isStatus200(statusLine)
                synchronized(transportLock) {
                    // 旧连接的 200 可能与断开同时到达，不能拿它激活新连接。
                    if (!ownsRecordBudget(budget)) return@serialize false
                    budget.finishAttempt(ok)
                    if (ok) callback = takeFirstRecordCallbackLocked()
                }
                log(if (ok) "AIRPLAY: ✓ RECORD 完成——会话已激活" else "AIRPLAY: RECORD 应答 [$statusLine]")
                ok
            }
        callback?.invoke()
        return accepted
    }

    private fun ownsRecordBudget(budget: RecordBudget): Boolean =
        !cancelled && socket === budget.owner && !budget.owner.isClosed

    /**
     * 连接事件通道（接收端在 SETUP 应答的 eventPort 上等我们）。
     *
     * [sessionKey] 非 null 时用 Events 密钥加密（注意方向标签与直觉相反：接收端用
     * Events-Read 读我们的数据）；**null = 未配对会话，通道全程明文**（catplay
     * `EventsServer::unencrypted` 同款，pre-HomeKit 老车机只认这种）。
     * 读取线程把明文按 RTSP 报文重组、解析 plist 命令（如 hidSendReport 触摸）并回调 [onCommand]。
     *
     * @return true = 端口已连上且读线程已启动；false = 无 eventPort / 连不上。
     * 连接流程拿它判「半握手」：SETUP 回 200 但这里连不上，说明车机侧 CarPlay
     * 服务只答应了前半段，再往下推不会有画面（见 SessionController 的判定）。
     */
    fun connectEventChannel(
        sessionKey: ByteArray?,
        setup: SetupInfo,
        onCommand: (Map<*, *>) -> Unit = {},
    ): Boolean {
        lastEventSessionKey = sessionKey
        lastEventSetup = setup
        lastEventCommandHandler = onCommand
        synchronized(eventReconnectLock) {
            eventReconnectGeneration++
        }
        return openEventChannel(sessionKey, setup, onCommand, isReconnect = false)
    }

    private fun openEventChannel(
        sessionKey: ByteArray?,
        setup: SetupInfo,
        onCommand: (Map<*, *>) -> Unit,
        isReconnect: Boolean,
    ): Boolean {
        if (setup.eventPort == 0) {
            log("EVENT: SETUP 未提供 eventPort，跳过")
            return false
        }
        val host = receiverHost() ?: return false
        try {
            val socket = Socket()
            socket.connect(InetSocketAddress(resolveAddress(host), setup.eventPort), 5_000)
            socket.tcpNoDelay = true
            socket.soTimeout = 30_000
            // 2026-10-27 回退：控制/事件通道**不再**设 keepalive / TCP_USER_TIMEOUT。
            // 用户报「1.0.11 后车机导航播报无声」——音频数据面虽走独立 UDP，但音频 SETUP、
            // SET_PARAMETER(volume)、feedback 心跳全走这条控制通道，先在 socket 级把变量
            // 收回到与 1.0.10 完全一致的行为（视频数据口的 keepalive 保留，与音频无关）。
            log("EVENT: ✓ 已连接事件通道 $host:${setup.eventPort}（${if (sessionKey != null) "加密" else "明文"}）")
            val cipher =
                sessionKey?.let { secret ->
                    val phoneWriteKey =
                        AirPlayCrypto.hkdfSha512(
                            secret,
                            "Events-Salt".toByteArray(),
                            "Events-Read-Encryption-Key".toByteArray(),
                        )
                    val phoneReadKey =
                        AirPlayCrypto.hkdfSha512(
                            secret,
                            "Events-Salt".toByteArray(),
                            "Events-Write-Encryption-Key".toByteArray(),
                        )
                    ControlCipher(phoneReadKey, phoneWriteKey)
                }
            registerEventCommandChannel(socket, cipher)
            Thread({
                val input = socket.getInputStream()
                var ended = "EOF"
                val accumulator = RtspAccumulator()
                var pending = ByteArray(0)
                val buffer = ByteArray(8192)
                try {
                    while (true) {
                        val count =
                            try {
                                input.read(buffer)
                            } catch (_: java.net.SocketTimeoutException) {
                                // 30s 空闲是正常状态（事件通道低频）：仅作唤醒节拍，绝不能退出——
                                // 读取线程退出会被接收端视作事件连接断开并拆除整个会话（含视频/蓝牙）
                                continue
                            }
                        if (count < 0) {
                            log("EVENT: 通道关闭（EOF）")
                            break
                        }
                        pending += buffer.copyOf(count)
                        val plain =
                            if (cipher == null) {
                                val all = pending
                                pending = ByteArray(0)
                                all
                            } else {
                                val decrypted = cipher.decrypt(pending)
                                pending = decrypted.rest
                                decrypted.data
                            }
                        var eventOtherLogged = 0
                        for (message in accumulator.offer(plain)) {
                            // 完整会话录制：车机→手机的全部 RTSP（应答 + /command 请求）原文，
                            // 含 status 行与 CSeq——拆链前车机最后说了什么，只能从这条时间线上看。
                            SessionTrace.rtsp(
                                SessionTrace.Dir.RX,
                                "airplay-event",
                                message.head + SessionTrace.binary(message.body),
                            )
                            val firstLine = message.firstLine
                            // (a) 状态行（"RTSP/1.0 200 OK" 等）= 车机对**我们命令**的应答：
                            //     一律不回（回应答会触发乒乓回声，见 respondEventRequest）。
                            //     但**非 200 必须留痕**：`hidSetInputMode` 是发后不管，
                            //     车机若回 400/422（例如 uuid 类型或值不匹配），
                            //     旧代码把它静默丢掉，现场只能看到「命令发了、按键不来」。
                            if (firstLine.startsWith("RTSP/") || firstLine.startsWith("HTTP/")) {
                                val status = firstLine.substringAfter(' ').trim().take(48)
                                if (!status.startsWith("200")) {
                                    if (eventRejectSignatures.add(status) && eventRejectSignatures.size <= 8) {
                                        log("EVENT: ⚠ 车机拒绝命令 [$firstLine]（首次出现，同类只记一次）")
                                    } else {
                                        eventRejects += 1
                                    }
                                }
                                continue
                            }
                            // (b) 请求判定：方法 token + "/"-开头路径。畸形行（如 "OK 200 OK"：
                            //     第 2 token 是数字）判为非请求 → 静默丢弃，不回不记
                            val tokens = firstLine.split(" ")
                            val isRequest = tokens.size >= 2 && tokens[1].startsWith("/")
                            if (!isRequest) continue
                            // 车机请求：立即回 200（echo 请求 CSeq）；/command 走分发，其余节流留痕
                            val cseq = CSEQ_REGEX.find(message.head)?.groupValues?.get(1)
                            if (!firstLine.contains("/command")) respondEventRequest(cseq)
                            if (!firstLine.contains("/command")) {
                                unknownEventRequests++
                                if (unknownEventRequests <= 10) {
                                    log("EVENT: 未知请求 [$firstLine] body=${message.body.size}B")
                                }
                                continue
                            }
                            var commandError: String? = null
                            val parsed =
                                try {
                                    val result = BinaryPlist.parseRecovered(message.body)
                                    result.note?.let { note ->
                                        log("EVENT: /command 容错解析成功——$note")
                                    }
                                    result.value
                                } catch (error: Throwable) {
                                    // 不能只 catch IllegalArgumentException：越界/长度异常若逃出
                                    // 这里会直接打死事件读线程，车机会把整个会话拆掉。
                                    commandError = "${error.javaClass.simpleName}: ${error.message}"
                                    null
                                }
                            val command = parsed as? Map<*, *>
                            if (command == null) {
                                respondEventRequest(cseq)
                                // 车机每秒都会 POST 一条解不出来的 /command——按「体型指纹」
                                // 去重，每种体型留一次全文（原因 + 报文头 + 完整 hex），其余只计数。
                                badEventCommands++
                                val signature =
                                    message.body.size.toString() + ":" + hexPrefix(message.body, 8)
                                if (badEventSignatures.add(signature) && badEventSignatures.size <= 4) {
                                    log(
                                        "EVENT: 命令无法识别 [$firstLine] body=${message.body.size}B " +
                                            "原因=" + (commandError ?: "解析结果=${parsed?.javaClass?.simpleName}"),
                                    )
                                    log(
                                        "EVENT: 命令报文头=" +
                                            message.head.replace("\r\n", " | ").take(300),
                                    )
                                    log("EVENT: 命令报文体（${message.body.size}B）hex=" + hexDump(message.body))
                                }
                                if (badEventCommands % 120 == 0) {
                                    log("EVENT: 累计 $badEventCommands 条 /command 解析失败（已静默，仅计数）")
                                }
                                continue
                            }
                            var audioTransfer: AirPlayResourceState.CarAudioTransfer? = null
                            // 命令类型清单：每种只落一行。按键/触摸都藏在 hidSendReport 的
                            // 报文体里，但换一台车可能换 type——先保证「它到底说了哪些 type」
                            // 在日志里是可回答的问题。
                            val commandType = command["type"]?.toString()
                            if (commandType != null && eventCommandTypes.size < 24 && eventCommandTypes.add(commandType)) {
                                // 每种 type 首次出现时把 **params 的值**也打出来：只看键名等于
                                // 只知道「它带了个字段」，不知道带的是什么；换车排查时这点最致命。
                                log(
                                    "EVENT: 车机命令 type=$commandType（本轮首次出现）params=" +
                                        AirPlayResourceState.paramsText(command["params"] ?: command),
                                )
                            }
                            // changeModes 在事件应答里直接回仲裁后的归属（不另发一轮阻塞的 modesChanged）
                            val reply =
                                if (command["type"] == "changeModes") {
                                    val changeParams = command["params"] as? Map<*, *>
                                    val sinceRecord = recordBudget?.elapsedSinceAttemptMs() ?: Long.MAX_VALUE
                                    val initialRestore =
                                        !initialScreenTakeoverIgnored &&
                                            AirPlayResourceState.isInitialRestoreReason(changeParams) &&
                                            sinceRecord in 0L..INITIAL_TAKE_GRACE_MS
                                    if (initialRestore) initialScreenTakeoverIgnored = true
                                    audioTransfer = resourceState.applyCarChange(changeParams, initialRestore)
                                    // 两行：①人读的状态（谁持有、借用者是谁）；②报文原文（含所有
                                    // 未知字段）。reasonStr 在别克 6369 上恒为空串，只能靠原文里
                                    // 的 borrowID / transferType / 约束值来判断车机在干什么。
                                    log(
                                        "EVENT: changeModes reasonStr=" +
                                            AirPlayResourceState.reasonText(changeParams) +
                                            (if (initialRestore) " [初始接管豁免：RECORD 后 ${sinceRecord}ms，不拆屏流]" else "") +
                                            " " + resourceState.describe(),
                                    )
                                    log("EVENT: changeModes 原文=" + AirPlayResourceState.paramsText(changeParams))
                                    BinaryPlist.encode(linkedMapOf("status" to 0L, "params" to resourceState.command()["params"]))
                                } else {
                                    ByteArray(0)
                                }
                            respondEventRequest(cseq, reply)
                            if (cancelled) continue
                            if (audioTransfer != null) {
                                try {
                                    onCarAudioTransfer?.invoke(audioTransfer)
                                } catch (error: Exception) {
                                    log("EVENT: 音频归属变更通知异常 - ${error.message}")
                                }
                            }
                            try {
                                onCommand(command)
                            } catch (error: Exception) {
                                log("EVENT: 命令处理异常 - ${error.message}")
                            }
                        }
                    }
                } catch (error: IOException) {
                    log("EVENT: 读取结束 - ${error.message}")
                    ended = error.message ?: "IOException"
                } finally {
                    transportEnded(socket, event = true, reason = "event $ended")
                    runCatching { socket.close() }
                }
            }, "event-reader").apply {
                isDaemon = true
                start()
            }
        } catch (error: IOException) {
            // 返回值给调用方判定「半握手」用：SETUP 回 200 但事件口拒绝连接，
            // 是车机侧 CarPlay 服务没起来的典型形态（2026-11-02 MBUX 两轮实测）。
            log("EVENT: 连接失败 - ${error.message}")
            // 端口**拒绝**（不是超时）是车机那半边没在监听的硬证据：交给「车机端 CarPlay
            // 是否已退出」的判定，与「本轮要不到 0x4301」同时成立即可判死（CarPlayUplinkHealth）。
            val reason = error.message.orEmpty()
            // 会话中途后台重连事件口的拒绝不计入「车机 CarPlay 已退出」健康判据。
            if (!isReconnect &&
                (reason.contains("ECONNREFUSED", ignoreCase = true) ||
                    reason.contains("Connection refused", ignoreCase = true))
            ) {
                CarPlayUplinkHealth.notePortRefused()
            }
            return false
        }
        return true
    }

    /** 流式 RTSP 报文重组器：喂入任意分片明文，弹出完整消息（首行 + body）。 */
    private class RtspAccumulator {
        /** 完整报文：首行（分类用）、头部全文（提取 CSeq）、body。 */
        class Message(
            val firstLine: String,
            val head: String,
            val body: ByteArray,
        )

        private var buffer = ByteArray(0)

        fun offer(bytes: ByteArray): List<Message> {
            if (bytes.isEmpty()) return emptyList()
            buffer += bytes
            val messages = ArrayList<Message>()
            while (true) {
                val index = indexOf(buffer, HEAD_SEPARATOR)
                if (index < 0) break
                val headText = String(buffer, 0, index, Charsets.ISO_8859_1)
                val (firstLine, contentLength) = parseRtspHead(headText)
                val bodyStart = index + HEAD_SEPARATOR.size
                if (buffer.size - bodyStart < contentLength) break
                messages +=
                    Message(
                        firstLine,
                        headText,
                        buffer.copyOfRange(bodyStart, bodyStart + contentLength),
                    )
                buffer = buffer.copyOfRange(bodyStart + contentLength, buffer.size)
            }
            return messages
        }
    }

    /**
     * `GET /info`（catplay `AirPlayRtspClient::info` 同款）：
     * body 是**空的 bplist 字典**（不是零长度），Content-Type 必须是
     * `application/x-apple-binary-plist`。老固件（210.81 时代）对无 body/错
     * Content-Type 的 /info 会回 400/455，后续 SETUP 直接失败。
     */
    private fun requestInfo(timeoutMillis: Int = 10_000): Pair<String, ByteArray> =
        request(
            "GET",
            "/info",
            BinaryPlist.encode(linkedMapOf<String, Any?>()),
            timeoutMillis,
            contentType = "application/x-apple-binary-plist",
        )

    // ---- RTSP 请求 ----

    private fun ensureConnected(timeoutMillis: Int = 5_000): Boolean {
        if (cancelled) return false
        if (socket?.isConnected == true && socket?.isClosed == false) return true
        connectionRefused = false
        // 快照端点与代数：连接期间主控可能换端点（0x4301 晚到），
        // 若用旧地址建好连接再被请求，会一直连错机器到本轮超时。
        val target = endpoint
        val generation = endpointGeneration
        val candidates = EndpointHosts.candidates(target.ipAddresses)
        if (candidates.isEmpty()) {
            log("AIRPLAY: 0x4301/ mDNS 未提供可用地址，无法连接")
            // 审计：走到了「拿不到 AirPlay 端点」这一步。新代车机（WiFi 凭据走
            // 0x4300→0x4301）唯一的地址来源就是 0x4301 或 mDNS，两者都没有就是硬缺口；
            // 老车机还多一条网关兜底（SPEC §3.4），所以这里只作 WARN 记录、不改变流程。
            ProtocolAudit.record(
                ProtocolAudit.Code.WIFI_NEW_WITHOUT_AP,
                detail = "端点无可用地址（0x4301 与 _airplay._tcp 都没给出）",
                evidence = "ssid=${target.ssid} airPlayPort=${target.airPlayPort}",
            )
            return false
        }
        if (target.airPlayPort <= 0) {
            log("AIRPLAY: 端口未知（${target.airPlayPort}），无法连接")
            return false
        }
        val failures = ArrayList<String>(candidates.size)
        for (host in candidates) {
            val address =
                try {
                    resolveAddress(host)
                } catch (error: Exception) {
                    failures += "$host（解析失败：${error.message}）"
                    continue
                }
            try {
                val newSocket = Socket()
                newSocket.connect(InetSocketAddress(address, target.airPlayPort), timeoutMillis)
                if (generation != endpointGeneration) {
                    // 连接途中端点已更新：丢弃这条旧连接，下一轮按新地址重连
                    runCatching { newSocket.close() }
                    return false
                }
                // 读由独立读线程负责（阻塞等数据），请求超时由待响应表的 poll 控制；
                // 这里若留 soTimeout，读线程会周期性收到 SocketTimeoutException 而退出
                newSocket.soTimeout = 0
                // 2026-10-27 回退：控制通道保持「只做 TCP 连接、不加内核级超时」的原状
                // （见事件通道同处注释）。音频 UDP 的 dataPort/controlPort 都是由这条通道
                // 协商出来的，先排除 socket 级改动对音频通路建立的任何影响。
                socket = newSocket
                activeAddress = address
                activeHost = addressLiteral(address)
                log("AIRPLAY: TCP 已连通 $activeHost:${target.airPlayPort}（本机 ${newSocket.localAddress.hostAddress}）")
                return true
            } catch (error: IOException) {
                if (error is java.net.ConnectException &&
                    error.message.orEmpty().contains("refused", ignoreCase = true)
                ) {
                    connectionRefused = true
                }
                failures += "$host（${error.message}）"
            }
        }
        log(
            "AIRPLAY: 连接失败 - ${failures.joinToString("；")}\n" +
                "  ↳ 若反复失败：确认手机当前连的是接收端热点 \"${target.ssid}\"，" +
                "而不是家里/公司 WiFi（绑定到的网络不对时到达不了车机网段）",
        )
        return false
    }

    /**
     * 解析连接地址。IPv6 link-local 必须带 scope（`%wlan0`）才能被 Java 使用：
     * mDNS 返回的通常是带 scope 的地址，而 0x4301 里的 `fe80::…` 不带——这里补上
     * 当前 WiFi 接口，否则 `connect` 会报 Network is unreachable。
     */
    private fun resolveAddress(host: String): InetAddress {
        val address = InetAddress.getByName(host)
        if (address is Inet6Address && address.isLinkLocalAddress && address.scopeId == 0) {
            val zone = host.substringAfter('%', "").takeIf { it.isNotEmpty() }
            val iface = zone?.let { runCatching { NetworkInterface.getByName(it) }.getOrNull() } ?: wifiInterface()
            if (iface != null) {
                return Inet6Address.getByAddress(null, address.address, iface)
            }
        }
        return address
    }

    /** 找承载车机热点流量的接口（IPv6 link-local scope 用）。 */
    private fun wifiInterface(): NetworkInterface? {
        val candidates =
            runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            }.getOrDefault(emptyList())
        return candidates.firstOrNull { nic ->
            nic.isUp &&
                !nic.isLoopback &&
                (nic.name.startsWith("wlan") || nic.name.startsWith("ap") || nic.name.startsWith("eth"))
        } ?: candidates.firstOrNull { nic -> nic.isUp && !nic.isLoopback }
    }

    /**
     * 地址文本：IPv6 链路本地必须带 scope 才能被后续 `InetAddress.getByName` 使用。
     * 统一输出**数字 scope id**（`fe80::1%3`）——接口名形式在不同 ROM 上的解析支持不一致。
     */
    private fun addressLiteral(address: InetAddress): String {
        val text = address.hostAddress ?: return address.toString()
        if (address is Inet6Address && address.scopeId != 0) {
            return "${text.substringBefore('%')}%${address.scopeId}"
        }
        return text
    }

    private fun post(
        path: String,
        body: ByteArray,
    ): ByteArray {
        val (statusLine, responseBody) = request("POST", path, body)
        if (!statusLine.contains("200")) {
            throw IOException("POST $path 应答 [$statusLine]")
        }
        return responseBody
    }

    /**
     * 配对请求（pair-setup / pair-verify）：Apple 客户端与 catplay PairingHelperTx 同款头。
     * carplay 真车实测（catplay TX 方向工作于真实车机）：
     *  - Content-Type: application/pairing+tlv8
     *  - X-Apple-HKP: 2（HomeKit 配对 v2，Apple 客户端的标识头）
     *  - X-Apple-PD: 1（Pair-Derive，pair-verify 专用）
     * 2026-10-11：此前发默认 application/octet-stream 且无这两个头，奥迪对
     * pair-setup/pair-verify 全部回 403（HTTP 层拒绝，未进入 TLV 解析）。
     */
    private fun postPairing(
        path: String,
        body: ByteArray,
    ): ByteArray {
        val extra =
            buildList {
                add("X-Apple-HKP" to "2")
                if (path.endsWith("pair-verify")) add("X-Apple-PD" to "1")
            }
        val (statusLine, responseBody) =
            request(
                "POST",
                path,
                body,
                contentType = "application/pairing+tlv8",
                extraHeaders = extra,
            )
        // 诊断（真车 403 排查）：请求长度 + 应答状态行/长度/头部字节
        val headHex = responseBody.take(16).joinToString(" ") { "%02x".format(it) }
        log(
            "AIRPLAY: $path req=${body.size}B -> [$statusLine] resp=${responseBody.size}B" +
                if (responseBody.isNotEmpty()) " head=[$headHex]" else "",
        )
        if (!statusLine.contains("200")) {
            throw IOException("POST $path 应答 [$statusLine]")
        }
        return responseBody
    }

    private fun request(
        method: String,
        path: String,
        body: ByteArray,
        timeoutMillis: Int = 10_000,
        contentType: String = "application/octet-stream",
        extraHeaders: List<Pair<String, String>> = emptyList(),
        requestSocket: Socket? = socket,
    ): Pair<String, ByteArray> {
        val client = requestSocket ?: throw IOException("未连接")
        // System.nanoTime：单调时钟，JVM 单测里也可用
        val startedAt = System.nanoTime()
        val queue = java.util.concurrent.LinkedBlockingQueue<Pair<String, ByteArray>>(1)
        val cseq: Int
        synchronized(rtspWriteLock) {
            if (socket !== client) throw IOException("控制通道已更换")
            startReaderLocked(client)
            cseq = ++cSeq
            // 先登记再写：响应可能在 write 返回前就到达
            pendingResponses[cseq] = queue
            try {
                val head =
                    "$method $path RTSP/1.0\r\n" +
                        "CSeq: $cseq\r\n" +
                        "User-Agent: AirPlay/$SENDER_SOURCE_VERSION\r\n" +
                        "Content-Type: $contentType\r\n" +
                        extraHeaders.joinToString("") { "${it.first}: ${it.second}\r\n" } +
                        "Content-Length: ${body.size}\r\n" +
                        "\r\n"
                val plaintext = head.toByteArray(Charsets.US_ASCII) + body
                io.github.shaonialife.carptocar.util.RtspDump.tx("$method $path", head, body)
                val encryption = cipher
                SessionTrace.rtsp(
                    SessionTrace.Dir.TX,
                    "airplay-ctrl",
                    head + SessionTrace.binary(body),
                )
                val wire =
                    if (encryption != null) {
                        synchronized(encryption) { encryption.encrypt(plaintext) }
                    } else {
                        plaintext
                    }
                val output = client.getOutputStream()
                output.write(wire)
                output.flush()
            } catch (error: Throwable) {
                pendingResponses.remove(cseq)
                throw error
            }
        }
        val response =
            try {
                queue.poll(timeoutMillis.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
                    ?: throw IOException("RTSP 超时（${timeoutMillis}ms，CSeq=$cseq $method $path）")
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("RTSP 被中断（CSeq=$cseq $method $path）")
            } finally {
                pendingResponses.remove(cseq)
            }
        // 慢应答留痕：>1.5s 说明车机在内部仲裁（同类问题排查的第一手证据）
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000
        if (elapsed > 1_500) {
            log("AIRPLAY: 慢应答 ${elapsed}ms（$method $path，CSeq=$cseq）——等待期间心跳未中断")
        }
        if (response.first == RTSP_CLOSED_MARK) {
            throw IOException("控制通道已关闭（CSeq=$cseq $method $path）")
        }
        lastRequestCSeq.set(cseq)
        return response
    }

    /**
     * 控制通道读线程：统一收包、解密、按 CSeq 把响应派发给对应请求。
     *
     * 为什么必须异步（2026-10-17 实测根因）：奥迪的音频 SETUP 应答要 ~2.7s，此前
     * 「一条连接一把锁 + 同步读响应」会让 feedback 心跳在这段时间完全停摆；车机对
     * feedback 有 ~3s 看门狗——音频 SETUP 期间断供即 reset 事件通道并拆掉整轮会话
     * （日志特征：feedback #1 与 #2 间隔 2.7s、随后 `EVENT: 读取结束 - Connection reset`）。
     * 改为异步后任何长请求都不再阻塞心跳。
     */

    /**
     * 读线程按「加密是否已启用」切分缓冲区：
     * cipher 从 null 变为非 null 的那一刻（pair-verify 完成），此前的明文残渣必须丢弃——
     * 若把明文尾巴拼进密文帧解析，ChaCha 帧边界会错位、后续所有应答都解不出来。
     */
    private fun readLoop(
        client: Socket,
        generation: Int,
    ) {
        var cipherPending = ByteArray(0)
        var ended = "EOF"
        var buffer = ByteArray(0)
        var encryptedMode = false
        try {
            val input = client.getInputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                val encryption = cipher
                if (encryption != null && !encryptedMode) {
                    // 切换点：清掉明文侧残留，之后一律走帧解密
                    encryptedMode = true
                    cipherPending = ByteArray(0)
                }
                val data =
                    if (encryption == null) {
                        chunk.copyOf(count)
                    } else {
                        cipherPending += chunk.copyOf(count)
                        val decrypted =
                            try {
                                synchronized(encryption) { encryption.decrypt(cipherPending) }
                            } catch (error: Exception) {
                                ended = "decrypt ${error.message}"
                                break
                            }
                        cipherPending = decrypted.rest
                        decrypted.data
                    }
                if (data.isEmpty()) continue
                buffer += data
                while (true) {
                    val parsed = parseRtspMessage(buffer) ?: break
                    buffer = parsed.rest
                    dispatchResponse(parsed.statusLine, parsed.body, parsed.head)
                }
            }
        } catch (error: Exception) {
            ended = "${error.javaClass.simpleName}: ${error.message}"
        } finally {
            // 只由「当前」读线程清账：重连会换 socket 与新读线程，旧线程不得误伤新会话
            if (generation == readerGeneration) {
                transportEnded(client, event = false, reason = "control $ended")
            }
            runCatching { client.close() }
        }
    }

    /** 控制通道报文（CSeq 派发用；head 供诊断与请求/应答分类）。 */
    private class RtspMessage(
        val statusLine: String,
        val body: ByteArray,
        val head: String,
    ) {
        val cseq: Int? get() =
            CSEQ_REGEX
                .find(head)
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()

        /** 车机主动发来的请求（首行是 `METHOD /path RTSP/1.0`）；应答首行是 `RTSP/1.0 200 OK`。 */
        val isRequest: Boolean
            get() {
                val tokens = statusLine.split(" ")
                return tokens.size >= 2 && tokens[1].startsWith("/")
            }
    }

    private fun dispatchResponse(
        statusLine: String,
        body: ByteArray,
        head: String,
    ) {
        io.github.shaonialife.carptocar.util.RtspDump.rx(statusLine, head, body)
        val message = RtspMessage(statusLine, body, head)
        message.cseq?.let { responseHeads[it] = head }
        val queue = message.cseq?.let { pendingResponses[it] }
        if (queue != null) {
            queue.offer(message.statusLine to message.body)
            return
        }
        // 无匹配：车机可能在控制通道上发自己的请求（须回 200 否则它会拆通道）。
        // 仅节流留痕，不静默丢弃——此前同步实现会把它错当成前一个请求的应答。
        unmatchedMessages++
        if (unmatchedMessages <= 5) {
            log(
                "AIRPLAY: 控制通道无匹配报文（#$unmatchedMessages）" +
                    "[$statusLine] cseq=${message.cseq} request=${message.isRequest} body=${body.size}B",
            )
        }
        if (message.isRequest) {
            // 复用请求 CSeq 回空应答（与事件通道同一约定）
            runCatching {
                val payload =
                    "RTSP/1.0 200 OK\r\nContent-Length: 0\r\n" +
                        (message.cseq?.let { "CSeq: $it\r\n" } ?: "") + "\r\n"
                val encryption = cipher
                synchronized(rtspWriteLock) {
                    val out = socket?.getOutputStream() ?: return@runCatching
                    out.write(
                        if (encryption != null) {
                            synchronized(encryption) { encryption.encrypt(payload.toByteArray(Charsets.US_ASCII)) }
                        } else {
                            payload.toByteArray(Charsets.US_ASCII)
                        },
                    )
                    out.flush()
                }
            }
        }
    }

    /** 无匹配报文计数（节流日志用）。 */
    private var unmatchedMessages = 0

    private fun failAllPending(reason: String) {
        val waiting = pendingResponses.values.toList()
        pendingResponses.clear()
        if (waiting.isEmpty()) return
        log("AIRPLAY: $reason——唤醒 ${waiting.size} 个待响应请求")
        waiting.forEach { it.offer(RTSP_CLOSED_MARK to ByteArray(0)) }
    }

    private fun startReaderLocked(client: Socket) {
        if (readerSocket === client && readerThread?.isAlive == true) return
        val previous = readerSocket
        readerSocket = client
        val generation = ++readerGeneration
        readerThread =
            Thread({ readLoop(client, generation) }, "airplay-rtsp-reader").apply {
                isDaemon = true
                start()
            }
        // 旧 socket 由本线程持有其输入流：必须关掉（会抛 SocketException 让旧读线程退出），
        // 否则两个读线程可能阻塞在同一连接上抢包——异步派发后这会导致响应错投
        if (previous != null && previous !== client) {
            runCatching { previous.close() }
        }
    }

    /** 待响应的 CSeq → 响应队列（异步派发；feedback 不再被长请求饿死）。 */
    private val pendingResponses =
        java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.LinkedBlockingQueue<Pair<String, ByteArray>>>()

    /** 写侧串行：CSeq 分配 + 加密器写计数 + socket 写必须原子（读侧在独立线程）。 */
    private val rtspWriteLock = Any()

    private var readerThread: Thread? = null
    private var readerSocket: Socket? = null

    /** 读线程代次：重连后旧线程不得清理新会话的待响应表。 */
    private var readerGeneration = 0

    /** 最近一次 RTSP 响应头（按 CSeq 存：读线程与请求线程并发，单一字段会错配到别的请求）。 */
    private val responseHeads = java.util.concurrent.ConcurrentHashMap<Int, String>()

    /** 本线程最近一次 request() 的 CSeq（诊断取响应头用；ThreadLocal 避免并发错配）。 */
    private val lastRequestCSeq = ThreadLocal<Int>()

    /** 取本线程最近一次请求的响应头（诊断用；读不到返回空串）。 */
    private fun lastResponseHeadOfRequest(): String =
        lastRequestCSeq
            .get()
            ?.let { responseHeads[it] }
            ?.replace("\r\n", " | ")
            .orEmpty()

    /** 解析结果（报文 + 未消费的剩余字节）。 */
    private class ParsedRtsp(
        val statusLine: String,
        val body: ByteArray,
        val head: String,
        val rest: ByteArray,
    )

    /**
     * 从缓冲区切出完整报文（头 + Content-Length body）。
     * 只在控制通道读线程里调用（缓冲区是该线程的局部状态，无跨线程共享）。
     */
    private fun parseRtspMessage(buffer: ByteArray): ParsedRtsp? {
        val separatorIndex = indexOf(buffer, HEAD_SEPARATOR)
        if (separatorIndex < 0) return null
        val headText = String(buffer, 0, separatorIndex, Charsets.ISO_8859_1)
        val (statusLine, contentLength) = parseRtspHead(headText)
        val bodyStart = separatorIndex + HEAD_SEPARATOR.size
        if (buffer.size - bodyStart < contentLength) return null
        val responseBody = buffer.copyOfRange(bodyStart, bodyStart + contentLength)
        val rest =
            if (buffer.size > bodyStart + contentLength) {
                buffer.copyOfRange(bodyStart + contentLength, buffer.size)
            } else {
                ByteArray(0)
            }
        return ParsedRtsp(statusLine, responseBody, headText, rest)
    }

    // ---- 身份持久化 ----

    private fun loadOrCreateIdentity(): ControllerIdentity {
        val preferences = context?.getSharedPreferences("airplay_identity", Context.MODE_PRIVATE)
        val storedId = preferences?.getString("pairingId", null)
        val storedPrivate = preferences?.getString("privateKey", null)
        if (storedId != null && storedPrivate != null) {
            val privateKey = Base64.getDecoder().decode(storedPrivate)
            val publicKey = AirPlayCrypto.ed25519PublicKey(privateKey)
            return ControllerIdentity(storedId, privateKey, publicKey)
        }
        val keyPair = AirPlayCrypto.ed25519Generate()
        val pairingId = UUID.randomUUID().toString()
        preferences
            ?.edit()
            ?.putString("pairingId", pairingId)
            ?.putString("privateKey", Base64.getEncoder().encodeToString(keyPair.privateKey))
            ?.apply()
        return ControllerIdentity(pairingId, keyPair.privateKey, keyPair.publicKey)
    }

    // ---- 工具 ----

    /**
     * 接收端地址（事件通道 / iAP 隧道 / 视频 / 音频共用）。
     *
     * 优先用**配对时真正连通**的那个地址：多地址端点里 IPv4 可能不可达（奥迪热点
     * 常只给链路本地 IPv6），其它通道若各自回头挑 IPv4 就会「控制通道通了、视频通不了」。
     */
    private fun receiverHost(): String? = activeHost ?: EndpointHosts.candidates(endpoint.ipAddresses).firstOrNull()

    /**
     * 会话级 SETUP 自报的 deviceID（接收端用于识别「这是哪台 iPhone」）。
     *
     * 必须是本机真实蓝牙 MAC：WinPlay 2026-10-19 实测按用户选中的 iPhone 蓝牙
     * 地址过滤，占位/假值一律 403；Audi MIB3 与 DiPlay 不校验，所以旧写死值
     * 一直没暴露问题。BT 阶段必然已解析并缓存（0x4300/0x4E0E 也依赖它），
     * 这里优先读缓存避免再起 shell；缓存缺失才走一次阻塞解析。
     */
    private fun setupDeviceId(): String {
        val applicationContext = context ?: return DeviceIdentity.PLACEHOLDER_MAC
        // 缓存命中即返回（BT 阶段已解析）；缺失时才允许一次阻塞查询。
        return DeviceIdentity.cachedBluetoothMac()
            ?: DeviceIdentity.bluetoothMac(applicationContext)
    }

    /**
     * 构造会话级 SETUP 报文体（拆出来是为了单测：deviceID 一旦退回写死假值，
     * WinPlay 这类按设备过滤的接收端会直接 403，且现象是 45 秒后才断开）。
     */
    internal fun buildSessionSetupBody(
        deviceId: String,
        timingPort: Int,
        /** false = 未配对/未加密会话：必须显式带 `et=NONE`（catplay do_initial_setup 同款）。 */
        encrypted: Boolean = true,
        /** Wi-Fi 站端 MAC（Apple CarPlay 规范中与蓝牙 deviceID 区分；缺失时回退 deviceId）。 */
        macAddress: String = deviceId,
    ): ByteArray {
        // 实验开关：裁掉无实现路径的扩展能力（默认关 → 原样返回 14 项同一列表）。
        val offeredFeatures = FeatureTrimOption.apply(CONTROLLER_FEATURES)
        if (FeatureTrimOption.enabled && !featureTrimLogged) {
            featureTrimLogged = true
            log(
                "AIRPLAY: 能力清单精简 ${CONTROLLER_FEATURES.size} → ${offeredFeatures.size} 项（去掉 " +
                    CONTROLLER_FEATURES.filterNot { it in offeredFeatures }.joinToString("/") + "）",
            )
        }
        val fields =
            linkedMapOf<String, Any?>(
                "deviceID" to deviceId,
                "macAddress" to macAddress,
                "name" to "iPhone",
                "model" to "iPhone14,2",
                "osName" to "iPhone OS",
                "osBuildVersion" to "19A404",
                "osVersion" to "15.0.2",
                // iPhone 自己的 AirPlay 版本（catplay 实证值）；此前误用车机的 320.17.7
                "sourceVersion" to SENDER_SOURCE_VERSION,
                "timingPort" to timingPort.toLong(),
                "sessionUUID" to
                    java.util.UUID
                        .randomUUID()
                        .toString()
                        .uppercase(),
                "sessionCorrelationUUID" to
                    java.util.UUID
                        .randomUUID()
                        .toString()
                        .uppercase(),
                // 打开接收端统计：4580（CL3D）的 libairplay 只有在这个键为 true 时，才会在
                // `/feedback` 里多回一个 `statsDictionary`，里面带**屏幕流实收帧率 rfps**。
                // 那是手机侧唯一能回答「车机到底收没收到视频帧」的探针（见 AirPlayReceiverStats）。
                // 代价只是 /feedback 每包多几百字节，可忽略；关掉就看不到收帧统计。
                "statsCollectionEnabled" to true,
                "updateSessionRequest" to false,
                "keepAliveLowPower" to true,
                // 车机侧 `enabledFeatures = 车机支持 ∩ 手机提议`，多提会让它按「你会」开分支，
                // 再发来我们不会处理的报文——那是静默失效，比直接 400 难查。
                "features" to offeredFeatures,
            )
        if (!encrypted) {
            // AirPlayEncryptionType::NONE = 1<<0（catplay 未走 /pair-setup 时的降级值）。
            // 缺这个键时严格接收端可能把会话当成「加密但无密钥」而拒绝。
            fields["et"] = 1L
        }
        return BinaryPlist.encode(fields)
    }

    private fun typeName(value: Any?): String =
        when (value) {
            null -> "null"
            is ByteArray -> "data(${value.size}B)"
            is List<*> -> "list(${value.size})"
            is Map<*, *> -> "dict(${value.size})"
            is String -> "str(${value.length})"
            else -> value.javaClass.simpleName
        }

    private fun logInfoSummary(root: Map<*, *>) {
        // 顶层字段全量清单（键: 类型）——车机把能力藏在哪个键下一目了然，避免只认得
        // Apple 官方那几个键（宝马 iD9 的 HID 声明可能就在我们没解析的键上）
        log(
            "AIRPLAY: /info 顶层字段(${root.size})=" +
                root.entries.joinToString(" ") { (key, value) -> "$key:${typeName(value)}" },
        )
        // 任何名字里带 hid 的键都完整打印（设备清单 + 描述符是触摸通路的前提）
        root.entries
            .filter { (key, _) -> key.toString().contains("hid", ignoreCase = true) }
            .forEach { (key, value) -> log("AIRPLAY: /info $key=$value") }
        val features = root["features"] as? Long
        log(
            "AIRPLAY: /info 摘要 name=${root["name"]} model=${root["model"]} " +
                "deviceID=${root["deviceID"]}" +
                if (features != null) " features=0x${features.toString(16)}" else "",
        )
        // ---- 通告一致性（SPEC §3.2 / §8 步 7）----
        // 车机有两套自报口径：mDNS TXT（Bonjour 里）与 /info（RTSP 里）。规范要求严格一致；
        // 不一致是 SETUP 400 的常见根因——接收端会拿 TXT 的内容校验我们 SETUP 里声明的
        // features，两边对不上就拒绝（真实车机不做友好提示，只回 400）。
        val txtFeatures = currentEndpoint.advertisedFeatures
        if (features != null && txtFeatures != null && features != txtFeatures) {
            ProtocolAudit.record(
                ProtocolAudit.Code.FEATURES_TXT_VS_INFO,
                detail = "/info=0x${features.toString(16)} TXT=0x${txtFeatures.toString(16)}",
                evidence = "异或差异=0x${(features xor txtFeatures).toString(16)}",
            )
        }
        // deviceID：TXT 的 `deviceid` 与 /info 的 `deviceID` 应是同一台车机。不一致说明它
        // 自己的通告互相矛盾，后续 SETUP 里我们用哪个都会被另一方校验失败（SPEC §7 SETUP 403）。
        val infoDeviceId = root["deviceID"] as? String
        val txtDeviceId = currentEndpoint.deviceIdentifier
        if (infoDeviceId != null && txtDeviceId != null && !infoDeviceId.equals(txtDeviceId, ignoreCase = true)) {
            ProtocolAudit.record(
                ProtocolAudit.Code.DEVICE_ID_MISMATCH,
                detail = "/info deviceID=$infoDeviceId，TXT deviceid=$txtDeviceId",
            )
        }
        (root["displays"] as? List<*>)?.forEachIndexed { index, display ->
            log("AIRPLAY: /info displays[$index]=$display")
            if (display is Map<*, *>) {
                log(
                    "AIRPLAY: /info displays[$index] 键值=" +
                        display.entries.joinToString(" ") { (key, value) ->
                            "$key=${value.toString().take(80)}"
                        },
                )
            }
        }
        // 音频能力逐条打印（整行 /info 的日志会被截断，audioFormats 恰好落在截断处）：
        // 各车机为 type=100 声明的 audioType 档位与位图差异很大，协商依赖这些明细
        (root["audioFormats"] as? List<*>)?.forEachIndexed { index, entry ->
            val format = entry as? Map<*, *> ?: return@forEachIndexed
            val output = (format["audioOutputFormats"] as? Number)?.toLong() ?: 0L
            val input = (format["audioInputFormats"] as? Number)?.toLong() ?: 0L
            log(
                "AIRPLAY: audioFormat[$index] type=${format["type"]} audioType=${format["audioType"]} " +
                    "output=0x${output.toString(16)} input=0x${input.toString(16)}" +
                    "（PCM48k立体声 bit15=${if ((output and (1L shl 15)) != 0L) "✓" else "✗"}）",
            )
        }
        // 通话/提示音/语音识别档汇总成一行：媒体协商用不到它们，但「这台车能不能承载
        // 通话音频」只看这一行——排查通话适配（2026-10-29）时第一眼要看的就是它。
        // 车机常常根本不声明 telephony（那就没有通话通路可切，任何代码都补不出来）。
        val callTypes = listOf(AUDIO_TYPE_TELEPHONY, AUDIO_TYPE_ALERT, AUDIO_TYPE_SPEECH)
        val callChannels =
            (root["audioFormats"] as? List<*>)
                ?.mapNotNull { it as? Map<*, *> }
                ?.filter { ((it["audioType"] as? String)?.lowercase()) in callTypes }
                .orEmpty()
        if (callChannels.isEmpty()) {
            log("AIRPLAY: 车机未声明任何通话/提示音/语音识别档（telephony/alert/speechRecognition）")
        } else {
            callChannels.forEach { entry ->
                val output = (entry["audioOutputFormats"] as? Number)?.toLong() ?: 0L
                val input = (entry["audioInputFormats"] as? Number)?.toLong() ?: 0L
                log(
                    "AIRPLAY: 通话类档 type=${entry["type"]} audioType=${entry["audioType"]} " +
                        "output=0x${output.toString(16)} input=0x${input.toString(16)}" +
                        "（PCM48k出=${if ((output and AUDIO_FORMAT_PCM_48K_STEREO) != 0L) "✓" else "✗"}" +
                        " PCM48k入=${if ((input and AUDIO_FORMAT_PCM_48K_STEREO) != 0L) "✓" else "✗"}）",
                )
            }
        }
        (root["audioLatencies"] as? List<*>)?.forEachIndexed { index, entry ->
            val latency = entry as? Map<*, *> ?: return@forEachIndexed
            log(
                "AIRPLAY: audioLatency[$index] type=${latency["type"]} audioType=${latency["audioType"]} " +
                    "in=${latency["inputLatencyMicros"]} out=${latency["outputLatencyMicros"]}",
            )
        }
    }

    private fun hexToBytes(hex: String): ByteArray? {
        val cleaned = hex.trim()
        if (cleaned.length % 2 != 0) return null
        return try {
            ByteArray(cleaned.length / 2) { index ->
                cleaned.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        } catch (_: NumberFormatException) {
            null
        }
    }
}

/**
 * 配对失败重试退避（纯函数，回放测试钉死）：403 = 真车「信任已建立、车机未就绪」
 * 状态（真机 sysdiagnose：就绪窗约 18~20s，期间高频重试可能一直重置其状态机）；
 * 其余失败（端口未开等）保持快速轮询等邀请。
 */
internal fun pairingRetryBackoffMs(failureMessage: String): Long = if (failureMessage.contains("403")) 5_000L else 500L
