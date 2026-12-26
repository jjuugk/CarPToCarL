package io.github.shaonialife.carptocar.carplay.iap2

import io.github.shaonialife.carptocar.buick.B233Identity
import io.github.shaonialife.carptocar.carplay.ProtocolGeneration
import io.github.shaonialife.carptocar.carplay.transport.Iap2LinkChannel
import io.github.shaonialife.carptocar.protocol.ProtocolAudit
import io.github.shaonialife.carptocar.util.DeviceIdentity
import io.github.shaonialife.carptocar.util.SessionTrace
import java.io.IOException
import java.security.SecureRandom

/**
 * iAP2 发送端（iPhone 角色）控制会话：完整走通无线 CarPlay 的 bring-up 序列，
 * 最终从 0x5703 / 0x4301 解析出接收端热点与 AirPlay 端点 —— Phase 1 的 Go/No-Go 交付。
 *
 * 序列（对照 reference/xcertplay Iap2WirelessControlClient 的对端行为）：
 *   0x1D00 → 0x1D01 → 0x1D02（识别）
 *   0xAA00 → 0xAA01 → 0xAA02 → 0xAA03 → 0xAA05（MFi，跳过证书/签名校验）
 *   [配件发来 5 个订阅帧 + 0x6800 StartHID，回 0x6801]
 *   0x5702 → 0x5703（拿热点 SSID/密码/信道）
 *   0x4300 → 0x4301（拿 AirPlay 端口/公钥/无线参数）
 *   0x4E0D + 0x4E0E（通知无线可用与传输标识）
 */
