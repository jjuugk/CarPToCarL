package io.github.shaonialife.carptocar.carlife

import io.github.shaonialife.carptocar.media.NavigationDisplay
import io.github.shaonialife.carptocar.media.NavigationIcon
import io.github.shaonialife.carptocar.util.LogThrottle
import io.github.shaonialife.carptocar.video.H264Sps
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 本机 CarLife **车机端（HU）** 客户端。
 *
 * 手机上的 CarLife 引擎（`com.baidu.carlife.honor` 等）在「无线连接」态会监听 7 个
 * TCP 端口。本类从 **127.0.0.1** 连上去扮演车机，完成握手后即可收到手机推送的
 * H.264 码流——这就是「本地劫持原生 CarLife」的数据面。
 *
 * 握手顺序（2026-10-23 实机验证，缺一步都不出画面）：
 * ```
 * -> 98305 (协议 3.0)   <- 65538 match=1
 * -> 98343 (统计信息)   <- 65563/65540/65574
 * -> 98307 (HU_INFO)    <- 65574 模块状态 -> 回 98344 全部置 1
 * -> 98386 (特征配置)   (主动推，不等手机)
 * -> 98311 (视频初始化) <- 65544 手机确认编码参数
 * -> 98313 (启动推流)   <- 8240 开始推 H.264
 * 每 1s -> 131074 心跳
 * ```
 *
 * 音频走 9240（媒体）/ 9241（TTS）两条**裸字节流**：每包 12B 包头
 * `[len][timestamp][type]` + 负载，type=0x30001 是格式宣告（CarlifeMusicInit），
 * 0x30006 是裸 PCM。音频不需要车机主动请求——手机开始播放媒体就会推。
 */
