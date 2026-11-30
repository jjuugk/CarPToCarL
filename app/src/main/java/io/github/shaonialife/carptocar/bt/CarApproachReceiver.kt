package io.github.shaonialife.carptocar.bt

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 靠近车机自动启动的**系统 ACL 入口**（2026-11-30 拆分后）。
 *
 * 本类现在只做一件事：把 `ACTION_ACL_CONNECTED` 的事件地址交给 [CarApproachWake]，
 * 由统一入口做判定、节流、拉界面与被拦兜底。另一条主通道「系统伴生设备 presence」
 * 也走同一个 [CarApproachWake]，两条路不会再各拉一次界面。
 *
 * 仍保持清单静态注册：App 没打开、进程没起来也能收到（系统投递时拉起进程），
 * 不扫描、不轮询、无常驻服务、无常驻通知。
 *
 * `exported` 必须为 true：ACL_* 由系统蓝牙栈（独立进程）投递，exported="false"
 * 只放行同 uid 广播，车机连上来时那条广播会被直接丢掉。该 action 属
 * protected-broadcast，第三方应用无法伪造。
 *
 * 2026-11-30 起本组件随「靠近车机自动启动」开关动态启停（见
 * [CarApproachWake.syncComponentEnabled]）；`ACL_DISCONNECTED` 已拆到
 * [CarAclDisconnectReceiver] 常驻接收——那是 30 秒收摊的触发源，不能跟着开关停掉。
 */
class CarApproachReceiver : BroadcastReceiver() {
    companion object {
        /** 兼容旧引用（MainActivity / CarIdleGuard）；通知本体在 [CarApproachWake]。 */
        const val BLOCKED_NOTIFICATION_ID = CarApproachWake.BLOCKED_NOTIFICATION_ID
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        CarApproachWake.onCarAppeared(
            context,
            CarApproachWake.addressOf(context, intent),
            CarApproachWake.Source.ACL,
        )
    }
}