class Iap2SenderSession(
    private val channel: Iap2LinkChannel,
    private val log: (String) -> Unit,
    /** 本机真实蓝牙 MAC（0x4300/0x4E0E 的传输标识与 _carplay-ctrl 广播的 id；真车会校验）。 */
    private val bluetoothMac: String = "02:00:00:00:00:00",
    /**
     * 收到 0x5703（热点凭据）时回调 —— 主控须立即：绑定车机 WiFi + 广播
     * `_carplay-ctrl._tcp`（带真实蓝牙 MAC）。真车（Audi MIB3）流程：
     * 车机在 WiFi 上发现该服务并 `GET /ctrl-int/1/connect` 邀请手机，
     * **邀请被接受后才发 0x4301**；若等到 0x4301 之后才广播则双方互等死锁。
     */
    private val onWifiCredentials: ((WifiConfiguration) -> Unit)? = null,
    /**
     * 0x4301 在 Phase 1 结束后才到达时的回调（车机打开 CarPlay 窗口的晚信号）。
     *
     * 保活泵此前把所有消息都当心跳只记长度：Audi MMI 0000 实测 0x4301 在
     * Phase 1 结束后 **2 分 35 秒**才到（车机侧窗口刚开），被日志吞掉后我们
     * 没有发起 AirPlay 连接，车机等 15 秒无人连入便拆掉整条 RFCOMM——
     * 用户看到的就是「连上之后自动断开」。收到就必须交给主控热更新端点/重试配对。
     */
    private val onEndpointUpdate: ((CarPlayEndpoint) -> Unit)? = null,
    /**
     * 仅用于 MFi 挑战长度的按车机持久化记忆（[MfiLengthMemory]）。null = 只用进程内
     * 内存表（单测/纯 JVM），不影响协议流程。
     */
    private val context: android.content.Context? = null,
    /**
     * 「正在播放」信息提供者（歌名/歌手/专辑）。保活阶段收到 0x5000（NowPlaying
     * 订阅）时调用：返回非 null 就回 0x5001。部分接收端（WinPlay/DiPlay 测试台）
     * 在蓝牙 bring-up 后即发 0x5000，歌名需在**这条蓝牙链路**上应答。
     */
    private val nowPlayingProvider: (() -> CarPlayNowPlaying?)? = null,
    /**
     * 0x00B0 OOB 蓝牙配对的已配对 BT link key 提供者。null = 按设备条件自动决定：
     * 只在预置 su 的 root 设备上尝试只读提取 Bluedroid LinkKey，无 root 不发伪造 key。
     * 单测可显式注入假 provider 验证完整 0x00B0→0x00B4 交换。
     */
    private val oobBtPairingKeyProvider: Iap2OobBtPairing.LinkKeyProvider? =
        Iap2OobBtPairing.defaultProvider(),
) {
    /** 从 0x5703 + 0x4301 解析出的接收端信息。 */
    data class CarPlayEndpoint(
        val ssid: String,
        val passphrase: String,
        val channel: Int,
        val securityType: Int,
        val airPlayPort: Int,
        val deviceIdentifier: String?,
        val publicKey: String?,
        val sourceVersion: String?,
        val ipAddresses: List<String>,
        /**
         * `_airplay._tcp` TXT 的 features 位图（高 32 位已并入）。
         *
         * 关键位：bit38 `HK_PAIRING_AND_ENCRYPT` = 支持 HomeKit 配对/加密。
         * null = 未知（只有 0x4301、没发现 mDNS）——按「需要配对」处理，保持旧行为。
         * catplay 用它区分三个时代的接收端：pre-HomeKit（CarPlay 210.81，无该位，
         * 只能 `et=NONE` 明文会话 + AES-CTR 屏幕流）/ 支持但可跳过（280 时代）/
         * 强制配对（现代）。2026-10-19 奥迪 4xxx（4851）连不上与这条分类直接相关。
         */
        val advertisedFeatures: Long? = null,
    )

    /**
     * iAP2 自报的设备名（0x4E09 DeviceInformationUpdate）。
     *
     * **固定 `iPhone`，不跟手机本地蓝牙名走**：真机 Frida 抓包（MIB3 隧道
     * `VirtualIap2Link` 的逐字节常量同样是 `iPhone`）与市售盒子一致，车机把它当
     * 「设备自报身份」，部分固件（Cinemo / myCadillac 这类）还会拿它决定 UI 归类。
     *
     * 蓝牙名是**另一件事**：车机配对列表里显示的是它，由
     * `DeviceIdentity.ensureUsableBluetoothName` 负责修占位串（「未知设备」）。
     * 2026-11-07 上午为了修「未知设备」把 0x4E09 改成发蓝牙名（BKQ-AN10），
     * 反而让自报身份偏离真机——这里拆开：身份归身份，展示归展示。
     */
    private val deviceName: String = IAP2_DEVICE_NAME

    private val parser = Iap2Csm.Parser()

    /** 刚解析、尚未分类的帧（到达顺序）。 */
    private val receivedFrames = ArrayDeque<Iap2Csm.Frame>()

    /**
     * [expectOrNull] 等待期间取到的「非预期」帧暂存区；[recvFrame] 优先从这里取。
     *
     * **必须与 [receivedFrames] 分开**：两者若混用，expectOrNull 把非目标帧塞回
     * 它自己下一轮优先读取的队列，就会同一帧反复取出—记录—塞回形成活锁
     * （2026-10-18 实测：车机 bring-up 期间发 0x5000 StartNowPlayingUpdates，
     * 日志以 ~1000 行/秒刷屏直到等待超时）。
     */
    private val pendingFrames = ArrayDeque<Iap2Csm.Frame>()

    /** 暂存区上限：车机订阅类消息可能在长等待期间持续到达，无上限会吃内存。 */
    private val maxPendingFrames = 256
    private var pendingOverflowLogged = false

    private val random = SecureRandom()

    /** 0x5703 解析结果（保活期间车机重发 0x5702 时需重新应答）。 */
    @Volatile
    private var wifi: WifiConfiguration? = null

    /** 0x4301 原始体是否已记录（每轮会话一次，避免周期补发刷屏）。 */
    private var startSessionRawLogged = false

    /** 0x1D01 得到的车机身份文本——[AvailabilityBodyMemory] 的键（空 = 还没识别）。 */
    private var receiverIdentity: String = ""

    /**
     * 从 0xAA01 证书识别出的首选 MFi 挑战长度（协议核 OID 规则，见 [MfiCertificateLength]）。
     *
     * null = 没识别到 / 还没收到证书 → 沿用原「记忆重排 + 逐档试探」。
     * 识别结果**只插到队首**，失败后仍按原顺序试探，不是硬指定。
     */
    private var mfiRecognizedLength: Int? = null

    /** 证书 X.509 Apple 扩展 OID 明确认证的挑战长度（不含参数总长兜底）；外部断链时不得记硬拒绝。 */
    private var mfiOidRecognizedLength: Int? = null

    /**
     * 本轮 0x4300 用的报文体形态。
     *
     * null = 不启用试错阶梯（没有 Context：单测/纯 JVM），一律用新版嵌套体，行为与
     * 改动前一致。真机有 Context 时由 [AvailabilityBodyMemory.nextVariant] 决定。
     */
    private var availabilityVariant: AvailabilityBodyMemory.Variant? = null

    /**
     * 首帧 `0x4300` 发出的时刻，以及那一刻「对端已确认到的我方序号」。
     *
     * 45 秒内这个水位一动不动 / 追不上最后一帧 = 车机已经不读这条链路
     * （见 [AvailabilityRetryBudget]），本轮不该再空等保活。
     */
    private var availabilityFirstSentAtNanos = 0L
    private var availabilityAckBaseline: Int? = null

    /**
     * 是否通用系（SAIC-GM / Cinemo 栈）——决定 0x4300 优先试「双标识体」。
     *
     * 依据 2026-11-07 别克 E2LB 现场：该族车机收到我们只带 group1 的 0x4300 后
     * 只回链路 ACK，`0x6800/0x5000/0x4c00/0x4301` 一条都不发起；同源工程 link_plus
     * 对这一代发的是 group0（有线标识）+ group1（无线标识）两段。
     */
    private var preferDualAvailability = false

    /**
     * 本轮车机是不是通用系 Cinemo 栈（[isCinemoStack] 的结果）。
     *
     * 与 [preferDualAvailability] 同源，但**语义分开存**：那个决定 `0x4300` 优先发哪种
     * 报文体，这个决定「等 `0x4301` 的宽限长度」与「拆链前要不要现场重认证」。
     * 合成一个字段会让以后调报文体阶梯时误伤链路预算（2026-11-14）。
     */
    private var cinemoStack = false

    /** 本轮车机是否判定为别克 B233（E5 平台），走专用建链。 */
    private var buickB233 = false

    /**
     * 本轮身份是否为别克 E5（model 含 b233）。
     *
     * 比 [buickB233] 窄：问候对齐（0x4E0D 照发 / 顺序 / 设备名 / zh-CN / 2s HID 等待 /
     * 握手期 0x5001 抑制）的成功实测均来自 B233；E2LB 走 [buickB233] 的报文体/MFi 规则，
     * 但不改动其问候顺序。
     */
    private var buickE5 = false

    /** 握手是否已完成（0x4301 已到）：未完成前抑制主动补推 0x5001。 */
    private var buickPhase1Done = false

    /** 握手期 0x5001 抑制日志每轮只打一条。 */
    private var buickPushSuppressedLogged = false

    /**
     * 车机在 0x1D01「可收清单」里是否声明了 0x4300。
     *
     * 声明了就**不允许**因为历史静默记忆而退到「不发」——见
     * [AvailabilityBodyMemory.nextVariant] 的 `acceptsAvailability`。
     */
    private var acceptsAvailability = false

    /** 最近一次晚到 0x4301 的端点指纹（车机周期重发相同内容时不重复打详情）。 */
    private var lastLateStartSessionSignature: Int? = null

    /**
     * 是否处于「已进入保活、正等车机下发 0x4301」的等待态。
     *
     * 为真时保活泵改用短超时轮询，并每隔 [NUDGE_INTERVAL_MILLIS] 重发一次
     * `0x4e0e`（传输标识）+ `0x4300`（CarPlay 可用性）「催问」车机。
     * 依据：凯迪拉克 CADILLAC_7731（Cinemo 栈）声明了 11 条消息——含 0x4301、
     * 0x6800、0x4c00、0x5000——却**一条都没主动发起**，只对我们的包回 ACK。
     * 这种「只应答不发起」的形态很像在等前置消息；而 0x4E0E 此前要等 8 秒窗口
     * 过期后才发，若车机正是等它，顺序就错了。
     */
    @Volatile
    private var awaitingStartSession = false

    /**
     * 首轮 0x4300 未换来 0x4301 时，是否已经试过「在同一链路重开一轮识别+认证」。
     *
     * iAP2 的无线流程里，手机首次连上某个配件、以及传输通道发生切换后，配件可以要求
     * 重新认证（`0x1D00` 重开 IDPS 会话）。真 iPhone 在收到这种要求时会重跑
     * 0x1D01 → 0x1D02 → 0xAA00 → 0xAA05，然后**重新宣告一次 0x4300**；只认第一轮的
     * 实现会在这里停住——车机等我们重认证，我们等它发 0x4301，双方互相空等到拆链。
     *
     * 只做一次：车机若对重认证后的 0x4300 仍无反应，问题就不在认证轮次上，再重来
     * 只会把 8 秒窗口和链路预算白白烧掉。
     */
    @Volatile
    private var reauthenticationTried = false

    /**
     * 重认证期间的「软发送」开关：置 true 时 [send] 改走 [sendAwaitingWithBudget]。
     *
     * 为什么整段都要软：重认证是在**试探车机还认不认这个会话**，任何一步沉默都只是
     * 「它不认」，不是「链路坏了」。旧实现里 0x1d00 走普通等确认，车机一次 ACK 都不给，
     * 重传到链路级上限就 `packet N not acknowledged` 把还活着的 RFCOMM 拆掉——
     * 2026-11-11 别克日志里 13:44:15 发出、13:44:31 自拆，16 秒一轮死循环。
     *
     * 用成员标志而不是逐个改调用点：[reauthenticateAndReannounce] 里的
     * [runMfiChallenge]、[sendDeviceStateGreetings] 也会发帧，它们的 [send] 同样危险。
     */
    @Volatile
    private var softSending = false

    /**
     * 本轮是否拿到过 `0x4301`（含保活期晚到）。
     *
     * 只给链路层做「车机端 CarPlay 是否已死」的判定用（[CarPlayUplinkHealth]）：
     * 会话结束时蓝牙客户端读它，连续若干轮为空就说明车机那半边没起来。
     */
    @Volatile
    var startSessionReceived: Boolean = false
        private set

    /** 已催问次数（用于限次与日志节流）。 */
    @Volatile
    private var nudgeCount = 0

    /** 上次催问时间戳（毫秒）。 */
    @Volatile
    private var lastNudgeAt = 0L

    /**
     * 上次催问（或发 0x4300）时的对端控制帧计数，用来判断车机是否还在处理我们的帧。
     *
     * 2026-10-26 别克 E2LB 日志：车机 ACK 到 0x4e0c 后彻底停摆（只在 RFCOMM 上每秒发
     * 6 字节封装心跳），而我们的催问会**再补一轮 ACK 待确认的问候**——看门狗 23 秒后
     * `packet 111 not acknowledged` 拆链，5 分钟保活被切成 42 秒一轮的死循环。
     * 也就是说：**催问本身就是拆链元凶**。计数没涨 = 车机不处理，就别再喂。
     */
    private var lastNudgePeerFrames = -1

    /** 静默期跳过催问的次数（日志节流）。 */
    private var silentNudgeSkips = 0

    /**
     * 车机声明的**单一事实源**是 [AccessoryDeclaration]：蓝牙与 WiFi 隧道两条链路
     * 都可能收到 `0x1D01`，而隧道侧的 MIB3 突发裁剪要靠蓝牙侧早到的那份清单。
     * 这里只留两个薄委托，保持既有调用点与「null = 清单未到」的三态语义。
     */
    private fun accessoryDeclaresSend(messageId: Int): Boolean? = AccessoryDeclaration.declaresSend(messageId)

    private fun accessoryDeclaresReceive(messageId: Int): Boolean? = AccessoryDeclaration.declaresReceive(messageId)

    /**
     * WiFi 凭据交换的代际判定（[ReceiverProfile.classify] 的结果，0x1D01 到达时算一次）。
     *
     * 分派**只认它**，不再用「可收清单里有没有 0x5702」直接判：奥迪 3315 的清单
     * 只列 5 项、不含 0x5702，但它完整支持 0x5702→0x5703，而且**要靠收到 0x5702
     * 才把 AirPlay 服务拉起来**——按清单硬拦会走进「7000 端口全程 ECONNREFUSED」
     * 的死局（上游 0.1.13 实测，2026-10-22 定谳）。只有 NEW（两清单合计 ≥10 项
     * 仍无 0x57xx，宝马 iD9 形态）才跳过旧协议。
     */
    private var wifiGen: ReceiverProfile.WifiGen = ReceiverProfile.WifiGen.UNKNOWN

    /**
     * 「车机没声明能收」的处理已收口到 [AccessoryDeclaration.noteSend]：
     * 绝大多数消息只记 WARN 照发（清单只能证明「有」不能证明「没有」），
     * 只有 `0xA100` / `0xFFF0` 两条有真机重启证据的 MIB3 专用消息按声明裁掉。
     * 判据与去重跨蓝牙/隧道两条链路共用，别在这里再写一份。
     */

    internal companion object {
        /**
         * 个人版（VIVO-CarPlay 0.1）：车机刚通电时 0x1D01 常报「参24 无线 CarPlay 组件=false」，
         * 等几十秒无线栈起来后再连就正常。vivo+宝马 ID8 实车（2026-12-17 07:52）连续三轮都撞上，
         * 旧逻辑当场拆链、靠蓝牙 16~60s 退避重连碰运气。现在同一链路里隔几秒重问一次 0x1D01，
         * 车机更新了组件声明就立刻接着走，不必等下一次重连。
         */
        const val WIRELESS_ID_RETRY_ATTEMPTS = 3

        /** 重问识别前的等待（给车机无线栈启动留时间）。 */
        const val WIRELESS_ID_RETRY_STEP_MS = 4_000L

        /** 重问 0x1D00 后等 0x1D01 应答的窗口。 */
        const val WIRELESS_ID_RETRY_REPLY_WAIT_MS = 3_000L

        /** OOB 蓝牙配对（0x00B0→0x00B1 / 0x00B2→0x00B3）单步应答窗口。 */
        const val OOB_BT_PAIRING_REPLY_TIMEOUT_MILLIS = 3_000L

        /**
         * 0x1D01 里「传输组件」所在的参数号（0x11/0x12/0x18）。
         *
         * 实测 Cinemo 栈一族（别克 E2LB、凯迪拉克 CT5，两组字节逐字节相同）：
         *  - 0x11 子参 0=2 → `CinemoBTComponent`（子参 3 还带一个 `4C:92` 标识）
         *  - 0x18 子参 0=3 → `CinemoWIFIComponent`
         *  - 0x12 子参 0=1 → `CinemoHIDRemote`
         *
         * 宝马 MGU-81 同一条消息里是 `BMW 42056` / `CinemoHIDComponent` / `BMW 42056 Wifi`
         * ——**混着 BMW 与 Cinemo 的组件名**，所以栈判定不能只看「有没有出现过 Cinemo」。
         */
        internal val COMPONENT_GROUPS = intArrayOf(0x11, 0x12, 0x18)

        /**
         * 是否按通用系 Cinemo 那套连接容错来对待（别克 E2LB / 凯迪拉克 7731 / 宝马 MGU-81 等）。
         *
         * 判据：身份里 manufacturer 含 `General Motors`，或 0x1D01 整段报文体出现 `Cinemo`
         * （`CinemoBTComponent` / `CinemoHIDRemote` / 宝马的 `CinemoHIDComponent`）。
         * 这个开关一开，同时拨动三件事：**0x4300 优先双标识体**（[preferDualAvailability]）、
         * **90 秒 ACK 宽限**（[AvailabilityRetryBudget]）、**拆链前不现场重认证**。
         *
         * **2026-11-17 回退到「含有一个」口径**：11-16 曾改成「全部组件名都含 Cinemo 且 ≥2」，
         * 本意是纠正「宝马 MGU-81 把 HID 中间件换成 Cinemo 组件、栈本身不是通用系」这个归类。
         * 归类对，但代价被低估了——[cinemoStack] 的全部读取点都是**连接容错**，没有任何 HID
         * 消费者（HID 画像走 `HidDescriptorSummary`）。改判据等于把 MGU-81 的三档容错一次性拿掉。
         * 同机同车的跨版本日志：21 时段（1.2.50，双标识）入网成功 5 次、RECORD 9 次；
         * 17 时段（1.2.53，单标识）入网成功 1 次却 RECORD 14 次（连上后被反复掐断）；
         * 1.2.60 日志 11 次 0x4300 全是单标识，8 轮里 6 轮卡在热点入网超时。
         * 结论：理论归类让位于实测连接——凡带 Cinemo 组件的都给足容错。
         */
        internal fun isCinemoStack(
            identificationBody: ByteArray,
            identityText: String,
        ): Boolean {
            if (identityText.contains("general motors")) return true
            return identificationBody.decodeToString().contains("cinemo", ignoreCase = true)
        }

        /**
         * 车机自报的传输组件**名字**（[COMPONENT_GROUPS] 指向的参数，取子参 1）。
         *
         * 逐组件名读取的诊断工具：日志里 `iap2 0x1d01 传输组件：…` 用它打印画像，
         * 单测 [CinemoStackDetectionTest] 用它校验解析位置。11-16 曾让它承担栈判定
         * （要求全部组件含 Cinemo），11-17 判定回退后它不再参与 [isCinemoStack]，
         * 但保留作为可观测性工具。
         */
        internal fun transportComponentNames(identificationBody: ByteArray): List<String> {
            val params = Iap2Csm.parseParams(identificationBody).associateBy { it.id }
            val names = ArrayList<String>(COMPONENT_GROUPS.size)
            for (groupId in COMPONENT_GROUPS) {
                val value = params[groupId]?.value ?: continue
                val sub = Iap2Csm.parseParams(value).associateBy { it.id }
                names += sub[1]?.value?.asStringOrEmpty() ?: "?"
            }
            return names
        }

        /**
         * 0x4E09 自报的设备名（iAP2 身份，**不是**蓝牙名）。
         *
         * 依据：MIB3 真机 Frida 抓包的逐字节常量、catplay/xcertplay 发送端、
         * 市售 CarPlay 盒子固件在这一层都是 `iPhone`。改这里等于改「我是谁」，
         * 只在有反例抓包时才能动（单测 [Iap2SenderSessionTest] 锁住）。
         */
        const val IAP2_DEVICE_NAME = "iPhone"

        /**
         * 从 0x4301 的无线组里解析 AP 信息（新协议车机的唯一凭据来源）。
         *
         * 子参数 ID 约定（catplay `CarPlayStartSessionWirelessAttributes` 逐字段印证，
         * WinPlay 与实车 0x4301 日志同款）：
         * `0=SSID, 1=密码, 2=信道, 3=IP(可多个), 4=安全类型`。
         *
         * 关键：信道(1..196)与安全类型(0..4)在 1..4 区间**重叠**，纯靠取值区间盲猜会
         * 把信道 1~4 误当安全类型、把真实安全类型漏掉——这正是某些 WPA2 车机死活连不上的根因。
         * 因此改用「ID 定位」，且只认两种真实存在的布局：
         *  - A（0x4301 规范）：`2=信道, 4=安全类型`；
         *  - B（0x5703 `AccessoryWiFiConfigurationInformation` 的字段顺序被复用到无线组）：
         *    `3=安全类型, 4=信道`。
         *
         * 旧版还有一条「整套 ID +1 → 3=信道/5=安全类型」的兜底，是把 0x5703 的 1 基编号
         * 误当成了 0x4301 的变体：0x4301 恒 0 基、0x5703 是**另一条消息**，不存在整体 +1。
         * 更糟的是 B 布局下 id3 是安全类型，那条兜底会把它读成信道。现改为按**字段形态**
         * 二选一（A 的 id2 是单字节信道 / B 的 id2 是密码字符串、id3 是单字节安全类型），
         * 不再按取值区间或「ID 小的是信道」猜（B 布局里恰恰相反）。
         */
        internal fun parseWirelessAp(group: List<Iap2Csm.Param>): WifiConfiguration? {
            val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
            val strings =
                group
                    .sortedBy { it.id }
                    .mapNotNull { param -> param.value.asStringOrEmpty() }
                    .filter { it.isNotEmpty() && !ipv4.matches(it) && !it.contains(':') }
            val ssid = strings.getOrNull(0)?.takeIf { it.length <= 32 } ?: return null
            val passphrase = strings.getOrNull(1) ?: ""

            val singles = group.filter { it.value.size == 1 }.associate { it.id to (it.value[0].toInt() and 0xFF) }

            // 先按「字段形态」判定用哪套布局，再取值——不能按「A 有没有读到」来判断，
            // 因为 B 布局且信道落在 1..4 时，A 会把 id4（信道）误读成合法的安全类型。
            //  - A：id2 是单字节信道，id3 是 IP（字符串/4 字节，不进 singles）；
            //  - B：id2 是密码字符串（不进 singles），id3 是单字节安全类型。
            val bSecurity = singles[3]?.takeIf { it in 0..4 }
            val bChannel = singles[4]?.takeIf { it in 1..196 }
            val useOtherMessageLayout = singles[2] == null && bSecurity != null && bChannel != null

            val channel: Int?
            val security: Int?
            if (useOtherMessageLayout) {
                // 布局 B（0x5703 式）：3=安全类型, 4=信道。
                security = bSecurity
                channel = bChannel
            } else {
                // 布局 A（0x4301 规范，所有实车主路径）：2=信道, 4=安全类型。
                channel = singles[2]?.takeIf { it in 1..196 }
                security = singles[4]?.takeIf { it in 0..4 }
            }

            return WifiConfiguration(
                ssid = ssid,
                passphrase = passphrase,
                channel = channel ?: 0,
                securityType = security ?: 0,
            )
        }

        /**
         * NUL 结尾的 CSM 字符串：去掉全部尾部 NUL 后返回，否则（空或非 NUL 结尾）返回 null。
         * 与外层类的同名扩展同义；放伴生对象内是因为 [parseWirelessAp] 移到伴生作用域后
         * 访问不到外层 private 扩展（伴生是独立嵌套类）。
         */
        private fun ByteArray.asStringOrEmpty(): String? {
            if (isEmpty() || last() != 0.toByte()) return null
            var end = size
            while (end > 0 && this[end - 1] == 0.toByte()) end--
            return copyOf(end).decodeToString()
        }

        /**
         * 等 0x4301 的短窗口（声明会发的测试台毫秒级应答；没声明的车机直接跳过）。
         * 只在「车机没给声明清单」时才会用满窗口——从 10s 收到 3s：真车整个
         * bring-up 只有几十秒预算，且实测应答都在毫秒级。
         */
        const val START_SESSION_WAIT_NANOS = 3_000_000_000L

        /**
         * 新协议车机（没有 0x5703，AP 信息只在 0x4301 里）的等待窗口。
         * 这类车机必须先把热点信息给手机，手机才可能入网——窗口太短等于直接判死；
         * BMW iD9 实测整个 bring-up 在 10 秒量级，给 8 秒。
         */
        const val START_SESSION_WAIT_NEW_PROTOCOL_NANOS = 8_000_000_000L

        /**
         * 「车机发送清单里没有 0x4301」时，是否仍然给一次等待窗口——**只发给有能力收的车机**。
         *
         * 判据换过一次，两次都有实车日志支撑，别再改回去：
         *
         * **1.2.48（已废弃）**：无条件给 8 秒窗口、没到还进保活。2026-11-15 宝马 MGU iD8.5
         * 的完整日志否掉了它：九轮 0x1D01 **全部** `0x4301=不发`，而「等 0x4301」用时逐轮都是
         * **0.0s**——只有第一轮会触发那个窗口，而第一轮车机参24（无线 CarPlay 组件）
         * 是 `false`、26 项清单里没有 0x57xx：它那一刻**自己声明没有无线 CarPlay 能力**，
         * 等 8 秒不会有回音。真正救回来的是 2.5 分钟后第二次连接——车机重新报了
         * `参24=已声明` + 清单带 0x5702/0x5703，87ms 回 0x5703 就通了。
         * 更糟的是「没到就进保活」会占住连接槽 5 分钟，反而挡住那次真正的重连。
         *
         * **1.2.49**：只在车机**自己声明有无线 CarPlay 组件（`0x1D01` 参24）**时才给窗口。
         * 有能力的车机，清单漏列 0x4301 是可能的（清单只能证明「有」，不能证明「没有」）；
         * 连参24 都没有的车机，等多久都不会发——那不是「清单漏了」，是它的无线栈没起来。
         * 窗口给满仍没到就**快速失败拆链**，让车机重新建链报一份完整清单（宝马车就是这么通的）。
         *
         * 注意：这条只影响「未声明 0x4301」且「没有 0x5703 凭据」这一条窄路。车机**声明会发**
         * 时走的是另一条分支（奥迪 MMI 9310 靠它等 2 分 35 秒的晚到），一行没动。
         */
        const val WAIT_UNDECLARED_IF_WIRELESS_DECLARED = true

        /**
         * 旧协议分支里「先单独等 0x5703」的短窗口：窗口内没回就**并行**把 0x4300 发出去。
         *
         * 真车对 0x5702 的应答都在毫秒级（奥迪/别克实测），1 秒没回基本就是「这台车机
         * 不认 0x5702」或「它在等别的」。继续死等只会把车机的启动预算耗光——
         * 2026-10-28 大众实测：0x5702 后 13 秒静默、17 秒时车机拆链，整轮 100% 失败。
         */
        const val LEGACY_WIFI_FIRST_WAIT_NANOS = 1_000_000_000L

        /** 0x4301 原始体日志上限（Audi 实测 261B，完整记录；异常大的只截前段）。 */
        const val START_SESSION_RAW_LOG_BYTES = 1_024

        // ---- 别克 E5（B233）专用 ----

        /** B233 的 MFi 挑战长度：精确 32 字节，长度不符车机直接断链。 */
        const val BUICK_MFI_CHALLENGE_BYTES = 32

        /** B233 的 MFi 应答窗口（实测应答在亚秒级，给 5 秒容错）。 */
        const val BUICK_MFI_WINDOW_MS = 5_000L

        /** 合法蓝牙 MAC 形态（B233 会用 group1 里的 MAC 与 RFCOMM 对端比对）。 */
        val LOCAL_MAC_PATTERN = Regex("(?i)^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")

        /** 占位 MAC：构造出来必然是假标识，宁可报错也不发。 */
        val PLACEHOLDER_MACS = listOf("02:00:00:00:00:00", "00:00:00:00:00:00")

        /** B233 等 0x4301 的总窗口（判负提前闸见 awaitBuickStartSession）。 */
        const val BUICK_START_SESSION_WAIT_NANOS = 30_000_000_000L

        /** B233 等 0x4301 时的轮询/重发间隔。 */
        const val BUICK_AVAILABILITY_POLL_MILLIS = 750L

        /** B233 问候后等 0x6800 StartHID 的窗口（成功实测时序组成部分）。 */
        const val BUICK_HID_WAIT_NANOS = 2_000_000_000L

        /** 连续多少次轮询对端控制帧零增长即判定会话层未消费，提前结束本轮。 */
        const val BUICK_SILENT_POLL_ABORT = 4

        /**
         * B233 收到 0x4300 后的早期判负窗口：实测成功全部在 1.5s 内回 0x4301，
         * 超过 6s 仍无 0x4301 基本不会成功，提前结束本轮从安静期重开。
         */
        const val BUICK_EARLY_DOOM_MILLIS = 6_000L

        /** 发 0x4300 前的固定 settle：让问候组在途帧先落地。 */
        const val BUICK_PRE_AVAILABILITY_SETTLE_MS = 300L

        /** 固定 settle 后的 ACK 排空上限（问候组走完 ACK 立即放行）。 */
        const val BUICK_ACK_DRAIN_EXTRA_MS = 700L

        /** ACK 排空检查粒度。 */
        const val BUICK_ACK_DRAIN_POLL_MS = 50L

        /** 发 0x4300 之后的硬静默：期间发其它控制帧会让车机放弃本轮握手。 */
        const val BUICK_POST_AVAILABILITY_SETTLE_MS = 1_500L

        /**
         * `0x4300` 走「等确认」时允许的重传次数（不含首发）。
         *
         * 只给新协议 + 车机声明可收 0x4300 的情况用。给 2 次而不是链路级 10 次：
         * 车机对它的 ACK 是毫秒级的（2026-11-10 BUICK_3138 日志 ack=198），RTO 4 秒，
         * 8 秒内还没确认就说明它根本不打算认这一帧——再补也补不进去，而这个窗口必须
         * 落在 8 秒的 0x4301 等待窗口之内，否则补包和等待互相打脸。
         */
        const val AVAILABILITY_RETRANSMIT_LIMIT = 2

        /**
         * 首档 `0x4300` 静默后，**同一链路内**最多再补试几档（2026-11-11 别克 E2LB）。
         *
         * 为什么不再等下一轮：0x4300 静默后本轮会停在「等 0x4301」的保活窗口里最多 5 分钟，
         * 而一轮连接里能验证的假设就被钉死成 1 档（实车常常只有一次点击机会）。
         * 给 2 次 = DUAL_GROUPS / MODERN_NESTED / LEGACY_FLAT 三档在一轮里全走一遍，
         * 每档只多花一个 8 秒的 0x4301 等待窗口。
         */
        const val AVAILABILITY_VARIANT_EXTRA_TRIES = 2

        /** 等待 0x4301 时保活泵的轮询间隔（也是催问的最小检查粒度）。 */
        const val NUDGE_TICK_MILLIS = 5_000L

        /**
         * 「重认证」每一步的等待上限（0x1D01 / 0xAA01 / 0x4301 各自的窗口）。
         *
         * 走这条路时第一轮 0x4300 已经空等了 8 秒，链路预算本来就紧（BUICK_3138 在
         * 最后一帧后约 14 秒被车机断开）。0x1D01 与 0xAA01 在正常链路上都是毫秒级
         * （日志：0x1d02 往返 5ms、0xaa01 在 100ms 内），3 秒已经非常宽裕。
         */
        const val REAUTH_STEP_TIMEOUT_MILLIS = 3_000L

        /**
         * 重认证期间每一帧的重传预算（RTO 4s × 1 = 4s，与上面的 3s 步窗口基本对齐）。
         *
         * 取小值是为了不给链路留长尾：车机 ACK 是毫秒级的，4 秒不认就是不打算认；
         * 预算再长也只会在函数已经收手之后继续发出重传噪音。
         */
        const val REAUTH_RETRANSMIT_LIMIT = 1

        /**
         * 重认证里 MFi 挑战段的整体预算（多档长度共用一个）。
         *
         * 单档窗口是 3~6 秒，给 10 秒够跑完「记忆命中的第一档 + 一档兜底」。
         * 再长就挤占后面等 0x4301 的时间——那才是这轮真正要拿到的结果。
         */
        const val REAUTH_CHALLENGE_BUDGET_MILLIS = 10_000L

        /** 催问间隔：太密会像洪水把车机打懵，太疏则复测一轮耗时长。 */
        const val NUDGE_INTERVAL_MILLIS = 15_000L

        /** 催问上限（20 × 15s = 5 分钟，与主控的空端点等待窗口一致）。 */
        const val NUDGE_MAX_TIMES = 20

        /**
         * 已知「静默过」的档位重试窗口。首次试探保留原窗口（可能是慢车机），
         * 但已经失败过一次的档位没必要再等满 6 秒——真 iPhone 应答在 100ms 级。
         */
        const val MFI_SILENT_RETRY_WINDOW_MS = 1_500L

        /** 挑战档位（长度, 首次试探窗口）：顺序与窗口由 DiPlay/Audi 双端实测决定。 */
        private val MFI_ATTEMPTS = listOf(32 to 3_000L, 20 to 6_000L, 16 to 3_000L)

        /**
         * BMW EntryEVO 干净单档：挑战帧的有限重传次数。
         *
         * 耗尽只丢这一帧、不拆链、不塞窗口（[sendAwaitingWithBudget] 的 dropWhenExhausted 语义）。
         * 诊断版用普通 [send]（无限重传到链路死）连发 6 个 challenge 包，车机窗口只有 5 帧，
         * 全部占满（实车日志「未确认帧已占满车机接收窗口」「积压 9 帧」），后续
         * 0xaa05/0x5702/0x4300 全堵在发送队列 —— 这才是「连 0x5702 都无应答」的真因。
         */
        const val MFI_CLEAN_RETRANSMIT_LIMIT = 1

        /** EntryEVO 干净单档：等 0xaa03/0xaa04 的窗口（真 iPhone 应答在 100ms 级）。 */
        const val MFI_CLEAN_RESPONSE_WINDOW_MS = 1_500L

        /** 真车系接收端特征（0x1D01 name/model/manufacturer 子串，小写比对）。 */
        private val LEGACY_RECEIVER_MARKERS = listOf("audi", "delphi", "mib", "harman", "porsche")

        /**
         * BMW EntryEVO（阿尔派代工，如 BMW 51953 / Entry Evo / ALPINE Electronics）身份特征。
         *
         * 2026-11-21 实车日志：该平台的 0xaa02 挑战 **16B 会直接断链**（32/20B 静默但链路存活）。
         * 断链后外层在死链路上发 0xaa05 → 整轮会话失败，车机卡在「正在建立连接」。
         * 因此冷启动时即从基线剔除 16B（不依赖持久化记忆，避免重装/清记忆后第一轮又踩坑）。
         * 两个标记按 AND 命中，避免误伤同样含 alpine 的其它车机。
         */
        private val MFI_BREAKS_ON_16B_MARKERS = listOf("entry evo", "alpine")
        private const val MFI_BREAKS_ON_16B_LENGTH = 16

        /**
         * 身份文本是否属于「16B 挑战会断链」的 BMW EntryEVO/ALPINE 平台。
         * 全部标记按 AND 命中（纯函数，便于单测）。传入的是 [identityText] 的小写结果。
         */
        internal fun breaksOn16BChallenge(identityLower: String): Boolean =
            MFI_BREAKS_ON_16B_MARKERS.all { identityLower.contains(it) }

        // ---- 诊断版：MFi 封装变体扫描（标准三档全失败后的兜底探测）----

        /** 单个诊断变体的收帧窗口（真 iPhone 应答在 100ms 级，1.2s 足够且不过度拖长会话）。 */
        const val DIAG_VARIANT_WINDOW_MS = 1_200L

        /**
         * 按变体把 challenge 字节封装成 `0xaa02` 报文体（纯函数，便于单测）。
         * 全部基于 20B 挑战（EntryEVO 的 16B 会断链，扫描阶段不碰）。
         */
        internal fun buildDiagChallenge(variant: DiagChallengeVariant, challenge: ByteArray): ByteArray =
            when (variant) {
                DiagChallengeVariant.PARAM0_STD -> Iap2Csm.param(0, challenge)
                DiagChallengeVariant.RAW -> challenge
                DiagChallengeVariant.PARAM1 -> Iap2Csm.param(1, challenge)
                DiagChallengeVariant.PARAM0_ZERO -> Iap2Csm.param(0, ByteArray(challenge.size))
                DiagChallengeVariant.PARAM0_8B -> Iap2Csm.param(0, challenge.copyOf(8))
            }

        /** 字节数组转十六进制摘要（诊断日志用；超长截断并标注实际长度）。 */
        internal fun hexOf(bytes: ByteArray, limit: Int = 64): String {
            val shown = if (bytes.size > limit) bytes.copyOf(limit) else bytes
            return shown.joinToString(" ") { "%02x".format(it) } +
                if (bytes.size > limit) " …(${bytes.size}B)" else ""
        }
    }

    /**
     * 诊断版要逐一试探的 `0xaa02` 挑战封装变体。
     *
     * 标准 `param(0, challenge)`（[MFI_ATTEMPTS] 三档）由主流程先试，全失败后才进扫描。
     * 这里覆盖「车机可能认的其它封装」：裸发、param id≠0、全零 nonce、更短挑战。
     * 定义在类级别（非 companion 内），便于单测以 Iap2SenderSession.DiagChallengeVariant 引用。
     */
    internal enum class DiagChallengeVariant(val label: String) {
        PARAM0_STD("param0/std"),
        RAW("raw"),
        PARAM1("param1"),
        PARAM0_ZERO("param0/zero-nonce"),
        PARAM0_8B("param0/8B"),
    }

    /** 从 0x1D01 提取接收端身份文本（name/model/manufacturer 小写拼接）——MFi 挑战长度选择用。 */
    private fun identityText(frame: Iap2Csm.Frame): String {
        val params = Iap2Csm.parseParams(frame.body).associateBy { it.id }
        return listOfNotNull(
            params[0]?.value?.asStringOrEmpty(),
            params[1]?.value?.asStringOrEmpty(),
            params[2]?.value?.asStringOrEmpty(),
        ).joinToString(" ").lowercase()
    }

    /**
     * 是否通用系 Cinemo 栈（别克 E2LB / 凯迪拉克 7731 等）。
     *
     * 两条判据任取其一：身份里 manufacturer 含 `General Motors`；或 0x1D01 的**全部**
     * 传输组件名都带 `Cinemo`（`CinemoBTComponent` / `CinemoWIFIComponent` /
     * `CinemoHIDRemote`）。雪佛兰/别克/凯迪拉克都是 SAIC-GM 出品，组件名一致，
     * 所以按栈判而不是按品牌名判。
     *
     * **必须是「全部」而不是「含有一个」**（2026-11-16 修正）：宝马 MGU-81 的传输组件是
     * `BMW 42056` / `BMW 42056 Wifi` / **`CinemoHIDComponent`**——BMW 只是把媒体/HID
     * 中间件换成了 Cinemo 的组件，栈本身不是通用系。按「含有一个」判会把 MGU-81 误认成
     * 通用系，于是它吃到通用系那套 0x4300 双标识报文体、90 秒宽限和不重认证策略
     * （见 [AvailabilityRetryBudget]），与实测行为（0x4300 正常 ACK、走标准无线 CarPlay）
     * 完全不符。
     */
    fun run(timeoutMillis: Long = 60_000L): CarPlayEndpoint =
        try {
            runInternal(timeoutMillis)
        } catch (error: Throwable) {
            // 建链未成功时清掉 B233 标志，避免后续未建链的 AirPlay/视图逻辑误用 B233 专属策略。
            B233Identity.sessionConfirmed = false
            throw error
        }

    private fun runInternal(timeoutMillis: Long): CarPlayEndpoint {
        B233Identity.sessionConfirmed = false
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        if (!channel.awaitReady(remainingMillis(deadline))) {
            throw IOException("iAP2 链路协商超时")
        }
        log("iap2 link ready peerMaxControl=${channel.peerMaxControlPayload()}")

        // ---- 识别 ----
        send(Iap2MessageIds.START_IDENTIFICATION)
        var identification = expect(Iap2MessageIds.IDENTIFICATION_INFORMATION, deadline)
        logIdentification(identification)
        // 个人版（VIVO-CarPlay 0.1）：车机刚通电时 0x1D01 的「参24 无线 CarPlay 组件」可能
        // 还是 false（无线栈没起来）；旧逻辑会一路走到后面直接拆链，靠蓝牙 16~60s 退避重连。
        // 这里在同一链路里原地等几秒重问一次识别（不拆链、不注销会话），拿到完整声明就继续。
        // 只在真机（有 Context）启用：单测/纯 JVM 的假车机不声明参24，不能在这里反复睡 4s。
        if (context != null && !AccessoryDeclaration.components().wirelessCarPlayDeclared) {
            var retry = 0
            while (retry < WIRELESS_ID_RETRY_ATTEMPTS &&
                remainingMillis(deadline) > WIRELESS_ID_RETRY_STEP_MS + WIRELESS_ID_RETRY_REPLY_WAIT_MS
            ) {
                retry++
                log(
                    "iap2 0x1d01 未声明无线 CarPlay 组件（参24=false）——车机无线栈可能还没起来；" +
                        "${WIRELESS_ID_RETRY_STEP_MS / 1000}s 后重问识别（第 $retry/$WIRELESS_ID_RETRY_ATTEMPTS 次），" +
                        "不拆链等它补声明",
                )
                try {
                    Thread.sleep(WIRELESS_ID_RETRY_STEP_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("重问 0x1d01 等待被中断")
                }
                if (!channel.isAlive) throw IOException("重问 0x1d01 前链路已断开")
                send(Iap2MessageIds.START_IDENTIFICATION)
                val refreshed =
                    expectOrNull(
                        Iap2MessageIds.IDENTIFICATION_INFORMATION,
                        System.nanoTime() + WIRELESS_ID_RETRY_REPLY_WAIT_MS * 1_000_000L,
                    )
                if (refreshed == null) {
                    log("iap2 重问识别第 $retry 次：车机未回 0x1d01")
                    continue
                }
                logIdentification(refreshed)
                identification = refreshed
                if (AccessoryDeclaration.components().wirelessCarPlayDeclared) {
                    log("iap2 重问识别第 $retry 次成功：车机已声明无线 CarPlay 组件（参24=true）——继续本轮握手")
                    break
                }
            }
        }
        send(Iap2MessageIds.IDENTIFICATION_ACCEPTED)
        log("iap2 tx=0x1d02 identification-accepted")

        // ---- OOB 蓝牙配对（0x00B0~0x00B4，仅车机声明支持时）----
        // 无线 CarPlay 二次连接时，车机可能切换蓝牙传输组件、需要 iPhone 下发已配对
        // BT link key。严格按 0x1D01 声明门控：未声明的车机一帧不多发，保证现有真车
        // 逐字节不变；声明了但本端读不到真实 key 时发 0x00B4 体面中止，绝不伪造。
        runOobBtPairingIfDeclared(identification.body, deadline)

        // ---- MFi（跳过校验：0xAA05 自报成功）----
        val identityText = identityText(identification)
        // 0x4300 报文体形态的按车机试错记忆（见 AvailabilityBodyMemory 文档：
        // 别克 E2LB 收到新版嵌套体后控制会话直接停摆）。无 Context（单测）时固定新版。
        receiverIdentity = identityText
        // 别克 B233 识别必须在 MFi 之前：MFi 只收 32B 单档，后续 0x5702/0x4300/静默窗口都依赖此判定。
        // 单测 mock 身份不含三重标记，不会误触。
        buickB233 = B233Identity.confirmsB233(identityText)
        buickE5 = buickB233 && identityText.lowercase().contains("b233")
        B233Identity.sessionConfirmed = buickB233
        buickPhase1Done = false
        buickPushSuppressedLogged = false
        AccessoryDeclaration.buickE5WirelessExempt = buickE5
        if (buickB233) {
            log(
                "iap2 识别为别克 B233（$identityText）——走专用建链：MFi 严格 32B、不发 0x5702、" +
                    "0x4300 用双 group、0x4300 前后静默窗口",
            )
        }
        // 通用系（General Motors / Cinemo 组件栈）：0x4300 优先试「双标识体」。
        cinemoStack = isCinemoStack(identification.body, identityText)
        preferDualAvailability = cinemoStack
        // 车机自己声明能收 0x4300 时，历史静默记忆不许把它堵死（见 nextVariant 注释）。
        acceptsAvailability = accessoryDeclaresReceive(Iap2MessageIds.CARPLAY_AVAILABILITY) == true
        // 只有真机（有 Context，可持久化）才启用阶梯；单测/纯 JVM 固定新版嵌套体，
        // 协议时序与改动前完全一致（也让用例之间不会通过进程内记忆互相污染）。
        availabilityVariant =
            if (buickB233) {
                // B233 不走试错阶梯：0x4300 固定双 group（sendBuickAvailability）。
                null
            } else if (context == null) {
                null
            } else {
                AvailabilityBodyMemory.nextVariant(
                    context,
                    identityText,
                    preferDualAvailability,
                    acceptsAvailability,
                )
            }
        availabilityVariant?.let {
            log(
                "iap2 0x4300 报文体形态：${it.label}" +
                    "（该车机历史静默档=${AvailabilityBodyMemory.silentDescription(context, identityText)}" +
                    if (preferDualAvailability) " · 通用系 Cinemo：双标识优先）" else "）",
            )
        }
        if (acceptsAvailability && AvailabilityBodyMemory.hasSilent(context, identityText)) {
            log(
                "iap2 车机可收清单声明能收 0x4300 —— 静默记忆不再阻断发送" +
                    "（它说能收；不发等于关掉唯一的热点交换入口，只会一直等 0x4301 等到拆链）",
            )
        }
        val legacyCar = LEGACY_RECEIVER_MARKERS.any { identityText.contains(it) }
        if (legacyCar) {
            log("iap2 识别为真车系（$identityText）——MFi 首选 20B（真 iPhone 实录长度；32B 对真车处置不稳定）")
        }
        // 车机在 0x1D01 的「会发」清单里声明 0xAA06（MFi 序列号）时，真 iPhone 会先要序列号
        // 再要完整证书——请求体带一个**空的 param0** 就是这个动作。
        // 依据：同源参考实现 link_plus `modernBootstrap` 分支（它对别克做过实车）；
        // 通用系 Cinemo（BUICK_8948/E2LB）恰好在发送清单里列了 0xAA06，而我们一直直接要证书，
        // 车机那条「发序列号」的分支从头到尾没被触发过（2026-11-07 12:45 日志）。
        val wantsAuthSerial =
            !buickB233 &&
                wifiGen == ReceiverProfile.WifiGen.NEW &&
                accessoryDeclaresSend(Iap2MessageIds.MFI_AUTH_SERIAL_NUMBER) == true
        if (wantsAuthSerial) {
            send(Iap2MessageIds.MFI_REQUEST_CERTIFICATE, Iap2Csm.param(0, ByteArray(0)))
            log("iap2 车机声明会发 0xaa06 认证序列号——先索取序列号，收到后再要完整证书")
        } else {
            send(Iap2MessageIds.MFI_REQUEST_CERTIFICATE)
        }
        val certificate = expect(Iap2MessageIds.MFI_CERTIFICATE, deadline)
        log("iap2 rx=0xaa01 certificate bytes=${certificate.body.size}（跳过校验）")
        // 协议核逆向回灌：先从证书扩展区的 Apple OID 识别首选长度（零试探）。
        // 识别不出就保持 null，runMfiChallenge 完全走原来的基线+记忆试探。
        val certDer =
            Iap2Csm.parseParams(certificate.body).firstOrNull { it.id == 0 && it.value.isNotEmpty() }?.value
                ?: certificate.body
        mfiOidRecognizedLength = MfiCertificateLength.recognize(certDer)
        mfiRecognizedLength = mfiOidRecognizedLength
        if (mfiRecognizedLength != null) {
            log("iap2 MFi 证书识别 → 首选 ${mfiRecognizedLength}B（协议核 OID 规则；失败自动回退试探）")
        } else if (MfiCertBytesOption.enabled) {
            // 证书里没有 Apple 私有 OID（新车型 / 非标准配件常见）：按参数总长粗判一个首猜，
            // 同样只插队首、猜错自动回退——避免首连盲试 3+6+3 秒。
            mfiRecognizedLength = MfiCertificateLength.fallbackByParamBytes(certDer.size)
            log(
                "iap2 MFi 证书无可识别 OID → 按参数总长 ${certDer.size + MfiCertificateLength.PARAM_HEADER_BYTES}B " +
                    "兜底首选 ${mfiRecognizedLength}B（>${MfiCertificateLength.CERTIFICATE_PARAM_THRESHOLD_BYTES}→20/否则 32；猜错自动回退）",
            )
        } else {
            log("iap2 MFi 证书未识别到长度——按原基线+记忆逐档试探")
        }
        // 挑战长度按接收端身份选择（2026-10-11 奥迪字节级实测修正）：
        //  - 真车系（Audi/Delphi MIB 等）：**20B 首试**。真 iPhone 实录（carplay-wifi-extractor
        //    client）与 catplay 发送端都用 20B；奥迪对 20B 秒答。32B 先行会导致车机
        //    ACK 挑战帧后**整段静默**（不回 ACK、不回应答，会话变僵尸）——本日多轮实测，
        //    32B→20B 的会话全部卡死，20B→（记忆命中）的会话全部秒通。
        //  - 测试台 DiPlay（Carlinkit AuthV3 EC 身份）：**只接受精确 32B**，长度不符直接断链。
        // 全部无应答也不中止——我们不校验签名（0xAA05 自报），由 0x5702 是否应答判定放行。
        runMfiChallenge(
            deadline,
            prefer20First = legacyCar,
            receiverKey = identityText,
            buickStrict = buickB233,
        )
        send(Iap2MessageIds.MFI_AUTHENTICATION_SUCCEEDED)
        log("iap2 tx=0xaa05 authentication-succeeded（自报）")

        // ---- 设备状态问候：**紧跟 0xAA05**（上游 PR #17 / BMW iD8.5 实测）----
        // 车机据这批消息判定「发送端已就绪」，晚发会被当成还没起来。旧实现把它们
        // 排在 awaitOptionalHid（最多 2s）之后，等于让车机多等 2 秒——凯迪拉克日志里
        // 0xaa05 在 33.248、问候在 35.249，中间空了 2 秒正是那段 HID 等待。
        sendDeviceStateGreetings()
        drainDeferredPostAuthFrames()

        // ---- 订阅与 HID：0x6800 纯事件驱动应答 ----
        // 晚到的 0x6800 在 expectOrNull 与 pumpIncomingForever 中均会就地应答 0x6801，
        // 不再在问候后按固定墙钟空等（避免拖慢 0x5702/0x4300 并与 Wi-Fi ctrl-int 产生竞态）。
        // 别克 E5（B233）例外：成功实测问候后固定有约 2s 的 StartHID 等待再发 0x4300，
        // 属于握手时序的一部分，仅 model=b233 恢复这段等待。
        if (buickE5) awaitOptionalHid(deadline)

        // ---- WiFi 配置交换（两代协议）----
        // 旧协议（0x5702 → 0x5703）：手机请求，车机回 AP 明文——Audi MIB3 走这条。
        // 新协议（0x4300 → 0x4301）：**AP 信息由 0x4301 自带**（Addendum 新版的
        // WirelessCarPlayParams），BMW iD9 走这条——它在 0x1D01 里既不声明能收 0x5702，
        // 也不声明会发 0x5703。旧流程对这类车机会在 0x5703 上死等 10 秒后拆链
        // （2026-10-19 BMW92438 实车日志：每轮都是「等待 0x5703 超时」）。
        // 因此按车机画像（[ReceiverProfile.wifiGen]）分派，**不是**按「清单里有没有
        // 0x5702」：清单只能证明「有」，不能证明「没有」（上游 0.1.28 奥迪 3315 定谳，
        // 别克 E2LB 日志同证）。只有 NEW 才跳过旧协议，LEGACY/UNKNOWN 一律发。
        val declaresReceiveWifi =
            accessoryDeclaresReceive(Iap2MessageIds.REQUEST_ACCESSORY_WIFI_CONFIGURATION)
        val declaresSendWifi = accessoryDeclaresSend(Iap2MessageIds.ACCESSORY_WIFI_CONFIGURATION)
        // 提前算：旧协议分支要用它决定「要不要并行发 0x4300」，后面等 0x4301 也要用。
        val declaresStartSession = accessoryDeclaresSend(Iap2MessageIds.CARPLAY_START_SESSION)
        // 0x4300 的发送记账：可能在本段提前并行发出（旧协议兜底），也可能在后面正常发出。
        // 静默判定要的「发出前对端**业务帧**计数」就在**真正发的那一刻**取，别提前取——
        // 0x5702 的 ACK 会让计数上涨，早取等于把判据稀释掉。用业务帧（len>0）而不是
        // 全部控制帧：车机对我们那串问候的迟到 ACK 会把「全部帧」计数推上去，
        // 于是「0x4300 把它打停」永远被判成「还在回帧」（2026-11-10 BUICK_3138 实证）。
        var dataFramesBeforeAvailability = 0
        var availabilitySent = false
        val legacyWifiExchange = !buickB233 && wifiGen != ReceiverProfile.WifiGen.NEW
        val wifiFromExchange: WifiConfiguration? =
            if (buickB233) {
                // B233 未声明可收 0x5702，AP 信息只从 0x4301 取。
                log("iap2 别克 B233 跳过 0x5702（车机未声明可收）——AP 信息只从 0x4301 取")
                null
            } else if (!legacyWifiExchange) {
                log(
                    "iap2 画像判 wifiGen=NEW（未声明 0x57xx、AP 信息由 0x4301 自带；收 0x5702=" +
                        "${declaresReceiveWifi ?: "未知"} 发 0x5703=${declaresSendWifi ?: "未知"}）" +
                        "——跳过旧协议",
                )
                null
            } else {
                send(Iap2MessageIds.REQUEST_ACCESSORY_WIFI_CONFIGURATION)
                // **并行兜底**：先给 0x5702 一个短窗口（真车应答都在毫秒级），窗口内没回
                // 就立刻把 0x4300 也发出去，两条请求并行等，谁先回用谁。
                // 不再把车机十几秒的启动预算全耗在「死等 0x5703」上——代际判错时
                // （画像 UNKNOWN/LEGACY，车机其实是新版协议）这一条就是唯一的救命绳：
                // 2026-10-28 大众实测 0x5702 后 13 秒静默、17 秒拆链，整轮 100% 失败。
                var wifiConfiguration =
                    expectOrNull(
                        Iap2MessageIds.ACCESSORY_WIFI_CONFIGURATION,
                        minOf(deadline, System.nanoTime() + LEGACY_WIFI_FIRST_WAIT_NANOS),
                    )
                if (wifiConfiguration == null) {
                    // 走到这里说明车机对 0x5702 一声不吭——不管画像是怎么判的，它都不走旧协议。
                    // 立刻把 0x4300 发出去，两条请求并行等（0x4301 若早到会在暂存区里被后续消费）。
                    // 对奥迪这类「1 秒内就回 0x5703」的车机，本分支永不会进；对收 0x4300 无反应
                    // 的车机，多发这一帧也只换来一条链路 ACK（原流程后面本来也要发它）。
                    log(
                        "iap2 并行兜底：0x5702 在 ${LEGACY_WIFI_FIRST_WAIT_NANOS / 1_000_000}ms 内无应答" +
                            "（车机不走旧协议）——不再死等 0x5703，同时发出 0x4300",
                    )
                    dataFramesBeforeAvailability = channel.peerDataFrameCount
                    lastNudgePeerFrames = channel.peerFrameCount
                    noteAvailabilitySendBegan()
                    sendAvailability()
                    availabilitySent = true
                    wifiConfiguration =
                        expectOrNull(Iap2MessageIds.ACCESSORY_WIFI_CONFIGURATION, deadline)
                }
                if (wifiConfiguration == null) {
                    log("iap2 0x5703 未在窗口内到达——改走 0x4300/0x4301（新版协议自带 AP 信息）")
                    // 审计：判据是「发了 0x5702、车机一个字节都没回」。新代车机会走到这里，
                    // 属于「画像 UNKNOWN/LEGACY 但实际是新代」——记下来，下一轮画像就能对上
                    // （SPEC §2.10 的两代协议 / §7「0x5703 一直不来」行）。
                    ProtocolAudit.record(
                        ProtocolAudit.Code.LEGACY_WIFI_SILENT,
                        detail = "0x5702 发出后无 0x5703（画像 wifiGen=${wifiGen.name}），已并行发 0x4300",
                        evidence = "等待窗口 ${LEGACY_WIFI_FIRST_WAIT_NANOS / 1_000_000}ms 无应答",
                    )
                    null
                } else {
                    val parsed = parseWifiConfiguration(wifiConfiguration)
                    log(
                        "iap2 rx=0x5703 ssid=${parsed.ssid} channel=${parsed.channel} " +
                            "security=${parsed.securityType} psk=${if (parsed.passphrase.isEmpty()) "(空)" else "***"}",
                    )
                    if (!legacyWifiExchange) {
                        // 画像判了 NEW（跳过旧协议）却仍然收到 0x5703 —— 判据被车机行为证伪。
                        // 不能只留在日志里：下一轮必须回退旧协议，否则每轮都白等 0x4301。
                        ProtocolAudit.record(
                            ProtocolAudit.Code.WIFI_GEN_MISMATCH,
                            detail = "画像判 wifiGen=NEW（等 0x4301），车机却回了 0x5703",
                            evidence = "ssid=${parsed.ssid} 信道=${parsed.channel}",
                        )
                    }
                    // 真车死锁解药（catplay CarPlayInviter 实证）：车机在 WiFi 网络上发现手机的
                    // _carplay-ctrl._tcp 后主动发 GET /ctrl-int/1/connect 邀请，**邀请成功才发 0x4301**。
                    // 因此这里必须立即通知主控绑 WiFi + 广播 ctrl（带真实蓝牙 MAC 作 TXT id）。
                    onWifiCredentials?.invoke(parsed)
                    parsed
                }
            }

        // ---- 设备状态问候（已在 0xAA05 之后立即发过，这里幂等空转）----
        // Audi MIB3 实测：缺这批消息时，车机对 0x4300 只回链路 ACK、不出 0x4301。
        sendDeviceStateGreetings()

        // ---- CarPlay 会话启动 ----
        // 两种对端形态：
        //  - 测试台 DiPlay/部分车厂：收 0x4300 后回 0x4301（含 AirPlay 端口/IP/公钥）
        //  - Audi MIB3：识别清单只声明发送 0x5703/0xea03，**不认 0x4300、不发 0x4301**；
        //    AirPlay 端点走 WiFi 上的 mDNS（_airplay._tcp）。因此 0x4301 只给短窗口，
        //    超时返回无端点的 CarPlayEndpoint，由主控 mDNS 合成。
        // 0x4300 同样发后不管：2026-10-11 12:52 轮实测车机曾对它停止 ACK
        // （事件通道 SYN 洪水把它打懵的时段），链路看门狗险些再次自杀。
        // 发之前记一次对端**业务帧**计数：别克 E2LB / BUICK_3138 实测它收到这一帧后就
        // **彻底不再发起任何业务帧**（只剩链路心跳），用这个计数把「对端还在不在处理
        // 我们的帧」量出来（见下方 noteAvailabilitySilence）。纯 ACK 不算——迟到 ACK 会
        // 让判据失效，那正是 2026-11-10 那一轮阶梯没前进的原因。
        if (!availabilitySent) {
            dataFramesBeforeAvailability = channel.peerDataFrameCount
            // 催问的静默基线另用全部控制帧：它衡量的是「RFCOMM 上还有没有东西回来」。
            lastNudgePeerFrames = channel.peerFrameCount
            if (buickB233) {
                // 发前 settle + 未 ACK 排空 + 挂起旧帧重传：避免 RTO 重传跨进 0x4300 后的静默窗口。
                sleepQuietly(BUICK_PRE_AVAILABILITY_SETTLE_MS)
                val drainDeadline = System.nanoTime() + BUICK_ACK_DRAIN_EXTRA_MS * 1_000_000L
                while (channel.hasUnacknowledged() && System.nanoTime() < drainDeadline) {
                    if (!channel.isAlive) throw IOException("别克 B233：发 0x4300 之前链路已断开")
                    sleepQuietly(BUICK_ACK_DRAIN_POLL_MS)
                }
                if (!channel.isAlive) throw IOException("别克 B233：发 0x4300 之前链路已断开")
                val suspended = channel.suspendRetransmission()
                if (suspended > 0) {
                    log("iap2 别克 B233：0x4300 静默窗口开启——挂起 $suspended 个未 ACK 旧帧的重传")
                }
            }
            noteAvailabilitySendBegan()
            sendAvailability()
            if (buickB233) {
                // 发后 1.5s 硬静默：不轮询、不重传、不就地应答。
                sleepQuietly(BUICK_POST_AVAILABILITY_SETTLE_MS)
                if (!channel.isAlive) {
                    throw IOException("别克 B233：0x4300 之后链路被车机断开（不接受该报文形态）")
                }
            }
        } else {
            log("iap2 0x4300 已在 0x5702 之后提前发出——此处不重发（0x4301 若早到已在暂存区）")
        }
        // 车机声明里没有 0x4301 时跳过等待（Audi 实测每轮白等 10s）：
        // 真 iPhone 对这类车机也不等——AirPlay 端点经 mDNS/网关合成。
        // 1.2.49：只有**车机自己声明了无线 CarPlay 组件（参24）**时才破例给窗口。
        // 有能力的车机清单漏列 0x4301 是可能的；参24 都没有的车机等多久都不会发
        // （2026-11-15 宝马 iD8.5 九轮实证：全部 `0x4301=不发`，等 0x4301 用时 0.0s）。
        val startSessionWindow =
            when {
                buickB233 -> BUICK_START_SESSION_WAIT_NANOS
                wifiFromExchange == null -> START_SESSION_WAIT_NEW_PROTOCOL_NANOS
                else -> START_SESSION_WAIT_NANOS
            }
        val undeclaredStartSession = declaresStartSession == false
        val wirelessCarPlayDeclared = AccessoryDeclaration.components().wirelessCarPlayDeclared
        val giveUndeclaredAChance =
            undeclaredStartSession &&
                WAIT_UNDECLARED_IF_WIRELESS_DECLARED &&
                wifiFromExchange == null &&
                wirelessCarPlayDeclared
        var startSession: Iap2Csm.Frame? = null
        if (buickB233) {
            // B233 专用等待：750ms 切片轮询，不用 expectOrNull（避免窗口内就地应答 0x6800）。
            startSession = awaitBuickStartSession(deadline, startSessionWindow, dataFramesBeforeAvailability)
            if (startSession == null) {
                noteAvailabilitySilence(dataFramesBeforeAvailability, startSessionWindow)
                throw IOException(
                    "别克 B233：发出 0x4300 后 ${startSessionWindow / 1_000_000}ms 内未收到 0x4301" +
                        "（对端 marker 增长=${channel.peerMarkerCount}、" +
                        "对端帧数=${channel.peerFrameCount - dataFramesBeforeAvailability}、" +
                        "链路存活=${channel.isAlive}）——车机不接受该报文形态或 CarPlay 组件未拉起",
                )
            }
            channel.resumeRetransmission()
            buickPhase1Done = true
            log("iap2 别克 B233：收到 0x4301——静默窗口结束，恢复 LINK 重传")
        } else if (undeclaredStartSession && !giveUndeclaredAChance) {
            log(
                "iap2 车机未声明会发 0x4301——跳过等待（参24 无线CarPlay组件=" +
                    (if (wirelessCarPlayDeclared) "已声明" else "未声明") +
                    "，0x5703 凭据=" + (if (wifiFromExchange == null) "无" else "有") +
                    "；AirPlay 端点走 mDNS/网关）",
            )
        } else {
            if (giveUndeclaredAChance) {
                log(
                    "iap2 车机未声明会发 0x4301，但它声明了无线 CarPlay 组件（参24）——" +
                        "给 ${startSessionWindow / 1_000_000_000}s 窗口（清单只能证明「有」，不能证明「没有」）",
                )
            }
            // 车机可能只发 0x4301 而完全不回答 0x5702：发送后先等一轮，
            // 若这段时间里 0x4301 先到了（新协议的正常顺序），直接采用。
            startSession =
                expectOrNull(
                    Iap2MessageIds.CARPLAY_START_SESSION,
                    minOf(deadline, System.nanoTime() + startSessionWindow),
                )
        }
        // 首轮 0x4300 没换来 0x4301 —— 按「首次联网需重新认证」的约定，在本链路重开一轮
        // 识别+认证，完成后重发一次 0x4300（只做一次，见 [reauthenticationTried]）。
        // 只对「新协议 + 车机声明会发 0x4301 + 没有 0x5703」这条路上生效：奥迪那类旧协议
        // 车机的 0x4300 本来就只是走个过场，给它重认证会白白打乱已经跑通的序列。
        //
        // **通用系（Cinemo）不走这条路**（2026-11-14）：下一轮重连本来就从 0x1D00 + MFi
        // 重新跑一遍，现场这次重认证等于提前预支下一轮的工作，最坏吃掉 19 秒；而 45 秒
        // 的总宽限从首帧 0x4300 起算、不因重发而重置，于是「等车机慢慢醒来」的余量被
        // 挤到只剩几秒。把识别+MFi 留给重连那一轮，本轮把时间全给换档与等待
        // （link_plus 对别克也不在拆链前重认证，只留一条 90 秒总预算）。
        val inlineReauthentication = !cinemoStack
        if (startSession == null &&
            declaresStartSession == true &&
            wifiFromExchange == null &&
            !reauthenticationTried &&
            inlineReauthentication &&
            channel.isAlive &&
            // 车机端 CarPlay 已经判死（连续多轮要不到 0x4301）：重认证只会在同一个死掉的
            // 组件上空转十几秒，省掉它，把节奏交给链路层的长间隔重连（CarPlayUplinkHealth）。
            !CarPlayUplinkHealth.isDead &&
            remainingMillis(deadline) > REAUTH_STEP_TIMEOUT_MILLIS * 2
        ) {
            // 静默判定的基线要取「重发那一刻」的业务帧数：这之前可能还有问候的迟到 ACK
            dataFramesBeforeAvailability = channel.peerDataFrameCount
            lastNudgePeerFrames = channel.peerFrameCount
            startSession = reauthenticateAndReannounce(deadline)
        } else if (startSession == null &&
            declaresStartSession == true &&
            wifiFromExchange == null &&
            !reauthenticationTried &&
            !inlineReauthentication
        ) {
            log(
                "iap2 通用系 Cinemo：首轮 0x4300 未换来 0x4301 —— 不在本链路重认证" +
                    "（下一轮重连本就从 0x1d00 + MFi 重跑），本轮时间全部留给换档与等待" +
                    "（宽限 ${AvailabilityRetryBudget.fastRetryNanos(cinemoStack) / 1_000_000_000}s）",
            )
        }
        // 「本轮拿到过 0x4301」是链路层判定「车机端 CarPlay 是否已死」的唯一正面证据。
        if (startSession != null) noteStartSessionReceived()
        // 静默判定只在这条路上有意义：新协议车机（没有 0x5703）+ 声明会发 0x4301 + 没等到。
        // 老协议车机（Audi 等）对 0x4300 的处置不影响后续流程，不做阶梯，避免回归。
        if (startSession == null && declaresStartSession == true && wifiFromExchange == null) {
            var next = noteAvailabilitySilence(dataFramesBeforeAvailability, startSessionWindow)
            // ---- 同一链路内把剩下的报文体档位试完（2026-11-11 别克 E2LB）----
            // 旧行为是「本轮只试一档，下一轮才换」。可 0x4300 静默后本轮会停在「等 0x4301」
            // 上最多 5 分钟（[SessionController] 的保活窗口），用户点一次连接永远只能验证
            // 1/3 的假设——三档结论要攒三轮才凑齐，而实车往往只有一次机会。
            // 这里在第一档静默后立刻补发下一档：每档只多花一个 0x4301 等待窗口。
            // 上限 2 次 = 最多把 DUAL_GROUPS / MODERN_NESTED / LEGACY_FLAT 三档走完一遍。
            var extraTries = 0
            while (startSession == null &&
                next != null &&
                next != availabilityVariant &&
                extraTries < AVAILABILITY_VARIANT_EXTRA_TRIES &&
                channel.isAlive &&
                remainingMillis(deadline) > startSessionWindow / 1_000_000 + 2_000
            ) {
                extraTries++
                availabilityVariant = next
                log(
                    "iap2 0x4300 换档补试 $extraTries/$AVAILABILITY_VARIANT_EXTRA_TRIES：改用「${next.label}」" +
                        "——同一链路内再发一次，不再等下一轮重连（本轮三档都要有结论）",
                )
                dataFramesBeforeAvailability = channel.peerDataFrameCount
                lastNudgePeerFrames = channel.peerFrameCount
                sendAvailability()
                startSession =
                    expectOrNull(
                        Iap2MessageIds.CARPLAY_START_SESSION,
                        minOf(deadline, System.nanoTime() + startSessionWindow),
                    )
                next = if (startSession == null) noteAvailabilitySilence(dataFramesBeforeAvailability, startSessionWindow) else null
            }
        }
        // ---- 车机连链路 ACK 都不给：到宽限点（标准 45s / 通用系 90s）主动重连换档 ----
        // 2026-11-11 21:12 BUICK_3767：首档 0x4300（seq=46）之后车机不再读任何帧，
        // 后面两档全被丢弃（对端 ack 一直停在 43），而旧行为是返回空端点进 5 分钟保活——
        // 一档一小轮、四档二十分钟，实车往往只有一次点击机会。
        //
        // 判据只用**链路 ACK 水位**：没追上我们最后发出的那一帧，就说明这一帧根本没被读走，
        // 0x4301 不可能凭空冒出来。奥迪/凯迪拉克那种「ACK 毫秒级、0x4301 晚到 2 分 35 秒」的
        // 车机水位一直是追上的，因此不会被这条误伤——这也正是不拿「零业务帧」当判据的原因。
        // 秒数按车机栈取值，见 [AvailabilityRetryBudget]。
        if (startSession == null &&
            declaresStartSession == true &&
            wifiFromExchange == null &&
            availabilityFirstSentAtNanos != 0L
        ) {
            val fastRetryNanos = AvailabilityRetryBudget.fastRetryNanos(cinemoStack)
            val fastDeadline = availabilityFirstSentAtNanos + fastRetryNanos
            if (peerAckIndicatesStall() &&
                channel.isAlive &&
                System.nanoTime() < fastDeadline
            ) {
                // 还没到宽限点：把剩下的时间继续用来等 0x4301（车机也可能只是慢），到点再判。
                startSession =
                    expectOrNull(
                        Iap2MessageIds.CARPLAY_START_SESSION,
                        minOf(deadline, fastDeadline),
                    )
            }
            if (startSession == null && peerAckIndicatesStall()) {
                val waitedSeconds = (System.nanoTime() - availabilityFirstSentAtNanos) / 1_000_000_000
                val acked = channel.peerAcknowledgedSequence()
                // 「整轮零 ACK」与「先 ACK 后停读」是两种不同故障，日志必须分得开
                val zeroAckNote =
                    if (acked == null) "，整轮连一次 ACK 都没给过" else ""
                val beforeNote =
                    if (availabilityAckBaseline == null && acked != null) {
                        "（0x4300 之前它一次 ACK 都没给过，之后才开始 ACK——只读走了前几帧）"
                    } else {
                        ""
                    }
                val cinemoNote = if (cinemoStack) "，通用系 Cinemo" else ""
                log(
                    "iap2 ⚠ 0x4300 发出 ${waitedSeconds}s 后车机的链路 ACK 仍未追上我们最后一帧" +
                        "（对端 ack=${acked ?: "无"}，我方最后 seq=${channel.lastSentSequence()}" +
                        "$zeroAckNote$beforeNote）——它已经不读这条链路了，0x4301 不会来；" +
                        "主动拆链重连（本轮宽限 ${fastRetryNanos / 1_000_000_000}s$cinemoNote；" +
                        "下一轮带着下一档报文体重试，不再空等 5 分钟保活）",
                )
                throw IOException(
                    "0x4300 未被车机读走：${waitedSeconds}s 内链路 ACK 没有追上最后一帧" +
                        "（对端 ack=${acked ?: "无"}）——控制会话已停摆，重连换档",
                )
            }
        }
        if (startSession != null) {
            availabilityVariant?.let { AvailabilityBodyMemory.recordSuccess(context, receiverIdentity, it) }
        }
        val endpoint =
            if (startSession != null) {
                parseStartSession(startSession, wifiFromExchange)
            } else {
                // 不能断言「该车机不发」：Audi MMI 0000 声明会发、也确实发，只是晚到
                // 2 分 35 秒（2026-10-18 日志）。措辞必须保留「稍后可能补发」的预期，
                // 否则排查时会被这句话误导成「这条路对本车不通」。
                // 措辞必须与事实对齐，四种情况分开写——旧版在「压根没等」时也说
                // 「在 8s 窗口内未到」，和「卡在等车机连接信息 0.0s」是同一种误导
                // （2026-11-15 宝马日志里就是这么读错的）。
                log(
                    when {
                        wifiFromExchange != null ->
                            "iap2 0x4301 未到（0x5703 凭据已在手，本就不依赖它）——继续用 0x5703 的 AP 信息"
                        declaresStartSession == true ->
                            "iap2 0x4301 在 ${startSessionWindow / 1_000_000_000}s 窗口内未到" +
                                "（车机声明会发——可能稍后补发，保活期间收到会重新触发配对）——" +
                                "先用 mDNS/网关"
                        giveUndeclaredAChance ->
                            "iap2 0x4301 在 ${startSessionWindow / 1_000_000_000}s 窗口内未到" +
                                "（车机未声明会发，但声明了无线 CarPlay 组件参24，已给满窗口）" +
                                "——直接失败让车机重新建链报完整清单"
                        else ->
                            "iap2 0x4301 未等就判失败（车机未声明会发，且参24 无线 CarPlay 组件未声明）" +
                                "——它这一刻没有无线能力，省掉空等，让车机重新建链"
                    },
                )
                if (wifiFromExchange == null) {
                    // 无 0x5703。分两种情况，前一种不拆链：
                    if (declaresStartSession == true) {
                        // 新协议车机（GM/Cinemo、BMW iD9 同族：无 0x5702/0x5703，AP 信息只在
                        // 0x4301 里）声明会发 0x4301，但窗口内未到。凯迪拉克 CT5 实测
                        // （2026-10-21 日志，对应上游 PR #19）：8s 窗口全空，旧逻辑拆链重连，
                        // 6 轮循环车机始终静默、车机屏「无法连接到 CarPlay 请重试」；
                        // 而真 iPhone 忘掉热点后仍能无线连上——说明车机会经蓝牙把凭据推下来，
                        // 只是晚发或等前置条件（奥迪 MMI 9310 先例：Phase 1 结束后 2 分 35 秒才发）。
                        // **不拆链**：返回空端点让主控进入等待态，晚到的 0x4301 由保活泵经
                        // handleLateStartSession → onEndpointUpdate 重新触发配对。
                        log(
                            "iap2 0x4301 窗口内未到但车机声明会发——不拆链，返回空端点进入保活；" +
                                "晚到 0x4301 将重新触发配对（Audi MMI 9310 先例：2 分 35 秒）",
                        )
                        // 进入「催问」模式：保活泵会周期性重发 0x4e0e + 0x4300。
                        // 依据 2026-10-26 凯迪拉克日志——车机声明了 11 条消息（含 0x4301/0x6800/
                        // 0x4c00/0x5000）却**一条都没主动发起**，只回 ACK，像是卡在等某个前置消息。
                        // 0x4E0E（传输标识）此前要等 8s 窗口过期后才发，若车机正是等它，顺序就错了。
                        awaitingStartSession = true
                        CarPlayEndpoint(
                            ssid = "",
                            passphrase = "",
                            channel = 0,
                            securityType = 0,
                            airPlayPort = 0,
                            deviceIdentifier = null,
                            publicKey = null,
                            sourceVersion = null,
                            ipAddresses = emptyList(),
                        )
                    } else {
                        // 未声明会发 0x4301，也没有 0x5703 凭据——两条 AP 来源同时缺席。
                        //
                        // 1.2.48 曾在这里「不拆链、返回空端点进保活，等它自己发」
                        // （[WAIT_UNDECLARED_IF_WIRELESS_DECLARED] 的历史）。被 2026-11-15
                        // 宝马 iD8.5 的完整日志否掉：那台车九轮全是 `0x4301=不发`、
                        // 「等 0x4301」用时逐轮 0.0s；真正通的是 2.5 分钟后车机重新报了
                        // 一份完整清单那一轮（参24 由 false 变「已声明」、清单多了 0x5702/0x5703）。
                        // 保活 5 分钟只会占住连接槽、挡住那次重连，所以这里**快速失败**。
                        if (wirelessCarPlayDeclared) {
                            throw IOException(
                                "未拿到车机热点凭据：车机声明了无线 CarPlay 组件（参24），" +
                                    "但 ${startSessionWindow / 1_000_000_000}s 内既没回 0x4301、也没有 0x5703" +
                                    "——请确认车机已把本机设为 CarPlay 设备" +
                                    "（iDrive：移动设备 → 本机 → Apple CarPlay），然后重连",
                            )
                        }
                        throw IOException(
                            "车机无线 CarPlay 未就绪：0x1D01 未声明无线 CarPlay 组件（参24），" +
                                "清单里也没有 0x5702/0x5703、没声明会发 0x4301" +
                                "——这一刻它自己就没有这个能力，等多久都不会有回音。" +
                                "请等 30 秒左右让车机的无线栈起来，再重新选一次本机" +
                                "（2026-11-15 宝马 iD8.5 实测：第 2 次连接时清单才完整，87ms 回 0x5703 即通）",
                        )
                    }
                } else {
                    CarPlayEndpoint(
                        ssid = wifiFromExchange.ssid,
                        passphrase = wifiFromExchange.passphrase,
                        channel = wifiFromExchange.channel,
                        securityType = wifiFromExchange.securityType,
                        airPlayPort = 0,
                        deviceIdentifier = null,
                        publicKey = null,
                        sourceVersion = null,
                        ipAddresses = emptyList(),
                    )
                }
            }
        if (startSession != null) {
            logStartSessionRaw(startSession)
            log(
                "iap2 rx=0x4301 airPlayPort=${endpoint.airPlayPort} " +
                    "device=${endpoint.deviceIdentifier} publicKey=${endpoint.publicKey?.take(16)}… " +
                    "srcvers=${endpoint.sourceVersion} ips=${endpoint.ipAddresses}",
            )
        }

        // 真机顺序：0x4301 之后回 0x4E0E（传输标识确认）。
        // Audi 实测：车机对该消息**接受但从不 ACK**（其余包毫秒级 ACK）——必须发后不管，
        // 否则重传看门狗在 +20s 把整条蓝牙链路杀掉（会话与触摸载体随之丢失）。
        // 越权取证在 [send]/[sendFireAndForget] 出口统一做；新协议车机没声明可收时，
        // 这条会在出口被严格模式裁掉（GM/Cinemo 9 项清单里就没有它）。
        sendFireAndForget(
            Iap2MessageIds.DEVICE_TRANSPORT_IDENTIFIER,
            Iap2Csm.string(0, bluetoothMac),
        )
        log("iap2 0x4300/0x4e0e —— Phase 1 完成：拿到热点凭据与（可能的）AirPlay 端点")

        // 后续（Phase 2）：加入热点 → mDNS 解析 _airplay._tcp → AirPlay 主会话。
        // 0x5703 缺席时 AP 信息来自 0x4301（已并入 endpoint）——保活期车机重发
        // 0x5703/0x4301 都要用它解析，不能留空。
        // 空端点（声明会发 0x4301 但窗口内未到）必须保持 wifi=null：否则保活期
        // parseStartSession 的 `ap = wifi ?: fromSession` 会用空凭据覆盖晚到 0x4301
        // 自带的 AP 信息，把唯一的凭据来源丢掉。
        if (endpoint.ssid.isNotEmpty()) {
            this.wifi =
                wifiFromExchange ?: WifiConfiguration(
                    ssid = endpoint.ssid,
                    passphrase = endpoint.passphrase,
                    channel = endpoint.channel,
                    securityType = endpoint.securityType,
                )
        }
        return endpoint
    }

    /**
     * 0x00B0~0x00B4 带外蓝牙配对：无线 CarPlay 二次连接时交换已配对的 BT link key。
     *
     * 只按车机 `0x1D01` 声明触发（[Iap2OobBtPairing.shouldOffer]），未声明的车机
     * 直接返回、一帧不多发。协议时序与 iOS 27.2.1 `accessoryd`
     * 的 `_iap2_oobBtPairing_*Handler` 一致：
     *  0x00B0 → 0x00B1（组件ID + deviceClass）→ 0x00B2（16B linkKey + 6B 手机MAC）
     *  → 0x00B3（resultCode）→ 0x00B4 收尾。
     *
     * 任何一步失败（超时、报文体无效、无 root 读不到 Bluedroid LinkKey）都只记录并
     * 发 0x00B4 结束，**不抛异常、不拆链路、不阻断识别/MFi/WiFi/CarPlay 主流程**。
     * 尤其不伪造 16B link key：那会把错误密钥写进车机配对表，破坏系统级蓝牙回连。
     */
    private fun runOobBtPairingIfDeclared(
        identificationBody: ByteArray,
        deadline: Long,
    ) {
        val snap = AccessoryDeclaration.snapshot()
        if (!Iap2OobBtPairing.shouldOffer(snap.receiveIds, snap.sendIds)) return
        log("iap2 0x00b0 车机声明支持 OOBBTPairing——启动二次连接 BT link key 交换")
        send(Iap2MessageIds.START_OOB_BT_PAIRING)

        val infoDeadline =
            minOf(deadline, System.nanoTime() + OOB_BT_PAIRING_REPLY_TIMEOUT_MILLIS * 1_000_000L)
        val infoFrame = expectOrNull(Iap2MessageIds.OOB_BT_PAIRING_ACCESSORY_INFORMATION, infoDeadline)
        if (infoFrame == null) {
            log(
                "iap2 0x00b0 OOB 配对：车机未在 ${OOB_BT_PAIRING_REPLY_TIMEOUT_MILLIS}ms 内回 0x00b1" +
                    "——发 0x00b4 收尾，继续主流程",
            )
            send(Iap2MessageIds.STOP_OOB_BT_PAIRING)
            return
        }
        val info = Iap2OobBtPairing.parseAccessoryInformation(infoFrame.body)
        if (info == null) {
            log(
                "iap2 rx=0x00b1 报文体无效（bytes=${infoFrame.body.size} body=${hexOf(infoFrame.body)}）" +
                    "——发 0x00b4 收尾",
            )
            send(Iap2MessageIds.STOP_OOB_BT_PAIRING)
            return
        }
        val accessoryMac = Iap2OobBtPairing.parseAccessoryBtAddress(identificationBody, info.bluetoothTransportComponentId)
        log(
            "iap2 rx=0x00b1 OOB accessory-info componentId=${info.bluetoothTransportComponentId}" +
                " deviceClass=0x%06x".format(info.deviceClass) +
                " accessoryMac=${accessoryMac ?: "未声明"}",
        )

        val linkKey = oobBtPairingKeyProvider?.linkKeyFor(accessoryMac)
        val localMac = Iap2OobBtPairing.parseMacBytes(bluetoothMac)
        val keyBody =
            if (linkKey != null && localMac != null) {
                Iap2OobBtPairing.encodeLinkKeyInformation(linkKey, localMac)
            } else {
                null
            }
        if (keyBody == null) {
            log(
                "iap2 0x00b2 OOB 配对：本端无法取得车机 $accessoryMac 的已配对 BT link key" +
                    "（无 root 权限或未配对；本机 MAC=$bluetoothMac）——发 0x00b4 中止，" +
                    "绝不发伪造 key 破坏车机配对表",
            )
            send(Iap2MessageIds.STOP_OOB_BT_PAIRING)
            return
        }
        send(Iap2MessageIds.OOB_BT_PAIRING_LINK_KEY_INFORMATION, keyBody)

        val completionDeadline =
            minOf(deadline, System.nanoTime() + OOB_BT_PAIRING_REPLY_TIMEOUT_MILLIS * 1_000_000L)
        val completionFrame =
            expectOrNull(Iap2MessageIds.OOB_BT_PAIRING_COMPLETION_INFORMATION, completionDeadline)
        val resultCode = completionFrame?.let { Iap2OobBtPairing.parseCompletionInformation(it.body) }
        if (resultCode == null) {
            log("iap2 0x00b3 OOB 配对：车机未回报完成状态（或报文体无效）——发 0x00b4 收尾，不阻断主流程")
        } else {
            log(
                "iap2 rx=0x00b3 OOB 配对结果=$resultCode" +
                    "（${Iap2OobBtPairing.describeResult(resultCode)}）",
            )
        }
        send(Iap2MessageIds.STOP_OOB_BT_PAIRING)
        log("iap2 tx=0x00b4 OOB 蓝牙配对流程结束")
    }

    /**
     * 车机在**蓝牙链路**上发起的 `Start…Updates` 订阅，就地回一条对应状态。
     *
     * 此前这四条应答只存在于 WiFi 隧道的 MIB3 形态，蓝牙 bring-up 阶段收到同样订阅
     * 只会被丢进「非预期帧暂存区」不回状态；按 SPEC §2.8 发起方约 10 秒后会关掉
     * 控制通道。`0x4158` 的空态字节与隧道侧共用 [Iap2SubscriptionReplies]，
     * 避免一侧改了参数布局另一侧还在回旧帧。
     *
     * `0x5200` 特判：车机可收清单里**明确没有** 0x52xx 时不回 `0x5201`，
     * 避免给不接受导航数据的车机塞越权消息；清单未到（null）则照回空态。
     * 有 CarLife 诱导数据时回真载荷，没有时仍回空体保住控制通道。
     *
     * @return true = 本帧已作为订阅处理，调用方不必再暂存/记 keep-alive
     */
    private fun answerSubscription(frame: Iap2Csm.Frame): Boolean {
        if (frame.messageId == Iap2MessageIds.START_POWER_UPDATES) {
            val battery = Iap2SubscriptionReplies.readBatterySnapshot(context)
            val body = Iap2SubscriptionReplies.powerUpdateBody(battery)
            send(Iap2SubscriptionReplies.POWER_UPDATE, body)
            log("iap2 订阅应答 0xae00 → 0xae01（${body.size}B 电源状态 level=${battery.chargeLevel}% charging=${battery.chargingState}）")
            return true
        }
        if (frame.messageId == Iap2SubscriptionReplies.STOP_POWER_UPDATES) {
            log("iap2 0xae02 车机停止电源状态订阅")
            return true
        }
        val replyId = Iap2SubscriptionReplies.replyIdFor(frame.messageId) ?: return false
        if (replyId == Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE &&
            AccessoryDeclaration.acceptsRouteGuidance() == false
        ) {
            log("iap2 0x5200 订阅但车机可收清单未声明导航引导——不回 0x5201（按声明裁剪）")
            return true
        }
        if (replyId == Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE) {
            val body = Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.BT, frame.body)
            if (body.isEmpty()) {
                log("iap2 0x5200 导航订阅已登记（尚无导航诱导，待导航开始再发 0x5202/0x5201）")
            } else {
                send(replyId, body)
                log("iap2 订阅应答 0x5200 → 0x5201（${body.size}B，导航引导已就绪）")
                pushRouteGuidance()
            }
            return true
        }
        val body = Iap2SubscriptionReplies.idleBodyFor(replyId, requestBody = frame.body) ?: return false
        send(replyId, body)
        val detail =
            if (replyId == Iap2SubscriptionReplies.CALL_STATE_UPDATE) {
                "空态；蓝牙链路无通话状态源，隧道侧订阅会给真实值"
            } else {
                "空态"
            }
        log(
            "iap2 订阅应答 0x${frame.messageId.toString(16).padStart(4, '0')} → " +
                "0x${replyId.toString(16).padStart(4, '0')}（$detail）",
        )
        return true
    }

    /**
     * Phase 2 过渡：bring-up 完成后保持链路打开，持续记录配件发来的控制消息
     * （如 0x4E0E 后重发的 0x5703、位置请求 0xFFFA 等），直到链路断开。
     * 真实无线 CarPlay 中这条控制通道与 AirPlay 会话并存于整个连接生命周期。
     */
    fun pumpIncomingForever() {
        log(
            "SESSION 保活中（链路保持打开，持续记录配件消息）" +
                if (awaitingStartSession) "——车机尚未下发 0x4301，将每 ${NUDGE_INTERVAL_MILLIS / 1000}s 催问一次" else "",
        )
        // 同一消息 ID 连续到达时限流：车机进入媒体播放后会周期性发 NowPlaying 更新，
        // 逐条打日志会把文件日志撑爆（文件超 2MB 直接删，等于丢掉真正有用的上下文）。
        var lastLoggedId = -1
        var repeatCount = 0
        var lateOobStops = 0
        while (true) {
            // 等待态用短超时：`recvFrame` 阻塞期间没法催问，只能靠「空转一次就检查一次」。
            val frame = recvFrame(if (awaitingStartSession) NUDGE_TICK_MILLIS else 30_000L)
            if (frame == null) {
                if (!channel.isAlive) break
                if (awaitingStartSession) nudgeIfDue()
                continue
            }
            // 生命周期消息必须先于日志限流处理：0x4301 可能作为「车机刚打开 CarPlay
            // 窗口」的晚信号在 Phase 1 之后才到。若跟着限流逻辑走，它要么被当成
            // keep-alive 只记长度，要么因与上一条同 ID 被 continue 掉——两种都等于
            // 丢弃（2026-10-18 Audi MMI 0000「连上后 15 秒自动断开」的根因）。
            if (frame.messageId == Iap2MessageIds.CARPLAY_START_SESSION) {
                handleLateStartSession(frame)
            }
            // 0x6800 StartHID：保活阶段晚到时同样就地应答 0x6801，确保不依赖 Phase 1 空等。
            if (frame.messageId == Iap2MessageIds.START_HID) {
                respondToStartHid(frame, "保活阶段")
                continue
            }
            // 保活阶段迟到的 0x00B1/0x00B3：主流程的 OOB 交换早已收尾，回 0x00B4 让车机别再等。
            if (frame.messageId == Iap2MessageIds.OOB_BT_PAIRING_ACCESSORY_INFORMATION ||
                frame.messageId == Iap2MessageIds.OOB_BT_PAIRING_COMPLETION_INFORMATION
            ) {
                log(
                    "iap2 rx=0x${frame.messageId.toString(16).padStart(4, '0')} " +
                        "保活阶段迟到的 OOB 配对帧 body=${hexOf(frame.body)}",
                )
                if (lateOobStops < 3) {
                    lateOobStops++
                    send(Iap2MessageIds.STOP_OOB_BT_PAIRING)
                }
                continue
            }
            // 0x5000 NowPlaying 订阅：蓝牙链路（测试台）在这里订阅，回一次 0x5001。
            // 真车（MIB3）的 NowPlaying 订阅走 WiFi 隧道（VirtualIap2Link），此处
            // provider 为 null 时静默忽略，不影响链路。
            if (frame.messageId == Iap2MessageIds.START_NOW_PLAYING_UPDATES) {
                answerNowPlaying("订阅", retriesLeft = nowPlayingRetryDelaysMs.size)
            }
            // 车机在蓝牙链路上订阅通讯/通话/列表/导航引导：就地回状态，别让它白等 10s
            if (answerSubscription(frame)) continue
            if (frame.messageId == Iap2SubscriptionReplies.STOP_ROUTE_GUIDANCE_UPDATES) {
                Iap2RouteGuidance.onUnsubscribe(Iap2RouteGuidance.Link.BT, frame.body)
                log("iap2 0x5203 车机停止导航引导订阅")
                continue
            }
            if (frame.messageId == lastLoggedId) {
                repeatCount++
                if (repeatCount % 100 != 0) continue
            } else {
                if (repeatCount >= 99) {
                    log("iap2 上一条 0x${lastLoggedId.toString(16)} 重复 ${repeatCount + 1} 次（同类已限流）")
                }
                lastLoggedId = frame.messageId
                repeatCount = 0
            }
            log(
                "iap2 rx=0x${frame.messageId.toString(16).padStart(4, '0')} " +
                    "(${Iap2MessageIds.nameOf(frame.messageId)}) keep-alive bytes=${frame.body.size}" +
                    " body=${hexOf(frame.body)}",
            )
        }
        log("SESSION 保活结束（链路断开）")
    }

    /** 设备状态问候是否已发过（幂等；[sendDeviceStateGreetings] 的 force 可再发一轮）。 */
    private var greetingsSent = false

    /** 是否已因 0xAA06（认证序列号）重发过「索取完整证书」——只补一次，避免与车机互相追。 */
    private var fullCertificateRequested = false
    /**
     * 设备状态问候：0x4E0D 无线会话标识 / 0x4E0A 语言 / 0x4E09 设备名 /
     * 0x4E0B 设备时间 / 0x4E0C 设备 UUID。
     *
     * **必须紧跟 0xAA05**——上游 PR #17（BMW iD8.5 实车）确认车机据这批消息判定
     * 发送端已就绪；晚发会被当成还没起来。默认只发一次，[force] = true 时再补一轮
     * （等待 0x4301 期间的催问、0x5703 迟迟不来时的救援都用它）。
     */
    private fun sendDeviceStateGreetings(force: Boolean = false) {
        if (greetingsSent && !force) return
        greetingsSent = true
        val sent = ArrayList<Int>(5)
        // 0x4E0D（无线可用）：**新协议车机只在它自己声明能收时才发**，老协议无条件发。
        //
        // 2026-11-10 推翻 10-27 的「一律照发」（042abc0）。当时的依据是「清单只能证明
        // 『有』不能证明『没有』」，三条理由里只有 0x5702 那条是真车实测；用来支撑
        // 0x4E0D 的那条「0x4e0d/0x4e0e 不在清单却被逐条 ACK」在协议上不成立——
        // **链路层 ACK 只证明 CRC 校验通过，跟业务层认不认这条消息无关**。
        //
        // 决定性对照（同一份代码、同一个入口）：
        // - 奥迪 MMI 3232（model AUDI 4930 / DELPHI，1.0.7 完整连通的那台）的蓝牙可收
        //   清单 7 项 `0x4e0c 0x4e09 0x4e0d 0x4e0e 0x5702 0xea00 0xea01` 里**有**它；
        // - 别克 E2LB / BUICK_3138 / 凯迪拉克 CT5 的 9 项清单**都没有**，三台全部
        //   「ACK 到最后一条我们自己发的帧，然后只剩 ff550200ee10 心跳」。
        // 所以按声明裁对唯一验证过的奥迪**零影响**（它 wifiGen=LEGACY，走 !modern 分支
        // 照发，与 1.0.7 逐字节相同），对 GM/Cinemo 这一族才是新增变量。
        // 同源 link_plus 别克分支的条件与此一致：
        // `if (!modernBootstrap || declaresReceive(0x4E0D) == true)`。
        //
        // 0x4E0C（设备 UUID）**不裁**：奥迪（7 项）、别克 E2LB/BUICK_3138（9 项）、
        // 凯迪拉克 CT5（9 项）三台真车的清单里**都声明了它**，裁不裁对它们无差别；
        // 只有 WinPlay/Roylyl 测试台那 16 项清单没列，而那台是测试台、参考价值低。
        // 没有证据就别动。
        val modernBootstrap = wifiGen == ReceiverProfile.WifiGen.NEW
        // 严格模式（AccessoryDeclaration.noteSend）已覆盖同一判据；这里保留首道闸，
        // 是因为它决定 `sent` 计数与「跳过了哪条」的日志措辞——出口那道只会记 WARN。
        val sendWirelessUpdate =
            buickE5 ||
                !modernBootstrap ||
                accessoryDeclaresReceive(Iap2MessageIds.WIRELESS_CARPLAY_UPDATE) != false
        if (sendWirelessUpdate) {
            send(Iap2MessageIds.WIRELESS_CARPLAY_UPDATE, Iap2Csm.u8(0, 1))
            sent += Iap2MessageIds.WIRELESS_CARPLAY_UPDATE
        } else {
            log("iap2 跳过 0x4e0d 无线可用性——车机可收清单明确没声明它，按声明裁（新协议车机）")
        }
        // 语言字段：iAP2 只认 ISO 639 的两字母码。车机在 0x1D01 参 12 声明语言时
        // 按声明规范化（zh-CN → zh、en_US → en）；无声明/非法声明时保留原兜底
        // （新代 zh、旧代 zh-CN，奥迪侧已按这个串跑通，不动）。
        val fallbackLanguage = if (wifiGen == ReceiverProfile.WifiGen.NEW) "zh" else "zh-CN"
        val language = if (buickE5) "zh-CN" else AccessoryDeclaration.deviceLanguage(fallbackLanguage)
        log(
            "iap2 0x4E0A 语言=$language（车机声明=" +
                (AccessoryDeclaration.components().currentLanguage ?: "未提供") +
                " 兜底=$fallbackLanguage；iAP2 只认两字母码）",
        )
        val epochSeconds = System.currentTimeMillis() / 1000L
        val timezoneMinutes =
            java.util.TimeZone
                .getDefault()
                .getOffset(System.currentTimeMillis()) / 60_000
        val uuidUpdate = Iap2Csm.string(0, deviceUuid())
        val timeUpdate =
            Iap2Csm.param(0, u64Bytes(epochSeconds)) +
                Iap2Csm.u16(1, timezoneMinutes and 0xFFFF) +
                Iap2Csm.u8(2, 0)
        val languageUpdate = Iap2Csm.string(0, language)
        val greetingName = if (buickE5 && context != null) DeviceIdentity.deviceName(context) else deviceName
        val nameUpdate = Iap2Csm.string(0, greetingName)
        // 顺序不是随便排的：真 iPhone / 参考实现的 modernBootstrap 是
        // UUID → 时间 → 语言 → 名称（先给身份，再给环境，最后给名字）。
        // 我们此前一直是 语言 → 名称 → 时间 → UUID，车机若按位置推进状态机就会走岔。
        val ordered =
            if (buickE5) {
                // B233 成功形态：0x4E0D 已在上面单独发过一次，这里按 语言 → 名称 → 时间 → UUID。
                listOf(
                    Iap2MessageIds.DEVICE_LANGUAGE_UPDATE to languageUpdate,
                    Iap2MessageIds.DEVICE_INFORMATION_UPDATE to nameUpdate,
                    Iap2MessageIds.DEVICE_TIME_UPDATE to timeUpdate,
                    Iap2MessageIds.DEVICE_UUID_UPDATE to uuidUpdate,
                )
            } else if (wifiGen == ReceiverProfile.WifiGen.NEW) {
                listOf(
                    Iap2MessageIds.DEVICE_UUID_UPDATE to uuidUpdate,
                    Iap2MessageIds.DEVICE_TIME_UPDATE to timeUpdate,
                    Iap2MessageIds.DEVICE_LANGUAGE_UPDATE to languageUpdate,
                    Iap2MessageIds.DEVICE_INFORMATION_UPDATE to nameUpdate,
                )
            } else {
                listOf(
                    Iap2MessageIds.DEVICE_LANGUAGE_UPDATE to languageUpdate,
                    Iap2MessageIds.DEVICE_INFORMATION_UPDATE to nameUpdate,
                    Iap2MessageIds.DEVICE_TIME_UPDATE to timeUpdate,
                    Iap2MessageIds.DEVICE_UUID_UPDATE to uuidUpdate,
                )
            }
        for ((messageId, body) in ordered) {
            send(messageId, body)
            sent += messageId
        }
        val tag = if (force) "（补发）" else ""
        log(
            "iap2 tx=" + sent.joinToString("/") { "0x%04x".format(it) } +
                " 设备状态问候$tag（name=$greetingName mac=$bluetoothMac lang=$language）",
        )
    }

    /**
     * 等待 0x4301 期间的「催问」：重发 0x4e0e + 0x4300。
     *
     * 这是**假设验证**用的一步，不是已证实的协议要求：凯迪拉克那台车机声明了
     * 0x4301/0x6800/0x4c00/0x5000 却一条都不主动发起，最可能的解释是它在等某条
     * 前置消息。0x4E0E 是「我这条会话挂在蓝牙上」的显式告知，真 iPhone 在
     * 0x4300 前后都会发；我们此前只在 8s 窗口过期后才补一条。
     *
     * 限次（[NUDGE_MAX_TIMES]）而非无限重发：车机若始终不理，继续喂也只会把日志刷满，
     * 5 分钟窗口到点后由主控拆链重连。
     *
     * **车机零回帧时直接跳过催问**（见 [lastNudgePeerFrames]）：催问里的问候是 ACK
     * 待确认的，喂给一个已经不回 ACK 的会话等于自己触发重传看门狗拆链。
     */
    /**
     * 车机 **AirPlay 端口一直不开**（7000 反复 `ECONNREFUSED`）时的一次「叫醒」。
     *
     * 现场（2026-11-06 19:31，奥迪 CL3D）：蓝牙 iAP2 全绿、MFi 成功、`0x5703` 拿到热点凭据、
     * 入网成功、`0x4300` 也发了，但车机的 AirPlay 服务始终没起——`_airplay._tcp` 不广播、
     * ctrl 邀请 0 次、`0x4301` 不回、7000 连续 15 次 `ECONNREFUSED`。固件里
     * `CDIOManager::trySendCarPlayStartSession` 的跳过条件之一正是
     * *"AirPlay server is not yet started"*（见 `docs/carplay-black-screen-20261106.md` §九）：
     * 车机停在「设备还在场、等 required IAP2 information」的分支上，而 Phase 1 之后
     * 我们这边再没有任何东西去敲它。
     *
     * 只重发**发后不管**的两条（`0x4E0E` 传输标识 + `0x4300` 可用性），**不带设备问候**：
     * 问候走 ACK 待确认，喂给一个不回 ACK 的会话会被重传看门狗拆链——那正是 [nudgeIfDue]
     * 里记录的别克 E2LB 死循环。
     */
    fun nudgeCarPlayAvailability(reason: String): Boolean {
        if (!channel.isAlive) return false
        val withTransport = AccessoryDeclaration.wouldSend(Iap2MessageIds.DEVICE_TRANSPORT_IDENTIFIER)
        if (withTransport) {
            sendFireAndForget(
                Iap2MessageIds.DEVICE_TRANSPORT_IDENTIFIER,
                Iap2Csm.string(0, bluetoothMac),
            )
        }
        sendAvailability()
        log(
            "iap2 叫醒车机（$reason）：重发 ${if (withTransport) "0x4e0e + " else ""}0x4300——" +
                "车机没起 AirPlay 服务（7000 拒绝），用可用性请求把它从「等 IAP2 信息」里叫出来" +
                if (withTransport) "" else "（0x4e0e 未被车机声明可收，严格模式已省）",
        )
        return true
    }

    private fun nudgeIfDue() {
        val now = System.currentTimeMillis()
        if (now - lastNudgeAt < NUDGE_INTERVAL_MILLIS) return
        if (nudgeCount >= NUDGE_MAX_TIMES) return
        lastNudgeAt = now
        // 车机自 0x4300 起一帧都没回（连纯 ACK 都没有）→ 停止催问。
        // 这不是「少发几条」的问题：催问里的问候走 send()（ACK 待确认），车机不回 ACK，
        // 重传看门狗 4 次 × ~4s ≈ 23 秒后 `packet N not acknowledged` 拆链——**催问
        // 本身就是拆链元凶**，把「最长 5 分钟保活」切成 42 秒一轮的重连死循环（别克
        // E2LB 2026-10-26 实测 6 轮，12 次 0x4300 全部零回应）。
        // 静默等待反而能接住晚到的 0x4301；一旦对端恢复回帧，下一轮自动恢复催问。
        val peerFrames = channel.peerFrameCount
        val peerSilent = lastNudgePeerFrames >= 0 && peerFrames == lastNudgePeerFrames
        lastNudgePeerFrames = peerFrames
        if (peerSilent) {
            silentNudgeSkips++
            if (silentNudgeSkips == 1 || silentNudgeSkips % 4 == 0) {
                log(
                    "iap2 车机零回帧（累计 $peerFrames 帧），跳过第 $silentNudgeSkips 次催问——" +
                        "不再喂它没反应的帧，链路保持打开等它自己发 0x4301（继续催问会被重传看门狗拆链）",
                )
            }
            return
        }
        nudgeCount++
        // 催问**只发发后不管的两条**（0x4e0e + 0x4300），不再补发设备状态问候。
        // 2026-11-10 BUICK_3138 实测：催问时补一轮问候（7 帧走 send()，ACK 待确认）
        // 叠在还没被确认的帧上，未确认帧从 1 条涨到 9 条，30 秒后就被重传看门狗
        // 以 `packet 97 not acknowledged` 拆链——那是**我们自己**把还活着的 RFCOMM
        // 拆掉的（车机心跳一直没停）。问候在 0xAA05 之后已经发过一轮，重复发不推进
        // 任何状态机；真需要重发时由 [nudgeCarPlayAvailability] 按需显式调用。
        val withTransport = AccessoryDeclaration.wouldSend(Iap2MessageIds.DEVICE_TRANSPORT_IDENTIFIER)
        if (withTransport) {
            sendFireAndForget(
                Iap2MessageIds.DEVICE_TRANSPORT_IDENTIFIER,
                Iap2Csm.string(0, bluetoothMac),
            )
        }
        sendAvailability()
        // 第 1 次必记（确认机制真的跑了），之后每 4 次记一条，避免刷屏。
        if (nudgeCount == 1 || nudgeCount % 4 == 0) {
            log(
                "iap2 催问第 $nudgeCount 次：重发 ${if (withTransport) "0x4e0e + " else ""}0x4300" +
                    "（不补问候${if (withTransport) "" else "；0x4e0e 未声明可收，已省"}）" +
                    "——车机仍未下发 0x4301，链路正常保活中",
            )
        }
    }

    /**
     * 首轮 `0x4300` 没换来 `0x4301` 时的第二轮：在**同一条蓝牙链路**上重开识别会话。
     *
     * 依据（协议要点 + iAP2 的会话模型）：手机**首次**在某个配件上启用无线 CarPlay 时，
     * 配件收到 CarPlayAvailability 后可以要求重新认证——它重开 IDPS 会话，手机必须重跑
     * `0x1D00 → 0x1D01 → 0x1D02 → 0xAA00 段 → 0xAA05`，然后**重新宣告一次 0x4300**，
     * 配件才会下发 `0x4301`。只做第一轮的实现会精确地停在这里：车机等我们重认证、
     * 我们等它发 0x4301，双方互相空等到拆链。
     *
     * 现场形态（2026-11-10 BUICK_3138 三轮日志）：问候逐条 ACK 到最后一条（ack=198），
     * 之后 8 秒零业务帧、零 0x4301，最后一帧之后约 14 秒车机自己关 RFCOMM 重连。
     *
     * 与 [run] 里那段刻意保持同序、同报文体：重认证不是另一套流程，就是同一轮识别再做
     * 一遍。任何一步没回都立刻收手（返回 null），把链路留给保活泵——这里抛异常等于用
     * 「车机慢」的证据执行「链路坏了」的动作，会亲手掐掉还活着的 RFCOMM。
     */
    private fun reauthenticateAndReannounce(deadline: Long): Iap2Csm.Frame? {
        reauthenticationTried = true
        log(
            "iap2 重认证：首轮 0x4300 未换来 0x4301 —— 按首次联网的重新认证要求，在本链路重开" +
                "一轮 0x1d00 → 0x1d02 → 0xaa00 段 → 0xaa05，之后重发 0x4300" +
                "（整段软发送：单帧补不上只丢帧，不拆链）",
        )
        // 整段软发送：这一步是「试探」，车机沉默只说明它不认这轮重认证，不代表 RFCOMM 坏了。
        // 不这么做的话，0x1d00 会在重传用尽时 die，把还活着的链路亲手拆掉（2026-11-11 日志）。
        softSending = true
        return try {
            reauthenticateSteps(deadline)
        } finally {
            softSending = false
        }
    }

    /** [reauthenticateAndReannounce] 的实际步骤，与 [run] 保持同序、同报文体。 */
    private fun reauthenticateSteps(deadline: Long): Iap2Csm.Frame? {
        fun step(): Long = minOf(deadline, System.nanoTime() + REAUTH_STEP_TIMEOUT_MILLIS * 1_000_000L)
        send(Iap2MessageIds.START_IDENTIFICATION)
        val identification = expectOrNull(Iap2MessageIds.IDENTIFICATION_INFORMATION, step())
        if (identification == null) {
            log("iap2 重认证放弃：0x1d00 发出后车机未回 0x1d01（链路存活=${channel.isAlive}）")
            return null
        }
        logIdentification(identification)
        send(Iap2MessageIds.IDENTIFICATION_ACCEPTED)
        // 0xAA06 那一步的状态要重置：expectOrNull 用它判断「完整证书是否已经在要」
        fullCertificateRequested = false
        val wantsAuthSerial =
            !buickB233 &&
                wifiGen == ReceiverProfile.WifiGen.NEW &&
                accessoryDeclaresSend(Iap2MessageIds.MFI_AUTH_SERIAL_NUMBER) == true
        if (wantsAuthSerial) {
            send(Iap2MessageIds.MFI_REQUEST_CERTIFICATE, Iap2Csm.param(0, ByteArray(0)))
        } else {
            send(Iap2MessageIds.MFI_REQUEST_CERTIFICATE)
        }
        if (expectOrNull(Iap2MessageIds.MFI_CERTIFICATE, step()) == null) {
            log("iap2 重认证放弃：0xaa00 之后没等到 0xaa01（链路存活=${channel.isAlive}）")
            return null
        }
        // 挑战可能要多档试（32/20/16B），窗口按整段给而不是单步 3 秒
        val challengeDeadline = minOf(deadline, System.nanoTime() + REAUTH_CHALLENGE_BUDGET_MILLIS * 1_000_000L)
        val legacyCar = LEGACY_RECEIVER_MARKERS.any { receiverIdentity.contains(it) }
        runMfiChallenge(challengeDeadline, prefer20First = legacyCar, receiverKey = receiverIdentity, buickStrict = buickB233)
        send(Iap2MessageIds.MFI_AUTHENTICATION_SUCCEEDED)
        log("iap2 重认证完成（tx=0xaa05）——重发设备状态问候与 0x4300")
        sendDeviceStateGreetings()
        drainDeferredPostAuthFrames()
        sendAvailability()
        return expectOrNull(Iap2MessageIds.CARPLAY_START_SESSION, step())
    }

    /**
     * 发 `0x4300`（CarPlay 可用性），按本轮选定的报文体形态。
     *
     * 三种形态来自参考实现（CarWith-CarPlay）的 `useModernAvailabilityBody` 分档：
     *  - [AvailabilityBodyMemory.Variant.MODERN_NESTED]：`param1 = {param0={1}, param1=transportId}`
     *    —— 24 款档，也是我们一直用的、凯迪拉克/DiPlay 都认的形态；
     *  - [AvailabilityBodyMemory.Variant.LEGACY_FLAT]：`param0={1}` + DeviceIdentifier 字符串
     *    （`00008110` + MAC 去冒号大写 + `0000`），参考实现**原样与全小写各发一份**
     *    （老车机对大小写敏感），我们照抄；
     *  - [AvailabilityBodyMemory.Variant.NONE]：23 款档根本不发——这批车机疑似不吃任何形态。
     *
     * 都是发后不管（[sendFireAndForget]）：0x4300 曾被实测「ACK 但有车机从此沉默」，
     * 进重传队列只会让看门狗提前把链路杀掉。
     *
     * **例外**（[deliverAvailability]）：新协议车机 **且** 可收清单里声明能收 0x4300 时，
     * 这一帧改走「等确认 + 有限重传」。见该方法的注释——这是唯一的热点交换入口，
     * 丢掉它整条链就停在「等 0x4301」上，而车机此时还活得好好的。
     */
    /** B233 问候后等 0x6800 StartHID（最多 [BUICK_HID_WAIT_NANOS]）。 */
    private fun awaitOptionalHid(deadline: Long) {
        if (accessoryDeclaresSend(Iap2MessageIds.START_HID) == false) {
            log("iap2 车机未声明会发 0x6800 StartHID——跳过 2s 等待")
            return
        }
        val frame =
            expectOrNull(
                Iap2MessageIds.START_HID,
                minOf(deadline, System.nanoTime() + BUICK_HID_WAIT_NANOS),
            )
        if (frame != null) {
            respondToStartHid(frame, "B233 问候后等待")
            return
        }
        if (!channel.isAlive) return
        log("iap2 ${BUICK_HID_WAIT_NANOS / 1_000_000_000}s 内未收到 0x6800 StartHID（车机声明会发，可能等 0x4300 之后才开 HID）——继续")
    }

    private fun sendAvailability() {
        if (buickB233) {
            sendBuickAvailability()
            return
        }
        when (availabilityVariant ?: AvailabilityBodyMemory.Variant.MODERN_NESTED) {
            AvailabilityBodyMemory.Variant.DUAL_GROUPS -> {
                // 与 link_plus 的 modernBootstrap 完全一致：group0 = 有线标识（00008110+MAC+0000），
                // group1 = 无线标识（MAC 小写）。两段都要有——别克 E2LB / 凯迪拉克 7731 缺 group0
                // 时只回链路 ACK，一条主动消息都不发（0x6800/0x5000/0x4c00/0x4301 全无）。
                val wired = legacyDeviceIdentifier()
                val wireless = bluetoothMac.lowercase()
                deliverAvailability(
                    Iap2Csm.group(0, Iap2Csm.u8(0, 1), Iap2Csm.string(1, wired)) +
                        Iap2Csm.group(1, Iap2Csm.u8(0, 1), Iap2Csm.string(1, wireless)),
                )
            }

            AvailabilityBodyMemory.Variant.MODERN_NESTED ->
                deliverAvailability(
                    Iap2Csm.group(1, Iap2Csm.u8(0, 1), Iap2Csm.string(1, bluetoothMac)),
                )

            AvailabilityBodyMemory.Variant.LEGACY_FLAT -> {
                val identifier = legacyDeviceIdentifier()
                val flat = { value: String -> Iap2Csm.u8(0, 1) + Iap2Csm.string(1, value) }
                sendFireAndForget(Iap2MessageIds.CARPLAY_AVAILABILITY, flat(identifier))
                sendFireAndForget(Iap2MessageIds.CARPLAY_AVAILABILITY, flat(identifier.lowercase()))
            }

            AvailabilityBodyMemory.Variant.NONE ->
                log("iap2 0x4300 本轮不发（该车机对两种报文体都无反应——只等它自己发 0x4301）")
        }
    }

    /**
     * `0x4300` 的送达方式：**能确认就确认，确认不到就放弃这一帧，绝不拆链**。
     *
     * 为什么值得等确认（对齐 link_plus 的 `modernBootstrap` 分支）：它是无线会话唯一的
     * 钥匙。车机收到它才会起来 AirPlay 服务、才会去 WiFi 上找 `_carplay-ctrl._tcp`、
     * 才会回 `/ctrl-int/1/connect` 邀请、才肯下发 0x4301。link_plus 的注释记着实车依据：
     * *「buick.2 对照日志中最后一包未被确认，发后不管无法恢复未获确认的启动请求」*。
     *
     * 为什么限定「新协议 + 声明可收」：老协议车机（Audi MIB3）根本不认 0x4300，
     * 让它等确认只是白占 8 秒窗口；拒收清单的车机同理。
     *
     * 为什么要有重传上限（[AVAILABILITY_RETRANSMIT_LIMIT]）且失败只丢帧不 die：
     * 2026-10-26 别克 E2LB 实测过反例——车机收到这一帧后整个控制会话不再 ACK 任何帧，
     * 按链路级上限（10 次 ≈ 40 秒）走到头就会 `packet N not acknowledged` 拆链，
     * 把还活着的 RFCOMM 亲手掐掉，变成 42 秒一轮的重连死循环。而「车机不认这一帧」
     * 与「链路坏了」是两件事：前者该换报文体（[noteAvailabilitySilence]），后者才该拆。
     */
    @Synchronized
    private fun deliverAvailability(body: ByteArray) {
        if (wifiGen == ReceiverProfile.WifiGen.NEW && acceptsAvailability) {
            sendAwaitingWithBudget(
                Iap2MessageIds.CARPLAY_AVAILABILITY,
                body,
                AVAILABILITY_RETRANSMIT_LIMIT,
            )
        } else {
            sendFireAndForget(Iap2MessageIds.CARPLAY_AVAILABILITY, body)
        }
    }

    /**
     * 只在协商了累计 ACK 的链路上检查水位：noAck 链路不维护水位，不能据此判定车机停读。
     * 水位比较规则见 [AvailabilityAckProgress]。
     */
    private fun peerAckIndicatesStall(): Boolean =
        channel.usesCumulativeAck &&
            !AvailabilityAckProgress.caughtUp(
                channel.peerAcknowledgedSequence(),
                channel.lastSentSequence(),
            )

    /**
     * 记下「首帧 0x4300 就此发出」的时刻与此刻的对端确认水位（快速重连判据的起点）。
     *
     * 只在**真要发**的时候记：`NONE` 档根本不发，若也记时，45 秒后就会拿一条从没发过
     * 0x4300 的链路去判「车机没读我的帧」，把「只等车机自己开口」的机型误拆链。
     */
    private fun noteAvailabilitySendBegan() {
        if (availabilityVariant == AvailabilityBodyMemory.Variant.NONE) {
            availabilityFirstSentAtNanos = 0L
            availabilityAckBaseline = null
            return
        }
        availabilityFirstSentAtNanos = System.nanoTime()
        availabilityAckBaseline = channel.peerAcknowledgedSequence()
    }

    /**
     * 判定「0x4300 是否把车机的控制会话打住了」，并据此推进报文体阶梯。
     *
     * 判据：从发出 0x4300 到整个等待窗口结束，[Iap2LinkChannel.peerFrameCount] 一次都没涨
     * ——连纯 ACK 都没有。2026-10-26 别克 E2LB 日志就是这种形态：ACK 停在 0x4e0c，
     * 之后 23 秒只有 `ff 55 02 00 ee 10` 链路心跳，最后我方看门狗
     * `packet N not acknowledged` 拆链 → 每 40 秒一轮死循环。
     *
     * 注意：这不是「车机不发 0x4301」的证据（这个家族从来不发），只是「它不认这一帧」
     * 的证据。所以判到静默就换下一档，而不是断言此路不通。
     */
    private fun noteAvailabilitySilence(
        dataFramesBefore: Int,
        windowNanos: Long,
    ): AvailabilityBodyMemory.Variant? {
        val variant = availabilityVariant ?: return null
        if (variant == AvailabilityBodyMemory.Variant.NONE) return null
        // 只认**业务帧**（len>0）。纯 ACK 会迟到——2026-11-10 BUICK_3138 那轮，0x4300
        // 发出后车机回了 3 个纯 ACK（都是那串问候的迟到确认），用「全部控制帧」判就
        // 变成「还在回帧」→ 不记静默 → 阶梯永远停在第一档，每轮死在同一处。
        val dataFramesAfter = channel.peerDataFrameCount
        if (dataFramesAfter != dataFramesBefore) return null
        val next =
            AvailabilityBodyMemory.recordSilent(
                context,
                receiverIdentity,
                variant,
                preferDualAvailability,
                acceptsAvailability,
            )
        val nextLabel =
            if (next == variant) {
                // 理论上只在环里只剩一档时发生；措辞别写成"下一轮改用"
                "仍用「${next.label}」（车机声明可收 0x4300，不退到不发）"
            } else {
                "下一轮改用「${next.label}」" +
                    if (acceptsAvailability) "（车机声明可收 0x4300——不会退到不发，改为几档轮流试）" else ""
            }
        log(
            "iap2 ⚠ 0x4300（${variant.label}）发出后 ${windowNanos / 1_000_000_000}s 内车机零**业务**帧" +
                "（累计控制帧 $dataFramesAfter 条业务 / ${channel.peerFrameCount} 条含纯 ACK，" +
                "0x4301 与 0x6800 都没发起）——疑似该固件不认这个报文体；" +
                "已记为静默，$nextLabel",
        )
        return next
    }

    /**
     * 老版可用性报文里的 DeviceIdentifier（参考实现 `Ct5Variants` 的拼法）：
     * `00008110` + 本机蓝牙 MAC（去冒号、大写）+ `0000`；MAC 形态不对时用参考实现的兜底值。
     */
    private fun legacyDeviceIdentifier(): String {
        val mac = bluetoothMac.filter { it.isLetterOrDigit() }.uppercase()
        return if (mac.length == 12) "00008110${mac}0000" else "00008110000105201EDA801E"
    }

    /**
     * 歌名变化时**主动补推**一次 0x5001（不等下一次 0x5000 订阅）。
     *
     * 蓝牙链路的接收端（WinPlay/DiPlay 测试台）通常只在 bring-up 后发一次 0x5000，
     * 之后切歌不会重订阅——歌名若不主动补推，车机会停在订阅时的空态/旧歌名。
     * 线程安全（[sendFireAndForget] 内部经 [Iap2LinkChannel] 同步发送）。
     */
    fun pushNowPlaying() {
        // B233 握手期（0x4301 未到）抑制主动补推 0x5001：成功实测握手期无媒体补推穿插。
        if (buickE5 && !buickPhase1Done) {
            if (!buickPushSuppressedLogged) {
                buickPushSuppressedLogged = true
                log("iap2 别克 B233 握手期（0x4301 未到）——抑制 0x5001 主动补推，会话建立后恢复")
            }
            return
        }
        val np = nowPlayingProvider?.invoke() ?: return
        sendNowPlaying(np, "补推")
    }

    /**
     * CarLife 导航诱导到达时主动推 0x5201/0x5202。
     *
     * 只有车机在**这条蓝牙链路**上发过 0x5200 时才发；`sendFireAndForget` 内部
     * 已过 `AccessoryDeclaration.noteSend` 闸门并做线程同步，这里不重复加锁。
     */
    fun pushRouteGuidance() {
        if (AccessoryDeclaration.acceptsRouteGuidance() == false) return
        for ((messageId, body) in Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.BT)) {
            sendFireAndForget(messageId, body)
            log(
                "iap2 主动推 0x${messageId.toString(16).padStart(4, '0')}" +
                    "（${body.size}B，CarLife 导航引导）",
            )
        }
    }

    /** 导航心跳：只刷最近一帧 0x5201，避免 DiPlay 30s 陈旧超时清 HUD。 */
    fun pushRouteGuidanceHeartbeat() {
        if (AccessoryDeclaration.acceptsRouteGuidance() == false) return
        for (frame in Iap2RouteGuidance.nextHeartbeatsFor(Iap2RouteGuidance.Link.BT)) {
            sendFireAndForget(frame.first, frame.second)
            log("iap2 心跳 0x5201（${frame.second.size}B，刷新 DiPlay 30s 导航超时）")
        }
    }

    /**
     * 应答 0x5000 订阅（含重试）。
     *
     * **为什么必须重试**：接收端（WinPlay/DiPlay 测试台）只在 bring-up 后订阅一次
     * 0x5000，之后切歌不会再订阅；而手机侧媒体信息总有空窗——重装 APK/冷启动后
     * 通知监听器要先被系统重新绑定、MediaSession 先报播放状态再补 metadata，
     * 这一小段里 [nowPlayingProvider] 返回 null。旧实现 null 就静默放弃，于是整程
     * 没有歌名（2026-10-25 实测：18:35 那轮 0x5000 到达 2 次，0x5001 一条都没发，
     * 日志里连失败行都没有——因为压根没进发送分支）。
     *
     * 现在按 [nowPlayingRetryDelaysMs] 退避重试；新订阅会作废上一轮的待重试任务
     * （[npGeneration]），避免多条线程同时推送。
     */
    private fun answerNowPlaying(
        tag: String,
        retriesLeft: Int,
    ) {
        val provider = nowPlayingProvider ?: return
        val generation = npGeneration.incrementAndGet()
        nowPlayingRetry.execute {
            var remaining = retriesLeft
            while (remaining >= 0) {
                if (!channel.isAlive || npGeneration.get() != generation) return@execute
                val np = provider()
                if (np != null) {
                    sendNowPlaying(np, tag)
                    return@execute
                }
                if (remaining == 0) {
                    log("iap2 0x5000（$tag）重试用尽仍读不到媒体信息——本轮放弃（切歌时会再补推）")
                    return@execute
                }
                val index = nowPlayingRetryDelaysMs.size - remaining
                val delay = nowPlayingRetryDelaysMs[index.coerceIn(0, nowPlayingRetryDelaysMs.size - 1)]
                log("iap2 0x5000（$tag）暂无媒体信息——${delay}ms 后重试（剩 $remaining 次）")
                try {
                    Thread.sleep(delay)
                } catch (_: InterruptedException) {
                    return@execute
                }
                remaining--
            }
        }
    }

    /** 真正下发一条 0x5001（参数体，帧头由 [sendFireAndForget] 补）。 */
    private fun sendNowPlaying(
        np: CarPlayNowPlaying,
        tag: String,
    ) {
        runCatching {
            sendFireAndForget(
                Iap2MessageIds.NOW_PLAYING_UPDATE,
                // 必须是纯参数体：sendFireAndForget 会自己补帧头，
                // 传 Iap2NowPlaying.encode() 会双重封包（见该函数注释）。
                Iap2NowPlaying.body(np),
            )
            log("iap2 $tag 0x5001（歌名=${np.title ?: "?"} 歌手=${np.artist ?: "?"}）")
        }.onFailure {
            log("iap2 0x5001 发送失败（$tag）- ${it.message}")
        }
    }

    /** 0x5000 应答重试退避（毫秒）：覆盖「通知监听器重绑 + metadata 补齐」的常见空窗。 */
    private val nowPlayingRetryDelaysMs = longArrayOf(1_500, 4_000, 8_000, 15_000, 25_000)

    /** 单调递增的订阅代次：新订阅作废旧的重试任务。 */
    private val npGeneration = java.util.concurrent.atomic.AtomicInteger()

    /** 0x5001 重试专用单线程（daemon）：不占用 iAP2 收包线程，会话结束自动退出进程。 */
    private val nowPlayingRetry =
        java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "iap2-nowplaying").apply { isDaemon = true }
        }

    /**
     * 记录「本轮拿到过 `0x4301`」。
     *
     * 这是判定「车机端 CarPlay 是否还活着」唯一的正面证据（见 [CarPlayUplinkHealth]）：
     * 车机连 `0x4301` 都不给，说明它那半边的无线 CarPlay 组件没起来，而不是我们连不上。
     */
    private fun noteStartSessionReceived() {
        startSessionReceived = true
        CarPlayUplinkHealth.noteStartSession()
    }

    /**
     * 保活期间收到 0x4301：解析成端点交给主控（配对窗口内热更新，或上一轮失败后重走）。
     * 没有 0x5703 缓存时（新协议车机：BMW iD9 只有 0x4301）AP 信息直接从 0x4301 的
     * 无线组解析——这正是这类车机唯一的凭据来源，不能像旧代码那样「无 0x5703 就忽略」。
     */
    private fun handleLateStartSession(frame: Iap2Csm.Frame) {
        logStartSessionRaw(frame)
        // 晚到也算：车机最终还是把端点给了，说明它那半边活着（哪怕本条因为缺 SSID 被忽略）。
        noteStartSessionReceived()
        val endpoint = parseStartSession(frame, wifi)
        if (wifi == null && endpoint.ssid.isNotEmpty()) {
            wifi =
                WifiConfiguration(
                    ssid = endpoint.ssid,
                    passphrase = endpoint.passphrase,
                    channel = endpoint.channel,
                    securityType = endpoint.securityType,
                )
            log("iap2 0x4301 自带 AP 信息：ssid=${endpoint.ssid}——已缓存，供后续 0x5703/0x4301 复用")
        }
        if (endpoint.ssid.isEmpty()) {
            log("iap2 rx=0x4301（晚到）——无线组里没解析出 SSID，本条忽略")
            return
        }
        // 凭据到手，不用再催了（催问频率与日志噪音都到此为止）。
        if (awaitingStartSession) {
            awaitingStartSession = false
            log("iap2 催问共 ${nudgeCount} 次后收到可用 0x4301——停止催问")
        }
        // 车机可能周期性重发同一份 0x4301：详情只在端点变化时打，避免刷日志。
        if (endpoint.hashCode() != lastLateStartSessionSignature) {            lastLateStartSessionSignature = endpoint.hashCode()
            log(
                "iap2 rx=0x4301（晚到，Phase 1 之后）airPlayPort=${endpoint.airPlayPort} " +
                    "device=${endpoint.deviceIdentifier} publicKey=${endpoint.publicKey?.take(16)}… " +
                    "srcvers=${endpoint.sourceVersion} ips=${endpoint.ipAddresses}" +
                    "——交给主控热更新端点/重试配对",
            )
        }
        onEndpointUpdate?.invoke(endpoint)
    }

    /** 0x4301 原始体只记一次：车机间端点字段差异（有无 IPv4/端口/公钥）只能靠它定谳。 */
    private fun logStartSessionRaw(frame: Iap2Csm.Frame) {
        if (startSessionRawLogged) return
        startSessionRawLogged = true
        val body = frame.body
        val shown = if (body.size <= START_SESSION_RAW_LOG_BYTES) body else body.copyOf(START_SESSION_RAW_LOG_BYTES)
        val truncated = if (body.size > shown.size) "（前 ${shown.size}/${body.size} 字节）" else ""
        log("iap2 0x4301 原始体$truncated=" + shown.joinToString("") { "%02x".format(it) })
    }

    // ---- 帧收发 ----

    /**
     * MFi 挑战应答：按「对端可接受的长度」依次尝试，每次失败（0xAA04 / 静默超时 / 断链）换下一档。
     * 基础顺序与窗口由两端实测决定（2026-10-09/10，缺一不可）：
     *  - **32B 优先**：测试台 DiPlay（Carlinkit AuthV3 EC 身份）**只接受精确 32B**，
     *    长度不对会直接断开链路（实测 70~350ms 内断链）；其应答快（~0.2s），3s 窗口足够。
     *  - **20B 次之**：真车 Audi MIB3 对 20B 秒答（catplay/extractor 真车实录同款）；
     *    对 32B 的处置两种都出现过——10-09 静默不断链、10-11 拆链。
     *  - **16B 兜底**：部分旧配件。
     *
     * 顺序**以按车机持久化的记忆为准**（[MfiLengthMemory]，基线只作冷启动与兜底）：
     * 2026-10-19 奥迪 MMI 0000 实测 20B 静默 6 秒、32B 0.64 秒应答——只靠基线
     * 「真车都 20B 优先」每次连接都白等 6 秒。记忆命中后直接把上次成功的长度排第一。
     *
     * 2026-11-22 起，若 [mfiRecognizedLength] 已由证书识别得出（协议核 OID 规则），
     * 它只**插到队首**，失败后仍按上面这套顺序逐档退路——识别是加速，不是硬指定。
     *
     * 全部无应答时不抛异常直接返回——我们跳过签名校验，由后续 0x5702 是否获得应答
     * 判定对端是否放行（真车实测无应答后 0xaa05 仍可推进）。
     */
    /**
     * 别克 B233 的 0x4300：双 group——group(0) 放设备标识，group(1) 放本机真实蓝牙 MAC。
     * 车机校验 group1 的 MAC 是否等于 RFCOMM 对端，占位 MAC 宁可抛错也不发。
     */
    private fun sendBuickAvailability() {
        val mac = bluetoothMac.trim()
        if (!LOCAL_MAC_PATTERN.matches(mac) || PLACEHOLDER_MACS.any { it.equals(mac, ignoreCase = true) }) {
            throw IOException("别克 B233：本机蓝牙 MAC 非法（$mac），拒绝构造 0x4300")
        }
        val body =
            Iap2Csm.group(
                0,
                Iap2Csm.u8(0, 1),
                Iap2Csm.string(1, carPlayDeviceIdentifier()),
            ) +
                Iap2Csm.group(
                    1,
                    Iap2Csm.u8(0, 1),
                    Iap2Csm.string(1, mac),
                )
        sendFireAndForget(Iap2MessageIds.CARPLAY_AVAILABILITY, body)
    }

    /**
     * B233 的 CarPlay 设备标识：由本机蓝牙 MAC 派生（SHA-256 前 12 字节大写 hex），
     * 同一台手机上保持稳定，不硬编码任何设备私有 ID。
     */
    private fun carPlayDeviceIdentifier(): String {
        val digest =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(("CarPToCarL-CarPlay:" + bluetoothMac.uppercase()).toByteArray())
        return digest.take(12).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
    }

    /**
     * B233 等 0x4301 的 750ms 切片轮询：不走 [expectOrNull]，非目标帧只暂存不应答，
     * 避免在 0x4300 静默窗口内向车机发出任何额外控制帧。
     *
     * 三道判负闸：6s 早期判负；DETECT marker 增长则回显 DETECT 催协商；连续 4 次
     * 控制帧零增长提前结束。
     */
    private fun awaitBuickStartSession(
        deadline: Long,
        windowNanos: Long,
        dataFramesBefore: Int,
    ): Iap2Csm.Frame? {
        pendingFrames.firstOrNull { it.messageId == Iap2MessageIds.CARPLAY_START_SESSION }?.let {
            pendingFrames.remove(it)
            return it
        }
        val waitDeadline = minOf(deadline, System.nanoTime() + windowNanos)
        val sentAtNanos = availabilityFirstSentAtNanos
        var pollCount = 0
        var markersAtLastPoll = channel.peerMarkerCount
        var framesAtLastPoll = channel.peerFrameCount
        var silentPolls = 0
        var lastPollAtNanos = System.nanoTime()
        val pollTickMs = BUICK_AVAILABILITY_POLL_MILLIS
        while (true) {
            if (System.nanoTime() - lastPollAtNanos >= pollTickMs * 1_000_000L) {
                lastPollAtNanos = System.nanoTime()
                if (channel.isAlive) {
                    if (sentAtNanos > 0L && System.nanoTime() - sentAtNanos >= BUICK_EARLY_DOOM_MILLIS * 1_000_000L) {
                        val elapsedMs = (System.nanoTime() - sentAtNanos) / 1_000_000L
                        noteAvailabilitySilence(dataFramesBefore, elapsedMs * 1_000_000L)
                        throw IOException(
                            "别克 B233：0x4300 已发出 ${elapsedMs}ms 仍无 0x4301——" +
                                "按实测提前判负（成功全部 ≤1.5s 回 0x4301），结束本轮从安静期重连；" +
                                "请确认车机 CarPlay 页在前台或删配对重配；期间已重发 0x4300 $pollCount 次、" +
                                "链路 DETECT 心跳 ${channel.peerMarkerCount} 个",
                        )
                    }
                    val markers = channel.peerMarkerCount
                    if (markers > markersAtLastPoll) {
                        log(
                            "iap2 别克 B233：车机只发链路 DETECT 心跳" +
                                "（本轮 +${markers - markersAtLastPoll}，累计 $markers 个）——回显 DETECT 催回协商，暂不重发 0x4300",
                        )
                        markersAtLastPoll = markers
                        runCatching { channel.echoMarker() }
                    } else {
                        pollCount++
                        val frames = channel.peerFrameCount
                        if (frames > framesAtLastPoll) {
                            silentPolls = 0
                            framesAtLastPoll = frames
                        } else if (++silentPolls >= BUICK_SILENT_POLL_ABORT) {
                            noteAvailabilitySilence(dataFramesBefore, windowNanos)
                            throw IOException(
                                "别克 B233：连续 ${silentPolls * BUICK_AVAILABILITY_POLL_MILLIS / 1_000}s " +
                                    "对端控制帧零增长（链路活着但不消费 0x4300）——提前结束本轮",
                            )
                        }
                        log("iap2 别克 B233：0x4301 未到，第 $pollCount 次重发 0x4300（${pollTickMs}ms 轮询）")
                        runCatching { sendBuickAvailability() }
                    }
                }
            }
            val remainingNanos = waitDeadline - System.nanoTime()
            if (remainingNanos <= 0) return null
            val sliceMillis = minOf(pollTickMs, remainingNanos / 1_000_000L).coerceAtLeast(1L)
            val frame = recvNewFrame(sliceMillis)
            if (frame == null) {
                if (!channel.isAlive) return null
                continue
            }
            if (frame.messageId == Iap2MessageIds.CARPLAY_START_SESSION) return frame
            log(
                "iap2 rx=0x${frame.messageId.toString(16).padStart(4, '0')} " +
                    "(${Iap2MessageIds.nameOf(frame.messageId)})，B233 等待期非预期，暂存",
            )
            pendingFrames += frame
            if (pendingFrames.size > maxPendingFrames) {
                pendingFrames.removeFirst()
                if (!pendingOverflowLogged) {
                    pendingOverflowLogged = true
                    log("iap2 非预期帧暂存区超过 $maxPendingFrames 条——丢弃最旧的")
                }
            }
        }
    }

    /**
     * B233 的 MFi 挑战：只发一次精确 32B，不换档、不查记忆；应答超时继续发 0xAA05
     * 由 0x4301 判定放行（与通用路径一致）。
     */
    private fun runBuickMfiChallenge(deadline: Long) {
        val challenge = ByteArray(BUICK_MFI_CHALLENGE_BYTES).also(random::nextBytes)
        send(Iap2MessageIds.MFI_REQUEST_CHALLENGE, Iap2Csm.param(0, challenge))
        log("iap2 tx=0xaa02 challenge=${BUICK_MFI_CHALLENGE_BYTES}B（别克 B233 严格档：只认 32B，不回落 20B/16B）")
        val window = minOf(System.nanoTime() + BUICK_MFI_WINDOW_MS * 1_000_000L, deadline)
        while (true) {
            val remaining = (window - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) break
            val frame = recvFrame(remaining) ?: continue
            when (frame.messageId) {
                Iap2MessageIds.MFI_RESPONSE -> {
                    log("iap2 rx=0xaa03 signature bytes=${frame.body.size}（跳过校验）")
                    return
                }
                Iap2MessageIds.MFI_AUTHENTICATION_FAILED -> throw IOException(
                    "别克 B233 拒绝了 ${BUICK_MFI_CHALLENGE_BYTES}B MFi 挑战（0xAA04）——本轮按失败断开",
                )
                else ->
                    log(
                        "iap2 rx=0x${frame.messageId.toString(16).padStart(4, '0')} " +
                            "(${Iap2MessageIds.nameOf(frame.messageId)})",
                    )
            }
        }
        if (!channel.isAlive) {
            throw IOException("别克 B233 在 MFi 32B 挑战期间断开了链路（长度不符即为断链信号）")
        }
        log("iap2 MFi 32B 挑战在 ${BUICK_MFI_WINDOW_MS}ms 内无应答——继续发 0xaa05（由 0x4301 判定放行）")
    }

    /** 可中断的静默等待：中断时恢复中断位并返回，由后续 channel.isAlive 兜底。 */
    private fun sleepQuietly(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun runMfiChallenge(
        deadline: Long,
        prefer20First: Boolean = false,
        receiverKey: String,
        buickStrict: Boolean = false,
    ) {
        // 别克 B233 是硬要求档：只认精确 32B，不符立即断链，不回落 20B/16B、不查记忆。
        if (buickStrict) {
            runBuickMfiChallenge(deadline)
            return
        }
        val baseLengths =
            if (prefer20First) {
                listOf(MFI_ATTEMPTS[1].first, MFI_ATTEMPTS[0].first, MFI_ATTEMPTS[2].first)
            } else {
                MFI_ATTEMPTS.map { it.first }
            }
        // BMW EntryEVO：走「干净单档」——证书已证实是 RSA-1024，challenge 就是 20B。
        // 不再三档轮转 + 变体轰炸（那会把车机 5 帧窗口塞满，堵死后续 0x5702/0x4300）。
        val breaksOn16B = breaksOn16BChallenge(receiverKey)
        if (breaksOn16B) {
            runEntryEvoCleanChallenge(receiverKey)
            return
        }
        val baselineLengths = baseLengths
        val windowOf = MFI_ATTEMPTS.associate { it.first to it.second }
        val memory = MfiLengthMemory.load(context, receiverKey)
        val baselineOrder = MfiLengthMemory.orderAttempts(baselineLengths, memory)
        // 证书识别只插队首，原顺序（记忆 + 基线）完整保留为失败后的退路。
        val oidLength = mfiOidRecognizedLength
        val order =
            if (oidLength != null) {
                listOf(oidLength) + baselineOrder.filter { it != oidLength }
            } else {
                MfiCertificateLength.prefer(baselineOrder, mfiRecognizedLength)
            }
        if (order != baselineOrder) {
            log(
                "iap2 MFi 证书识别 ${mfiRecognizedLength}B → 本轮顺序 ${order.joinToString("/")}B" +
                    "（识别仅做首选，失败后照后续档位试探）",
            )
        } else if (!memory.isEmpty) {
            log(
                "iap2 MFi 按车机记忆（$receiverKey）：${MfiLengthMemory.describe(memory)}" +
                    " → 本轮顺序 ${order.joinToString("/")}B",
            )
        }
        val deferredDuringChallenge = ArrayList<Iap2Csm.Frame>()
        try {
            for ((position, size) in order.withIndex()) {
                // 已知「静默过」的档位缩短窗口：它已经失败过一次，没必要再等满。
                val baseWindow = windowOf[size] ?: MFI_ATTEMPTS.last().second
                val windowMillis =
                    if (size in memory.silent && size != memory.succeeded) {
                        minOf(baseWindow, MFI_SILENT_RETRY_WINDOW_MS)
                    } else {
                        baseWindow
                    }
                val challenge = ByteArray(size).also(random::nextBytes)
                send(Iap2MessageIds.MFI_REQUEST_CHALLENGE, Iap2Csm.param(0, challenge))
                log("iap2 tx=0xaa02 challenge=${size}B（第 ${position + 1} 次，窗口 ${windowMillis}ms）")
                val window = minOf(System.nanoTime() + windowMillis * 1_000_000L, deadline)
                var gotResponse = false
                var gotFailure = false
                while (true) {
                    val remaining = (window - System.nanoTime()) / 1_000_000L
                    if (remaining <= 0) break
                    val frame = recvFrame(remaining)
                    if (frame == null) {
                        if (!channel.isAlive) {
                            if (size == mfiOidRecognizedLength) {
                                log("iap2 MFi 挑战期间链路断开（${size}B 由证书 Apple OID 明确认证，不记硬拒绝，等待对端重连）")
                                throw IOException("iAP2 链路在 MFi 挑战 ${size}B 期间被对端断开（OID 认证长度，未记硬拒绝）")
                            }
                            // 挑战期间被对端断开 = **强证据**，走硬拒绝：即使该长度曾被记成
                            // 「成功」也要推翻（迟到应答的归属歧义，见 MfiLengthMemory.recordHardRejected）。
                            log("iap2 MFi 挑战期间链路断开（${size}B，对端不接受该长度）——记入该车机断链档位（硬拒绝，可推翻旧的成功记忆并从基线剔除）")
                            MfiLengthMemory.recordHardRejected(context, receiverKey, size)
                            // 链路已死，绝不能返回让外层在死链路上发 0xaa05——那会抛
                            // 「发送 0xaa05 时关闭」的误导性错误、掩盖真正的断链根因。
                            // 断链由接收端自然重连流程接管（BT 监听仍在跑）。
                            throw IOException("iAP2 链路在 MFi 挑战 ${size}B 期间被对端断开（该长度已记入断链档位）")
                        }
                        continue
                    }
                    when (frame.messageId) {
                        Iap2MessageIds.MFI_RESPONSE -> {
                            log("iap2 rx=0xaa03 signature bytes=${frame.body.size}（跳过校验）body=${hexOf(frame.body)}")
                            gotResponse = true
                        }

                        Iap2MessageIds.MFI_AUTHENTICATION_FAILED -> {
                            log("iap2 rx=0xaa04 挑战 ${size}B 被拒 body=${hexOf(frame.body)}")
                            gotFailure = true
                        }

                        else -> {
                            log(
                                "iap2 rx=0x${frame.messageId.toString(16).padStart(4, '0')} " +
                                    "(${Iap2MessageIds.nameOf(frame.messageId)}) 认证前暂存 body=${hexOf(frame.body)}",
                            )
                            if (deferredDuringChallenge.size < maxPendingFrames) {
                                deferredDuringChallenge += frame
                            }
                        }
                    }
                    if (gotResponse || gotFailure) break
                }
                if (gotResponse) {
                    MfiLengthMemory.recordSuccess(context, receiverKey, size)
                    return
                }
                if (gotFailure) {
                    MfiLengthMemory.recordRejected(context, receiverKey, size)
                    // 审计留档：挑战长度被车机明确拒绝（0xAA04）。规范说「接受任意长度」
                    // （SPEC §2.9），真车却各有偏好——这条是「为什么本轮要换档重试」的依据。
                    ProtocolAudit.record(
                        ProtocolAudit.Code.MFI_LENGTH_REJECTED,
                        detail = "0xAA04 拒绝 ${size}B 挑战",
                        evidence = "已试 $order，命中第 ${position + 1} 档",
                    )
                } else {
                    MfiLengthMemory.recordSilent(context, receiverKey, size)
                }
                if (position < order.size - 1) {
                    log("iap2 MFi ${size}B 无应答，改用 ${order[position + 1]}B 重试")
                } else {
                    log("iap2 MFi 标准三档全部无应答——跳过校验直接发 0xaa05（由 0x5702 判定车机是否放行）")
                }
            }
        } finally {
            for (frame in deferredDuringChallenge) {
                if (pendingFrames.size < maxPendingFrames) pendingFrames += frame
            }
        }
        // 注意：不再无条件进入变体扫描。诊断版曾在此连发 6 个 challenge 包，把车机 5 帧
        // 接收窗口塞满，反而堵死后续 0x5702/0x4300（BMW EntryEVO 实车日志 L542/L595）。
        // BMW EntryEVO 已在函数开头走 runEntryEvoCleanChallenge；其它车机保持原三档语义。
    }

    /**
     * BMW EntryEVO 干净单档 MFi 挑战（避免诊断版的堆包塞窗）。
     *
     * 实车证据（2026-11-21 21:24 日志）：车机 0xaa01 回的是 **RSA-1024** Apple 配件证书
     * （公钥 `02 81 81 00 a4 df...`，模数 128 字节），签名挑战按规范就是 **20B**；
     * 16B 那次是被对端直接断链。所以这里只发一次 20B，并用有限重传（耗尽只丢帧不拆链），
     * 让 0xaa05 / 0x5702 / 0x4300 拿到干净的发送窗口——那才是判定车机是否放行的关键。
     *
     * 收帧阶段把车机回的**每一帧 body 原样记录**（含未知 ID，如每秒一次的 0x0105），
     * 便于这一轮就把「车机到底回没回 0xaa03 / 有没有其它握手」一次性看清。
     */
    private fun runEntryEvoCleanChallenge(receiverKey: String) {
        log(
            "iap2 MFi [EntryEVO 干净单档] 识别到 BMW EntryEVO/ALPINE（$receiverKey）——" +
                "证书=RSA-1024，challenge=20B；单发一次、有限重传 $MFI_CLEAN_RETRANSMIT_LIMIT，" +
                "不做变体扫描（避免塞满车机 5 帧窗口）",
        )
        val challenge = ByteArray(20).also(random::nextBytes)
        // 有限重传 + 耗尽只丢帧不拆链：challenge 拿不到 0xaa03 也不该拆掉还活着的链路。
        sendAwaitingWithBudget(
            Iap2MessageIds.MFI_REQUEST_CHALLENGE,
            Iap2Csm.param(0, challenge),
            MFI_CLEAN_RETRANSMIT_LIMIT,
        )
        log("iap2 tx=0xaa02 challenge=20B（EntryEVO 干净单档）")

        val deferredDuringChallenge = ArrayList<Iap2Csm.Frame>()
        val end = System.nanoTime() + MFI_CLEAN_RESPONSE_WINDOW_MS * 1_000_000L
        var gotResponse = false
        try {
            while (true) {
                val remain = (end - System.nanoTime()) / 1_000_000L
                if (remain <= 0) break
                val frame = recvFrame(remain)
                if (frame == null) {
                    if (!channel.isAlive) {
                        // 20B 若也断链，这是比 16B 更强的硬件级拒绝证据，如实抛出。
                        throw IOException("iAP2 链路在 MFi 20B 干净单档挑战期间被对端断开")
                    }
                    continue
                }
                when (frame.messageId) {
                    Iap2MessageIds.MFI_RESPONSE -> {
                        log("iap2 rx=0xaa03 signature bytes=${frame.body.size}（跳过校验）body=${hexOf(frame.body)}")
                        gotResponse = true
                        MfiLengthMemory.recordSuccess(context, receiverKey, 20)
                    }
                    Iap2MessageIds.MFI_AUTHENTICATION_FAILED -> {
                        log("iap2 rx=0xaa04 挑战 20B 被拒 body=${hexOf(frame.body)}")
                        MfiLengthMemory.recordRejected(context, receiverKey, 20)
                    }
                    else -> {
                        log(
                            "iap2 rx=0x${frame.messageId.toString(16).padStart(4, '0')} " +
                                "(${Iap2MessageIds.nameOf(frame.messageId)}) 认证前暂存 body=${hexOf(frame.body)}",
                        )
                        if (deferredDuringChallenge.size < maxPendingFrames) {
                            deferredDuringChallenge += frame
                        }
                    }
                }
                if (gotResponse) break
            }
        } finally {
            for (frame in deferredDuringChallenge) {
                if (pendingFrames.size < maxPendingFrames) pendingFrames += frame
            }
        }
        if (gotResponse) {
            MfiLengthMemory.recordSuccess(context, receiverKey, 20)
        } else {
            MfiLengthMemory.recordSilent(context, receiverKey, 20)
            log("iap2 MFi [EntryEVO 干净单档] 20B 窗口内无 0xaa03——跳过校验照常发 0xaa05，窗口未被堆包占用")
        }
    }

    /**
     * 诊断版：标准 `0xaa02` 三档全失败后，逐一试探其它封装变体。
     *
     * 目的不是「蒙对」，而是**采集证据**：车机对本车 Unknown 报文（如 0x7301）一直被旧代码
     * 只记 ID 丢 body。这里把每个变体的 tx body 和车机回的每一帧 body 原样打进 main_debug.log，
     * 一次实车就能看清车机到底认哪种 challenge 封装、拒绝时回什么。任一变体收到 0xaa03 立即
     * 记录成功并返回。链路断开即停（不制造额外断链）。
     */
    private fun runDiagnosticChallengeSweep(receiverKey: String) {
        log("iap2 DIAG ═══ MFi 封装诊断扫描开始（5 种变体，每种窗口 ${DIAG_VARIANT_WINDOW_MS}ms）═══")
        for (variant in DiagChallengeVariant.values()) {
            if (!channel.isAlive) {
                log("iap2 DIAG 链路已断，停止扫描")
                return
            }
            val challenge = ByteArray(20).also(random::nextBytes)
            val body = buildDiagChallenge(variant, challenge)
            send(Iap2MessageIds.MFI_REQUEST_CHALLENGE, body)
            log("iap2 DIAG tx=0xaa02 variant=${variant.label} body=${hexOf(body)}")
            val end = System.nanoTime() + DIAG_VARIANT_WINDOW_MS * 1_000_000L
            var anyRx = false
            var gotSignature = false
            while (true) {
                val remain = (end - System.nanoTime()) / 1_000_000L
                if (remain <= 0) break
                val frame = recvFrame(remain)
                if (frame == null) {
                    if (!channel.isAlive) break
                    continue
                }
                anyRx = true
                log(
                    "iap2 DIAG rx=0x${frame.messageId.toString(16).padStart(4, '0')} " +
                        "(${Iap2MessageIds.nameOf(frame.messageId)}) body=${hexOf(frame.body)}",
                )
                if (frame.messageId == Iap2MessageIds.MFI_RESPONSE) {
                    log("iap2 DIAG ★ 变体 ${variant.label} 触发 0xaa03 签名！body=${hexOf(frame.body)}")
                    MfiLengthMemory.recordSuccess(context, receiverKey, 20)
                    gotSignature = true
                    break
                }
                if (frame.messageId == Iap2MessageIds.MFI_AUTHENTICATION_FAILED) {
                    log("iap2 DIAG 变体 ${variant.label} 收到 0xaa04 拒绝 body=${hexOf(frame.body)}")
                    break
                }
            }
            if (!anyRx && channel.isAlive) {
                log("iap2 DIAG 变体 ${variant.label} 静默（窗口内零应答）")
            }
            if (gotSignature) {
                log("iap2 DIAG ═══ 命中变体 ${variant.label}，提前结束扫描 ═══")
                return
            }
        }
        log("iap2 DIAG ═══ 扫描完毕，无变体触发 0xaa03 ═══")
    }

    @Synchronized
    private fun send(
        messageId: Int,
        vararg body: ByteArray,
    ) {
        val joined =
            when (body.size) {
                0 -> ByteArray(0)
                1 -> body[0]
                else -> body.reduce { acc, bytes -> acc + bytes }
            }
        // 重认证整段软发送：车机不认这些帧时该做的是收手等保活，而不是拆掉还活着的链路。
        if (softSending) {
            sendAwaitingWithBudget(messageId, joined, REAUTH_RETRANSMIT_LIMIT)
            return
        }
        // 越权取证 + 两条 MIB3 专用消息裁剪，统一走跨链路的单一出口。
        // 清单未到时 noteSend 直接放行，不会误裁。
        if (!AccessoryDeclaration.noteSend(messageId, "bt", log)) return
        val frame = Iap2Csm.encode(messageId, joined)
        if (!channel.sendControl(frame)) {
            throw IOException("iAP2 链路在发送 0x${messageId.toString(16)} 时关闭")
        }
        log("iap2 tx=0x${messageId.toString(16).padStart(4, '0')}")
        SessionTrace.csm(SessionTrace.Dir.TX, "bt", messageId, joined)
    }

    /** [send] 的发后不管变体：链路不因对端不 ACK 此消息而重传/死亡（见 0x4E0E）。 */
    @Synchronized
    private fun sendFireAndForget(
        messageId: Int,
        body: ByteArray,
    ) {
        if (!AccessoryDeclaration.noteSend(messageId, "bt", log)) return
        val frame = Iap2Csm.encode(messageId, body)
        if (!channel.sendControl(frame, awaitAck = false)) {
            throw IOException("iAP2 链路在发送 0x${messageId.toString(16)} 时关闭")
        }
        log("iap2 tx=0x${messageId.toString(16).padStart(4, '0')}（发后不管）")
        SessionTrace.csm(SessionTrace.Dir.TX, "bt", messageId, body, "fire-and-forget")
    }

    /**
     * [send] 的第三种变体：**等确认、有重传，但重传用尽只丢这一帧、不拆链**。
     *
     * 与 [send] 的唯一差别是重传预算（[retransmitLimit]）和到顶后的处置（丢帧 vs die）。
     * 只该给「丢了整条链就停摆、但丢了也不代表链路坏了」的帧用——目前只有 `0x4300`：
     * 车机不认它时该做的是换报文体（[noteAvailabilitySilence]），不是把 RFCOMM 拆掉重来。
     */
    @Synchronized
    private fun sendAwaitingWithBudget(
        messageId: Int,
        body: ByteArray,
        retransmitLimit: Int,
    ) {
        if (!AccessoryDeclaration.noteSend(messageId, "bt", log)) return
        val frame = Iap2Csm.encode(messageId, body)
        if (!channel.sendControl(frame, retransmitLimit = retransmitLimit, dropWhenExhausted = true)) {
            throw IOException("iAP2 链路在发送 0x${messageId.toString(16)} 时关闭")
        }
        log(
            "iap2 tx=0x${messageId.toString(16).padStart(4, '0')}（等确认，最多重传 $retransmitLimit 次；" +
                "补不上只丢这一帧，不拆链）",
        )
        SessionTrace.csm(SessionTrace.Dir.TX, "bt", messageId, body, "ack-budget=$retransmitLimit")
    }

    private fun expect(
        messageId: Int,
        deadline: Long,
    ): Iap2Csm.Frame =
        expectOrNull(messageId, deadline)
            // 带名字：只写「等待 0x1d01 超时」看不出这是「识别信息没回」，容易被误判成
            // 链路问题；写成「等待 0x1d01（IdentificationInformation）超时」才指向车机侧。
            ?: throw IOException(
                "等待 0x${messageId.toString(16).padStart(4, '0')}（${Iap2MessageIds.nameOf(messageId)}）超时",
            )

    /**
     * 同 [expect]，但超时返回 null（用于可选消息）。非预期帧进暂存区供后续消费。
     *
     * 只从 [receivedFrames] 读新帧，**不重读自己刚暂存的帧**：旧实现两者共用一个
     * 队列，非预期帧被塞回后立刻又被本函数取出，形成活锁（见 pendingFrames 注释）。
     * 目标帧若已在暂存区（早到），先从这里取，保证不漏。
     */
    private fun expectOrNull(
        messageId: Int,
        deadlineNanos: Long,
    ): Iap2Csm.Frame? {
        pendingFrames.firstOrNull { it.messageId == messageId }?.let {
            pendingFrames.remove(it)
            return it
        }
        while (true) {
            val remaining = (deadlineNanos - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) return null
            val frame = recvNewFrame(remaining)
            if (frame == null) {
                if (!channel.isAlive) return null
                continue
            }
            if (frame.messageId == messageId) return frame
            // 0xAA06 认证序列号：真 iPhone 先要序列号、拿到后再要完整证书。
            // 车机把序列号先推过来时不回一句 0xAA00，双方就都停在原地（互等）。
            if (messageId == Iap2MessageIds.MFI_CERTIFICATE &&
                frame.messageId == Iap2MessageIds.MFI_AUTH_SERIAL_NUMBER
            ) {
                if (!fullCertificateRequested) {
                    fullCertificateRequested = true
                    log(
                        "iap2 rx=0xaa06 认证序列号 bytes=${frame.body.size}" +
                            "（${frame.body.take(16).joinToString(" ") { "%02x".format(it) }}…）" +
                            "——再要一次完整证书",
                    )
                    send(Iap2MessageIds.MFI_REQUEST_CERTIFICATE)
                }
                continue
            }
            // 0x6800 StartHID：纯事件驱动就地应答 0x6801，无需在 Phase 1 阻塞空等。
            if (frame.messageId == Iap2MessageIds.START_HID) {
                respondToStartHid(frame, "等待目标帧期间")
                continue
            }
            // 等待目标帧期间到达的订阅：先回状态（否则车机 ~10s 后关控制通道），
            // 再继续等目标帧；不要塞进暂存区，催问会把它越堆越多。
            if (answerSubscription(frame)) continue
            log(
                "iap2 rx=0x${frame.messageId.toString(16).padStart(4, '0')} " +
                    "(${Iap2MessageIds.nameOf(frame.messageId)})，非预期，暂存待后续消费" +
                    " body=${hexOf(frame.body)}",
            )
            pendingFrames += frame
            if (pendingFrames.size > maxPendingFrames) {
                pendingFrames.removeFirst()
                if (!pendingOverflowLogged) {
                    pendingOverflowLogged = true
                    log("iap2 非预期帧暂存区超过 $maxPendingFrames 条——丢弃最旧的（车机订阅类消息过多）")
                }
            }
        }
    }

    private fun respondToStartHid(
        frame: Iap2Csm.Frame,
        phase: String,
    ) {
        log("iap2 rx=0x6800 start-hid bytes=${frame.body.size}（$phase——就地应答 0x6801）")
        send(
            Iap2MessageIds.DEVICE_HID_REPORT,
            Iap2Csm.u16(0, 0),
            Iap2Csm.param(1, byteArrayOf(0)),
        )
    }

    /**
     * 认证（0xAA05）及设备问候完成后，派发认证期间早到并暂存的 `0x6800 StartHID` / 各类订阅帧；
     * 若 `0xAE02 StopPowerUpdates` 已取消早到的 `0xAE00`，则不再补发 `0xAE01`。
     * 非订阅业务帧保留在 [pendingFrames] 中供后续 `expectOrNull` 正常消费。
     */
    private fun drainDeferredPostAuthFrames() {
        if (pendingFrames.isEmpty()) return
        val snapshot = pendingFrames.toList()
        pendingFrames.clear()
        var powerSubRequested = false
        for (frame in snapshot) {
            when (frame.messageId) {
                Iap2MessageIds.START_POWER_UPDATES -> powerSubRequested = true
                Iap2SubscriptionReplies.STOP_POWER_UPDATES -> {
                    powerSubRequested = false
                    log("iap2 0xae02 取消认证前早到的电源订阅")
                }
                Iap2MessageIds.START_HID -> respondToStartHid(frame, "认证前早到")
                else -> {
                    if (!answerSubscription(frame)) {
                        pendingFrames += frame
                    }
                }
            }
        }
        if (powerSubRequested) {
            answerSubscription(Iap2Csm.Frame(Iap2MessageIds.START_POWER_UPDATES, ByteArray(0)))
        }
    }

    /**
     * 通用取帧（MFi 挑战 / HID 等待 / 保活泵）：优先消费暂存的非预期帧
     * （保持到达顺序：暂存 > 新解析），再读新帧。
     */
    private fun recvFrame(timeoutMillis: Long): Iap2Csm.Frame? {
        pendingFrames.firstOrNull()?.let {
            pendingFrames.removeFirst()
            return it
        }
        return recvNewFrame(timeoutMillis)
    }

    /** 只取新帧（先已解析队列、再读 socket）；绝不返回暂存区的帧。 */
    private fun recvNewFrame(timeoutMillis: Long): Iap2Csm.Frame? {
        receivedFrames.firstOrNull()?.let {
            receivedFrames.removeFirst()
            return it
        }
        if (timeoutMillis <= 0) return null
        val bytes = channel.recvControl(timeoutMillis) ?: return null
        val frames = parser.offer(bytes)
        if (frames.isEmpty()) return null
        // 完整会话录制：原始报文（含 0x1D01 能力清单这类大包）进 session_trace.log，
        // 与 main_debug.log 的摘要行按时间戳对齐，用于事后离线分析拆链/超时。
        frames.forEach { SessionTrace.csm(SessionTrace.Dir.RX, "bt", it.messageId, it.body) }
        frames.forEachIndexed { index, frame -> if (index > 0) receivedFrames += frame }
        return frames.first()
    }

    // ---- 解析 ----

    /** 从 0x5703 解析出的热点凭据（收到后应立即绑 WiFi + 广播 _carplay-ctrl）。 */
    data class WifiConfiguration(
        val ssid: String,
        val passphrase: String,
        val channel: Int,
        val securityType: Int,
    )

    private fun parseWifiConfiguration(frame: Iap2Csm.Frame): WifiConfiguration {
        val params = Iap2Csm.parseParams(frame.body).associateBy { it.id }
        return WifiConfiguration(
            ssid = params[1]?.value?.asStringOrEmpty() ?: "",
            passphrase = params[2]?.value?.asStringOrEmpty() ?: "",
            securityType =
                params[3]
                    ?.value
                    ?.firstOrNull()
                    ?.toInt()
                    ?.and(0xFF) ?: 0,
            channel =
                params[4]
                    ?.value
                    ?.firstOrNull()
                    ?.toInt()
                    ?.and(0xFF) ?: 0,
        )
    }

    /**
     * 解析 0x4301。AP 信息有两种来源：
     *  - 已通过 0x5703 拿到（旧协议车机）→ 直接用；
     *  - 车机只在 0x4301 的无线组里给（新协议车机，如 BMW iD9）→ 从组内解析。
     *
     * 新协议无线组与 CarPlay Addendum 的 AccessoryWiFiConfigurationInformation 同构
     * （0/1=SSID/密码、2=信道、3=IP、4=安全类型），但个别实现从 1 起编号（本项目 0x5703
     * 解析即 1/2/3/4）——两种都兼容：前两个「非 IP」的 NUL 结尾字符串依次当 SSID/密码，
     * 单字节字段按取值范围归类。原始字节每次都打日志，真车实测后可直接校正。
     */
    private fun parseStartSession(
        frame: Iap2Csm.Frame,
        wifi: WifiConfiguration?,
    ): CarPlayEndpoint {
        val params = Iap2Csm.parseParams(frame.body).associateBy { it.id }
        val wirelessGroup = params[1]?.value
        val wireless = wirelessGroup?.let { Iap2Csm.parseParams(it) }
        val addresses =
            wireless
                ?.filter { it.id == 3 }
                ?.mapNotNull { param -> param.value.asStringOrEmpty()?.takeIf { it.isNotEmpty() } }
                .orEmpty()
        log(
            "iap2 0x4301 顶层参数: " +
                params.entries.joinToString(" ") { (id, param) -> "#$id(${param.value.size}B)" },
        )
        if (wireless != null) {
            log(
                "iap2 0x4301 无线组参数: " +
                    wireless.joinToString(" ") { param ->
                        "#${param.id}=" + param.value.joinToString("") { "%02x".format(it) }
                    },
            )
        }
        val fromSession = wireless?.let { parseWirelessAp(it) }
        val ap = wifi ?: fromSession
        if (wifi == null && fromSession != null) {
            log(
                "iap2 0x4301 自带 AP：ssid=${fromSession.ssid} channel=${fromSession.channel} " +
                    "security=${fromSession.securityType} psk=${if (fromSession.passphrase.isEmpty()) "(空)" else "***"}",
            )
        }
        // param 6 / 8：连接相关但此前整体未读。
        // SDKVersion 只为把「对方是哪一代实现」写进日志；
        // mutualAuth 必须单独一行：它=1 时失败点会落在 AirPlay 认证段，
        // 而表面症状是「端点全对、就是连不上」，不点名会查很久。
        val sdkVersion = CarPlayStartSessionParams.sdkVersion(params[6]?.value)
        val mutualAuth = CarPlayStartSessionParams.mutualAuth(params[8]?.value)
        if (mutualAuth) {
            log(
                "iap2 0x4301 ★ param8 mutualAuth=1——车机要求双向认证。" +
                    "本实现只做单向（0xAA00~0xAA03 由配件证明自己），" +
                    "若随后卡在 AirPlay 认证段，先怀疑这一条而不是报文格式",
            )
        } else if (params[8] != null) {
            log("iap2 0x4301 param8 mutualAuth=0——单向认证即可")
        }
        // param 4：只有 64 hex 才是静态公钥。4580 给的是 UUID，旧实现会把它
        // 一路传到配对校验里，然后在 hexToBytes 抛异常后静默变成 null ——
        // 「端点全对、配对就是过不去」就是这么来的。这里先判形态再点名。
        val param4Raw = CarPlayStartSessionParams.param4Text(params[4]?.value)
        val publicKey = CarPlayStartSessionParams.publicKey(params[4]?.value)
        if (param4Raw != null && publicKey == null) {
            val kind =
                when {
                    CarPlayStartSessionParams.UUID_PATTERN.matches(param4Raw) -> "UUID"
                    else -> "${param4Raw.length} 字符"
                }
            log(
                "iap2 0x4301 param4 = $kind（不是 64 hex 公钥）——不当静态公钥用，" +
                    "配对走 pair-setup 完整流程：${param4Raw.take(40)}",
            )
        }
        return CarPlayEndpoint(
            ssid = ap?.ssid ?: "",
            passphrase = ap?.passphrase ?: "",
            channel = ap?.channel ?: 0,
            securityType = ap?.securityType ?: 0,
            airPlayPort = params[2]?.value?.asU32() ?: 0,
            deviceIdentifier = params[3]?.value?.asStringOrEmpty(),
            publicKey = publicKey,
            sourceVersion = params[5]?.value?.asStringOrEmpty(),
            ipAddresses = addresses,
        )
    }


    private fun logIdentification(frame: Iap2Csm.Frame) {
        val params = Iap2Csm.parseParams(frame.body).associateBy { it.id }
        val name = params[0]?.value?.asStringOrEmpty()
        val model = params[1]?.value?.asStringOrEmpty()
        val manufacturer = params[2]?.value?.asStringOrEmpty()
        log("iap2 rx=0x1d01 车机身份 name=$name model=$model manufacturer=$manufacturer")
        // 参 6/7 = 车机声明「它会发送/它可接收」的消息 ID 清单。
        // 参 7（它可接收）直接告诉我们它是否认可 0x4300 —— 真车排查的关键证据。
        val sends = params[6]?.value?.asU16List()
        val receives = params[7]?.value?.asU16List()
        // 组件声明（参 12/13 语言、24 无线 CarPlay、30 导航引导显示；不含参 10 EA 组）。
        // 参数 24/30 才是「这台车支持无线 CarPlay / 能投仪表」的正式声明，
        // 旧的 logTransportComponents 读的是实车 Cinemo 抓包的 0x11/0x12/0x18 私有槽位，
        // 两者编号体系不同，别混为一谈。
        val components = AccessoryDeclaration.parseComponents(frame.body)
        AccessoryDeclaration.onIdentification(sends?.toSet(), receives?.toSet(), components, "bt")
        log(AccessoryDeclaration.describe())
        log(
            "iap2 0x1d01 组件声明：currentLanguage=${components.currentLanguage ?: "未提供"}" +
                " supportedLanguages=${components.supportedLanguages}" +
                " 无线CarPlay组件(参24)=${components.wirelessCarPlayDeclared}" +
                " ${components.wirelessCarPlayNames}" +
                " 导航显示组件(参30)=${components.navigationDisplayDeclared}" +
                " ${components.navigationDisplayNames}",
        )
        if (sends != null) {
            // 后续可选消息（0x6800/0x4301）按此清单判断是否会来，避免固定窗口空等
            Iap2CapabilityReport.report(log, "iap2 0x1d01 ", "发送清单", sends, isReceiveList = false)
            log(
                "iap2 0x1d01 可选消息声明：StartHID(0x6800)=" +
                    (accessoryDeclaresSend(Iap2MessageIds.START_HID)?.let { if (it) "会发" else "不发" } ?: "未知") +
                    " CarPlayStartSession(0x4301)=" +
                    (accessoryDeclaresSend(Iap2MessageIds.CARPLAY_START_SESSION)?.let { if (it) "会发" else "不发" } ?: "未知"),
            )
        }
        if (receives != null) {
            // 可收清单只作**参考与日志**：它能证明「车机有」，不能证明「没有」
            // （BMW iD9 的清单里没有 0x5702 → 画像判 NEW；奥迪 3315 的清单里也没有，
            //  但旧协议完好 → 画像判 UNKNOWN，照样发 0x5702）。
            // 清单已汇入 AccessoryDeclaration（跨链路共享），本地不再留第二份状态。
            // 三层输出（原始/分类/陌生 ID）+ 导航专判：MIB3 4398（CL3B）起若车机接受
            // CarPlay 导航数据，会在这里出现 0x52xx —— 那是投仪表/HUD 的唯一入口
            Iap2CapabilityReport.report(log, "iap2 0x1d01 ", "可收清单", receives, isReceiveList = true)
            if (AccessoryDeclaration.acceptsRouteGuidance() == true) {
                log(
                    "iap2 0x1d01 ★ 车机声明接受导航引导(0x52xx) → 0x5200 订阅回 0x5201" +
                        "（CarLife 有诱导时为真载荷，否则空态），并按需补推 0x5202 + 心跳",
                )
            } else if (Iap2RouteGuidance.blockedByDeclaration()) {
                log(
                    "iap2 0x1d01 ★ 车机可收清单无导航引导(0x52xx)" +
                        " → 明确不发送 0x5201/0x5202（含 0x5200 订阅应答与 10s 心跳）",
                )
            }
            // 车机画像（信号收口点）：身份 + 双清单 + 组件声明 → era/wifiGen 一行判定，
            // 依据随行——判错时从这里回溯是哪条信号误导（铁律：按能力不按品牌）
            val profile =
                ReceiverProfile.classify(
                    ReceiverProfile.Signals(
                        name = name,
                        model = model,
                        manufacturer = manufacturer,
                        sendIds = sends?.toSet(),
                        receiveIds = receives.toSet(),
                        currentLanguage = components.currentLanguage,
                        wirelessCarPlayComponent = components.wirelessCarPlayDeclared,
                        navigationDisplayComponent = components.navigationDisplayDeclared,
                    ),
                )
            log(ReceiverProfile.describe(profile))
            // 画像结论是本轮 WiFi 分派的唯一依据（见 wifiGen 字段注释）
            wifiGen = profile.wifiGen
            // 新协议车机：可收清单升格为**硬门禁**（清单之外不发，协议骨架除外）。
            // 依据见 AccessoryDeclaration 类注释第 3 条：GM/Cinemo 三台都是
            // 「ACK 完我们最后一条 → 只剩 ff550200ee10 心跳」，而奥迪走 LEGACY
            // 分支、行为逐字节不变。宽松模式仍留给老协议与清单未到的场景。
            AccessoryDeclaration.setStrictDeclaredOnly(profile.wifiGen == ReceiverProfile.WifiGen.NEW)
            if (profile.wifiGen == ReceiverProfile.WifiGen.NEW) {
                log(
                    "iap2 本轮启用严格模式：车机可收清单之外的消息一律不发（" +
                        "协议骨架 0x1D00/0x1D02/0xAA00/0xAA02/0xAA04/0xAA05/0x4300 除外）——" +
                        "清单=${receives.size} 项 " +
                        receives.sorted().joinToString(" ") { "0x%04x".format(it) },
                )
            }
            // 代际快照：这台车上一次是哪个协议档？变了就按新一代重新分派，并作废该车
            // 旧的 MFi 档位记忆——换固件（LEGACY→NEW）是真实场景，旧结论会把新一轮
            // 锁死在上代参数上（详见 protocol/ProtocolGeneration 的类注释）。
            val generationChange = ProtocolGeneration.observe(context, profile.identityKey, profile)
            if (generationChange != null) {
                log(ProtocolGeneration.describe(generationChange))
                MfiLengthMemory.forget(context, profile.identityKey)
                ProtocolAudit.record(
                    ProtocolAudit.Code.ERA_SWITCHED,
                    detail = "${generationChange.from.era}/${generationChange.from.wifiGen}" +
                        " → ${generationChange.to.era}/${generationChange.to.wifiGen}",
                )
            }
            val dispatchHint =
                if (profile.wifiGen == ReceiverProfile.WifiGen.NEW) {
                    "不发 0x5702（等 0x4301 给 AP 信息）"
                } else {
                    "发 0x5702（清单不全/未声明也发，超时降级不拆链）"
                }
            log(
                "iap2 0x1d01 协议代际：请求 WiFi 配置(0x5702)=" +
                    (
                        accessoryDeclaresReceive(Iap2MessageIds.REQUEST_ACCESSORY_WIFI_CONFIGURATION)?.let {
                            if (it) "可收" else "不收"
                        } ?: "未知"
                    ) +
                    " 回 WiFi 配置(0x5703)=" +
                    (
                        accessoryDeclaresSend(Iap2MessageIds.ACCESSORY_WIFI_CONFIGURATION)?.let {
                            if (it) "会发" else "不发"
                        } ?: "未知"
                    ) +
                    " → 本轮$dispatchHint",
            )
        }
        logTransportComponents(params)
        log("iap2 0x1d01 原始体=" + frame.body.joinToString("") { "%02x".format(it) })
    }

    /**
     * 0x1D01 参数 0x11 / 0x12 / 0x18：车机自报的「传输组件」。
     *
     * 实测 Cinemo 栈一族（别克 E2LB、凯迪拉克 CT5，两组字节逐字节相同）：
     *  - 0x11 子参 0=2 → `CinemoBTComponent`（子参 3 还带一个 `4C:92` 标识）
     *  - 0x18 子参 0=3 → `CinemoWIFIComponent`
     *  - 0x12 子参 0=1 → `CinemoHIDRemote`
     *
     * 意义：它把「蓝牙 / Wi-Fi / HID 遥控」三个传输都声明出来了，说明这套车机
     * **硬件与栈层面确实具备无线 CarPlay**，不推进只是应用层没被唤醒（对照它一条
     * 主动消息都不发）。也留了个待验证问题：0x4300 内层那个 `1` 如果是传输组件号，
     * WiFi 应为 `3` —— 现在按参考实现发 1，先记下来当下一轮实验项。
     */
    private fun logTransportComponents(params: Map<Int, Iap2Csm.Param>) {
        val parts = ArrayList<String>(COMPONENT_GROUPS.size)
        for (groupId in COMPONENT_GROUPS) {
            val value = params[groupId]?.value ?: continue
            val sub = Iap2Csm.parseParams(value).associateBy { it.id }
            val kindBytes = sub[0]?.value
            val kind =
                if (kindBytes == null) {
                    -1
                } else if (kindBytes.size >= 2) {
                    ((kindBytes[0].toInt() and 0xFF) shl 8) or (kindBytes[1].toInt() and 0xFF)
                } else {
                    kindBytes[0].toInt() and 0xFF
                }
            val name = sub[1]?.value?.asStringOrEmpty() ?: "?"
            parts += "${name}(id=$kind)"
        }
        if (parts.isNotEmpty()) log("iap2 0x1d01 传输组件：" + parts.joinToString(" / "))
    }

    /**
     * 车机自报的传输组件**名字**（`0x1D01` 参数 0x11 / 0x12 / 0x18 的子参 1）。
     *
     * 只给栈判定用（[isCinemoStack]）：拿名字而不是整段报文体做 `contains("Cinemo")`，
     * 否则「某个组件叫 CinemoHIDComponent」的宝马会被当成通用系（见该函数注释）。
     */
    private fun remainingMillis(deadlineNanos: Long): Long {
        val remaining = (deadlineNanos - System.nanoTime()) / 1_000_000L
        return remaining.coerceIn(0, 60_000L)
    }

    private fun u64Bytes(value: Long): ByteArray =
        ByteArray(8) { index ->
            (value ushr (8 * (7 - index))).toByte()
        }

    /** 设备 UUID：由蓝牙 MAC 确定性派生，跨会话稳定（车机按它标识设备）。 */
    private fun deviceUuid(): String = io.github.shaonialife.carptocar.util.DeviceIdentity.deviceUuid(bluetoothMac)

    /**
     * NUL 结尾的 CSM 字符串。**必须去掉全部尾部 NUL，不能只去一个**：
     * Audi MMI 0000 实测把无线组里的地址字段填充到定长（IPv6 后跟 22 个 NUL、
     * IPv4 后跟 4 个），只去一个会得到 `"10.174.189.1\u0000\u0000\u0000\u0000"`。
     * 这种字符串 `contains('.')` 为真、`contains(':')` 为假，能通过所有「是不是
     * IPv4」的判断，但交给 `InetSocketAddress` 就成了
     * `Unable to resolve host "10.174.189.1"`（NUL 在日志里不可见，极难看出）——
     * 2026-10-18 实测：AirPlay 配对靠 mDNS 刷新端点侥幸成功，但视频数据端口与
     * keepAlive 仍用带 NUL 的地址，双双失败，会话 10 秒后被车机拆掉。
     */
    private fun ByteArray.asStringOrEmpty(): String? {
        if (isEmpty() || last() != 0.toByte()) return null
        var end = size
        while (end > 0 && this[end - 1] == 0.toByte()) end--
        return copyOf(end).decodeToString()
    }

    private fun ByteArray.asU32(): Int =
        if (size == 4) {
            ((this[0].toInt() and 0xFF) shl 24) or
                ((this[1].toInt() and 0xFF) shl 16) or
                ((this[2].toInt() and 0xFF) shl 8) or
                (this[3].toInt() and 0xFF)
        } else {
            0
        }

    /** 参 6/7 的消息清单：大端 u16 序列（识别帧里车机声明收/发能力用）。 */
    private fun ByteArray.asU16List(): List<Int>? {
        if (size < 2 || size % 2 != 0) return null
        return (0 until size step 2).map {
            ((this[it].toInt() and 0xFF) shl 8) or (this[it + 1].toInt() and 0xFF)
        }
    }
}