class CarLifeHuClient(
    private val host: String = "127.0.0.1",
    private val log: (String) -> Unit,
    /**
     * 一节视频帧。
     *
     * @param sourceTimestampMs 引擎帧头 `[4..7]` 的毫秒时间戳，原样带过去（不做基准换算）。
     *   下游 [io.github.shaonialife.carptocar.video.VideoDeliveryGate] 用它算排队延迟。
     */
    private val onVideoFrame: (data: ByteArray, keyFrame: Boolean, sourceTimestampMs: Long) -> Unit,
    private val onVideoParams: (width: Int, height: Int, fps: Int) -> Unit = { _, _, _ -> },
    /**
     * **码流真实分辨率**（SPS 解析值）确认/变更时回调。
     *
     * 与 [onVideoParams] 的区别是硬性的：那是「跟引擎谈定的档位」，这是「引擎真正编了
     * 多大」。两者经常不等——申请 1412×654 时引擎按白名单降档实编 1280×720
     * （2026-10-29 日志实证），界面若拿协商值当码流尺寸就会显示「码流同尺寸」，
     * 与车机上看到的画面自相矛盾。这个回调只在 SPS 解析成功后才触发。
     */
    private val onStreamSize: (width: Int, height: Int) -> Unit = { _, _ -> },
    /** 手机宣告音频格式（采样率, 声道数）。 */
    private val onAudioFormat: (sampleRate: Int, channels: Int) -> Unit = { _, _ -> },
    /** 收到一包裸 PCM（16bit 交织，size 为有效字节数）。 */
    private val onAudioPcm: (pcm: ByteArray, size: Int) -> Unit = { _, _ -> },
    /** TTS 通道（9241）宣告音频格式。导航播报通常是独立的采样率/声道，与媒体分开记。 */
    private val onTtsFormat: (sampleRate: Int, channels: Int) -> Unit = { _, _ -> },
    /**
     * TTS 通道（9241）的裸 PCM —— **导航播报就走这里**。
     *
     * 2026-10-27 真机日志定谳：0x40003 带 1280B 负载 = 导航播报 PCM；旧实现把它归到
     * 「暂不处理」直接丢掉，于是「放音乐有声、开导航没声」。TTS 与媒体是两条独立流，
     * 采样率也可能不同（TTS 常见 16k 单声道），所以必须各自带格式送进发送端重采样。
     */
    private val onTtsPcm: (pcm: ByteArray, size: Int) -> Unit = { _, _ -> },
    /** 媒体通道与模块焦点事件回调（关联为单一播放周期，见 [CarLifeMediaPlayback]）。 */
    private val onMediaActivity: (activity: CarLifeMediaActivity) -> Unit = {},
    /** TTS 导航播报起停边沿回调（0x40001/0x40003 置 true，0x40002 或断链置 false）。 */
    private val onTtsGate: (active: Boolean) -> Unit = {},
    /**
     * 外部「此刻**应该**有声音」的信号（上层按音乐会话是否在播判断）。
     *
     * 只用于音频沉默看门狗 [audioSupervisor]：9240 活着但长时间零 PCM 时，必须先确认
     * 「用户确实在放东西」才值得重连——否则人只是停在桌面没开音乐，也会被当成故障反复
     * 重连，白白打断引擎的音频管道。默认 false = 永不因沉默重连（只有断链才重连）。
     */
    private val audioExpected: () -> Boolean = { false },
    /** 收到手机推送的媒体信息（歌名/歌手/封面，0x10035）。 */
    private val onMediaInfo: (info: CarLifeMediaInfo) -> Unit = {},
    /** 收到媒体播放进度（0x10036，ms，约每秒一条）。 */
    private val onMediaProgress: (progressMs: Int) -> Unit = {},
    /**
     * 收到 8.9.1 随进度下发的逐行歌词（`0x10036` 的 protobuf field 2 `mediaLyric`）。
     *
     * 老版本（8.6.8/8.8.5）没有这一项，整个回调不会被调用。上层把它合成一条
     * `CarLifeMediaInfo` 歌词行，走与 0x10035 歌词完全相同的管线（见 CarLifeHijack）。
     */
    private val onMediaLyric: (lyric: String) -> Unit = {},
    /**
     * 收到手机端导航诱导信息（0x10030 / `CarlifeNaviNextTurnInfo`）。
     *
     * 导航开始/结束/每条诱导都会走这里。解析函数自己吞异常，畸形包不会拆链。
     */
    private val onNaviNextTurn: (info: CarLifeNaviNextTurn) -> Unit = {},
    private val navigationNowPlayingEnabled: () -> Boolean = { false },
    /**
     * 控制通道意外断开（EOF/reset，非我们主动 [stop]）。
     *
     * 上层据此同步补发 iAP2 0x5201 清除帧，让车机立刻结束 HUD 引导；
     * 不再只停心跳等 DiPlay 的 30s 陈旧兜底（会留下额外 HUD 残留）。
     */
    private val onEngineDisconnected: () -> Unit = {},
    /**
     * 引擎是否处于**语音会话**（`语音(4)` 模块从 0 变非 0，以及反向）。
     *
     * 这是「0x68008 `0x21` 到底有没有被引擎接住」的同一份证据，也是上层唯一能拿到的
     * 「手机正在收音/正在跟用户说话」的信源——CarPlay 的 `Speech` 应用态要靠它上报
     * （见 [io.github.shaonialife.carptocar.session.AppStateReporter]）。
     *
     * 只在**边沿**回调：模块状态是周期上报的，每次变化都回调会把上层刷爆。
     */
    private val onVoiceSession: (active: Boolean) -> Unit = {},
    private val connectTimeoutMs: Int = 3_000,
    /**
     * 向 CarLife 引擎申请的编码帧率（98311 的 fps 字段）。
     *
     * 实际值由上层 [CarLifeHijack] 传入（默认 30）；这里的 30 只是构造兜底。
     * 引擎确认时回它自己实际跑的值（见 MD_VIDEO_ENC_INIT），申请值只是「想要的档位」——
     * 2026-12-02 实车证实真实帧率由手机端虚拟屏档位决定，申请 60 不会生效。
     */
    private val requestedFps: Int = 30,
    /**
     * 98386 特征配置里的 CONNECT_TYPE **初始值**。默认 5 = Wi-Fi 局域网。
     *
     * 引擎会按连接类型选编码档位（实测 5 恒定 20fps），改这个值可以试出更高档位。
     * 开启 [connectTypeProbe] 后它会被轮换逻辑覆盖，所以这里必须是构造期快照
     * （类体内的 [connectType] 才是运行期可变的当前值）。
     */
    initialConnectType: Int = 5,
    /**
     * 98386 featureConfig 里的 `MEDIA_SAMPLE_RATE`（引擎媒体 PCM 采样率宣告）。
     *
     * `1` → 引擎输出 48k，其它值 → 44.1k；null = 不下发这一项（保持旧行为）。
     * 该字段只是引擎的**默认值**，引擎持久化偏好 `is48k` 一旦写过就会覆盖它。
     * 由 [io.github.shaonialife.carptocar.carplay.media.audio.AudioRatePreference] 设置映射而来。
     */
    private val mediaSampleRate: Int? = null,
    /**
     * 帧率变更命令的探测 id 列表。
     *
     * 手机端 `VideoMsgHandler.handleMessage` 里确实有 `VIDEO_ENCODER_FRAME_RATE_CHANGE`
     * 分支（解析 `CarlifeVideoFrameRate{1:fps}`，判定 `3 <= fps <= 30`，成功后回
     * `sendChangeDone`），但**协议命令号没有硬编码在 dex 里**，只能实测反推。
     * 这里做成可配置，靠偏好 `fps_probe_ids` 改候选，不必反复重编译。
     */
    private val probeIds: IntArray = CarLifeProtocol.FRAME_RATE_PROBE_IDS,
    /**
     * 向 CarLife 引擎申请的**初始**编码分辨率（98311 的 width/height 字段）。
     *
     * 这是车机（HU）告诉手机引擎「我的屏幕多大」的唯一通道，而且引擎**只在创建编码器
     * 之前才认**：编码器起来后再改申请值，引擎只回一个确认值、实际编码尺寸不动
     * （2026-11-04 奥迪 3810：申请 1412×654@60，回 1280×720@20，重发多少次都是 720p）。
     *
     * 默认 1280×720 是引擎白名单内的通用档（非标尺寸会 `reset2Default` 降回 720p，
     * 逆向 `VideoResolution.getResolution` 实证）。真实车机画布由
     * [io.github.shaonialife.carptocar.carlife.CarLifeHijack] 从「上次连过的车机」缓存里
     * 取来传进来——因为 CarLife 端口先开、AirPlay `/info` 后到，等知道了画布再申请已经晚了。
     */
    private val initialWidth: Int = 1280,
    private val initialHeight: Int = 720,
    /**
     * 98311 的 `needAdapterScreen`（字段 9）：请引擎在「车机画面比例 ≠ 编码比例」时做
     * 等比适配而不是拉伸。默认 true——车机屏几乎都不是 16:9（奥迪 MIB3 是 21:9）。
     *
     * 2026-12-02 曾试改默认 false（截图说"无外框安全区时 false 防 OPPO 坐标漂移"），
     * 但本项目 saveArea 构造后恒为 null（没有任何赋值路径），改成 false 等于所有车机
     * 都关掉等比适配，会让 21:9 车机画面拉伸——这是功能退化，故回滚为 true。
     * 若将来 saveArea 真正接通（/info 的 safeArea），再按有无安全区动态决定。
     */
    private val needAdapterScreen: Boolean = true,
    /**
     * 98311 的 `saveArea`（字段 4~7）：车机安全区 [宽, 高, x, y]，来自 AirPlay /info 的
     * `viewAreas[].safeArea`。厂商适配层据此算最终编码分辨率。
     */
    private val saveArea: IntArray? = null,
    /** 98311 的 `drawUIOutsideSafeArea`（字段 8）。 */
    private val drawUIOutsideSafeArea: Boolean = false,
    /**
     * 开启 CONNECT_TYPE 探测：当引擎回显的确认尺寸 ≠ 我们申请的尺寸（即被降档）时，
     * 自动换下一个 CONNECT_TYPE（重发 98386 + 98311）再试，直到命中或试完 1~8。
     *
     * 为什么用「一次会话内自动轮换」而不是「每次连接手动换一个」：用户没法为了一次
     * 实验反复上下车。而这类降档场景（奥迪 1412×654 → 1280×720）本来就没画面，
     * 轮换期间黑一下不损失任何体验；反过来只要某轮确认值等于申请值，立刻停手。
     *
     * **正常车机不受影响**：第一轮就满足「确认 = 申请」，探测当场结束。
     */
    private val connectTypeProbe: Boolean = false,
    /** 探测结论（每轮一行 + 最后一行汇总），供上层写盘/打日志。 */
    private val onProbeResult: (String) -> Unit = {},
    /**
     * 首轮初始化顺序：**先 98386、等引擎确认，再发第一条 98311**。
     *
     * 2026-11-04 日志实证这是「能不能拿到 1412×654」的唯一分水岭：
     * - 13:18:52.8 引擎先接受 98386（DISABLE_RESOLUTION_OPTION=1 分辨率直通），
     *   1.2s 后第一条 98311 才带 1412×654 → **引擎原样接受 1412x654@60**，
     *   码流真实分辨率 1412x654，出帧正常；
     * - 13:09 / 11:20 / 13:35 三次会话，第一条 98311 都抢在 98386 **之前**
     *   （热更新路径 300ms 就发）→ 引擎当场按白名单定档 1280×720，
     *   之后不管再补几次 98386 + 98311，65544 一律回 1280×720（会话内已定档）。
     *
     * 也就是说：`DISABLE_RESOLUTION_OPTION` 必须**赶在引擎第一次建编码器之前**生效，
     * 否则就是个摆设。这条开关默认开着，出问题可在偏好 `carlife_ordered_init` 关掉复原。
     */
    private val orderedInit: Boolean = true,
    /**
     * 会话稳定后的「二次初始化」（默认开）。
     *
     * 2026-11-04 13:48 实测：有序初始化让 65544 **原样回了 1412x656@60**，可 SPS 仍是
     * `1280x720`——因为那条 98311 到得比引擎建编码器还早，引擎只把参数记成了「申请值」，
     * 真正编出来的还是它自己的默认档。而 13:18 那次（引擎已经在跑、编码器存在）发同样
     * 一条 98311，SPS 就真的变成 1412x654 了。
     *
     * 所以这里在首帧之后补一次：等会话稳定 → 98386 → 等确认 → 98311 强制重发，
     * 让引擎在「已有编码器」的状态下重建一次。只做一次，避免把引擎打进反复重建。
     */
    private val settleReinit: Boolean = true,
    /**
     * OPPO / ColorOS 兼容模式（仅由 [CarLifeHijack] 在检测到 OPPO 设备时传 true）：
     * 启用 4.0 起协议阶梯、空包保活、PAUSE+START 逼 I 帧、OPPO 特征配置等适配。
     * false 时所有行为与官方荣耀 / 百度引擎路径逐字节一致。
     */
    private val oppoMode: Boolean = false,
    private val monotonicMillis: () -> Long = { android.os.SystemClock.uptimeMillis() },
    private val connectSocket: ((Int) -> Socket)? = null,
) {

    private val running = AtomicBoolean(false)
    private val sockets = ConcurrentHashMap<Int, Socket>()
    private var cmdOut: OutputStream? = null

    @Volatile
    private var touchOut: OutputStream? = null

    /** AMcar 车机麦桥：9242 的独立写通道（默认不开，行为与改造前一致）。 */
    @Volatile
    private var micSocket: java.net.Socket? = null

    @Volatile
    private var micOut: OutputStream? = null

    /** 写通道是否复用了视频那条 9242 连接（复用时关通道只丢引用，不 close socket）。 */
    @Volatile
    private var micSharedWithVideo = false

    /**
     * 打开 VR(9242) 的上行写通道（车机麦 PCM 的 `0x58001`）。
     *
     * **必须复用视频那条 9242 连接**，不能再新开一条。2026-11-30 实测定谳：
     * 单独 `openPortSocket(9242)` 建第二条只写不读的连接时，TCP 建得起来、
     * `0x58001` 也写得出去，但引擎一律不处理——14 秒 PCM、本机麦 RMS 300~1500
     * （明显有人说话），引擎零反应，还按 3~20 秒自己结束语音态。
     * 引擎按「一条 9242 会话」认人，第二条连接它只发不收。
     */
    @Synchronized
    fun openMicOutput(): OutputStream? {
        micOut?.let { return it }
        if (!running.get()) return null
        val shared = sockets[CarLifeProtocol.PORT_VR]
        val socket =
            shared
                ?: runCatching { openPortSocket(CarLifeProtocol.PORT_VR) }
                    .onFailure { log("CARLIFE-VOICE: 9242 写通道连接失败 - ${it.message}") }
                    .getOrNull()
                ?: return null
        micSocket = socket
        micSharedWithVideo = shared != null
        micOut =
            runCatching { socket.getOutputStream() }
                .onFailure { if (!micSharedWithVideo) runCatching { socket.close() } }
                .getOrNull()
        if (micOut != null) {
            log("CARLIFE-VOICE: 9242 上行写通道已接入（${if (micSharedWithVideo) "复用视频连接" else "独占新连接"}）")
        }
        return micOut
    }

    /**
     * 关闭 9242 写通道；不碰读通道与其他端口。
     *
     * 复用视频连接时**只放弃输出流引用，绝不 close**——`Socket.getOutputStream().close()`
     * 会把整条 socket 关掉，视频会跟着断（表现为周期性黑屏 1~3 秒）。
     */
    @Synchronized
    fun closeMicOutput() {
        if (!micSharedWithVideo) {
            runCatching { micOut?.close() }
            runCatching { micSocket?.close() }
        }
        micOut = null
        micSocket = null
        micSharedWithVideo = false
    }

    @Volatile
    private var lastTouchReconnectAt = 0L

    /**
     * 低频诊断日志的限流。
     *
     * 「媒体进度」每秒一条、「媒体信息解析为空」每次媒体变化一条——前者在进程被系统
     * 冻结再解冻时会把积压的几百条一次吐出（2026-10-30 日志里 0.5 秒刷了 100+ 行），
     * 把真正要看的那几行挤没。这两类信息对定位问题价值很低，限流后每周转一圈即可。
     */
    private val progressLog = LogThrottle(10_000L)

    /** 0x10036 歌词行的提示限频：歌词正常每秒一行，不挡会刷屏。 */
    private val lyricProgressLog = LogThrottle(10_000L)
    private val emptyMediaLog = LogThrottle(5_000L)
    /** 导航诱导每秒多拍，日志限流 10 秒一行；回调本身不受限流影响。 */
    private val naviLog = LogThrottle(10_000L)
    private val hudSubscription = CarLifeHudSubscription(::send)
    internal val navigationDisplay = NavigationDisplay()

    /** 命令帧写锁：心跳线程、握手线程与视频看门狗会并发下发，必须串行写同一条 socket。 */
    private val writeLock = Any()

    /** 车机 GPS 上次下发时刻（节流用；NMEA 本来就 ~1Hz，不必更密）。 */
    private var lastCarGpsAt = 0L

    /** 车机 GPS 已下发条数（首几条与周期性日志用）。 */
    private var carGpsSent = 0

    @Volatile
    private var versionMatched = false

    /**
     * 视频通道（9242）是否已失效。
     *
     * 实测（2026-10-24 12:38:48）CarLife 引擎冷启动时 7 个端口**全部 accept**，但
     * 视频/媒体/TTS 三条会在 accept 后立刻被引擎 reset——TCP 连接是通的，socket
     * 却已经死了，于是握手成功、`fps` 永远是 0。控制通道不会因它关闭，所以必须
     * 由看门狗单独把视频通道重连起来（否则整轮空转）。
     */
    @Volatile
    private var videoDead = false

    /** 最近一次收到视频帧的时刻（elapsedRealtime）。 */
    @Volatile
    private var lastFrameAt = 0L

    /**
     * [OPPO] 最近一次「引擎还在跑」的证据时刻（uptimeMillis）——任何 12B 包都算，含空包。
     * 12 字节空包是编码器 `dequeueInputBuffer(50000)` 超时产物，证明引擎活着只是丢帧。
     */
    @Volatile
    private var lastEngineTickAt = 0L

    /** [OPPO] 引擎自报「我在后台」的空包数（`[11] == 2`）。 */
    @Volatile
    var backgroundPacketCount = 0L
        private set

    /** [OPPO] 编码器背压丢帧计数（`[11] == 1`）。 */
    @Volatile
    var encoderBusyDrops = 0L
        private set

    /** [OPPO] 空包日志限流。 */
    private val emptyFrameLog = LogThrottle(10_000L)

    /** [OPPO] 引擎最近一次自报「已切后台」，收到真实视频帧即清零。 */
    @Volatile
    var engineBackgrounded = false
        private set

    /** [OPPO] 引擎距上一次「还在跑」的证据过去了多久（ms）。引擎真死时才会一直涨。 */
    fun engineIdleMillis(): Long {
        val at = lastEngineTickAt
        if (at == 0L) return Long.MAX_VALUE
        return android.os.SystemClock.uptimeMillis() - at
    }

    /**
     * 音频通道（9240 媒体 / 9241 TTS）的运行状态。
     *
     * 为什么需要（2026-11-01 日志 090105 定谳）：WiFi 入网会把荣耀 CarLife 引擎重启，
     * 视频/媒体/TTS 三条数据 socket 同时 `Connection reset`。视频有视频看门狗会自动重连，
     * 音频链路**一条都没有**——于是出现「画面早就有了，音乐要等 88 秒才出声」：
     * 那 88 秒里 9240 其实是死的，一直干等到引擎自己重新推流才恢复。
     */
    private class AudioChannel(
        val port: Int,
        /** 日志里的通道名（「媒体」/「TTS」）。 */
        val label: String,
        val isTts: Boolean,
    ) {
        /** 读线程已退出（socket 不可用），需要重连。 */
        @Volatile
        var dead = false

        /**
         * 连接代次：每次（重新）挂读线程 +1。
         *
         * 旧读线程被 `close()` 后一定走 finally，若它无条件把 [dead] 置 true，会把刚接上的
         * 新通道判死，形成「重连 → 秒判死 → 再重连」的死循环。读线程只在自己这一代仍是最新
         * 时才允许置死。
         */
        @Volatile
        var generation = 0

        /** 最近一次收到 PCM 的时刻（elapsedRealtime）。 */
        @Volatile
        var lastPcmAt = 0L

        /** 本次连接建立的时刻（沉默判定从这里的宽限期起算）。 */
        @Volatile
        var openedAt = 0L

        /**
         * 引擎已宣告过音频格式。
         *
         * 重连后**必须保留**：新读线程若以为没宣告过，会给上层报一个 48kHz 立体声兜底值，
         * 把真实的 44.1kHz 覆盖掉，声音会变调。
         */
        @Volatile
        var announced = false

        /** TTS 通道已宣告的采样率 / 声道（0 = 未宣告）。 */
        @Volatile
        var rate = 0

        @Volatile
        var channels = 1

        /** 因「沉默」触发的重连次数（收到 PCM 后清零）。 */
        @Volatile
        var silentReopens = 0

        /** 下一次允许因沉默重连的时刻（退避）。 */
        @Volatile
        var nextSilentAt = 0L

        /** 因断链触发的重连次数（诊断用）。 */
        @Volatile
        var linkReopens = 0

        /** 已记录过的开停信号类型（重连后不重复刷屏）。 */
        val controlLogged = HashSet<Int>()

        /** TTS 通道当前是否处于活跃播报期（边沿上报用）。 */
        @Volatile
        var playbackActive = false
    }

    private val mediaChan = AudioChannel(CarLifeProtocol.PORT_MEDIA, "媒体", isTts = false)
    private val ttsChan = AudioChannel(CarLifeProtocol.PORT_TTS, "TTS", isTts = true)

    /**
     * 引擎音频是否处于「活跃」态（0x30004 恢复置位，0x30002/0x30003 停止清位）。
     *
     * 沉默看门狗的参考信号之一：引擎刚恢复播放却一直没有 PCM，或上层确认音乐正在播放时才允许沉默重连。
     */
    @Volatile
    private var engineAudioActive = false

    /** 已收到的视频帧总数（诊断用）。 */
    @Volatile
    var videoFrameCount: Long = 0
        private set

    /** 视频已连上但迟迟不出帧时，重新下发编码初始化的次数（防止无限重试）。 */
    @Volatile
    private var reinitCount = 0
    private var encoderInitPending = false
    private var pendingEncoderForce = false

    /** [OPPO] 连续「PAUSE+START 逼 I 帧」却没救回画面的次数。来帧即清零。 */
    @Volatile
    private var idrRescueStreak = 0

    /**
     * 98311 被「等 98386 确认」门禁压下时开始等待的时刻（`monotonicMillis()`）。
     *
     * 必须有超时逃生：视频口重连后的 [restartEncoding] 会重新 `pushFeatureConfig()`，
     * 把 `featureConfigAcked` 清回 false。若这台引擎不回 65570（正是会黑屏的那一类），
     * 98311 只会一直挂在 pending 上，连无帧看门狗的每次重发都只是再压一次 pending，
     * 于是「握手成功、socket 也在，但引擎永不出帧」。见 [shouldEscapePendingEncoderInit]。
     */
    private var encoderInitPendingSince = 0L

    /** 最近一次**真正发出**的 98311 尺寸签名（`宽x高@帧率`），配合 [sendEncoderInit] 去重。 */
    private var lastEncInitSig: String? = null

    /** 最近一次发出 98311 的时刻（[android.os.SystemClock.uptimeMillis]）。 */
    private var lastEncInitAt = 0L

    /**
     * 我们向引擎**申请**的编码分辨率（98311 的 width/height 字段）。
     *
     * 与 [videoWidth]/[videoHeight]（引擎 65544 回显的确认值）分开存：申请值是「想要多少」，
     * 回显值是「引擎说它给多少」，两者在降档时不等（申请 1972×520 实编 1280×720）。
     * 分开存还有个诊断价值：日志里 `申请 … / 确认 …` 一眼看出引擎是否降档，从而判断
     * 车机黑屏是「画布不对」还是「码流不对」。
     */
    @Volatile
    private var requestedWidth = initialWidth.coerceAtLeast(320)

    @Volatile
    private var requestedHeight = initialHeight.coerceAtLeast(180)

    /** 引擎 65544 回显的**确认编码值**（初始 = 申请值，之后只由回显覆盖）。 */
    @Volatile
    private var videoWidth = initialWidth.coerceAtLeast(320)

    @Volatile
    private var videoHeight = initialHeight.coerceAtLeast(180)

    @Volatile
    private var videoFps = requestedFps.coerceIn(15, 60)

    /** 98386 当前生效的 CONNECT_TYPE：默认取构造值，探测开启时会被轮换改掉。 */
    @Volatile
    private var connectType = initialConnectType.coerceIn(1, 8)

    /**
     * 本次会话的首条 98311 是否已经发出（[orderedInit] 的闸门）。
     *
     * 未发出之前，[setRequestedResolution] **只更新申请值、不立刻重发**——否则那条
     * 300ms 抢跑的热更新会赶在 98386 确认前把引擎的档位定死（见 [orderedInit] 注释）。
     */
    @Volatile
    private var firstInitSent = false

    /**
     * 本次会话是否已因「二次 98311 被弹回旧尺寸」做过一次干净重连。
     * 每会话只做一次——防止引擎持续拒绝时陷入「重连→又被弹回→再重连」死循环。
     * [start] 时复位。
     */
    private var renegotiateTried = false

    /** 正在执行会话内干净重连：cmdReader 的 finally 见此标志不回调上层「引擎断开」。 */
    @Volatile
    private var internalReconnecting = false

    /**
     * 二次 98311（settleReinit）是否已发出。只有它之后的 65544 回显才可能是
     * 「被弹回旧尺寸」——首条 98311 后引擎按白名单降档是正常行为，不能误判。
     */
    @Volatile
    private var settleReinitSent = false

    /** closeAll 的重入保护：cmdReader finally 与 cleanReconnect 可能同时调 stop。 */
    private val closeGuard = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 有序初始化等待的「98386 已被接受」经验信号（65570，见 [CarLifeProtocol.MD_FEATURE_CONFIG_DONE]
     * 的反编译更正：官方引擎并不回线上 ACK，这里只是同窗口可观测信号 + 统一超时逃生）。
     */
    @Volatile
    private var featureConfigAcked = false

    /**
     * 本会话是否已经为 98386 等满 [ORDERED_ACK_WAIT_MS] 仍没收到确认——「超时逃生」。
     *
     * 为什么必须有：1.2.51 的 PR#25 给首轮 98311 加了「featureConfigAcked 才准发」的门禁，
     * 但有的**手机侧** CarLife 引擎（历史实车场景记录为宝马 MGU-81 那轮连接；
     * 本地回环劫持接的是同一台手机里的引擎，不是车机里的引擎）**从不发那条经验信号**，
     * featureConfigAcked 永远 false → 98311 被永久拦住 → 引擎永不出首帧 → 车机黑屏判「连不上」。
     * 1.2.50 没有这个门禁所以能出画面。
     *
     * 语义是会话级「这台引擎已证明不回 ACK」：一旦置位，本会话内所有 98311 都不再等确认，
     * 包括无帧看门狗的 resendEncInit、视频口重连的 restartEncoding（它们会 pushFeatureConfig
     * 把 featureConfigAcked 重新置 false，所以逃生标志不能跟着重置）。正常车 2s 内回确认，
     * 这个标志保持 false，防抢跑语义完全不变。连接断开时清零。
     */
    @Volatile
    private var encoderInitAckTimedOut = false

    /** 二次初始化是否已经排过（每条会话只做一次）。 */
    private val settleReinitStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    // ---- CONNECT_TYPE 探测状态 ----

    /** 剩余待试的 CONNECT_TYPE（首元素永远是「当前值」，由 [probeCandidates] 生成）。 */
    private var probeQueue: IntArray = IntArray(0)

    /** 每轮结果：`CONNECT_TYPE → 确认尺寸字符串`（LinkedHashMap 保持试的顺序）。 */
    private val probeResults = LinkedHashMap<Int, String>()

    /** 探测已结束（命中 / 试完 / 会话结束）。结束后不再轮换。 */
    @Volatile
    private var probeFinished = true

    /** 已排了一次轮换任务，防止 65544 连来时排多条（会把 connectType 连跳几个）。 */
    private val probePending = AtomicBoolean(false)

    /** 已记录过的未知音频包类型（避免刷屏）。 */
    private val audioUnknownTypes = HashSet<Int>()

    /** 已记录过的未处理控制消息 id（避免刷屏）。 */
    private val unknownLogged = HashSet<Int>()

    /** 引擎请求/结束使用车机麦克风（0x10024 / 0x10023）。默认无消费者，行为与改造前一致。 */
    @Volatile
    var onCarMicRequest: ((Boolean) -> Unit)? = null

    /** 「引擎要求内容加密」这轮是否已经报过（每轮一条，见 [CarLifeProtocol.MD_ENCRYPT_SETUP]）。 */
    private val encryptSetupLogged = AtomicBoolean(false)

    /**
     * 上一次引擎上报的模块状态（65574）。
     *
     * 只在**变化时**打一行：这个包每次模块切换都会来，原样转发 98344 就够了，
     * 但「语音模块（4）有没有从 0 变 1」是判断 `0x68008 0x21` 有没有被引擎接住的
     * 唯一现成证据——以前这里一句日志都没有，于是「按了键但什么都没发生」既分不清
     * 是车机没发、我们没发、还是引擎不理，只能靠猜。
     */
    private var lastModuleStatus: List<Pair<Int, Int>>? = null

    /** 上一次上报给上层的「引擎在语音会话里」状态（边沿检测用）。 */
    private var voiceSessionActive = false

    /**
     * 从 SPS 解析出的**码流真实分辨率**（0 = 还没解析到）。
     *
     * 触摸坐标必须以它为基准：`98311` 申请值、`65544` 回包值都只是「谈好的档位」，
     * 引擎可能按白名单降档编码（申请 1412×654 实际仍编 1280×720），拿谈好的值做缩放
     * 会让车机点哪儿都偏。
     */
    @Volatile
    private var streamWidth = 0

    @Volatile
    private var streamHeight = 0

    val isRunning: Boolean get() = running.get()

    /**
     * 引擎 **65544 回显的确认编码档位**。
     *
     * 语义是「引擎说它会给多少」，但**不等于码流真实尺寸**：引擎会把非白名单申请降档
     * （申请 1972×520 回 1280×720），也可能沿用上一轮编码器而回一个已过时的值
     * （2026-11-04 奥迪 3810：回 1280×720，SPS 却是 1412×654）。所以它只作诊断与
     * 兜底用——VideoConfig 声明的画布以**车机画布**为准（`VideoSender.canvasSize`），
     * 码流真实尺寸以 SPS 为准（[videoSize]）。
     */
    val negotiatedSize: Pair<Int, Int> get() = videoWidth to videoHeight

    /**
     * 触摸坐标映射基准：优先 SPS 真实值，其次协商档位。
     *
     * **只给触摸用**。视频声明绝不能换成 SPS 值——车机是按自己画布建解码器/surface 的，
     * 声明跟码流走会让画布对不上（2026-10-25 真机复测已证明会出画面异常，已回滚）。
     */
    val videoSize: Pair<Int, Int>
        get() {
            val sw = streamWidth
            val sh = streamHeight
            return if (sw > 0 && sh > 0) sw to sh else videoWidth to videoHeight
        }

    /** 当前视频分辨率是否已由 SPS 确认（诊断用）。 */
    val videoSizeConfirmed: Boolean get() = streamWidth > 0 && streamHeight > 0

    /**
     * 用**会话缓存下来的 SPS** 预置触摸基准。
     *
     * 引擎只在那一个 IDR 里带 SPS，若本客户端是在它之后才接上的（重连/晚启动），
     * 光靠后续码流可能很久都解析不到 SPS，触摸就会一直用协商档位当基准。
     * 这时用上层缓存的 SPS 立刻校准，触摸从第一下就是准的。
     */
    fun seedSps(annexB: ByteArray) {
        if (streamWidth > 0) return
        val sps = H264Sps.parseAnnexB(annexB) ?: return
        if (!isPlausibleSize(sps.first, sps.second)) return
        streamWidth = sps.first
        streamHeight = sps.second
        log("CARLIFE: 触摸基准取自缓存 SPS ${sps.first}x${sps.second}")
        onStreamSize(sps.first, sps.second)
    }

    /** 已收到的音频包计数（诊断用）。 */
    @Volatile
    var audioPacketCount: Long = 0
        private set

    /** 连接并开始握手。阻塞不超过 [connectTimeoutMs] × 端口数，需在后台线程调用。 */
    fun start(): Boolean = start(internal = false)

    /**
     * @param internal true = 由 [cleanReconnectOnce] 发起的会话内重连，
     *   不复位 [renegotiateTried]（否则被弹回时无限重连）。
     */
    private fun start(internal: Boolean): Boolean {
        if (running.get()) return true
        log("CARLIFE: 连接本机车机端口 $host …")
        for (port in PORTS) {
            try {
                sockets[port] = openPortSocket(port)
            } catch (error: Exception) {
                log("CARLIFE: 端口 $port 连接失败 - ${error.message}")
            }
        }
        val cmd = sockets[CarLifeProtocol.PORT_CMD]
        if (cmd == null) {
            log("CARLIFE: 控制端口未连通，CarLife 可能不在「无线连接」态")
            closeAll()
            return false
        }
        cmdOut = cmd.getOutputStream()
        touchOut = sockets[CarLifeProtocol.PORT_TOUCH]?.getOutputStream()
        running.set(true)
        measuredFpsPeak = 0.0 // 帧率防误降：每会话从零重新测
        lastFrameAt = monotonicMillis()
        // 首轮有序初始化的闸门：每条新会话都要从「98386 还没确认、首条 98311 还没发」开始。
        firstInitSent = false
        settleReinitSent = false
        // 会话内干净重连也走这里：旧会话压着没发出去的 98311 不能带进新会话，
        // 否则新握手刚清掉 featureConfigAcked 就被旧 pending 挡住，再演一次永久不出帧。
        encoderInitPending = false
        pendingEncoderForce = false
        encoderInitPendingSince = 0L
        closeGuard.set(false)
        if (!internal) renegotiateTried = false // 会话内重连不复位，防死循环
        featureConfigAcked = false
        encoderInitAckTimedOut = false
        settleReinitStarted.set(false)
        encryptSetupLogged.set(false)
        // CONNECT_TYPE 探测：只在开启时复位成「待探测」，否则保持已完成态（不会被触发）。
        probeResults.clear()
        probeQueue = if (connectTypeProbe) probeCandidates(connectType) else IntArray(0)
        probeFinished = !connectTypeProbe
        probePending.set(false)
        if (connectTypeProbe) {
            log(
                "CARLIFE: [探测] 已开启——若引擎降档就自动轮换 CONNECT_TYPE（" +
                    probeQueue.joinToString(",") + "）",
            )
        }
        startTouchWorker()

        startReader("carlife-cmd") { cmdReader(cmd.getInputStream()) }
        sockets[CarLifeProtocol.PORT_VIDEO]?.let { video ->
            startReader("carlife-video") { videoReader(video.getInputStream(), video) }
        }
        // 音频：媒体（9240）/ TTS（9241）各挂一条读线程，挂上即为沉默判定的宽限起点
        sockets[CarLifeProtocol.PORT_MEDIA]?.let { openAudio(mediaChan, it) }
        sockets[CarLifeProtocol.PORT_TTS]?.let { openAudio(ttsChan, it) }
        startReader("carlife-heartbeat") { heartbeatLoop() }
        // 视频通道看门狗：冷启动期被引擎 reset、或中途断链时自动重连并重发编码初始化。
        startReader("carlife-video-dog") { videoSupervisor() }
        // 音频通道看门狗：补上「断链后没人管」的窟窿（画面早就有、声音却要等 88 秒的真因）
        startReader("carlife-audio-dog") { audioSupervisor() }

        return sendVersionNegotiation()
    }

    fun stop() {
        running.set(false)
        navigationDisplay.clear()
        touchLock.lock()
        try {
            touchQueue.clear()
            touchReady.signalAll()
        } finally {
            touchLock.unlock()
        }
        closeAll()
        // 会话停了就不可能还在语音里：必须显式收尾，否则上层会一直报 Speech
        // （车机于是永远不把自己的音源放回来）。
        if (voiceSessionActive) {
            voiceSessionActive = false
            onVoiceSession(false)
        }
    }

    // ---- 触控回传（车机 → 手机）----

    fun touchDown(x: Int, y: Int) = enqueueTouch(CarLifeProtocol.TOUCH_DOWN, x, y)

    fun touchMove(x: Int, y: Int) = enqueueTouch(CarLifeProtocol.TOUCH_MOVE, x, y)

    fun touchUp(x: Int, y: Int) = enqueueTouch(CarLifeProtocol.TOUCH_UP, x, y)

    /**
     * 复合动作（0x68001）：`action` 为原始 MotionEvent 动作码，指针索引在 action 的高字节。
     * 双指手势用它——单点消息的负载只有 x/y，无法表达「哪根手指」。
     */
    fun touchAction(
        action: Int,
        x: Int,
        y: Int,
    ) = enqueueTouch(CarLifeProtocol.TOUCH_ACTION, x, y, action)

    /**
     * 触摸下发队列。
     *
     * 为什么不在调用线程上直接写 socket：CarLife 引擎处理触摸是**串行**的，
     * 慢的时候一条事件要几百毫秒才消费完，`write` 随之阻塞。如果直接写，
     * 车机端每 16ms 的触摸回调就会被这条慢 socket 拖住，事件在本地越堆越多，
     * 表现为「拖一下松手，画面半天才动；再点就没反应了」。
     *
     * 策略：
     * - 单 worker 线程按序写，DOWN/UP 绝不丢（否则会留下按住不放的幽灵触点）；
     * - MOVE 只保留最新一条（手指位置天然是「最后的值才有效」），
     *   引擎消费不过来时自动合并，不做无意义的排队；
     * - 队列总长有上限，超了从最老的 MOVE 开始丢，仍保留 DOWN/UP。
     */
    /**
     * touch 队列里的「裸帧」事件：`[0]=serviceType`，`[1]=payload`。
     *
     * 硬键 0x68008 与触摸同属 touch 通道（9340），必须走同一条 carlife-touch 线程串行写，
     * 否则会与触摸帧并发写坏同一个 OutputStream。这里用单独的队列，在 worker 里优先取。
     */
    private data class RawTouchFrame(val serviceType: Int, val payload: ByteArray)
    private val rawTouchQueue = ArrayDeque<RawTouchFrame>()

    private val touchQueue = ArrayDeque<IntArray>()

    private val touchLock = java.util.concurrent.locks.ReentrantLock()

    private val touchReady = touchLock.newCondition()

    @Volatile
    private var touchWorker: Thread? = null

    private fun enqueueTouch(
        serviceType: Int,
        x: Int,
        y: Int,
        action: Int = -1,
    ) {
        if (!running.get()) return
        // 只做安全范围约束，**不按视频分辨率（SPS/协商档位）钳位**：
        // 触摸坐标的域是「车机 display 坐标」，引擎自己乘 getTouchXOffset() 换算到手机屏。
        // 以前按 videoSize 钳位，码流 1280×720 而车机画布 1412×654 时，右侧 132 像素
        // 的点击会被压到 x=1279（整块区域变成同一个点），拖到右侧也拖不动。
        val px = x.coerceIn(0, TOUCH_COORD_MAX)
        val py = y.coerceIn(0, TOUCH_COORD_MAX)
        touchLock.lock()
        try {
            if (!running.get()) return
            if (isMoveEvent(serviceType, action)) {
                // 队尾已是 MOVE：直接覆盖坐标，等价于「只发最新位置」。
                val last = touchQueue.lastOrNull()
                if (last != null && isMoveEvent(last[0], last[3])) {
                    last[1] = px
                    last[2] = py
                    return
                }
            }
            if (touchQueue.size >= TOUCH_QUEUE_MAX) {
                val removable = touchQueue.indexOfFirst { isMoveEvent(it[0], it[3]) }
                if (removable >= 0) touchQueue.removeAt(removable) else return
            }
            touchQueue.addLast(intArrayOf(serviceType, px, py, action))
            touchReady.signalAll()
        } finally {
            touchLock.unlock()
        }
    }

    /**
     * 把一条裸报文入队到 touch 通道（硬键 0x68008 专用）。
     *
     * 与 [enqueueTouch] 同一把锁、同一条 worker，保证和触摸帧串行写出、不会写坏帧。
     * 队列上限小、满了丢最旧——旋钮快转时丢几格硬键远好过堵住整个 touch 通道。
     */
    private fun enqueueRawTouch(serviceType: Int, payload: ByteArray): Boolean {
        if (!running.get()) return false
        touchLock.lock()
        try {
            if (!running.get()) return false
            if (rawTouchQueue.size >= TOUCH_QUEUE_MAX) rawTouchQueue.removeFirst()
            rawTouchQueue.addLast(RawTouchFrame(serviceType, payload))
            touchReady.signalAll()
        } finally {
            touchLock.unlock()
        }
        return true
    }

    /** 是不是「可合并的移动事件」：单点 MOVE，或复合动作里的 ACTION_MOVE。 */
    private fun isMoveEvent(
        serviceType: Int,
        action: Int,
    ): Boolean =
        serviceType == CarLifeProtocol.TOUCH_MOVE ||
            (serviceType == CarLifeProtocol.TOUCH_ACTION && action >= 0 && (action and 0xFF) == CarLifeProtocol.TouchAction.MOVE)

    private fun startTouchWorker() {
        if (touchWorker?.isAlive == true) return
        val worker = Thread({
            while (running.get()) {
                var event: IntArray? = null
                var raw: RawTouchFrame? = null
                touchLock.lock()
                try {
                    // 硬键裸帧优先：它是一次性的语义事件，排在连续 MOVE 后面会被队列上限丢掉。
                    if (touchQueue.isEmpty() && rawTouchQueue.isEmpty()) {
                        touchReady.await(400, java.util.concurrent.TimeUnit.MILLISECONDS)
                    }
                    if (rawTouchQueue.isNotEmpty()) {
                        raw = rawTouchQueue.removeFirst()
                    } else if (touchQueue.isNotEmpty()) {
                        event = touchQueue.removeFirst()
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } finally {
                    touchLock.unlock()
                }
                if (!running.get()) break
                if (raw != null) {
                    sendRawTouchFrame(raw.serviceType, raw.payload)
                } else if (event != null) {
                    sendTouch(event[0], event[1], event[2], event[3])
                }
            }
        }, "carlife-touch").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
        }
        touchWorker = worker
        worker.start()
    }

    /**
     * 触控走 9340，但用的是**控制帧格式**（8B 头）而不是视频那种 12B 流格式——
     * 手机端把这条 socket 当 ConnectSocket 读，按 CarlifeCmdMessage 解。
     */
    private fun sendTouch(
        serviceType: Int,
        x: Int,
        y: Int,
        action: Int,
    ) {
        val px = x.coerceIn(0, TOUCH_COORD_MAX)
        val py = y.coerceIn(0, TOUCH_COORD_MAX)
        // 复合动作（0x68001）的负载是 CarlifeTouchAction{action,x,y}，
        // 单点消息（0x68002/3/4）的负载是 CarlifeTouchSinglePoint{x,y}——两者不能混用。
        val payload =
            if (serviceType == CarLifeProtocol.TOUCH_ACTION) {
                CarLifeProtocol.touchAction(action, px, py)
            } else {
                CarLifeProtocol.touchPoint(px, py)
            }
        val frame = CarLifeProtocol.packCommand(serviceType, payload)
        sentTouchCount++
        val current = touchOut ?: reopenTouch()
        if (current != null && writeTouchBytes(current, frame)) return
        val reopened = reopenTouch(force = true)
        if (reopened != null && writeTouchBytes(reopened, frame)) return
        touchWriteFailures++
        if (touchWriteFailures == 1 || touchWriteFailures % 50 == 0) {
            log("CARLIFE: 触摸写入失败 $touchWriteFailures 次（通道可能已断）")
        }
    }

    /**
     * 在 touch worker 线程里写一条裸控制帧（硬键 0x68008）。
     *
     * 帧格式与 [sendTouch] 相同（packCommand 的 8B 头），只是负载由调用方给。
     * 重连策略照抄 [sendTouch]——touch 通道断了就强制重连一次。
     */
    private fun sendRawTouchFrame(serviceType: Int, payload: ByteArray) {
        val frame = CarLifeProtocol.packCommand(serviceType, payload)
        val current = touchOut ?: reopenTouch()
        if (current != null && writeTouchBytes(current, frame)) return
        val reopened = reopenTouch(force = true)
        if (reopened != null && writeTouchBytes(reopened, frame)) return
        touchWriteFailures++
        if (touchWriteFailures == 1 || touchWriteFailures % 50 == 0) {
            log("CARLIFE: 硬键写入 touch 通道失败 $touchWriteFailures 次")
        }
    }

    private fun openPortSocket(port: Int): Socket {
        val custom = connectSocket
        if (custom != null) return custom(port)
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            return socket
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        }
    }

    private fun writeTouchBytes(
        out: OutputStream,
        frame: ByteArray,
    ): Boolean =
        runCatching {
            out.write(frame)
            out.flush()
        }.onFailure {
            if (touchOut === out) touchOut = null
            runCatching { sockets.remove(CarLifeProtocol.PORT_TOUCH)?.close() }
        }.isSuccess

    private fun reopenTouch(force: Boolean = false): OutputStream? {
        if (!running.get()) return null
        val now = monotonicMillis()
        if (!force && lastTouchReconnectAt != 0L && now - lastTouchReconnectAt < TOUCH_RECONNECT_COOLDOWN_MS) {
            return null
        }
        if (force && lastTouchReconnectAt != 0L && now - lastTouchReconnectAt < TOUCH_FORCE_RETRY_MIN_MS) {
            return null
        }
        lastTouchReconnectAt = now
        runCatching { sockets.remove(CarLifeProtocol.PORT_TOUCH)?.close() }
        return try {
            val socket = openPortSocket(CarLifeProtocol.PORT_TOUCH)
            if (!running.get()) {
                runCatching { socket.close() }
                return null
            }
            val out = socket.getOutputStream()
            sockets[CarLifeProtocol.PORT_TOUCH] = socket
            touchOut = out
            log("CARLIFE: 触控通道已重连（${CarLifeProtocol.PORT_TOUCH}）")
            out
        } catch (_: Exception) {
            touchOut = null
            null
        }
    }

    /** 已下发的触摸报文条数（诊断：确认车机事件真的写进了通道）。 */
    @Volatile
    var sentTouchCount = 0
        private set

    @Volatile
    private var touchWriteFailures = 0

    // ---- 握手 ----

    /**
     * 版本协商：按 [CarLifeProtocol.PROTOCOL_VERSION_LADDER] 逐级尝试
     * （3.2 → 3.0 → 2.0 → 1.0），某档收到 65538(MD_VERSION_MATCH) 即锁定该版本。
     *
     * 每档发 3 次、每次等 1.2s（约 3.6s），全阶梯封顶 15s。
     * 首选 3.2 拿 res_accuracy / 新车机宽屏分支，不回就退兼容档——
     * 比固定 3.2 更能适配"只认老版本"的手机引擎。全程明文，无加密开销。
     */
    private fun sendVersionNegotiation(): Boolean {
        val deadline = System.currentTimeMillis() + 15_000
        for ((major, minor) in CarLifeProtocol.protocolVersionLadder(oppoMode)) {
            if (!running.get() || versionMatched) break
            if (System.currentTimeMillis() >= deadline) break
            log("CARLIFE: 版本协商尝试 ${major}.${minor}")
            repeat(3) {
                if (!running.get() || versionMatched) return@repeat
                send(CarLifeProtocol.HU_PROTOCOL_VERSION, CarLifeProtocol.protocolVersion(major, minor))
                var waited = 0
                while (waited < 1_200 && !versionMatched && running.get()) {
                    Thread.sleep(100)
                    waited += 100
                }
            }
            if (versionMatched) {
                log("CARLIFE: 版本匹配成功（协议 $major.$minor）")
                return true
            }
            log("CARLIFE: 协议 $major.$minor 未匹配，降级下一档")
        }
        if (!versionMatched) {
            log(
                if (oppoMode) "CARLIFE: 全阶梯（4.0/3.2/3.0/2.0/1.0）15s 内均未匹配，放弃本次连接"
                else "CARLIFE: 全阶梯（3.2/3.0/2.0/1.0）15s 内均未匹配，放弃本次连接",
            )
            stop()
            return false
        }
        return true
    }

    private fun cmdReader(input: InputStream) {
        val data = DataInputStream(input)
        try {
            while (running.get()) {
                val header = ByteArray(8)
                data.readFully(header)
                val length = ((header[0].toInt() and 0xFF) shl 8) or (header[1].toInt() and 0xFF)
                val serviceType = readU32(header, 4)
                val payload = ByteArray(length)
                if (length > 0) data.readFully(payload)
                handleMessage(serviceType, payload)
            }
        } catch (error: Exception) {
            if (running.get()) log("CARLIFE: 控制通道断开 - ${error.message}")
        } finally {
            // 先判断再 stop()：主动 stop() 时 running 已 false，不能再回调上层清 HUD，
            // 否则正常会话退役也会被当成「引擎断开」，把车机导航误清。
            // internalReconnecting：会话内干净重连导致的读线程退出，同样不算真断链。
            val unexpected = running.get() && !internalReconnecting
            stop()
            if (unexpected) runCatching { onEngineDisconnected() }
        }
    }

    private fun handleMessage(serviceType: Int, payload: ByteArray) {
        when (serviceType) {
            CarLifeProtocol.MD_VERSION_MATCH -> {
                versionMatched = true
                flushPendingEncoderInit()
                send(CarLifeProtocol.HU_STATISTICS, CarLifeProtocol.statisticsInfo(oppoMode))
            }

            CarLifeProtocol.MD_INFO -> {
                log("CARLIFE: 收到手机设备信息（${payload.size}B）")
                // display 报**车机画布**（requested），不是引擎回显值（video）。
                // 用 video 的坏处：引擎一旦把 1412×654 降档成 1280×720，回显值就变成 720p，
                // 我们再把 720p 当「车机屏幕尺寸」告诉引擎，等于给它一个自我确认的错前提
                // （而且这条 HU_INFO 比 AirPlay /info 更早到，首轮尤其关键）。
                send(
                    CarLifeProtocol.HU_INFO,
                    CarLifeProtocol.deviceInfo("${requestedWidth}x$requestedHeight", oppoMode = oppoMode),
                )
                // 关键：车机必须主动推进，不能等手机下发鉴权
                Thread {
                    if (orderedInit) {
                        // 有条序：等版本匹配 → 98386 → 等确认 → 首条 98311。
                        // 每一步都可能因为会话结束而放弃，所以处处检查 running。
                        var waited = 0
                        while (!versionMatched && running.get() && waited < ORDERED_VERSION_WAIT_MS) {
                            Thread.sleep(50)
                            waited += 50
                        }
                        if (!running.get()) return@Thread
                        pushFeatureConfig(logIt = true)
                        var ackWaited = 0
                        while (!featureConfigAcked && running.get() && ackWaited < ORDERED_ACK_WAIT_MS) {
                            Thread.sleep(50)
                            ackWaited += 50
                        }
                        if (!running.get()) return@Thread
                        if (!featureConfigAcked) {
                            // 等满窗口仍无 ACK：认定这台引擎不回 98386，逃生放行首轮 98311。
                            // 否则门禁会永久拦住 98311，引擎永不出帧（1.2.51~1.2.53 的黑屏根因）。
                            encoderInitAckTimedOut = true
                            log(
                                "CARLIFE: 98386 在 ${ORDERED_ACK_WAIT_MS}ms 内未确认——" +
                                    "超时逃生，按 1.2.50 照常发首轮 98311（等不到确认，不能永远不发）",
                            )
                        } else {
                            log("CARLIFE: 98386 已确认 ${ackWaited}ms —— 现在发首轮 98311（分辨率为直通档）")
                        }
                        if (firstInitSent) {
                            // 视频通道看门狗在冷启动期常常先一步重连并下发（它自己也是
                            // 98386→98311 的顺序），这里就别再补一发——重复的 98311
                            // 会把引擎确认帧率打到 20fps（实测 4/4）。
                            log("CARLIFE: 首条 98311 已由待决/看门狗路径发出——本次不重复下发")
                            return@Thread
                        }
                        log("CARLIFE: 主动推送首轮 98311 视频编码初始化 ${requestedWidth}x$requestedHeight@$videoFps")
                        sendEncoderInit(force = true)
                        return@Thread
                    }
                    Thread.sleep(1200)
                    log(
                        "CARLIFE: 主动推送 98386 特征配置（CONNECT_TYPE=$connectType，" +
                            "I 帧间隔=${CarLifeProtocol.I_FRAME_INTERVAL_DEFAULT} 帧，" +
                            "DISABLE_RESOLUTION_OPTION=1 分辨率直通，CONTENT_ENCRYPTION=0 不加密，MEDIA_LYRIC_SUPPORT=1 歌词" +
                                (mediaSampleRate?.let { "，MEDIA_SAMPLE_RATE=$it（${if (it == 1) "48k" else "44.1k"}）" } ?: "") + "）",
                    )
                    send(CarLifeProtocol.HU_FEATURE_CONFIG, CarLifeProtocol.featureConfig(connectType, mediaSampleRate = mediaSampleRate, oppoMode = oppoMode))
                    Thread.sleep(1200)
                    log("CARLIFE: 主动推送 98311 视频编码初始化 ${requestedWidth}x$requestedHeight@$videoFps")
                    sendEncoderInit()
                }.apply { isDaemon = true }.start()
            }

            CarLifeProtocol.MD_MIC_RECOGNITION, CarLifeProtocol.MD_MIC_END -> {
                // 小爱用「车机麦克风」时才会发；上层默认没有消费者，这里只记一行。
                val active = serviceType == CarLifeProtocol.MD_MIC_RECOGNITION
                log(
                    "CARLIFE-VOICE: 识别状态 active=$active（AMcar 车机麦桥" +
                        if (onCarMicRequest == null) "未启用，仅上报）" else "已接线）",
                )
                onCarMicRequest?.invoke(active)
            }

            CarLifeProtocol.MD_MODULE_STATUS -> {
                val modules = CarLifeProtocol.parseModuleStatus(payload)
                if (modules.isEmpty()) return
                modules.firstOrNull { it.first == CarLifeProtocol.Module.MUSIC }?.let { music ->
                    // 模块状态包可能是增量上报：未出现 MUSIC 不代表释放焦点。
                    when (music.second) {
                        0 -> onMediaActivity(CarLifeMediaActivity.FOCUS_RELEASED)
                        1 -> onMediaActivity(CarLifeMediaActivity.FOCUS_GAINED)
                    }
                }
                if (modules != lastModuleStatus) {
                    val before = lastModuleStatus.orEmpty().toMap()
                    lastModuleStatus = modules
                    log(
                        "CARLIFE: 引擎模块状态 " +
                            modules.joinToString(" ") {
                                "${CarLifeProtocol.Module.name(it.first)}=${it.second}"
                            },
                    )
                    // 语音模块单独点名：这是「语音键到底有没有被引擎接住」的判据。
                    val vr = modules.firstOrNull { it.first == CarLifeProtocol.Module.VR }
                    if (vr != null && before[CarLifeProtocol.Module.VR] != vr.second) {
                        log(
                            if (vr.second == 0) {
                                "CARLIFE: 语音模块=0——引擎当前没有语音会话（连接初期也会出现；若刚发过 0x21 仍未翻 1，才说明硬键被引擎判无效）"
                            } else {
                                "CARLIFE: 语音模块=${vr.second}——引擎已进入语音态（0x68008 0x21 生效）"
                            },
                        )
                    }
                    // 增量模块包可能不含 VR：缺失时保持原状态，连接断开由 stop() 统一收尾。
                    val voiceNow = vr?.let { it.second != 0 } ?: voiceSessionActive
                    if (voiceNow != voiceSessionActive) {
                        voiceSessionActive = voiceNow
                        onVoiceSession(voiceNow)
                    }
                }
                // module 4（语音）/ 6（麦克风）上报 0 是「当前没有语音会话 / 用手机麦」的
                // 真实状态，不能再回 98344 把它强行置 1——那等于压着引擎的语音态。
                // 对齐 AuDiCar CarLifeVoiceProtocol.modulesToEnable()，其余模块不变。
                val toEnable = CarLifeProtocol.modulesToEnable(modules)
                if (toEnable.isNotEmpty()) {
                    send(
                        CarLifeProtocol.HU_MODULE_CONTROL,
                        CarLifeProtocol.moduleControl(toEnable),
                    )
                }
            }

            CarLifeProtocol.MD_VIDEO_ENC_INIT -> {
                // CarlifeVideoEncoderInfo: field1 width, field2 height, field3 fps
                val info = readEncoderInfo(payload)
                if (info != null) {
                    videoWidth = info.first.coerceAtLeast(1)
                    videoHeight = info.second.coerceAtLeast(1)
                    // fps 字段缺失/为 0 时保留我们申请的值，别被清零成 1fps。
                    if (info.third > 0) videoFps = info.third
                    onVideoParams(videoWidth, videoHeight, videoFps)
                }
                log(
                    "CARLIFE: 手机确认编码参数 ${videoWidth}x$videoHeight@$videoFps" +
                        "（申请 ${requestedWidth}x$requestedHeight@$requestedFps），启动推流",
                )
                send(CarLifeProtocol.VIDEO_ENC_START, ByteArray(0))
                requestHigherFrameRate()
                onEncoderConfirmed()
                // 2026-12-02：仅当**二次 98311**（settleReinit）后被引擎快速弹回旧尺寸时，
                // 才做一次仅 CarLife 侧的干净重连。首条 98311 的白名单降档是正常行为
                // （实测 108ms 就回 1280×720），绝不能误判成弹回——否则每次连接都白重连一次。
                val justSent = lastEncInitAt > 0 && monotonicMillis() - lastEncInitAt < 1_000L
                val bounced = videoWidth != requestedWidth || videoHeight != requestedHeight
                if (settleReinitSent && justSent && bounced && !renegotiateTried) {
                    renegotiateTried = true
                    internalReconnecting = true // 让读线程 finally 不误报「引擎断开」
                    log(
                        "CARLIFE: 二次 98311 被弹回 ${videoWidth}x$videoHeight" +
                            "（申请 ${requestedWidth}x$requestedHeight）——执行仅 CarLife 侧干净重连",
                    )
                    cleanReconnectOnce()
                    return
                }
                scheduleSettleReinit()
            }

            CarLifeProtocol.MD_VIDEO_FRAME_RATE_DONE -> {
                log("CARLIFE: 引擎已接受帧率变更（回包 ${payload.size}B）")
            }

            CarLifeProtocol.MD_FEATURE_CONFIG_DONE -> {
                featureConfigAcked = true
                flushPendingEncoderInit()
                log("CARLIFE: 收到 65570（唤醒录音），按经验信号认定 98386 已被读走（CONNECT_TYPE=$connectType）")
            }

            CarLifeProtocol.MD_MEDIA_INFO -> {
                // 手机 CarLife 内置播放器开始播放时主动推送的媒体信息（歌名/歌手/封面）
                val infos = CarLifeProtocol.parseMediaInfoList(payload)
                if (infos.isEmpty()) {
                    // 每次媒体变化都会来一包，解析不出内容时对排查无帮助——限流 5 秒。
                    // 但只说「解析为空」永远查不出格式差异，带上头 32B：真机 7368B 的
                    // 包（大概率带封面大图）究竟是复合 TLV、另一套 ID 还是加密分片，
                    // 一眼就能看出来，不必再让用户导两份日志猜。
                    if (emptyMediaLog.allow("media-info-empty")) {
                        val head = payload.take(32).joinToString(" ") { "%02x".format(it) }
                        log(
                            "CARLIFE: 收到媒体信息（${payload.size}B）但解析为空 head=$head" +
                                "（同类提示 5 秒最多一行）",
                        )
                    }
                    return
                }
                infos.forEach { info ->
                    // 歌词行也要打出来（带标记）：日志里能直接看出「歌词通道到底通没通」，
                    // 否则只能靠 artist 里那个诡异的 "<专辑>-" 前缀去猜。
                    val lyric = LyricLines.isLyricLine(info)
                    log(
                        "CARLIFE: 媒体信息${if (lyric) "（歌词行）" else ""} song=${info.song} " +
                            "artist=${info.artist} album=${info.album} dur=${info.duration}ms " +
                            "mode=${info.mode} art=${info.albumArt?.size ?: 0}B",
                    )
                    onMediaInfo(info)
                }
            }

            CarLifeProtocol.MD_MEDIA_PROGRESS -> {
                // 媒体进度（protobuf field1 varint 或裸 u32，两种形态 + 合理性校验）。
                // 旧实现按裸 u32 直读，把 protobuf tag 0x08 当最高位 → 实车日志读到
                // 1.4～1.5 亿 ms（≈40 小时）；按 varint 解回来是逐拍 +10 秒的正常进度。
                // 限流 10 秒只管日志；进度本身每条都要交给上层（每秒补推 0x5001）。
                val detail = CarLifeProtocol.parseMediaProgressDetail(payload)
                if (detail.progressMs == null) {
                    if (progressLog.allow("media-progress")) {
                        val head = payload.take(8).joinToString(" ") { "%02x".format(it) }
                        log("CARLIFE: 媒体进度解析失败 head=$head（同类提示 10 秒最多一行）")
                    }
                } else {
                    onMediaProgress(detail.progressMs)
                    if (progressLog.allow("media-progress")) {
                        log("CARLIFE: 媒体进度 ${detail.progressMs}ms（同类提示 10 秒最多一行）")
                    }
                }
                // 8.9.1 把逐行歌词塞进了这条报文的 field 2；老版本没有这一项。
                // 只有通道开关拨到 8.9.1 才读这一项——老通道下 0x10036 里即便有
                // 杂散字节也不解析成歌词，行为与上游原版逐字节一致（歌词仍走 0x10035）。
                // 日志限频与进度共用：歌词每 1 秒来一行，不设闸会刷屏。
                if (CarLifeLyricChannelOption.enabled891 && detail.lyric != null) {
                    if (lyricProgressLog.allow("media-lyric-progress")) {
                        log("CARLIFE: 收到 0x10036 歌词行「${detail.lyric}」（8.9.1 新通道）")
                    }
                    onMediaLyric(detail.lyric)
                }
            }

            CarLifeHudProtocol.SUBSCRIBE_DONE -> {
                hudSubscription.receive(payload)
            }

            CarLifeProtocol.MD_NAVI_NEXT_TURN -> {
                if (navigationNowPlayingEnabled()) {
                    val turn = CarLifeHudProtocol.turn(payload)
                    if (turn != null) {
                        val request = synchronized(navigationDisplay) {
                            if (running.get() && navigationNowPlayingEnabled()) navigationDisplay.receive(turn) else null
                        }
                        if (request != null) NavigationIcon.prepare(navigationDisplay, request)
                    }
                }
                // 手机导航诱导（转向/路名/距离）。只在第一条与解析失败时限流打日志：
                // 诱导每秒多拍，逐条刷会把 0x10035 歌名和握手日志全挤掉。
                val info = CarLifeNaviGuide.parse(payload)
                if (info == null) {
                    if (naviLog.allow("next-turn-parse")) {
                        val head = payload.take(32).joinToString(" ") { "%02x".format(it) }
                        log("CARLIFE: 导航诱导解析失败（${payload.size}B）head=$head（10 秒最多一行）")
                    }
                } else {
                    if (naviLog.allow("next-turn")) {
                        log(
                            "CARLIFE: 导航诱导 action=${info.action}" +
                                " raw=${info.rawNextTurn} → ${CarLifeNaviGuide.label(info.nextTurn)}" +
                                " icon=${info.nextTurn} road=${info.roadName}" +
                                " remain=${info.remainDistance}m total=${info.totalDistance}m（10 秒最多一行）",
                        )
                    }
                    onNaviNextTurn(info)
                }
            }

            in CarLifeProtocol.MD_IGNORED_IDS -> {
                // 0 字节状态广播，无需回应也不必记录
            }

            CarLifeProtocol.VIDEO_ENC_DONE -> {
                sendEncoderInit()
            }

            CarLifeProtocol.MD_ENCRYPT_SETUP -> {
                // 引擎要求内容加密（RSA/AES）握手。我们不实现密钥协商，收到它几乎等于
                // 「这轮会话 20 秒后会被引擎拆掉 + 媒体音频永远不推」。默认已不下发
                // CONTENT_ENCRYPTION，这一行是万一又被打开的判据（每轮只说一次）。
                if (encryptSetupLogged.compareAndSet(false, true)) {
                    val head = payload.take(32).joinToString(" ") { "%02x".format(it) }
                    log(
                        "CARLIFE: ⚠ 引擎要求内容加密握手 0x1006a (EncryptSetup) ${payload.size}B head=$head" +
                            "——本实现没有 RSA/AES 密钥协商；实测带上 CONTENT_ENCRYPTION=1 时，" +
                            "引擎约 20 秒后拆掉整条会话、CarLife+ 重启且媒体音频不再推流",
                    )
                }
            }

            else -> {
                if (unknownLogged.add(serviceType)) {
                    log("CARLIFE: 未处理的消息 id=$serviceType (0x%x) ${payload.size}B".format(serviceType))
                }
            }
        }
    }

    // ---- CONNECT_TYPE 探测 ----

    /**
     * 收到 65544（引擎确认编码参数）后调用。
     *
     * 判据只用一件事：**确认值 == 申请值**。相等说明这一档没被降档，探测到此为止；
     * 不等就换下一个 CONNECT_TYPE 重问。不依赖车机画布、不依赖外部时序，自洽。
     */
    private fun onEncoderConfirmed() {
        if (!connectTypeProbe || probeFinished) return
        if (probeQueue.isEmpty()) probeQueue = probeCandidates(connectType)
        val confirmed = "${videoWidth}x$videoHeight"
        probeResults[connectType] = confirmed
        if (confirmed == "${requestedWidth}x$requestedHeight") {
            finishProbe("命中")
            return
        }
        scheduleNextProbe()
    }

    /**
     * 排一次「换 CONNECT_TYPE 再问一遍」的任务。
     *
     * 等待时间必须大于 [ENCODER_INIT_DEDUPE_MS]（5s）：探测要重发 98311，而重发会被
     * 自己的去重窗挡掉——这也是为什么这里用 [forceEncoderInit] 而不是 [sendEncoderInit]。
     */
    private fun scheduleNextProbe() {
        if (!probePending.compareAndSet(false, true)) return
        Thread {
            try {
                Thread.sleep(PROBE_SETTLE_MS)
                if (!running.get() || probeFinished) return@Thread
                val next = nextProbeType()
                if (next == null) {
                    finishProbe("全部试完")
                    return@Thread
                }
                connectType = next
                log("CARLIFE: [探测] 换 CONNECT_TYPE=$next 重问（已试 ${probeResults.size} 档）")
                pushFeatureConfig()
                // 等引擎消化特征配置再问尺寸：实测 98386 → 65570 约 0.7s，留足余量。
                Thread.sleep(PROBE_AFTER_FEATURE_MS)
                if (!running.get() || probeFinished) return@Thread
                // **必须在 forceEncoderInit 之前放开 pending**：65544 可能几十毫秒就回来，
                // 那时 onEncoderConfirmed 要立刻排下一轮；如果 pending 还压着，探测链就断在
                // 这一档上（表现为「日志只试了 2 档就停」）。
                probePending.set(false)
                forceEncoderInit()
                // 兜底：引擎某些档位干脆不回 65544，那就没人来驱动下一步了。
                Thread.sleep(PROBE_REPLY_TIMEOUT_MS)
                if (!running.get() || probeFinished) return@Thread
                if (!probeResults.containsKey(next)) {
                    probeResults[next] = "无回包"
                    finishProbe("引擎无回包")
                }
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                log("CARLIFE: [探测] 轮换失败 - ${error.message}")
            } finally {
                probePending.set(false)
            }
        }.apply {
            isDaemon = true
            name = "carlife-ct-probe"
        }.start()
    }

    /** 取下一个还没试过的档位；试完返回 null。 */
    private fun nextProbeType(): Int? =
        probeQueue.firstOrNull { !probeResults.containsKey(it) }

    /**
     * 结束探测并交结论。
     *
     * 「全部试完」时把 CONNECT_TYPE 复位成默认 5——否则会话会停在最后一个试验档（8）上，
     * 而那是个没人验证过的值。
     */
    private fun finishProbe(reason: String) {
        if (probeFinished) return
        probeFinished = true
        val tried = probeQueue.joinToString(", ") { type ->
            "$type→${probeResults[type] ?: "未试"}"
        }
        val verdict = if (reason == "命中") {
            "命中 CONNECT_TYPE=$connectType（确认 ${videoWidth}x$videoHeight）"
        } else {
            "没有任何一档能给出 ${requestedWidth}x$requestedHeight"
        }
        onProbeResult("$verdict｜$reason｜$tried")
        if (reason != "命中" && connectType != PROBE_DEFAULT_TYPE) {
            connectType = PROBE_DEFAULT_TYPE
            runCatching {
                send(CarLifeProtocol.HU_FEATURE_CONFIG, CarLifeProtocol.featureConfig(connectType, mediaSampleRate = mediaSampleRate, oppoMode = oppoMode))
            }
            log("CARLIFE: [探测] 已复位 CONNECT_TYPE=$connectType")
        }
    }

    /** 绕开 [sendEncoderInit] 的 5s 去重窗——探测必须能立刻重问。 */
    @Synchronized
    private fun forceEncoderInit() {
        sendEncoderInit(force = true)
    }

    /** 实测帧率峰值（videoReader 每 5s 更新）；0 = 还没测到。 */
    @Volatile
    private var measuredFpsPeak = 0.0

    /**
     * 帧率变更：仅在**实测确认卡死 20fps** 时才用 98316 拉升到 30，不再无条件申请 60。
     *
     * 2026-12-02 防误降（截图需求第④条）：
     * - 旧逻辑无条件发 98316 fps=60；但手机端 `VideoMsgHandler.changeFrameRate` 只收 3..30，
     *   申请 60 直接被丢（连 65549 都不回）。更糟的是某些实现收到未 ACK 会补发 fps=30，
     *   把 vivo/OPPO/小米/荣耀车联宿主从 60 踹回 30。
     * - 新逻辑：先等一个 5s 实测窗口（videoReader 已在统计），
     *   · 实测峰值 >23.5fps（手机已给 30/60）→ 什么都不发，绝不踹回去；
     *   · 实测峰值在 [15, 23.5]（确认卡死 20）→ 才发 98316 fps=30（协议接受的上限）；
     *   · 峰值 0（无帧）→ 不发，避免雪上加霜。
     * - 只做一次，不因"未 ACK"反复补发。
     */
    private fun requestHigherFrameRate() {
        Thread {
            try {
                // 等 videoReader 攒够一个完整 5s 窗口再决策
                Thread.sleep(5_500)
                if (!running.get()) return@Thread
                val peak = measuredFpsPeak
                if (peak <= 0.0) {
                    log("CARLIFE: [帧率防误降] 暂无实测帧（peak=0），不申请变更")
                    return@Thread
                }
                if (peak > 23.5) {
                    log("CARLIFE: [帧率防误降] 实测峰值 %.1ffps（>23.5，手机已给 30/60 档）——不申请，避免踹回".format(peak))
                    return@Thread
                }
                if (peak < 15.0) {
                    log("CARLIFE: [帧率防误降] 实测峰值 %.1ffps（<15，非典型 20fps 卡死）——不申请".format(peak))
                    return@Thread
                }
                // 确认卡死 20fps：申请 30（协议接受的上限，不发注定被丢的 60）
                val target = 30
                log("CARLIFE: [帧率防误降] 实测峰值 %.1ffps（确认卡死 20 档）——申请 98316 fps=$target".format(peak))
                for (id in probeIds) {
                    if (!running.get()) return@Thread
                    send(id, CarLifeProtocol.videoFrameRate(target))
                    Thread.sleep(1_200)
                }
            } catch (_: InterruptedException) {
            }
        }.apply {
            isDaemon = true
            name = "carlife-fps-guard"
        }.start()
    }

    // ---- 视频接收 ----

    /**
     * 读 9242。[owner] 是这条线程负责的 socket：退出时只有它**仍是当前 socket** 才允许
     * 置 `videoDead`。
     *
     * 为什么需要这个判断：`reopenVideo()` 先关旧 socket、再连新的、再把 `videoDead`
     * 清零；若旧读线程此刻还卡在 `onVideoFrame`（socket 写入）里，它的 `finally` 会在
     * 清零**之后**把标志又置回 true —— 看门狗下一轮就会把刚建好的健康 socket 关掉、
     * 重连并 `restartEncoding()`，表现为画面周期性黑屏 1~3 秒。音频侧早就用
     * generation 做了同样的事（见 `openAudio`），视频侧一直漏着。
     */
    private fun videoReader(
        input: InputStream,
        owner: Socket? = null,
    ) {
        val data = DataInputStream(input)
        // 实测帧率窗口：每 5 秒统计一次，回答「98311 声明 60 到底有没有让引擎真的吐 60 帧」。
        var windowStart = android.os.SystemClock.uptimeMillis()
        var windowFrames = 0L
        try {
            while (running.get()) {
                val header = ByteArray(12)
                data.readFully(header)
                val length = readU32(header, 0)
                if (length < 0 || length > MAX_VIDEO_FRAME) {
                    log("CARLIFE: 视频帧长度异常（$length），放弃该通道")
                    break
                }
                // 帧头 [4..7] 是引擎给的毫秒时间戳（[8..11] 是包类型），此前一直被丢掉。
                // 按无符号读：若是 currentTimeMillis 量级，当 Int 读会变成负数。
                val sourceTimestampMs = readU32(header, 4).toLong() and 0xFFFF_FFFFL
                if (length <= 0) {
                    if (oppoMode) {
                        // [OPPO] 12B 空包：[11]==2 后台 / 否则编码器背压丢帧；都证明引擎还活着。
                        val now = android.os.SystemClock.uptimeMillis()
                        lastEngineTickAt = now
                        if ((header[11].toInt() and 0xFF) == 2) {
                            backgroundPacketCount++
                            engineBackgrounded = true
                            if (emptyFrameLog.allow("bg")) {
                                log(
                                    "CARLIFE: 引擎报「已切后台」空包（累计 $backgroundPacketCount）——" +
                                        "Car+ 界面不在前台，不可能出画",
                                )
                            }
                        } else {
                            encoderBusyDrops++
                            if (emptyFrameLog.allow("busy")) {
                                log(
                                    "CARLIFE: 编码器背压丢帧 $encoderBusyDrops 次" +
                                        "（引擎活着，输入缓冲 50ms 内不够用；不是画面帧）",
                                )
                            }
                        }
                    }
                    continue
                }
                val payload = ByteArray(length)
                data.readFully(payload)
                videoFrameCount++
                lastFrameAt = android.os.SystemClock.uptimeMillis()
                if (oppoMode) {
                    lastEngineTickAt = lastFrameAt
                    if (engineBackgrounded) engineBackgrounded = false
                    idrRescueStreak = 0
                }
                reinitCount = 0
                windowFrames++
                // 关键帧里带 SPS：解析出码流真实分辨率，触摸坐标以它为准。
                // 只在 I 帧上做（20fps 下很稀疏），开销可忽略。
                if (length > 32 && (isSpsCandidate(payload) || (streamWidth == 0 && videoFrameCount < 300))) {
                    val sps = H264Sps.parseAnnexB(payload)
                    if (sps != null && isPlausibleSize(sps.first, sps.second) &&
                        (sps.first != streamWidth || sps.second != streamHeight)
                    ) {
                        val previous = "$streamWidth x $streamHeight"
                        streamWidth = sps.first
                        streamHeight = sps.second
                        log(
                            "CARLIFE: 码流真实分辨率 ${sps.first}x${sps.second}" +
                                "（原 $previous，谈好档位 ${videoWidth}x$videoHeight）",
                        )
                        onStreamSize(sps.first, sps.second)
                    }
                }
                val now = android.os.SystemClock.uptimeMillis()
                if (now - windowStart >= 5_000) {
                    val fps = windowFrames * 1000.0 / (now - windowStart)
                    // 帧率防误降：记峰值（VFR 静止窗口低不算证据，峰值才代表档位）
                    if (fps > measuredFpsPeak) measuredFpsPeak = fps
                    log(
                        "CARLIFE: 实测帧率 %.1ffps（5s 内 %d 帧，声明 $requestedFps，峰值 %.1f）"
                            .format(fps, windowFrames, measuredFpsPeak),
                    )
                    windowStart = now
                    windowFrames = 0
                }
                onVideoFrame(payload, isKeyFrame(payload), sourceTimestampMs)
            }
        } catch (error: Exception) {
            if (running.get()) log("CARLIFE: 视频通道断开 - ${error.message}")
        } finally {
            // 无论 EOF 还是 reset，都交给看门狗重连：这条 socket 已经不可用了。
            // 但只有「仍是当前 socket」才允许判死——旧线程晚到的 finally 不能把新一轮
            // 刚建好的通道一起判死（否则看门狗立刻关掉它，周期性黑屏）。
            if (owner == null || sockets[CarLifeProtocol.PORT_VIDEO] === owner) {
                videoDead = true
            }
        }
    }

    // ---- 视频通道看门狗 ----

    /**
     * 视频通道看门狗。
     *
     * 两条互斥的处理路径：
     *  - **socket 真的死了**（被引擎 reset / 关掉）→ 重连 9242 并重走 98386+98311；
     *  - **socket 还活着只是不出帧** → **只重发 98311，绝不换连接**。
     *
     * 第二条是实测教训：早先「重发 2 次无效就换连接」，结果是 App 退后台再回来、
     * 或引擎编码器暂时卡住时，控制握手被整条丢掉，画面从「卡一下」变成「黑屏 +
     * 重新走一遍 15s 版本协商」。98311 的代价只有一次编码器重建，而 98386+98313
     * 的握手是全局状态，能不碰就不碰。
     */
    private fun videoSupervisor() {
        var reconnects = 0
        while (running.get()) {
            Thread.sleep(1_000)
            if (!running.get()) return
            val socket = sockets[CarLifeProtocol.PORT_VIDEO]
            if (socket == null || socket.isClosed || videoDead) {
                if (reopenVideo()) {
                    reconnects++
                    // 引擎冷启动期可能连续 reset：只在第 1 次和每 10 次打日志，避免刷屏。
                    if (reconnects == 1 || reconnects % 10 == 0) {
                        log("CARLIFE: 视频通道已重连（第 $reconnects 次）——重新下发编码初始化")
                    }
                    restartEncoding()
                    // 连上又立刻被 reset 时放慢节奏，别把引擎打满。
                    if (reconnects > 3) Thread.sleep(2_000)
                }
                continue
            }
            if (!versionMatched) continue
            val idle = android.os.SystemClock.uptimeMillis() - lastFrameAt
            // 重发次数越多间隔越长（10s → 20s → 30s … 封顶 60s）：引擎卡住时
            // 高频重发只会自己也变成负担，而间隔内一旦来帧 reinitCount 会被清零。
            val need = (NO_FRAME_REINIT_MS * (1 + reinitCount / 3)).coerceAtMost(MAX_REINIT_INTERVAL_MS)
            if (idle < need) continue
            if (oppoMode) {
                // [OPPO] 先分清「引擎死了」和「引擎活着但没画面」：仍在发空包时不重建编码器。
                val tickIdle = engineIdleMillis()
                if (tickIdle <= ENGINE_ALIVE_WINDOW_MS && idle < ENGINE_ALIVE_MAX_SILENT_MS) {
                    if (emptyFrameLog.allow("alive-noframe")) {
                        log(
                            "CARLIFE: ${idle / 1000}s 无画面，但引擎仍在发空包" +
                                "（${tickIdle}ms 前）——不重建编码器，继续等画面变化",
                        )
                    }
                    continue
                }
                reinitCount = (reinitCount + 1).coerceAtMost(1_000)
                if (idrRescueStreak < MAX_IDR_RESCUES) {
                    idrRescueStreak++
                    log(
                        "CARLIFE: ${idle / 1000}s 无视频帧（引擎静默 ${tickIdle / 1000}s）——" +
                            "第 $idrRescueStreak 次用 PAUSE+START 逼 I 帧（不重建编码器）",
                    )
                    lastFrameAt = android.os.SystemClock.uptimeMillis()
                    requestKeyFrameViaPauseStart()
                } else {
                    idrRescueStreak = 0
                    log(
                        "CARLIFE: ${idle / 1000}s 无视频帧（引擎静默 ${tickIdle / 1000}s）——" +
                            "PAUSE+START 已试 $MAX_IDR_RESCUES 次无效，第 $reinitCount 次重发 98311" +
                            "（socket 存活，保持连接不重建）",
                    )
                    lastFrameAt = android.os.SystemClock.uptimeMillis()
                    resendEncInit()
                }
                continue
            }
            reinitCount = (reinitCount + 1).coerceAtMost(1_000)
            log(
                "CARLIFE: ${idle / 1000}s 无视频帧——第 $reinitCount 次重发 98311" +
                    "（socket 存活，保持连接不重建）",
            )
            lastFrameAt = android.os.SystemClock.uptimeMillis()
            resendEncInit()
        }
    }

    /**
     * [OPPO] 用 98314(PAUSE) → 98313(START) 逼引擎吐一个 I 帧。
     * START 必须发出去，所以放 finally；任何异常都不跳过。
     */
    private fun requestKeyFrameViaPauseStart() {
        Thread {
            try {
                send(CarLifeProtocol.HU_VIDEO_ENC_PAUSE, ByteArray(0))
                Thread.sleep(IDR_RESCUE_PAUSE_MS)
            } catch (_: InterruptedException) {
                // 会话停止也要补 START，否则下次连上引擎还是暂停态
            } finally {
                runCatching { send(CarLifeProtocol.VIDEO_ENC_START, ByteArray(0)) }
            }
        }.apply {
            isDaemon = true
            name = "carlife-idr-rescue"
        }.start()
    }

    /** 重连 9242。成功返回 true（已挂上新的读线程）。 */
    private fun reopenVideo(): Boolean {
        runCatching { sockets.remove(CarLifeProtocol.PORT_VIDEO)?.close() }
        val socket = Socket()
        return try {
            socket.tcpNoDelay = true
            socket.connect(
                InetSocketAddress(host, CarLifeProtocol.PORT_VIDEO),
                connectTimeoutMs,
            )
            if (!running.get()) {
                runCatching { socket.close() }
                return false
            }
            sockets[CarLifeProtocol.PORT_VIDEO] = socket
            videoDead = false
            lastFrameAt = android.os.SystemClock.uptimeMillis()
            reinitCount = 0
            startReader("carlife-video") { videoReader(socket.getInputStream(), socket) }
            true
        } catch (error: Exception) {
            runCatching { socket.close() }
            false
        }
    }

    /**
     * 请求引擎重建编码器（重发 98386 + 98311）。
     *
     * 重建后引擎必然补一个「SPS + PPS + IDR」，车机侧就能拿到 VideoConfig 配置解码器。
     * 用于「会话接上但一帧都送不出去」的死锁场景。
     */
    fun requestVideoReinit() {
        if (!running.get()) return
        log("CARLIFE: 请求引擎重建编码器（补 SPS/PPS 关键帧）")
        restartEncoding()
    }

    /**
     * 车机连上后更新**申请**分辨率，并重新下发 98311 让引擎按新车机画布编码。
     *
     * 时机：AirPlay SETUP 拿到车机真实分辨率（如奥迪 MIB3 的 1412×654）后调用。
     * 引擎内部有白名单/默认档位决策，非标准分辨率可能仍降回 1280×720——这是引擎
     * 侧限制，不是本侧能强制的；但申请车机真实值至少能让引擎「尝试」按车机匹配。
     *
     * **只改申请值，不改确认值**：视频声明（[negotiatedSize]）必须跟引擎真实编码走，
     * 不能被尚未经引擎确认的车机画布值污染（见 [requestedWidth] 字段注释）。
     *
     * 幂等：宽高未变时跳过（避免车机 1s 轮询重复触发重发 98311 打断推流）。
     *
     * @param force 车机画布首次到达时置 true：即使宽高和当前申请值相同，也强制走一次
     *   98386+98311 完整重建。2026-12-02 实机测试用——复用 [CarCanvasMemory] 缓存后，
     *   首条 98311 可能已按缓存发过，画布到达时尺寸相同会被上面的幂等直接吃掉，
     *   导致「画布明明到了却没按它重建」。force 只让这一条穿透，仍走
     *   [shouldDeferHotResend] 门禁（握手期抢跑的防护不放宽）。
     */
    fun setRequestedResolution(
        width: Int,
        height: Int,
        force: Boolean = false,
    ) {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(180)
        val sizeChanged = w != requestedWidth || h != requestedHeight
        if (!sizeChanged && !force) return
        if (sizeChanged) {
            log("CARLIFE: 车机分辨率申请更新 ${requestedWidth}x$requestedHeight → ${w}x$h")
        } else {
            log("CARLIFE: 车机画布 ${w}x$h 与当前申请值相同，实机测试强制重建一次（98386+98311）")
        }
        requestedWidth = w
        requestedHeight = h
        if (!running.get()) return
        if (shouldDeferHotResend(orderedInit, firstInitSent)) {
            // 这条热更新以前会在 300ms 内抢跑（车机 /info 一到就触发），从而**赶在 98386
            // 确认之前**把引擎的档位定死成 1280×720。有序模式下只改申请值，
            // 由握手线程在 98386 确认后带着新值发首条 98311。
            log("CARLIFE: 首条 98311 尚未发出——本次申请随它一起下发（不抢先定档）")
            return
        }
        // force 走完整重建（98386+98311），否则只重发 98311：
        // 实机测试要验证「DISABLE_RESOLUTION_OPTION=1 已在编码器建立前生效」，
        // 必须先重推 98386、等它确认，再 force 发 98311（绕过 5s 去重窗）。
        if (force) rebuildEncoderForTest() else resendEncInit()
    }

    /**
     * 实机测试用：强制走一遍「98386 → 等确认 → 98311」完整重建，并打全日志。
     *
     * 与 [restartEncoding] 的区别：那条只 sleep 600ms 不确认 ACK（靠引擎通常很快回），
     * 这里显式等 [MD_FEATURE_CONFIG_DONE]（带 2s 超时逃生，兼容不回 ACK 的引擎），
     * 保证 DISABLE_RESOLUTION_OPTION=1 在 98311 之前真正落地，且日志能逐步对账。
     * 646 行起的握手主线程同样走 featureConfigAcked，故这里必须同步等待而非另起线程乱序。
     */
    private fun rebuildEncoderForTest() {
        Thread {
            try {
                Thread.sleep(300)
                if (!running.get()) return@Thread
                log("CARLIFE: [实机测试] 重推 98386（DISABLE_RESOLUTION_OPTION=1 分辨率直通）")
                pushFeatureConfig()
                var waited = 0
                while (!featureConfigAcked && !encoderInitAckTimedOut && running.get() && waited < ORDERED_ACK_WAIT_MS) {
                    Thread.sleep(50)
                    waited += 50
                }
                if (!running.get()) return@Thread
                if (!featureConfigAcked && !encoderInitAckTimedOut) {
                    encoderInitAckTimedOut = true
                    log("CARLIFE: [实机测试] 98386 在 ${waited}ms 内未确认——超时逃生放行 98311")
                } else {
                    log("CARLIFE: [实机测试] 98386 已确认（${waited}ms）——现在 force 发 98311 ${requestedWidth}x$requestedHeight@$videoFps")
                }
                // force=true 绕过 5s 去重：本次就是要看引擎按这个尺寸重建后的 65544 与 SPS。
                sendEncoderInit(force = true)
                log("CARLIFE: [实机测试] 98311 已发，等 65544 回显与 SPS 实际编码尺寸对账")
            } catch (_: InterruptedException) {
            }
        }.apply {
            isDaemon = true
            name = "carlife-res-test"
        }.start()
    }

    /**
     * 把车机 GPS 下发给 CarLife+（0x18010 `CarlifeCarGps`）。
     *
     * 通道方向是**车机 → 手机**：我们冒充车机，把 AirPlay 侧 0xFFFB 收到的车机定位
     * 原样转给 CarLife 引擎，手机端地图在「车机定位优先」时就会用车的坐标——车内
     * 手机 GPS 差（贴膜/仪表台下）时这是唯一能改善导航定位的办法。
     *
     * 三条保守约束：
     *  - 只在命令通道活着时发（[send] 自带判空，未握手前直接 false）；
     *  - 900ms 节流：NMEA 是 1Hz，重复发只会让引擎反复重建 Location 对象；
     *  - 由调用方保证 `fixQuality > 0`（无 fix 的样本发给引擎会让地图飘到 0,0）。
     */
    fun sendCarGps(
        fix: CarGpsFix,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!running.get()) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastCarGpsAt < CAR_GPS_MIN_INTERVAL_MS) return false
        val ok = send(CarLifeProtocol.HU_CAR_GPS, CarLifeProtocol.carGps(fix, nowMillis))
        if (!ok) return false
        lastCarGpsAt = now
        carGpsSent++
        if (carGpsSent <= 3 || carGpsSent % 30 == 0) {
            log(
                "CARLIFE: 车机 GPS 已下发 #$carGpsSent " +
                    "%.6f,%.6f 海拔=%.1fm 速度=%.1fkm/h 航向=%.0f° fix=%d 星=%d/%d".format(
                        fix.latitude,
                        fix.longitude,
                        fix.altitudeMeters ?: 0.0,
                        fix.speedKmh ?: 0.0,
                        fix.headingDeg ?: 0.0,
                        fix.fixQuality,
                        fix.satellitesUsed,
                        fix.satellitesVisible,
                    ),
            )
        }
        return true
    }

    /**
     * 下车机硬键（0x68008）。目前只用于语音键：车机按下方向盘语音键 → 我们发
     * `HardKey.VR_START`，CarLife+ 用**手机自己的麦克风**起语音识别。
     *
     * 发完必须往下看一行：引擎真的起语音时会回 65574 且 `语音=1`（见
     * [CarLifeProtocol.Module]）。只看到这一行 `已送达`、后面没有 `语音=1`，
     * 就是「命令送到但引擎不理」——别再往车机方向找原因。
     */
    fun sendHardKeyCode(keycode: Int): Boolean {
        if (!running.get()) return false
        val ok = send(CarLifeProtocol.TOUCH_CAR_HARD_KEY_CODE, CarLifeProtocol.carHardKeyCode(keycode))
        log(
            "CARLIFE: 车机硬键 0x%02X %s".format(
                keycode,
                when (keycode) {
                    CarLifeProtocol.HardKey.SEEK_SUB -> "（上一曲）"
                    CarLifeProtocol.HardKey.SEEK_ADD -> "（下一曲）"
                    CarLifeProtocol.HardKey.MEDIA_START -> "（恢复播放）"
                    CarLifeProtocol.HardKey.MEDIA_STOP -> "（暂停播放）"
                    CarLifeProtocol.HardKey.VR_START ->
                        "（语音识别开始）→ CarLife+ 应起小度；等它的「引擎模块状态 …语音=1」确认"
                    CarLifeProtocol.HardKey.VR_STOP -> "（语音识别结束）"
                    CarLifeProtocol.HardKey.KNOB_CLOCKWISE -> "（旋钮顺时针）→ 待引擎焦点下一项"
                    CarLifeProtocol.HardKey.KNOB_ANTI_CLOCKWISE -> "（旋钮逆时针）→ 待引擎焦点上一项"
                    CarLifeProtocol.HardKey.KNOB_OK -> "（旋钮按下）→ 待引擎确认当前项"
                    CarLifeProtocol.HardKey.KNOB_BACK -> "（返回）"
                    else -> ""
                },
            ) + " " + focusSnapshot() + if (ok) "" else " —— 命令通道不可用，未送达",
        )
        return ok
    }

    /**
     * 硬键发送时刻的引擎焦点快照（旋钮 debug 判据，2026-11-28）。
     *
     * 开源 CarLife 车机端实证：旋钮/硬键只有在「CarLife 持有音频焦点」时才被引擎处理
     * （车机侧 `isHoldingAudioFocus` 门 + 手机侧 `MultiScreenManager.isRemoteAlive()` 门）。
     * 我们这台车机是自己的引擎投屏，焦点状态就落在 65574 的 `MUSIC(3)` 模块里。
     * 把这行打进硬键日志，实车就能区分两种失败：
     * - `音乐焦点=0` → 引擎根本不在音乐态，硬键被焦点门挡掉属预期，先让 CarLife+ 开始播放；
     * - `音乐焦点=1` 且连按 20（按下）也不动 → 才指向 `isRemoteAlive()` 门没置位。
     *
     * 不缓存、不推断，只读最近一次 65574 上报；连接初期没有上报时如实显示 `-`。
     */
    private fun focusSnapshot(): String {
        val modules = lastModuleStatus ?: return "[引擎焦点: 无上报]"
        val music = modules.firstOrNull { it.first == CarLifeProtocol.Module.MUSIC }?.second
        val vr = modules.firstOrNull { it.first == CarLifeProtocol.Module.VR }?.second
        return "[引擎焦点: 音乐=${music?.toString() ?: "-"} 语音=${vr?.toString() ?: "-"}" +
            " · 音乐=1 才有焦点处理旋钮]"
    }

    /**
     * 旋钮硬键专用：把 `0x68008` 写进 **touch 通道（9340）**而非 command 通道（7240）。
     *
     * 为什么必须走 touch 通道（2026-11-28 日志定谳）：开源 Apollo `CarLife-Android-Vehicle`
     * 的 `TouchListenerManager.sendHardKeyCodeEvent()` 收尾是
     * `ConnectManager.writeCarlifeTouchMessage(command)`——硬键与触摸同属 touch 通道，
     * 端口 9340/9300。我们此前把 6/7/20 写进 command 通道，socket 写成功（日志「已送达」）
     * 但引擎的 touch 消息分发根本不看那条 socket，于是焦点毫无反应。
     *
     * 与 [sendHardKeyCode] 分开、不动它，是为了不影响已验证的语音/媒体键路径；
     * 复用同一条 carlife-touch worker 串行写出，避免与触摸帧并发写坏帧。
     *
     * @return 是否成功入队到 touch 通道（写入结果由 worker 线程记录）
     */
    fun sendKnobHardKeyOnTouch(keycode: Int): Boolean {
        if (!running.get()) return false
        val payload = CarLifeProtocol.carHardKeyCode(keycode)
        val ok = enqueueRawTouch(CarLifeProtocol.TOUCH_CAR_HARD_KEY_CODE, payload)
        log(
            "CARLIFE: 旋钮硬键 0x%02X → touch 通道入队 %s %s".format(
                keycode,
                if (ok) "成功" else "失败（未连接）",
                focusSnapshot(),
            ),
        )
        return ok
    }

    /**
     * 语音键专用：把 `0x68008` 写进 **touch 通道（9340）**。
     *
     * 与旋钮的 [sendKnobHardKeyOnTouch] 共用同一条 carlife-touch worker（串行写出，
     * 避免与触摸帧并发写坏帧），区别只在日志语义。
     *
     * 为什么语音也改走 touch（2026-11-30，按用户规格）：`0x68008` 属 touch 类消息，
     * 开源车机端是 `writeCarlifeTouchMessage`；我们此前走 command 通道（7240），
     * 实测「写出成功、引擎零反应」，正是「已送达却不动」的根因。
     */
    fun sendVoiceHardKeyOnTouch(keycode: Int): Boolean {
        if (!running.get()) return false
        val payload = CarLifeProtocol.carHardKeyCode(keycode)
        val ok = enqueueRawTouch(CarLifeProtocol.TOUCH_CAR_HARD_KEY_CODE, payload)
        log(
            "CARLIFE: 语音键 0x%02X → 0x68008 touch 通道%s %s".format(
                keycode,
                if (ok) "入队成功" else "入队失败（未连接）",
                focusSnapshot(),
            ),
        )
        return ok
    }

    /**
     * 唤起 CarLife+ 语音（小度）：`MSG_CMD_HU_VOICE_CONTROL (0x10066)`。
     *
     * 与 [sendHardKeyCode] 的区别见 [CarLifeProtocol.HU_VOICE_CONTROL] 的注释：
     * 硬键 `0x21` 这台车机（CarLife+ 8.8.5）**完全不处理**，语音控制是另一条消息。
     *
     * 判据仍然是引擎自己的 `65574`：真的起了识别才会报 `语音=1`。这里打 `已送达`
     * 只代表 socket 写成功，**不代表引擎执行了**——日志里必须往下一行找 `语音=1`。
     */
    fun sendVoiceControl(command: Int, opt: Int): Boolean {
        if (!running.get()) return false
        val ok = send(CarLifeProtocol.HU_VOICE_CONTROL, CarLifeProtocol.voiceControlRequest(command, opt))
        log(
            "CARLIFE: 语音控制 0x10066 command=$command opt=$opt " +
                (if (ok) "已送达（等引擎「语音=1」确认）" else "未送达——控制通道不可用"),
        )
        return ok
    }

    /** 下发 `MSG_CMD_PAUSE_MEDIA (0x1800E)` 兼容暂停指令（配合硬键 `MEDIA_STOP` 兜底）。 */
    fun sendPauseMedia(): Boolean = if (running.get()) send(CarLifeProtocol.HU_PAUSE_MEDIA, ByteArray(0)) else false

    /**
     * 把 CarPlay 车机下发的昼夜状态送进手机 CarLife+ 引擎（0x18078）。
     *
     * 载荷 protobuf `CarlifeThemeChange{ themeModes }`：日间=0 / 夜间=1，
     * 由引擎在自己的进程里切换导航/UI 配色。返回报文是否写出成功；
     * 命令通道未握手时直接 false，调用方可据此判「引擎不在线」。
     */
    fun sendThemeChange(night: Boolean): Boolean {
        if (!running.get()) return false
        val mode = if (night) CarLifeProtocol.MODE_NIGHT else CarLifeProtocol.MODE_DAY
        val ok = send(CarLifeProtocol.HU_THEME_CHANGE, CarLifeProtocol.themeChange(mode))
        log(
            "CARLIFE: 主题切换 0x18078 themeModes=$mode" +
                "（${if (night) "夜间" else "日间"}）" +
                if (ok) "" else " —— 命令通道不可用，未送达",
        )
        return ok
    }

    /**
     * 只重发 98311 编码初始化（**不碰** 98386）。
     *
     * 引擎收到 98311 会重建编码器并回 65544，我们的 65544 处理里会顺带补 98313
     * 启动推流，所以单发这一条就能把码流重新推起来，且不会动到连接特征。
     * 用于「socket 活着但不出帧」——这条路径绝不能升级成换连接。
     */
    private fun resendEncInit() {
        Thread {
            try {
                Thread.sleep(300)
                if (!running.get()) return@Thread
                sendEncoderInit()
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 下发 98386 特征配置（唯一出口）。
     *
     * 集中一处是为了顺手重置 [featureConfigAcked]：有序初始化靠这个标志判断「引擎到底
     * 收没收到 DISABLE_RESOLUTION_OPTION」，忘了重置就会把上一轮的确认当成这一轮的，
     * 于是 98311 照样抢跑，整条改动白做。
     */
    @Synchronized
    private fun pushFeatureConfig(logIt: Boolean = false) {
        featureConfigAcked = false
        if (logIt) {
            log(
                "CARLIFE: 主动推送 98386 特征配置（CONNECT_TYPE=$connectType，" +
                    "I 帧间隔=${CarLifeProtocol.I_FRAME_INTERVAL_DEFAULT} 帧，" +
                    "DISABLE_RESOLUTION_OPTION=1 分辨率直通，CONTENT_ENCRYPTION=0 不加密，MEDIA_LYRIC_SUPPORT=1 歌词" +
                        (mediaSampleRate?.let { "，MEDIA_SAMPLE_RATE=$it（${if (it == 1) "48k" else "44.1k"}）" } ?: "") + "）",
            )
        }
        send(CarLifeProtocol.HU_FEATURE_CONFIG, CarLifeProtocol.featureConfig(connectType, mediaSampleRate = mediaSampleRate, oppoMode = oppoMode))
    }

    /**
     * 首帧之后补一次编码初始化（见 [settleReinit]）。
     *
     * 只排一次；引擎若已按申请尺寸编码，这一步等价于一次无痛重建（帧不断）。
     */
    private fun scheduleSettleReinit() {
        if (!settleReinit || !settleReinitStarted.compareAndSet(false, true)) return
        Thread {
            try {
                Thread.sleep(SETTLE_REINIT_DELAY_MS)
                if (!running.get()) return@Thread
                log(
                    "CARLIFE: 会话稳定——二次初始化（首条 98311 可能早于编码器创建，" +
                        "引擎只记参数不重建；这次让它在已有编码器上重建）",
                )
                pushFeatureConfig()
                var waited = 0
                while (!featureConfigAcked && running.get() && waited < ORDERED_ACK_WAIT_MS) {
                    Thread.sleep(50)
                    waited += 50
                }
                if (!running.get()) return@Thread
                if (!featureConfigAcked) encoderInitAckTimedOut = true
                log("CARLIFE: 二次初始化下发 98311 ${requestedWidth}x$requestedHeight@$videoFps${if (!featureConfigAcked) "（98386 未确认，超时逃生）" else "（等引擎回 65544）"}")
                settleReinitSent = true // 之后的 65544 才参与「弹回旧尺寸」判定
                sendEncoderInit(force = true)
            } catch (_: InterruptedException) {
            }
        }.apply {
            isDaemon = true
            name = "carlife-settle-reinit"
        }.start()
    }

    /**
     * 重发 98386 特征配置 + 98311 编码初始化，让引擎重建编码器（异步，避免阻塞看门狗）。
     *
     * 2026-12-18 修复：旧实现发完 98386 只睡 600ms 就发 98311。实测 65570 要 550~750ms，
     * 所以常常处于「featureConfigAcked 已被 pushFeatureConfig 清成 false、确认又还没到」的
     * 窗口里，98311 被门禁压下变成 pending。若这台引擎根本不回 65570，pending 永远没人
     * flush，而无帧看门狗的每次重发也只是再压一次 pending —— 会话握手全过、socket 都在，
     * 引擎却永久不出帧。这里改成和首轮 MD_INFO / settleReinit 一样的显式等 ACK + 超时逃生。
     */
    private fun restartEncoding() {
        Thread {
            try {
                Thread.sleep(300)
                if (!running.get()) return@Thread
                pushFeatureConfig()
                var waited = 0
                while (!featureConfigAcked && !encoderInitAckTimedOut && running.get() && waited < ORDERED_ACK_WAIT_MS) {
                    Thread.sleep(50)
                    waited += 50
                }
                if (!running.get()) return@Thread
                if (!featureConfigAcked) {
                    encoderInitAckTimedOut = true
                    log("CARLIFE: 重建编码器时 98386 在 ${waited}ms 内未确认——超时逃生，照常发 98311")
                }
                // 视频口是真的重连/重建过，必须 force 绕过 5s 去重窗；否则冷启动期
                // 「reset → 重连 → 600ms 内又发」会被自己吞掉，等价于没重建。
                sendEncoderInit(force = true)
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true }.start()
    }

    @Synchronized
    private fun flushPendingEncoderInit() {
        if (!encoderInitPending || !versionMatched || !(featureConfigAcked || encoderInitAckTimedOut) || !running.get()) return
        val force = pendingEncoderForce
        encoderInitPending = false
        pendingEncoderForce = false
        encoderInitPendingSince = 0L
        sendEncoderInit(force)
    }

    /**
     * 发送 98311 视频编码初始化，**同一组 (宽,高,帧率) 在 [ENCODER_INIT_DEDUPE_MS] 内只发一次**。
     *
     * 为什么必须去重：引擎收到**尺寸未变的重复 98311** 时，会把 65544 的确认值降成
     * 1280×720@20（2026-11-04 实测 4/4：08:26、11:20、13:09 三次会话都是「首条回
     * 60fps、紧随其后的第二条回 20fps」）。而握手期天然有两条路径各发一次——
     * AirPlay SETUP 的 [setRequestedResolution]（此刻引擎还热着，几十毫秒内就发出）
     * 与 MD_INFO 的延迟推送（握手后 2.4s）。两条都发，第二条必然把帧率打下来。
     *
     * 用时间窗而不是纯签名判重，是为了不拦住真正需要重建的两处：无帧看门狗
     * （间隔 ≥ [NO_FRAME_REINIT_MS] = 10s）和视频口重连后的 [restartEncoding]。
     */
    @Synchronized
    private fun sendEncoderInit(force: Boolean = false) {
        val now = monotonicMillis()
        // 冷启动期视频口可能早于 98386 协商完成触发重连，所有 98311 入口都必须遵守同一前置条件，
        // 避免未确认前抢跑定档并白白消耗 firstInitSent 与去重时间窗。
        // 逃生口一：本会话已为 ACK 等满窗口仍无回音（canSendOrderedEncoderInit 的 ackTimedOut）。
        // 逃生口二：本次 98311 已经被门禁压下且等满窗口（shouldEscapePendingEncoderInit）——
        // 防止「重连重建 → pushFeatureConfig 把 featureAcked 清掉 → 引擎不回 65570 →
        // pending 永远没人 flush → 看门狗每次重发也只是再压一次 pending」的永久黑屏死锁。
        if (!canSendOrderedEncoderInit(orderedInit, versionMatched, featureConfigAcked, encoderInitAckTimedOut)) {
            val waited = if (encoderInitPending) now - encoderInitPendingSince else 0L
            if (shouldEscapePendingEncoderInit(versionMatched, orderedInit, featureConfigAcked, encoderInitAckTimedOut, encoderInitPending, waited)) {
                encoderInitAckTimedOut = true
                log("CARLIFE: 98311 待决已等 ${waited}ms 仍无 98386 确认——超时逃生放行（防止 pending 永久卡死）")
                // 逃生只豁免「等 98386 确认」，绝不豁免版本协商；版本还没匹配时继续挂 pending。
                if (!canSendOrderedEncoderInit(orderedInit, versionMatched, featureConfigAcked, encoderInitAckTimedOut)) return
            } else {
                if (!encoderInitPending) {
                    encoderInitPendingSince = now
                    log("CARLIFE: 延后下发 98311（versionMatched=$versionMatched featureAcked=$featureConfigAcked timedOut=$encoderInitAckTimedOut）——等 ${ORDERED_ACK_WAIT_MS}ms 后自动逃生")
                }
                encoderInitPending = true
                pendingEncoderForce = pendingEncoderForce || force
                return
            }
        }
        val sig = "${requestedWidth}x${requestedHeight}@$videoFps"
        if (!force && sig == lastEncInitSig && now - lastEncInitAt < ENCODER_INIT_DEDUPE_MS) {
            log("CARLIFE: 98311 跳过重复下发（$sig 刚发过）——重复会让引擎确认值降到 20fps")
            return
        }
        if (send(CarLifeProtocol.HU_VIDEO_ENC_INIT, buildEncoderInfo())) {
            lastEncInitSig = sig
            lastEncInitAt = now
            firstInitSent = true
            // 逃生分支放行后也要把待决清掉，否则下一次 pushFeatureConfig 会带着旧 pending 再演一遍。
            encoderInitPending = false
            pendingEncoderForce = false
            encoderInitPendingSince = 0L
        }
    }

    /**
     * 构造 98311 载荷（统一的 9 字段版本）。
     *
     * 集中在一处，保证首次申请、重建、看门狗重发三条路径的字段完全一致——
     * 之前四处各自拼 `videoEncoderInfo(w,h,fps)`，新增字段时极易漏改其中一两条。
     */
    private fun buildEncoderInfo(): ByteArray =
        CarLifeProtocol.videoEncoderInfo(
            requestedWidth,
            requestedHeight,
            videoFps,
            needAdapterScreen = needAdapterScreen,
            saveArea = saveArea,
            drawUIOutsideSafeArea = drawUIOutsideSafeArea,
        )

    /** AnnexB 首个 NAL：7=SPS / 5=IDR 视为关键帧。 */
    private fun isKeyFrame(data: ByteArray): Boolean {
        var index = 0
        while (index + 4 < data.size) {
            if (data[index] == 0.toByte() && data[index + 1] == 0.toByte() &&
                data[index + 2] == 0.toByte() && data[index + 3] == 1.toByte()
            ) {
                val type = data[index + 4].toInt() and 0x1F
                return type == 5 || type == 7
            }
            index++
        }
        // 没有起始码时按裸 NAL 处理
        val type = data[0].toInt() and 0x1F
        return type == 5 || type == 7
    }

    /** 尺寸合理性校验：拦掉解析出错产生的荒谬值（会让车机建错解码器，直接黑屏）。 */
    private fun isPlausibleSize(w: Int, h: Int): Boolean {
        if (w < 160 || h < 120 || w > 4096 || h > 4096) return false
        val ar = w.toFloat() / h
        return ar in 0.3f..4.0f
    }

    /** 帧内是否含 SPS（NAL type 7），命中才值得跑一次完整解析。 */
    private fun isSpsCandidate(data: ByteArray): Boolean {
        var index = 0
        while (index + 4 < data.size) {
            if (data[index] == 0.toByte() && data[index + 1] == 0.toByte()) {
                if (data[index + 2] == 1.toByte()) {
                    if ((data[index + 3].toInt() and 0x1F) == 7) return true
                    index += 3
                    continue
                }
                if (data[index + 2] == 0.toByte() && data[index + 3] == 1.toByte()) {
                    if (index + 4 < data.size && (data[index + 4].toInt() and 0x1F) == 7) return true
                    index += 4
                    continue
                }
            }
            index++
        }
        return false
    }

    // ---- 音频接收 ----

    /**
     * 音频通道（裸字节流，**不是** 12B 的 [len][seq][type] 结构）：
     * 每包 `[u32 len][u32 timestamp][u32 type]` + `len` 字节负载。
     */
    private fun audioReader(
        channel: AudioChannel,
        generation: Int,
        input: InputStream,
    ) {
        val label = channel.label
        val isTts = channel.isTts
        val data = DataInputStream(input)
        // 格式宣告状态挂在 channel 上（不是局部变量）：重连后必须沿用已宣告过的值，
        // 否则新读线程会以为引擎没宣告过，给上层报 48kHz 兜底值把真实的 44.1kHz 覆盖掉。
        var ttsPackets = 0L
        var ttsActive = false
        try {
            while (running.get()) {
                val head = ByteArray(CarLifeProtocol.AUDIO_HEAD_LEN)
                data.readFully(head)
                val length = readU32(head, 0)
                val type = readU32(head, 8)
                if (length < 0 || length > MAX_AUDIO_PACKET) {
                    log("CARLIFE: $label 音频包长度异常（$length），放弃该通道")
                    return
                }
                val payload = ByteArray(length)
                if (length > 0) data.readFully(payload)
                synchronized(channel) {
                    if (!running.get() || channel.generation != generation) return
                    if (isTts) {
                        if (type == CarLifeProtocol.TTS_PKG_INIT) {
                            val format = parseAudioInit(payload)
                            if (format != null) {
                                val (rate, channelConfig, _) = format
                                channel.rate = rate
                                channel.channels = channelsOf(channelConfig)
                                log("CARLIFE: TTS 音频格式宣告 ${channel.rate}Hz ${channel.channels}ch（导航播报通道）")
                                onTtsFormat(channel.rate, channel.channels)
                                if (!ttsActive) {
                                    ttsActive = true
                                    publishAudioGate(channel, generation, true)
                                }
                            }
                        } else if (type == CarLifeProtocol.TTS_PKG_NORMAL && length > 0) {
                            if (channel.rate <= 0) {
                                channel.rate = CarLifeProtocol.TTS_DEFAULT_RATE
                                channel.channels = 1
                                log("CARLIFE: TTS 未宣告格式——按 ${channel.rate}Hz 单声道处理（发送端会重采样）")
                                onTtsFormat(channel.rate, channel.channels)
                            }
                            ttsPackets++
                            if (ttsPackets == 1L) {
                                log(
                                    "CARLIFE: ✓ 收到导航播报音频（TTS 首包 ${length}B，" +
                                        "${channel.rate}Hz ${channel.channels}ch）",
                                )
                            }
                            noteAudioPcm(channel)
                            if (!ttsActive) {
                                ttsActive = true
                                publishAudioGate(channel, generation, true)
                            }
                            onTtsPcm(payload, length)
                        } else if (type == CarLifeProtocol.TTS_PKG_STOP) {
                            ttsActive = false
                            publishAudioGate(channel, generation, false)
                        } else if (channel.controlLogged.add(type)) {
                            log("CARLIFE: 未识别 TTS 控制信号 0x${type.toString(16)}（长度 0）")
                        }
                        return@synchronized
                    }
                    when (type) {
                        CarLifeProtocol.MUSIC_PKG_INIT -> {
                            val format = parseAudioInit(payload)
                            if (format != null) {
                                val (rate, channelConfig, sampleFormat) = format
                                val channels = channelsOf(channelConfig)
                                log(
                                    "CARLIFE: $label 音频格式宣告 ${rate}Hz " +
                                        "${channels}ch ${sampleFormat}bit（channelConfig=$channelConfig）",
                                )
                                onAudioFormat(rate, channels)
                                channel.announced = true
                                onMediaActivity(CarLifeMediaActivity.INITIALIZED)
                            }
                        }

                        CarLifeProtocol.MUSIC_PKG_NORMAL -> {
                            audioPacketCount++
                            if (!channel.announced) {
                                // 手机没宣告格式就直接推 PCM：按 48k 立体声先顶着
                                channel.announced = true
                                log("CARLIFE: $label 未收到格式宣告，按 48kHz 立体声处理")
                                onAudioFormat(DEFAULT_AUDIO_RATE, 2)
                            }
                            if (length > 0) {
                                noteAudioPcm(channel)
                                onMediaActivity(CarLifeMediaActivity.PCM)
                                onAudioPcm(payload, length)
                            }
                        }

                        CarLifeProtocol.MUSIC_PKG_RESUME -> {
                            log("CARLIFE: $label 引擎恢复播放（0x30004）")
                            engineAudioActive = true
                            onMediaActivity(CarLifeMediaActivity.RESUME)
                        }

                        CarLifeProtocol.MUSIC_PKG_STOP, CarLifeProtocol.MUSIC_PKG_PAUSE -> {
                            log("CARLIFE: $label ${carLifeAudioTypeName(type)}（0x${type.toString(16)}）")
                            engineAudioActive = false
                            onMediaActivity(
                                if (type == CarLifeProtocol.MUSIC_PKG_PAUSE) {
                                    CarLifeMediaActivity.PAUSE
                                } else {
                                    CarLifeMediaActivity.STOP
                                },
                            )
                        }

                        else -> {
                            if (audioUnknownTypes.add(type)) {
                                log("CARLIFE: ${carLifeAudioTypeName(type)} 音频包（长度 $length，暂不处理）")
                            }
                        }
                    }
                }
            }
        } catch (error: Exception) {
            if (running.get()) log("CARLIFE: $label 音频通道断开 - ${error.message}（看门狗会自动重连）")
        } finally {
            synchronized(channel) {
                if (channel.generation == generation) {
                    channel.dead = true
                    publishAudioGate(channel, generation, false)
                }
            }
        }
    }

    // ---- 音频通道看门狗 ----

    /**
     * 音频沉默看门狗（9240 媒体 / 9241 TTS）。
     *
     * 视频链路早就有看门狗（[videoSupervisor]），音频链路此前**一条都没有**——2026-11-01
     * 日志 090105 的「等一会才连上车机，播放音乐也要等一段时间才出音频」就是这么来的：
     *
     * ```
     * 08:57:38  CARLIFE: 媒体 音频通道断开 - Connection reset   ← 音频 socket 死了，没人管
     * 08:58:00  CARLIFE: TTS  音频通道断开 - Connection reset   ← 同上
     * 08:58:0x  视频看门狗重连 8240 → 画面恢复
     * 09:00:22  CARLIFE: 媒体 音频格式宣告 …                    ← 88 秒后才出声，全靠引擎自己复位
     * ```
     *
     * 两条互斥路径，和视频看门狗同构：
     *  - **socket 真的死了**（引擎重启 / 被 reset）→ 立刻重连，这是 88 秒空窗的根因；
     *  - **socket 活着但 20 秒零 PCM**，且此刻确实该有声音 → 重连一次（退避 20/40/60 秒，最多 3 次）。
     *
     * 第二条必须三重设限（视频在出帧 / 引擎说过音频开始或有音乐在播 / 未超次数），
     * 否则「人只是停在桌面没放音乐」也会被当成故障，反复重连把引擎的音频管道打断。
     */
    private fun audioSupervisor() {
        while (running.get()) {
            Thread.sleep(AUDIO_DOG_POLL_MS)
            if (!running.get()) return
            superviseAudio(mediaChan)
            superviseAudio(ttsChan)
        }
    }

    /** 音乐暂停/恢复切换时刷新沉默计时，避免长时间静音后解除静音瞬间误判超时重连 9240。 */
    fun noteMediaExpectationChanged() {
        val now = monotonicMillis()
        mediaChan.lastPcmAt = now
        mediaChan.silentReopens = 0
        mediaChan.nextSilentAt = 0L
    }

    internal fun notifyVideoFrameForTest() {
        lastFrameAt = monotonicMillis()
    }

    internal fun superviseMediaOnceForTest() {
        superviseAudio(mediaChan)
    }

    private fun superviseAudio(channel: AudioChannel) {
        val now = monotonicMillis()
        val socket = sockets[channel.port]
        if (socket == null || socket.isClosed || channel.dead) {
            // 断链重连：不设次数上限（引擎冷启动期可能连续 reset，重连成功才停）
            if (!reopenAudio(channel)) return
            channel.linkReopens++
            if (channel.linkReopens == 1 || channel.linkReopens % 10 == 0) {
                log("CARLIFE: ${channel.label} 音频通道已重连（第 ${channel.linkReopens} 次断链重连）")
            }
            // 连上又被立刻 reset 时放慢节奏，别把引擎打满（同视频看门狗）。
            if (channel.linkReopens > 3) Thread.sleep(2_000)
            return
        }
        // TTS 只做断链重连：没开导航时它本来就该长时间静默，按沉默判会天天误重连。
        if (channel.isTts) return
        // 「确实该有声音」：引擎刚发过 0x30004，或上层确认音乐会话正在播放。
        // 暂停/静音期间本来就没有 PCM，持续刷新基线，避免恢复播放瞬间被累计静音时长误触发重连。
        if (!engineAudioActive && !audioExpected()) {
            channel.lastPcmAt = now
            channel.silentReopens = 0
            channel.nextSilentAt = 0L
            return
        }
        val silentFor = now - channel.lastPcmAt
        if (silentFor < SILENT_RECONNECT_MS) return
        // 刚（重新）接上的宽限期：给引擎一点时间把流推起来。
        if (now - channel.openedAt < SILENT_GRACE_MS) return
        // 画面还在出帧 = 引擎活着，问题只在这条音频流上。视频也停了说明整条链路有事，
        // 那是会话冻结/断链恢复的活，这里跟着重连只会把水搅浑。
        if (now - lastFrameAt > VIDEO_ALIVE_MS) return
        if (now < channel.nextSilentAt) return
        if (channel.silentReopens >= SILENT_MAX_ATTEMPTS) {
            if (channel.nextSilentAt != Long.MAX_VALUE) {
                channel.nextSilentAt = Long.MAX_VALUE
                log(
                    "CARLIFE: ${channel.label} 音频通道连续 ${channel.silentReopens} 次重连仍无 PCM" +
                        "——停止重试（等引擎自己恢复；仍无声可重开 CarLife+ 的「无线连接」）",
                )
            }
            return
        }
        channel.silentReopens++
        channel.nextSilentAt = now + SILENT_BACKOFF_MS * channel.silentReopens
        log(
            "CARLIFE: ${channel.label} 音频通道 ${silentFor / 1000} 秒零 PCM（画面正在正常出帧）" +
                "——重连 ${channel.port}（第 ${channel.silentReopens}/$SILENT_MAX_ATTEMPTS 次，" +
                "${SILENT_BACKOFF_MS * channel.silentReopens / 1000} 秒后才会再试）",
        )
        if (!reopenAudio(channel)) {
            log("CARLIFE: ${channel.label} 音频通道重连失败（引擎该端口未监听）——按退避再试")
        }
    }

    /** 收到 PCM 的打卡点：刷新沉默计时，顺带报告「恢复」。 */
    private fun noteAudioPcm(channel: AudioChannel) {
        val now = monotonicMillis()
        val previous = channel.lastPcmAt
        channel.lastPcmAt = now
        val reopens = channel.silentReopens
        if (reopens > 0 || channel.nextSilentAt != 0L) {
            channel.silentReopens = 0
            channel.nextSilentAt = 0L
            val gap = if (previous > 0) (now - previous) / 1000 else 0
            val tail = if (reopens > 0) "，重连 $reopens 次后恢复）" else "）"
            log("CARLIFE: ${channel.label} 音频通道恢复（断流 ${gap} 秒$tail")
        }
    }

    private fun publishAudioGate(
        channel: AudioChannel,
        generation: Int,
        active: Boolean,
    ) {
        synchronized(channel) {
            if (channel.generation != generation) return
            if (!channel.isTts) {
                engineAudioActive = false
                onMediaActivity(CarLifeMediaActivity.TRANSPORT_CLOSED)
            } else if (channel.playbackActive != active) {
                channel.playbackActive = active
                onTtsGate(active)
            }
        }
    }

    /** 把一条音频 socket 挂上读线程（媒体 / TTS 共用）。 */
    private fun openAudio(
        channel: AudioChannel,
        socket: Socket,
    ) {
        val generation =
            synchronized(channel) {
                channel.generation++
                publishAudioGate(channel, channel.generation, false)
                channel.generation
            }
        val input =
            try {
                socket.getInputStream()
            } catch (error: Exception) {
                log("CARLIFE: ${channel.label} 音频通道不可用 - ${error.message}")
                channel.dead = true
                return
            }
        val now = monotonicMillis()
        channel.dead = false
        channel.openedAt = now
        channel.lastPcmAt = now
        startReader(if (channel.isTts) "carlife-tts" else "carlife-media") {
            audioReader(channel, generation, input)
        }
    }

    /** 重连音频通道（9240 / 9241）。成功返回 true（已挂上新的读线程）。 */
    private fun reopenAudio(channel: AudioChannel): Boolean {
        runCatching { sockets.remove(channel.port)?.close() }
        return try {
            val socket = openPortSocket(channel.port)
            if (!running.get()) {
                runCatching { socket.close() }
                return false
            }
            sockets[channel.port] = socket
            openAudio(channel, socket)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 解析 CarlifeMusicInit：field1 sampleRate / field2 channelConfig / field3 sampleFormat。 */
    private fun parseAudioInit(payload: ByteArray): Triple<Int, Int, Int>? {
        var sampleRate = 0
        var channelConfig = 0
        var sampleFormat = 0
        var index = 0
        while (index < payload.size) {
            val tag = payload[index].toInt() and 0xFF
            index++
            if (tag and 0x07 != 0) return null
            var value = 0
            var shift = 0
            while (index < payload.size) {
                val byte = payload[index].toInt() and 0xFF
                index++
                value = value or ((byte and 0x7F) shl shift)
                shift += 7
                if (byte and 0x80 == 0) break
            }
            when (tag ushr 3) {
                1 -> sampleRate = value
                2 -> channelConfig = value
                3 -> sampleFormat = value
            }
        }
        // 字段号若与预期不符（不同版本 proto），按数值特征兜底识别：
        // 采样率必然 > 4000，位深只会是 8/16，剩下的就是声道配置。
        if (sampleRate <= 4000) {
            val candidates = listOf(sampleRate, channelConfig, sampleFormat)
            sampleRate = candidates.firstOrNull { it > 4000 } ?: DEFAULT_AUDIO_RATE
        }
        if (sampleFormat != 8 && sampleFormat != 16) {
            val candidates = listOf(sampleRate, channelConfig, sampleFormat)
            sampleFormat = candidates.firstOrNull { it == 8 || it == 16 } ?: 16
        }
        if (channelConfig <= 0 || channelConfig == sampleRate || channelConfig == sampleFormat) {
            channelConfig = 2
        }
        return Triple(sampleRate, channelConfig, sampleFormat)
    }

    /** CarLife 的 channelConfig → 声道数（1=单声道，2/3/4/12 均按立体声处理）。 */
    private fun channelsOf(channelConfig: Int): Int = if (channelConfig == 1) 1 else 2

    // ---- 心跳 ----

    private fun heartbeatLoop() {
        try {
            while (running.get()) {
                Thread.sleep(1000)
                if (!running.get()) return
                send(CarLifeProtocol.HEARTBEAT, ByteArray(0))
                if (versionMatched) {
                    hudSubscription.tick(android.os.SystemClock.uptimeMillis())
                }
            }
        } catch (error: Exception) {
            if (running.get()) log("CARLIFE: 心跳中止 - ${error.message}")
        }
    }

    // ---- 底层写入 ----

    private fun send(serviceType: Int, payload: ByteArray): Boolean {
        val out = cmdOut ?: return false
        return try {
            synchronized(writeLock) {
                out.write(CarLifeProtocol.packCommand(serviceType, payload))
                out.flush()
            }
            true
        } catch (error: Exception) {
            log("CARLIFE: 发送 0x%X 失败 - %s".format(serviceType, error.message))
            false
        }
    }

    private fun readEncoderInfo(payload: ByteArray): Triple<Int, Int, Int>? {
        var width = 0
        var height = 0
        var fps = 0
        var index = 0
        while (index < payload.size) {
            val tag = payload[index].toInt() and 0xFF
            index++
            if (tag and 0x07 != 0) return null
            var value = 0
            var shift = 0
            while (index < payload.size) {
                val byte = payload[index].toInt() and 0xFF
                index++
                value = value or ((byte and 0x7F) shl shift)
                shift += 7
                if (byte and 0x80 == 0) break
            }
            when (tag ushr 3) {
                1 -> width = value
                2 -> height = value
                3 -> fps = value
            }
        }
        if (width <= 0 || height <= 0) return null
        return Triple(width, height, if (fps > 0) fps else 30)
    }

    /**
     * 仅 CarLife 侧干净重连一次（2026-12-02）：stop() 走优雅 FIN 让引擎清 mInited，
     * 短暂等待后 start() 重走握手 + 98386 + 98311。不碰 CarPlay 链路——
     * 本方法只操作本对象持有的 CarLife socket，上层会话完全不受影响。
     *
     * 必须异步：调用点在 cmdReader（读线程）里，同步 stop 会关掉自己的输入流。
     * [renegotiateTried] 在调用前置 true，重连用 [start] 的 internal=true 路径**不复位**它，
     * 所以同一会话绝不会二次重连（防死循环）。只有真正的新会话（外部调 start()）才复位。
     */
    private fun cleanReconnectOnce() {
        Thread {
            try {
                stop() // 优雅 FIN（closeAll 内 shutdownOutput）
                Thread.sleep(400)
                if (start(internal = true)) {
                    internalReconnecting = false // 新读线程已接管，恢复正常断链判定
                    log("CARLIFE: 干净重连完成——已重走握手并按申请尺寸重新协商")
                } else {
                    internalReconnecting = false
                    log("CARLIFE: 干净重连失败——引擎未接受，保持现状不再重试")
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                internalReconnecting = false
            }
        }.apply {
            isDaemon = true
            name = "carlife-clean-reconnect"
        }.start()
    }

    /**
     * 关闭所有通道。2026-12-02 起走**优雅 FIN 半关闭**：
     * 先对 CMD socket `shutdownOutput()` 发 TCP FIN，让手机引擎收到 EOF 后干净清理
     * 编码器状态（mInited），再短暂等待、最后逐个 close。
     *
     * 为什么不能直接 close：直接 RST 会让引擎以为链路异常，重连后第二次 98311
     * 可能被弹回旧尺寸 / SPS 未切换，车机侧就卡在旧画面。FIN 让引擎走正常退役路径。
     * 等待窗口只给 150ms——读线程 cmdReader 收到对端 EOF 会自然退出，不依赖这里。
     */
    private fun closeAll() {
        // 重入保护：cmdReader finally 与 cleanReconnect 后台线程可能同时进来，
        // 第二次必须跳过（否则会把刚重建的新 socket 又关掉）。
        if (!closeGuard.compareAndSet(false, true)) return
        // 先找 CMD socket（我们连 7240）发 FIN；sockets 的 key 是端口号 Int
        val cmdSocket = sockets[CarLifeProtocol.PORT_CMD]
        if (cmdSocket != null) {
            runCatching { cmdSocket.shutdownOutput() }
            // 等对端处理 EOF 并回 FIN；读线程也在这一段自然收尾。
            try {
                Thread.sleep(150)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        for ((_, socket) in sockets) runCatching { socket.close() }
        sockets.clear()
        cmdOut = null
        touchOut = null
        closeMicOutput()
    }

    private fun startReader(name: String, body: () -> Unit) {
        Thread({
            try {
                body()
            } catch (error: Exception) {
                log("CARLIFE: $name 异常 - ${error.message}")
            }
        }, name).apply {
            isDaemon = true
            start()
        }
    }

    private fun readU32(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)

    companion object {
        /** 音频包上限：192kHz 立体声 16bit 一包 100ms ≈ 76KB，留足余量。 */
        private const val MAX_AUDIO_PACKET = 256 * 1024

        /**
         * 触摸队列上限。正常情况队列长度是 1~2（worker 写得比车机发得快）；
         * 只有引擎消费卡住时才会涨，此时丢掉最老的 MOVE 比继续排队更有意义。
         */
        private const val TOUCH_QUEUE_MAX = 8

        /**
         * 触摸坐标安全上限：**不是**视频分辨率钳位。
         *
         * 坐标系是车机 display 坐标，由引擎自己乘 `getTouchXOffset()` 换算到手机屏。
         * 这里只挡住明显非法的超大值（protobuf varint 无长度限制，但超大坐标无意义）。
         */
        private const val TOUCH_COORD_MAX = 8191

        /** 单个视频帧上限（1080p 高码率 I 帧实测 < 400KB，留足余量）。 */
        private const val MAX_VIDEO_FRAME = 4 * 1024 * 1024

        private const val DEFAULT_AUDIO_RATE = 48_000

        /** 视频通道连上但多久不出帧就重发编码初始化。 */
        private const val NO_FRAME_REINIT_MS = 10_000L

        /** [OPPO] 「引擎还活着」判定窗：3 秒内有过任意 12B 包即认为在跑。 */
        private const val ENGINE_ALIVE_WINDOW_MS = 3_000L

        /** [OPPO] 引擎活着但连续 30 秒无画面时仍强拉一次编码器。 */
        private const val ENGINE_ALIVE_MAX_SILENT_MS = 30_000L

        /** [OPPO] PAUSE→START 之间的间隔。 */
        private const val IDR_RESCUE_PAUSE_MS = 150L

        /** [OPPO] PAUSE+START 连续失败几次后退回重建编码器。 */
        private const val MAX_IDR_RESCUES = 2

        /**
         * 98311 去重时间窗（毫秒）。
         *
         * 取 5s：要盖住握手期「SETUP 抢先发一条 + MD_INFO 延迟 2.4s 再发一条」这段
         * 天然重复；同时必须小于 [NO_FRAME_REINIT_MS]（10s），否则无帧看门狗会被
         * 自己的去重拦住、引擎永远不重建编码器。
         */
        private const val ENCODER_INIT_DEDUPE_MS = 5_000L

        /** 车机 GPS 最小下发间隔：NMEA 是 1Hz，900ms 既不漏样本也不重复。 */
        private const val CAR_GPS_MIN_INTERVAL_MS = 900L

        /** 有序初始化：最多等版本匹配这么久（MD_INFO 通常比版本匹配早到约 100ms）。 */
        private const val ORDERED_VERSION_WAIT_MS = 3_000L

        /**
         * 有序初始化：发完 98386 最多等多久确认。
         *
         * 实测确认回包 550~750ms（11:20 / 13:09 / 13:18 / 13:35 四次 0.55~0.73s），
         * 超时结束阻塞等待；有序模式保留待决 INIT，由真实 65570 确认回调续接，不抢先消耗首轮初始化。
         */
        private const val ORDERED_ACK_WAIT_MS = 2_000L

        /**
         * 收到 65544 后等多久做二次初始化。
         *
         * 必须等「引擎真的在出帧」之后再重建：13:48 那次首帧在 65544 之后 0.26s 才到，
         * 2.5s 足够引擎把编码器建好、码流跑起来。
         */
        private const val SETTLE_REINIT_DELAY_MS = 2_500L

        /** CONNECT_TYPE 探测：换档前等多久（必须 > 去重窗，且给本轮推流一点稳定时间）。 */
        private const val PROBE_SETTLE_MS = 6_000L

        /** 探测：发完 98386 等多久再发 98311（实测 65570 约 0.7s 回，留余量）。 */
        private const val PROBE_AFTER_FEATURE_MS = 1_500L

        /**
         * 探测：重发 98311 后等多久还没 65544 就算这一档「无回包」。
         *
         * 必须有这道兜底——某些 CONNECT_TYPE 引擎直接不理，没人回包就没人驱动下一档，
         * 探测会永久卡死在中途（画面一直黑着，还不知道卡在哪一档）。
         */
        private const val PROBE_REPLY_TIMEOUT_MS = 8_000L

        /** 探测失败后复位的档位（= `CarLifeProtocol.CONNECT_TYPE_WIFI`）。 */
        private const val PROBE_DEFAULT_TYPE = 5

        /**
         * 探测顺序：当前档打头，其余 1..8 依次跟上。
         *
         * 打头放当前值是为了先记录「基线」——不然日志里只有后面的失败档，
         * 看不出原本那一档到底给了什么尺寸。
         */
        internal fun probeCandidates(current: Int): IntArray {
            val start = current.coerceIn(1, 8)
            val out = ArrayList<Int>(8)
            out += start
            for (type in 1..8) if (type != start) out += type
            return out.toIntArray()
        }

        /**
         * 分辨率热更新要不要「让位」给首轮有序初始化。
         *
         * 为 true 时只更新申请值、不立刻重发 98311——那条 300ms 抢跑的热更新会赶在
         * 98386 确认前把引擎档位定死（13:09 / 11:20 / 13:35 三次会话都是这么丢的
         * 1412×654）。纯函数，便于单测把这条规则钉住。
         */
        internal fun shouldDeferHotResend(
            orderedInit: Boolean,
            firstInitSent: Boolean,
        ): Boolean = orderedInit && !firstInitSent

        /**
         * 有序初始化下首轮与重连 98311 统一遵守「版本匹配 + 98386 已确认」门禁。
         *
         * [ackTimedOut] 是超时逃生：为 98386 等满 [ORDERED_ACK_WAIT_MS] 仍无回音时置位，
         * 放行 98311。否则像历史 MGU-81 实车场景里那种从不发该经验信号的手机引擎会被
         * 永久拦在门外（1.2.51~1.2.53 黑屏根因）。默认 false，不改变既有调用语义。
         */
        internal fun canSendOrderedEncoderInit(
            orderedInit: Boolean,
            versionMatched: Boolean,
            featureConfigAcked: Boolean,
            ackTimedOut: Boolean = false,
        ): Boolean = !orderedInit || (versionMatched && (featureConfigAcked || ackTimedOut))

        /**
         * 被门禁压下的 98311 是否该超时逃生（2026-12-18）。
         *
         * [canSendOrderedEncoderInit] 解决的是「首轮压根没发」；这条解决的是「已经压下去了、
         * 但等的那条 65570 永远不会来」：视频口重连会 `pushFeatureConfig()` 把
         * `featureConfigAcked` 清回 false，此时 98311 只能挂 pending。若引擎不回 ACK，
         * pending 只能等 `flushPendingEncoderInit()` 被回调触发——而回调正是那条不会来的 65570。
         * 无帧看门狗的每次重发也走同一门禁，只会把 pending 再压一次，形成永久黑屏稳态。
         *
         * 等满 [ORDERED_ACK_WAIT_MS] 就认定这台引擎不回 ACK，放行一次；语义与
         * [canSendOrderedEncoderInit] 的 ackTimedOut 一致，但覆盖所有压 pending 的入口
         * （重连重建、热更新、看门狗重发），不要求每个调用点各写一遍超时循环。
         *
         * ⚠️ [versionMatched] 必须参与判定：逃生只豁免「等 98386 确认」，不豁免版本协商。
         * 视频口在版本协商完成前就可能重连并压 pending；若这里不看版本匹配，等满 2s 后
         * 会把 98311 抢在 MD_VERSION_MATCH 之前发出去，重新引入「未定版本先定档」的黑屏。
         */
        internal fun shouldEscapePendingEncoderInit(
            versionMatched: Boolean,
            orderedInit: Boolean,
            featureConfigAcked: Boolean,
            ackTimedOut: Boolean,
            pending: Boolean,
            waitedMs: Long,
            waitMs: Long = ORDERED_ACK_WAIT_MS,
        ): Boolean =
            versionMatched && orderedInit && pending && !featureConfigAcked && !ackTimedOut && waitedMs >= waitMs

        /**
         * 连续重发时的最大间隔（毫秒）。
         *
         * socket 存活时只重发 98311、次数不设上限——只有 socket 真的死了才走重连。
         */
        private const val MAX_REINIT_INTERVAL_MS = 60_000L

        /** 音频看门狗轮询间隔（毫秒）。 */
        private const val AUDIO_DOG_POLL_MS = 1_000L

        /** 9240 连续多久没 PCM 才怀疑「通道活着但没声音」（毫秒）。 */
        private const val SILENT_RECONNECT_MS = 20_000L

        /** 音频通道（重新）建立后的宽限期：给引擎把流推起来的时间，别刚连上就判沉默。 */
        private const val SILENT_GRACE_MS = 20_000L

        /** 沉默重连的退避步长：第 n 次重连后等 n×20 秒才允许下一次（20 / 40 / 60）。 */
        private const val SILENT_BACKOFF_MS = 20_000L

        /** 沉默重连最多试几次（收到 PCM 即清零）。 */
        private const val SILENT_MAX_ATTEMPTS = 3

        /** 「视频仍在正常出帧」的窗口（毫秒）；超过它说明整条链路都有事，不该只怪音频。 */
        private const val VIDEO_ALIVE_MS = 3_000L
        private const val TOUCH_RECONNECT_COOLDOWN_MS = 1_000L
        private const val TOUCH_FORCE_RETRY_MIN_MS = 200L

        // 端口清单固定为全量：**不要**因为「用不到某一路」就少连一个端口。
        // 2026-11-19 的教训——「只推音乐」档曾试过不连 9241，结果引擎照样接受 98311、
        // 回「启动推流」，却一直 0 帧；会话是多端口一起认的，缺一个就有被判定「不完整」
        // 的风险。要屏蔽播报，就在回调里丢掉它的 PCM（见 CarLifeHijack 的 directAudio），
        // 而不是不接这条连接。
        private val PORTS =
            intArrayOf(
                CarLifeProtocol.PORT_CMD,
                CarLifeProtocol.PORT_VIDEO,
                CarLifeProtocol.PORT_MEDIA,
                CarLifeProtocol.PORT_TTS,
                CarLifeProtocol.PORT_VR,
                CarLifeProtocol.PORT_TOUCH,
                CarLifeProtocol.PORT_DATA,
            )
    }
}
