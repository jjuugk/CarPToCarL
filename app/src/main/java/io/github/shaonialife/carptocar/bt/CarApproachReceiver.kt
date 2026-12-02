package io.github.shaonialife.carptocar.bt

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.shaonialife.carptocar.util.Bg

/**
 * 靠近车机自动启动的**系统 ACL 入口**（2026-11-30 拆分后）。
 *
 * 本类现在只做一件事：把 `ACTION_ACL_CONNECTED` 的事件地址交给 [CarApproachWake]，
 * 由统一入口做判定、节流、拉界面与被拦兜底。另一条主通道「系统伴生设备 presence」
 * 也走同一个 [CarApproachWake]，两条路不会再各拉一次界面。
 *
 * **2026-12-02：ACL 明确降级为兜底通道**。仅当系统伴生设备已关联（主通道可能生效）时，
 * 才延迟 [ACL_FALLBACK_DELAY_MS] 让伴生 presence 先占节流窗口；**未关联时没有主通道可让，
 * ACL 立即触发**（避免白等 1.5 秒）。伴生关联了但回调丢失时，延迟后 ACL 照常兜底拉起。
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

        /**
         * ACL 兜底延迟（毫秒，2026-12-02）。
         *
         * 系统伴生设备 presence 是主通道，车机连上时它的回调通常几十~几百毫秒到达；
         * ACL 广播更早、更稳但优先级低。**只有伴生已关联时才延迟**，让伴生先占节流窗口：
         * - 伴生先到并占了 90 秒节流 → ACL 被 THROTTLED 挡掉（伴生胜出）；
         * - 伴生关联了但回调丢失 → ACL 延迟后照常触发（兜底生效）；
         * - 伴生未关联 → 不延迟，ACL 立即触发（没有主通道可让，不必白等）。
         *
         * 1.5 秒远小于 ANR 阈值，也小于用户对「靠近即亮屏」的体感上限。
         */
        const val ACL_FALLBACK_DELAY_MS = 1_500L
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val address = CarApproachWake.addressOf(context, intent)
        // 没有主通道可让时不必延迟——伴生未关联时 ACL 就是唯一入口，立即触发最跟手。
        if (!CarCompanionWake.isAssociated(context)) {
            CarApproachWake.onCarAppeared(
                context.applicationContext,
                address,
                CarApproachWake.Source.ACL,
            )
            return
        }
        // onReceive 一返回，本次广播投递即结束；延迟必须 goAsync 保活，
        // 否则进程可能在这 1.5 秒里被回收，兜底就丢了。
        val pending = goAsync()
        Bg.run("acl-fallback") {
            try {
                Thread.sleep(ACL_FALLBACK_DELAY_MS)
                CarApproachWake.onCarAppeared(
                    context.applicationContext,
                    address,
                    CarApproachWake.Source.ACL,
                )
            } catch (_: InterruptedException) {
                // 进程收摊打断延迟：直接放弃这次兜底，不强行拉起。
            } finally {
                // 必须 finish，否则系统认为广播一直没处理完（ANR）。
                pending.finish()
            }
        }
    }
}
