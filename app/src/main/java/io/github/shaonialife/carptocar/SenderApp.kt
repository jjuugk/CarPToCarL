package io.github.shaonialife.carptocar

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import io.github.shaonialife.carptocar.aap.AaEffectiveSizeOption
import io.github.shaonialife.carptocar.aap.AaFocusRecoveryOption
import io.github.shaonialife.carptocar.aap.AaForce48kOption
import io.github.shaonialife.carptocar.aap.AaGuidanceIdleStopOption
import io.github.shaonialife.carptocar.aap.AaStartAfterFocusOption
import io.github.shaonialife.carptocar.aap.AapAppLog
import io.github.shaonialife.carptocar.bt.BluetoothStateReceiver
import io.github.shaonialife.carptocar.bt.BtAudioHoldOption
import io.github.shaonialife.carptocar.bt.BtHandoffDelayOption
import io.github.shaonialife.carptocar.bt.BtKeepConnectedOption
import io.github.shaonialife.carptocar.bt.CarApproachWake
import io.github.shaonialife.carptocar.bt.CarCompanionWake
import io.github.shaonialife.carptocar.bt.Iap2ResponderGate
import io.github.shaonialife.carptocar.carlife.CarGpsOption
import io.github.shaonialife.carptocar.carlife.CarLifeLyricChannelOption
import io.github.shaonialife.carptocar.carlife.CarLifeSource
import io.github.shaonialife.carptocar.carlife.VoiceKeyGesture
import io.github.shaonialife.carptocar.carplay.CarPlayConnection
import io.github.shaonialife.carptocar.carplay.SessionController
import io.github.shaonialife.carptocar.carplay.airplay.AudioFirstOption
import io.github.shaonialife.carptocar.carplay.airplay.FeatureTrimOption
import io.github.shaonialife.carptocar.carplay.airplay.WallClockTimingOption
import io.github.shaonialife.carptocar.carplay.iap2.MfiCertBytesOption
import io.github.shaonialife.carptocar.carplay.iap2.NavCardRefreshOption
import io.github.shaonialife.carptocar.carplay.media.audio.AudioCompatExperiment
import io.github.shaonialife.carptocar.carplay.media.audio.AudioQueueOption
import io.github.shaonialife.carptocar.input.KnobHardKeyOption
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.protocol.ProtocolPrefs
import io.github.shaonialife.carptocar.protocol.SourceRouter
import io.github.shaonialife.carptocar.session.VideoReadyGateOption
import io.github.shaonialife.carptocar.util.DebugFileLog
import io.github.shaonialife.carptocar.util.ScreenStateDiag
import io.github.shaonialife.carptocar.util.SessionTrace
import io.github.shaonialife.carptocar.video.FirstFramePolicy
import io.github.shaonialife.carptocar.video.VideoCanvasMode

/**
 * 进程级安全网：任一线程的未捕获异常只记录并让该线程结束，
 * 不再走默认处理器杀死整个进程（连接会话横跨多个后台线程，
 * 一个套接字异常不应毁掉全部链路与前台服务）。
 * 各线程自身仍应尽量用 try/catch 精确处理；这里是最后防线。
 */
class SenderApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 会话日志起点标记：日志文件跨进程累积（2MB 上限），导出默认只取本次启动
        // 之后的部分。必须在这里写（Application 是进程最早入口），晚于任何业务日志
        // 都会让它被算进「历史」。
        DebugFileLog.markSessionStart(this)
        AapAppLog.install(this)
        // 自动拉起的两条通道在进程启动时对齐偏好：ACL_CONNECTED 组件随开关启停，
        // 伴生设备的系统观察按「目标车机 + 开关」同步（未关联时是空操作）。
        // ACL_DISCONNECTED 刻意不在此列——30 秒收摊必须常驻。
        CarApproachWake.syncComponentEnabled(this)
        CarCompanionWake.sync(this)
        // VideoConfig 画布声明模式（车机画布 / 码流尺寸）——会话建立时读一次
        VideoCanvasMode.load(this)
        // 首帧策略（缓存关键帧立即起播 / 等引擎当期 IDR）——attach 时读一次
        FirstFramePolicy.load(this)
        // AA 视频 START 时机（默认开）：先拿投影焦点再 START。
        AaStartAfterFocusOption.load(this)
        // AA 下 CarLife 分辨率申请口径（默认按有效区）——边距为 0 的车机行为不变。
        AaEffectiveSizeOption.load(this)
        // AA 音频焦点兜底（默认开）：焦点回调每次读，启动时载入一次。
        AaFocusRecoveryOption.load(this)
        // AA 播报流按需 START / 静默 STOP（默认开）：建音频 sink 时读一次，下次连接生效。
        AaGuidanceIdleStopOption.load(this)
        // AA 申请 48k 直通（默认开）：建 CarLife 引擎会话时读一次，CarPlay 不受影响。
        AaForce48kOption.load(this)
        // 「使用车机 GPS」开关（默认开）——iAP2 收帧线程每秒会读，启动时载入一次即可
        CarGpsOption.load(this)
        // 方向盘语音键手势（默认开）：短按三次重启音频。按键线程每按一次都会读
        VoiceKeyGesture.load(this)
        // 旋钮原生硬键实验（默认关）+ 方向反转（默认开，这台车实测需反转）：
        // 会话收帧线程每格会读，启动时载入一次。漏了这行会让偏好重启后丢失、开关形同虚设。
        KnobHardKeyOption.load(this)
        // CarLife 歌词通道（默认关 = 8.6.8 老通道；开 = 8.9.1 新通道）：建会话时读一次
        CarLifeLyricChannelOption.load(this)
        // 音频兼容实验（默认关，对所有车型生效）：拨档下次连接起效
        AudioCompatExperiment.load(this)
        // 音频队列治理（默认关，音频卡顿时可开启尝试）：建音频流时读一次
        AudioQueueOption.load(this)
        // 三项协议实验（都默认关）：
        //  - 视频真送达才算本轮连上（黑屏假成功时不再清零重连计数）
        //  - MFi 挑战长度按证书参数字节兜底（OID 识别不出时才用）
        //  - SETUP 特征位裁剪（去掉 7 项无实现的能力）
        VideoReadyGateOption.load(this)
        MfiCertBytesOption.load(this)
        FeatureTrimOption.load(this)
        // timesync 应答时钟域（默认关 = 单调时钟旧行为）：DiPlay 0.2.22 一放音乐就
        // 因绝对 NTP 解释把时钟拉飞，打开后 t2/t3 改填墙钟 NTP64。下次连接起效。
        WallClockTimingOption.load(this)
        // 奔驰 MBUX 的两条逃生开关（都默认关，保持原行为）：
        //  - 建链期不断开蓝牙音频配置文件（守卫会把 ACL 一起拽掉 → bond-loss）
        //  - 音频优先 · 只发一次 RECORD（补发 RECORD 会被同毫秒拆链）
        BtAudioHoldOption.load(this)
        BtHandoffDelayOption.load(this)
        BtKeepConnectedOption.load(this)
        // 蓝牙 iAP2 起步形态门控：默认原版发起方，仅确认奥迪 PPC 或原版连续失败 5 次才切响应方
        Iap2ResponderGate.load(this)
        AudioFirstOption.load(this)
        // 媒体卡片导航刷新的策略（间隔默认 3 秒 + 相同箭头图不换编号）：
        // 只在发帧时读当前值，改设置立即生效
        NavCardRefreshOption.load(this)
        // 连接协议路由（默认 CarPlay；AA 为 GPL 实验项）：先装偏好后端，再注册
        // CARPLAY 槽位的动态委托——它每次转发都读 SessionController 的当前 sender，
        // 与改动前「源直接持有 sender」逐字节一致。AA 协议实现在会话建立时另行注册。
        LinkRouter.installStore(ProtocolPrefs(this))
        CarPlayConnection.install()
        SourceRouter.install(CarLifeSource)
        // AA 协议槽位（GPL-3.0 实验项）：只注册 sink，不建会话；用户选中 AA 后由
        // AapLinkManager.connect() 注入 Transport 才真正启动会话。默认 CarPlay 下零影响。
        io.github.shaonialife.carptocar.aap.AapLinkManager
            .install(this)
        Log.i(TAG, "PROTOCOL: 路由装配完成 ${io.github.shaonialife.carptocar.protocol.LinkRouter.describe()}")
        // DHU ADB 隧道调试入口：见 [consumeStartAapTcpFlag]。
        consumeStartAapTcpFlag()
        // 完整会话报文录制（files/session_trace.log）：与上面的过程日志分开两份文件，
        // 原因见 SessionTrace 注释（报文量大会挤掉过程日志）。必须在业务起来之前 attach。
        SessionTrace.attach(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e(TAG, "未捕获异常（线程 ${thread.name}，已吞掉保进程）", throwable)
            // 不调用 previous：默认处理器会 killProcess 杀死整个 app
        }
        // 蓝牙适配器状态观测（2026-11-21 诊断）：验证「断 HFP/A2DP 会不会把部分手机的
        // 蓝牙栈带重启」。动态注册、随进程存活；只写文件日志，不改变任何连接行为。
        // 判读时与 BT-PROFILE / BT-GUARD / BT-C 的时间戳对齐。
        registerReceiver(
            BluetoothStateReceiver(),
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
        )
        // 息屏卡顿一次性诊断（2026-12-02）：日志此前完全没有屏幕状态，
        // 导致「锁屏 → 音乐卡一下」只能靠时间戳猜。动态注册、随进程存活；
        // 只写 DIAG 日志 + 更新 ScreenStateDiag，不改变任何连接/播放行为。
        IntentFilter()
            .apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }.also { filter ->
                registerReceiver(
                    object : BroadcastReceiver() {
                        override fun onReceive(
                            context: Context,
                            intent: Intent,
                        ) {
                            ScreenStateDiag.onScreenEvent(
                                context.applicationContext,
                                on = intent.action == Intent.ACTION_SCREEN_ON,
                            )
                        }
                    },
                    filter,
                )
            }
    }

    /**
     * DHU 验证台标志：adb 写入 `files/start_aap_tcp`（内容=端口）后启动/回到 App 即生效。
     *
     * 原来只在 [onCreate] 读，验证台脚本写标志时进程可能已经被其它入口拉起，
     * 结果标志残留、TCP server 没起来、DHU 报 `Waiting for phone`。
     * MainActivity.onResume 也调一次，冷启动/热回前台都能消费，且重复调用安全。
     */
    fun consumeStartAapTcpFlag() {
        runCatching {
            val flag = java.io.File(filesDir, "start_aap_tcp")
            if (!flag.exists()) return
            val port = flag.readText().trim().toIntOrNull() ?: 5277
            flag.delete()
            // 已经在监听说明上一次已消费，别再开第二个 ServerSocket。
            if (io.github.shaonialife.carptocar.aap.AapLinkManager
                    .tcpServerPort() != null
            ) {
                return
            }
            io.github.shaonialife.carptocar.aap.egress.ChannelOrchestrator.switchTo(
                this,
                io.github.shaonialife.carptocar.aap.egress.EgressChannel.CHANNEL_AAP,
            )
            // connectTcpServer 只做 bind + 起 accept 线程，主线程调用不会阻塞。
            io.github.shaonialife.carptocar.aap.AapLinkManager
                .connectTcpServer(port)
        }
    }

    companion object {
        private const val TAG = "CarPlaySender"
    }
}
