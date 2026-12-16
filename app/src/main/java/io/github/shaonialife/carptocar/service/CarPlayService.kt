package io.github.shaonialife.carptocar.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import io.github.shaonialife.carptocar.EXTRA_CAR_APPROACH
import io.github.shaonialife.carptocar.MainActivity
import io.github.shaonialife.carptocar.bt.CarIdleGuard
import io.github.shaonialife.carptocar.carplay.SessionController
import io.github.shaonialife.carptocar.util.DebugFileLog
import io.github.shaonialife.carptocar.util.ScreenStateDiag

/**
 * 前台保活服务：连接建立期间以 connectedDevice 类型常驻，
 * 防止 app 退到后台后被系统/MagicOS 省电策略杀死导致断连。
 * 连接逻辑仍运行在 MainActivity 派生的线程里——本服务负责保住进程。
 *
 * ## 通知栏是这个服务的第二个职责：唯一「看得见、关得掉」的界面（2026-10-30）
 *
 * 靠近车机自动启动把界面拉成**后台运行**时（系统限制后台弹界面 / 屏幕锁着），
 * 用户面前没有任何窗口，最近任务里也找不到——连接在跑，人却看不见，更没法停。
 * 所以常驻通知不能只是一行「运行中」：它必须能回答两个问题——
 *
 * 1. **在做什么**（[SessionController.notificationSummary]，每 3 秒刷新一次阶段文案）；
 * 2. **怎么关**（通知上的「断开」按钮，走 [NotificationActionReceiver]，不依赖界面存活）。
 *
 * 通道用 IMPORTANCE_DEFAULT + 静音：LOW 在 MagicOS 上会被折叠进「静默通知」，
 * 等于没通知；DEFAULT 则常驻通知栏、有图标，但不响不震。
 */
class CarPlayService : Service() {
    override fun onCreate() {
        super.onCreate()
        KeepAliveMediaOption.load(applicationContext)
    }

    /**
     * 前台服务类型随开关变化：关掉媒体伪装后只声明 connectedDevice，
     * 不再给自己贴「媒体应用」标签。
     *
     * 始终带 `microphone`（2026-11-30）：AppOps 对 RECORD_AUDIO 的默认模式是
     * `foreground`，进程处于后台时录音**不报错、直接返回全 0**——表现就是按语音键后
     * `CAR-MIC` 帧数/接受数全对、`峰值=0 RMS=0`，引擎一个字听不见。
     * `dumpsys audio` 里的 AppOps 会留 `rejectTime`，能直接对上。
     */
    private fun foregroundTypes(): Int {
        val connected = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val microphone = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        return (if (KeepAliveMediaOption.enabled) {
            connected or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            connected
        }) or microphone
    }

    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    /** 状态文案刷新：通知栏要跟着阶段走，否则「已连接」和「等车机」长得一样。 */
    private val uiHandler = Handler(Looper.getMainLooper())
    private val stateTick =
        object : Runnable {
            override fun run() {
                refreshNotification()
                syncKeepAliveSession()
                uiHandler.postDelayed(this, STATE_TICK_MS)
            }
        }

