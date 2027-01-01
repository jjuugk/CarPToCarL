package io.github.shaonialife.carptocar.carlife

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import io.github.shaonialife.carptocar.carplay.media.audio.AudioRatePreference
import io.github.shaonialife.carptocar.input.TouchDomainMapping
import io.github.shaonialife.carptocar.launcher.settings.DisplayPrefs
import io.github.shaonialife.carptocar.media.MediaSessionsState
import io.github.shaonialife.carptocar.protocol.media.VideoSink
import io.github.shaonialife.carptocar.session.CarNightMode
import io.github.shaonialife.carptocar.video.FirstFramePolicy
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「本地劫持原生 CarLife」总控 —— **可选**的增强画面来源。
 *
 * 2026-10-24 产品方向变更：默认画面来源回归 **CarPToCarL 自绘桌面**（CarPToCarL 自己扮演
 * 「CarLife+ 发送端」的内容角色，协议仍是 CarPlay/AirPlay，见 SessionController
 * 的自绘分支）。本模块降级为 opt-in：只有用户在设置里打开「本地 CarLife 劫持」
 * 才会守候 7240 并接管原生 CarLife+ 码流。
 *
 * 开启后的行为不变（劫持**先于**车机会话启动）：
 *
 * ```
 * 打开 App → prewarm()：只起一个「守候线程」，**不拉起 CarLife+**
 * 你手动打开 CarLife+ 点「无线连接」→ 7240 开始监听
 *          → 守候线程发现端口 → 冒充车机连上去 → 收到 H.264 并缓存最近一个 GOP
 * 点「连接车机」→ 会话 RECORD → startPassthrough() → attach()：把缓存 GOP 灌进去
 *          → 之后每帧实时直通（不重编码）
 * ```
 */
object CarLifeHijack {
    private const val PREFS = "settings"
    private const val KEY_ENABLED = "carlife_hijack_enabled"

    // ---- [OPPO] ColorOS Car+ 自动拉起 / 断连恢复参数 ----
    // 荣耀「引擎不能自动拉起」的结论不适用于 OPPO：ColorOS 的 Car+ 提供两个 exported
    // 入口，普通权限 startActivity 即可拉起 CarLife 通道并监听 7240。
    private const val KEY_AUTO_LAUNCH = "carlife_auto_launch"
    private const val LAUNCH_COOLDOWN_MS = 5_000L
    private const val LAUNCH_SETTLE_MS = 4_500L
    private const val PORT_LOST_GRACE_MS = 300L
    private const val RESCUE_INTERVAL_MS = 5_000L
    private const val ENGINE_SILENT_RESCUE_MS = 25_000L
    private const val ENGINE_BACKGROUND_GRACE_MS = 2_000L
    private const val MAX_ENGINE_SILENT_RESCUES = 3
    private const val CANVAS_REALIGN_ASPECT_TOLERANCE = 0.25

    /** 向 CarLife 引擎申请的编码帧率（60 = 跟手，30 = 省电）。 */
    private const val KEY_FPS = "carlife_fps"

    /**
     * 目标编码帧率（98311 field3 的申请值）。
     *
     * 2026-12-02 实车定谳：申请 60 在手机上只是回显、不生效——两台设备分别稳定在
     * 20fps / 30fps，由手机端「荣耀车联 → 投屏显示设置 → 帧率」的虚拟屏档位决定；
     * 车机端发 98316 fps=60 后手机既不回 65549 也不提速（官方 SDK 允许发 60，
     * 但手机 APP 侧 `VideoMsgHandler.changeFrameRate` 只收 3~30）。
     *
     * 申请值与手机端档位解耦，所以默认改为 **30**（PDF 7.2 的协议上限、
     * 也是实测能达到的较高档）；用户若把手机虚拟屏设成 60，实测可到 ~60fps，
     * 申请 30 不会成为瓶颈（真档位由手机端定，不是申请值）。
     */
    private const val DEFAULT_FPS = 30

    /** 98386 连接类型（5=WiFi；1~4 为 USB 等其它档位，用于试更高编码档）。 */
    private const val KEY_CONNECT_TYPE = "carlife_connect_type"

    /** 逗号分隔的帧率变更命令候选 id，用于实测反推协议命令号。 */
    private const val KEY_PROBE_IDS = "fps_probe_ids"
    private const val DEFAULT_CONNECT_TYPE = 5

    /**
     * CONNECT_TYPE 探测开关（默认开）。
     *
     * 只影响「引擎把申请尺寸降档」的场景：首轮确认值等于申请值时探测当场结束，
     * 正常车机完全无感。降档时才会轮换 1~8 去撞档位表，一轮会话内跑完。
     */
    private const val KEY_CONNECT_TYPE_PROBE = "carlife_connect_type_probe"

    /** 上次探测结论（一行汇总），便于事后查看而不必翻日志。 */
    private const val KEY_CONNECT_TYPE_PROBE_RESULT = "carlife_connect_type_probe_result"

    /**
     * 首轮初始化顺序（默认开）：**98386 确认之后**才发第一条 98311。
     *
     * 2026-11-04 实证：唯一拿到 1412×654 的那次会话（13:18:53），第一条 98311 是在
     * 引擎确认 98386 之后 0.45s 才发的；另外三次（11:20 / 13:09 / 13:35）都是热更新
     * 路径的 98311 抢在 98386 之前 300ms 发出，引擎当场按白名单定档 1280×720。
     * 关掉这个开关即回到「先 98311 再 98386」的老顺序，用于对照实验。
     */
    private const val KEY_ORDERED_INIT = "carlife_ordered_init"

    /**
     * 会话稳定后的二次初始化（默认开）。
     *
     * 首条 98311 往往早于引擎创建编码器，引擎只把它记成「申请值」、实际仍按默认档编
     * （65544 会原样回申请值，看着像成功，SPS 却还是 1280x720）。首帧之后补一次
     * 98386→98311，引擎在已有编码器上重建，尺寸才真的变。关掉即回到「只发一次」。
     */
    private const val KEY_SETTLE_REINIT = "carlife_settle_reinit"

    /**
     * 一次性迁移标记 v1（历史）：曾把劫持对老安装强制开启一次。
     *
     * 2026-10-24 方向变更后被 v2 取代：v2 把被 v1 强开的劫持一次性关回去，
     * 默认画面来源回归 CarPToCarL 自绘桌面。
     */
    private const val KEY_MIGRATED_ON = "carlife_hijack_default_on_v1"

    /** 一次性迁移标记 v2：劫持回归 opt-in，默认关闭（只执行一次）。 */
    private const val KEY_MIGRATED_OFF_V2 = "carlife_hijack_default_off_v2"

    /**
     * 一次性迁移标记 v3：劫持回归默认开启（只执行一次）。
     *
     * 2026-10-24 起画面唯一来源就是「本地劫持原生 CarLife」（自绘桌面已移除），
     * 关着劫持 = 永远黑屏，所以默认改回开启。老安装若被 v2 关掉过，这里一次性打开。
     */
    private const val KEY_MIGRATED_ON_V3 = "carlife_hijack_default_on_v3"

    /** 未接入会话时缓存的最大 GOP 字节数 / 帧数（约 2 秒 720p 的量级）。 */
    private const val MAX_GOP_BYTES = 6 * 1024 * 1024
    private const val MAX_GOP_FRAMES = 240

    /** 画面停摆观测：检查间隔 / 判定阈值（毫秒）。只记日志，不动引擎。 */
    private const val STALL_POLL_MILLIS = 2_000L
    private const val STALL_LOG_MILLIS = 8_000L

    private val running = AtomicBoolean(false)

    /**
     * 向 CarLife 引擎申请的编码帧率（98311 的 fps 字段 + 98316 帧率变更）。
     *
     * 初值取 [DEFAULT_FPS]（30）；[start] 时用偏好 `carlife_fps` 覆盖并 clamp 到 3..60。
     * 这只是「申请值」：实际出多少帧由荣耀虚拟屏的 `renderFrameRate` 决定——
     * 2026-12-02 两台设备实测分别稳定 20 / 30fps，与申请值无关。
     * 用户若把手机端「荣耀车联 → 投屏显示设置 → 帧率」设成 60，实测可到 ~60fps。
     */
    @Volatile
    private var requestedFps = DEFAULT_FPS

    /** 98386 里的 CONNECT_TYPE（默认 5=WiFi，可在偏好 carlife_connect_type 里改）。 */
    @Volatile
    private var connectType = 5

    /** 是否启用 CONNECT_TYPE 探测（偏好 `carlife_connect_type_probe`，默认关）。 */
    @Volatile
    private var connectTypeProbe = false

    /** 首轮初始化是否先等 98386 确认（偏好 `carlife_ordered_init`，默认开）。 */
    @Volatile
    private var orderedInit = true

    /**
     * 首帧之后是否补一次编码初始化（偏好 `carlife_settle_reinit`，默认关）。
     *
     * 13:53 实测：补的那条 98311 被引擎 1ms 内原样回显（1412x656@20），**没有重建**——
     * 引擎有活编码器时同样不认这个尺寸。留着只为复盘，默认关，别让它白掉几帧。
     */
    @Volatile
    private var settleReinit = false

    /** 帧率变更命令的候选 id（可由偏好覆盖）。 */
    private var probeIds: IntArray = CarLifeProtocol.FRAME_RATE_PROBE_IDS

    @Volatile
    private var client: CarLifeHuClient? = null

    @Volatile
    internal var navigationNowPlayingEnabled = false
        set(value) {
            field = value
            if (!value) client?.navigationDisplay?.clear()
        }

    internal fun navigationDisplay() = client?.takeIf { navigationNowPlayingEnabled && it.isRunning }?.navigationDisplay?.current()

    /** 当前会话的视频通道；为 null 时收到的帧只进 GOP 缓存。 */
    @Volatile
    private var sender: VideoSink? = null

    /**
     * 「当期首帧已送达 → 需要补一次 RECORD」的一次性标记。
     *
     * 车机让屏判据是「解码成功使 VideoState=active」。若 RECORD 之后先喂了一批旧帧
     * 或长时间没有画面，屏幕会话可能已被 `badFramesThreshold` 判进错误态；此后即使
     * 码流恢复健康，也需要在**真正写出当期第一帧之后**再补一次 RECORD 重新仲裁让屏。
     * 每轮会话只补一次（attach / 源重启置位，首帧送达后清位）。
     */
    @Volatile
    private var screenReactivateNeeded = false

    /** 当前设备是否走 OPPO / ColorOS 适配路径（prewarm 时按设备判定）。 */
    @Volatile
    private var oppoMode = false

    /** [OPPO] 上一次尝试拉起 Car+ 的时刻（uptimeMillis，0 = 还没拉过）。 */
    private var lastLaunchAtMs = 0L

    /** [OPPO] 累计成功拉起次数（诊断用）。 */
    private var launchCount = 0

    /** [OPPO] 连续失败次数：达到 6 次判定本机没有 Car+ 入口。 */
    private var launchFailStreak = 0

    /** [OPPO] 上次「引擎假活救援」的时刻（抑制外层重复拉起）。 */
    @Volatile
    private var lastEngineSilentRescueAtMs = 0L

    /** [OPPO] 引擎端口在听但零帧时自动重建 Car+ 的次数。 */
    private var engineSilentRescues = 0

    /** [OPPO] 是否已经成功接管过至少一次（冷启动引导 vs 断连恢复的分水岭）。 */
    @Volatile
    private var hijackEverSucceeded = false

    /** [OPPO] 7240 第一次消失的时刻（0 = 没在断连中）。 */
    @Volatile
    private var portLostAtMs = 0L

    /** [OPPO] 本轮断连已经救援拉起了几次。 */
    @Volatile
    private var rescueCount = 0

    /** [OPPO] 本轮断连已经打过「进入静默等待」的日志（防刷屏）。 */
    @Volatile
    private var portLostLogged = false

    /** [OPPO] 最近一次成功接管的时刻（统计会话存活时长）。 */
    @Volatile
    private var hijackStartedAtMs = 0L

    /** [OPPO] 累计断连次数（仅诊断用）。 */
    @Volatile
    private var disconnectCount = 0

    /** 当期首帧写进车机通道时回调上层（SessionController 补发 RECORD）。 */
    @Volatile
    var onVideoSourceRecovered: (() -> Unit)? = null

    /** 首帧成功送达后触发一次屏激活补发；回调在 CarLife 读线程上，投递由上层负责。 */
    private fun maybeReactivateScreen() {
        if (!screenReactivateNeeded) return
        screenReactivateNeeded = false
        logSink?.invoke("CARLIFE: 当期首帧已送达车机——通知上层补发 RECORD 重建屏激活")
        onVideoSourceRecovered?.invoke()
    }

    /**
     * 当前会话的音频 sink。
     *
     * 写方是 carlife-hijack 线程（[start] 里创建），读方是**媒体通知线程**
     * （[mediaPlaybackListener] 里的 `setPlaybackPaused`）。普通字段没有可见性保证，
     * 车机按暂停时可能读到 null 或已 stop 的旧实例，表现为「暂停联动时灵时不灵」。
     */
    @Volatile
    private var audioSink: CarLifeAudioSink? = null

    /**
     * TTS（导航播报）专用 sink。
     *
     * 为什么不复用 [audioSink]：TTS 是**独立音频流**（9241 端口），采样率常是 16k 单声道，
     * 而且不能套用「音乐暂停 → 丢残留 PCM」的联动——导航恰恰多在音乐暂停时播报。
     * 两者各自 configure，共用同一个 [io.github.shaonialife.carptocar.carplay.media.audio.AudioSender]
     * （feedPcm 逐包带采样率，由发送端重采样到 48k 立体声）。
     */
    @Volatile
    private var ttsSink: CarLifeAudioSink? = null

    private val audioPlaybackLock = Any()
    private val mediaPlayback = CarLifeMediaPlayback()
    private var mediaAudioActive = false
    private var navigationAudioActive = false

    /** 源侧音频播放态变化回调：(mediaActive, navigationActive, newMediaIntent)。 */
    @Volatile
    var onSourceAudioPlayback: ((Boolean, Boolean, Boolean) -> Unit)? = null

    private fun knownMediaPlaying(): Boolean? = if (MediaSessionsState.accessGranted) MediaSessionsState.nowPlaying?.playing else null

    private fun updateAudioPlayback(
        media: Boolean? = null,
        navigation: Boolean? = null,
        newMediaIntent: Boolean = false,
    ) {
        synchronized(audioPlaybackLock) {
            if (!newMediaIntent &&
                (media == null || media == mediaAudioActive) &&
                (navigation == null || navigation == navigationAudioActive)
            ) {
                return
            }
            if (media != null) mediaAudioActive = media
            if (navigation != null) navigationAudioActive = navigation
            replayAudioPlayback(newMediaIntent)
        }
    }

