package io.github.shaonialife.carptocar

import android.Manifest
import android.animation.ObjectAnimator
import android.app.AlertDialog
import android.app.NotificationManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import io.github.shaonialife.carptocar.aap.AapLinkManager
import io.github.shaonialife.carptocar.aap.usb.UsbAccessoryPermissionException
import io.github.shaonialife.carptocar.amap.AmapNaviSource
import io.github.shaonialife.carptocar.bt.AppUiPresence
import io.github.shaonialife.carptocar.bt.BtAudioHoldOption
import io.github.shaonialife.carptocar.bt.BtCompatPrefs
import io.github.shaonialife.carptocar.bt.BtHandoffDelayOption
import io.github.shaonialife.carptocar.bt.BtKeepConnectedOption
import io.github.shaonialife.carptocar.bt.BtProfiles
import io.github.shaonialife.carptocar.bt.CarApproachPrefs
import io.github.shaonialife.carptocar.bt.CarApproachReceiver
import io.github.shaonialife.carptocar.bt.CarApproachWake
import io.github.shaonialife.carptocar.bt.CarCompanionWake
import io.github.shaonialife.carptocar.bt.DiscoverableOption
import io.github.shaonialife.carptocar.bt.TargetDevicePrefs
import io.github.shaonialife.carptocar.carlife.CarGpsOption
import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.carlife.CarLinkCoordinator
import io.github.shaonialife.carptocar.carlife.PhoneCarLink
import io.github.shaonialife.carptocar.carlife.CarLifeLyricChannelOption
import io.github.shaonialife.carptocar.carplay.SessionController
import io.github.shaonialife.carptocar.carplay.airplay.AirPlayTransportOption
import io.github.shaonialife.carptocar.carplay.airplay.AudioFirstOption
import io.github.shaonialife.carptocar.carplay.airplay.FeatureTrimOption
import io.github.shaonialife.carptocar.carplay.airplay.WallClockTimingOption
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkLargeIdOption
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkProtocolOption
import io.github.shaonialife.carptocar.carplay.iap2.MfiCertBytesOption
import io.github.shaonialife.carptocar.carplay.iap2.NavCardRefreshOption
import io.github.shaonialife.carptocar.carplay.iap2.NowPlayingFireAndForgetOption
import io.github.shaonialife.carptocar.carplay.media.audio.AudioCompatExperiment
import io.github.shaonialife.carptocar.carplay.media.audio.AudioQueueOption
import io.github.shaonialife.carptocar.carplay.media.audio.AudioRatePreference
import io.github.shaonialife.carptocar.input.KnobHardKeyOption
import io.github.shaonialife.carptocar.input.KnobRouter
import io.github.shaonialife.carptocar.input.TouchRouter
import io.github.shaonialife.carptocar.launcher.settings.AutoConnectPrefs
import io.github.shaonialife.carptocar.launcher.settings.DevModePrefs
import io.github.shaonialife.carptocar.launcher.settings.DisplayPrefs
import io.github.shaonialife.carptocar.legal.DisclaimerDialog
import io.github.shaonialife.carptocar.legal.DisclaimerPrefs
import io.github.shaonialife.carptocar.legal.needsDisclaimerAtLaunch
import io.github.shaonialife.carptocar.protocol.ConnectionRouter
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.protocol.SourceRouter
import io.github.shaonialife.carptocar.service.KeepAliveMediaOption
import io.github.shaonialife.carptocar.session.ConnectionPreflight
import io.github.shaonialife.carptocar.session.PermissionRepair
import io.github.shaonialife.carptocar.session.VideoReadyGateOption
import io.github.shaonialife.carptocar.ui.AaSettingsUi
import io.github.shaonialife.carptocar.ui.ConnectionStageCard
import io.github.shaonialife.carptocar.ui.DarkMessageDialog
import io.github.shaonialife.carptocar.ui.PanelWindow
import rikka.shizuku.Shizuku
import io.github.shaonialife.carptocar.ui.SignalWavesView
import io.github.shaonialife.carptocar.util.AppVersion
import io.github.shaonialife.carptocar.util.Bg
import io.github.shaonialife.carptocar.util.DeviceIdentity
import io.github.shaonialife.carptocar.util.LogExporter
import io.github.shaonialife.carptocar.util.SysShell
import io.github.shaonialife.carptocar.video.StreamFps
import java.util.Locale

/**
 * 「靠近车机」自动启动标记（2026-10-30）：由 [io.github.shaonialife.carptocar.bt.CarApproachReceiver]
 * 在检测到目标车机蓝牙靠近时放进 Intent。带这个标记进来 = 冷启动自动连接，
 * 也可以在 App 已在后台时重新武装一次自动连接（onNewIntent）。
 */
const val EXTRA_CAR_APPROACH = "io.github.shaonialife.carptocar.extra.CAR_APPROACH"

/**
 * 手机侧界面（Material 3 暗色重构，设计稿 design/phone-ui-proto.html）：
 * 英雄卡承载连接状态与主操作；连接准备清单化；Shell 状态与日志折叠收纳。
 * 会话管线（对象、日志缓冲）全部由 [SessionController] 持有——Activity 只是挂屏：
 * 销毁重建不影响会话，重进界面日志自动续显；连接状态由 1s 轮询对账。
 */
class MainActivity : AppCompatActivity() {
    private enum class HeroState { IDLE, CONNECTING, CONNECTED }

    /** 连接中的默认副标题（无阶段提示时）。 */
    private companion object {
        const val DEFAULT_CONNECTING_HINT = "蓝牙 iAP2 握手 → 加入车机热点 → 建立 CarPlay 会话"
        const val KEY_DISCLAIMER_DEADLINE = "disclaimer_deadline"
        const val KEY_STEERING_PHONE_PERMISSION_REQUESTED = "steering_phone_permission_requested"

        /** OPPO：Shizuku 授权请求码（免 root 读本机蓝牙 MAC）。 */
        const val REQ_SHIZUKU = 1001

        /** 本机蓝牙地址未填写：英雄卡副标题与输入框下方提示共用同一句。 */
        const val HINT_MAC_MISSING = "本机蓝牙地址未填写 —— 请先在下方填写并保存"

        /** 未填写时被拦下的 Snackbar 文案。 */
        const val TIP_MAC_MISSING = "本机蓝牙地址未填写 —— 请先在「连接准备」里填写并保存"

        /** 地址就绪时的英雄卡副标题（与「未填写」提示互斥）。 */
        const val HINT_IDLE_READY = "与车机蓝牙完成配对后，点击下方按钮发起无线连接"

        /** 「启动连接」被门禁拦下时的视觉强度（不透明度）。 */
        const val CTA_BLOCKED_ALPHA = 0.45f

        /** 可发现时长（秒）：系统上限 300，覆盖一次完整的配对+建链。 */
        const val DISCOVERABLE_DURATION_SECONDS = 300

        /** 两次「请求可发现」之间的最短间隔（ms）：同一进程里连点「启动连接」不重复弹框。 */
        const val DISCOVERABLE_REQUEST_INTERVAL_MS = 120_000L
    }

    private lateinit var deviceSubtitle: TextView
    private lateinit var signalWaves: SignalWavesView
    private lateinit var hubPlate: FrameLayout
    private lateinit var hubCar: ImageView

    /** 连接成功瞬间出现的轻提示（图标本体不变，3s 后消失）。 */
    private lateinit var heroAudioHint: TextView
    private lateinit var hubCaption: TextView
    private lateinit var heroStateText: TextView
    private lateinit var heroSubline: TextView
    private lateinit var heroStats: TextView

    /** 「显示」卡片里的分辨率行（车机通告值 + 本次码流尺寸）。 */
    private lateinit var displayResolutionNote: TextView
    private lateinit var heroProgress: View
    private lateinit var ctaButton: LinearLayout
    private lateinit var ctaIcon: ImageView
    private lateinit var ctaLabel: TextView
    private lateinit var audioTag: TextView
    private lateinit var protocolTabCarplay: TextView
    private lateinit var protocolTabAa: TextView
    private var protocolTabAaSelected: Boolean? = null
    private lateinit var readyCount: TextView
    private lateinit var ssidInput: EditText
    private lateinit var macInput: EditText

    /** 测试台接收端地址（IP:端口）——见 [SessionController.connectTestSink]。 */
    private lateinit var mockSinkInput: EditText
    private lateinit var preflightSummary: TextView
    private lateinit var tvMacHint: TextView
    private lateinit var btDesc: TextView
    private lateinit var btBadge: TextView
    private lateinit var btnPickTarget: TextView
    private lateinit var logBody: View
    private lateinit var logChevron: ImageView
    private lateinit var switchLog: androidx.appcompat.widget.SwitchCompat
    private lateinit var logText: TextView
    private lateinit var carLifeStatus: TextView

    /** 上一拍视频是否在推流（用于检测画面源投屏成功的上升沿，记录自动拉起判据）。 */
    private var lastVideoFlowing = false
    private lateinit var snackbar: TextView

    /** 连接阶段卡片（只读快照，沿用英雄卡的 1s tick 刷新）。 */
    private lateinit var connectionStageCard: ConnectionStageCard

    /** 设置页是否正在显示（返回键优先退出设置页）。 */
    private var settingsOpen = false

    // ---- 英雄卡状态机（1s 轮询 SessionController 对账）----
    private var heroState: HeroState? = null
    private var connectedAt = 0L
    private var hubBlink: ObjectAnimator? = null

    /** 连接成功后 3 秒自动收起轻提示；重复连接会重新计时。 */
    private val hideHeroAudioHint =
        Runnable {
            if (!isFinishing && !isDestroyed) heroAudioHint.visibility = View.GONE
        }

    // 英雄卡实时帧率：1s 轮询对 VideoSender 已发帧计数取差值
    private var lastSentFrames = 0L
    private var aaStatsAtMs = 0L
    private var aaSourceFrames = 0L
    private var aaWrittenFrames = 0L

    /** 免责声明倒计时截止时刻（elapsedRealtime；旋转重建后透传，不重新计时）。 */
    private var disclaimerDeadlineAt = 0L

    private var activeDisclaimer: androidx.appcompat.app.AlertDialog? = null
    private var aaSettings: AaSettingsUi? = null

