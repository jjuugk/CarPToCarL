package io.github.shaonialife.carptocar.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.shaonialife.carptocar.bt.CarIdleGuard
import io.github.shaonialife.carptocar.util.DebugFileLog

/**
 * 车机远离后的收摊闹钟（2026-10-30）。
 *
 * 刻意与系统 ACL 接收器分开：那些接收器必须 `exported="true"` 才收得到系统广播，
 * 也就意味着任何一个 App 都能给它发广播；而这个「结束会话 + 退进程」的动作用的是
 * 内部动作，放进去等于把关进程的权限开给全系统。这里 `exported="false"`，只有本应用
 * 自己的 PendingIntent 能投递进来。另外 ACL 拉起接收器随自动启动开关动态启停，
 * 收摊闹钟绝不能跟着一起被禁用。
 */
class CarIdleReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != CarIdleGuard.ACTION_IDLE_TIMEOUT) return
        // 可能是首次 30 秒计时，也可能是「暂不退出」后的 10/30 秒复查，文案不再写死 30 秒。
        DebugFileLog.append(context, "IDLE: 收摊检查到点，开始判定是否收摊")
        CarIdleGuard.onTimeout(context)
    }
}