    /** 会话重连时重放当前源侧播放状态，避免把已有播放当成新的点击抢占收音机。 */
    fun replayAudioPlayback(newMediaIntent: Boolean = false) {
        synchronized(audioPlaybackLock) {
            onSourceAudioPlayback?.invoke(mediaAudioActive, navigationAudioActive, newMediaIntent)
        }
    }

    /**
     * 最近一次 `0x10035` 的**同批快照**：当前行、真实曲目、到达时刻。
     *
     * 三者必须同源。此前是三个独立的 `@Volatile`，先写「真实曲目」再写「当前行」再写
     * 时间戳——中间任何一个读点都能凑出「新歌词行 + 上一首的真实曲目 + 新的时间戳」
     * 这种不存在的组合，于是歌词会挂到刚切的那首歌上（跨批次混用）。
     */
    internal data class MediaInfoSnapshot(
        /** 当前行，可能本身就是歌词行。 */
        val latest: CarLifeMediaInfo,
        /** 最近一条**非歌词行**（真实歌名）；从没有过则为 null。 */
        val song: CarLifeMediaInfo?,
        /** 这条信息的到达时刻（`SystemClock.uptimeMillis()`）。 */
        val receivedAtMs: Long,
    )

    @Volatile
    internal var mediaInfoSnapshot: MediaInfoSnapshot? = null
        private set

    /** 最近一条 CarLife 媒体信息（0x10035，歌名/歌手/封面）。供 iAP2 0x5001 转发。 */
    val latestMediaInfo: CarLifeMediaInfo?
        get() = mediaInfoSnapshot?.latest

    /** 最近一条**非歌词行**的媒体信息（真实歌名）。 */
    val latestSongMediaInfo: CarLifeMediaInfo?
        get() = mediaInfoSnapshot?.song

    /**
     * 最近一条媒体信息的到达时刻（0 = 本轮还没收到过）。
     *
     * 歌词行只在「CarLife 还在推」时才有资格顶掉 MediaSession 的歌名，
     * 窗口长度见 [io.github.shaonialife.carptocar.carplay.iap2.NowPlayingSourcePolicy.LYRIC_WINDOW_MILLIS]。
     */
    val latestMediaInfoAtMillis: Long
        get() = mediaInfoSnapshot?.receivedAtMs ?: 0L

    /**
     * 最近一次播放进度（ms）与采样时刻（`SystemClock.elapsedRealtime()`）。
     *
     * 引擎每秒推一条 0x10036；两次之间由上层按墙钟外推，车机进度条才连续走。
     * 0 = 本轮还没收到过可用进度（解析失败或引擎停推）。
     */
    @Volatile
    var latestMediaProgressMs: Int = 0
        private set

    @Volatile
    var latestMediaProgressAtMs: Long = 0L
        private set

    /** 播放进度监听（每收到一条合法 0x10036 触发一次，约每秒）。 */
    private val mediaProgressListeners = java.util.concurrent.CopyOnWriteArrayList<(Int) -> Unit>()

    fun addMediaProgressListener(listener: (Int) -> Unit) {
        mediaProgressListeners.add(listener)
    }

    fun removeMediaProgressListener(listener: (Int) -> Unit) {
        mediaProgressListeners.remove(listener)
    }

    private fun onMediaProgress(progressMs: Int) {
        latestMediaProgressMs = progressMs
        latestMediaProgressAtMs = android.os.SystemClock.elapsedRealtime()
        mediaProgressListeners.forEach { runCatching { it(progressMs) } }
    }

    /** 媒体信息变化监听（歌名/歌手变化时触发）。 */
    private val mediaInfoListeners = java.util.concurrent.CopyOnWriteArrayList<(CarLifeMediaInfo) -> Unit>()

    fun addMediaInfoListener(listener: (CarLifeMediaInfo) -> Unit) {
        mediaInfoListeners.add(listener)
    }

    fun removeMediaInfoListener(listener: (CarLifeMediaInfo) -> Unit) {
        mediaInfoListeners.remove(listener)
    }

    /**
     * 最近一条 CarLife 导航诱导（0x10030，转向/路名/距离）。
     *
     * 与媒体信息一样做成「状态 + 监听器」：状态供 iAP2 侧在收到 0x5200 订阅时
     * 立即补一帧，监听器供上层在每条诱导到达时主动推 0x5201/0x5202。
     */
    @Volatile
    var latestNaviNextTurn: CarLifeNaviNextTurn? = null
        private set

    @Volatile
    var latestNaviNextTurnAtMs: Long = 0L
        private set

    /** 累计收到的诱导条数（含开始/结束），仅供日志与诊断。 */
    @Volatile
    var naviNextTurnCount: Int = 0
        private set

    /**
     * CarLife+ 引擎控制通道意外断开（非本进程主动停止）。
     *
     * 上层收到后同步补发 iAP2 0x5201 清除帧，避免 HUD 等 DiPlay 30s 陈旧兜底才消失。
     */
    @Volatile
    var onNaviSourceDisconnected: (() -> Unit)? = null

    private val naviNextTurnListeners =
        java.util.concurrent.CopyOnWriteArrayList<(CarLifeNaviNextTurn) -> Unit>()

    fun addNaviNextTurnListener(listener: (CarLifeNaviNextTurn) -> Unit) {
        naviNextTurnListeners.add(listener)
    }

    fun removeNaviNextTurnListener(listener: (CarLifeNaviNextTurn) -> Unit) {
        naviNextTurnListeners.remove(listener)
    }

    /**
     * 调试注入：把一条导航诱导按**真实路径**扇出。
     *
     * 走 [onNaviNextTurn]，所以 `latestNaviNextTurn`、计数、所有监听器（CarPlay 的 iAP2
     * 与 AA 的 `NavigationStatusService`）看到的与引擎真推 `0x10030` 完全一致。
     * 只给 debug 注入通道用——DHU 不会导航，没有这个入口就无法验证仪表箭头。
     */
    fun injectNaviNextTurn(info: CarLifeNaviNextTurn) = onNaviNextTurn(info)

    private fun onNaviNextTurn(info: CarLifeNaviNextTurn) {
        latestNaviNextTurn = info
        latestNaviNextTurnAtMs = android.os.SystemClock.elapsedRealtime()
        naviNextTurnCount++
        naviNextTurnListeners.forEach { runCatching { it(info) } }
    }

    private var worker: Thread? = null

    /**
     * 音乐会话状态监听：车机按暂停 → 手机音乐 App PAUSED → [MediaSessionsState] 触发这里
     * → 联动 [CarLifeAudioSink.setPlaybackPaused] 截断/放行音频。prewarm 时注册一次，stop 时移除。
     */
    private val mediaPlaybackListener: () -> Unit = {
        synchronized(audioPlaybackLock) {
            if (!running.get()) return@synchronized
            val playing = knownMediaPlaying()
            mediaPlayback.onSessionPlayback(playing)
            audioSink?.setPlaybackPaused(
                !mediaPlayback.canForwardPcm,
                indefinite = mediaPlayback.pauseHeldByCar,
                autoRelease = mediaPlayback.pauseAutoRelease,
            )
            updateAudioPlayback(media = mediaPlayback.playing)
        }
    }

    private fun publishAudioSource(
        sink: CarLifeAudioSink,
        navigationSink: CarLifeAudioSink,
    ): Boolean =
        synchronized(audioPlaybackLock) {
            if (!running.get()) return@synchronized false
            audioSink = sink
            ttsSink = navigationSink
            mediaPlayback.reset()
            val playing = knownMediaPlaying()
            mediaPlayback.onSessionPlayback(playing)
            sink.setPlaybackPaused(
                !mediaPlayback.canForwardPcm,
                indefinite = mediaPlayback.pauseHeldByCar,
                autoRelease = mediaPlayback.pauseAutoRelease,
            )
            updateAudioPlayback(media = mediaPlayback.playing, navigation = false)
            true
        }

    private fun retireAudioSource(
        sink: CarLifeAudioSink,
        navigationSink: CarLifeAudioSink,
    ) {
        synchronized(audioPlaybackLock) {
            if (audioSink === sink) {
                audioSink = null
                mediaPlayback.transportChanged()
                updateAudioPlayback(media = mediaPlayback.playing)
            }
            if (ttsSink === navigationSink) {
                ttsSink = null
                updateAudioPlayback(navigation = false)
            }
        }
    }

    /** 会话日志出口（prewarm 时注入）。 */
    @Volatile
    private var logSink: ((String) -> Unit)? = null

    /** 车机通告的视图尺寸（触摸报文坐标系），由会话建立时写入。 */
    @Volatile
    private var viewW = 0

    @Volatile
    private var viewH = 0

    /**
     * 「触摸域自适应」开关（设置项，**默认关**；见 `DisplayPrefs.adaptiveTouchDomain`）。
     *
     * 开启后，若车机 HID 上报的坐标域明显大于视图域（观测上限超出），
     * 就按观测上限把上报域线性缩到视图域——专治「点右侧总落到右边缘」的漂移。
     * 关闭时 `handleTouch` 完全保持原样透传，行为与历史版本一致。
     */
    @Volatile
    var adaptiveTouchDomain: Boolean = false

    /**
     * 本次手势锁定的映射域（0 = 不映射）。
     *
     * 观测上限会随手指移动增长，逐帧重算会让一笔拖拽中途比例跳变、落点抖动，
     * 所以在 DOWN 时算一次、整笔复用（见 `TouchDomainMapping`）。
     */
    private var gestureDomainW = 0
    private var gestureDomainH = 0

    /** 上一次因「映射域变化」打过日志的域值（-1 = 尚未打过），避免每笔手势刷屏。 */
    private var loggedDomainW = -1
    private var loggedDomainH = -1

    /**
     * 当前画布尺寸（触摸报文坐标系）；未接管时为 0。
     *
     * 给需要**合成**触点的路径用（旋钮 → 滑动手势，见
     * [io.github.shaonialife.carptocar.input.KnobRouter]）：合成触点没有车机报文可参照，
     * 只能按画布中心算落点。
     */
    val canvasWidthPx: Int get() = viewW

    /** 见 [canvasWidthPx]。 */
    val canvasHeightPx: Int get() = viewH

    /**
     * 车机真实分辨率（编码分辨率申请）。
     *
     * 缓存原因见 [setRequestedResolution]：AirPlay SETUP 早于 CarLife 握手完成，
     * 若只转发给当时还不存在的 client 会丢失。0 表示未收到过车机通告。
     */
    @Volatile
    private var requestedW = 0

    @Volatile
    private var requestedH = 0

    /** [OPPO] 车机画布与引擎实编尺寸比例差太多时，待执行的一次对齐重建。 */
    @Volatile
    private var pendingCanvasRealign: Pair<Int, Int>? = null

    /** [OPPO] 已为哪套车机画布做过对齐重建。 */
    @Volatile
    private var canvasRealignTriedFor: Pair<Int, Int>? = null

    /**
     * 首轮 `98311` 要报的编码分辨率 = **上次连过的车机画布**（[CarCanvasMemory]）。
     *
     * 引擎只在创建编码器之前认 98311 的宽高，而 CarLife+ 端口一开我们就得握手
     * （此时还没连车机、拿不到 `/info` 画布），首轮必然早于画布到达。所以只能用
     * 「上次的画布」抢在引擎建编码器之前把值报对：同一台车第二次起就按画布编码。
     * 无缓存时保持引擎默认 1280×720。
     */
    @Volatile
    private var initialCanvasW = CarCanvasMemory.DEFAULT.first

    @Volatile
    private var initialCanvasH = CarCanvasMemory.DEFAULT.second

    /** prewarm 时拿到的应用上下文，用于落盘「车机画布」（见 [setRequestedResolution]）。 */
    @Volatile
    private var appContext: android.content.Context? = null

    /** 触摸按下状态（HID 只给 down 布尔，需要自己合成 DOWN/MOVE/UP）。 */
    @Volatile
    private var touchPressed = false

    // ---- 双指（HID 槽 1）----
    //
    // 单点消息 0x68002/3/4 的负载是 CarlifeTouchSinglePoint{x,y}，没有指针概念，
    // 第二根手指无从表达。旧实现直接 `if (slot != 0) return true` 把它吞掉，
    // 所以双指缩放完全没反应。双指手势改走复合动作 0x68001
    // （负载 CarlifeTouchAction{action,x,y}，action 是原始 MotionEvent 动作码，
    // 指针索引在高字节），单指仍走已验证的单点通道，互不影响。

    /** 槽 1 是否按住。 */
    private var slot1Down = false

    /** 槽 1 最近坐标（视频域）。 */
    private var slot1X = 0
    private var slot1Y = 0

    /** 本次手势是否已切换到复合动作通道（从第二根手指按下的那一刻起，直到整笔结束）。 */
    @Volatile
    private var multiActive = false

    /** 本次双指手势内已发出的 MOVE 条数（日志节流 + 摘要用）。 */
    private var multiMoves = 0

    private var lastTouchAt = 0L
    private var touchCount = 0

    /** 按下点（视频坐标），用于短促点击的坐标回吸。 */
    private var downX = 0
    private var downY = 0

    /** 本次按下的起始时刻（点击判定用）。 */
    private var tapStartedAt = 0L

    /** 最近一次真正发出的坐标（补发 UP / 超时清理用）。 */
    private var lastMoveX = 0
    private var lastMoveY = 0

    /** 本次手势内已发送的 MOVE 条数（手势日志用）。 */
    private var gestureMoves = 0

    /** 本次手势起始时刻（手势日志用）。 */
    private var gestureStartAt = 0L

    /** 观测到的上报坐标最大值，用于发现「上报域 ≠ 视图域」。 */
    private var observedMaxX = 0
    private var observedMaxY = 0

    /** 未开启音频通道时被丢弃的 PCM 累计字节（限频提示）。 */
    private var audioDroppedBytes = 0L
    private var lastAudioDropLog = 0L

    /**
     * 「引擎还在推 PCM，但这条音频通道**已经建成又停了**」的累计次数与最近时刻。
     *
     * 与上面 [audioDroppedBytes] 的区别是**成因**：这里是「本来有流、被 stop 掉了」
     * （发包失败、拆链收尾没建回来），而不是「本次连接没要声音」。前者是可自愈的故障，
     * 后者是用户的意图——两者混在一起自动重建就变成瞎折腾。
     *
     * 2026-11-21 现场：`Message too long` 之后音频流被 stop，此后 10 分钟里引擎每 10 秒
     * 推一次 PCM、每 10 秒丢一次，日志喊了 60 遍「音频流已停」却没有任何人接手，
     * 用户只能手动重启。这个计数器就是给 [io.github.shaonialife.carptocar.carplay.SessionController]
     * 的音频自愈看门狗用的信号源。
     */
    @Volatile
    var audioDeadDrops: Int = 0
        private set