    /**
     * 冷启动自动连接请求挂起中：等前置条件齐备（免责声明已接受、启动残留扫描已结束、
     * 英雄卡空闲）才真正发起。旋转/重建不会置位——[maybeAutoConnect] 全程幂等。
     */
    private var autoConnectRequested = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val heroTick: Runnable =
        object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                tickHero()
                mainHandler.postDelayed(this, 1_000L)
            }
        }

    /**
     * 挂屏注册：日志续显（含划掉界面重进时已有会话的历史日志）+ SSID 回填。
     */
    private val uiHintSinkRef: (String) -> Unit = { message ->
        runOnUiThread { if (!isFinishing && !isDestroyed) snack(message, 6_000L) }
    }

    /** 当前打开的「加入热点」确认弹窗：取消连接时联动关闭（触发流程中止）。 */
    private var wifiJoinDialog: androidx.appcompat.app.AlertDialog? = null

    /** MIB3 控制链路的首页监听（onDestroy 摘掉，避免单例持有 Activity）。 */

    private val logListener: (String) -> Unit = { line ->
        runOnUiThread {
            // 与上面 uiHintSink 保持一致：`||` 等于「只要没同时满足两个条件就继续用视图」，
            // finish() 之后到 onDestroy 之间（isFinishing=true、isDestroyed=false）仍会
            // 往正在拆除的控件里追加文本。
            if (!isFinishing && !isDestroyed) appendConsole(line)
        }
    }

    private val ssidSink: (String) -> Unit = { ssid ->
        runOnUiThread { ssidInput.setText(ssid) }
    }

    /**
     * 单权限申请入口。**只用于「通知」这类不属于连接前提的权限。**
     *
     * 连接前提的权限不能走这里：Android 12+ 的 `BLUETOOTH_CONNECT`、
     * `NEARBY_WIFI_DEVICES`（以及 12/12L 的定位）是各自独立的条目，逐个申请就会
     * 连续弹出好几个内容几乎一样的系统框（框里都带应用名），用户看到的是
     * 「怎么一直要我点」。连接前统一走 [connectionPermissionLauncher]——
     * 一次请求、一个框。
     */
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            log("权限申请结果: $granted")
        }

    /**
     * 连接时的运行时权限，一次性打包申请。电话权限只用于车机接听和挂断。
     *
     * 系统对同一权限组（Android 13+ 的「附近的设备」组）只显示一个授权框，
     * 所以把 `BLUETOOTH_CONNECT` 与 `NEARBY_WIFI_DEVICES` 放进同一次请求里，
     * 用户点一次「允许」就够；分成两次请求则会连弹两个框，正是「一直提示」的根源。
     */
    private val connectionPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            log(
                "权限申请结果: " +
                    result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" },
            )
            val missing =
                result
                    .filter { (permission, granted) ->
                        !granted && permission != Manifest.permission.ANSWER_PHONE_CALLS
                    }.keys
            when {
                missing.isNotEmpty() -> {
                    connectionPermissionDenied.set(true)
                    promptConnectionPermissionDenied(missing)
                }

                pendingStartAfterPermission.compareAndSet(true, false) -> {
                    val allow = pendingStartAllowDiscoverable
                    pendingStartAllowDiscoverable = false
                    proceedToConnect {
                        ensureBluetoothReady(allowDiscoverable = allow) {
                            startConnectionNow(allowDiscoverable = allow)
                        }
                    }
                }
            }
        }

    /** 权限授权后自动继续启动连接（「只想开个开关」的路径上不要置位）。 */
    private val pendingStartAfterPermission =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    /**
     * 体检页「一键获取缺失权限」用的运行时权限申请。
     *
     * 与 [connectionPermissionLauncher] **刻意分开**：那个的失败分支要置
     * [connectionPermissionDenied] 并弹自家说明，因为它是"连接流程的一部分"；
     * 这里只是补权限，失败就继续下一项，不该反过来挡住连接。
     */
    private val repairPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            log(
                "PERM: 申请结果 " +
                    result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" },
            )
            advancePermissionRepair()
        }

    /** 跳系统设置页 / 系统开关框；用户回来后继续下一项。 */
    private val repairPageLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            advancePermissionRepair()
        }

    /** 本轮「一键获取」还没走完的步骤（FIFO，见 [startPermissionRepair]）。 */
    private val repairQueue = ArrayDeque<PermissionRepair.Step>()

    /** 本轮已经放弃的步骤（页面拉不起来）：记下来避免在同一轮里反复重试。 */
    private val repairGiveUp = mutableSetOf<PermissionRepair.Step>()

    private var repairRunning = false

    /**
     * 本进程内已被拒绝过：**不再重复弹系统框**。
     *
     * 重复弹没有意义——系统从第三次起自己就不显示了，调用只会立刻返回「未授权」，
     * 白白让用户以为程序在反复索要权限。改为记日志 + 一次自家提示（带「去设置」）。
     */
    private val connectionPermissionDenied =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    /** 「缺权限，请去设置」这条自家提示每个进程只弹一次，之后只记日志。 */
    private val permissionHintShown =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * 连接前必须拿到的权限（缺哪个列哪个）。
     *
     * - 13+：`BLUETOOTH_CONNECT`（iAP2 控制通道）+ `NEARBY_WIFI_DEVICES`
     *   （`WifiNetworkSpecifier`／热点建议；缺了它 `requestNetwork` 会**静默挂起**，
     *   既不回调也不抛异常，现场表现是「发起加入后一条日志都没有」）；
     * - 12/12L：`BLUETOOTH_CONNECT` + `ACCESS_FINE_LOCATION`（那时应用专属网络
     *   还靠定位权限来判定可连接的 WiFi）。
     */
    private fun requiredConnectionPermissions(): List<String> {
        val missing = mutableListOf<String>()
        if (!isGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
            missing += Manifest.permission.BLUETOOTH_CONNECT
        }
        // 语音助手：引擎在语音态把麦克风外包给「车机」，而实测车机不推流，
        // 只能由本机代录再按 0x58001 写回（见 SessionController.startPhoneMic）。
        // 没有这条权限，语音键能拉起助手但一个字都听不到。
        if (!isGranted(Manifest.permission.RECORD_AUDIO)) {
            missing += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!isGranted(Manifest.permission.NEARBY_WIFI_DEVICES)) {
                missing += Manifest.permission.NEARBY_WIFI_DEVICES
            }
        } else if (!isGranted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            missing += Manifest.permission.ACCESS_FINE_LOCATION
        }
        return missing
    }

    /**
     * 权限被拒后的唯一提示：说明缺哪一项、为什么必须给，并给一个「去设置」按钮。
     *
     * 提示只弹一次（[permissionHintShown]），避免每次点「启动连接」都被自己的框挡住。
     */
    private fun promptConnectionPermissionDenied(missing: Collection<String>) {
        if (!permissionHintShown.compareAndSet(false, true)) return
        val names =
            missing.joinToString("、") { permission ->
                when (permission.substringAfterLast('.')) {
                    "BLUETOOTH_CONNECT" -> "附近的蓝牙设备"
                    "NEARBY_WIFI_DEVICES" -> "附近的 WLAN 设备"
                    "ACCESS_FINE_LOCATION" -> "位置信息"
                    else -> permission.substringAfterLast('.')
                }
            }
        DarkMessageDialog.show(
            activity = this,
            title = "缺少「$names」权限",
            message =
                "没有这项权限，系统不允许 App 加入车机热点，也不允许通过蓝牙与车机通信，" +
                    "连接必然失败。\n\n这是 Android 的系统级授权，只能由你点一次「允许」，" +
                    "没有任何应用能绕过。请到「设置 > 应用 > 权限 > 附近的设备」里打开，" +
                    "然后重新点「启动连接」。",
            actions =
                listOf(
                    DarkMessageDialog.Action("知道了") {},
                    DarkMessageDialog.Action("去设置", DarkMessageDialog.Emphasis.PRIMARY) {
                        runCatching {
                            startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.fromParts("package", packageName, null),
                                ),
                            )
                        }.onFailure { log("权限: 无法打开应用详情页，请手动到设置里授予") }
                    },
                ),
        )
    }

    /** 「取消连接」确认弹窗（防误触）：中止当前连接尝试并断开蓝牙/WiFi 链路。 */
    private fun promptCancelConnecting() {
        if (LinkRouter.current == LinkProtocol.AA) {
            DarkMessageDialog.show(
                activity = this,
                title = "取消连接？",
                message = "将停止当前的 Android Auto 会话。",
                actions =
                    listOf(
                        DarkMessageDialog.Action("继续连接") {},
                        DarkMessageDialog.Action("取消连接", DarkMessageDialog.Emphasis.DANGER) {
                            ConnectionRouter.stop(this, LinkProtocol.AA)
                        },
                    ),
            )
            return
        }
        DarkMessageDialog.show(
            activity = this,
            title = "取消连接？",
            message = "将停止当前连接尝试：蓝牙与 WiFi 链路都会断开，需重新点「启动连接」。",
            actions =
                listOf(
                    DarkMessageDialog.Action("继续连接") {},
                    DarkMessageDialog.Action("取消连接", DarkMessageDialog.Emphasis.DANGER) {
                        // 关闭仍在等待的「加入热点」确认弹窗（其 onChoice(null) 会与
                        // connectCancelled 一起让 autoJoin 流程立即中止）
                        wifiJoinDialog?.cancel()
                        wifiJoinDialog = null
                        // 用户主动取消：同样抑制「靠近车机」的自动拉起，避免取消后立刻又被唤起
                        CarApproachPrefs.setSuppressed(this, true)
                        ConnectionRouter.cancel(this)
                    },
                ),
        )
    }

    /**
     * 启动后自动连接（默认开启，开关在「连接准备」卡里）。
     *
     * 满足全部前置条件才发起，任一不满足就**原地返回、保留请求**，由对应时机再调一次：
     * - 免责声明未接受 → 等 [showDisclaimer] 的 onAccept 回调续上；
     * - 已在连接/已连接 → 不重复发起。
     *
     * 走的是和手动点「启动连接」完全相同的链路（权限 → 蓝牙开关 → WLAN → 会话），
     * [SessionController.startConnection] 本身幂等，不会双开。
     */
    private fun maybeAutoConnect() {
        if (!autoConnectRequested || isFinishing || isDestroyed) return
        if (!AutoConnectPrefs.enabled(this)) {
            autoConnectRequested = false
            log("AUTOCONNECT: 已关闭——等待手动点「启动连接」")
            return
        }
        if (!DisclaimerPrefs.hasAcceptedCurrent(this)) return
        if (heroState != HeroState.IDLE) return

        autoConnectRequested = false
        if (LinkRouter.current == LinkProtocol.AA) {
            // AA 不走 CarPlay 的「启动连接」：不查蓝牙 Mac、不拉 iAP2/AirPlay。
            // DHU 验证台的 TCP 标志已经自己起 server 时也不要重复 connectDefault。
            if (AapLinkManager.tcpServerPort() != null) {
                log("AUTOCONNECT: AA TCP 验证台已在监听，跳过 connectDefault")
                return
            }
            if (!AapLinkManager.isConnected() && !AapLinkManager.isConnecting()) {
                log("AUTOCONNECT: 当前协议 AA，发起 Android Auto 连接")
                startAaConnection()
            }
            return
        }
        if (SessionController.isSessionRunning() || SessionController.sessionStarting) return
        log("AUTOCONNECT: 打开 App 即自动发起连接（可在「连接准备」里关闭）")
        proceedToConnect { ensureBluetoothReady { startConnectionNow() } }
    }

    private var aaConnectionRequested = false

    /** AA 连接入口：后台线程做 RFCOMM/WiFi/TLS，成功失败都只走 AA 自己的状态。 */
    private fun startAaConnection(quietOnFailure: Boolean = false) {
        if (aaConnectionRequested) return
        aaConnectionRequested = true
        Thread {
            val failureHint =
                try {
                    if (ConnectionRouter.start(this, requestUsbPermission = true)) {
                        null
                    } else {
                        "已选 Android Auto，但未发现可达车机；请确认车机支持 AA 并已配对/接入 USB；有线连接可尝试拔插 USB"
                    }
                } catch (_: UsbAccessoryPermissionException) {
                    "USB 未授权或等待超时，请解锁手机后再次点「启动连接」并允许；若仍无弹窗，请拔插 USB"
                } catch (e: Exception) {
                    log("AA 连接失败：${e.message}")
                    "Android Auto 连接失败，请重试；有线连接可尝试拔插 USB"
                }
            runOnUiThread {
                aaConnectionRequested = false
                if (!isFinishing && !isDestroyed && failureHint != null && !quietOnFailure) {
                    snack(failureHint)
                }
            }
        }.apply {
            isDaemon = true
            name = "aa-connect"
        }.start()
    }

    /**
     * 协议切换的唯一入口：首页两段按钮与设置页开关都走这里。
     * 切 AA 时真停 CarPlay 链路；切回 CarPlay 时停 AA 并恢复蓝牙兼容监听。
     */
    private fun switchLinkProtocol(
        target: LinkProtocol,
        quietOnFailure: Boolean = false,
    ) {
        val changed = LinkRouter.select(target)
        if (target == LinkProtocol.AA) {
            ConnectionRouter.stop(this, LinkProtocol.CARPLAY)
            // DHU 验证台已在监听时不要再 connectDefault，避免抢占同一个 TCP server。
            if (AapLinkManager.tcpServerPort() == null &&
                !AapLinkManager.isConnected() &&
                !AapLinkManager.isConnecting()
            ) {
                startAaConnection(quietOnFailure)
            }
            snack(if (changed) "已切到 Android Auto 协议——等待车机连入" else "当前已是 Android Auto 协议")
        } else {
            ConnectionRouter.stop(this, LinkProtocol.AA)
            if (BtCompatPrefs.enabled(this)) {
                SessionController.applyBtCompat(true, fromUser = true)
            }
            snack(if (changed) "已回到 CarPlay / AirPlay 协议——下次连接生效" else "当前已是 CarPlay / AirPlay 协议")
        }
        updateProtocolTabs()
        log("PROTOCOL: 连接协议切到 ${target.prefKey} changed=$changed")
    }

    /** 首页两段按钮的选中态：颜色 + 背景一起切，不只靠颜色区分。 */
    private fun updateProtocolTabs() {
        val aa = LinkRouter.current == LinkProtocol.AA
        if (protocolTabAaSelected == aa) return
        protocolTabAaSelected = aa
        aaSettings?.refresh()
        protocolTabCarplay.setBackgroundResource(if (aa) R.drawable.bg_icon_tile else R.drawable.bg_cta_fill)
        protocolTabCarplay.setTextColor(getColor(if (aa) R.color.m3_on_var else R.color.m3_on_primary))
        protocolTabAa.setBackgroundResource(if (aa) R.drawable.bg_cta_fill else R.drawable.bg_icon_tile)
        protocolTabAa.setTextColor(getColor(if (aa) R.color.m3_on_primary else R.color.m3_on_var))
    }

    /**
     * 电池优化豁免：只在「还没豁免 + 本次会话没提示过」时弹一次。
     *
     * 「靠近车机自动启动」依赖系统把蓝牙 ACL 广播投递给**不在前台**的进程；
     * 一旦被列入电池优化（MagicOS 的「应用启动管理」是同一类限制），系统会冻结进程
     * 或直接丢弃广播，表现就是「有时候能自动连、有时候毫无反应」。
     */
    private fun ensureBatteryExempt(force: Boolean = false) {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        if (!force && !CarApproachPrefs.batteryPromptDue(this)) return
        CarApproachPrefs.markBatteryPrompt(this)
        DarkMessageDialog.show(
            this,
            "允许后台运行",
            "「靠近车机自动启动」要在 App 没打开时收到车机的蓝牙信号。\n\n" +
                "系统若对本应用限制后台（电池优化 / 应用启动管理），这条信号可能被丢掉，" +
                "表现为有时能自动连、有时没反应。请在接下来的系统页面里选择「不限制 / 允许」。",
            listOf(
                DarkMessageDialog.Action("稍后", DarkMessageDialog.Emphasis.TEXT) {
                    log("APPROACH: 未豁免电池优化——后台自动启动可能被系统限流")
                },
                DarkMessageDialog.Action("去设置", DarkMessageDialog.Emphasis.PRIMARY) {
                    requestBatteryExemption()
                },
            ),
        )
    }

    /**
     * 「显示在其他应用上层」（2026-10-30）。
     *
     * 这条权限在这个项目里有第二重身份：Android 10+ 的后台启动界面限制，**豁免条件之一
     * 就是持有它**。没有它，车机靠近时 `startActivity` 会被系统静默拦下——日志写着
     * 「已拉起」，屏幕上什么都没有，接收端也因此连不上（实测拒绝时刻与触发时刻完全吻合）。
     *
     * 所以它和电池优化是同一件事的两半：一个保「收得到广播」，一个保「起得来界面」。
     */
    private fun ensureOverlayPermission(force: Boolean = false) {
        if (Settings.canDrawOverlays(this)) return
        if (!force && !CarApproachPrefs.overlayPromptDue(this)) return
        CarApproachPrefs.markOverlayPrompt(this)
        DarkMessageDialog.show(
            this,
            "允许后台打开界面",
            "车机靠近时，手机往往黑屏在口袋里——系统默认不许应用在这时把自己弹到前台。\n\n" +
                "把「显示在其他应用上层」给本应用，系统才会放行这次启动；否则它会静默拦下：" +
                "日志里写着已拉起，屏幕上却什么也没有，接收端也连不上。",
            listOf(
                DarkMessageDialog.Action("稍后", DarkMessageDialog.Emphasis.TEXT) {
                    log("APPROACH: 未授予「显示在其他应用上层」——后台拉起界面可能被系统拦下")
                },
                DarkMessageDialog.Action("去授权", DarkMessageDialog.Emphasis.PRIMARY) {
                    val opened =
                        runCatching {
                            startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName"),
                                ),
                            )
                        }.isSuccess
                    log(
                        if (opened) {
                            "APPROACH: 已打开「显示在其他应用上层」设置——请允许本应用"
                        } else {
                            "APPROACH: 无法打开悬浮窗设置，请到 特殊访问权限 → 显示在其他应用上层 里允许"
                        },
                    )
                },
            ),
        )
    }

    /** 拉起系统的「忽略电池优化」授权页；部分 ROM 不认包名直连，退回列表页。 */
    private fun requestBatteryExemption() {
        val direct =
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName"),
            )
        val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        val opened =
            runCatching { startActivity(direct) }.isSuccess ||
                runCatching { startActivity(fallback) }.isSuccess
        log(
            if (opened) {
                "APPROACH: 已打开电池优化设置——请把本应用设为「不限制」"
            } else {
                "APPROACH: 无法打开电池优化设置，请手动在系统设置里允许本应用后台运行"
            },
        )
    }

    /**
     * 启动连接的前置检查：**权限（一次申请完）** → 位置服务（仅 Android 12/12L）
     * → 蓝牙开关。任一不满足都引导（蓝牙关闭可一键跳系统设置），通过后回调继续。
     *
     * 权限这里只调用一次 [connectionPermissionLauncher]：以前是「先申请蓝牙权限、
     * 授权后再申请 WLAN 权限」两段接力，于是用户会连着看到两个内容几乎一样的系统框
     * （都带应用名），看起来就像「一直提示要与 CarPToCarL 配合的设备」。
     */
    private fun ensureBluetoothReady(
        allowDiscoverable: Boolean = false,
        onReady: () -> Unit,
    ) {
        // 体检先落日志：它是**唯一**在「被权限拦住、根本没走到连接流程」时也会执行的位置，
        // 那一轮日志里必须留下全景（2026-11-11 别克：位置服务关着却没有任何记录）。
        // 只读，不影响下面的引导逻辑。
        ConnectionPreflight.log(this) { line -> log(line) }
        // 定位权限 / 位置服务只影响「读真实 SSID → 提前复用车机热点」的快路径，
        // 不阻塞连接；但要明确留一行，否则 15~20s 慢连在日志里看不出原因。
        if (!ConnectionPreflight.canReadWifiSsid(this)) {
            log(
                "WIFI: 位置信息权限或位置服务未就绪——读不到真实 SSID，无法按 SSID 提前复用" +
                    "车机热点，将走降级入网（约 15~20s）；可在体检页「一键获取」补齐",
            )
        }
        val missing = requiredConnectionPermissions()
        if (missing.isNotEmpty() && connectionPermissionDenied.get()) {
            log(
                "权限: 仍缺 " +
                    missing.joinToString { it.substringAfterLast('.') } +
                    "——本次不再弹系统授权框（重复弹没有用，只能去设置里给）",
            )
            promptConnectionPermissionDenied(missing)
            return
        }
        val preferences = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val requestPhonePermission =
            !isGranted(Manifest.permission.ANSWER_PHONE_CALLS) &&
                !preferences.getBoolean(KEY_STEERING_PHONE_PERMISSION_REQUESTED, false)
        val permissions = if (requestPhonePermission) missing + Manifest.permission.ANSWER_PHONE_CALLS else missing
        if (permissions.isNotEmpty()) {
            if (requestPhonePermission) {
                // 自动申请一次，之后由用户在设置页主动补授权。
                preferences.edit().putBoolean(KEY_STEERING_PHONE_PERMISSION_REQUESTED, true).apply()
            }
            // 记住这次连接是手动还是自动发起：权限授权后续跑时必须沿用，不能一律当手动，
            // 否则自动拉起可能在用户不在场时请求蓝牙可发现（系统授权框）。
            pendingStartAllowDiscoverable = allowDiscoverable
            pendingStartAfterPermission.set(true)
            connectionPermissionLauncher.launch(permissions.toTypedArray())
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && !locationServiceEnabled()) {
            DarkMessageDialog.show(
                activity = this,
                title = "需要开启位置服务",
                message =
                    "Android 12 加入车机热点（应用专属 WiFi）要求位置服务开启——系统用它判定" +
                        "可连接的 WiFi，不会记录你的位置。\n\n请打开位置服务后重试（打开后" +
                        "热点会静默自动连上，不需要在 WLAN 列表里手动点选）。",
                actions =
                    listOf(
                        DarkMessageDialog.Action("取消") {},
                        DarkMessageDialog.Action("去开启", DarkMessageDialog.Emphasis.PRIMARY) {
                            runCatching {
                                startActivity(
                                    android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS),
                                )
                            }.onFailure { log("WIFI: 无法打开位置服务设置，请手动开启") }
                        },
                    ),
            )
            log("WIFI: 位置服务未开启——Android 12 下应用专属网络不可用，本次连接未发起")
            return
        }
        val on =
            try {
                (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                    .adapter
                    ?.isEnabled == true
            } catch (_: SecurityException) {
                true
            }
        if (!on) {
            DarkMessageDialog.show(
                activity = this,
                title = "蓝牙未开启",
                message = "与车机的无线配对通信依赖蓝牙。请先开启手机蓝牙，并确认已与车机配对。",
                actions =
                    listOf(
                        DarkMessageDialog.Action("取消") {},
                        DarkMessageDialog.Action("去开启蓝牙", DarkMessageDialog.Emphasis.PRIMARY) {
                            runCatching {
                                startActivity(
                                    android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS),
                                )
                            }.onFailure { log("BT: 无法打开蓝牙设置，请手动开启") }
                        },
                    ),
            )
            log("BT: 蓝牙未开启——本次连接未发起")
            return
        }
        onReady()
    }

    /** 位置服务是否开启（仅 Android 12/12L 的应用专属网络需要）。 */
    private fun locationServiceEnabled(): Boolean =
        try {
            androidx.core.location.LocationManagerCompat
                .isLocationEnabled(getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager)
        } catch (_: Exception) {
            true
        }

    /*
     * 这里原本还有 ensureWifiLocationReady()：权限检查（13+ 的 NEARBY_WIFI_DEVICES /
     * 12/12L 的 ACCESS_FINE_LOCATION）+ 位置服务检查，各自配一个 launcher，授权后
     * 再接力回连接流程。
     *
     * 2026-11-08 合并：权限部分收进 requiredConnectionPermissions() +
     * connectionPermissionLauncher（一次请求，系统只弹一个「附近的设备」框），
     * 位置服务检查上移进 ensureBluetoothReady()。原因是旧结构在首次连接时会
     * 依次弹「蓝牙」「附近的 WLAN 设备」「通知」三个系统框，用户体感就是
     * 「一直提示要与 CarPToCarL 配合的设备」。
     */

    /**
     * 「断开连接」确认弹窗（防误触）：断开会立即中断车机画面，
     * 且投屏授权随保活服务停止而失效（下次要车机侧声音需重新授权）。
     */
    private fun promptDisconnect() {
        if (LinkRouter.current == LinkProtocol.AA) {
            DarkMessageDialog.show(
                activity = this,
                title = "断开连接？",
                message = "将停止 Android Auto 会话，车机画面会立即中断。",
                actions =
                    listOf(
                        DarkMessageDialog.Action("取消") {},
                        DarkMessageDialog.Action("断开", DarkMessageDialog.Emphasis.DANGER) {
                            ConnectionRouter.stop(this, LinkProtocol.AA)
                        },
                    ),
            )
            return
        }
        DarkMessageDialog.show(
            activity = this,
            title = "断开连接？",
            message =
                "将停止车机推流并关闭保活服务，车机画面会立即中断。\n\n" +
                    "注意：投屏授权会随服务停止失效，下次如需车机侧声音请重新授权。",
            actions =
                listOf(
                    DarkMessageDialog.Action("取消") {},
                    DarkMessageDialog.Action("断开", DarkMessageDialog.Emphasis.DANGER) {
                        // 手动断开 = 这一轮停车期间不要被「靠近车机」自动再拉起来
                        // （车机发现链路断了会立刻回连，不抑制就会变成「断开 → 自动重连」死循环）。
                        // 车机蓝牙链路真断（人离开/熄火）时由 CarApproachReceiver 自动解除。
                        CarApproachPrefs.setSuppressed(this, true)
                        ConnectionRouter.stop(this, LinkProtocol.CARPLAY)
                    },
                ),
        )
    }

    /**
     * 「启动连接」放行检查。
     *
     * 旧实现这里是 Shizuku 硬门禁（虚拟屏/注入都靠它）。2026-10-24 起 Shizuku 依赖
     * 整体移除，画面唯一来源是本机 CarLife 直通。
     *
     * 2026-10-26 起这里加了**本机蓝牙地址硬门禁**：地址是整个链路的设备身份
     * （0x4300/0x4E0E、AirPlay SETUP、ctrl 广播 id 都用它），没有它连上去接收端
     * 只会回 SETUP 403，用户看到的却是一句「连接失败」，无从下手。所以未填写时
     * 直接拦下并提示，而不是让他白等一轮。
     *
     * 放在这里而不是按钮的点击回调里，是因为所有入口（手动点、启动后自动连接、
     * 蓝牙/位置权限授权后续跑）都汇到这一个函数，改一处即可全覆盖。
     */
    private fun proceedToConnect(onReady: () -> Unit) {
        if (!requireBluetoothMac()) return
        onReady()
    }

    /**
     * 当前可用的本机蓝牙地址：手填优先 → 已解析缓存。都没有返回 null。
     *
     * 只读缓存（[DeviceIdentity.cachedBluetoothMac]），**不**触发 shell 解析——
     * 本方法在 UI 线程上每次 tick 都可能被调用，绝不能再花 4 秒去 `content query`。
     * onCreate 已经用完整解析跑过一轮，正常机型这里能直接拿到真实地址。
     */
    private fun effectiveBluetoothMac(): String? =
        DeviceIdentity.normalize(macInput.text.toString())
            ?: DeviceIdentity.overrideBluetoothMac(this)
            ?: DeviceIdentity.cachedBluetoothMac()?.takeIf { it != DeviceIdentity.PLACEHOLDER_MAC }

    /**
     * 本机蓝牙地址门禁：未填写就拦下「启动连接」并告知用户。
     *
     * @return true = 地址已就绪，可以继续；false = 未填写，已提示并中止本次启动。
     */
    private fun requireBluetoothMac(): Boolean {
        // 输入框里填了合法地址但忘了点「保存」：这里顺手落盘，
        // 免得出现「我明明填了，还提示我没填」这种最让人恼火的交互
        val typed = DeviceIdentity.normalize(macInput.text.toString())
        if (typed != null && DeviceIdentity.overrideBluetoothMac(this) != typed) {
            DeviceIdentity.setOverride(this, typed)
            log("MAC: 已自动保存输入框中的本机蓝牙地址 $typed")
        }
        val mac = effectiveBluetoothMac()
        refreshMacGate()
        if (mac != null) return true

        snack(TIP_MAC_MISSING, 3_600L)
        log("MAC: 本机蓝牙地址未填写——已拦截本次「启动连接」")
        // 焦点落到输入框并滚到可视区，用户下一步该做什么一眼可见
        macInput.requestFocus()
        macInput.post {
            macInput.requestRectangleOnScreen(
                android.graphics.Rect(0, 0, macInput.width, macInput.height),
                true,
            )
        }
        return false
    }

    /**
     * 刷新门禁相关的界面：输入框下方提示行 + （IDLE 时）英雄卡副标题与按钮置灰。
     *
     * 「置灰但仍可点」是刻意的：完全 `isEnabled=false` 的话，用户点下去没有任何
     * 反馈，只会以为 App 卡了；保持可点、点击即给出「未填写」提示才是有效引导。
     */
    private fun refreshMacGate() {
        if (!::macInput.isInitialized || !::ctaButton.isInitialized) return
        val mac = effectiveBluetoothMac()
        if (::tvMacHint.isInitialized) {
            tvMacHint.visibility = View.VISIBLE
            if (mac == null) {
                tvMacHint.setTextColor(getColor(R.color.m3_error))
                tvMacHint.text = "未填写 —— 不填写本机蓝牙地址将无法启动连接"
            } else {
                tvMacHint.setTextColor(getColor(R.color.m3_mono_dim))
                tvMacHint.text = if (DeviceIdentity.hasOverride(this)) "已保存（手填）：$mac" else "自动解析：$mac"
            }
        }
        if (heroState == HeroState.IDLE) {
            ctaButton.alpha = if (mac == null) CTA_BLOCKED_ALPHA else 1f
            heroSubline.text = if (mac == null) HINT_MAC_MISSING else HINT_IDLE_READY
        }
    }

    /**
     * 刷新「连接前体检」那一行的摘要。
     *
     * 与日志、与 [SessionController.startConnection] 的启动前体检共用同一份
     * [ConnectionPreflight.Report]：这里显示的 [ConnectionPreflight.Report.headline]
     * 就是日志里 `PREFLIGHT: 连接前体检——…` 那一行的后半句，不存在「界面说一套、
     * 日志说另一套」。
     */
    private fun refreshPreflight(report: ConnectionPreflight.Report? = null) {
        if (!::preflightSummary.isInitialized) return
        val subject =
            report
                ?: runCatching { ConnectionPreflight.inspect(this) }.getOrNull()
                ?: return
        val issue = subject.topIssue()
        preflightSummary.text =
            if (issue == null) {
                subject.headline()
            } else {
                subject.headline() + "——先看「" + issue.requirement.title + "」"
            }
        preflightSummary.setTextColor(
            getColor(
                if (subject.blockingMissing.isEmpty()) R.color.m3_mono_dim else R.color.m3_error,
            ),
        )
    }

    /**
     * 一键补齐体检里没通过的权限（2026-11-14 用户要求）。
     *
     * 起因：体检一直报「通知使用权未授权」，界面上却从来没有弹过框，用户以为是我们
     * 没申请。**这项根本没有运行时权限弹窗**——授权存在
     * `Settings.Secure.enabled_notification_listeners` 里，只能由用户在
     * 「设置 → 通知使用权」亲手打开；旧实现靠 Shizuku 跑 `cmd notification
     * allow_listener`，Shizuku 移除后那条命令只会静默失败，于是「检查一直红、
     * 也没人告诉你该点哪里」。
     *
     * 现在的做法是**按计划一步步真的走到系统界面**（[PermissionRepair] 给顺序与 Intent）：
     * 能弹系统框的直接弹（附近设备 / 通知 / 开蓝牙 / 忽略电池优化），只能跳设置页的
     * 打开对应页面，回到 App 后自动进下一项。全程只响应用户这一次点击，不做后台申请、
     * 不弹自家「重试/去设置」框。
     */
    private fun startPermissionRepair() {
        if (repairRunning) return
        val plan = PermissionRepair.plan(this)
        if (plan.isEmpty()) {
            DarkMessageDialog.show(
                activity = this,
                title = "没有要补的权限",
                message = "体检里每一项都已通过，不需要再授权。",
                actions = listOf(DarkMessageDialog.Action("知道了", DarkMessageDialog.Emphasis.PRIMARY) {}),
            )
            return
        }
        log("PERM: 一键获取缺失权限——待补 ${plan.joinToString(" → ") { it.title }}")
        repairQueue.clear()
        repairQueue.addAll(plan)
        repairGiveUp.clear()
        repairRunning = true
        advancePermissionRepair()
    }

    /**
     * 推进「一键获取」：每次只做一项，做完（或用户返回）再走下一项。
     *
     * 每一步之前都**现查一次体检**——用户可能在上一个页面里顺手把别的也开了，
     * 已经通过的直接跳过，不再白跳一次界面。
     */
    private fun advancePermissionRepair() {
        if (!repairRunning) return
        val stillMissing = runCatching { PermissionRepair.plan(this) }.getOrDefault(emptyList()).toSet()
        while (true) {
            val step = repairQueue.removeFirstOrNull() ?: break
            if (step !in stillMissing || step in repairGiveUp) continue
            if (step == PermissionRepair.Step.PERMISSIONS) {
                val missing = PermissionRepair.missingPermissions(this)
                if (missing.isEmpty()) {
                    // 12/12L 没有 POST_NOTIFICATIONS 这个运行时权限：通知关着只能去页面开
                    val notificationsOff =
                        !androidx.core.app.NotificationManagerCompat
                            .from(this)
                            .areNotificationsEnabled()
                    if (notificationsOff && openRepairPage(PermissionRepair.Step.NOTIFICATION_PAGE)) return
                    continue
                }
                log("PERM: 申请运行时权限 ${missing.joinToString { it.substringAfterLast('.') }}")
                repairPermissionLauncher.launch(missing.toTypedArray())
                return
            }
            if (openRepairPage(step)) return
            repairGiveUp += step
        }
        finishPermissionRepair()
    }

    /** 打开一项的设置页/系统框；一个候选都拉不起来时返回 false（由调用方记账跳过）。 */
    private fun openRepairPage(step: PermissionRepair.Step): Boolean {
        // 候选逐个试：国产 ROM 常把某个 Settings Action 改成空实现（荣耀 MagicOS 的
        // 「通知使用权」入口就和 AOSP 不同），拉不起来就换下一个，最后退到应用详情页。
        for (intent in PermissionRepair.candidates(this, step)) {
            try {
                log("PERM: 打开「${step.title}」——${step.hint}")
                repairPageLauncher.launch(intent)
                return true
            } catch (_: Exception) {
                // ActivityNotFound / SecurityException：换下一个候选
            }
        }
        log("PERM: ⚠ 系统里找不到「${step.title}」对应的设置页——请到系统设置里手动开启")
        return false
    }

    /** 收尾：重新体检、刷新摘要行、把结果原样告诉用户（不美化、不藏仍在缺的项）。 */
    private fun finishPermissionRepair() {
        repairRunning = false
        repairQueue.clear()
        val report = runCatching { ConnectionPreflight.inspect(this) }.getOrNull()
        report?.let { refreshPreflight(it) }
        val missing = report?.checks?.filterNot { it.ready }.orEmpty()
        log("PERM: 补齐结束——${report?.headline() ?: "体检失败"}")
        val body =
            buildString {
                append(report?.headline().orEmpty())
                if (missing.isNotEmpty()) {
                    append("\n")
                    missing.forEach { append("\n· ${it.requirement.title}：${it.detail.orEmpty()}") }
                    append("\n\n「本机蓝牙地址」「目标车机已配对」这类设置项不在权限里，回主界面处理。")
                }
            }
        DarkMessageDialog.show(
            activity = this,
            title = if (missing.isEmpty()) "权限已补齐" else "还有 ${missing.size} 项没通过",
            message = body,
            actions = listOf(DarkMessageDialog.Action("知道了", DarkMessageDialog.Emphasis.PRIMARY) {}),
        )
    }

    /**
     * 「启动连接」主体（权限已在 [ensureBluetoothReady] 里一次申请完；会话启动交给 [SessionController]，幂等不双开）。
     *
     * @param allowDiscoverable 只有**用户手动点启动连接**才为 true；自动拉起必须为 false，
     *   否则上车会自动弹出蓝牙可发现系统授权框（系统弹窗不能由应用代点）。
     */
    private fun startConnectionNow(allowDiscoverable: Boolean = false) {
        runOnUiThread {
            // 协议门闸：即使从权限回调等旧路径进来，也不再启动 CarPlay 链路。
            if (LinkRouter.current == LinkProtocol.AA) {
                startAaConnection()
                return@runOnUiThread
            }
            // 通知权限（API 33+）：前台服务通知可见；拒绝也不影响保活。
            // **每个进程只问一次**——以前每点一次「启动连接」就问一遍，用户会以为
            // App 在反复索要权限（这个框同样带应用名）。拒绝后不再纠缠。
            if (Build.VERSION.SDK_INT >= 33 &&
                notificationPermissionAsked.compareAndSet(false, true) &&
                !isGranted("android.permission.POST_NOTIFICATIONS")
            ) {
                permissionLauncher.launch("android.permission.POST_NOTIFICATIONS")
            }
            // 可发现只在手动启动 + 用户显式开启开关时才请求；自动拉起绝不弹系统框。
            ensureDiscoverableForCarPlay(allowDiscoverable)
            // 新连接轮次开闸：与 hypercar 的 attempt gate 对齐，每轮最多自动拉起一次画面源
            // （系统车联管理页仍受「近 2 分钟成功投屏」限制，首次使用绝不弹）。
            CarLinkCoordinator.beginRound()
            CarLinkCoordinator.maybeAutoLaunch(
                applicationContext,
                log = { line -> runOnUiThread { log(line) } },
                sourceLive = { CarLifeHijack.hasLiveSource() },
            )
            ConnectionRouter.start(this)
        }
    }

    /** 上一次请求「可发现」的时刻（[SystemClock.elapsedRealtime]）——避免每次握手都弹框。 */
    private var lastDiscoverableRequestAt = 0L

    /** 权限授权后续跑时，是否允许请求蓝牙可发现（必须沿用原始触发来源，不能一律当手动）。 */
    private var pendingStartAllowDiscoverable = false

    /**
     * 让手机在当前连接轮次内可被发现。
     *
     * 2026-11-26 的 MBUX issue：车机「电话 → Apple CarPlay」列表为空，等多久都没有；
     * `dumpsys bluetooth_manager` 显示 `ScanMode: SCAN_MODE_CONNECTABLE`——Android 默认
     * 只对**已配对**设备可见，不回应 inquiry；而部分车机（MBUX NTG7）的 CarPlay 列表
     * 不是「已配对列表」，是本轮扫描结果。手动让手机可发现后，同一列表立刻出现设备。
     *
     * 2026-11-30 收敛：已配对车机按配对关系回连即可，**默认不再请求可发现**。
     * 只有「用户手动启动连接」且设置页打开 [DiscoverableOption] 时才走系统授权框；
     * 自动拉起路径传 allow=false，绝不在上车时弹框。
     *
     * 约束：
     *  - 已经处于可发现状态就不弹框（系统不提供「永久可发现」，荣耀实测上限 120 秒）；
     *  - 同一进程内 2 分钟内只请求一次，避免反复点「启动连接」时连环弹窗；
     *  - 走系统 `ACTION_REQUEST_DISCOVERABLE`（由设置页执行），不需要应用自己持有
     *    BLUETOOTH_ADVERTISE；`scanMode` 读取失败（权限/机型差异）时直接跳过。
     */
    private fun ensureDiscoverableForCarPlay(allowDiscoverable: Boolean) {
        if (!allowDiscoverable) return
        if (!DiscoverableOption.enabled(this)) {
            log("BT: 已配对车机直连，跳过蓝牙可发现请求（需要时在连接准备里开启）")
            return
        }
        val adapter =
            runCatching {
                (getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter
            }.getOrNull() ?: return
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) return
        val alreadyDiscoverable =
            runCatching { adapter.scanMode }
                .getOrNull() == android.bluetooth.BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE
        if (alreadyDiscoverable) {
            log("BT: 手机已处于可发现状态——车机列表可以直接扫到")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (lastDiscoverableRequestAt != 0L && now - lastDiscoverableRequestAt < DISCOVERABLE_REQUEST_INTERVAL_MS) {
            return
        }
        lastDiscoverableRequestAt = now
        runCatching {
            startActivity(
                Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(
                        android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,
                        DISCOVERABLE_DURATION_SECONDS,
                    ),
            )
        }.onSuccess {
            log(
                "BT: 已请求蓝牙可发现（申请 ${DISCOVERABLE_DURATION_SECONDS}s，系统可能截断）——" +
                    "奔驰 MBUX 等车机的 CarPlay 列表只列本轮扫到的设备",
            )
        }.onFailure {
            log("BT: 请求可发现失败 - ${it.message ?: it.javaClass.simpleName}")
        }
    }

    /** 通知权限是否已经问过（只问一次，拒绝也不再打扰）。 */
    private val notificationPermissionAsked =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // 告诉「靠近车机」那边：界面确实起来了（它据此判断后台启动有没有被系统拦下）
        AppUiPresence.markBroughtUp()
        // 起来就把「系统没让 App 到前台」那条提示撤掉——它已经没有意义了
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(CarApproachReceiver.BLOCKED_NOTIFICATION_ID)
        }
        // 旋转/重建：沿用原倒计时截止时刻（onResume 据此续弹）
        disclaimerDeadlineAt = savedInstanceState?.getLong(KEY_DISCLAIMER_DEADLINE, 0L) ?: 0L

        deviceSubtitle = findViewById(R.id.deviceSubtitle)
        carLifeStatus = findViewById(R.id.carLifeStatus)
        // 状态行兼作「重启守候」入口：不拉起任何应用，只是重新开始盯 7240 端口
        carLifeStatus.setOnClickListener {
            if (!SourceRouter.isActive) {
                log("CARLIFE: 手动重启守候（等待你打开 CarLife+ 的无线连接）")
                CarLifeHijack.prewarm(applicationContext) { line -> runOnUiThread { log(line) } }
            }
        }
        // 车联画面源卡片：识别 + 拉起 + 劫持开关（2026-12-22 从设置页合并到首页）
        bindCarLinkCard()
        signalWaves = findViewById(R.id.signalWaves)
        hubPlate = findViewById(R.id.hubPlate)
        hubCar = findViewById(R.id.hubCar)
        heroAudioHint = findViewById(R.id.heroAudioHint)
        // 连接后点车机图标 = 重启音频；图标外观与动画完全沿用原来的状态机。
        hubPlate.isClickable = true
        hubPlate.isFocusable = true
        hubPlate.setOnClickListener {
            if (heroState != HeroState.CONNECTED || !SessionController.isStreaming()) {
                snack("当前没有在推流的会话，无法重启音频")
                return@setOnClickListener
            }
            heroAudioHint.visibility = View.GONE
            SessionController.requestAudioRestart("英雄卡车机图标")
            snack("正在重启音频…（结果见日志 AUDIO: 行）")
        }
        hubCaption = findViewById(R.id.hubCaption)
        heroStateText = findViewById(R.id.heroStateText)
        heroSubline = findViewById(R.id.heroSubline)
        heroStats = findViewById(R.id.heroStats)
        displayResolutionNote = findViewById(R.id.displayResolutionNote)
        heroProgress = findViewById(R.id.heroProgress)
        ctaButton = findViewById(R.id.ctaButton)
        ctaIcon = findViewById(R.id.ctaIcon)
        ctaLabel = findViewById(R.id.ctaLabel)
        audioTag = findViewById(R.id.audioTag)
        protocolTabCarplay = findViewById(R.id.protocolTabCarplay)
        protocolTabAa = findViewById(R.id.protocolTabAa)
        readyCount = findViewById(R.id.readyCount)
        ssidInput = findViewById(R.id.ssidInput)
        macInput = findViewById(R.id.macInput)
        mockSinkInput = findViewById(R.id.mockSinkInput)
        preflightSummary = findViewById(R.id.preflightSummary)
        tvMacHint = findViewById(R.id.tvMacHint)
        btDesc = findViewById(R.id.btDesc)
        btBadge = findViewById(R.id.btBadge)
        btnPickTarget = findViewById(R.id.btnPickTarget)
        logBody = findViewById(R.id.logBody)
        logChevron = findViewById(R.id.logChevron)
        switchLog = findViewById(R.id.switchLog)
        logText = findViewById(R.id.logText)
        snackbar = findViewById(R.id.snackbar)
        connectionStageCard = ConnectionStageCard(findViewById(R.id.connectionStageCard))

        // 底部「首页 / 设置」切换：设置页与首页共用同一 Activity，只切可见性。
        findViewById<View>(R.id.tabHome).setOnClickListener { closeSettings() }
        findViewById<View>(R.id.tabSettings).setOnClickListener { openSettings() }
        applyTabState()

        deviceSubtitle.text = deviceName()
        logText.movementMethod = ScrollingMovementMethod()
        // 控制台在长页面 ScrollView 内：按下时申请父级不拦截竖向手势，否则无法手动滚动
        logText.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.parent.requestDisallowInterceptTouchEvent(true)
                android.view.MotionEvent.ACTION_MOVE,
                android.view.MotionEvent.ACTION_UP,
                -> updateLogBottomButton()
            }
            false
        }
        findViewById<ImageView>(R.id.btnLogBottom).setOnClickListener {
            // 跳到底部：滚动后自动跟底也随之恢复
            scrollConsoleToBottom()
        }

        // 进程重启兜底：旧版本「常亮」改过屏幕超时，且崩溃时没来得及还原——
        // 这里给历史残留兜一次（新版已无常亮功能，只在备份键仍存在时触发一次）
        run {
            val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
            if (prefs.contains("screen_off_timeout_backup")) {
                val backup = prefs.getInt("screen_off_timeout_backup", 60_000)
                prefs.edit().remove("screen_off_timeout_backup").apply()
                Bg.run("screen-timeout-restore") {
                    SysShell.exec(
                        "settings put system screen_off_timeout $backup",
                    )
                }
            }
        }

        // 会话中枢（进程级）：登记 applicationContext + 创建会话对象；
        // 挂屏注册：日志续显 + SSID 回填
        SessionController.ensure(this)
        SessionController.logListener = logListener
        // 连接流程的重要提示（WiFi 未开启/热点加入限制等）以 Snackbar 长显
        SessionController.uiHintSink = uiHintSinkRef
        // 兜底提示弹窗（现在只剩「WiFi 未开启」一种：加入热点的确认框已在 2026-11-08
        // 全部取消，改为静默自动连）。取消连接时 cancel() 联动关闭（触发 onChoice(null)
        // → 流程检查取消标志中止）
        SessionController.dialogSink = { spec, onChoice ->
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    onChoice(null)
                    return@runOnUiThread
                }
                var answered = false
                // 取消（返回键/点外部/被 cancelConnecting 联动关闭）= null，流程据此中止；
                // 「打开 WLAN」除了回调 false，还要把用户送到系统 WLAN 页手动连。
                val dialog =
                    DarkMessageDialog.show(
                        activity = this,
                        title = spec.title,
                        message = spec.message,
                        actions =
                            listOf(
                                DarkMessageDialog.Action(spec.negative) {
                                    answered = true
                                    runCatching {
                                        startActivity(
                                            android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS),
                                        )
                                    }
                                    onChoice(false)
                                },
                                DarkMessageDialog.Action(
                                    spec.positive,
                                    DarkMessageDialog.Emphasis.PRIMARY,
                                ) {
                                    answered = true
                                    onChoice(true)
                                },
                            ),
                        onCancel = { if (!answered) onChoice(null) },
                    )
                wifiJoinDialog = dialog
            }
        }
        SessionController.ssidSink = ssidSink
        renderConsole(SessionController.logText())

        setUpUiControls()
        // 以横屏启动时不会触发 onConfigurationChanged，这里按当前方向定一次排布。
        // 首次调用时 contentArea 未测量（width=0，只能退回屏宽估算），
        // 布局完成后再精确重算一次，避免英雄卡宽度与右栏让位差几个像素。
        val startLandscape =
            resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        applyContentLayout(startLandscape)
        findViewById<android.widget.FrameLayout>(R.id.contentArea).post {
            if (!isFinishing && !isDestroyed) applyContentLayout(startLandscape)
        }

        // 免责声明：未接受当前版本时强制弹（不可取消、需倒计时 + 滑到底）。
        // savedState 非空（旋转/重建）时复用原截止时刻，不重新计时。
        val needsDisclaimer =
            savedInstanceState == null &&
                needsDisclaimerAtLaunch(
                    DisclaimerPrefs.acceptedVersion(this),
                    DisclaimerPrefs.CURRENT_VERSION,
                )
        if (needsDisclaimer) {
            showDisclaimer(requireAcceptance = true)
        }

        // 启动后自动连接：只在**冷启动**发起（旋转/重建不重复）。
        // 真正发起由 maybeAutoConnect 判定——前置条件不齐时它会等下一次时机。
        // 「靠近车机」拉起的这一轮即使 Activity 正在后台重建，也要重新武装一次。
        //
        // 留 700ms 再判定：等界面完全建好、免责声明之类先落位，再发起连接，
        // 避免连接流程的热点/网络弹窗与界面初始化抢焦点。
        val launchedByApproach = intent?.getBooleanExtra(EXTRA_CAR_APPROACH, false) == true
        // 用户**自己**点开了 App = 明确想用：立刻解除「刚断开过」的抑制。
        // 否则在车上（蓝牙一直连着，不会再收到 ACL_DISCONNECTED）关掉 App 之后，
        // 抑制会一直挂着，之后的抖动/车机重启都唤不醒它（2026-10-30 用户要求：
        // 还在车上时必须能重新拉起）。自动拉起那一轮不清，避免自己解除自己的防抖。
        if (!launchedByApproach && CarApproachPrefs.suppressed(this)) {
            CarApproachPrefs.setSuppressed(this, false)
            log("APPROACH: 用户主动打开 App——已解除「刚断开过」的抑制，本次仍可自动触发")
        }
        if (savedInstanceState == null || launchedByApproach) {
            autoConnectRequested = true
            if (launchedByApproach) {
                log(
                    "APPROACH: 检测到目标车机蓝牙靠近，App 已被自动拉起——" +
                        "由前台发起连接",
                )
                // 消费掉标记：旋转/重建时不再当作一次新的靠近
                intent?.removeExtra(EXTRA_CAR_APPROACH)
            }
            mainHandler.postDelayed({ maybeAutoConnect() }, 700L)
        }
    }

    /** 底部「免责声明」入口：只读重看（不限制时长、不要求滑到底）。 */
    private fun showDisclaimer(requireAcceptance: Boolean) {
        if (activeDisclaimer?.isShowing == true) return
        if (requireAcceptance && disclaimerDeadlineAt == 0L) {
            disclaimerDeadlineAt = SystemClock.elapsedRealtime() + DisclaimerDialog.COUNTDOWN_MS
        }
        activeDisclaimer =
            DisclaimerDialog
                .show(
                    activity = this,
                    requireAcceptance = requireAcceptance,
                    deadlineAt = disclaimerDeadlineAt,
                    onDecline = {
                        // 放弃使用：结束本任务并退出（不用 System.exit，保留正常生命周期收尾）。
                        // 若已有会话在跑，先正常断开，避免留下无人管理的推流与虚拟屏。
                        autoConnectRequested = false
                        runCatching { ConnectionRouter.stop(this, LinkProtocol.CARPLAY) }
                        finishAndRemoveTask()
                    },
                    // 接受后再续上冷启动自动连接（未接受前不能发起任何连接）
                    onAccept = { mainHandler.postDelayed({ maybeAutoConnect() }, 400L) },
                    onDismiss = { activeDisclaimer = null },
                )
    }

    /** onCreate 的 UI 初始化尾部：开关/按钮/折叠卡（会话逻辑不变，仅挂新界面）。 */
    private fun setUpUiControls() {
        val preferences = getSharedPreferences("settings", Context.MODE_PRIVATE)
        // 清理旧版本遗留的模式偏好（模式已固定为「隐形屏」启动器）
        if (preferences.contains("mode")) {
            preferences.edit().remove("mode").apply()
        }

        // ---- 英雄卡主操作 ----
        ctaButton.setOnClickListener {
            when (heroState) {
                HeroState.CONNECTED -> promptDisconnect()
                // 前置检查：蓝牙权限/开关 → 音频选择（Shizuku 已移除，不再有硬门禁）
                HeroState.IDLE ->
                    if (LinkRouter.current == LinkProtocol.AA) {
                        startAaConnection()
                    } else {
                        proceedToConnect {
                            ensureBluetoothReady(allowDiscoverable = true) {
                                startConnectionNow(allowDiscoverable = true)
                            }
                        }
                    }
                // 连接中可取消：卡在错误网络/等待回连时用户主动脱身（弹窗防误触）
                HeroState.CONNECTING -> promptCancelConnecting()
                null -> {}
            }
        }

        // 首页协议切换：只换 LinkRouter 转发目标，并真正停掉旧协议链路。
        protocolTabCarplay.setOnClickListener { switchLinkProtocol(LinkProtocol.CARPLAY) }
        protocolTabAa.setOnClickListener { switchLinkProtocol(LinkProtocol.AA) }
        updateProtocolTabs()

        // ---- 连接准备 ----
        // 启动后自动连接：默认开启。打开 App 即发起连接，不必每次点英雄卡；
        // 需要在连之前改「下次连接起效」的项（CarLife 劫持开关）时关掉它。
        //
        // 只有一个开关，就在「连接准备」卡里。顶部标题栏那个快捷开关已按用户要求移除
        // （2026-11-14：加了之后嫌顶部多一块，还是回卡片里）。
        val autoConnectNote = findViewById<TextView>(R.id.autoConnectNote)
        val switchAutoConnect = findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switchAutoConnect)
        switchAutoConnect.isChecked = AutoConnectPrefs.enabled(this)
        autoConnectNote.text =
            if (switchAutoConnect.isChecked) {
                "打开 App 即自动发起连接（默认开启）"
            } else {
                "关闭后需手动点「启动连接」"
            }
        switchAutoConnect.setOnCheckedChangeListener { _, checked ->
            AutoConnectPrefs.setEnabled(this, checked)
            autoConnectNote.text =
                if (checked) "打开 App 即自动发起连接（默认开启）" else "关闭后需手动点「启动连接」"
            log("AUTOCONNECT: 启动后自动连接已${if (checked) "开启" else "关闭"}")
        }

        // ---- 开发者入口：连点顶部标题 10 次，显示/隐藏「测试台接收端」 ----
        setupDevUnlock()

        // 靠近车机自动启动：后台静默检测（只听系统蓝牙 ACL 事件，不扫描不轮询）。
        // 前提是「目标车机」已指定——否则一律不动作，避免误连测试台/其它已配对设备。
        val switchCarApproach =
            findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switchCarApproach)
        val carApproachNote = findViewById<TextView>(R.id.carApproachNote)

        fun renderCarApproachNote() {
            val target = TargetDevicePrefs.get(this)
            carApproachNote.text =
                when {
                    !switchCarApproach.isChecked -> "关闭后只在打开 App 时自动连接"
                    target == null -> "未指定目标车机——先在下方「蓝牙配对」里选定车机"
                    else -> "「${target.name}」靠近时自动打开 App 并连接（静默检测，不扫描）"
                }
        }
        switchCarApproach.isChecked = CarApproachPrefs.enabled(this)
        renderCarApproachNote()

        // 开关默认就是开的，用户可能从没碰过它——进界面时按 7 天节流提醒一次。
        // 延后 3 秒且要求「免责声明已接受」，避免和首次启动的免责声明弹窗叠在一起。
        if (switchCarApproach.isChecked && TargetDevicePrefs.get(this) != null) {
            mainHandler.postDelayed(
                {
                    if (!isFinishing && !isDestroyed && DisclaimerPrefs.hasAcceptedCurrent(this)) {
                        ensureBatteryExempt()
                        // 两半缺一不可：电池优化保「收得到广播」，悬浮窗保「起得来界面」
                        ensureOverlayPermission()
                    }
                },
                3_000L,
            )
        }
        switchCarApproach.setOnCheckedChangeListener { _, checked ->
            CarApproachPrefs.setEnabled(this, checked)
            // 关掉开关 = 系统连 ACL_CONNECTED 广播都不再投递；同时停掉伴生设备的系统观察。
            // 断开接收器刻意不随开关禁用——30 秒收摊要靠它。
            CarApproachWake.syncComponentEnabled(this)
            CarCompanionWake.sync(this)
            renderCarApproachNote()
            renderCompanionNote()
            log(
                "APPROACH: 靠近车机自动启动已${if (checked) "开启" else "关闭"}" +
                    (if (checked && TargetDevicePrefs.get(this) == null) "（尚未指定目标车机，暂不会触发）" else ""),
            )
            // 手机端能不能「先于别人动手」取决于系统愿不愿意把广播投递过来：
            // 电池优化一开，后台进程被冻结/限流，ACL 广播就送不到，功能表现为时好时坏。
            // 用户刚拨开开关 = 明确要用这个功能，此时不受 7 天节流限制。
            if (checked) {
                ensureBatteryExempt(force = true)
                ensureOverlayPermission(force = true)
            }
        }

        // 系统伴生设备（Android 12+，2026-11-30）：显式申请关联，系统确认后开始观察。
        // 与 ACL 广播是两条独立通道，但回调统一回 CarApproachWake，不会重复拉起。
        renderCompanionNote()
        findViewById<TextView>(R.id.btnCompanion).setOnClickListener {
            val target = TargetDevicePrefs.get(this)
            if (!CarCompanionWake.supported(this)) {
                snack("此设备不支持系统伴生设备唤醒（需要 Android 12+）")
                return@setOnClickListener
            }
            if (target == null) {
                snack("请先在下方「蓝牙配对」里指定目标车机")
                return@setOnClickListener
            }
            if (CarCompanionWake.isAssociated(this)) {
                CarCompanionWake.remove(this)
                renderCompanionNote()
                snack("已取消系统伴生关联，仍可使用蓝牙广播唤醒")
                log("COMPANION: 用户取消了目标车机的系统关联")
                return@setOnClickListener
            }
            val started =
                CarCompanionWake.associate(
                    this,
                    pending = { sender -> launchCompanionConsent(sender) },
                    result = { message ->
                        mainHandler.post {
                            renderCompanionNote()
                            snack(message)
                            log("COMPANION: $message")
                        }
                    },
                )
            if (!started) renderCompanionNote()
        }

        // 蓝牙可发现（默认关，2026-11-30）：系统弹窗不能由应用代点，唯一「不弹」的办法
        // 就是不请求。已配对车机回连不需要它；只在车机扫描列表看不到本机时才打开。
        val switchDiscoverable = findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switchDiscoverable)
        val discoverableNote = findViewById<TextView>(R.id.discoverableNote)

        fun renderDiscoverableNote() {
            discoverableNote.text = DiscoverableOption.note(this)
        }
        switchDiscoverable.isChecked = DiscoverableOption.enabled(this)
        renderDiscoverableNote()
        switchDiscoverable.setOnCheckedChangeListener { _, checked ->
            DiscoverableOption.setEnabled(this, checked)
            renderDiscoverableNote()
            log(
                "BT: 手动启动连接时" +
                    if (checked) "请求蓝牙可发现（会弹一次系统授权；自动拉起不弹）" else "不再请求蓝牙可发现",
            )
        }

        // CarPlay 设置：兼容「只认苹果设备」的车机（默认开）：宝马 iD6 在蓝牙设备列表里
        // 直接给本机打「设备不支持 Apple CarPlay」，那句判定发生在 iAP2 之前——改报文没用，
        // 它看的是发现层（EIR 里的 iPhone CarPlay UUID / SDP 服务），而 Android 应用层
        // 写不了 EIR。这里能做的是多注册两条占位 SDP 记录，并让监听常开
        // （先配对、后开 App 的那一瞥也能看到服务）。见 BtCompatPrefs。
        val switchBtCompat =
            findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switchBtCompat)
        val btCompatNote = findViewById<TextView>(R.id.btCompatNote)

        fun renderBtCompatNote(checked: Boolean) {
            btCompatNote.text =
                if (checked) {
                    "已开启：多声明两条 CarPlay 服务 + 蓝牙监听常开（对照日志 BT-PROBE 看车机有没有连占位记录）"
                } else {
                    "已关闭。默认开启：多声明两条 CarPlay 服务并保持蓝牙监听，帮助车机识别 Apple CarPlay。"
                }
        }
        switchBtCompat.isChecked = BtCompatPrefs.enabled(this)
        renderBtCompatNote(switchBtCompat.isChecked)
        switchBtCompat.setOnCheckedChangeListener { _, checked ->
            BtCompatPrefs.setEnabled(this, checked)
            renderBtCompatNote(checked)
            SessionController.applyBtCompat(checked, fromUser = true)
            log(
                "BT-PROBE: 兼容模式已${if (checked) "开启" else "关闭"}" +
                    if (checked) {
                        "——额外注册 CarPlay 占位 SDP 记录并保持监听常开"
                    } else {
                        "——占位记录已撤下（不影响已建立的控制链路）"
                    },
            )
            val missingForSwitch = if (checked) requiredConnectionPermissions() else emptyList()
            if (missingForSwitch.isNotEmpty()) {
                // 这里只申请权限，**不能**走 ensureBluetoothReady：它授权成功后会直接
                // 发起整轮连接（pendingStartAfterPermission），而用户只是想开个开关。
                // 分组申请（一次一个系统框），且不置 pending → 不会自动开始连接。
                // 授权后由兼容模式看门狗在 30 秒内把占位记录挂上。
                connectionPermissionLauncher.launch(missingForSwitch.toTypedArray())
            }
        }

        // 本机蓝牙地址：Honor/MagicOS 等机型把 MAC 全面脱敏（连 adb shell 都读不到），
        // 而 WinPlay 系接收端按它做设备过滤——手填是唯一可行来源，存进 settings 偏好，
        // DeviceIdentity 会优先采用（影响 0x4300/0x4E0E、AirPlay SETUP 与 ctrl 广播 id）。
        macInput.setText(DeviceIdentity.overrideBluetoothMac(this) ?: "")
        findViewById<TextView>(R.id.btnSaveMac).setOnClickListener {
            val result = DeviceIdentity.setOverride(this, macInput.text.toString())
            val resolved = DeviceIdentity.bluetoothMac(this, forceRetry = true)
            when {
                result == null -> {
                    snack("地址格式不对——需 12 位十六进制，如 AA:BB:CC:DD:EE:FF")
                    log("MAC: 保存失败——输入无法解析为蓝牙地址（${macInput.text}）")
                }
                resolved == DeviceIdentity.PLACEHOLDER_MAC -> {
                    macInput.setText("")
                    snack("已清除手填地址——将使用自动解析结果")
                    log("MAC: 已清除手填地址，当前自动解析=${DeviceIdentity.PLACEHOLDER_MAC}（接收端会拒绝）")
                }
                else -> {
                    macInput.setText(resolved)
                    snack("已保存 $resolved")
                    log("MAC: 本机蓝牙地址已设为 $resolved（0x4300/SETUP/ctrl 广播都用它）")
                }
            }
            // 保存/清除都直接影响「启动连接」门禁，立刻同步提示行与按钮状态
            refreshMacGate()
        }

        // 测试台直连（2026-11-11）：把 PC 上跑的 tools/mock/mock_carplay_sink.py 当成
        // 「车机」，只走 AirPlay（pair-verify → SETUP → 推流），用来验证**我方发送端**
        // 是否健全。这条路径不碰蓝牙，所以不受「本机蓝牙地址未填」那道门禁限制。
        mockSinkInput.setText(
            getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getString("mock_sink_host", "")
                .orEmpty(),
        )
        findViewById<TextView>(R.id.btnConnectMock).setOnClickListener {
            val raw =
                mockSinkInput.text
                    .toString()
                    .trim()
                    .replace('：', ':')
            val host = raw.substringBeforeLast(':', raw)
            val port = if (raw.contains(':')) raw.substringAfterLast(':').toIntOrNull() else 7000
            if (host.isBlank() || port == null || port !in 1..65_535) {
                snack("格式要写成 IP:端口，例如 192.168.1.11:7000")
                log("测试台: 地址无效「$raw」——需要 IP:端口")
                return@setOnClickListener
            }
            getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit()
                .putString("mock_sink_host", raw)
                .apply()
            snack("测试台直连 $host:$port")
            SessionController.connectTestSink(this, host, port)
        }

        // 连接前体检（UI 侧）：与日志、与启动连接前的体检**共用同一份 Report**——
        // 摘要行放 headline()，弹窗放 describe() 去掉前缀后的逐行版本，两边逐行能对上。
        // 这条入口的意义：以前「位置服务开没开 / 地址是不是占位 / 目标车机还在不在」
        // 全靠事后翻日志猜，现在点一下就能看见。
        findViewById<TextView>(R.id.btnPreflight).setOnClickListener {
            val report = ConnectionPreflight.inspect(this)
            report.describe().forEach { line -> log(line) }
            val blocking =
                if (report.blockingMissing.isEmpty()) {
                    ""
                } else {
                    "\n\n⚠ 阻塞项缺失：现在点「启动连接」必然失败，请先补齐（" +
                        report.blockingMissing.joinToString("、") { it.requirement.title } + "）"
                }
            // 「一键获取」只列出**真能自动引导**的项（[PermissionRepair]）：运行时权限弹框、
            // 开蓝牙/开 WLAN、位置服务、通知使用权、显示在其他应用上层、忽略电池优化。
            // 本机蓝牙地址、目标车机这些设置项不算权限，不放进按钮里冒充。
            val repairPlan = PermissionRepair.plan(this)
            val actions =
                buildList {
                    if (repairPlan.isNotEmpty()) {
                        add(
                            DarkMessageDialog.Action(
                                "一键获取（${repairPlan.size} 项）",
                                DarkMessageDialog.Emphasis.PRIMARY,
                            ) { startPermissionRepair() },
                        )
                    }
                    add(
                        DarkMessageDialog.Action(
                            "知道了",
                            if (repairPlan.isEmpty()) {
                                DarkMessageDialog.Emphasis.PRIMARY
                            } else {
                                DarkMessageDialog.Emphasis.TEXT
                            },
                        ) {},
                    )
                }
            DarkMessageDialog.show(
                activity = this,
                title = "连接前体检 · ${report.headline()}",
                message = report.dialogText() + blocking,
                actions = actions,
            )
            refreshPreflight(report)
        }

        // 「画质增强」（写 CarLife 官方调试配置）入口已按用户要求从首页移除：
        // 实测这条 MediaFormat 通道对码率/帧率无效，而 /sdcard/BaiduCarlife/vehicle
        // 一存在就会让 CarLife 进入调试模式，白担开销。CarLifeDevConfig 保留备用
        // （需要时可在代码里直接调用 provision()），界面不再暴露。

        findViewById<TextView>(R.id.btnWifi).setOnClickListener {
            val ssid = ssidInput.text.toString().trim()
            // 自动加入不可用时的手动兜底：密码先进剪贴板，系统 WLAN 页粘贴即可
            val psk = SessionController.lastWifiPsk
            if (psk != null) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("carplay-wifi", psk))
                snack("热点密码已复制（${psk.length} 位）——粘贴到密码框即可")
                log(
                    "WiFi: 热点密码已复制到剪贴板，选择 \"$ssid\" 粘贴密码；" +
                        "若提示\"无法访问互联网\"请选择保持连接",
                )
            } else {
                snack("暂无热点密码——蓝牙连上后自动获取")
                // ssid 为空时这句会变成「手动选择 ""」，纯误导（车机还没下发热点信息，
                // 根本没有可选的网络名）。分开写。
                log(
                    if (ssid.isEmpty()) {
                        "WiFi: 尚未拿到热点密码（车机还没下发 0x4301）——等车机给出热点信息后再试"
                    } else {
                        "WiFi: 尚未拿到热点密码（需蓝牙会话 0x5703）——打开 WLAN 设置手动选择 \"$ssid\""
                    },
                )
            }
            try {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))
            } catch (_: Exception) {
                log("WiFi: 无法打开WLAN设置，请手动前往 设置 > WLAN")
            }
        }

        // 目标车机选择：配对了多台车机时指定唯一目标（只向它发请求/只接受它连入）
        btnPickTarget.setOnClickListener { showTargetPicker() }

        // ---- 折叠卡：日志 ----
        bindExpandable(R.id.logHeader, logBody, logChevron)

        // ---- 日志开关（默认开；关闭后不采集、不渲染；选择持久化） ----
        var logEnabled = preferences.getBoolean("logEnabled", true)
        SessionController.logEnabled = logEnabled
        switchLog.isChecked = logEnabled
        switchLog.setOnCheckedChangeListener { _, checked ->
            logEnabled = checked
            SessionController.logEnabled = checked
            preferences.edit().putBoolean("logEnabled", checked).apply()
            renderConsole(SessionController.logText())
        }
        findViewById<ImageView>(R.id.btnClearLog).setOnClickListener {
            // 清除缓冲后必须显式重渲染：日志回调是增量追加语义，clearLog 的通知
            // 无法清 UI（见 SessionController.clearLog 注释，「点了没反应」根因）
            SessionController.clearLog()
            renderConsole(SessionController.logText())
        }
        findViewById<ImageView>(R.id.btnCopyLog).setOnClickListener {
            val text = SessionController.logText()
            if (text.isEmpty()) {
                snack("日志为空")
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("CarPToCarL 日志", text))
            snack("已复制 ${text.length} 字符日志")
        }
        findViewById<ImageView>(R.id.btnExportLog).setOnClickListener { exportLogFile() }
        // 长按导全部历史：默认只导本次启动，历史日志量大时按需手动取
        findViewById<ImageView>(R.id.btnExportLog).setOnLongClickListener {
            exportLogFile(LogExporter.Scope.ALL)
            true
        }

        // 这里原本「启动即申请 BLUETOOTH_CONNECT」：结果是**每打开一次 App 就弹一次
        // 系统「附近的设备」框**（框里带应用名），用户会以为程序在反复索要权限。
        // 权限改到真正要用的时候（点「启动连接」/ 打开自动连接）一次性申请，
        // 见 ensureBluetoothReady()。

        // 通知使用权（媒体会话枚举，音乐卡数据源）：Shizuku 移除后没有静默授予通道，
        // 需要用户自己在系统设置里打开；这里不再阻塞启动。

        // ---- 显示设置（原「显示」面板迁移至首页，2026-10-24） ----
        bindDisplayCard()
        aaSettings = AaSettingsUi(this).also { it.refresh() }

        TouchRouter.logSink = { line -> log(line) }
        KnobRouter.logSink = { line -> log(line) }

        // 启动即开始守候 CarLife 端口 —— 车机画面的唯一来源（隐形屏已按用户要求移除）。
        // 2026-12-22：拉起车联入口是**画面源**（让手机引擎 listen 7240），与车机连接方式无关，
        // 默认开。守候启动后按闸门判断要不要自动拉起：CarWith/Car+ 首次也拉；
        // 荣耀/三星/vivo 系统页只在近 2 分钟成功投屏过的重连才拉。
        // 2026-12-25：自动拉起独立成开关（默认开、可关），与画面源接管开关解耦——
        // 关掉自动拉起后不会自动拉车联，但首页按钮仍可手动拉起。
        mainHandler.postDelayed(
            {
                if (CarLifeHijack.isEnabled(this)) {
                    CarLifeHijack.prewarm(applicationContext) { line ->
                        runOnUiThread { log(line) }
                    }
                } else {
                    log("CARLIFE: 车联画面源接管已在首页卡片关闭——本轮不会有车机画面")
                }
                // 守候已跑起来，再尝试拉起画面源（已劫持成功则跳过，避免重启引擎断链）
                CarLinkCoordinator.maybeAutoLaunch(
                    applicationContext,
                    log = { line -> runOnUiThread { log(line) } },
                    sourceLive = { CarLifeHijack.hasLiveSource() },
                )
            },
            800L,
        )

        // 版本号走运行时读取：BuildConfig.VERSION_NAME 会被 Kotlin 折叠成字面量，
        // 改版本号后增量编译不重编本类时，日志会印上一版的号（1.2.13 踩过一次）。
        log("CarPToCarL ${AppVersion.nameWithTag(this)}（画面=本地劫持 CarLife · 音频=PCM 直通）就绪")
        log("真车：与车机蓝牙配对 + 手机加入车机热点 -> 点「启动连接」（自动主动连入车机）")
        log("测试台：两台手机蓝牙配对 -> 备用机跑 xcertplay 无线模式 -> 点「启动连接」等待回连")
        // OPPO：先请求 Shizuku 授权，随后在后台线程解析（解析链可能含 Shizuku/root 等待，不能阻塞主线程）。
        requestShizukuPermissionIfNeeded()
        // 接收端（WinPlay 等）按真实蓝牙地址过滤设备：解析不到就等于注定 SETUP 403，
        // 必须在启动时就明确告知，而不是让用户对着「接收端拒绝了会话」无从上手。
        Thread(
            {
                val identityMac = DeviceIdentity.bluetoothMac(this@MainActivity)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (identityMac == DeviceIdentity.PLACEHOLDER_MAC) {
                        log(
                            "MAC: 未取到本机真实蓝牙地址（厂商脱敏/Shizuku 已移除）——" +
                                "请在上方「本机蓝牙地址」填入后保存；否则 WinPlay 类接收端会回 SETUP 403",
                        )
                        DeviceIdentity.lastAutoFailure?.let { log("MAC: 自动获取失败原因 —— $it") }
                    } else {
                        val from = if (DeviceIdentity.hasOverride(this@MainActivity)) "手填" else "自动解析"
                        log("MAC: 本机蓝牙地址=$identityMac（$from）")
                    }
                    // 启动即按上面的解析结果刷新门禁（副标题/按钮置灰/输入框提示行）
                    refreshMacGate()
                }
            },
            "mac-resolve",
        ).start()
    }

    /** OPPO：主动请求 Shizuku 授权（未运行/未安装时静默跳过，后续走 root 或手填）。 */
    private fun requestShizukuPermissionIfNeeded() {
        try {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return
            Shizuku.requestPermission(REQ_SHIZUKU)
        } catch (_: Throwable) {
            // Shizuku 未安装 / 版本过旧 / binder 已断：不打扰用户
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_SHIZUKU) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        log("MAC: Shizuku 授权${if (granted) "已允许——重新尝试免 root 读取" else "被拒绝（仍可走 root 或手填）"}")
        if (!granted) return
        Thread(
            {
                DeviceIdentity.bluetoothMac(this@MainActivity, forceRetry = true)
                runOnUiThread { refreshMacGate() }
            },
            "mac-shizuku",
        ).start()
    }

    private fun bindExpandable(
        headerId: Int,
        body: View,
        chevron: ImageView,
    ) {
        findViewById<View>(headerId).setOnClickListener {
            val opening = body.visibility != View.VISIBLE
            body.visibility = if (opening) View.VISIBLE else View.GONE
            chevron
                .animate()
                .rotation(if (opening) 180f else 0f)
                .setDuration(250L)
                .start()
        }
    }

    // ==================== 设置页切换 ====================

    private fun openSettings() {
        if (settingsOpen) return
        aaSettings?.refresh()
        settingsOpen = true
        findViewById<View>(R.id.settingsPage).visibility = View.VISIBLE
        findViewById<View>(R.id.topBar).visibility = View.GONE
        applyTabState()
        log("UI: 进入设置页（显示 / 连接实验）")
    }

    private fun closeSettings() {
        if (!settingsOpen) return
        settingsOpen = false
        findViewById<View>(R.id.settingsPage).visibility = View.GONE
        findViewById<View>(R.id.topBar).visibility = View.VISIBLE
        applyTabState()
    }

    /** 底部两个 tab 的选中态：主色文字 + 指示条，另一半用弱色。 */
    private fun applyTabState() {
        // In landscape the hero is reparented above the settings overlay.
        findViewById<View>(R.id.mainScroll).visibility = if (settingsOpen) View.GONE else View.VISIBLE
        findViewById<View>(R.id.heroCard).visibility = if (settingsOpen) View.GONE else View.VISIBLE
        val active = ContextCompat.getColor(this, R.color.m3_primary)
        val inactive = ContextCompat.getColor(this, R.color.m3_on_var)
        findViewById<TextView>(R.id.tabHomeLabel).setTextColor(if (settingsOpen) inactive else active)
        findViewById<TextView>(R.id.tabSettingsLabel).setTextColor(if (settingsOpen) active else inactive)
        findViewById<View>(R.id.tabHomeIndicator).setBackgroundColor(if (settingsOpen) inactive else active)
        findViewById<View>(R.id.tabSettingsIndicator).setBackgroundColor(if (settingsOpen) active else inactive)
    }

    override fun onBackPressed() {
        if (settingsOpen) closeSettings() else super.onBackPressed()
    }

    // ==================== 英雄卡状态机 ====================

    /**
     * 刷新「CarLife 劫持」状态行。
     *
     * 车机画面只有一个来源：手机原生 CarLife+ 的 H.264 直通。所以这行文案就是
     * 排障的第一现场——用户不用展开日志就能看出卡在「没拉起 / 没进无线连接 /
     * 已劫持没连车机 / 正在推流」哪一步。
     */
    private fun updateCarLifeStatus() {
        // 画面源已接管：占住本轮拉起机会（有画面就不拉）；断流则清标记，下轮可再拉。
        val flowingNow = SessionController.videoSender?.isVideoFlowing == true
        if (flowingNow && !lastVideoFlowing) {
            CarLinkCoordinator.noteProjection()
        } else if (!flowingNow && lastVideoFlowing) {
            CarLinkCoordinator.onDisconnected()
        }
        lastVideoFlowing = flowingNow
        val text =
            when {
                !CarLifeHijack.isEnabled(this) -> "CarLife 劫持已在设置里关闭 —— 不会有车机画面"
                // 判定一律以「真实视频流」为准（用户明确要求）：帧真正写进车机通道才算在投，
                // 不认 CarLife 进程/握手状态——否则会出现「显示已劫持、车机却在等视频」的误判。
                LinkRouter.current == LinkProtocol.AA && LinkRouter.video.isRunning ->
                    "车机画面来自 CarLife+（Android Auto 投屏中）"
                SessionController.videoSender?.isVideoFlowing == true -> "车机画面来自 CarLife+（视频流正常）"
                SourceRouter.isAttached -> "已接管 CarLife+，但暂无视频流送达车机"
                CarLifeHijack.sourceActive -> "已劫持 CarLife+ 画面 —— 点「启动连接」推到车机"
                SourceRouter.isActive -> "已连上 CarLife+，等待它开始推流"
                else -> "等待你手动打开 CarLife+ 并点「无线连接」—— 点此重启守候"
            }
        if (carLifeStatus.text != text) carLifeStatus.text = text
    }

    private fun tickHero() {
        // 首页状态必须跟当前协议走：AA 会话由 AapLinkManager 管，
        // 再拿 CarPlay 的 sessionStarting 判「正在连接」就会出现「AA 已连、首页还在转」。
        val s =
            if (LinkRouter.current == LinkProtocol.AA) {
                when {
                    AapLinkManager.isConnected() -> HeroState.CONNECTED
                    AapLinkManager.isConnecting() -> HeroState.CONNECTING
                    else -> HeroState.IDLE
                }
            } else {
                when {
                    SessionController.videoSender?.isRunning == true -> HeroState.CONNECTED
                    SessionController.isSessionRunning() || SessionController.sessionStarting ->
                        HeroState.CONNECTING
                    else -> HeroState.IDLE
                }
            }
        if (s != heroState) {
            if (s == HeroState.CONNECTED) connectedAt = SystemClock.elapsedRealtime()
            heroState = s
            applyHeroState(s)
        }
        // 连接中：副标题跟随阶段提示（英雄卡内即可见，不必划到底部看日志）
        if (s == HeroState.CONNECTING) {
            heroSubline.text =
                if (LinkRouter.current == LinkProtocol.AA) {
                    "Android Auto 握手 / 服务发现中…"
                } else {
                    SessionController.phaseHint ?: DEFAULT_CONNECTING_HINT
                }
        }
        updateConnectedSubline()
        updateHeroStats()
        connectionStageCard.render(
            if (LinkRouter.current == LinkProtocol.AA) {
                AapLinkManager.connectionStageSnapshot()
            } else {
                SessionController.connectionStageSnapshot()
            },
        )
        updateProtocolTabs()
        updateDisplayResolutionNote()
        updateAudioTag()
        updateReadyRow()
        updateDeviceSubtitle()
        // 这行曾定义了却从未被调用：会话正常推流时标题位仍停在 XML 里的
        // 「CarLife+ 未启动」，与「已连接 · 视频推流中」自相矛盾（用户实测
        // 「荣耀车联提示连接成功、软件显示没连上」的观感来源之一）。
        updateCarLifeStatus()
    }

    /**
     * 当前真正在用的码流尺寸。
     *
     * 直通模式下由 CarLife 引擎决定，而且**会变**：会话建立时引擎往往还停在默认
     * 1280×720，收到车机分辨率（98311）之后才重建编码器。所以这里每次现取，
     * 不能只记建链那一刻的快照——否则界面会一直显示临时值。
     *
     * 取值顺序是硬性的：**先 SPS 真值**。98311 申请值与 65544 回包值都只是「谈定的
     * 档位」，引擎会按白名单降档（申请 1412×654 实编 1280×720，2026-10-29 日志实证）。
     * 拿协商值当码流尺寸，界面就会写着「码流同尺寸」而车机上根本不是那个尺寸。
     */
    private fun effectiveStreamSize(): Pair<Int, Int>? {
        if (SourceRouter.isAttached || SourceRouter.isActive) {
            CarLifeHijack.actualStreamSize?.let { return it }
            val (w, h) = CarLifeHijack.videoSize
            if (w > 0 && h > 0) return w to h
        }
        val w = SessionController.activeStreamWidth
        val h = SessionController.activeStreamHeight
        return if (w > 0 && h > 0) w to h else null
    }

    /**
     * 码流尺寸是否已经由 SPS 确认（false = 手上只有协商档位，还在等第一帧关键帧）。
     *
     * 非直通模式（自己出画面）没有「协商 vs 实编」这回事，恒为 true。
     */
    private fun streamSizeConfirmed(): Boolean =
        if (SourceRouter.isAttached || SourceRouter.isActive) {
            CarLifeHijack.actualStreamSize != null
        } else {
            true
        }

    /**
     * 英雄卡统计行（仅连接时显示）：运行时分辨率 + 实测帧率。
     * 实际帧率 = 1s 轮询对已发帧计数取差值；新会话计数归零时先对齐基线。
     * 目标帧率不再展示（车机报 maxFPS 就跟随、没报按 60，见 [StreamFps]），只报实测值。
     *
     * 分辨率报**像素**，不再是「100%」这种只有自己看得懂的比例：车机原值在前，
     * 码流与它不一致时用 `→` 接实际值（直通模式由 CarLife 引擎定尺寸）。
     */
    private fun updateHeroStats() {
        if (heroState != HeroState.CONNECTED) return
        if (LinkRouter.current == LinkProtocol.AA) {
            // AA 的分辨率有两个来源，界面要分开说：车机声明的档位（服务发现）与
            // CarLife 引擎实际编码的尺寸（SPS 确认）。两者不一致时用 `→` 接起来，
            // 和 CarPlay 分支同一口径。
            val size = CarLifeHijack.actualStreamSize
            val car = AapLinkManager.carVideoInfo()
            val carText = car?.let { "${it.width}×${it.height}" }
            val streamText = size?.let { "${it.first}×${it.second}" }
            val snapshot = AapLinkManager.connectionStageSnapshot()
            val now = android.os.SystemClock.elapsedRealtime()
            val elapsed = now - aaStatsAtMs
            val valid =
                aaStatsAtMs > 0 &&
                    elapsed > 0 &&
                    snapshot.sourceFrames >= aaSourceFrames &&
                    snapshot.videoDataWritten >= aaWrittenFrames
            val sourceFps = if (valid) (snapshot.sourceFrames - aaSourceFrames) * 1000 / elapsed else 0
            val sentFps = if (valid) (snapshot.videoDataWritten - aaWrittenFrames) * 1000 / elapsed else 0
            aaStatsAtMs = now
            aaSourceFrames = snapshot.sourceFrames
            aaWrittenFrames = snapshot.videoDataWritten
            heroStats.text =
                when {
                    carText != null && streamText != null && carText != streamText ->
                        "Android Auto · 车机 $carText → 码流 $streamText"
                    carText != null -> "Android Auto · 车机 $carText · 画面推送中"
                    streamText != null -> "Android Auto · $streamText · 画面推送中"
                    else -> "Android Auto · 画面推送中"
                } + " · CarLife $sourceFps fps · 写出 $sentFps fps · 源帧 ${snapshot.sourceFrames}"
            return
        }
        aaStatsAtMs = 0L
        val sent = SessionController.videoSender?.framesSentTotal ?: 0
        if (sent < lastSentFrames) lastSentFrames = sent
        val fps = sent - lastSentFrames
        lastSentFrames = sent
        val carW = SessionController.activeCarWidth
        val carH = SessionController.activeCarHeight
        val stream = effectiveStreamSize()
        val resolution =
            when {
                carW <= 0 -> "—"
                !SessionController.activeCarResolutionFromCar -> {
                    // 车机没回 /info：这个值其实是手机横屏兜底，必须标明
                    "$carW×$carH（手机兜底）"
                }
                stream == null || (stream.first == carW && stream.second == carH) -> "$carW×$carH"
                else -> "$carW×$carH → ${stream.first}×${stream.second}"
            }
        heroStats.text = "分辨率 $resolution · $fps fps"
    }

    /**
     * 「显示」卡片里的分辨率行。
     *
     * 连接中显示本会话快照（车机 AirPlay `/info` 通告的原值 + 实际码流尺寸）；
     * 没连接时回落到上一次会话的落盘快照——车机分辨率只有 SETUP 之后才知道，
     * 不落盘的话断连状态永远是一片空白，用户没法核对「到底按多大在推」。
     */
    private fun updateDisplayResolutionNote() {
        val target = displayResolutionNote
        if (LinkRouter.current == LinkProtocol.AA && AapLinkManager.isConnected()) {
            // AA 没有 `/info`：车机分辨率来自服务发现的 video_configs 枚举档位，
            // 码流尺寸仍以 SPS 为准（引擎可能白名单降档）。
            val car = AapLinkManager.carVideoInfo()
            val size = CarLifeHijack.actualStreamSize
            val text =
                when {
                    car != null && size != null ->
                        "AA 车机 ${car.width}×${car.height}@${car.fps}" +
                            " · CarLife 码流 ${size.first}×${size.second}"
                    car != null ->
                        "AA 车机 ${car.width}×${car.height}@${car.fps} · 等待 CarLife 关键帧确认码流"
                    size != null -> "Android Auto · CarLife 码流 ${size.first}×${size.second}"
                    else -> "Android Auto · 等待车机视频档位（服务发现后才有）"
                }
            if (target.text != text) target.text = text
            return
        }
        val running = SessionController.videoSender?.isRunning == true
        val text =
            if (running && SessionController.activeCarWidth > 0) {
                val carW = SessionController.activeCarWidth
                val carH = SessionController.activeCarHeight
                val stream = effectiveStreamSize()
                val confirmed = streamSizeConfirmed()
                when {
                    !SessionController.activeCarResolutionFromCar ->
                        "⚑ 车机未通告分辨率 · 按手机横屏 $carW×$carH 兜底"
                    // 还没解析到 SPS：手上的 stream 只是协商档位，不能当成「同尺寸」
                    !confirmed && (stream == null || (stream.first == carW && stream.second == carH)) ->
                        "车机 $carW×$carH · 码流待确认（等首个关键帧）"
                    stream != null && (stream.first != carW || stream.second != carH) ->
                        "车机 $carW×$carH · 码流 ${stream.first}×${stream.second}" +
                            "（引擎按档位编码，非车机画布）"
                    else -> "车机 $carW×$carH · 码流同尺寸"
                }
            } else {
                val last = DisplayPrefs.lastSession(this)
                val streamDiffers =
                    last != null &&
                        last.streamWidth > 0 &&
                        (last.streamWidth != last.carWidth || last.streamHeight != last.carHeight)
                when {
                    last == null -> "连接后自动读取车机分辨率"
                    !last.carFromCar ->
                        "上次：车机未通告 · 按手机横屏 ${last.carWidth}×${last.carHeight} 兜底"
                    streamDiffers ->
                        "上次：车机 ${last.carWidth}×${last.carHeight} · " +
                            "码流 ${last.streamWidth}×${last.streamHeight}（引擎按档位编码）"
                    else -> "上次：车机 ${last.carWidth}×${last.carHeight}"
                }
            }
        if (target.text != text) target.text = text
    }

    private fun applyHeroState(s: HeroState) {
        if (s != HeroState.CONNECTED) aaStatsAtMs = 0L
        signalWaves.setState(
            when (s) {
                HeroState.IDLE -> SignalWavesView.State.IDLE
                HeroState.CONNECTING -> SignalWavesView.State.CONNECTING
                HeroState.CONNECTED -> SignalWavesView.State.CONNECTED
            },
        )
        val (plateColor, carColor) =
            when (s) {
                HeroState.IDLE -> getColor(R.color.m3_surface_high) to getColor(R.color.m3_on_var)
                HeroState.CONNECTING ->
                    getColor(R.color.m3_pri_container) to getColor(R.color.m3_on_pri_container)
                HeroState.CONNECTED -> getColor(R.color.m3_primary) to getColor(R.color.m3_on_primary)
            }
        hubPlate.background.mutate().setTint(plateColor)
        hubCar.setColorFilter(carColor)
        hubCaption.setTextColor(
            if (s == HeroState.IDLE) getColor(R.color.m3_mono_dim) else 0xFF5C8B96.toInt(),
        )

        hubBlink?.cancel()
        hubBlink = null
        hubCar.alpha = 1f
        mainHandler.removeCallbacks(hideHeroAudioHint)
        if (s == HeroState.CONNECTED) {
            // 图标本身不变，只在连接成功的瞬间告诉用户「它是可以点的」。
            heroAudioHint.visibility = View.VISIBLE
            mainHandler.postDelayed(hideHeroAudioHint, 3_000L)
        } else {
            heroAudioHint.visibility = View.GONE
        }
        if (s == HeroState.CONNECTING) {
            hubBlink =
                ObjectAnimator.ofFloat(hubCar, View.ALPHA, 1f, 0.45f).apply {
                    duration = 1_200L
                    repeatCount = ObjectAnimator.INFINITE
                    repeatMode = ObjectAnimator.REVERSE
                    start()
                }
        }

        heroStateText.text =
            when (s) {
                HeroState.IDLE -> "未连接"
                HeroState.CONNECTING -> "正在连接"
                HeroState.CONNECTED ->
                    if (LinkRouter.current == LinkProtocol.AA) "连接成功" else "已连接"
            }
        heroProgress.visibility = if (s == HeroState.CONNECTING) View.VISIBLE else View.GONE
        heroStats.visibility = if (s == HeroState.CONNECTED) View.VISIBLE else View.GONE

        when (s) {
            HeroState.IDLE -> {
                // 门禁：本机蓝牙地址未填写 → 副标题直接说明卡在哪，按钮同时置灰
                val macMissing = effectiveBluetoothMac() == null
                heroSubline.text = if (macMissing) HINT_MAC_MISSING else HINT_IDLE_READY
                styleCta(
                    R.drawable.bg_cta_fill,
                    R.color.m3_on_primary,
                    R.drawable.ic_play,
                    "启动连接",
                    blocked = macMissing,
                )
                audioTag.visibility = View.GONE
            }
            HeroState.CONNECTING -> {
                heroSubline.text =
                    if (LinkRouter.current == LinkProtocol.AA) {
                        "Android Auto 握手 / 服务发现中…"
                    } else {
                        SessionController.phaseHint ?: DEFAULT_CONNECTING_HINT
                    }
                styleCta(R.drawable.bg_cta_fill, R.color.m3_on_primary, R.drawable.ic_close, "取消连接")
                audioTag.visibility = View.GONE
            }
            HeroState.CONNECTED -> {
                styleCta(R.drawable.bg_cta_outline_err, R.color.m3_error, R.drawable.ic_power, "断开连接")
                audioTag.visibility = View.VISIBLE
            }
        }

        ctaIcon.rotation = 0f
    }

    /**
     * 英雄卡主操作按钮统一样式（三个状态仅风格/图标/文案不同）。
     *
     * @param blocked 置灰但不禁用——门禁未通过时仍可点击，点上会立刻说明原因
     *   （禁用态点下去毫无反馈，用户只会以为界面卡死）。
     */
    private fun styleCta(
        bgRes: Int,
        colorRes: Int,
        iconRes: Int,
        label: String,
        blocked: Boolean = false,
    ) {
        ctaButton.setBackgroundResource(bgRes)
        ctaLabel.setTextColor(getColor(colorRes))
        ctaIcon.imageTintList =
            android.content.res.ColorStateList
                .valueOf(getColor(colorRes))
        ctaIcon.setImageResource(iconRes)
        ctaLabel.text = label
        ctaButton.isEnabled = true
        ctaButton.alpha = if (blocked) CTA_BLOCKED_ALPHA else 1f
    }

    private fun updateConnectedSubline() {
        if (heroState != HeroState.CONNECTED) return
        if (LinkRouter.current == LinkProtocol.AA) {
            val elapsed = SystemClock.elapsedRealtime() - connectedAt
            heroSubline.text =
                String.format(
                    Locale.US,
                    "Android Auto 已连接 · %02d:%02d · 画面推送中",
                    elapsed / 60_000,
                    elapsed % 60_000 / 1_000,
                )
            return
        }
        val elapsed = SystemClock.elapsedRealtime() - connectedAt
        val mm = elapsed / 60_000
        val ss = elapsed % 60_000 / 1_000
        val ssid =
            ssidInput.text
                .toString()
                .trim()
                .ifEmpty { "车机热点" }
        heroSubline.text = String.format(Locale.US, "已连接 · %s · %02d:%02d · 视频推流中", ssid, mm, ss)
    }

    /**
     * 首页「车联画面源」卡片：识别结果 + 拉起按钮 + 劫持开关（2026-12-22）。
     *
     * 劫持开关从设置页搬来，与车联拉起合并——拉起是画面源（让手机车联引擎 listen 7240），
     * 与车机连接方式无关。开关控制是否接管码流 + 是否自动拉起；按钮手动拉起当前识别到的
     * 车联方式（不受"仅重连自动"闸门限制）。
     */
    private fun bindCarLinkCard() {
        val ctx = this
        CarLinkCoordinator.load(applicationContext)

        val hijackSwitch = findViewById<SwitchCompat>(R.id.switchCarLifeHijack)
        val autoLaunchSwitch = findViewById<SwitchCompat>(R.id.switchCarLinkAutoLaunch)
        val autoLaunchNote = findViewById<TextView>(R.id.carLinkAutoLaunchNote)
        val detectedText = findViewById<TextView>(R.id.carLinkDetected)
        val noteText = findViewById<TextView>(R.id.carLinkLaunchNote)
        val launchButton = findViewById<Button>(R.id.btnCarLinkLaunch)

        hijackSwitch.isChecked = CarLifeHijack.isEnabled(ctx)
        autoLaunchSwitch.isChecked = CarLinkCoordinator.autoLaunchEnabled

        fun refreshDetected() {
            val detection = CarLinkCoordinator.refreshDetection(ctx)
            val available = detection.launchable
            detectedText.text =
                when {
                    available.isNotEmpty() ->
                        "已识别：${detection.manufacturer} ${detection.model} · " +
                            available.joinToString(" / ") { it.label }
                    detection.installedOnly.isNotEmpty() ->
                        "检测到车联但未找到可拉起入口：${detection.installedOnly.joinToString(" / ") { it.label }}（请手动打开车联）"
                    else ->
                        "未识别到车联组件（${detection.manufacturer} ${detection.model}），请手动打开手机车联"
                }
            launchButton.isEnabled = available.isNotEmpty()
            val hijackOn = hijackSwitch.isChecked
            val autoOn = autoLaunchSwitch.isChecked
            autoLaunchNote.text =
                if (autoOn) {
                    "默认开；每轮连接没有画面源时自动拉起车联入口。"
                } else {
                    "已关闭：不再自动拉起车联，仅下方按钮可手动拉起。"
                }
            noteText.text =
                when {
                    !hijackOn && !autoOn ->
                        "画面源接管与自动拉起均已关闭；仍可点下方按钮手动拉起。"
                    !hijackOn ->
                        "画面源接管已关闭：不接管手机 CarLife 码流；自动拉起仍随连接开启。"
                    !autoOn ->
                        "自动拉起已关闭：不再自动拉起车联，点下方按钮仍可手动拉起。"
                    SourceRouter.isActive -> "已生效：当前画面来自手机原生 CarLife（触控经 CarLife 通道回传）。"
                    available.isNotEmpty() ->
                        "默认开：接管手机原生 CarLife 码流直推车机；点下方按钮拉起画面源。"
                    else -> "已开启。请在手机上手动打开车联的无线连接，端口一开即自动接管。"
                }
        }
        refreshDetected()

        hijackSwitch.setOnCheckedChangeListener { _, checked ->
            CarLifeHijack.setEnabled(ctx, checked)
            refreshDetected()
            snack(if (checked) "车联画面源已开启（下次连接起效）" else "车联画面源已关闭")
        }

        autoLaunchSwitch.setOnCheckedChangeListener { _, checked ->
            CarLinkCoordinator.setAutoLaunchEnabled(ctx, checked)
            refreshDetected()
            snack(
                if (checked) {
                    "已开启：连接时自动拉起车联"
                } else {
                    "已关闭：不再自动拉起车联（仍可点按钮手动拉起）"
                },
            )
        }

        launchButton.setOnClickListener {
            val source = CarLinkCoordinator.detection?.recommended
            if (source == null) {
                snack("未识别到可拉起的车联方式，请在手机上手动打开")
                return@setOnClickListener
            }
            CarLinkCoordinator.launchManually(ctx, source) { line -> runOnUiThread { log(line) } }
            snack("已尝试拉起 ${source.label}，请确认手机上是否弹出车联页面")
        }
    }

    private fun bindDisplayCard() {
        val ctx = this

        // 本地 CarLife 劫持开关已移到首页「车联画面源」卡片（见 bindCarLinkCard）。

        // 「使用车机 GPS」（默认开）：只控制要不要把车机 0xFFFB 定位转成 CarLife 0x18010。
        // 关掉即回到「完全用手机定位」，随时可来回切（下一条定位就按新值走）。
        val gpsSwitch = findViewById<SwitchCompat>(R.id.switchCarGps)
        val gpsNote = findViewById<TextView>(R.id.carGpsNote)
        gpsSwitch.isChecked = CarGpsOption.enabled
        if (!CarGpsOption.enabled) {
            gpsNote.text = "已关闭：CarLife 只用手机自己的定位（不再接收车机 GPS）。"
        }
        gpsSwitch.setOnCheckedChangeListener { _, checked ->
            CarGpsOption.save(ctx, checked)
            gpsNote.text =
                if (checked) {
                    "车机有定位时把它的坐标转给 CarLife，车内手机信号差时更准；" +
                        "车机只发无坐标样本时自动不发。"
                } else {
                    "已关闭：CarLife 只用手机自己的定位（不再接收车机 GPS）。"
                }
            snack(if (checked) "已启用：使用车机 GPS" else "已关闭：只用手机定位")
        }

        val navigationNowPlayingSwitch = findViewById<SwitchCompat>(R.id.switchNavigationNowPlaying)
        navigationNowPlayingSwitch.isChecked = DisplayPrefs.navigationNowPlaying(ctx)
        navigationNowPlayingSwitch.setOnCheckedChangeListener { _, checked ->
            DisplayPrefs.setNavigationNowPlaying(ctx, checked)
            CarLifeHijack.navigationNowPlayingEnabled = checked
        }

        // 「导航卡片刷新间隔」：默认 3 秒，可选 1–15 秒或不限。
        // 改完立即生效——SessionController 在每次发帧时读当前值，不必重连。
        val navRefreshRow = findViewById<View>(R.id.rowNavRefreshInterval)
        val navRefreshValue = findViewById<TextView>(R.id.navRefreshValue)
        val navRefreshNote = findViewById<TextView>(R.id.navRefreshNote)

        fun refreshNavCardInterval() {
            navRefreshValue.text = NavCardRefreshOption.label()
            navRefreshNote.text = NavCardRefreshOption.note()
        }

        refreshNavCardInterval()
        navRefreshRow.setOnClickListener {
            val steps = NavCardRefreshOption.STEPS
            val labels = steps.map { NavCardRefreshOption.label(it) }.toTypedArray()
            val checked = steps.indexOf(NavCardRefreshOption.intervalMillis).coerceAtLeast(0)
            AlertDialog
                .Builder(ctx)
                .setTitle("导航卡片刷新间隔")
                .setSingleChoiceItems(labels, checked) { dialog, which ->
                    NavCardRefreshOption.saveInterval(ctx, steps[which])
                    refreshNavCardInterval()
                    snack("导航卡片刷新间隔：${NavCardRefreshOption.label()}（立即生效）")
                    dialog.dismiss()
                }.setNegativeButton("取消", null)
                .show()
        }

        // 「相同箭头图不重复发送」：默认开（沿用同一编号，车机走缓存、不重复收图）。
        // 关掉后每次刷新都换新编号、车机会重新拉图——只在「箭头不跟着变」时临时排查用。
        val navReuseArtSwitch = findViewById<SwitchCompat>(R.id.switchNavReuseArtwork)
        val navReuseArtNote = findViewById<TextView>(R.id.navReuseArtNote)
        navReuseArtSwitch.isChecked = NavCardRefreshOption.reuseArtwork
        navReuseArtNote.text = NavCardRefreshOption.reuseArtworkNote()
        navReuseArtSwitch.setOnCheckedChangeListener { _, checked ->
            NavCardRefreshOption.saveReuseArtwork(ctx, checked)
            navReuseArtNote.text = NavCardRefreshOption.reuseArtworkNote()
            snack(
                if (checked) {
                    "已开启：相同箭头图沿用同一编号，车机不会重复收图"
                } else {
                    "已关闭：每次刷新都换新编号，车机会重新拉图（仅用于排查卡图）"
                },
            )
        }

        // 换转向时换 maneuver 索引（默认关）：内容与身份键同步变化，防止车机只刷文字不重画箭头。
        val navManeuverRotateSwitch = findViewById<SwitchCompat>(R.id.switchNavManeuverRotate)
        val navManeuverRotateNote = findViewById<TextView>(R.id.navManeuverRotateNote)
        navManeuverRotateSwitch.isChecked = NavCardRefreshOption.rotateManeuverIndex
        navManeuverRotateNote.text = NavCardRefreshOption.rotateManeuverNote()
        navManeuverRotateSwitch.setOnCheckedChangeListener { _, checked ->
            NavCardRefreshOption.saveRotateManeuverIndex(ctx, checked)
            navManeuverRotateNote.text = NavCardRefreshOption.rotateManeuverNote()
            snack(
                if (checked) {
                    "已开启：每次换转向换新 maneuver 索引，下一条诱导起生效"
                } else {
                    "已关闭：仪表 maneuver 索引恢复恒为 2"
                },
            )
        }

        // 「使用手机高德地图获取导航数据」：打开即**替换** CarLife 0x10030，
        // 实时生效（SessionController 的拦截是运行时判断，不必重连）。
        val amapNaviSourceSwitch = findViewById<SwitchCompat>(R.id.switchAmapNaviSource)
        amapNaviSourceSwitch.isChecked = DisplayPrefs.amapNaviSource(ctx)
        amapNaviSourceSwitch.setOnCheckedChangeListener { _, checked ->
            DisplayPrefs.setAmapNaviSource(ctx, checked)
            AmapNaviSource.setEnabled(ctx, checked)
            if (checked) {
                snack("已启用：仪表和媒体卡片转向改读手机高德地图，请在高德中开始导航")
            } else {
                snack("已关闭：仪表和媒体卡片转向回到 CarLife")
            }
        }
        findViewById<TextView>(R.id.btnAmapDiagnose).setOnClickListener {
            showAmapDiagnoseDialog(ctx)
        }

        // AirPlay 通道增强（实验，默认关）：下次建链生效
        val transportEnhanced = findViewById<SwitchCompat>(R.id.switchAirplayTransportEnhanced)
        transportEnhanced.isChecked = AirPlayTransportOption.enhanced
        transportEnhanced.setOnCheckedChangeListener { _, checked ->
            AirPlayTransportOption.setEnhanced(ctx, checked)
            snack("AirPlay 通道增强已${if (checked) "开启" else "关闭"}，下次连接生效")
        }
        val tunnelKeepAlive = findViewById<SwitchCompat>(R.id.switchAirplayTunnelKeepAlive)
        tunnelKeepAlive.isChecked = AirPlayTransportOption.keepAlive
        tunnelKeepAlive.setOnCheckedChangeListener { _, checked ->
            AirPlayTransportOption.setKeepAlive(ctx, checked)
            snack("隧道 KeepAlive 已${if (checked) "开启" else "关闭"}，下次连接生效")
        }

        // 0x5001 发后不管（实验，默认关）：下次 0x5001 起效
        val npFireForget = findViewById<SwitchCompat>(R.id.switchNowPlayingFireAndForget)
        npFireForget.isChecked = NowPlayingFireAndForgetOption.enabled
        npFireForget.setOnCheckedChangeListener { _, checked ->
            NowPlayingFireAndForgetOption.setEnabled(ctx, checked)
            snack("媒体更新已${if (checked) "改为发后不管" else "恢复等 ACK"}（下次推送起效）")
        }

        // 封面编号 128..254（实验，默认关）：下一张新封面起效，不需要重连
        val artworkLargeIdSwitch = findViewById<SwitchCompat>(R.id.switchArtworkLargeId)
        artworkLargeIdSwitch.isChecked = ArtworkLargeIdOption.enabled
        artworkLargeIdSwitch.setOnCheckedChangeListener { _, checked ->
            ArtworkLargeIdOption.setEnabled(ctx, checked)
            snack("封面编号已改为${if (checked) "128..254（实验）" else "1..254（默认）"}（下一张新封面起效）")
        }

        // 封面协议增强（实验，默认关）：开/关即时生效，不需要重连
        val artworkV2Switch = findViewById<SwitchCompat>(R.id.switchArtworkProtocolV2)
        artworkV2Switch.isChecked = ArtworkProtocolOption.enabled
        artworkV2Switch.setOnCheckedChangeListener { _, checked ->
            ArtworkProtocolOption.setEnabled(ctx, checked)
            snack(
                if (checked) {
                    "已开启：封面 SUCCESS 回发 / 暂停续传 / 15ms 分片泵 / 450ms 心跳（实验）"
                } else {
                    "已关闭：封面链路回到已通车型逐字节不变的旧路径"
                },
            )
        }

        // 「转向箭头加深色底」：默认关。只影响媒体卡片里箭头那几张字节的编码方式，
        // 不动仪表 0x5201/0x5202，也不需要重连——下一次换箭头时按新设置编码。
        val arrowDarkTileSwitch = findViewById<SwitchCompat>(R.id.switchArrowDarkTile)
        arrowDarkTileSwitch.isChecked = DisplayPrefs.arrowDarkTile(ctx)
        arrowDarkTileSwitch.setOnCheckedChangeListener { _, checked ->
            DisplayPrefs.setArrowDarkTile(ctx, checked)
            if (checked) {
                snack("已启用：箭头转成「深底白箭头」再发，浅色卡片上也能看见")
            } else {
                snack("已关闭：箭头按官方原图（纯白透明底）发送")
            }
        }

        // 媒体采样率策略：跟随车机 / 48kHz / 44.1kHz。两端对齐避免重采样，下次连接起效。
        val audioRateRow = findViewById<android.view.View>(R.id.rowAudioRate)
        val audioRateValue = findViewById<TextView>(R.id.audioRateValue)
        val audioRateNote = findViewById<TextView>(R.id.audioRateNote)

        fun refreshAudioRate() {
            val pref = AudioRatePreference.load(ctx)
            audioRateValue.text = pref.label
            audioRateNote.text = pref.detail
        }

        refreshAudioRate()
        audioRateRow.setOnClickListener {
            val next = AudioRatePreference.load(ctx).next()
            AudioRatePreference.save(ctx, next)
            refreshAudioRate()
            snack("媒体采样率：${next.label}（下次连接起效）")
        }

        // 音频兼容实验：默认关、对所有车型生效；点一下循环 关→A→B→A+B。
        val compatRow = findViewById<android.view.View>(R.id.rowAudioCompatExperiment)
        val compatValue = findViewById<TextView>(R.id.audioCompatValue)
        val compatNote = findViewById<TextView>(R.id.audioCompatNote)

        fun refreshCompat() {
            val mode = AudioCompatExperiment.current
            compatValue.text = mode.label
            compatNote.text = mode.detail
        }

        refreshCompat()
        compatRow.setOnClickListener {
            val next = AudioCompatExperiment.current.next()
            AudioCompatExperiment.save(ctx, next)
            refreshCompat()
            snack("音频兼容实验：${next.label}（下次连接起效，对所有车型生效）")
            log("AUDIO: 兼容实验档切到 ${next.label}（下次连接起效）")
        }

        // 音频队列治理（默认关）：稳态积压 / 欠载加深 / 静音关流。音频卡顿时可开启尝试。
        val queueRow = findViewById<android.view.View>(R.id.rowAudioQueueGovernor)
        val queueSwitch = findViewById<SwitchCompat>(R.id.switchAudioQueueGovernor)
        val queueNote = findViewById<TextView>(R.id.audioQueueNote)

        fun refreshQueue() {
            queueSwitch.isChecked = AudioQueueOption.enabled
            queueNote.text = AudioQueueOption.note
        }

        refreshQueue()
        queueRow.setOnClickListener {
            val next = !AudioQueueOption.enabled
            AudioQueueOption.save(ctx, next)
            refreshQueue()
            snack("音频队列治理：${AudioQueueOption.label}（下次连接起效）")
            log("AUDIO: 队列治理开关切到 ${AudioQueueOption.label}（下次连接起效）")
        }

        // CarLife 歌词通道（默认关 = 8.6.8 老通道；开 = 8.9.1 新通道）。
        // 两个版本的歌词走不同报文，拨错就是「歌词消失」或「推送风暴打死车机」，
        // 所以交给用户按手机上的 CarLife 版本明确选择。
        val lyricChannelRow = findViewById<android.view.View>(R.id.rowCarLifeLyricChannel)
        val lyricChannelSwitch = findViewById<SwitchCompat>(R.id.switchCarLifeLyricChannel)
        val lyricChannelNote = findViewById<TextView>(R.id.carLifeLyricChannelNote)

        fun refreshLyricChannel() {
            lyricChannelSwitch.isChecked = CarLifeLyricChannelOption.enabled891
            lyricChannelNote.text = CarLifeLyricChannelOption.note
        }

        refreshLyricChannel()
        lyricChannelRow.setOnClickListener {
            val next = !CarLifeLyricChannelOption.enabled891
            CarLifeLyricChannelOption.save(ctx, next)
            refreshLyricChannel()
            snack("CarLife 歌词通道：${CarLifeLyricChannelOption.label}（下次连接起效）")
            log("CARLIFE: 歌词通道切到 ${CarLifeLyricChannelOption.label}（下次连接起效）")
        }

        // 三项连接实验（都默认关，都"下次连接起效"）：接线方式与上面一致——
        // 开关对象持有进程内当前值，点击立刻落盘并刷新文案。
        val videoReadyRow = findViewById<android.view.View>(R.id.rowVideoReadyGate)
        val videoReadySwitch = findViewById<SwitchCompat>(R.id.switchVideoReadyGate)
        val videoReadyNote = findViewById<TextView>(R.id.videoReadyNote)

        fun refreshVideoReady() {
            videoReadySwitch.isChecked = VideoReadyGateOption.enabled
            videoReadyNote.text = VideoReadyGateOption.note
        }

        refreshVideoReady()
        videoReadyRow.setOnClickListener {
            VideoReadyGateOption.save(ctx, !VideoReadyGateOption.enabled)
            refreshVideoReady()
            snack("画面送达才算连上：${VideoReadyGateOption.label}（下次连接起效）")
            log("CONNECT: 画面就绪判据切到 ${VideoReadyGateOption.label}（下次连接起效）")
        }

        val mfiCertRow = findViewById<android.view.View>(R.id.rowMfiCertBytes)
        val mfiCertSwitch = findViewById<SwitchCompat>(R.id.switchMfiCertBytes)
        val mfiCertNote = findViewById<TextView>(R.id.mfiCertNote)

        fun refreshMfiCert() {
            mfiCertSwitch.isChecked = MfiCertBytesOption.enabled
            mfiCertNote.text = MfiCertBytesOption.note
        }

        refreshMfiCert()
        mfiCertRow.setOnClickListener {
            MfiCertBytesOption.save(ctx, !MfiCertBytesOption.enabled)
            refreshMfiCert()
            snack("MFi 证书兜底：${MfiCertBytesOption.label}（下次连接起效）")
            log("IAP2: MFi 证书字节兜底切到 ${MfiCertBytesOption.label}（下次连接起效）")
        }

        val featureTrimRow = findViewById<android.view.View>(R.id.rowFeatureTrim)
        val featureTrimSwitch = findViewById<SwitchCompat>(R.id.switchFeatureTrim)
        val featureTrimNote = findViewById<TextView>(R.id.featureTrimNote)

        fun refreshFeatureTrim() {
            featureTrimSwitch.isChecked = FeatureTrimOption.enabled
            featureTrimNote.text = FeatureTrimOption.note
        }

        refreshFeatureTrim()
        featureTrimRow.setOnClickListener {
            FeatureTrimOption.save(ctx, !FeatureTrimOption.enabled)
            refreshFeatureTrim()
            snack("精简能力清单：${FeatureTrimOption.label}（下次连接起效）")
            log("AIRPLAY: 特征位裁剪切到 ${FeatureTrimOption.label}（下次连接起效）")
        }

        // 建链期不断开蓝牙音频（默认关）：MBUX 那类「一断就把 ACL 拽掉、配对反复失效」的车机用。
        // 打开后 BT-GUARD、出站重试、配对后的断开都不再主动断 HFP/A2DP。
        val btAudioHoldRow = findViewById<android.view.View>(R.id.rowBtAudioHold)
        val btAudioHoldSwitch = findViewById<SwitchCompat>(R.id.switchBtAudioHold)
        val btAudioHoldNote = findViewById<TextView>(R.id.btAudioHoldNote)

        fun refreshBtAudioHold() {
            btAudioHoldSwitch.isChecked = BtAudioHoldOption.enabled
            btAudioHoldNote.text = BtAudioHoldOption.note
        }

        refreshBtAudioHold()
        btAudioHoldRow.setOnClickListener {
            BtAudioHoldOption.save(ctx, !BtAudioHoldOption.enabled)
            refreshBtAudioHold()
            snack("建链期不断开蓝牙音频：${BtAudioHoldOption.label}（下次连接起效）")
            log("BT-GUARD: 「建链期不断开音频配置文件」切到 ${BtAudioHoldOption.label}（下次连接起效）")
        }

        // 延迟关闭蓝牙 · CarLife 链接稳定性测试（默认开）：RECORD 后延迟交接，
        // 但本会话 CarLife 已送达 > 10 帧时立刻按原版处理。
        val btHandoffDelayRow = findViewById<android.view.View>(R.id.rowBtHandoffDelay)
        val btHandoffDelaySwitch = findViewById<SwitchCompat>(R.id.switchBtHandoffDelay)
        val btHandoffDelayNote = findViewById<TextView>(R.id.btHandoffDelayNote)

        fun refreshBtHandoffDelay() {
            btHandoffDelaySwitch.isChecked = BtHandoffDelayOption.enabled
            btHandoffDelayNote.text = BtHandoffDelayOption.note
        }

        refreshBtHandoffDelay()
        btHandoffDelayRow.setOnClickListener {
            BtHandoffDelayOption.save(ctx, !BtHandoffDelayOption.enabled)
            refreshBtHandoffDelay()
            snack("延迟关闭蓝牙 · CarLife 链接稳定性测试：${BtHandoffDelayOption.label}（下次连接起效）")
            log("BT-HANDOFF: 「延迟关闭蓝牙 · CarLife 链接稳定性测试」切到 ${BtHandoffDelayOption.label}（下次连接起效）")
        }

        // 保持蓝牙连接（默认关）：RECORD 后不发 disableBluetooth，蓝牙常连（参考 CarMode）。
        val btKeepConnectedRow = findViewById<android.view.View>(R.id.rowBtKeepConnected)
        val btKeepConnectedSwitch = findViewById<SwitchCompat>(R.id.switchBtKeepConnected)
        val btKeepConnectedNote = findViewById<TextView>(R.id.btKeepConnectedNote)

        fun refreshBtKeepConnected() {
            btKeepConnectedSwitch.isChecked = BtKeepConnectedOption.enabled
            btKeepConnectedNote.text = BtKeepConnectedOption.note
        }

        refreshBtKeepConnected()
        btKeepConnectedRow.setOnClickListener {
            BtKeepConnectedOption.save(ctx, !BtKeepConnectedOption.enabled)
            refreshBtKeepConnected()
            snack("保持蓝牙连接：${BtKeepConnectedOption.label}（下次连接起效）")
            log("BT-HANDOFF: 「保持蓝牙连接」切到 ${BtKeepConnectedOption.label}（下次连接起效）")
        }

        // 音频优先 · 只发一次 RECORD（默认开，入口藏在开发者设置里）。
        val audioFirstRow = findViewById<android.view.View>(R.id.rowAudioFirst)
        val audioFirstSwitch = findViewById<SwitchCompat>(R.id.switchAudioFirst)
        val audioFirstNote = findViewById<TextView>(R.id.audioFirstNote)

        fun refreshAudioFirst() {
            audioFirstSwitch.isChecked = AudioFirstOption.enabled
            audioFirstNote.text = AudioFirstOption.note
        }

        refreshAudioFirst()
        audioFirstRow.setOnClickListener {
            AudioFirstOption.save(ctx, !AudioFirstOption.enabled)
            refreshAudioFirst()
            snack("音频优先（只发一次 RECORD）：${AudioFirstOption.label}（下次连接起效）")
            log("STREAM: 音频优先开关切到 ${AudioFirstOption.label}（下次连接起效）")
        }

        findViewById<View>(R.id.rowSteeringPhonePermission).setOnClickListener {
            if (isGranted(Manifest.permission.ANSWER_PHONE_CALLS)) {
                snack("车机电话按键权限已授权")
            } else {
                permissionLauncher.launch(Manifest.permission.ANSWER_PHONE_CALLS)
            }
        }

        // 旋钮走 CarLife 原生硬键（默认开，入口藏在开发者设置里）。
        val knobHardKeyRow = findViewById<android.view.View>(R.id.rowKnobHardKey)
        val knobHardKeySwitch = findViewById<SwitchCompat>(R.id.switchKnobHardKey)

        fun refreshKnobHardKey() {
            knobHardKeySwitch.isChecked = KnobHardKeyOption.enabled
        }
        refreshKnobHardKey()
        knobHardKeyRow.setOnClickListener {
            val next = !KnobHardKeyOption.enabled
            KnobHardKeyOption.save(ctx, next)
            refreshKnobHardKey()
            snack(
                if (next) {
                    "旋钮改发 0x68008 硬键（6/7/20）——下次连接生效。" +
                        "验证：先让 CarLife+ 开始播放，日志「引擎焦点: 音乐=1」时转旋钮，" +
                        "看焦点是否随 6/7 移动；连按 20 不动即是 isRemoteAlive 门没开。"
                } else {
                    "旋钮回到触摸翻译（转动→滑动）——下次连接生效"
                },
            )
            log("KNOB: 原生硬键实验开关切到 ${if (next) "开" else "关"}（下次连接起效）")
        }
        // 旋钮方向（仅硬键模式）：这台车实测 steps>0 是上一项，默认反转。
        val knobDirectionRow = findViewById<android.view.View>(R.id.rowKnobDirection)
        val knobDirectionSwitch = findViewById<SwitchCompat>(R.id.switchKnobDirection)

        fun refreshKnobDirection() {
            knobDirectionSwitch.isChecked = KnobHardKeyOption.invertWheelDirection
        }
        refreshKnobDirection()
        knobDirectionRow.setOnClickListener {
            val next = !KnobHardKeyOption.invertWheelDirection
            KnobHardKeyOption.saveInvertWheel(ctx, next)
            refreshKnobDirection()
            snack(
                if (next) {
                    "旋钮方向已反转：顺时针=下一项（0x06）、逆时针=上一项（0x07）——下次连接生效"
                } else {
                    "旋钮方向恢复原始：顺时针=上一项、逆时针=下一项——下次连接生效"
                },
            )
            log("KNOB: 方向反转开关切到 ${if (next) "开" else "关"}（下次连接起效）")
        }
        // 连上后主动取一次主音频（实验，默认关；按车型自行开启，不做车机指纹判定）。
        val proactiveAudioSwitch = findViewById<SwitchCompat>(R.id.switchProactiveAudio)
        proactiveAudioSwitch.isChecked = DisplayPrefs.proactiveAudioOnLink(ctx)
        proactiveAudioSwitch.setOnCheckedChangeListener { _, checked ->
            DisplayPrefs.setProactiveAudioOnLink(ctx, checked)
            snack(
                if (checked) {
                    "已开启「连上后主动取主音频」——下次连接 1.5 秒后自动取一次（日志见「主动申请主音频」）"
                } else {
                    "已关闭——恢复等播放意图再申请主音频"
                },
            )
        }
        // timesync 应答时钟域（实验，默认关）：DiPlay 0.2.22 把 t2/t3 当绝对 NTP 时间，
        // 单调时长会让它算出 -125 年 offset，音频起来后第一次编 feedback 就 500 拆链。
        val wallClockTimingSwitch = findViewById<SwitchCompat>(R.id.switchWallClockTiming)
        wallClockTimingSwitch.isChecked = WallClockTimingOption.enabled
        wallClockTimingSwitch.setOnCheckedChangeListener { _, checked ->
            WallClockTimingOption.save(ctx, checked)
            snack(
                if (checked) {
                    "已开启「对时应答用绝对时间」——下次连接起效（日志见 TIMING: 墙钟 NTP64 已开启）"
                } else {
                    "已关闭——timesync 应答恢复单调时钟旧行为，下次连接起效"
                },
            )
            log("TIMING: 墙钟 NTP64 实验开关切到 ${if (checked) "开" else "关"}（下次连接起效）")
        }
        // 「立即重启一次」：不用下车按键也能验证这套动作通不通（同一段代码）。
        findViewById<TextView>(R.id.btnRestartAudio).setOnClickListener {
            if (!SessionController.isStreaming()) {
                snack("当前没有在推流的会话，无法重启音频")
                return@setOnClickListener
            }
            SessionController.requestAudioRestart("界面按钮「立即重启一次」")
            snack("正在重启音频…（结果见日志 AUDIO: 行）")
        }

        // 目标帧率没有设置项：车机 /info 报 maxFPS 就跟随，没报按 60（见 video/StreamFps.kt）。

        // 触摸域自适应（默认关）：上报坐标域比画面大时按观测上限线性映射。
        // 即时生效——直接改 CarLifeHijack 的开关字段，不必重连；持久化走 DisplayPrefs。
        val adaptiveTouchSwitch = findViewById<SwitchCompat>(R.id.switchAdaptiveTouch)
        adaptiveTouchSwitch.isChecked = DisplayPrefs.adaptiveTouchDomain(ctx)
        CarLifeHijack.adaptiveTouchDomain = adaptiveTouchSwitch.isChecked
        adaptiveTouchSwitch.setOnCheckedChangeListener { _, checked ->
            DisplayPrefs.setAdaptiveTouchDomain(ctx, checked)
            CarLifeHijack.adaptiveTouchDomain = checked
            snack(
                if (checked) {
                    "触摸域自适应已开启——下一笔触摸起按实测上报域换算（日志见「触控 ↓」行）"
                } else {
                    "触摸域自适应已关闭——坐标恢复原样透传"
                },
            )
        }
        // 车机占屏时保留视频流（实验，默认关）：车机借屏放转向/倒车影像时不再拆流，
        // 归还后补关键帧 + 重武装 HID 即可恢复。即时生效——直接改静态开关字段，不必重连。
        val keepScreenSwitch = findViewById<SwitchCompat>(R.id.switchKeepScreenStream)
        keepScreenSwitch.isChecked = DisplayPrefs.keepScreenStreamOnTake(ctx)
        io.github.shaonialife.carptocar.carplay.airplay.CarPlayResourceStreams.keepScreenStreamOnTake =
            keepScreenSwitch.isChecked
        keepScreenSwitch.setOnCheckedChangeListener { _, checked ->
            DisplayPrefs.setKeepScreenStreamOnTake(ctx, checked)
            io.github.shaonialife.carptocar.carplay.airplay.CarPlayResourceStreams.keepScreenStreamOnTake = checked
            snack(
                if (checked) {
                    "已开启「车机占屏保留视频流」——不再 TEARDOWN，归还后补关键帧恢复（下一轮起算）"
                } else {
                    "已关闭——恢复旧行为（让屏即 TEARDOWN，归还后整套重建）"
                },
            )
        }

        // 投屏到仪表 / 第 2 屏：2026-12-22 总闸屏蔽，设置页那一行也已隐藏。
        // 恢复时把 CLUSTER_VIDEO_DISABLED 改回 false，并把布局里的 clusterVideoRow 改回 visible。
        if (!DisplayPrefs.CLUSTER_VIDEO_DISABLED) {
            val clusterVideoSwitch = findViewById<SwitchCompat>(R.id.switchClusterVideo)
            clusterVideoSwitch.isChecked = DisplayPrefs.clusterVideo(ctx)
            clusterVideoSwitch.setOnCheckedChangeListener { _, checked ->
                DisplayPrefs.setClusterVideo(ctx, checked)
                snack(
                    if (checked) {
                        "已开启「投屏到仪表 / 第 2 屏」——下次连接起效；仍需车机声明 altScreen 并提供第二块屏"
                    } else {
                        "已关闭「投屏到仪表 / 第 2 屏」——下次连接起效，仅投主屏"
                    },
                )
                log("MODE: 仪表屏投屏开关切到 ${if (checked) "开" else "关"}（下次连接起效；仍需车机支持）")
            }
        }

        // 媒体保活伪装（默认开）：关掉后不再注册假 MediaSession，车机就不会把
        // 本 App 当成音乐软件。当前会话内立即释放会话，前台类型下次启动完全生效。
        KeepAliveMediaOption.load(ctx)
        val keepAliveSwitch = findViewById<SwitchCompat>(R.id.switchKeepAliveMedia)
        val keepAliveNote = findViewById<TextView>(R.id.keepAliveNote)

        fun refreshKeepAlive() {
            keepAliveSwitch.isChecked = KeepAliveMediaOption.enabled
            keepAliveNote.text = KeepAliveMediaOption.note
        }
        refreshKeepAlive()
        keepAliveSwitch.setOnCheckedChangeListener { _, checked ->
            KeepAliveMediaOption.save(ctx, checked)
            refreshKeepAlive()
            snack(
                if (checked) {
                    "媒体保活伪装已开启——下次启动服务时重新注册（防冻结，车机可能显示音乐卡片）"
                } else {
                    "媒体保活伪装已关闭——本轮会释放假 MediaSession；下次连接完全生效"
                },
            )
            log("SVC: 媒体保活伪装开关切到 ${KeepAliveMediaOption.label}")
        }
    }

    private fun updateAudioTag() {
        if (heroState != HeroState.CONNECTED) return
        // AA 与 CarPlay 的「声音在推」判据不同：
        // AA 会话里 AudioSender 根本不会被创建（音频走 AapAudioSink），
        // 只读它会让标签在 AA 下永远是「关闭」——用户看到的「车机侧静音」。
        val aa = LinkRouter.current == LinkProtocol.AA
        val on =
            if (aa) {
                AapLinkManager.audioAudible
            } else {
                SessionController.audioSender?.isRunning == true
            }
        val icon =
            ContextCompat.getDrawable(
                this,
                if (on) R.drawable.ic_music_small else R.drawable.ic_volume_off_small,
            )!!
        DrawableCompat.setTint(icon.mutate(), getColor(if (on) R.color.m3_ok else R.color.m3_outline))
        audioTag.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
        // 采样率显示：车机声明/协商档 + 引擎源率（CarLife 实际输出）。
        // 两者不等说明正在重采样——实车 44.1k↔48k 重采样会数分钟后累计卡顿，值得一眼看出。
        // AA 与 CarPlay 的车机侧取数不同：AA 读车机声明的媒体通道率，CarPlay 读协商档。
        val carRate = if (aa) AapLinkManager.aaMediaRateHz else SessionController.activeAudioSampleRate
        val engineRate = CarLifeHijack.mediaSourceSampleRate
        val rateText =
            when {
                carRate <= 0 -> ""
                engineRate <= 0 || engineRate == carRate ->
                    if (aa) " · AA通道${fmtRate(carRate)}" else " · ${carRate / 1000}kHz"
                else -> " · 引擎${fmtRate(engineRate)}→车机${fmtRate(carRate)}（重采样）"
            }
        audioTag.text = (if (on) "车机侧声音 · 开启" else "车机侧声音 · 关闭") + rateText
    }

    /** 采样率显示成 "44.1k" / "48k" / "16k" 这样的短标签。 */
    private fun fmtRate(hz: Int): String = if (hz % 1000 == 0) "${hz / 1000}k" else "%.1fk".format(hz / 1000.0)

    /**
     * 连接准备计数：热点 SSID / 蓝牙配对 / 投屏权限。
     *
     * Shizuku 项已移除（2026-10-24），准备项里不再有任何硬性前置依赖。
     */
    private fun updateReadyRow() {
        var ready = 0
        if (ssidInput.text
                .toString()
                .trim()
                .isNotEmpty()
        ) {
            ready++
        }
        val btGranted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        var bondedCount = -1
        if (btGranted) {
            try {
                val adapter =
                    (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                        .adapter
                bondedCount = adapter?.bondedDevices?.size ?: -1
            } catch (_: SecurityException) {
                bondedCount = -1
            }
        }
        if (bondedCount > 0) ready++

        btBadge.visibility = if (bondedCount >= 0) View.VISIBLE else View.GONE
        if (bondedCount >= 0) {
            val target = TargetDevicePrefs.get(this)
            if (bondedCount > 0) {
                btBadge.background.mutate().setTint(getColor(R.color.m3_ok_dot))
                btBadge.text = "就绪"
                btDesc.text =
                    if (target != null) {
                        "目标「${target.name}」· 只向该设备发请求"
                    } else if (bondedCount > 1) {
                        "已配对 $bondedCount 台 · 未指定目标将逐个尝试"
                    } else {
                        "已与 $bondedCount 台设备配对 · 连接自动回连"
                    }
            } else {
                btBadge.background.mutate().setTint(getColor(R.color.m3_amber))
                btBadge.text = "未配对"
                btDesc.text = "尚未配对——点「选择设备」扫描并配对车机"
            }
            // 目标设备已不在已配对列表（如系统里删了配对）时提示重选
            if (target != null && bondedCount > 0) {
                val stillBonded =
                    try {
                        (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                            .adapter
                            ?.bondedDevices
                            ?.any { TargetDevicePrefs.matches(target, it.address) } == true
                    } catch (_: SecurityException) {
                        true
                    }
                if (!stillBonded) {
                    btBadge.background.mutate().setTint(getColor(R.color.m3_amber))
                    btBadge.text = "需重选"
                    btDesc.text = "目标「${target.name}」已不在配对列表——请重新选择设备"
                }
            }
            // 弹窗内可扫描并直接配对未配对设备，因此不再只在「已有配对」时显示：
            // 一台都没配对时，这里正是用户的入口。
            btnPickTarget.visibility = View.VISIBLE
        } else {
            btnPickTarget.visibility = View.GONE
        }
        readyCount.text = "$ready/2"
    }

    // ---- 目标车机选择弹窗（扫描/配对状态）----

    /** 当前打开的弹窗（扫描回调要往里加行；关闭时统一收尾）。 */
    private var targetPicker: androidx.appcompat.app.AlertDialog? = null

    private var targetPickerReceiver: BroadcastReceiver? = null

    /** 弹窗内已展示的扫描结果（按地址去重；已配对的单独进上组，不进这里）。 */
    private val scannedTargets = LinkedHashMap<String, TargetPickerEntry>()

    /** 扫描期间点过「配对」的设备地址（配对完成后自动选中为目标）。 */
    private var pendingBondAddress: String? = null

    private data class TargetPickerEntry(
        val address: String,
        val name: String,
        val rssi: Int,
        val bonded: Boolean,
    )

    /** 扫描权限被拒后置位：授权回调里继续（弹窗可能已关，则忽略）。 */
    private var pendingTargetScan = false

    private val targetScanPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            log("BT-SCAN: BLUETOOTH_SCAN 授权: $granted")
            if (granted && pendingTargetScan) {
                pendingTargetScan = false
                targetPicker?.let { startTargetScan(it) }
            } else if (!granted) {
                pendingTargetScan = false
                targetPicker?.let { _ ->
                    updatePickerStatus("未授予「附近的设备」权限——无法扫描；可到系统设置授权后重开本弹窗", warn = true)
                    pickerToast("未授予「附近的设备」权限——无法扫描附近设备")
                }
            }
        }

    /**
     * 目标车机选择弹窗（2026-10-18 改版）：
     *  组 1「已配对」——直接选用（车机无线 CarPlay 的前置是系统级蓝牙配对）；
     *  组 2「附近的设备」——实时扫描（经典蓝牙 discovery），点击未配对设备即发起
     *  系统配对，配对成功后自动设为目标。
     *
     * 首行「自动（不指定）」保留原有语义：出站逐个尝试、入站来者不拒；
     * 选定后出站只连目标、入站拒绝非目标（防误连家里另一台车机）。
     * 选择立即生效（链路动态读取目标，无需重连）。
     */
    private fun showTargetPicker() {
        val adapter =
            try {
                (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                    .adapter
            } catch (_: Exception) {
                null
            }
        if (adapter == null || !adapter.isEnabled) {
            snack("蓝牙未开启——请先开启蓝牙")
            return
        }
        val view = layoutInflater.inflate(R.layout.dialog_target_picker, null)
        val dialog =
            androidx.appcompat.app.AlertDialog
                .Builder(this)
                .setView(view)
                .create()
        targetPicker = dialog
        scannedTargets.clear()
        pendingBondAddress = null
        view.findViewById<TextView>(R.id.btnCancelPicker).setOnClickListener { dialog.dismiss() }
        view.findViewById<TextView>(R.id.btnRescan).setOnClickListener { startTargetScan(dialog) }
        renderBondedGroup(view)
        dialog.setOnDismissListener {
            stopTargetScan()
            targetPicker = null
            pendingBondAddress = null
            updateReadyRow()
        }
        dialog.setOnShowListener {
            // 面板自带圆角：窗口底色必须透明，否则四角露出方角
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
            val width = (resources.displayMetrics.widthPixels * PanelWindow.WIDTH_FRACTION).toInt()
            dialog.window?.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
        startTargetScan(dialog)
    }

    /** 渲染「已配对」组：自动行 + 每个已配对设备。 */
    private fun renderBondedGroup(view: View) {
        val list = view.findViewById<LinearLayout>(R.id.bondedList)
        val empty = view.findViewById<TextView>(R.id.bondedEmpty)
        list.removeAllViews()
        val current = TargetDevicePrefs.get(this)
        // 「自动（不指定）」是模式而非设备：单独放在两组之上，不混进「已配对」组
        view.findViewById<LinearLayout>(R.id.autoRowContainer).apply {
            removeAllViews()
            addView(
                inflateTargetRow(
                    name = "自动（不指定目标）",
                    address = "逐个尝试 · 接受任一设备连入",
                    action = if (current == null) "当前" else "选择",
                    highlighted = current == null,
                    iconTint = R.color.m3_outline,
                ) {
                    TargetDevicePrefs.set(this@MainActivity, null)
                    // 目标变了：旧关联必须解除，否则系统还会拿旧车机来唤醒本应用。
                    CarCompanionWake.sync(this@MainActivity)
                    renderCompanionNote()
                    log("TARGET: 已取消目标指定——出站逐个尝试已配对设备，入站接受任一设备")
                    // 先关弹窗再提示（snackbar 在 Activity 窗口内，会被弹窗盖住）
                    targetPicker?.dismiss()
                    snack("已切换为自动（不指定目标）")
                },
            )
        }
        val bonded = bondedDevices()
        empty.visibility = if (bonded.isEmpty()) View.VISIBLE else View.GONE
        bonded.forEach { device ->
            val address = device.address
            val name = deviceDisplayName(device)
            val isCurrent = current != null && TargetDevicePrefs.matches(current, address)
            list.addView(
                inflateTargetRow(
                    name = name,
                    address = address,
                    action = if (isCurrent) "当前" else "选择",
                    highlighted = isCurrent,
                    iconTint = R.color.m3_primary,
                ) {
                    setTarget(device, name, closePicker = true)
                },
            )
        }
    }

    /** 单个设备行（两组共用；highlighted 时名称用主色）。 */
    private fun inflateTargetRow(
        name: String,
        address: String,
        action: String,
        highlighted: Boolean,
        iconTint: Int,
        onClick: () -> Unit,
    ): View {
        val row = layoutInflater.inflate(R.layout.item_target_device, null)
        row.background =
            ContextCompat.getDrawable(
                this@MainActivity,
                if (highlighted) R.drawable.bg_bt_device_row_current else R.drawable.bg_bt_device_row,
            )
        row.findViewById<TextView>(R.id.devName).apply {
            text = name
            setTextColor(getColor(if (highlighted) R.color.m3_primary else R.color.m3_on_surface))
        }
        row.findViewById<TextView>(R.id.devAddr).text = address
        row.findViewById<TextView>(R.id.devAction).apply {
            // 「当前」= 实心绿胶囊 + 对勾 + 深色字；「选择/配对」= 描边胶囊 + 青色字。
            // 只靠色相区分不够（青 #7EDCE6 vs 绿 #7BD8A5 小字号下难辨），改用形态差异。
            if (highlighted) {
                text = "✓ $action"
                setTextColor(getColor(R.color.m3_surface))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_pill_current)
            } else {
                text = action
                setTextColor(getColor(R.color.m3_primary))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_tbtn)
            }
            // 实心/描边切换后 padding 由 drawable 决定，不需要重设
            setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom)
        }
        row.findViewById<ImageView>(R.id.devIcon).setColorFilter(getColor(iconTint))
        row.setOnClickListener { onClick() }
        return row
    }

    /**
     * 开始扫描附近设备：注册 ACTION_FOUND / ACTION_BOND_STATE_CHANGED 后 startDiscovery。
     * 发现结果按地址去重、排除已配对设备（它们在上一组）；点「配对」调 createBond()。
     */
    private fun startTargetScan(dialog: androidx.appcompat.app.AlertDialog) {
        val adapter =
            try {
                (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                    .adapter
            } catch (_: Exception) {
                null
            } ?: return
        val granted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        if (!granted) {
            pendingTargetScan = true
            updatePickerStatus("需要「附近的设备」权限才能扫描…", warn = true)
            targetScanPermissionLauncher.launch(Manifest.permission.BLUETOOTH_SCAN)
            return
        }
        val scannedList = dialog.findViewById<LinearLayout>(R.id.scannedList) ?: return
        // 已配对的地址集合：扫描结果里剔掉（避免同一设备在两处出现）
        val bondedAddresses =
            bondedDevices()
                .map { it.address }
                .toSet()
        scannedTargets.clear()
        scannedList.removeAllViews()
        updatePickerStatus("正在扫描附近的蓝牙设备…")
        stopTargetScan()
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    when (intent.action) {
                        BluetoothDevice.ACTION_FOUND -> {
                            @Suppress("DEPRECATION")
                            val device =
                                intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                                    ?: return
                            val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, 0).toInt()
                            onTargetFound(dialog, device, rssi, bondedAddresses)
                        }

                        BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                            val device =
                                intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                                    ?: return
                            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                            onBondStateChanged(dialog, device, state)
                        }
                    }
                }
            }
        targetPickerReceiver = receiver
        val filter =
            IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            }
        // 系统（蓝牙栈）发出的广播：必须用 EXPORTED 才能在部分 ROM 上收到
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        val started =
            try {
                adapter.startDiscovery()
            } catch (_: SecurityException) {
                false
            }
        if (!started) {
            updatePickerStatus("扫描启动失败——请确认蓝牙已开启后点「重新扫描」", warn = true)
        } else {
            log("BT-SCAN: 开始扫描附近蓝牙设备")
        }
    }

    /** 扫描到一台设备：已配对→忽略；新设备→加一行（点「配对」发起系统配对）。 */
    private fun onTargetFound(
        dialog: androidx.appcompat.app.AlertDialog,
        device: BluetoothDevice,
        rssi: Int,
        bondedAddresses: Set<String>,
    ) {
        val address =
            try {
                device.address
            } catch (_: SecurityException) {
                return
            }
        if (address in bondedAddresses || scannedTargets.containsKey(address)) return
        val name = deviceDisplayName(device)
        scannedTargets[address] = TargetPickerEntry(address, name, rssi, bonded = false)
        val list = dialog.findViewById<LinearLayout>(R.id.scannedList) ?: return
        // 扫描仍在继续：状态行保留并计数，用户知道还可以继续等其它设备。
        // 刻意不走 updatePickerStatus——它会把列表滚到状态行，发现新设备时抢滚动位置。
        dialog.findViewById<TextView>(R.id.scanStatus)?.apply {
            text = "继续扫描中…已发现 ${scannedTargets.size} 台未配对设备"
            setTextColor(getColor(R.color.m3_mono_dim))
            visibility = View.VISIBLE
        }
        list.addView(
            inflateTargetRow(
                name = name,
                address = "$address · ${rssi}dBm",
                action = "配对",
                highlighted = false,
                iconTint = R.color.m3_amber,
            ) {
                beginBond(device)
            },
        )
    }

    /** 点击未配对设备：先停扫描（扫描期间配对易失败），再 createBond()。 */
    private fun beginBond(device: BluetoothDevice) {
        val address =
            try {
                device.address
            } catch (_: SecurityException) {
                return
            }
        stopDiscoveryOnly()
        pendingBondAddress = address
        val name = deviceDisplayName(device)
        val ok =
            try {
                device.createBond()
            } catch (error: SecurityException) {
                log("BT-PAIR: 配对「$name」失败 - 缺少权限：${error.message}")
                false
            }
        if (ok) {
            log("BT-PAIR: 已发起与「$name」($address) 的配对——请在系统弹窗确认")
            pickerNotice("正在配对「$name」：请在系统弹窗确认")
        } else {
            pendingBondAddress = null
            log("BT-PAIR: 配对「$name」($address) 发起失败（设备可能已配对或蓝牙忙）")
            pickerNotice("无法发起配对——请在系统蓝牙设置中手动配对")
        }
    }

    /**
     * 弹窗打开期间的提示。
     *
     * 弹窗是**独立窗口**（更高层级 + 全屏遮罩），Activity 里的 snackbar 必然被它盖住
     * ——用户只能看到底部一条被压暗的色块（2026-10-18 反馈）。系统 Toast 属更高窗口层，
     * 能浮在弹窗之上；同时更新弹窗内的状态行（滚动到可见位置）作为长期可见的说明。
     */
    private fun pickerNotice(message: String) {
        pickerToast(message)
        updatePickerStatus(message, warn = true)
    }

    /**
     * 弹窗打开期间的系统 Toast。系统 Toast 属更高窗口层，能浮在弹窗之上；
     * Activity 内的 snackbar 会被弹窗（独立窗口 + 遮罩）完全盖住。
     */
    private fun pickerToast(message: String) {
        android.widget.Toast
            .makeText(this, message, android.widget.Toast.LENGTH_SHORT)
            .show()
    }

    /** 更新弹窗内的状态行并滚动到可见位置（`scanStatus` 在「附近的设备」标题下）。 */
    private fun updatePickerStatus(
        message: String,
        warn: Boolean = false,
    ) {
        val dialog = targetPicker ?: return
        val status = dialog.findViewById<TextView>(R.id.scanStatus) ?: return
        status.text = message
        status.setTextColor(getColor(if (warn) R.color.m3_amber else R.color.m3_mono_dim))
        status.visibility = View.VISIBLE
        // 状态行在视口外才滚动（用户在浏览上面的已配对列表时不该被抢走位置）。
        status.post {
            val scroll = dialog.findViewById<android.widget.ScrollView>(R.id.pickerScroll) ?: return@post
            val content = scroll.getChildAt(0) ?: return@post
            val top = offsetWithin(status, content)
            val bottom = top + status.height
            val visibleTop = scroll.scrollY
            val visibleBottom = visibleTop + scroll.height
            if (top < visibleTop || bottom > visibleBottom) {
                val y = top - (12 * resources.displayMetrics.density).toInt()
                scroll.smoothScrollTo(0, y.coerceAtLeast(0))
            }
        }
    }

    /** view 相对 ancestor 的内容偏移（沿父链累加 top；ancestor 必须是其祖先）。 */
    private fun offsetWithin(
        view: View,
        ancestor: View,
    ): Int {
        var current: View? = view
        var y = 0
        while (current != null && current !== ancestor) {
            y += current.top
            current = current.parent as? View
        }
        return y
    }

    /** 配对状态变化：成功后设为目标并关弹窗；失败给出提示。 */
    private fun onBondStateChanged(
        dialog: androidx.appcompat.app.AlertDialog,
        device: BluetoothDevice,
        state: Int,
    ) {
        val address =
            try {
                device.address
            } catch (_: SecurityException) {
                return
            }
        if (address != pendingBondAddress) return
        when (state) {
            BluetoothDevice.BOND_BONDED -> {
                pendingBondAddress = null
                val name = deviceDisplayName(device)
                log("BT-PAIR: ✓ 已与「$name」($address) 完成配对——自动设为目标")
                // 先关弹窗再提示：snackbar 在 Activity 窗口内，弹窗未关时会被盖住
                dialog.dismiss()
                setTarget(device, name)
                // 「只配对、不连接」：系统/车机在配对完成后常会自动建立 HFP/A2DP
                // 连接，而奥迪实测这种「已连接」状态会让车机拒绝 CarPlay。立即与
                // 1.5s 后各断一次（车机侧重连通常在这两个时间点之间发生）。
                //
                // 例外：开了「建链期不断开蓝牙音频」（[BtAudioHoldOption]）就一次都不断。
                // 刚配对完正是链路密钥最脆弱的时候，MBUX 那类车机被断一次就会把 ACL
                // 一起拽掉、下一轮拿旧密钥加密失败（bond-loss reason: 2）。
                val app = applicationContext
                if (BtAudioHoldOption.enabled) {
                    log("BT-PAIR: 「建链期不断开音频配置文件」已打开——不做配对后的断开（保持车机自建的 HFP/A2DP）")
                } else {
                    Bg.run("bt-pair-only") {
                        repeat(2) { attempt ->
                            val dropped =
                                if (BtKeepConnectedOption.enabled) {
                                    BtProfiles.disconnectMediaAudio(app, address)
                                } else {
                                    BtProfiles.disconnect(app, device)
                                }
                            if (dropped.isNotEmpty()) {
                                log(
                                    "BT-PAIR: 已断开配对后自动建立的 ${dropped.joinToString("/")} 连接" +
                                        (if (BtKeepConnectedOption.enabled) "（保留通话 HFP）" else "") +
                                        "（保持仅配对，避免车机拒绝 CarPlay）",
                                )
                            }
                            if (attempt == 0) {
                                try {
                                    Thread.sleep(1_500)
                                } catch (_: InterruptedException) {
                                    return@run
                                }
                            }
                        }
                    }
                }
            }

            BluetoothDevice.BOND_NONE -> {
                pendingBondAddress = null
                log("BT-PAIR: 与 $address 配对未完成（用户取消或失败）")
                // 弹窗仍开着：用 Toast（浮在弹窗之上）+ 弹窗内状态行，不用被遮挡的 snackbar
                pickerNotice("配对未完成——可再点「配对」重试，或到系统蓝牙设置手动配对")
            }
            // BOND_BONDING：继续等（系统确认框未应答）
        }
    }

    /**
     * 设为出站目标；正在进行的连接在下一轮尝试/下一次连入时切换。
     *
     * @param closePicker true = 先关闭设备选择弹窗再提示（snackbar 属 Activity 窗口，
     *   弹窗开着时必被盖住——见 pickerNotice 注释）。
     */
    private fun setTarget(
        device: BluetoothDevice,
        name: String,
        closePicker: Boolean = false,
    ) {
        if (closePicker) targetPicker?.dismiss()
        val previous = TargetDevicePrefs.get(this)
        TargetDevicePrefs.set(this, TargetDevicePrefs.Target(device.address, name))
        // 与伴生关联严格绑定同一目标：换车机时旧关联会被 sync 解除。
        CarCompanionWake.sync(this)
        renderCompanionNote()
        log(
            "TARGET: 目标车机已设为「$name」(${device.address})" +
                "——出站只连该设备、入站拒绝其它设备" +
                if (previous != null && previous.address != device.address) {
                    "（原目标「${previous.name}」）"
                } else {
                    ""
                },
        )
        snack("目标已设为「$name」——只向该设备发请求")
        updateReadyRow()
    }

    /** 停掉扫描并注销监听（弹窗关闭/重扫时调用）。 */
    private fun stopTargetScan() {
        stopDiscoveryOnly()
        targetPickerReceiver?.let {
            runCatching { unregisterReceiver(it) }
            targetPickerReceiver = null
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun stopDiscoveryOnly() {
        // 调用点均已先确认 BLUETOOTH_SCAN 已授予（扫描流程入口），且此处整体捕获异常
        try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                .adapter
                ?.cancelDiscovery()
        } catch (_: Exception) {
        }
    }

    private fun bondedDevices(): List<BluetoothDevice> =
        try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                .adapter
                ?.bondedDevices
                ?.toList()
                .orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }

    /** 设备展示名（无名称时退回地址）；读名需要 BLUETOOTH_CONNECT，异常时用地址。 */
    private fun deviceDisplayName(device: BluetoothDevice): String =
        try {
            device.name?.takeIf { it.isNotBlank() } ?: device.address
        } catch (_: SecurityException) {
            try {
                device.address
            } catch (_: SecurityException) {
                "未知设备"
            }
        }

    /** 设备营销名（ro.product.marketname），取不到时退回 Build.MODEL。 */
    private fun deviceName(): String = DeviceIdentity.marketingName() ?: Build.MODEL

    /** 副标题只显示设备名（原来的 Shizuku 状态已随依赖移除）。 */
    private fun updateDeviceSubtitle() {
        val text = deviceName()
        if (deviceSubtitle.text != text) deviceSubtitle.text = text
    }

    // ==================== 通用 UI 工具 ====================

    /**
     * 开发者入口：「测试台接收端」（PC 上的 mock 接收端直连）默认隐藏，连点标题 10 次才出现。
     *
     * 为什么要藏（用户 2026-11-14 要求）：那一行填的是 `IP:端口`，误填会顶掉正常车机连接，
     * 而且普通使用时完全用不上。藏起来之后，正常路径上少一个会让人填错的输入框。
     *
     * 「连续」= 相邻两次点击间隔 < 1.5 秒，超时重新计数；解锁状态持久化（[DevModePrefs]），
     * 再连点 10 次可隐藏回去。
     */
    private fun setupDevUnlock() {
        val row = findViewById<android.view.View>(R.id.rowMockSink) ?: return
        val title = findViewById<android.view.View>(R.id.titleBrand) ?: return
        // 2026-11-29：三个实验开关默认开后，入口按测试台方式隐藏，共用同一套解锁态。
        // 用反射-free 的显式列表，省得新增一项忘了加。
        val hiddenRows =
            listOf(
                R.id.rowMockSink,
                R.id.rowArtworkProtocolV2,
                R.id.divArtworkProtocolV2,
                R.id.rowAirplayTransportEnhanced,
                R.id.divAirplayTransportEnhanced,
                R.id.rowAirplayTunnelKeepAlive,
                R.id.divAirplayTunnelKeepAlive,
                R.id.divAudioFirstTop,
                R.id.rowAudioFirst,
                R.id.divAudioFirstBottom,
                R.id.rowKnobHardKey,
                R.id.rowKnobDirection,
            ).mapNotNull { findViewById<android.view.View>(it) }

        fun setVisible(show: Boolean) {
            val visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE
            hiddenRows.forEach { it.visibility = visibility }
            DevModePrefs.setEnabled(this, show)
        }
        setVisible(DevModePrefs.enabled(this))
        val requiredTaps = 10
        val tapWindowMillis = 1_500L
        var taps = 0
        var lastTapAt = 0L
        title.setOnClickListener {
            val now = android.os.SystemClock.uptimeMillis()
            taps = if (now - lastTapAt > tapWindowMillis) 1 else taps + 1
            lastTapAt = now
            if (taps < requiredTaps) return@setOnClickListener
            taps = 0
            val show = row.visibility != android.view.View.VISIBLE
            setVisible(show)
            log("DEV: 开发者入口已${if (show) "显示" else "隐藏"}（连点标题 $requiredTaps 次切换）")
        }
    }

    private fun log(message: String) {
        // 写入进程级缓冲（logcat + 文件 + 挂屏渲染均由 SessionController 统一处理）
        SessionController.appendLog(message)
    }

    /**
     * 导出日志到「下载/CarPToCarL/」并弹窗告知位置。
     */
    private fun exportLogFile(scope: LogExporter.Scope = LogExporter.Scope.CURRENT_SESSION) {
        snack(if (scope == LogExporter.Scope.ALL) "正在导出全部日志…" else "正在导出本次启动的日志…")
        val fallback = SessionController.logText()
        Bg.run("export-log") {
            val result = LogExporter.export(applicationContext, fallback, scope)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result == null) {
                    snack("导出失败——请检查存储空间后重试", 4_000L)
                    return@runOnUiThread
                }
                log("日志已导出（${scope.label}）: ${result.displayPath}（${result.bytes} 字节）")
                val scopeNote =
                    if (scope == LogExporter.Scope.CURRENT_SESSION) {
                        "仅含本次 App 启动之后的日志。需要更早的历史，请长按导出按钮。"
                    } else {
                        "包含历史日志（文件上限 2MB，超出时只保留最近一段）。"
                    }
                DarkMessageDialog.show(
                    this,
                    title = "日志已导出",
                    message =
                        "文件位置：\n${result.displayPath}\n\n" +
                            "大小：${formatBytes(result.bytes)}\n$scopeNote\n\n" +
                            "可在「文件管理 → 下载 → CarPToCarL」中找到，也可直接分享给开发者排查问题。",
                    actions =
                        listOf(
                            DarkMessageDialog.Action("打开文件", DarkMessageDialog.Emphasis.PRIMARY) {
                                openExportedFile(result.uri, result.displayPath)
                            },
                            DarkMessageDialog.Action("打开文件夹") {
                                openExportFolder(result.displayPath)
                            },
                            DarkMessageDialog.Action("分享文件") {
                                shareExportedFile(result.uri)
                            },
                            DarkMessageDialog.Action("关闭", onClick = {}),
                        ),
                )
            }
        }
    }

    /** 人类可读大小：<1KB 显示字节（整数除法会显示成误导性的「0 KB」）。 */
    private fun formatBytes(bytes: Long): String =
        when {
            bytes < 1024 -> "$bytes 字节"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
        }

    /**
     * 打开系统文件管理器并定位到导出目录（DocumentsUI 的 document URI 可直达子目录）。
     *
     * 为什么优先**显式组件**：荣耀 ROM 的隐式 ACTION_VIEW + directory 会被 resolver
     * 乱匹配（2026-10-18 实测弹出了「网易云音乐」默认项）；同一条 intent 用
     * `am start` 却正确落到 DocumentsUI。显式指定 FilesActivity 可跳过 resolver，
     * 失败再逐级回退（别的 ROM 组件名可能不同 → 隐式 → 外部存储根 → 文字指引）。
     */
    private fun openExportFolder(displayPath: String) {
        val folder = displayPath.substringBeforeLast('/')
        val relative = folder.removePrefix("/storage/emulated/0/")
        val dirUri =
            Uri.parse(
                "content://com.android.externalstorage.documents/document/" +
                    "primary%3A" + Uri.encode(relative).replace("/", "%2F"),
            )
        val explicit =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(dirUri, "vnd.android.document/directory")
                component =
                    android.content.ComponentName(
                        "com.android.documentsui",
                        "com.android.documentsui.files.FilesActivity",
                    )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        val implicit =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(dirUri, "vnd.android.document/directory")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        val storageRoot =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                    "vnd.android.document/directory",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        for (intent in listOf(explicit, implicit, storageRoot)) {
            if (runCatching { startActivity(intent) }.isSuccess) {
                if (intent !== explicit) snack("请按路径打开：$folder", 5_000L)
                return
            }
        }
        snack("请到「文件管理 → 下载 → CarPToCarL」查看", 5_000L)
    }

    /** 用系统默认应用打开（多数 ROM 会落到文件管理器 / 文本查看器预览）。 */
    private fun openExportedFile(
        uri: Uri,
        displayPath: String,
    ) {
        val view =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/plain")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        if (runCatching { startActivity(view) }.isSuccess) return
        // 无文本查看器时退到「文件管理器」：DocumentsUI 的内部存储根（用户按路径进 下载/CarPToCarL）
        val storageRoot =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                    "vnd.android.document/root",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        if (runCatching { startActivity(storageRoot) }.isSuccess) {
            snack("请按路径打开：$displayPath", 5_000L)
            return
        }
        snack("没有可打开文件的应用——请到文件管理器中按上述路径查找", 5_000L)
    }

    /** 分享日志文件（微信/QQ/邮件等），内容 URI 带临时读权限。 */
    private fun shareExportedFile(uri: Uri) {
        val send =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        runCatching { startActivity(Intent.createChooser(send, "分享日志文件")) }
            .onFailure { snack("没有可分享的应用") }
    }

    private fun updateLogBottomButton() {
        findViewById<ImageView>(R.id.btnLogBottom)?.visibility =
            if (consoleAtBottom()) View.INVISIBLE else View.VISIBLE
    }

    /** 日志内容最大滚动偏移。 */
    private fun consoleMaxScroll(): Int {
        val layout = logText.layout ?: return 0
        return (
            layout.getLineBottom(layout.lineCount - 1) +
                logText.paddingBottom - logText.height
        ).coerceAtLeast(0)
    }

    /** 是否已在底部（40px 容差：吸收行高舍入，避免永远差几像素判不到底）。 */
    private fun consoleAtBottom(): Boolean = consoleMaxScroll() - logText.scrollY <= 40

    private fun scrollConsoleToBottom() {
        // +16px 过冲补齐舍入差（控制台深色底，过冲不可见；View 不钳制但视觉无感）
        logText.scrollTo(0, consoleMaxScroll() + 16)
        logText.post { updateLogBottomButton() }
    }

    private fun renderConsole(text: String) {
        // 改文本前已在底部（或用户上翻阅读中）：决定本次是否自动跟底
        val follow = consoleAtBottom()
        logText.text =
            if (SessionController.logEnabled) text else "日志采集已关闭（打开「监听日志」开关恢复）"
        logText.post {
            if (follow) scrollConsoleToBottom() else updateLogBottomButton()
        }
    }

    /**
     * 增量追加一行日志（SessionController 逐行直送；此前每行全量 toString + setText
     * 整段文本，高频日志下 UI/GC 双重放大）。超限时从进程缓冲全量对账一次完成裁剪。
     */
    private fun appendConsole(line: String) {
        val follow = consoleAtBottom()
        if (logText.text.length > 44_000) {
            renderConsole(SessionController.logText())
            return
        }
        logText.append(line)
        logText.post {
            if (follow) scrollConsoleToBottom() else updateLogBottomButton()
        }
    }

    /**
     * 高德数据源自检。
     *
     * 存在的唯一理由：这套数据源的三种失败（没装高德 / 被厂商拦 bindService /
     * 装了但没开始导航）在用户眼里长得一模一样——"没反应"。这里把结论摊开，
     * 每秒刷新一次，用户在高德里点「开始导航」时能当场看到帧数动起来。
     */
    private fun showAmapDiagnoseDialog(context: Context) {
        val padH = (20 * resources.displayMetrics.density).toInt()
        val padV = (12 * resources.displayMetrics.density).toInt()
        val body =
            TextView(context).apply {
                textSize = 13f
                setPadding(padH, padV, padH, padV / 2)
                setTextIsSelectable(true)
            }

        fun refresh() {
            body.text = AmapNaviSource.diagnose()
        }
        refresh()
        val dialog =
            AlertDialog
                .Builder(context)
                .setTitle("高德数据源自检")
                .setView(body)
                .setPositiveButton("关闭", null)
                .setNeutralButton("启用并检测") { _, _ ->
                    DisplayPrefs.setAmapNaviSource(context, true)
                    AmapNaviSource.setEnabled(context, true)
                    refresh()
                }.create()
        dialog.show()
        // 每秒刷新；对话框一关就停，不留跑不停的 Runnable。
        val tick =
            object : Runnable {
                override fun run() {
                    if (!dialog.isShowing) return
                    refresh()
                    mainHandler.postDelayed(this, 1_000L)
                }
            }
        mainHandler.postDelayed(tick, 1_000L)
        dialog.setOnDismissListener { mainHandler.removeCallbacks(tick) }
    }

    private var snackRunnable: Runnable? = null

    /** 自绘 M3 Snackbar（底部反色胶囊，替代 Toast）。 */
    private fun snack(
        message: String,
        durationMs: Long = 2_400L,
    ) {
        snackbar.text = message
        snackbar.visibility = View.VISIBLE
        snackbar.translationY = snackbar.height + 60f
        snackbar
            .animate()
            .translationY(0f)
            .setDuration(260L)
            .start()
        snackRunnable?.let { mainHandler.removeCallbacks(it) }
        snackRunnable =
            Runnable {
                snackbar
                    .animate()
                    .translationY(snackbar.height + 60f)
                    .setDuration(260L)
                    .withEndAction { snackbar.visibility = View.GONE }
                    .start()
            }.also { mainHandler.postDelayed(it, durationMs) }
    }

    /** 打开系统关联确认对话框。API 34 上该调用已标记 deprecated，但本仓库仍用传统
     * onActivityResult 收口，保持一致；Activity Result API 不接 IntentSender 之外的额外状态。 */
    @Suppress("DEPRECATION")
    private fun launchCompanionConsent(sender: android.content.IntentSender) {
        startIntentSenderForResult(
            sender,
            CarCompanionWake.REQUEST_ASSOCIATION,
            null,
            0,
            0,
            0,
            null,
        )
    }

    /** 系统伴生设备关联对话框返回（API 31/32 没有 onAssociationCreated 回调，靠这里收口）。 */
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != CarCompanionWake.REQUEST_ASSOCIATION) return
        CarCompanionWake.onAssociationResult(
            this,
            result = { message ->
                mainHandler.post {
                    renderCompanionNote()
                    snack(message)
                    log("COMPANION: $message")
                }
            },
        )
    }

    /** 伴生关联状态文案：只有「已关联 + 自动启动开」才真正生效。 */
    private fun renderCompanionNote() {
        findViewById<TextView>(R.id.companionNote)?.text = CarCompanionWake.status(this)
    }

    /**
     * App 已在后台/前台时又被「靠近车机」拉起（singleTask + SINGLE_TOP）：
     * 不重建界面，只重新武装一次自动连接。已在连接或已连上时 [maybeAutoConnect] 自己会跳过。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 已在运行被拉到前台：也算「界面到位」，同样撤掉被拦提示
        AppUiPresence.markBroughtUp()
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(CarApproachReceiver.BLOCKED_NOTIFICATION_ID)
        }
        if (!intent.getBooleanExtra(EXTRA_CAR_APPROACH, false)) return
        intent.removeExtra(EXTRA_CAR_APPROACH)
        if (isFinishing || isDestroyed) return
        autoConnectRequested = true
        // App 已在后台运行过：启动自检那一轮早就跑完，不必再为它让路。
        // 只留一个极短延迟，让 onResume 先把窗口恢复到前台（权限弹窗需要已恢复的 Activity）。
        mainHandler.postDelayed({ maybeAutoConnect() }, 150L)
    }

    override fun onResume() {
        super.onResume()
        aaSettings?.refresh()
        // 验证台标志可能在 Application.onCreate 之后才写入（脚本/外部入口竞态），
        // 每次回前台再消费一次；没标志时零副作用，已监听也不会重复 bind。
        (application as? SenderApp)?.consumeStartAapTcpFlag()
        // 界面在前台 = 用户正看着：车机远离 30 秒后的收摊要让路（别把正在看的界面掐掉）
        AppUiPresence.markResumed()
        mainHandler.post(heroTick)
        // 从系统设置/别的界面回来：门禁提示与按钮状态重新对一次（地址可能已补填）
        refreshMacGate()
        // 体检摘要跟着状态走（权限/蓝牙/WiFi 可能在别处被改过）：与日志同一份结论
        refreshPreflight()
        // 从系统设置（电池优化/悬浮窗/伴生设备列表）回来时重对一次观察状态；
        // 未关联时 sync 是空操作，不会弹任何系统对话框。
        if (CarApproachPrefs.enabled(this) && CarCompanionWake.isAssociated(this)) {
            CarCompanionWake.sync(this)
        }
        renderCompanionNote()
        // 界面可见 = Android 14 对 microphone 类型前台服务最宽松的窗口：会话在跑就趁机补齐。
        // 车机主动连入（兼容模式挂机监听转正式会话）不会经过 connect() 的启动点，
        // 缺了这个服务时进程一退后台，录音就被系统换成全 0——语音键「有时候失灵」。
        if (SessionController.isSessionRunning() || SessionController.sessionStarting) {
            SessionController.ensureForegroundService(this, "界面可见")
        }
        // 旋转/重建后尚未接受：用原截止时刻续弹（不重新等 10 秒）
        if (needsDisclaimerAtLaunch(
                DisclaimerPrefs.acceptedVersion(this),
                DisclaimerPrefs.CURRENT_VERSION,
            ) &&
            activeDisclaimer?.isShowing != true
        ) {
            showDisclaimer(requireAcceptance = true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_DISCLAIMER_DEADLINE, disclaimerDeadlineAt)
    }

    /**
     * 旋转（已声明 configChanges，Activity 不重建）：视图与所有内存状态原样保留。
     * 需要处理两件事：
     * 1. **内容区切成双栏**——横屏屏高只有 ~300dp，英雄卡单独就占满整屏，
     *    其余内容全被挤到屏幕外（用户实测「要滑动才能看到」）；
     * 2. **重算弹窗窗口**——它们按旧方向的屏宽算过（92%），不重算会只占中间一半。
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isFinishing || isDestroyed) return
        applyContentLayout(landscape = newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        PanelWindow.resizeShowing(this)
        // 目标车机弹窗不走 DarkMessageDialog，单独重算
        targetPicker?.window?.let {
            val width = (resources.displayMetrics.widthPixels * PanelWindow.WIDTH_FRACTION).toInt()
            it.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    /**
     * 内容区排布：竖屏单列（英雄卡与详情同在一个 ScrollView）⇄
     * 横屏双栏（英雄卡**固定在左侧**，只有右侧详情列滚动）。
     *
     * 横屏为什么要把英雄卡移出 ScrollView：它和详情同属一个滚动容器时，
     * 滑右栏会把英雄卡一起带走（用户实测反馈）。移入 [contentArea] 后它是固定层，
     * 滚动只作用于 mainScroll；右侧内容通过 ScrollView 的左内边距让位。
     *
     * onCreate 也要调用一次——旋转不重建，但**以横屏启动**不会触发
     * onConfigurationChanged。
     */
    private fun applyContentLayout(landscape: Boolean) {
        val contentArea = findViewById<android.widget.FrameLayout>(R.id.contentArea)
        val scroll = findViewById<android.widget.ScrollView>(R.id.mainScroll)
        val row = findViewById<android.widget.LinearLayout>(R.id.contentRow)
        val hero = findViewById<android.widget.LinearLayout>(R.id.heroCard)
        val detail = findViewById<android.widget.LinearLayout>(R.id.detailColumn)
        val density = resources.displayMetrics.density
        val gap = (12 * density).toInt()
        // 横屏屏高只有 ~300dp：波形区 176→70dp、内边距 24/20→12dp，
        // 让「状态 + 副标题 + 启动连接」全部留在首屏。
        // 预算：顶部栏 ~60 + 波形 70 + 状态 40 + 副标题 20 + 18 间距 + 按钮 52 + 内边距 24 ≈ 284dp
        val waveHeight = ((if (landscape) 70 else 176) * density).toInt()
        for (id in intArrayOf(R.id.heroWaveFrame, R.id.signalWaves)) {
            findViewById<View>(id).layoutParams =
                findViewById<View>(id).layoutParams.apply { height = waveHeight }
        }
        val padTop = ((if (landscape) 12 else 24) * density).toInt()
        val padBottom = ((if (landscape) 12 else 20) * density).toInt()
        hero.setPadding(hero.paddingStart, padTop, hero.paddingEnd, padBottom)
        // 横屏波形框只有 70dp：圆盘同步缩到 44dp，让外圈轨道与弧线仍有空间
        // （圆盘 74dp 会把波形框撑满、弧线被完全挤出可视区，真机截图暴露）
        val plateSize = ((if (landscape) 44 else 74) * density).toInt()
        val carSize = ((if (landscape) 24 else 38) * density).toInt()
        findViewById<View>(R.id.hubPlate).layoutParams =
            findViewById<View>(R.id.hubPlate).layoutParams.apply {
                width = plateSize
                height = plateSize
            }
        findViewById<View>(R.id.hubCar).layoutParams =
            findViewById<View>(R.id.hubCar).layoutParams.apply {
                width = carSize
                height = carSize
            }
        // 横屏波形框只有 70dp：装不下 CARPLAY 标签，标签让位
        // （圆盘是视觉主体，品牌字在顶部标题里已有）
        findViewById<View>(R.id.hubCaption).visibility =
            if (landscape) View.GONE else View.VISIBLE

        row.orientation = android.widget.LinearLayout.VERTICAL
        if (landscape) {
            if (hero.parent === row) {
                row.removeView(hero)
                contentArea.addView(hero)
            }
            // 宽度用**屏幕宽减页面内边距**推算，不读 contentArea.width：
            // 旋转瞬间后者还是旧方向的测量值（竖屏 1168 → 英雄卡只有 537px，
            // 副标题被挤成三行，真机截图暴露）。
            val pagePadding =
                (16 * resources.displayMetrics.density * 2).toInt()
            val available =
                (resources.displayMetrics.widthPixels - pagePadding).coerceAtLeast(1)
            val heroWidth = (available * 0.46f).toInt().coerceAtLeast(1)
            // 高度必须 WRAP_CONTENT：FrameLayout 会把 MATCH_PARENT/WRAP 视作铺满，
            // 铺满会把按钮顶到卡片底缘、副标题挤成三行（真机截图暴露）
            hero.layoutParams =
                android.widget.FrameLayout
                    .LayoutParams(
                        heroWidth,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { gravity = android.view.Gravity.START or android.view.Gravity.TOP }
            // 右侧内容让出英雄卡宽度（含间距）：滚动条仍在屏幕右缘
            scroll.setPadding(heroWidth + gap, scroll.paddingTop, scroll.paddingEnd, scroll.paddingBottom)
            (detail.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
                width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                weight = 0f
            }
        } else {
            if (hero.parent === contentArea) {
                contentArea.removeView(hero)
                row.addView(
                    hero,
                    0,
                    android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            (hero.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
                width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                weight = 0f
                topMargin = gap
                marginEnd = 0
            }
            scroll.setPadding(0, scroll.paddingTop, scroll.paddingEnd, scroll.paddingBottom)
            (detail.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
                width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                weight = 0f
            }
        }
    }

    override fun onPause() {
        super.onPause()
        AppUiPresence.markPaused()
        mainHandler.removeCallbacks(heroTick)
    }

    override fun onDestroy() {
        super.onDestroy()
        aaSettings?.close()
        // 强制声明不得随 Activity 销毁残留窗口（旋转时 Activity 重建，onResume 会续弹）
        runCatching { activeDisclaimer?.dismiss() }
        activeDisclaimer = null
        // 蓝牙扫描/配对监听随界面销毁收尾：Activity 退出后不再需要（也避免广播泄漏）
        runCatching { stopTargetScan() }
        targetPicker = null
        // 只解绑"挂屏"，不动会话——连接由前台服务保活、对象归 SessionController 持有；
        // 显式断开请用「断开连接」按钮（任意实例都能断到真管线）。
        if (SessionController.logListener === logListener) SessionController.logListener = null
        if (SessionController.uiHintSink === uiHintSinkRef) SessionController.uiHintSink = null
        SessionController.dialogSink = null
        if (SessionController.ssidSink === ssidSink) SessionController.ssidSink = null
    }
}
