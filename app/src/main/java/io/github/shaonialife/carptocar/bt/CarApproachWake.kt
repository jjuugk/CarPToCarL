package io.github.shaonialife.carptocar.bt

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.shaonialife.carptocar.EXTRA_CAR_APPROACH
import io.github.shaonialife.carptocar.MainActivity
import io.github.shaonialife.carptocar.carplay.SessionController
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.util.Bg
import io.github.shaonialife.carptocar.util.DebugFileLog

/**
 * 「车机靠近 → 拉起 App」的统一入口（2026-11-30）。
 *
 * 以前只有系统 ACL 广播一条路；现在系统伴生设备 presence 也走同一条路。两条通道
 * 必须在**同一个**判定与去重点收口，否则车机连上时几乎同时到达的两个信号会把 App
 * 连拉两次（90 秒节流形同虚设，静默模式还会弹两次界面）。
 *
 * ## 为什么两条路都只拉界面，不在后台直接建链
 *
 * 1.2.2 实车结论：后台直连时 RFCOMM/iAP2 握手能过，但 CarLife 劫持（7240）、
 * 编码器、MediaProjection 授权、启动自检都挂在 Activity 上，车机端收不到任何数据。
 * 伴生设备带来的 FGS 后台启动豁免只能抬高进程优先级，不能替代这一条完整链路。
 * 所以 [CarCompanionWake] 的 `onDeviceAppeared` 也必须回到这里，走
 * `MainActivity + EXTRA_CAR_APPROACH → maybeAutoConnect()`。
 *
 * ## 组件启停
 *
 * [syncComponentEnabled] 把「靠近车机自动启动」开关落到清单组件上：关掉后系统连
 * 广播都不会投递给本应用。ACL_DISCONNECTED 刻意**不**放进来——它是 30 秒收摊的
 * 唯一触发源，必须常驻（见 [CarAclDisconnectReceiver]）。
 */
object CarApproachWake {
    /** 触发来源，仅用于日志区分；判定规则完全一致。 */
    enum class Source(
        val label: String,
    ) {
        ACL("蓝牙 ACL 广播"),
        COMPANION("系统伴生设备"),
    }

    const val BLOCKED_CHANNEL_ID = "carplay_approach"

    /** 「被系统拦下」提示的通知 id（App 起来后会主动撤掉它）。 */
    const val BLOCKED_NOTIFICATION_ID = 2

    /**
     * 一次「车机出现」信号的统一处理。
     *
     * **必须同步**（2026-12-02）：判定读 `lastTriggerAt` 与 [CarApproachPrefs.markTriggered]
     * 占坑之间是非原子的。主通道（伴生，系统线程）与兜底通道（ACL，Bg 线程）可能并发到达；
     * 不同步会让两者都读到「未触发」而各拉一次界面。`@Synchronized` 把判定+占坑变成临界区，
     * 第二个进来的必然看到第一个写下的节流窗口，被 THROTTLED 挡掉。
     *
     * @param address 事件里的设备 MAC；伴生回调给的地址与 ACL 广播同格式，大小写不敏感。
     */
    @Synchronized
    fun onCarAppeared(
        context: Context,
        address: String?,
        source: Source,
    ) {
        // 「靠近车机」是 CarPlay/iAP2 的发现链路；AA 由 AapLinkManager 自己管连接。
        if (LinkRouter.current != LinkProtocol.CARPLAY) {
            DebugFileLog.append(context, "APPROACH: 当前协议=${LinkRouter.current.prefKey}，跳过 CarPlay 靠近唤醒")
            return
        }
        val target = TargetDevicePrefs.get(context) ?: return
        // 真正有会话 ≠ 正在重试：`isSessionRunning()` 包含「蓝牙客户端线程在跑」，
        // 而那个线程会一路退避重试，拿它当「已有会话」会永久挡掉靠近唤醒。
        val established = SessionController.isSessionEstablished()
        val retrying =
            !established &&
                (SessionController.isSessionRunning() || SessionController.sessionStarting)
        val decision =
            CarApproachPolicy.onAclConnected(
                eventAddress = address,
                targetAddress = target.address,
                enabled = CarApproachPrefs.enabled(context),
                sessionRunning = established,
                suppressed = CarApproachPrefs.suppressed(context),
                lastTriggerAt = CarApproachPrefs.lastTriggerAt(context),
                now = System.currentTimeMillis(),
                retrying = retrying,
            )
        when (decision) {
            CarApproachPolicy.Decision.TRIGGER -> {
                // 先占住节流窗口再拉界面：两条通道并发到达时，第二个会被 THROTTLED 挡掉。
                CarApproachPrefs.markTriggered(context)
                val launched = launchApp(context)
                DebugFileLog.append(
                    context,
                    "APPROACH: ${source.label}检测到目标车机「${target.name}」靠近——" +
                        if (launched) {
                            "已拉起 App，交给前台自动发起连接"
                        } else {
                            "拉起 App 被系统拒绝（需允许本应用「自启动/后台弹界面」）"
                        },
                )
            }

            CarApproachPolicy.Decision.RETRYING -> {
                DebugFileLog.append(
                    context,
                    "APPROACH: ${source.label}检测到目标车机，但本机还停在上一轮重试里（尚未建链）" +
                        "——不重复拉起界面，改为提前催一轮重连",
                )
                SessionController.requestImmediateRetry("${source.label}靠近")
            }

            CarApproachPolicy.Decision.SESSION_RUNNING, CarApproachPolicy.Decision.SUPPRESSED -> {
                DebugFileLog.append(
                    context,
                    "APPROACH: ${source.label}检测到目标车机，但" +
                        (if (decision == CarApproachPolicy.Decision.SESSION_RUNNING) "已有会话" else "刚手动断开过") +
                        "——跳过本次自动启动",
                )
            }

            CarApproachPolicy.Decision.THROTTLED -> {
                // 兜底被挡也要留痕：确认「伴生先到、ACL 让位」确实发生，而不是两条路都没来。
                DebugFileLog.append(
                    context,
                    "APPROACH: ${source.label}检测到目标车机，但 90 秒内已触发过" +
                        "（多半是伴生主通道先到）——本次让位，不重复拉起",
                )
            }

            CarApproachPolicy.Decision.DISABLED,
            CarApproachPolicy.Decision.NO_TARGET,
            CarApproachPolicy.Decision.NOT_TARGET,
            -> Unit
        }
    }