    /** 最近一次「音频流已停但仍收到 PCM」的 uptimeMillis；0 = 从来没有过。 */
    @Volatile
    var audioDeadDropAtMillis: Long = 0L
        private set

    /** 自愈重建成功后清零（否则看门狗会拿着旧计数马上又触发一次）。 */
    fun resetAudioDeadDrops() {
        audioDeadDrops = 0
        audioDeadDropAtMillis = 0L
    }

    /** 最近一个 GOP 缓存（从关键帧起），供会话建立瞬间「补历史帧」。 */
    private val gop = ArrayDeque<Pair<ByteArray, Boolean>>()
    private var gopBytes = 0
    private val gopLock = Any()

    /** 串行化缓存 GOP 回放与实时帧投递，保证 VideoConfig 与首个 IDR 严格先于后续 P 帧；收尾保持无锁以便打断阻塞写。 */
    private val videoDeliveryLock = Any()

    /**
     * 最近一次见到的 SPS+PPS（含起始码）。
     *
     * CarLife 引擎**只在编码器刚初始化时**的那一个 IDR 里带 SPS/PPS，之后的周期性 IDR
     * （码率自适应会频繁插入）只有裸 IDR 片。若会话恰好在「带 SPS 的那帧」已经滚出缓存
     * 之后才建立，`VideoSender` 的 configSent 会永远为 false → **每一帧都被丢弃**，
     * 表现为「车机连上了但永久黑屏」（2026-10-24 实机复现：已补 8 帧 / 实际推送 0）。
     * 所以这里把 SPS/PPS 单独留存，遇到裸 IDR 时临时补回去。
     */
    @Volatile
    private var spsPps: ByteArray? = null

    /** 已收到过至少一帧（用于 UI 判断「可以连车机了」）。 */
    @Volatile
    var hasVideo: Boolean = false
        private set

    /** 已劫持并收到流（车机连接前就该为 true）。 */
    val isStreaming: Boolean get() = running.get() && client?.isRunning == true && hasVideo

    /**
     * CarLife 引擎当前宣告的媒体 PCM 采样率（Hz）；0 = 尚未宣告。
     *
     * 供 UI 与车机协商档采样率并列显示，一眼看出是否发生 44.1↔48 重采样。
     */
    val mediaSourceSampleRate: Int
        get() = synchronized(audioPlaybackLock) { audioSink?.sourceSampleRate ?: 0 }

    /**
     * 最近 10s 内源侧**真的出过视频帧**。判定一律以真实视频流为准（用户明确要求）：
     * [hasVideo] 一旦置位只会在断开/重启路径复位，源中途停摆（来电、引擎不出帧）时
     * 它仍挂着 true，会误导「未劫持/已劫持」的判断；本属性带新鲜度，不会。
     */
    val sourceActive: Boolean
        get() =
            lastSourceFrameAt > 0 &&
                android.os.SystemClock.uptimeMillis() - lastSourceFrameAt < 10_000

    /** 已成功写进车机通道的帧数（区分「握手成功」与「车机真在收画面」）。 */
    @Volatile
    var framesDelivered: Long = 0
        private set

    private var firstDeliverLogged = false
    private var deliverWindowStart = 0L
    private var deliverWindowFrames = 0
    private var deliverWindowBytes = 0
    private var recvWindowFrames = 0
    private var recvWindowKeys = 0
    private var recvWindowBytes = 0

    /** 最近一次收到 CarLife 视频帧的时刻（uptimeMillis）；0 = 本轮还没收到过。 */
    @Volatile
    private var lastSourceFrameAt = 0L

    /** 1 秒滚动窗口的帧数与起点，供自动拉起闸门判断「真实画面是否在流」。 */
    @Volatile
    private var fpsWindowStart = 0L

    @Volatile
    private var fpsWindowFrames = 0

    /**
     * 最近 1~2 秒的源侧实测帧率；0 = 没帧或已经停摆。
     *
     * 与 [isStreaming] 的区别：后者只看「曾经收到过帧」，欢迎页那种恒定 ~10KB 静止帧
     * 也会置位；这里按真实帧数算速率，能区分「真画面在流」和「引擎只送欢迎页/心跳帧」。
     */
    val recentSourceFps: Float
        get() {
            val start = fpsWindowStart
            val frames = fpsWindowFrames
            val age = android.os.SystemClock.uptimeMillis() - start
            if (start <= 0L || frames <= 0 || age <= 0L || age > 2_000L) return 0f
            return frames * 1_000f / age
        }

    /**
     * 画面源是否已被真正接管：连上引擎 **且** 实测帧率超过 [minFps]。
     *
     * 自动拉起画面源门禁用它：低帧率（欢迎页/心跳帧）不算接管，仍允许拉起连接页恢复；
     * 真画面在流时绝不拉起——重开系统车联页会重启引擎、切断 7240 上的活链路。
     */
    fun hasLiveSource(minFps: Float = 10f): Boolean = isActive && recentSourceFps > minFps

    /** 本次停摆的起点（0 = 当前没在停摆）。用于「只记一次 + 恢复时报时长」。 */
    @Volatile
    private var stallSince = 0L

    /** 收到的帧序号（看门狗用差分量算帧率，不依赖 wall clock 对齐）。 */
    @Volatile
    private var frameSeq = 0L

    /** 车机通道是否已接上（画面正在直通）。 */
    val isAttached: Boolean get() = sender != null

    /** 劫持是否活跃（兼容旧调用点：触摸路由据此切换目标）。 */
    val isActive: Boolean get() = running.get() && client?.isRunning == true

    /**
     * 把一条车机定位转给 CarLife+（0x18010）。
     *
     * 由 [SessionController] 在 iAP2 0xFFFB（LocationInformation）到达时调用；
     * 未接管 / 引擎未连上时返回 false，调用方按「本轮没有车机定位」处理即可。
     */
    fun sendCarGps(fix: CarGpsFix): Boolean = client?.sendCarGps(fix) ?: false

    /**
     * 把 CarPlay 车机的昼夜状态送进手机 CarLife+ 引擎（0x18078 主题切换）。
     *
     * 未接管 / 引擎未连上时返回 false。注意命令必须经调用方的 CarLife 命令线程池
     * 投递（[SessionController] 里是 `carLifeCommandSender`），不能占 iAP2 收帧线程。
     */
    fun sendThemeChange(night: Boolean): Boolean = client?.sendThemeChange(night) ?: false

    /**
     * 车机语音键 → CarLife 硬键 `0x68008`（AMcar 同款）。
     *
     * 按用户 2026-11-24 的「全盘照抄」决定，起识别退回 `keycode=33 (0x21)`，
     * 收尾发 `keycode=34 (0x22)`；不再走 1.2.78 引入的 `0x10066`。
     * 两条都只写控制通道：CarLife+ 用**手机自己的麦克风**识别，不牵扯音频通道。
     */
    fun sendVoiceKey(keycode: Int = CarLifeProtocol.HardKey.VR_START): Boolean = client?.sendHardKeyCode(keycode) ?: false

    /**
     * 车机语音键 → `0x68008` 的 **touch 通道（9340）**版本（2026-11-30 起语音键默认走这条）。
     *
     * 与 [sendVoiceKey]（command 通道 7240）的区别同旋钮：[sendKnobHardKey] 的注释里
     * 已定谳「0x68008 属 touch 类消息，走 command 通道写出成功但引擎不处理」。
     */
    fun sendVoiceKeyOnTouch(keycode: Int = CarLifeProtocol.HardKey.VR_START): Boolean = client?.sendVoiceHardKeyOnTouch(keycode) ?: false

    /**
     * `0x10066 HU_VOICE_CONTROL`（命令通道）：发完 `VR_START` 800ms 内没等到引擎
     * `语音=1` 时补一条启动指令，也是「硬键被引擎判无效」时的兜底。
     */
    fun sendVoiceControl(
        command: Int,
        opt: Int,
    ): Boolean = client?.sendVoiceControl(command, opt) ?: false

    /**
     * 旋钮硬键 → touch 通道（9340）。开源实证 0x68008 属 touch 类消息，
     * 之前走 command 通道 socket 写成功但引擎不处理，见
     * [CarLifeHuClient.sendKnobHardKeyOnTouch] 的定谳注释。仅旋钮 debug 用。
     */
    fun sendKnobHardKey(keycode: Int): Boolean = client?.sendKnobHardKeyOnTouch(keycode) ?: false

    /**
     * 打开 9242 的麦克风写回器（AMcar 实验桥）。未接管 / 端口连不上时返回 null；
     * 关闭时由 [closeSocket] 一并释放 9242 写通道。
     */
    internal fun openMicWriter(
        closeSocket: () -> Unit,
        failed: () -> Unit,
    ): AmcarMicWriter? {
        val out = client?.openMicOutput() ?: return null
        return AmcarMicWriter(
            output = out,
            closeSocket = {
                client?.closeMicOutput()
                closeSocket()
            },
            failed = failed,
        )
    }

