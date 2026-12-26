package io.github.shaonialife.carptocar.bt

/**
 * 「车机走远了，该不该收摊」的判定（2026-10-30）。
 *
 * 抽成纯函数与 [CarApproachPolicy] 同源：真正触发靠系统 ACL 广播 + 延时闹钟，
 * 时序不可控；能测的只有「到点这一刻到底关不关」。
 *
 * 30 秒是刻意选的值：车机熄火/人下车时蓝牙会断，但**断一下又回连**很常见
 * （车机重启、HFP 重建、走到车尾信号弱）。等 30 秒就是给这段抖动留窗口——
 * 期间只要重新连上就取消计时，不会把正在恢复的会话误杀。
 *
 * ## 为什么判「在推流」而不是「会话在跑」
 *
 * `isSessionRunning()` 在「点过启动连接、蓝牙服务正监听等车机回连」时也一直是 true，
 * 可以持续好几分钟。拿它当阻断条件，收摊就永远不会触发（功能看起来完全没生效）。
 * 真正需要保护的是**画面正在车机上跑**：CarPlay 的镜像走 WiFi，蓝牙 ACL 只是
 * 控制/配对通道，蓝牙模块重启时画面可能还在——这种情况绝不能把进程掐掉。
 */
object CarIdlePolicy {
    /** 蓝牙断开后等这么久再收摊。 */
    const val IDLE_TIMEOUT_MILLIS = 30_000L

    /**
     * 非 [Verdict.CLOSE] 时的复查间隔（2026-11-30）。
     *
     * 旧实现「一次判定定终身」：闹钟到点时若在推流就 return，之后会话什么时候结束、
     * 画面什么时候停，都不会再有人启动收摊。实测日志里 10:12:13 判 STREAMING 后，
     * 10:15:07 车机结束会话，进程却一直跑到 10:19 导出。所以这里给出复查间隔，
     * 由 [CarIdleGuard] 重排闹钟，直到条件真的满足 CLOSE。
     */
    const val STREAMING_RECHECK_MILLIS = 10_000L
    const val UI_RECHECK_MILLIS = 30_000L
    const val CAR_WIFI_RECHECK_MILLIS = 20_000L
    const val RECOVERING_RECHECK_MILLIS = 15_000L

    enum class Verdict {
        /** 该关了：没链路、没画面、用户也没在看界面。 */
        CLOSE,

        /** 车机又连上了（30 秒内回连）——保留会话。 */
        STILL_CONNECTED,

        /** 蓝牙断了但画面还在送（镜像走 WiFi）——不杀，用户正在用。 */
        STREAMING,

        /** 蓝牙断了但手机仍连着车机热点——车机没走远（如车机热点重启后自恢复），不杀。 */
        CAR_WIFI,

        /** 用户仍要这场会话、自动重连仍在推进——30 秒窗口不够，不能退进程截断恢复。 */
        RECOVERING,

        /** 用户正开着界面在看（前台可见）——停在会话这一层，不关进程。 */
        UI_VISIBLE,
    }

    /**
     * @param aclConnected 目标车机的 ACL 链路当前是否连着（由广播维护，跨进程存活）
     * @param streaming 画面是否真的在往车机送
     * @param uiVisible 界面此刻是否在前台（用户正看着手机时不该把进程掐掉）
     * @param carWifiConnected 手机此刻是否仍连着已知车机热点（链路重启后蓝牙可能先断而热点自恢复）
     * @param recovering 会话意图仍在且未进入空闲监听/手动取消（自动重连中）
     */
    fun onIdleTimeout(
        aclConnected: Boolean,
        streaming: Boolean,
        uiVisible: Boolean,
        carWifiConnected: Boolean = false,
        recovering: Boolean = false,
    ): Verdict =
        when {
            aclConnected -> Verdict.STILL_CONNECTED
            streaming -> Verdict.STREAMING
            carWifiConnected -> Verdict.CAR_WIFI
            recovering -> Verdict.RECOVERING
            uiVisible -> Verdict.UI_VISIBLE
            else -> Verdict.CLOSE
        }

    /**
     * 该判定之后要过多久复查；null = 不需要重排闹钟。
     *
     * - [Verdict.STREAMING]：画面可能随时停（会话被对端结束），复查要快；
     * - [Verdict.UI_VISIBLE]：用户随时可能退出界面，30 秒复查足够且不打扰；
     * - [Verdict.STILL_CONNECTED]：回连后由 ACL_CONNECTED 路径接管计时，不在这里排；
     * - [Verdict.CLOSE]：马上就收摊了，没有下一次。
     */
    fun recheckDelayMillis(verdict: Verdict): Long? =
        when (verdict) {
            Verdict.STREAMING -> STREAMING_RECHECK_MILLIS
            Verdict.CAR_WIFI -> CAR_WIFI_RECHECK_MILLIS
            Verdict.RECOVERING -> RECOVERING_RECHECK_MILLIS
            Verdict.UI_VISIBLE -> UI_RECHECK_MILLIS
            Verdict.STILL_CONNECTED, Verdict.CLOSE -> null
        }
}
