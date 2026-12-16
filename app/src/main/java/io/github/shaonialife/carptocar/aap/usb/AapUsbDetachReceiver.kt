package io.github.shaonialife.carptocar.aap.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import io.github.shaonialife.carptocar.aap.AapProjectionService
import io.github.shaonialife.carptocar.aap.transport.UsbAccessoryTransport
import io.github.shaonialife.carptocar.bt.CarIdleGuard
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.util.DebugFileLog

/**
 * AA 有线链路拔出的收摊触发（2026-12-11）。
 *
 * ## 为什么需要它
 *
 * 「车机远离 30 秒收摊」原本只认蓝牙 ACL 断开。有线 AA 的投屏走 USB，蓝牙只是
 * 通话/配对通道，于是出现了两个错位：
 *  - 蓝牙掉线时 USB 还插着、画面还在跑 → 收摊误杀正在投屏的会话（App 像自己重启）；
 *  - USB 真拔了，蓝牙却可能还连着（人在车里）或早已断开（先熄火再拔线）→ 没人收摊。
 *
 * 所以 AA 有线把收摊触发换成「accessory 拔出」这一条真实信号：[CarAclDisconnectReceiver]
 * 在 AA 会话存活时不再排计时，改由这里排。计时仍交给 [CarIdleGuard]，判定条件不变
 * （车机蓝牙是否回连 / 是否还在推流 / 界面是否可见），因此「拔了线但还坐在车里看手机」
 * 不会被误杀。
 *
 * ## 为什么先停会话再排计时
 *
 * USB 一拔，AAP 会话已经死了（AOA fd 失效），留着只会让通知栏继续显示「已连接」。
 * 先停会话并撤掉前台服务，再交给 30 秒计时决定要不要退出进程；会话停掉后
 * [io.github.shaonialife.carptocar.carplay.SessionController.isStreaming] 立即为 false，
 * 计时到点就能按「确实没在推流」正常收摊。
 *
 * 拔出广播是系统保护广播，靠清单静态注册接收——进程已经被杀时也能被投递、重新拉起，
 * 与 ACL 系列接收器的可用性前提一致。
 */
class AapUsbDetachReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != UsbManager.ACTION_USB_ACCESSORY_DETACHED) return
        if (LinkRouter.current != LinkProtocol.AA) return
        @Suppress("DEPRECATION")
        val accessory = intent.getParcelableExtra<UsbAccessory>(UsbManager.EXTRA_ACCESSORY)
        // 不认识的 accessory（键盘、串口板等）与投屏无关，不能因为拔了个转接头就收摊。
        if (accessory != null && !UsbAccessoryTransport.isAndroidAuto(accessory)) return
        val name = accessory?.let { "${it.manufacturer}:${it.model}" } ?: "未知 accessory"
        DebugFileLog.append(
            context,
            "USB: AA accessory 已拔出（$name）——停止 AA 会话，30 秒后按「车机是否仍在」决定收摊",
        )
        runCatching { AapProjectionService.stop(context) }
            .onFailure {
                DebugFileLog.append(context, "USB: 拔出后停止 AA 会话异常（${it.javaClass.simpleName}），继续收尾")
            }
        CarIdleGuard.schedule(context)
    }
}