    /**
     * 让 MediaSession 反映「音频流在不在推」。没有流就置 PAUSED，但**不释放会话**
     * （会话本身保持 active，重建要重新走系统侧登记，反而多一次抖动）。
     */
    private fun syncKeepAliveSession() {
        if (!KeepAliveMediaOption.enabled) {
            // 开关关闭：立即释放已有会话，车机不会再看到假音乐卡片。
            // 只在真的释放时打一行日志，避免每 3 秒刷屏。
            if (keepAliveSession != null) {
                releaseKeepAliveSession()
                fileLog("SVC: 媒体保活伪装已关闭——已释放假 MediaSession（车机不再看到音乐卡片）")
            }
            return
        }
        val playing = SessionController.audioStreamingNow
        if (keepAlivePlaying == playing && keepAliveSession != null) return
        runCatching {
            val session =
                keepAliveSession
                    ?: android.media.session.MediaSession(this, "CarPToCarL").also {
                        // **不设 FLAG_HANDLES_MEDIA_BUTTONS**：我们要的只是「媒体类身份」，
                        // 不抢按键。设了它，系统会把方向盘/耳机的媒体键优先投给我们这条
                        // 空会话，而真正的播放器（网易云等）收不到——1.2.59 好不容易理顺的
                        // 方控切歌会从这里断掉。
                        it.setFlags(0)
                        it.setMetadata(
                            android.media.MediaMetadata
                                .Builder()
                                .putString(
                                    android.media.MediaMetadata.METADATA_KEY_TITLE,
                                    "车机音频直通",
                                ).putString(
                                    android.media.MediaMetadata.METADATA_KEY_ARTIST,
                                    "CarPToCarL",
                                ).build(),
                        )
                        it.isActive = true
                        keepAliveSession = it
                        fileLog("SVC: 保活 MediaSession 已登记（降低被系统冻结的概率）")
                    }
            session.setPlaybackState(
                android.media.session.PlaybackState
                    .Builder()
                    .setState(
                        if (playing) {
                            android.media.session.PlaybackState.STATE_PLAYING
                        } else {
                            android.media.session.PlaybackState.STATE_PAUSED
                        },
                        android.media.session.PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                        if (playing) 1f else 0f,
                    ).build(),
            )
            keepAlivePlaying = playing
        }.onFailure { fileLog("SVC: MediaSession 同步失败 - ${it.message}") }
    }

    private fun releaseKeepAliveSession() {
        keepAlivePlaying = null
        runCatching {
            keepAliveSession?.isActive = false
            keepAliveSession?.release()
        }
        keepAliveSession = null
    }

    /**
     * 冻结监视：每秒一次心跳，靠 `elapsedRealtime()` 的跳变判定进程是否被系统冻结过。
     *
     * 放在前台服务里而不是会话线程里，因为主线程被冻结时 Handler 同样停摆——
     * 解冻后第一次 tick 就会看到「本该 1 秒前跑的心跳，现在才到」，差值就是冻结时长。
     */
    private val freezeWatch = FreezeWatch()

    /**
     * 保活用 MediaSession（2026-11-17）。
     *
     * 目的不是「放歌」，是让系统把我们当成**正在播放音频的媒体应用**：
     * 前台服务 + 唤醒锁都拿齐了，国产 ROM 的冻结策略仍然会挂起进程（两份实车日志：
     * 荣耀 7s/19s/25s、一加 10s，每次冻结都让车机按 keepAlive 超时把会话撤掉）。
     * 而「媒体类前台服务 + 活跃 MediaSession」是各家省电策略里唯一被普遍豁免的组合。
     *
     * 只在**音频流真的在推**时置为 PLAYING，其余时候置为 PAUSED——不假装在播，
     * 免得手机媒体控制中心出现一张空的播放卡。
     *
     * **必须被通知监听器忽略**：`MediaListenerService` 会遍历活跃会话找「正在播放」的那条，
     * 我们自己的会话混进去会让车机歌名变成 CarPToCarL 自己。那边已按包名过滤。
     */
    private var keepAliveSession: android.media.session.MediaSession? = null

    /** 上一次同步给 MediaSession 的播放态（避免每 3 秒重复写状态、重复唤醒系统）。 */
    private var keepAlivePlaying: Boolean? = null

