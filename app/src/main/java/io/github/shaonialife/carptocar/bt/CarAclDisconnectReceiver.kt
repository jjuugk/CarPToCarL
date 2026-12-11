package io.github.shaonialife.carptocar.bt

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.shaonialife.carptocar.aap.AapLinkManager
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.util.DebugFileLog

/**
 * 车机蓝牙链路断开的常驻接收器（2026-11-30 从 [CarApproachReceiver] 拆出）。
 *
 * 为什么要拆：自动启动开关现在会动态启停 [CarApproachReceiver] 的清单组件。
 * `ACL_DISCONNECTED` 是「远离 30 秒 → 结束会话、停服务、退进程」的**唯一**触发源，
 * 如果跟着开关一起被禁用，用户关掉自动拉起之后进程就再也不会收摊——既不省电，
 * 下次车机靠近时也还是会被系统拉起（只是在偏好层被软开关挡掉）。
 *
 * 所以本接收器始终导出、始终启用，只处理断开，不负责拉起界面。
 */
class CarAclDisconnectReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != BluetoothDevice.ACTION_ACL_DISCONNECTED) return
        onDisconnected(context, intent)
    }

    /**
     * 只认**目标车机**：耳机/手表每天都在断连，跟着它们起计时纯属打扰。
     * 30 秒的窗口留给「车机重启、信号抖动后自己回连」——回连时 ACL_CONNECTED
     * 会把这个计时撤掉，正在恢复的会话不会被误杀。
     */
    private fun onDisconnected(
        context: Context,
        intent: Intent,
    ) {
        val target = TargetDevicePrefs.get(context) ?: return
        val address = CarApproachWake.addressOf(context, intent) ?: return
        if (!address.equals(target.address, ignoreCase = true)) return
        // 先算出这一轮链路活了多久，再复位状态——顺序不能反。
        val upMillis = System.currentTimeMillis() - CarApproachPrefs.aclConnectedAt(context)
        val flapping = upMillis in 0 until CarApproachPolicy.ACL_FLAP_MILLIS
        CarApproachPrefs.setAclConnected(context, false)
        // ── AA 有线（USB AOA）：蓝牙断≠投屏断 ────────────────────────────────
        // 有线 AA 全程走 USB，蓝牙只承担通话/配对；车机怠速久、熄火前的蓝牙掉线
        // 与「画面还在车机上跑」完全无关。旧逻辑照样排 30 秒收摊，到点后按
        // 「没在推流 + 车机已远离」杀进程，表现为「一段时间后 App 自己重启」
        // （2026-12-11 日志：08:59:40 IDLE → 08:59:42 进程启动）。
        // 所以只要 AA 会话还在（RUNNING 或正在建链），蓝牙断开一律不收摊。
        // 收摊改由 USB 拔出（`AapUsbDetachReceiver` 收 `USB_ACCESSORY_DETACHED`）驱动；万一拔出广播没投递，
        // 会话已死时本接收器下次仍按旧逻辑排计时，不会漏收。
        val aaWired = aaLinkAlive()
        if (flapping) {
            if (aaWired) {
                DebugFileLog.append(
                    context,
                    "APPROACH: 车机蓝牙链路只维持了 ${upMillis.coerceAtLeast(0)}ms 就断开——按抖动处理" +
                        "（当前为 AA 有线会话，USB 链路仍在，不排收摊计时）",
                )
                return
            }
            // 抖动（连上不到 3 秒就断）既不是「人走远了」，也不是「重新靠近」。
            // 一加 15 / MBUX 实测：车机每 ~30 秒连一次、0.3~1.2 秒就断。
            // 这里只排计时，不动抑制与节流。
            CarIdleGuard.schedule(context)
            DebugFileLog.append(
                context,
                "APPROACH: 车机蓝牙链路只维持了 ${upMillis.coerceAtLeast(0)}ms 就断开——按抖动处理" +
                    "（不当成下车、不复位抑制与节流，收摊交给闹钟判定）",
            )
            return
        }
        if (CarApproachPrefs.suppressed(context) || CarApproachPrefs.lastTriggerAt(context) > 0L) {
            CarApproachPrefs.setSuppressed(context, false)
            CarApproachPrefs.markTriggered(context, 0L)
            DebugFileLog.append(context, "APPROACH: 车机蓝牙链路断开——已复位，下次靠近可再次自动启动")
        }
        if (aaWired) {
            DebugFileLog.append(
                context,
                "APPROACH: 车机蓝牙链路断开——当前 AA 有线会话仍在（USB 链路），不排 30 秒收摊计时；" +
                    "收摊改由 USB 拔出判定",
            )
            return
        }
        // 先排闹钟再写日志：日志是同步磁盘 IO，不该挡在「30 秒后能自愈」这件事前面。
        CarIdleGuard.schedule(context)
        DebugFileLog.append(
            context,
            "APPROACH: 车机蓝牙链路断开——30 秒内未回连将结束会话并退出进程（静默检测保留，下次靠近仍会拉起）",
        )
    }

    /**
     * AA 会话此刻是否还在（RUNNING，或正在建链/等车机连入）。
     *
     * AA 有线模式下「蓝牙断了但 USB 还插着」是常态，这时收摊判定必须让位给 USB 拔出；
     * 协议不是 AA 时恒为 false，CarPlay 行为不变。
     */
    private fun aaLinkAlive(): Boolean =
        LinkRouter.current == LinkProtocol.AA && AapLinkManager.isActive()
}