    /** 把自动启动开关同步到 ACL_CONNECTED 接收器的清单组件状态。 */
    fun syncComponentEnabled(context: Context) {
        val enabled = CarApproachPrefs.enabled(context)
        val state =
            if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, CarApproachReceiver::class.java),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }.onFailure {
            DebugFileLog.append(
                context,
                "APPROACH: 同步自动启动组件状态失败（${it.javaClass.simpleName}）——仍按偏好内的软开关判定",
            )
        }
    }

    /** 读 ACL 广播里的设备地址；缺 BLUETOOTH_CONNECT（Android 12+）时只留一行线索。 */
    fun addressOf(
        context: Context,
        intent: Intent,
    ): String? =
        runCatching { deviceOf(intent)?.address }.getOrElse { error ->
            if (error is SecurityException) {
                DebugFileLog.append(context, "APPROACH: 缺少蓝牙权限，无法识别靠近/离开的车机（请在 App 内授权）")
            }
            null
        }

    @Suppress("DEPRECATION")
    private fun deviceOf(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    /**
     * 把 App 带到前台。带 [EXTRA_CAR_APPROACH]，界面侧据此重新武装自动连接；
     * Activity 已在后台时走 `onNewIntent`，不重建界面。
     *
     * @return true = 已成功把启动请求交给系统；false = 被后台启动限制拦下
     */
    private fun launchApp(context: Context): Boolean {
        // 后台启动界面的豁免之一就是「持有显示在其他应用上层」——没有它，MagicOS 会
        // 静默拦掉这次启动（不抛异常、界面不出现）。这里先留一条线索，事后看日志能一眼定因。
        if (!android.provider.Settings.canDrawOverlays(context)) {
            DebugFileLog.append(
                context,
                "APPROACH: 未授予「显示在其他应用上层」——系统可能拒绝后台打开界面（静默，不报错）",
            )
        }
        val launchedAt = System.currentTimeMillis()
        val launch =
            Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
                putExtra(EXTRA_CAR_APPROACH, true)
            }
        val ok =
            runCatching { context.startActivity(launch) }
                .onFailure {
                    DebugFileLog.append(
                        context,
                        "APPROACH: 后台拉起 App 被系统拒绝（${it.javaClass.simpleName}）——请允许本应用「自启动/后台弹界面」",
                    )
                }.isSuccess
        if (ok) verifyBroughtUp(context, launchedAt)
        return ok
    }

    /**
     * 核对「拉起是否真的生效」。系统拦后台启动是**静默**的：不抛异常，界面就是不出现。
     * 3.5 秒后比对 AppUiPresence 的盖章，没盖就发一条通知。
     */
    private fun verifyBroughtUp(
        context: Context,
        launchedAt: Long,
    ) {
        Bg.run("approach-verify") {
            Thread.sleep(3_500L)
            if (AppUiPresence.lastBringUpAt >= launchedAt) return@run
            DebugFileLog.append(
                context,
                "APPROACH: 系统没有让 App 到前台（后台启动被拦）——已发通知提示授权",
            )
            runCatching { notifyLaunchBlocked(context) }
        }
    }

    private fun notifyLaunchBlocked(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // minSdk 31 >= O，通知通道可以直接创建（去掉旧代码里的冗余 SDK 判定）。
        manager.createNotificationChannel(
            NotificationChannel(
                BLOCKED_CHANNEL_ID,
                "靠近车机提示",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "系统拦下后台打开界面时的提示"
                setShowBadge(false)
                setSound(null, null)
            },
        )
        // 必须带 EXTRA_CAR_APPROACH：否则点通知只把界面打开，不会重新武装自动连接。
        val open =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_CAR_APPROACH, true)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val hint =
            "系统拒绝了「后台打开界面」，本次没能自动连上。请到 设置 → 应用 → 特殊访问权限 → " +
                "显示在其他应用上层，允许本应用；或点这里手动打开。"
        manager.notify(
            BLOCKED_NOTIFICATION_ID,
            NotificationCompat
                .Builder(context, BLOCKED_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("车机已靠近，但系统没让 App 到前台")
                .setContentText(hint)
                .setStyle(NotificationCompat.BigTextStyle().bigText(hint))
                .setContentIntent(open)
                .addAction(0, "打开界面", open)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .build(),
        )
    }
}