    private val freezeTick =
        object : Runnable {
            override fun run() {
                val frozen = freezeWatch.tick(android.os.SystemClock.elapsedRealtime())
                if (frozen > 0) {
                    // 先把「刚冻过」记到全局：短冻结（<10s）不会走重建，但一样能把会话拖死，
                    // 拆链归因要靠这一笔才不冤枉音频档（见 ProcFreeze 注释）。
                    ProcFreeze.noteDetected()
                    val seconds = frozen / 1_000
                    val stallMillis = freezeWatch.stallMillis(frozen)
                    SessionController.appendLog(
                        "PROC: 进程被系统冻结 ${frozen}ms（≈$seconds 秒，心跳中断 ${stallMillis}ms）——" +
                            "冻结期间不发帧、不回 keepAlive，车机多半已按超时撤掉会话" +
                            " [DIAG] ${ScreenStateDiag.inlineSnapshot()}",
                    )
                    // 短暂迟到（< 10s）只记录不惊动：会话通常没受伤，重建反而多一次断链
                    if (frozen >= FreezeWatch.RECOVER_MIN_FROZEN_MS) {
                        SessionController.onProcessResumed(frozen)
                    }
                }
                uiHandler.postDelayed(this, FreezeWatch.DEFAULT_TICK_MS)
            }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 息屏保活：CPU 唤醒锁维持编码/协议线程与 TCP 存活探测的响应；
     * WiFi 低延迟锁阻止无线进入激进省电（否则接收端 20s 内判死拆链）。
     */
    private fun acquireLocks() {
        if (wakeLock?.isHeld == true && wifiLock?.isHeld == true) {
            // 两把锁都在：只同步状态供音频停顿行读取，不重复刷日志。
            ScreenStateDiag.onLocksChanged(cpu = true, wifi = true)
            return
        }
        val power = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        wakeLock =
            power.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "CarPlaySender:session").apply {
                setReferenceCounted(false)
                acquire()
            }
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        wifiLock =
            wifi
                .createWifiLock(
                    android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                    "CarPlaySender:wifi",
                ).apply {
                    setReferenceCounted(false)
                    acquire()
                }
        // 息屏诊断（2026-12-02）：把「锁有没有真的拿到」记成一行 DIAG，
        // 与屏幕广播、音频停顿行对齐。读 isHeld 而不是写死 true——
        // 若某把锁申请失败，日志要如实反映，否则会误判成「锁在但 ROM 无视」。
        val cpuHeld = wakeLock?.isHeld == true
        val wifiHeld = wifiLock?.isHeld == true
        ScreenStateDiag.onLocksChanged(applicationContext, cpu = cpuHeld, wifi = wifiHeld)
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.release() }
        wakeLock = null
        runCatching { wifiLock?.release() }
        wifiLock = null
        // 服务销毁后不再持有锁：同步给诊断状态，避免音频收尾日志误报 HELD。
        ScreenStateDiag.onLocksChanged(cpu = false, wifi = false)
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        // 必须显式指定类型为 connectedDevice：
        // 2 参 startForeground 会拾取 manifest 声明的全部类型（含 mediaProjection），
        // 而 Android 14 启动 mediaProjection 类型要求 AppOps PROJECT_MEDIA（用户当次授权才有效）——
        // 重启/授权过期后直接 SecurityException 崩溃（2026-10-09 实测踩坑）。
        val types = foregroundTypes()
        val failure = runCatching {
            androidx.core.app.ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                // mediaPlayback 与 connectedDevice 一起声明（2026-11-17）：
                // 车机在的时候我们是「连着设备」，同时在把音频往车上送——这两个身份都成立。
                // 只报 connectedDevice 时，国产 ROM 的冻结策略仍会挂起进程（1.2.62/1.2.63
                // 两份实车日志里各有 7s / 10s / 19s / 25s 的冻结，全部导致车机按 keepAlive
                // 超时撤会话）。带上媒体类身份 + 活跃 MediaSession 才稳。
                // microphone（2026-11-30）：AppOps 对 RECORD_AUDIO 是 foreground 模式，
                // 没有这个类型时后台录音返回全 0（语音键「拉起但听不见」的根因）。
                types,
            )
        }.exceptionOrNull()
        if (failure == null) {
            // 成功也要落一行：没有这行日志就无法从「录音全 0」反推服务当时到底带没带
            // microphone（2026-11-30 22:57/23:04 两次全 0，就是卡在这个信息缺口上）。
            fileLog("SVC: 前台服务已启动 types=0x${types.toString(16)}（含 microphone）")
        } else {
            // Android 14 对 microphone 类型有 while-in-use 限制：从后台声明会被拒。
            // 服务本身不能因为「要录音」就起不来，退回不带 microphone 的组合；
            // 代价是后台录音被系统静音，表现为 CAR-MIC 统计 `峰值=0 RMS=0`。
            val fallback = types and android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE.inv()
            fileLog(
                "SVC: 带 microphone 的前台服务被拒（${failure.javaClass.simpleName}: ${failure.message}）" +
                    "——退回 types=0x${fallback.toString(16)}，后台录音会被系统静音",
            )
            runCatching {
                androidx.core.app.ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(),
                    if (fallback != 0) fallback else types,
                )
            }.onFailure { fileLog("SVC: startForeground 失败 - ${it.message ?: it.javaClass.simpleName}") }
        }
        acquireLocks()
        // 通知栏文案跟着会话阶段走：服务一活就开始刷新，销毁时停。
        uiHandler.removeCallbacks(stateTick)
        uiHandler.post(stateTick)
        // 冻结监视：重置起算点后再开始心跳（服务重启时不能拿上一轮的 lastTick 算差值）
        uiHandler.removeCallbacks(freezeTick)
        freezeWatch.reset()
        uiHandler.postDelayed(freezeTick, FreezeWatch.DEFAULT_TICK_MS)
        // 授权结果在（用户刚确认投屏）时：升级前台类型再创建投影（try/catch 兜底不崩）
        if (pendingProjectionResult != null) {
            upgradeToProjection()
            takeProjection()
        } else if (mediaProjection != null) {
            upgradeToProjection()
        }
        return START_STICKY
    }

    /**
     * 用户从最近任务划掉了 App（2026-10-30 实机反馈）。
     *
     * 划卡片只销毁 Activity，**不会**停前台服务——于是出现「窗口关掉了、进程还在、
     * 通知栏那条还挂着」的观感：用户已经明确表示不要它了，系统却按服务的意愿继续保活。
     *
     * 这里把它当作用户的终态指令：走和「通知栏断开」「车机远离 30 秒」一样的收摊路径
     * （结束会话 → 停服务 → 清通知 → 退进程），并置抑制避免车机还连着时立刻又被拉起。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        CarIdleGuard.shutdown(
            this,
            reason = "用户从最近任务划掉了 App",
            killProcess = true,
            suppressAutoStart = true,
        )
        super.onTaskRemoved(rootIntent)
    }

    private fun takeProjection() {
        val (code, data) = pendingProjectionResult ?: return
        pendingProjectionResult = null
        try {
            val manager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            val projection = manager.getMediaProjection(code, data)
            // Android 14+：createVirtualDisplay 前必须注册回调（资源管理强制）
            projection?.registerCallback(
                object : android.media.projection.MediaProjection.Callback() {
                    override fun onStop() {
                        mediaProjection = null
                        // 关键诊断：授权丢失会导致音频/镜像不可用（此前只写 logcat，HKS 加密看不到）
                        fileLog("SVC: MediaProjection 被系统停止（onStop）——音频/镜像需重新授权")
                    }
                },
                android.os.Handler(android.os.Looper.getMainLooper()),
            )
            mediaProjection = projection
            if (projection != null) {
                fileLog("SVC: MediaProjection 就绪（投影创建成功）")
            } else {
                fileLog("SVC: getMediaProjection 返回 null（授权结果已失效？）")
            }
        } catch (error: Exception) {
            fileLog("SVC: getMediaProjection 失败 - ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun upgradeToProjection() {
        try {
            androidx.core.app.ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                foregroundTypes() or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } catch (error: Exception) {
            fileLog("SVC: 升级 mediaProjection FGS 类型失败 - ${error.message}")
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(stateTick)
        uiHandler.removeCallbacks(freezeTick)
        freezeWatch.reset()
        releaseKeepAliveSession()
        releaseLocks()
        // Android 14+：MediaProjection 与前台的 mediaProjection 类型绑定——
        // 保活服务停止（如用户点「断开连接」）时系统会连带停止投影。
        fileLog(
            "SVC: onDestroy（保活服务停止）mediaProjection=" +
                (if (mediaProjection != null) "仍在（即将被系统回收）" else "null"),
        )
        super.onDestroy()
    }

    /** 投影生命周期等关键事件：logcat + 文件双写（HKS 环境下文件是唯一可读通道）。 */
    private fun fileLog(message: String) {
        android.util.Log.i("CarPlayService", message)
        DebugFileLog
            .append(this, message)
    }

    companion object {
        /**
         * 通道 id 与 1.2.2 之前**不同**：旧通道 `carplay_connection` 建成了 IMPORTANCE_LOW，
         * 在 MagicOS 上会被折叠进「静默通知」——用户面前等于没有通知。
         * 通道的重要级别创建后程序改不了（只有用户能改），所以换 id 重建。
         */
        private const val CHANNEL_ID = "carplay_session_v2"
        private const val LEGACY_CHANNEL_ID = "carplay_connection"

        /** 常驻通知 id：收摊时由 [io.github.shaonialife.carptocar.bt.CarIdleGuard] 兜底撤掉。 */
        const val NOTIFICATION_ID = 1

        /** 通知栏文案刷新间隔：够跟上阶段变化，又不至于频繁唤醒。 */
        private const val STATE_TICK_MS = 3_000L

        /** 首帧文案（服务刚起来、[SessionController.notificationSummary] 还没跑第一轮时用）。 */
        private const val DEFAULT_TEXT = "正在准备连接车机…（点「断开」可随时停止）"

        /** 通知上的「断开」——直接断开并停服务，不依赖界面是否存活。 */
        const val ACTION_DISCONNECT = "io.github.shaonialife.carptocar.action.NOTIFICATION_DISCONNECT"

        /** 镜像模式：授权后由 MainActivity 写入；服务重声明 FGS 类型后方可创建虚拟屏。 */
        @Volatile
        var mediaProjection: android.media.projection.MediaProjection? = null

        /** 授权结果暂存：由服务在前台类型升级后调用 getMediaProjection（Android 14+ 顺序要求）。 */
        @Volatile
        var pendingProjectionResult: Pair<Int, Intent>? = null

        /**
         * 拉起前台服务。
         *
         * **绝不能让它抛出去**：Android 12+ 从后台调 `startForegroundService` 会抛
         * `ForegroundServiceStartNotAllowedException`，而这里的调用点全在后台线程/广播回调里，
         * 抛出来就被上层吞掉——服务没起来、日志里一个字都没有。2026-11-30 23:04 那次
         * 「语音键拉起、麦克风全 0」就是查不到服务到底起没起。失败也要留痕。
         */
        fun start(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, CarPlayService::class.java))
            }.onFailure {
                DebugFileLog.append(
                    context,
                    "SVC: 前台服务启动被拒——${it.javaClass.simpleName}: ${it.message}",
                )
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CarPlayService::class.java))
        }
    }

    /** 文案随会话阶段刷新（通知栏是后台连接时唯一的可见界面）。 */
    private fun refreshNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching {
            manager.notify(NOTIFICATION_ID, buildNotification(SessionController.notificationSummary()))
        }
    }

    private fun buildNotification(text: String = DEFAULT_TEXT): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "车机连接",
                    // DEFAULT + 静音：LOW 会被 MagicOS 折叠进「静默通知」，等于看不见；
                    // DEFAULT 常驻通知栏有图标，但通道里不给声音、不给震动。
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "连接车机期间常驻，可在此直接断开"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                },
            )
            // 旧通道留着只会在设置里多一条「静默」的重复项，删掉
            runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
        }
        // 点击通知 → 打开 App 主界面，并带 EXTRA_CAR_APPROACH 重新武装自动连接。
        // 2026-11-30：以前只开界面不重连——连接中服务被回收后，点残留通知只看到 IDLE
        // 却不会重新发起连接，与「靠近通知兜底」的语义不一致。
        val contentIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_CAR_APPROACH, true)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        // 「断开」用广播而不是 Activity：后台自动连接时界面可能根本不存在，
        // 通知是用户唯一能点的地方，必须能独立于界面把会话停掉。
        val disconnectIntent =
            PendingIntent.getBroadcast(
                this,
                1,
                Intent(this, NotificationActionReceiver::class.java).setAction(ACTION_DISCONNECT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            // IMMEDIATE（API 31+）：不加这条时系统允许把新前台服务的通知延后 10 秒展示，
            // 期间服务处于「未完成启动」状态——部分 ROM 会顺势判它可被冻结。
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("CarPToCarL · 车机连接")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .addAction(0, "断开", disconnectIntent)
            .addAction(0, "打开界面", contentIntent)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
    }
}