    /**
     * 车机媒体键 → CarLife 硬键（0x68008），供无通知监听授权或第三方播放器场景兜底。
     *
     * **只该用于播放/暂停类**（调用方 [SessionController.dispatchMediaKey] 用
     * [io.github.shaonialife.carptocar.input.MediaKeyRoute.carLifeHardKeyTakes] 做白名单）。
     * 切歌走这里等于把按键丢掉：硬键在本车机的引擎上是「写出成功、没有回执」——
     * 2026-11-16 日志里 9 次 `车机硬键 0x10/0x0F` 之后无 `0x10035`、无音频格式重告、
     * PCM 电平不变。1.2.42 曾让切歌也走这里并直接 `return`，方控因此整体失灵。
     *
     * @return 播放/暂停类为「源侧确实在播（或确实在放）」；其余键为**报文是否写出成功**，
     *   **不代表引擎执行了**。调用方不能拿它当前置门禁挡住后面的系统焦点路由。
     */
    fun sendMediaKey(androidKeyCode: Int): Boolean {
        val hardKey =
            when (androidKeyCode) {
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> CarLifeProtocol.HardKey.SEEK_ADD
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> CarLifeProtocol.HardKey.SEEK_SUB
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> CarLifeProtocol.HardKey.MEDIA_START
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
                android.view.KeyEvent.KEYCODE_MEDIA_STOP,
                -> CarLifeProtocol.HardKey.MEDIA_STOP
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    val playing =
                        synchronized(audioPlaybackLock) {
                            knownMediaPlaying() ?: mediaPlayback.playing
                        }
                    if (playing) {
                        return pauseMediaFromCar("车机播放/暂停键")
                    } else {
                        return resumeMediaFromCar("车机播放/暂停键")
                    }
                }
                else -> return false
            }
        return client?.sendHardKeyCode(hardKey) ?: false
    }

    /**
     * 车机主动拿走或静音借用主音频时暂停手机端媒体播放，并立即排空排队中的媒体 PCM。
     *
     * 同时走 `MediaSessionsState`（系统活跃会话直投）与 CarLife `HardKey.MEDIA_STOP (0x20)` +
     * `HU_PAUSE_MEDIA (0x1800E)`（幂等暂停，非翻转键），保证未授予通知使用权时也能真正停住音乐。
     *
     * @return 调用前源侧确实处于播放态时返回 true（供上层记录「是否由本次车机静音暂停」）。
     * @param autoRelease true = 临时借用（BORROWED_CONSTRAINED）：超时且主音频归还后自动放行 PCM；
     *   永久接管（TAKEN_PERMANENTLY）保持 false，真让出、不自动放行，避免与车机原声双声。
     */
    fun pauseMediaFromCar(
        reason: String,
        autoRelease: Boolean = false,
    ): Boolean {
        val wasPlaying: Boolean
        synchronized(audioPlaybackLock) {
            wasPlaying = (knownMediaPlaying() ?: mediaPlayback.playing) || mediaAudioActive
            mediaPlayback.onCarPause(autoRelease = autoRelease)
            audioSink?.setPlaybackPaused(true, indefinite = true, autoRelease = autoRelease)
            audioSink?.clearPendingPcm()
            updateAudioPlayback(media = false)
        }
        val pauseAction = MediaSessionsState.transportActionFor(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        val sessionDispatched = pauseAction >= 0 && MediaSessionsState.dispatchTransport(pauseAction)
        val hu = client
        hu?.noteMediaExpectationChanged()
        val hardKeySent = hu?.sendHardKeyCode(CarLifeProtocol.HardKey.MEDIA_STOP) == true
        hu?.sendPauseMedia()
        if (wasPlaying || sessionDispatched || hardKeySent) {
            logSink?.invoke(
                "CARLIFE: $reason → 暂停媒体播放（wasPlaying=$wasPlaying session=$sessionDispatched hardKey=$hardKeySent）",
            )
        }
        return wasPlaying
    }

    /**
     * 当前 PCM 是否正被「车机侧暂停」拦着（通话/静音接管过主音频）。
     *
     * 只用于排障与「通话结束后要不要解门禁」这类判断，不参与发流决策。
     */
    fun isCarPauseHeldByCar(): Boolean = synchronized(audioPlaybackLock) { mediaPlayback.pauseHeldByCar }

    /**
     * 只解除「车机侧暂停」的 PCM 门禁，**不**向播放器补发任何按键。
     *
     * 与 [resumeMediaFromCar] 的区别：那个会真的按下播放键（适合「用户要声音回来」的
     * 手动三连击/车机归还信号），本方法只做「别再丢 PCM 了」这件事。用于「用户按了重启、
     * 但音乐本来就在播」的场景——旧实现里重启只在 `nowPlaying.playing != true` 时才解门禁，
     * 于是「音乐在播 + 门禁卡死」这一支重启完仍然无声（2026-12-01 用户反馈「按了重启也不行」）。
     */
    fun releaseCarPauseGate(reason: String) {
        synchronized(audioPlaybackLock) {
            audioSink?.setPlaybackPaused(false)
            mediaPlayback.onCarResume()
            updateAudioPlayback(media = mediaPlayback.playing)
        }
        logSink?.invoke("CARLIFE: $reason → 解除车机侧暂停门禁，恢复放行 PCM")
    }

    /**
     * 车机解除静音归还主音频时恢复此前被静音暂停的媒体播放。
     */
    fun resumeMediaFromCar(reason: String): Boolean {
        synchronized(audioPlaybackLock) {
            audioSink?.setPlaybackPaused(false)
            mediaPlayback.onCarResume()
            val playing = mediaPlayback.playing
            updateAudioPlayback(media = playing, newMediaIntent = playing)
        }
        val playAction = MediaSessionsState.transportActionFor(android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
        val sessionDispatched = playAction >= 0 && MediaSessionsState.dispatchTransport(playAction)
        val hu = client
        hu?.noteMediaExpectationChanged()
        val hardKeySent = hu?.sendHardKeyCode(CarLifeProtocol.HardKey.MEDIA_START) == true
        logSink?.invoke("CARLIFE: $reason → 恢复媒体播放（session=$sessionDispatched hardKey=$hardKeySent）")
        return sessionDispatched || hardKeySent
    }

    /**
     * 当前 CarLife **引擎确认**的编码分辨率（65544 回显值），prewarm 阶段即可用于
     * 计算推流画布。
     *
     * 这是「码流有多大」，**不是 VideoConfig 声明的依据**：真车按车机画布（`/info`
     * `displays[0]`）建解码器，声明跟码流走时，引擎一旦白名单降档（申请 1412×654
     * 实编 1280×720）车机就会拿 720p 画布去解 1412×654 的屏 → 整屏黑
     * （2026-11-04 奥迪 3810 实测）。声明请用 [SessionController] 传给 VideoSender 的
     * `canvasSize`，这里只作为没有画布信息时的兜底。触摸映射请用 [touchVideoSize]。
     */
    val videoSize: Pair<Int, Int>
        get() = client?.negotiatedSize ?: (1280 to 720)

    /**
     * 码流真实分辨率（SPS），**仅用于诊断与画面比例判断，不参与触摸映射**。
     *
     * v0.2.15 曾用它当触摸基准，是错的：引擎 `getTouchXOffset()` 的输入域是车机容器坐标，
     * 换算在引擎侧完成，我们再按码流缩一次就是二次缩放。v0.2.17 起触摸坐标原样透传。
     */
    val touchVideoSize: Pair<Int, Int>
        get() = client?.videoSize ?: (1280 to 720)

    /**
     * 码流**实际**分辨率（SPS 解析值）；还没解析到 SPS 时返回 null。
     *
     * 与 [videoSize] 的区别：那是「跟引擎谈定的档位」，引擎可能按白名单降档编码
     * （申请 1412×654 实编 1280×720，2026-10-29 日志实证）。界面要显示「真实在推
     * 多少」，必须用这个；没确认就返回 null，绝不能拿协商值冒充实际值。
     */
    val actualStreamSize: Pair<Int, Int>?
        get() = client?.let { if (it.videoSizeConfirmed) it.videoSize else null }

    /** SPS 确认/变更时回调（上层刷界面、更新落盘快照）。 */
    @Volatile
    var onActualStreamSize: ((Int, Int) -> Unit)? = null

    /**
     * 引擎语音会话开始/结束（`语音(4)` 模块边沿）。
     *
     * 上层据此上报 CarPlay `Speech` 应用态——**这是「手机正在收音」的唯一信源**，
     * 车机只有收到它才会把自己的音源收起来（AIS Table 23-56）。
     */
    @Volatile
    var onVoiceSession: ((Boolean) -> Unit)? = null

    /**
     * 引擎请求/结束使用车机麦克风（0x10024 / 0x10023）。
     * AMcar 实验桥接线用；未接时引擎侧报文只记日志。
     */
    @Volatile
    var onCarMicRequest: ((Boolean) -> Unit)? = null

    /**
     * 语音会话期间收到一包 TTS PCM（9241）。上层据此区分「助手正在说话」与「正在收音」。
     *
     * 高频回调（每包一次）：实现里只许更新时间戳，不能做任何阻塞动作。
     */
    @Volatile
    var onSpeechAudio: (() -> Unit)? = null

    fun isEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // v3 迁移：画面唯一来源就是 CarLife 劫持，默认改回开启。老安装若被 v2 关掉过，
        // 这里一次性打开；之后完全尊重用户在设置里的选择。
        if (!prefs.getBoolean(KEY_MIGRATED_ON_V3, false)) {
            prefs
                .edit()
                .putBoolean(KEY_ENABLED, true)
                .putBoolean(KEY_MIGRATED_ON_V3, true)
                .apply()
        }
        return prefs.getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    /**
     * 开始守候本机 CarLife+（**不拉起任何应用**，也不需要视频会话）。
     *
     * 只在后台轮询 7240：用户自己进 CarLife+ 点「无线连接」后端口一开就被接管。
     * 可在 App 启动时调用；重复调用安全（已在跑直接返回 true）。
     * 成功只代表「守候线程已启动」，真正连上后 [isStreaming] 才变 true。
     */
    fun prewarm(
        context: Context,
        log: (String) -> Unit,
    ): Boolean {
        if (running.get()) return true
        running.set(true)
        logSink = log
        appContext = context.applicationContext
        oppoMode = OppoCompat.isOppo(context)
        log(
            if (oppoMode) {
                "CARLIFE: 检测到 OPPO / ColorOS —— 启用 Car+ 自动拉起与 OPPO 引擎适配"
            } else {
                "CARLIFE: 非 OPPO 设备 —— 保持官方 CarLife 等待/协议路径"
            },
        )
        // 上次连过的车机画布：首轮 98311 就按它申请，引擎才有可能在建编码器时就用对尺寸
        // （详见 CarCanvasMemory 的说明）。没有缓存 = 首次连这台车，只能先用默认 1280×720。
        val cachedCanvas = CarCanvasMemory.last(context)
        initialCanvasW = cachedCanvas?.first ?: CarCanvasMemory.DEFAULT.first
        initialCanvasH = cachedCanvas?.second ?: CarCanvasMemory.DEFAULT.second
        log(
            if (cachedCanvas != null) {
                "CARLIFE: 上次车机画布 ${cachedCanvas.first}×${cachedCanvas.second}（缓存）" +
                    "——首轮 98311 就按它申请，引擎建编码器即对齐"
            } else {
                "CARLIFE: 无车机画布缓存，首轮 98311 用默认 " +
                    "${CarCanvasMemory.DEFAULT.first}×${CarCanvasMemory.DEFAULT.second}" +
                    "（首次连某台车只能如此，第二次起自动对齐）"
            },
        )
        touchPressed = false
        touchCount = 0
        gestureMoves = 0
        slot1Down = false
        multiActive = false
        multiMoves = 0
        observedMaxX = 0
        observedMaxY = 0
        gestureDomainW = 0
        gestureDomainH = 0
        loggedDomainW = -1
        loggedDomainH = -1
        // 设置项每次接管时重读：开关可能在 App 未重启的情况下被改过
        adaptiveTouchDomain = DisplayPrefs.adaptiveTouchDomain(context)
        log(
            if (adaptiveTouchDomain) {
                "CARLIFE: 触摸域自适应已开启——触摸超出画面时按实测上报域映射" +
                    "（判定行：「触摸域自适应——上报域 … → 视图 …」）"
            } else {
                "CARLIFE: 触摸域自适应关闭——触摸坐标原样透传（与历史版本一致）"
            },
        )
        hasVideo = false
        lastSourceFrameAt = 0L
        fpsWindowStart = 0L
        fpsWindowFrames = 0
        stallSince = 0L
        // [OPPO] 新一轮守候重新按「冷启动引导」走
        hijackEverSucceeded = false
        portLostAtMs = 0L
        rescueCount = 0
        portLostLogged = false
        launchFailStreak = 0
        hijackStartedAtMs = 0L
        disconnectCount = 0
        engineSilentRescues = 0
        pendingCanvasRealign = null
        requestedFps =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_FPS, DEFAULT_FPS)
                .coerceIn(3, 60)
        connectType =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_CONNECT_TYPE, DEFAULT_CONNECT_TYPE)
                .coerceIn(1, 8)
        connectTypeProbe =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_CONNECT_TYPE_PROBE, false)
        if (connectTypeProbe) {
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_CONNECT_TYPE_PROBE_RESULT, null)
                ?.let { log("CARLIFE: 上次 CONNECT_TYPE 探测结论：$it") }
        }
        orderedInit =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ORDERED_INIT, true)
        settleReinit =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_SETTLE_REINIT, false)
        probeIds = context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PROBE_IDS, null)
            ?.split(',')
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.toIntArray()
            ?.takeIf { it.isNotEmpty() }
            ?: CarLifeProtocol.FRAME_RATE_PROBE_IDS

        worker =
            Thread({ workerLoop() }, "carlife-hijack").apply {
                isDaemon = true
                start()
            }
        startStallWatchdog()
        MediaSessionsState.addListener(mediaPlaybackListener)
        return true
    }

    /**
     * 会话建立后把车机通道接上：**默认用缓存关键帧立即起播**，之后每帧实时直通。
     *
     * 两条实车证据对着看（详见 [io.github.shaonialife.carptocar.video.FirstFramePolicy]）：
     * 同源项目在奥迪 CL39 上 RECORD 后 **4 毫秒**就送出首帧（回放缓存 GOP），
     * 我们 1.2.25 在奥迪 3810 上「清空缓存、等当期 IDR」，RECORD 后 **5.5 秒**才有首帧。
     * 4580 的 HMI 在屏幕流 SETUP 之后只等很短时间就要画面，这个空窗可能就是
     * 「连上、有声、全黑」的原因。
     *
     * 所以默认改成：缓存 GOP 的首帧**自带 SPS** 时立即回放（SPS 与参考帧同代，不存在
     * 「旧 SPS + 新参考帧」的混搭）；不带 SPS 才退回旧行为等当期 IDR。
     * 开关见 [io.github.shaonialife.carptocar.video.FirstFramePolicy]（可一键回退）。
     */
    fun attach(
        videoSender: VideoSink,
        log: (String) -> Unit,
    ) = attach(videoSender, true, log)

    fun attach(
        videoSender: VideoSink,
        replayCached: Boolean,
        log: (String) -> Unit,
    ): Unit =
        synchronized(videoDeliveryLock) {
            if (!videoSender.isRunning) return@synchronized
            logSink = log
            val pending =
                synchronized(gopLock) {
                    val snapshot = gop.toList()
                    gop.clear()
                    gopBytes = 0
                    snapshot
                }
            // 缓存 SPS/PPS 只作兜底：当期/回放帧自带 SPS 会覆盖它。
            spsPps?.let { videoSender.seedCsd(it) }
            sender = videoSender
            screenReactivateNeeded = true
            startFirstFrameWatchdog(videoSender)
            val firstPending = pending.firstOrNull()
            val replay =
                FirstFramePolicy.shouldReplay(
                    policyEnabled = replayCached && FirstFramePolicy.useCachedGop,
                    firstFrameIsKey = firstPending?.second == true,
                    firstFrameHasSps = firstPending?.let { hasSpsNal(it.first) } == true,
                )
            if (replay) {
                log(
                    "CARLIFE: 回放缓存 ${pending.size} 帧立即起播（首帧自带 SPS，" +
                        "策略=${FirstFramePolicy.describe()}；回放完成后再交接实时帧）",
                )
                var pushed = 0
                for ((frame, keyFrame) in pending) {
                    // 缓存帧本来就是旧的，不传 sourceTimestamp（避免被算成排队延迟）
                    if (sender !== videoSender || !videoSender.submitH264(frame, keyFrame, null)) break
                    pushed++
                }
                log("CARLIFE: 缓存回放已推送 $pushed/${pending.size} 帧——后续实时直通")
            } else {
                log(
                    "CARLIFE: 已跳过 ${pending.size} 帧缓存——" +
                        when {
                            !FirstFramePolicy.useCachedGop -> "策略=等当期 IDR（可用偏好回退到立即起播）"
                            firstPending == null -> "缓存里没有帧，等引擎当期 IDR"
                            firstPending.second != true -> "缓存首帧不是关键帧，等当期 IDR 更安全"
                            else -> "缓存首帧不是自带 SPS 的关键帧，等当期 IDR 更安全"
                        },
                )
            }
            // 主动催一个带 SPS 的当期 IDR；startFirstFrameWatchdog 还有 3 秒后的兜底。
            log("CARLIFE: 请求引擎重建编码器（约 1 秒后出当期首帧）")
            if (replayCached) client?.requestVideoReinit() else requestAaKeyFrame()
        }

    /**
     * 帧数据里有没有 SPS（NAL 类型 7）。
     *
     * 只用来判断「缓存 IDR 是否自带 SPS」——带就说明它和后面的 P 帧同属一代编码器，
     * 回放不会出现「旧 csd + 新参考帧」的混搭。
     */
    private fun hasSpsNal(data: ByteArray): Boolean {
        var index = 0
        while (index + 3 < data.size) {
            val startCode =
                data[index] == 0.toByte() &&
                    data[index + 1] == 0.toByte() &&
                    data[index + 2] == 1.toByte()
            if (startCode) {
                if ((data[index + 3].toInt() and 0x1F) == 7) return true
                index += 3
            } else {
                index++
            }
        }
        return false
    }

    /**
     * 接上通道后 3 秒仍一帧都送不出去，说明 VideoConfig 卡住了（SPS 缺失）。
     * 再补一次编码器重建；重建后引擎必然发「SPS+PPS+IDR」，链路自愈。
     */
    private fun startFirstFrameWatchdog(videoSender: VideoSink) {
        val base = framesDelivered
        Thread {
            try {
                Thread.sleep(3_000)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (sender !== videoSender || framesDelivered > base) return@Thread
            logSink?.invoke("CARLIFE: 接上通道 3 秒零帧——再请求一次编码器重建")
            client?.requestVideoReinit()
        }.apply { isDaemon = true }.start()
    }

    /** 会话结束：断开视频通道，回到「只缓存」状态（CarLife 连接保持不断）。 */
    fun detach() =
        synchronized(videoDeliveryLock) {
            sender = null
            firstDeliverLogged = false
            deliverWindowFrames = 0
        }

    private val aaKeyFrameLock = Any()
    private var lastAaKeyFrameRequestMs = Long.MIN_VALUE

    /** CarLife exposes encoder reinitialization, not an immediate IDR command. AA-only fallback. */
    fun requestAaKeyFrame(): Boolean =
        synchronized(aaKeyFrameLock) {
            val current = client ?: return@synchronized false
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastAaKeyFrameRequestMs != Long.MIN_VALUE && now - lastAaKeyFrameRequestMs < 3_000) return@synchronized false
            lastAaKeyFrameRequestMs = now
            logSink?.invoke("AA: 请求源关键帧（CarLife 编码器重建兜底，3 秒限频）")
            current.requestVideoReinit()
            true
        }

    /** 完全停止（退出 App / 关闭开关）。 */
    fun stop() {
        running.set(false)
        MediaSessionsState.removeListener(mediaPlaybackListener)
        sender = null
        client?.stop()
        client = null
        audioSink?.stop()
        ttsSink?.stop()
        synchronized(audioPlaybackLock) {
            audioSink = null
            ttsSink = null
            mediaPlayback.reset()
            updateAudioPlayback(media = false, navigation = false)
        }
        touchPressed = false
        gestureMoves = 0
        slot1Down = false
        multiActive = false
        multiMoves = 0
        worker?.interrupt()
        worker = null
        logSink = null
        hasVideo = false
        lastSourceFrameAt = 0L
        fpsWindowStart = 0L
        fpsWindowFrames = 0
        stallSince = 0L
        synchronized(gopLock) {
            gop.clear()
            gopBytes = 0
        }
    }

    // ---- 后台主循环 ----

    private fun workerLoop() {
        var announcedWait = false
        var restartArmed = false
        while (running.get()) {
            // 2026-10-25 回滚：**不再自动拉起** CarLife 引擎。
            // 自动拉起（bindService / startForegroundService / CarlifeActivity）实测能让
            // 引擎起来并监听 7240，但拿不到荣耀的画面源——引擎只会把「荣耀车联 Powered by
            // MagicOS」欢迎页反复编码送过来（恒定 ~10KB 静止帧），车机侧表现为
            // 「连接成功但长时间没画面」。真实画面必须由荣耀车联自己创建虚拟屏后才有，
            // 所以改回：用户手动打开 CarLife+ 点「无线连接」，本线程只负责守候并接管。
            if (!portListening(CarLifeProtocol.PORT_CMD)) {
                hasVideo = false
                if (oppoMode) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (portLostAtMs == 0L) {
                        portLostAtMs = now
                        if (hijackStartedAtMs > 0) {
                            disconnectCount++
                            logSink?.invoke(
                                "CARLIFE: 本次会话存活 ${(now - hijackStartedAtMs) / 1000}s 后断开" +
                                    "（累计断连 ${disconnectCount} 次）",
                            )
                        }
                    }
                    val lostFor = now - portLostAtMs
                    // ① 冷启动引导：还没接上过，CLEAR_TASK 拉起拿干净状态。
                    if (!hijackEverSucceeded) {
                        if (tryAutoLaunchOpponent(clearTask = true)) {
                            sleep(LAUNCH_SETTLE_MS)
                            continue
                        }
                        if (!announcedWait) {
                            announcedWait = true
                            logSink?.invoke(
                                "CARLIFE: 7240 未监听，等待本机 CarLife 引擎启动" +
                                    "（请在手机端打开 CarLife+ 并点「无线连接」，端口一开立即接管）",
                            )
                        }
                        sleep(1500)
                        continue
                    }
                    // ② 接管过之后：端口消失先静默等引擎自恢复。
                    if (lostFor < PORT_LOST_GRACE_MS) {
                        if (!portLostLogged) {
                            portLostLogged = true
                            logSink?.invoke(
                                "CARLIFE: 引擎通道断开，静默 ${PORT_LOST_GRACE_MS}ms 后重建" +
                                    "（先给引擎一点自恢复余量）",
                            )
                        }
                        sleep(600)
                        continue
                    }
                    // ③ 静默期过了还没回来 → CLEAR_TASK 重建 Car+（NEW_TASK 不会重建 Activity）。
                    if (now - lastLaunchAtMs >= RESCUE_INTERVAL_MS &&
                        now - lastEngineSilentRescueAtMs > 15_000
                    ) {
                        if (tryAutoLaunchOpponent(clearTask = true)) {
                            rescueCount++
                            if (rescueCount == 1 || rescueCount % 4 == 0) {
                                logSink?.invoke(
                                    "CARLIFE: 已断 ${lostFor / 1000}s → 重建 Car+ 第 $rescueCount 次" +
                                        "（CLEAR_TASK：只有清栈才会重新拉起 CarLife 引擎）",
                                )
                            }
                            sleep(LAUNCH_SETTLE_MS)
                            continue
                        }
                    }
                    if (rescueCount >= 8 && !announcedWait) {
                        announcedWait = true
                        logSink?.invoke(
                            "CARLIFE: 已连续重建 $rescueCount 次仍无 7240 —— 若一直这样，" +
                                "请手动打开 Car+ 确认它本身是否正常（本线程会继续重试）",
                        )
                    }
                    sleep(1500)
                    continue
                }
                // 非 OPPO：保持官方行为（不自动拉起，等待用户手动打开 CarLife+）
                if (!announcedWait) {
                    announcedWait = true
                    logSink?.invoke(
                        "CARLIFE: 7240 未监听，等待本机 CarLife 引擎启动" +
                            "（请在手机端打开 CarLife+ 并点「无线连接」，端口一开立即接管）",
                    )
                }
                sleep(1500)
                continue
            }
            if (oppoMode && portLostAtMs != 0L) {
                logSink?.invoke(
                    "CARLIFE: 7240 已恢复（中断 ${(android.os.SystemClock.uptimeMillis() - portLostAtMs) / 1000}s，" +
                        "救援 $rescueCount 次）",
                )
                portLostAtMs = 0L
                rescueCount = 0
                portLostLogged = false
            }
            announcedWait = false
            val sink = CarLifeAudioSink(logSink ?: {})
            // 导航播报走 TTS 通道（9241）：独立 sink、不参与暂停丢弃，投给 101 AltAudio/default
            val naviSink =
                CarLifeAudioSink(
                    logSink ?: {},
                    dropWhenPaused = false,
                    isNavigation = true,
                )
            if (!publishAudioSource(sink, naviSink)) return
            logSink?.invoke(
                "CARLIFE: 音频=直通（媒体 9240 → 协商档；导航 9241 → 101/default 独立流，不混音）",
            )
            val hu =
                CarLifeHuClient(
                    host = "127.0.0.1",
                    log = { line -> logSink?.invoke(line) },
                    onVideoFrame = { data, key, ts -> onFrame(data, key, ts) },
                    onVideoParams = { w, h, f -> logSink?.invoke("CARLIFE: 手机编码参数 ${w}x$h@$f") },
                    // SPS 是码流的真相：确认后立刻告诉上层（界面显示、落盘快照都跟着它）。
                    // 2026-12-02 实机测试：把 SPS 实际尺寸与申请值并排打一行，
                    // 便于对账「申请 98311 → 65544 回显 → SPS 真实编码」三者是否一致。
                    onStreamSize = { w, h ->
                        logSink?.invoke(
                            "CARLIFE: [实机测试] SPS 实际编码 ${w}x$h" +
                                "（本次申请 ${requestedW}x$requestedH）" +
                                if (w == requestedW && h == requestedH) " —— 一致 ✓" else " —— 不一致，引擎仍按自己档位编码",
                        )
                        onActualStreamSize?.invoke(w, h)
                        if (oppoMode) noteCanvasMismatch(w, h)
                    },
                    onAudioFormat = { rate, channels ->
                        // 「跟随车机」策略的输入：这就是引擎（车机协商后）实际输出的采样率。
                        // 本次建流发生在音乐开播之前，用不上它；但下一次建流会按它排序候选，
                        // 让 AirPlay 侧的档位与引擎输出同率，省掉 44.1↔48 重采样。
                        AudioRatePreference.noteAnnouncedMediaRate(rate, appContext)
                        synchronized(audioPlaybackLock) {
                            if (audioSink === sink) sink.configure(rate, channels)
                        }
                    },
                    onAudioPcm = { pcm, size -> routeAudio(sink, pcm, size) },
                    // 导航播报：TTS 通道独立格式、独立 sink，投给 101 AltAudio/default 那条流。
                    // 混音器已经删掉（1.2.72），所以这里**必须**有独立流可投——流没建起来时
                    // CarLifeAudioSink 会丢弃（日志另有说明「导航流未建立」）。
                    onTtsFormat = { rate, channels ->
                        synchronized(audioPlaybackLock) {
                            if (ttsSink === naviSink) naviSink.configure(rate, channels)
                        }
                    },
                    onTtsPcm = { pcm, size ->
                        synchronized(audioPlaybackLock) {
                            if (ttsSink === naviSink) {
                                onSpeechAudio?.invoke()
                                routeAudio(naviSink, pcm, size)
                            }
                        }
                    },
                    onMediaActivity = { activity -> onEngineMediaActivity(sink, activity) },
                    onTtsGate = { active ->
                        synchronized(audioPlaybackLock) {
                            if (ttsSink === naviSink) {
                                if (!active) naviSink.clearPendingPcm()
                                updateAudioPlayback(navigation = active)
                            }
                        }
                    },
                    onVoiceSession = { active ->
                        synchronized(audioPlaybackLock) {
                            if (audioSink === sink) onVoiceSession?.invoke(active)
                        }
                    },
                    audioExpected = {
                        synchronized(audioPlaybackLock) { audioSink === sink && mediaPlayback.playing }
                    },
                    onMediaInfo = { info -> onMediaInfo(info) },
                    onMediaLyric = { lyric -> onMediaLyric(lyric) },
                    onMediaProgress = { ms -> onMediaProgress(ms) },
                    onNaviNextTurn = { info -> onNaviNextTurn(info) },
                    navigationNowPlayingEnabled = { navigationNowPlayingEnabled },
                    onEngineDisconnected = {
                        // onEngineDisconnected 只在「非主动 stop」时触发，旧 socket 不会误报。
                        logSink?.invoke("CARLIFE: 引擎控制通道断开——同步结束导航 HUD")
                        val handler = onNaviSourceDisconnected
                        if (handler == null) {
                            // 2026-11-22 实装坑：回调被 retireSessionResources 置空后再无人重装，
                            // 日志只留这行、上层没有 EVENT 行，clear 帧发不出去。留一条显式诊断。
                            logSink?.invoke("CARLIFE! 引擎断开回调未装配（onNaviSourceDisconnected=null）——HUD 不会被同步清除")
                        } else {
                            runCatching { handler() }
                        }
                    },
                    requestedFps = requestedFps,
                    initialConnectType = connectType,
                    // 申请引擎媒体 PCM 采样率——只在引擎 is48k 未写过时生效（尽力申请）。
                    // AA 专属开关打开时强制 48k（对齐 AA 媒体通道，省掉重采样）；
                    // 其余情况（CarPlay / AA 未选中）一律走原 AudioRatePreference，逐字节不变。
                    mediaSampleRate =
                        if (
                            io.github.shaonialife.carptocar.protocol.LinkRouter.current ==
                            io.github.shaonialife.carptocar.protocol.LinkProtocol.AA &&
                            io.github.shaonialife.carptocar.aap.AaForce48kOption.enabled
                        ) {
                            1
                        } else {
                            AudioRatePreference.load(appContext).mediaSampleRateFeatureValue
                        },
                    probeIds = probeIds,
                    connectTypeProbe = connectTypeProbe,
                    orderedInit = orderedInit,
                    settleReinit = settleReinit,
                    onProbeResult = { line ->
                        logSink?.invoke("CARLIFE: [探测] $line")
                        appContext
                            ?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                            ?.edit()
                            ?.putString(KEY_CONNECT_TYPE_PROBE_RESULT, line)
                            ?.apply()
                    },
                    // 首轮申请值 = **上次车机画布**（无缓存则引擎默认 1280×720）。
                    // 引擎只在建编码器之前认这个值，早报才能让它按车机画布编码；等 AirPlay
                    // `/info` 到了再改（setRequestedResolution）已经晚了，引擎只回一个确认值、
                    // 码流尺寸不动（2026-11-04 奥迪 3810：申请 1412×654 实编 1280×720 → 整屏黑）。
                    // 之后拿到的真实画布仍由 setRequestedResolution 覆盖并落盘。
                    initialWidth = initialCanvasW,
                    initialHeight = initialCanvasH,
                    oppoMode = oppoMode,
                )
            hu.onCarMicRequest = { active -> onCarMicRequest?.invoke(active) }
            // start() 在握手返回前就会拉起视频读线程：必须先用旧会话栅栏通知解码状态复位，
            // 避免新读线程先送出首帧 IDR 后再被复位冲掉。
            if (!restartArmed) {
                synchronized(videoDeliveryLock) {
                    sender?.let { target ->
                        screenReactivateNeeded = true
                        target.onSourceRestart("CarLife 会话重建（引擎重连）")
                        restartArmed = true
                    }
                }
            }
            if (hu.start()) {
                restartArmed = false
                client = hu
                if (oppoMode) {
                    hijackEverSucceeded = true
                    hijackStartedAtMs = android.os.SystemClock.uptimeMillis()
                }
                // SETUP 先于 client 创建的边界（requestedW/H 已缓存车机画布）：把它回放为
                // 「申请值」，让引擎尝试按车机画布编码；确认值（videoWidth）仍由引擎回显，
                // 不受影响。
                if (requestedW > 0 && requestedH > 0) {
                    hu.setRequestedResolution(requestedW, requestedH)
                }
                // 会话建立前缓存过 SPS：立刻用它校准触摸基准，别等下一帧关键帧。
                spsPps?.let { hu.seedSps(it) }
                // 车机日夜模式回放：CarPlay 会话（AirPlay/iAP2）先于本机 CarLife+ 引擎建链，
                // 车机在会话刚建立时下发的 setNightMode 那一刻引擎还没连上、转发被丢弃
                // （2026-11-21 实测：17.472 收到夜间，17.475 未送达，19.4 引擎才握手）。
                // 引擎就绪后按已收权威状态补发一次，避免必须手动切一次主题才跟随车机。
                // 必须在握手完成之后发（running=true 才有命令通道），且只在确实收到过
                // 车机命令时补（hasValue），不用默认值误覆盖引擎当前主题。
                if (CarNightMode.hasValue) {
                    val replayNight = CarNightMode.isNight
                    val replayOk = hu.sendThemeChange(replayNight)
                    logSink?.invoke(
                        "CARLIFE: 引擎就绪后回放车机日夜模式" +
                            " ${if (replayNight) "夜间" else "日间"} → " +
                            if (replayOk) "已送达" else "未送达",
                    )
                }
                // CarPlay 会话仍在、CarLife 换了一轮（引擎掉线重连 / 用户重开「无线连接」）：
                // 车机手里的 avcC 与参考帧都是上一轮的，必须让视频层重发 VideoConfig、
                // 并等到新 IDR 再送帧，否则「CarPlay 不掉、CarLife 重连后永久没画面」
                // （2026-10-25 用户实测）。首次劫持时 sender 还是 null，这里是空操作。
                if (sender != null) {
                    startSourceRestartWatchdog(hu)
                }
                logSink?.invoke("CARLIFE: 协议握手完成，等待真实源首帧（不等于已收到 CarLife 码流）")
            } else {
                logSink?.invoke("CARLIFE: 握手失败，2 秒后重试（确认 CarLife 停在「正在连接」）")
            }
            // 保持连接直到断开或停止
            val sessionStartAt = android.os.SystemClock.uptimeMillis()
            while (running.get() && hu.isRunning) {
                sleep(500)
                if (oppoMode) {
                    // [OPPO] 端口在听、握手也过了，但引擎一帧都不给 → 假活救援
                    if (!hasVideo) {
                        val silentFor = android.os.SystemClock.uptimeMillis() - sessionStartAt
                        val backgrounded =
                            hu.engineBackgrounded && silentFor > ENGINE_BACKGROUND_GRACE_MS
                        if (backgrounded || silentFor > ENGINE_SILENT_RESCUE_MS) {
                            val reason =
                                if (backgrounded) {
                                    "引擎报「已切后台」（累计 ${hu.backgroundPacketCount} 个后台空包）"
                                } else {
                                    "端口在听却不推流"
                                }
                            if (engineSilentRescues < MAX_ENGINE_SILENT_RESCUES) {
                                if (tryAutoLaunchOpponent(clearTask = true)) {
                                    engineSilentRescues++
                                    lastEngineSilentRescueAtMs = android.os.SystemClock.uptimeMillis()
                                    logSink?.invoke(
                                        "CARLIFE: 会话已建立但引擎 ${silentFor / 1000}s 零帧" +
                                            "（$reason）——CLEAR_TASK 重建 Car+" +
                                            "（第 $engineSilentRescues/$MAX_ENGINE_SILENT_RESCUES 次）",
                                    )
                                    hu.stop()
                                }
                            } else if (engineSilentRescues == MAX_ENGINE_SILENT_RESCUES) {
                                engineSilentRescues++
                                logSink?.invoke(
                                    "CARLIFE: 引擎连续 $MAX_ENGINE_SILENT_RESCUES 轮零帧，停止自动重建 Car+——" +
                                        "请手动打开 Car+ 确认它是否停在车机列表页（反复清栈会把 Car+ 打坏）",
                                )
                            }
                        }
                    }
                    // [OPPO] 画布对齐：引擎只在建编码器那一刻认车机画布
                    pendingCanvasRealign?.let { (aw, ah) ->
                        pendingCanvasRealign = null
                        canvasRealignTriedFor = requestedW to requestedH
                        if (tryAutoLaunchOpponent(clearTask = true)) {
                            lastEngineSilentRescueAtMs = android.os.SystemClock.uptimeMillis()
                            logSink?.invoke(
                                "CARLIFE: 已重建 Car+ 对齐画布（引擎实编 ${aw}×$ah，" +
                                    "车机画布 ${requestedW}×${requestedH}）——引擎会按新画布重新建编码器",
                            )
                            hu.stop()
                        }
                    }
                }
            }
            if (client === hu) client = null
            sink.stop()
            naviSink.stop()
            retireAudioSource(sink, naviSink)
            if (running.get()) sleep(1500)
        }
    }

    /**
     * 源重启后 4 秒仍一帧都没送进车机 → 请求引擎重建编码器。
     *
     * 覆盖的是「新会话的首个 IDR 不带 SPS/PPS」这种边角：`VideoSender` 没有可用 csd
     * 就发不出 VideoConfig，帧被逐帧丢弃，看起来又是「重连后一直黑屏」。引擎重建后
     * 必然发「SPS+PPS+IDR」，链路自愈。与 [startFirstFrameWatchdog] 的区别：
     * 那个只在「车机刚接上通道」时跑一次，这里的触发点每次 CarLife 会话重建都会重新计。
     */
    private fun startSourceRestartWatchdog(hu: CarLifeHuClient) {
        val base = framesDelivered
        Thread {
            try {
                Thread.sleep(4_000)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (!running.get() || client !== hu || framesDelivered > base) return@Thread
            logSink?.invoke("CARLIFE: 源重启后 4 秒零帧——请求引擎重建编码器（约 1 秒后出 SPS+IDR）")
            hu.requestVideoReinit()
        }.apply { isDaemon = true }.start()
    }

    private fun onEngineMediaActivity(
        sink: CarLifeAudioSink,
        activity: CarLifeMediaActivity,
    ) {
        synchronized(audioPlaybackLock) {
            if (audioSink !== sink) return
            val sessionPlaying = knownMediaPlaying()
            mediaPlayback.onSessionPlayback(sessionPlaying)
            mediaPlayback.onActivity(activity)
            sink.setPlaybackPaused(
                !mediaPlayback.canForwardPcm,
                indefinite = mediaPlayback.pauseHeldByCar,
                autoRelease = mediaPlayback.pauseAutoRelease,
            )
            val playing = mediaPlayback.playing
            updateAudioPlayback(
                media = playing,
                newMediaIntent = activity == CarLifeMediaActivity.RESUME && playing,
            )
            if (activity == CarLifeMediaActivity.STOP ||
                activity == CarLifeMediaActivity.PAUSE ||
                activity == CarLifeMediaActivity.TRANSPORT_CLOSED ||
                activity == CarLifeMediaActivity.FOCUS_RELEASED
            ) {
                sink.clearPendingPcm()
            }
        }
    }

    /**
     * 画面源停摆看门狗：**只观测，不动手**。
     *
     * 来电时手机侧画面被通话界面占用（系统安全窗口不可录），CarLife 引擎几乎不出帧，
     * 车机表现为**黑屏**。这里只记一条带时长的日志，用来区分「引擎真没画面」与
     * 「链路/车机侧解码问题」——两者处置完全不同。
     *
     * 自动干预（8 秒请求重建编码器 / 30 秒强制重建会话）已于 2026-11-10 移除：真机日志里
     * 引擎退出（7240 未监听）之后那套动作没有任何接管者，仍按 8 秒节奏刷「请求重建编码器」，
     * 把「引擎不在」的空白期写成了「正在恢复」；而 30 秒阈值会翻倍（30→60→120），越到后面
     * 越救不到。诊断价值全在日志，副作用一点没有，所以只留日志。
     *
     * 判据是**最后一帧距今**，不是「2 秒窗口帧数」：来电/语音接管期间引擎会降到 0.8fps
     * 心跳帧，2 秒里只有约 1.6 帧，旧判据按定义必然把它算成停摆；心跳帧距上一帧只有
     * ~1.25 秒，这里不会误报。真冻住的编码器一帧都没有，8 秒后照旧记一条。
     */
    private fun startStallWatchdog() {
        Thread {
            var previous = frameSeq
            var lowRateSince = 0L
            while (running.get()) {
                try {
                    Thread.sleep(STALL_POLL_MILLIS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!running.get()) return@Thread
                val now = android.os.SystemClock.uptimeMillis()
                val current = frameSeq
                val delta = current - previous
                previous = current
                if (sender == null) {
                    lowRateSince = 0L
                    continue
                }
                // 写卡死观测：只记一行，**不关 socket**。永久阻塞的写永远不会进任何
                // 「已完成」的统计，只能靠「这一笔还在飞」的时长看出来。
                sender?.noteWriteStall()
                val age = frameAgeMs(now)
                // -1 = 本轮还没收到过帧：不判，否则引擎刚起来就被点名
                if (age < 0 || age < STALL_LOG_MILLIS) {
                    lowRateSince = 0L
                    continue
                }
                if (lowRateSince == 0L) {
                    lowRateSince = now - STALL_LOG_MILLIS
                    continue
                }
                // 同一次停摆只记一条；恢复时由 onFrame 报时长
                if (stallSince != 0L) continue
                if (now - lowRateSince < STALL_LOG_MILLIS) continue
                stallSince = lowRateSince
                logSink?.invoke(
                    "CARLIFE: 画面源停摆 ${(now - lowRateSince) / 1000} 秒" +
                        "（最后一帧 ${age / 1000}s 前，本窗口 $delta 帧，零个新 IDR）" +
                        "——引擎这段时间不出帧；${screenStateText()}",
                )
            }
        }.apply {
            isDaemon = true
            name = "carlife-stall-watch"
            start()
        }
    }

    /** 距上一次收到 CarLife 视频帧过去多少毫秒；-1 = 本轮还一帧都没收到。 */
    private fun frameAgeMs(now: Long): Long = if (lastSourceFrameAt <= 0L) -1L else (now - lastSourceFrameAt).coerceAtLeast(0L)

    /**
     * 停摆时的手机屏幕状态（写进日志，用来区分「手机侧画面被占用」与「链路/引擎问题」）。
     *
     * 只读三个公开状态，不需要任何权限：屏幕是否点亮、是否锁屏。
     */
    private fun screenStateText(): String {
        val context = appContext ?: return "屏幕状态=未知（无上下文）"
        return try {
            val power = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            val keyguard =
                context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
            val interactive = power?.isInteractive == true
            "屏幕状态=${if (interactive) "点亮" else "熄灭"}/" +
                (if (keyguard?.isKeyguardLocked == true) "锁屏" else "未锁")
        } catch (_: Throwable) {
            "屏幕状态=未知"
        }
    }

    /** 一节视频帧：有会话就直通，没有就缓存（从关键帧开始）。 */
    private fun onFrame(
        data: ByteArray,
        keyFrame: Boolean,
        sourceTimestampMs: Long,
    ): Unit =
        synchronized(videoDeliveryLock) delivery@{
            recvWindowFrames++
            recvWindowBytes += data.size
            if (keyFrame) recvWindowKeys++
            // 停摆检测的打卡点（来电时引擎会整段不出帧，只能靠这里判断「是源没画面」还是链路断）
            val now = android.os.SystemClock.uptimeMillis()
            lastSourceFrameAt = now
            if (fpsWindowStart <= 0L || now - fpsWindowStart >= 1_000L) {
                fpsWindowStart = now
                fpsWindowFrames = 0
            }
            fpsWindowFrames++
            frameSeq++
            val stalledSince = stallSince
            if (stalledSince > 0) {
                stallSince = 0
                logSink?.invoke("CARLIFE: 画面源恢复（停摆 ${(now - stalledSince) / 1000} 秒）")
            }
            if (!hasVideo && data.isNotEmpty()) {
                hasVideo = true
                engineSilentRescues = 0
                logSink?.invoke("CARLIFE: ✓ 收到 CarLife 首帧（${data.size}B，keyFrame=$keyFrame）")
            }
            rememberSpsPps(data)
            val frame = ensureSpsPps(data)
            val target = sender
            if (target != null) {
                if (target.submitH264(frame, keyFrame, sourceTimestampMs)) {
                    noteDelivered(frame.size)
                    maybeReactivateScreen()
                }
                return@delivery
            }
            synchronized(gopLock) {
                if (keyFrame) {
                    gop.clear()
                    gopBytes = 0
                } else if (gop.isEmpty()) {
                    return@delivery
                }
                gop.addLast(frame to keyFrame)
                gopBytes += frame.size
                while (gop.size > MAX_GOP_FRAMES || gopBytes > MAX_GOP_BYTES) {
                    val removed = gop.removeFirstOrNull() ?: break
                    gopBytes -= removed.first.size
                }
            }
        }

    /** AnnexB 起始码长度（3 或 4），非起始码返回 0。 */
    private fun startCodeLen(
        data: ByteArray,
        index: Int,
    ): Int =
        when {
            index + 4 <= data.size &&
                data[index] == 0.toByte() &&
                data[index + 1] == 0.toByte() &&
                data[index + 2] == 0.toByte() &&
                data[index + 3] == 1.toByte() -> 4
            index + 3 <= data.size &&
                data[index] == 0.toByte() &&
                data[index + 1] == 0.toByte() &&
                data[index + 2] == 1.toByte() -> 3
            else -> 0
        }

    /**
     * 从帧里摘出 SPS(7)+PPS(8) 留存。CarLife 只在编码器初始化后的第一个 IDR 里带它们，
     * 之后周期性 IDR 是裸片——必须自己记住。
     */
    private fun rememberSpsPps(data: ByteArray) {
        val headPrefix = startCodeLen(data, 0)
        if (headPrefix == 0) return
        val headType = data[headPrefix].toInt() and 0x1F
        // 快路径：普通 P 帧（类型 1）不可能带 SPS，直接跳过整帧扫描。
        val couldCarrySps = headType == 7 || headType == 9 || (spsPps == null && headType == 5)
        if (!couldCarrySps) return
        var spsAt = -1
        var ppsEnd = -1
        var index = 0
        while (index < data.size) {
            val prefix = startCodeLen(data, index)
            if (prefix == 0) {
                index++
                continue
            }
            val nalStart = index
            val bodyStart = index + prefix
            if (bodyStart >= data.size) break
            val type = data[bodyStart].toInt() and 0x1F
            var next = bodyStart + 1
            while (next < data.size && startCodeLen(data, next) == 0) next++
            if (type == 7 && spsAt < 0) spsAt = nalStart
            if (type == 8) ppsEnd = next
            index = next
        }
        if (spsAt < 0 || ppsEnd <= spsAt) return
        val snapshot = data.copyOfRange(spsAt, ppsEnd)
        if (snapshot.size > 4) {
            spsPps = snapshot
            // 源先于 sink attach 时（AA 会话：DHU 先连、CarLife 引擎后重连），
            // attach 那一刻 spsPps 还是空的，seedCsd 没机会调用；此后每拿到一组
            // SPS/PPS 就补种一次。VideoSender/AapVideoSink 的 seedCsd 都幂等覆盖。
            sender?.seedCsd(snapshot)
        }
    }

    /**
     * 关键帧若是裸 IDR（不含 SPS），把留存的 SPS/PPS 补到前面，保证 `VideoSender`
     * 能发出 VideoConfig；否则 configSent 永远为 false，每一帧都会被静默丢弃。
     */
    private fun ensureSpsPps(data: ByteArray): ByteArray {
        if (data.size < 5) return data
        val prefix = startCodeLen(data, 0)
        if (prefix == 0) return data
        val type = data[prefix].toInt() and 0x1F
        if (type == 7) return data // 自带 SPS
        if (type != 5) return data // 只有 IDR 才需要补
        val csd = spsPps ?: return data
        val merged = ByteArray(csd.size + data.size)
        System.arraycopy(csd, 0, merged, 0, csd.size)
        System.arraycopy(data, 0, merged, csd.size, data.size)
        return merged
    }

    /**
     * 送帧统计：首帧一行 + 之后每 10s 一行。
     *
     * 除了 fps 还必须报**实测码率**——帧率被引擎钉死在 20 之后，画质是唯一还能
     * 调节的维度，而画质好不好只能靠码率判断（1080p@20 低于 4Mbps 就能看到压缩块）。
     * 有这个数字才能验证 `/sdcard/BaiduCarlife/video_config.json` 到底生效没有。
     */
    private fun noteDelivered(bytes: Int) {
        framesDelivered++
        deliverWindowFrames++
        deliverWindowBytes += bytes
        val now = android.os.SystemClock.uptimeMillis()
        if (!firstDeliverLogged) {
            firstDeliverLogged = true
            deliverWindowStart = now
            deliverWindowFrames = 0
            deliverWindowBytes = 0
            logSink?.invoke("CARLIFE: ✓ 已开始向车机送帧（首帧 ${bytes}B）")
            return
        }
        if (now - deliverWindowStart < 10_000) return
        val elapsed = now - deliverWindowStart
        val fps = deliverWindowFrames * 1000f / elapsed
        val bps = deliverWindowBytes * 8_000L / elapsed
        // 同时报收帧侧的 I 帧频率：这是验证 98386 的 I_FRAME_INTERVAL 有没有被
        // 引擎采纳的硬指标——间隔 300 时 15 秒才一个 I 帧，间隔 20 时每秒一个。
        logSink?.invoke(
            "CARLIFE: 车机送帧中 %.1f fps · %.2f Mbps · 均帧 %d KB".format(
                fps,
                bps / 1_000_000f,
                deliverWindowBytes / deliverWindowFrames.coerceAtLeast(1) / 1024,
            ) +
                " ｜ 收到 %d 帧 / I 帧 %d 个 · %.2f Mbps".format(
                    recvWindowFrames,
                    recvWindowKeys,
                    recvWindowBytes * 8_000L / elapsed / 1_000_000f,
                ),
        )
        deliverWindowStart = now
        deliverWindowFrames = 0
        deliverWindowBytes = 0
        recvWindowFrames = 0
        recvWindowKeys = 0
        recvWindowBytes = 0
    }

    /** 会话建立时由 SessionController 写入车机视图尺寸（触摸报文坐标系）。 */
    fun setViewSize(
        width: Int,
        height: Int,
    ) {
        // 视图域变了（换车机/换分辨率），观测上限与已锁定的映射域全部作废：
        // 拿旧域的观测值去缩新画面只会制造新的偏移。
        if (width != viewW || height != viewH) {
            observedMaxX = 0
            observedMaxY = 0
            gestureDomainW = 0
            gestureDomainH = 0
            loggedDomainW = -1
            loggedDomainH = -1
        }
        viewW = width
        viewH = height
    }

    /**
     * 车机连上后把真实屏幕分辨率转给 CarLife 引擎，让它按车机画布编码。
     *
     * 与 [setViewSize] 的区别：这里写的是**编码分辨率申请**（98311 width/height），
     * 而 setViewSize 写的是**触摸坐标映射**用的车机视图尺寸。两者通常同源
     * （都来自 AirPlay SETUP 的 displayWidth/Height），但语义不同，分开命名避免混淆。
     *
     * **必须缓存**：AirPlay SETUP（此时调用本方法）通常早于 CarLife 握手完成（workerLoop
     * 里 client 才创建），此前的实现 `client?.setRequestedResolution(...)` 在 client 为 null
     * 时把分辨率直接丢了，导致 98311 永远报默认 1280×720、画面被拉伸（2026-10-25 实测）。
     * 现在缓存下来，client 创建时作为 initialWidth/Height 传入。
     *
     * **同时落盘**（[CarCanvasMemory]）：下次开机 CarLife 端口先开、`/info` 后到，
     * 只有记住上次画布才能让引擎在**建编码器之前**就用对尺寸——这条链路晚一步就救不回来。
     * 只记车机真正通告过的画布：调用方只在 `displayFromCar == true` 时调本方法。
     *
     * [remember] = false 时只改本轮的申请值、**不写画布缓存**。AA 侧按「有效区」申请
     * （frame − 车机 margin）时必须这样：有效区是投影窗，不是车机屏幕尺寸，
     * 记进去会让下次开机首轮以及 CarPlay 入口都按 1412×654 去申请编码器。
     */
    fun setRequestedResolution(
        width: Int,
        height: Int,
        force: Boolean = false,
        remember: Boolean = true,
    ) {
        requestedW = width
        requestedH = height
        if (remember && CarCanvasMemory.remember(appContext, width, height)) {
            logSink?.invoke(
                "CARLIFE: 已记住车机画布 $width×$height（下次开机首轮 98311 就按它申请）" +
                    "——引擎只在建编码器前认这个值：想让当前这轮也生效，" +
                    "请强制停止 CarLife+ 后重开、再连一次",
            )
        }
        client?.setRequestedResolution(width, height, force = force)
    }

    /**
     * PCM 的去向判定：**只有音频通道真的在跑时才本机播放**。
     *
     * 本次连接若没勾「开启声音」，AirPlay 音频流不存在，本地播放只会从手机喇叭
     * 外放（用户不想要、也白耗电），所以直接丢弃并限频提示。
     */
    private fun routeAudio(
        sink: CarLifeAudioSink,
        pcm: ByteArray,
        size: Int,
    ) {
        synchronized(audioPlaybackLock) {
            if (sink !== audioSink && sink !== ttsSink) return
            sink.write(
                sampleRate = 0,
                channels = 0,
                pcm = pcm,
                size = size,
                // 只保留一个硬约束：**播报通道（9241）永不受媒体暂停影响**——导航播报
                // 恰恰多在没放音乐/音乐被暂停时来。媒体通道不再用 canForwardPcm 硬拦，
                // 交给 sink 内部的窗口裁决（车机侧暂停永久拦，引擎侧暂停 15 秒后放行）。
                //
                // 2026-11-16 实测：以前这里 `forwardingAllowed = canForwardPcm` 是一道
                // **没有超时**的硬门禁，状态机一旦卡在暂停态就永久静音——08:43:16 之后
                // 连续 4 分多钟每 30 秒稳定丢 1292 包，而引擎电平和 RTP 发包全都正常。
                //
                // 2026-11-16 二次修（1.2.54）：上一版写成 `sink !== audioSink` —— 媒体通道的
                // sink **恒等于** audioSink，这个表达式对媒体路恒为 false（对播报路恒为 true），
                // 等于把媒体 PCM 100% 丢弃。于是 1.2.52/1.2.53 依旧全程没声音，且现象与上一版
                // 一字不差：电平 98%、每 30 秒稳定丢 1292 包、混音体检「媒体 0%」。
                // 暂停语义一律交给 sink 内部（车机侧暂停无限期、引擎侧暂停 15 秒窗口），
                // 这里不再放任何门禁；播报路本来就不参与暂停（dropWhenPaused = false）。
                forwardingAllowed = true,
            )
            val navigation = sink === ttsSink
            if (io.github.shaonialife.carptocar.protocol.LinkRouter.current ==
                io.github.shaonialife.carptocar.protocol.LinkProtocol.AA
            ) {
                val target =
                    if (navigation) {
                        io.github.shaonialife.carptocar.protocol.LinkRouter.navAudio
                    } else {
                        io.github.shaonialife.carptocar.protocol.LinkRouter.mediaAudio
                    }
                if (!target.isRunning && android.os.SystemClock.uptimeMillis() - lastAudioDropLog >= AUDIO_DROP_LOG_MS) {
                    lastAudioDropLog = android.os.SystemClock.uptimeMillis()
                    logSink?.invoke("CARLIFE: AA ${if (navigation) "导航" else "媒体"}音频出口未就绪，PCM 未转发")
                }
                return
            }
            val sender =
                if (navigation) {
                    io.github.shaonialife.carptocar.carplay.SessionController.navAudioSender
                } else {
                    io.github.shaonialife.carptocar.carplay.SessionController.audioSender
                }
            if (sender?.isRunning == true) return
            val now = android.os.SystemClock.uptimeMillis()
            // 「流建成过、现在停了」（发包失败被 stop / 收尾没建回来）——这才是可自愈的故障，
            // 计数交给 SessionController 的音频自愈看门狗。sender == null 是「本轮没要声音」，
            // 属于用户意图，不计数。
            if (sender != null) {
                audioDeadDrops++
                audioDeadDropAtMillis = now
            }
            audioDroppedBytes += size
            if (now - lastAudioDropLog >= AUDIO_DROP_LOG_MS) {
                lastAudioDropLog = now
                // 文案要点：这里只说明「没有可用的 AirPlay 音频流」，**不是**「用户没勾声音」。
                // 旧文案写「本次连接未开启声音（勾选后即可出声）」，可它同样在
                // 「音频流还没协商出来」「刚拆链」时触发——2026-11-07 与 11-13 的日志里
                // 都出现过用户被这句话带偏（车机上明明勾了声音）。两种情况分开写。
                val why =
                    when {
                        sender == null && navigation ->
                            "导航流（101 AltAudio/default）没建起来（车机没声明该档或 SETUP 被拒）"
                        sender == null -> "本轮还没有音频流（AirPlay 音频通路没协商出来）"
                        !sender.isRunning -> "音频流已停（拆链/收尾后仍在推的残留 PCM）"
                        else -> "音频流存在但未就绪"
                    }
                logSink?.invoke(
                    "CARLIFE: 收到 CarLife 音频 ${audioDroppedBytes / 1024}KB，$why——已丢弃" +
                        "（若此时本应有声，请看上面 AUDIO: 协商/链路体检 两行）",
                )
                audioDroppedBytes = 0
            }
        }
    }

    /** 收到 CarLife 媒体信息（歌名/歌手/封面，或逐行歌词）：记录并广播，供 iAP2 0x5001 转发。 */
    private fun onMediaInfo(info: CarLifeMediaInfo) {
        // 前台服务保活用的假 MediaSession（歌名「车机音频直通」/ 歌手 CarPToCarL）会被
        // 引擎读回来当媒体源，污染歌名/歌词基线与时间戳。在管线最前端挡掉，一处覆盖全部下游。
        // 判据是歌名+歌手双条件，不会误伤真实歌曲（见 KeepAliveMediaFilter）。
        if (KeepAliveMediaFilter.isKeepAliveInfo(info)) {
            logSink?.invoke("CARLIFE: 丢弃保活会话的假媒体信息（song=${info.song} artist=${info.artist}）")
            return
        }
        // 歌词行不覆盖「真实歌名」基线：它是判断「MediaSession 与 CarLife 是否同一首歌」
        // 的唯一凭据（见 NowPlayingSourcePolicy），被歌词顶掉就再也判不出来了。
        // 先用**旧基线**判歌词，再更新基线：新形状 artist="<歌名>-<画家>" 必须靠它识别。
        val previousSong = mediaInfoSnapshot?.song
        val song = if (LyricLines.isLyricLine(info, previousSong)) previousSong else info
        mediaInfoSnapshot = MediaInfoSnapshot(info, song, android.os.SystemClock.uptimeMillis())
        mediaInfoListeners.forEach { runCatching { it(info) } }
    }

    /**
     * 8.9.1 新歌词通路（`0x10036` field 2 `mediaLyric`）的入口。
     *
     * 合成一条与 0x10035 老歌词同形状的信息后交给 [onMediaInfo]，
     * 这样 [LyricLines] 归属校验、歌词新鲜期、封面去重、0x5001 歌词分阶段全部复用，
     * 不需要在 iAP2 层新开字段（iAP2 的 NowPlayingUpdate 本来也没有歌词字段）。
     */
    private fun onMediaLyric(lyric: String) {
        // 老通道（8.6.8）下歌词只走 0x10035 的 song 字段，这里一律不介入，
        // 保证关闭开关时整个桥接链路逐字节不生效。
        if (!CarLifeLyricChannelOption.enabled891) return
        val base = mediaInfoSnapshot?.song
        val synthetic = LyricProgressBridge.synthesize(base, lyric)
        if (synthetic == null) {
            if (lastLyricBridgeSkip == null || android.os.SystemClock.uptimeMillis() - lastLyricBridgeSkip!! > 10_000L) {
                lastLyricBridgeSkip = android.os.SystemClock.uptimeMillis()
                logSink?.invoke(
                    "CARLIFE: 0x10036 歌词「${lyric.take(24)}」暂不显示——" +
                        if (base == null) "还没有 0x10035 真实曲目基线" else "基线不是有效曲目",
                )
            }
            return
        }
        lastLyricBridgeSkip = null
        // 8.9.1 的 mediaLyric 随 0x10036 每秒下发，同一行会在若干拍里反复出现
        // （12-02 实车日志里同一行 4ms 内到了 3 次，再叠加 MediaSession 回调）。
        // 老 8.6.8 的歌词行是 0x10035 换行才推一次，没有这种重复。这里补上等价的
        // 「换行才投递」闸门：同一行不进管线，切歌强制放行。切歌判据用真实曲目的
        // 歌名+歌手（任何版本都稳定存在），不用 songId——它可能是空串。
        val baselineId = base?.let { "${it.song}|${it.artist}" }
        val baselineChanged = baselineId != lastLyricBaselineId
        if (!baselineChanged && lyric == lastLyricLine) return
        lastLyricLine = lyric
        lastLyricBaselineId = baselineId
        onMediaInfo(synthetic)
    }

    /** 「歌词没有基线」提示的限频时刻；拿到基线后清零。 */
    private var lastLyricBridgeSkip: Long? = null

    /** 换行闸门：同一句歌词反复到达时只投递一次；切歌（真实曲目歌名/歌手变化）强制放行。 */
    private var lastLyricLine: String? = null

    @Volatile
    private var lastLyricBaselineId: String? = null

    // ---- 触控回传（车机 → 手机）----

    /**
     * 处理一次车机触摸报文。返回 true = 已被劫持链路消费（调用方无需再做其它触摸处理）。
     *
     * **坐标一律原样透传**（车机 display 坐标，即 viewW×viewH 域）。
     *
     * 引擎侧 `CarlifeTouchManager.dispatchTouchEvent` 拿到的 x/y 会自己乘
     * `getTouchXOffset()`：mix 连接下是 `CastConfig.width / mContainerWidth`，
     * 普通投屏下是 `手机屏宽 / mContainerWidth`——也就是说**引擎的输入域就是车机容器坐标，
     * 换算由它完成**。我们若先按码流 SPS 分辨率再缩一次，等于二次缩放：
     * 码流 1280×720、车机画布 1412×654 时横竖向各缩 10%，拖拽位移同比变小、
     * 松手落点偏移（v0.2.15 引入的问题，v0.2.17 撤销）。
     */
    fun handleTouch(
        slot: Int,
        x: Int,
        y: Int,
        down: Boolean,
    ): Boolean {
        if (!isActive) return false
        // HID 触摸报文最多两槽（TouchReports.SLOTS）；再多的槽位直接吞掉，避免漏到注入路径
        if (slot < 0 || slot > 1) return true
        val hu = client ?: return true
        if (viewW <= 0 || viewH <= 0) return true

        val now = android.os.SystemClock.uptimeMillis()
        // 顺序不能变：先记**原始**观测值（钳制前，才能发现「上报域 > 视图域」），
        // 再按它锁本次手势的映射域，最后才换算——DOWN 那一笔自己也要用刚观测到的域，
        // 否则第一下「点右边缘」还是会被钳到最右缘，用户得点第二次才准。
        if (x > observedMaxX) observedMaxX = x
        if (y > observedMaxY) observedMaxY = y
        // 新手势的两种情形都要重锁：①本来就没按住；②上一笔漏了 UP 且超时（下方补 UP 后
        // 仍然算新的一笔）——用与下面完全相同的判定，避免域停留在上一笔。
        if (down && (!touchPressed || now - lastTouchAt > NEW_GESTURE_GAP_MS)) lockGestureDomain()
        val tx = TouchDomainMapping.map(x, viewW, gestureDomainW).coerceIn(0, viewW - 1)
        val ty = TouchDomainMapping.map(y, viewH, gestureDomainH).coerceIn(0, viewH - 1)

        // 槽 1 单独处理：它只会让整笔手势切换到复合动作通道，不参与单点状态机。
        if (slot == 1) {
            onSecondPointer(hu, tx, ty, down, x, y)
            return true
        }

        // ---- 手势收尾：车机漏发 UP 会让引擎永久卡在「按住」状态 ----
        //
        // 引擎 onActionDownEvent 里有这段（已反汇编确认）：
        //   if (isErrorTouchModel()) { if (eventIng) { 记录 errorDown; return } }  // DOWN 被丢弃
        //   eventIng = true
        // 一旦某一笔的 UP 没送到，eventIng 永远是 true → 之后每一次 DOWN 都被丢弃，
        // 只剩 MOVE，而 MOVE 又被 isErrorEvent 判成「更靠近上次的错误按下点」而 return。
        // 表现就是：点一下（或拖一下）之后，整块屏幕再也点不动、拖不动。
        //
        // 所以不能等 3 秒兜底：只要与上一笔间隔超过 NEW_GESTURE_GAP_MS 又收到按下，
        // 就认定上一笔缺抬起，先补一个 UP 再开新笔。
        if (touchPressed) {
            val gap = now - lastTouchAt
            if (gap > NEW_GESTURE_GAP_MS && down) {
                finishGesture(hu, lastMoveX, lastMoveY, now, gap, "上一笔缺抬起 ${gap}ms")
            } else if (gap > STALE_TOUCH_MS) {
                finishGesture(hu, lastMoveX, lastMoveY, now, gap, "触摸超时 ${gap}ms")
            }
        }

        when {
            down && !touchPressed -> {
                touchPressed = true
                gestureStartAt = now
                gestureMoves = 0
                downX = tx
                downY = ty
                tapStartedAt = now
                lastTouchAt = now
                lastMoveX = tx
                lastMoveY = ty
                hu.touchDown(tx, ty)
                logSink?.invoke(
                    "CARLIFE: 触控 ↓ ($x,$y)→($tx,$ty)（视图 ${viewW}x$viewH${touchDomainNote()}）",
                )
            }

            down -> {
                // 不做本地节流：引擎 dispatchTouchEvent 自带 10ms 限频，
                // 本地再丢一次只会让拖拽变成「跳跃采样」。发送队列已按
                // 「MOVE 只留最新」合并，不会积压。
                lastTouchAt = now
                lastMoveX = tx
                lastMoveY = ty
                gestureMoves++
                if (multiActive) {
                    // 双指手势已切换到复合动作通道，第一根手指的移动也得走同一条通道，
                    // 否则引擎会在两条通道上各维护一套指针状态（实测会互相覆盖）。
                    multiMoves++
                    hu.touchAction(CarLifeProtocol.TouchAction.MOVE, tx, ty)
                } else {
                    hu.touchMove(tx, ty)
                }
            }

            touchPressed -> {
                // 短促且几乎没有位移 = 点击：用按下点收尾，避免车机端把轻微抖动
                // 当拖动、或把抬起坐标算到相邻控件上。双指手势不算点击。
                val isTap =
                    !multiActive &&
                        now - tapStartedAt <= TAP_MAX_MS &&
                        kotlin.math.abs(tx - downX) <= TAP_MAX_DRIFT_PX &&
                        kotlin.math.abs(ty - downY) <= TAP_MAX_DRIFT_PX
                finishGesture(
                    hu,
                    if (isTap) downX else tx,
                    if (isTap) downY else ty,
                    now,
                    now - lastTouchAt,
                    null,
                )
            }

            else -> return true
        }
        touchCount++
        if (touchCount % 200 == 0) {
            logSink?.invoke(
                "CARLIFE: 触控累计 $touchCount 条（已写入通道 ${hu.sentTouchCount} 条，" +
                    "坐标观测上限 ${observedMaxX}x$observedMaxY，视图 ${viewW}x$viewH${touchDomainNote()}）",
            )
        }
        return true
    }

    /**
     * 按当前观测上限锁定本次手势的映射域（0 = 不映射，原样透传）。
     *
     * 只在「触摸域自适应」开关打开、且上报域确实大于视图域时才启用；
     * 域发生变化打一行日志（每笔手势都打会刷屏，只在变化时打），上车验证看这行。
     */
    private fun lockGestureDomain() {
        if (!adaptiveTouchDomain) {
            gestureDomainW = 0
            gestureDomainH = 0
            // 开关关掉后重新打开要能重新打日志：复位成「未打过」
            loggedDomainW = -1
            loggedDomainH = -1
            return
        }
        val dw = TouchDomainMapping.domainFor(viewW, observedMaxX, enabled = true)
        val dh = TouchDomainMapping.domainFor(viewH, observedMaxY, enabled = true)
        gestureDomainW = if (dw == viewW) 0 else dw
        gestureDomainH = if (dh == viewH) 0 else dh
        if (gestureDomainW == loggedDomainW && gestureDomainH == loggedDomainH) return
        loggedDomainW = gestureDomainW
        loggedDomainH = gestureDomainH
        if (gestureDomainW == 0 && gestureDomainH == 0) {
            logSink?.invoke(
                "CARLIFE: 触摸域自适应已开——上报域未超出视图 ${viewW}x$viewH" +
                    "（观测上限 ${observedMaxX}x$observedMaxY），仍原样透传",
            )
            return
        }
        logSink?.invoke(
            "CARLIFE: 触摸域自适应——上报域 " +
                "${if (gestureDomainW > 0) gestureDomainW else viewW}x" +
                "${if (gestureDomainH > 0) gestureDomainH else viewH}" +
                " → 视图 ${viewW}x$viewH（观测上限 ${observedMaxX}x$observedMaxY）",
        )
    }

    /** 触摸日志里附带当前映射状态（未映射时返回空串，保持旧日志格式）。 */
    private fun touchDomainNote(): String {
        if (gestureDomainW == 0 && gestureDomainH == 0) return ""
        return "，上报域 ${if (gestureDomainW > 0) gestureDomainW else viewW}" +
            "x${if (gestureDomainH > 0) gestureDomainH else viewH}"
    }

    /**
     * 第二根手指（HID 槽 1）。
     *
     * 按下 → 整笔手势切到复合动作通道，先发 `ACTION_POINTER_DOWN | (1 shl 8)`；
     * 移动 → 发 `ACTION_MOVE`（带该手指坐标）；抬起 → `ACTION_POINTER_UP | (1 shl 8)`。
     * 之后第一根手指仍由 [handleTouch] 的槽 0 分支继续走复合通道，直到整笔结束。
     */
    private fun onSecondPointer(
        hu: CarLifeHuClient,
        tx: Int,
        ty: Int,
        down: Boolean,
        rawX: Int,
        rawY: Int,
    ) {
        val act = CarLifeProtocol.TouchAction
        if (!down) {
            if (!slot1Down) return
            slot1Down = false
            if (multiActive && touchPressed) {
                hu.touchAction(act.withPointer(act.POINTER_UP, 1), slot1X, slot1Y)
                logSink?.invoke("CARLIFE: 多指 ↑2 ($slot1X,$slot1Y) → POINTER_UP（手指 1）")
            }
            return
        }
        // 第一根手指还没按下就来了槽 1：多半是车机把占位槽报成按下，忽略
        if (!touchPressed) return
        if (!slot1Down) {
            slot1Down = true
            slot1X = tx
            slot1Y = ty
            if (!multiActive) {
                multiActive = true
                multiMoves = 0
                gestureMoves = 0
                hu.touchAction(act.withPointer(act.POINTER_DOWN, 1), tx, ty)
                logSink?.invoke(
                    "CARLIFE: 多指 ↓2 ($rawX,$rawY)→($tx,$ty) 进入双指模式" +
                        "（复合动作 0x68001，手指 1 按下）",
                )
            }
            return
        }
        // 已按住：坐标变化即该手指移动
        if (tx == slot1X && ty == slot1Y) return
        slot1X = tx
        slot1Y = ty
        if (!multiActive) return
        multiMoves++
        hu.touchAction(act.MOVE, tx, ty)
        if (multiMoves <= 5 || multiMoves % 20 == 0) {
            logSink?.invoke("CARLIFE: 多指 移动2 ($tx,$ty) MOVE#$multiMoves")
        }
    }

    /** 结束一笔手势：发 UP，并按需打印拖动摘要（点击不刷屏）。 */
    private fun finishGesture(
        hu: CarLifeHuClient,
        ux: Int,
        uy: Int,
        now: Long,
        gap: Long,
        abnormal: String?,
    ) {
        touchPressed = false
        lastTouchAt = now
        lastMoveX = ux
        lastMoveY = uy
        val act = CarLifeProtocol.TouchAction
        if (multiActive) {
            // 双指手势：先把还按着的手指 1 抬起，再用 ACTION_UP 收尾。
            // 顺序反了会让引擎留下一个永不放开的幽灵触点。
            if (slot1Down) {
                hu.touchAction(act.withPointer(act.POINTER_UP, 1), slot1X, slot1Y)
                slot1Down = false
            }
            hu.touchAction(act.UP, ux, uy)
            logSink?.invoke(
                "CARLIFE: 双指手势结束（手指 2 移动 $multiMoves 次）→ 复合通道 UP" +
                    (if (abnormal != null) " · $abnormal" else ""),
            )
            multiActive = false
            multiMoves = 0
        } else {
            slot1Down = false
            hu.touchUp(ux, uy)
        }
        val duration = now - gestureStartAt
        val span = kotlin.math.abs(ux - downX) + kotlin.math.abs(uy - downY)
        if (abnormal != null) {
            logSink?.invoke("CARLIFE: $abnormal → 补发 UP ($ux,$uy)")
        } else if (!multiActive && (gestureMoves >= 3 || duration >= 300L)) {
            logSink?.invoke(
                "CARLIFE: 手势结束 ${gestureMoves}次移动 时长${duration}ms " +
                    "位移${span}px ↓($downX,$downY) → UP($ux,$uy)",
            )
        }
        gestureMoves = 0
    }

    /** 新手势间隔：超过这个时长又收到按下，就认定上一笔的 UP 丢了（毫秒）。 */
    private const val NEW_GESTURE_GAP_MS = 220L

    /** 点击判定：按住时长上限（毫秒）。 */
    private const val TAP_MAX_MS = 350L

    /** 点击判定：允许的手指抖动（视频像素）。 */
    private const val TAP_MAX_DRIFT_PX = 8

    /** 按下后多久没有任何事件就认定 UP 丢失（毫秒）。 */
    private const val STALE_TOUCH_MS = 3_000L

    /** 「音频被丢弃」提示的限频（毫秒）。 */
    private const val AUDIO_DROP_LOG_MS = 10_000L

    // ---- [OPPO] Car+ 自动拉起 / 画布对齐 ----

    /**
     * 比对「车机画布」与「引擎实编尺寸」，比例差过大时登记一次待对齐重建。
     * 只在比例差超过 25% 时动手（避免引擎正常降档 1412×654 → 1280×720 被反复清栈）。
     */
    private fun noteCanvasMismatch(actualW: Int, actualH: Int) {
        val reqW = requestedW
        val reqH = requestedH
        if (canvasRealignTriedFor == (reqW to reqH)) return
        if (reqW <= 0 || reqH <= 0 || actualW <= 0 || actualH <= 0) return
        if (actualW == reqW && actualH == reqH) return
        val reqRatio = reqW.toDouble() / reqH
        val actRatio = actualW.toDouble() / actualH
        val relative = kotlin.math.abs(reqRatio - actRatio) / reqRatio
        if (relative < CANVAS_REALIGN_ASPECT_TOLERANCE) return
        if (pendingCanvasRealign != null) return
        pendingCanvasRealign = actualW to actualH
        logSink?.invoke(
            "CARLIFE: 车机画布 ${reqW}×$reqH 与引擎实编 ${actualW}×$actualH 比例差" +
                " ${(relative * 100).toInt()}%——本轮将重建一次 Car+ 让引擎按车机画布建编码器",
        )
    }

    /** 端口没开时尝试拉起 Car+（仅 OPPO 模式调用）。 */
    private fun tryAutoLaunchOpponent(clearTask: Boolean): Boolean {
        if (!oppoMode) return false
        val context = appContext ?: return false
        if (!autoLaunchEnabled(context)) return false
        if (launchFailStreak >= 6) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (lastLaunchAtMs > 0 && now - lastLaunchAtMs < LAUNCH_COOLDOWN_MS) return false
        return launchOppoCarPlus(clearTask = clearTask)
    }

    /** 自动拉起开关（默认开；非 ColorOS 机型上入口不存在会自动失效）。 */
    private fun autoLaunchEnabled(context: Context): Boolean =
        try {
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_LAUNCH, true)
        } catch (_: Throwable) {
            true
        }

    /** 依次尝试 Car+ 的两个 exported 入口（普通权限即可，不需要 root）。 */
    private fun launchOppoCarPlus(
        clearTask: Boolean,
        quiet: Boolean = false,
    ): Boolean {
        val context = appContext ?: return false
        lastLaunchAtMs = android.os.SystemClock.uptimeMillis()
        val entries =
            arrayOf(
                "${OppoCompat.OPPO_CAR_PACKAGE}.CarlifeActivity",
                "${OppoCompat.OPPO_CAR_PACKAGE}.connect.carlife.CarlifeAccessoryFoundActivity",
            )
        for (className in entries) {
            try {
                val intent =
                    Intent().apply {
                        component = ComponentName(OppoCompat.OPPO_CAR_PACKAGE, className)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (clearTask) addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    }
                context.startActivity(intent)
                launchCount++
                launchFailStreak = 0
                if (!quiet) {
                    logSink?.invoke(
                        "CARLIFE: 已拉起 Car+ → ${OppoCompat.OPPO_CAR_PACKAGE}/$className" +
                            if (clearTask) "（CLEAR_TASK 重开）" else "",
                    )
                }
                return true
            } catch (error: Throwable) {
                if (!quiet && launchFailStreak <= 3) {
                    logSink?.invoke("CARLIFE: 拉起 $className 失败：$error")
                }
            }
        }
        launchFailStreak++
        if (!quiet && launchFailStreak == 4) {
            logSink?.invoke("CARLIFE: 没有可用的 Car+ 入口（非 ColorOS 机型？），改为等待手动打开")
        }
        return false
    }

    private fun portListening(port: Int): Boolean =
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 800)
                true
            }
        } catch (error: Exception) {
            false
        }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
