package io.github.shaonialife.carptocar.carplay.airplay

import android.content.Context

/**
 * 「对时应答用绝对墙钟 NTP64」开关（实验，**默认关**）。
 *
 * 关 = 旧行为：`TimingServer` 的 timesync 应答 t2/t3 填 `System.nanoTime()` 打包的
 * 开机单调时长，逐字节不变。
 *
 * 开 = t2/t3 填 `System.currentTimeMillis()` 换算的 1900 纪元 NTP64（真实 iPhone 的
 * 语义）。DiPlay 0.2.22 的 `NtpClock` 把 t1/t2/t3 都当绝对 NTP 时间算 offset：
 * 收到单调时长会把自己的时钟拉到负 NTP 时间，静默到音频起来后第一次把
 * `syncedNtp()` 编进 `/feedback` plist 才抛异常（RTSP 500 → 整条会话被拆）。
 *
 * 为什么是显式开关而不是自动判定：
 * - 已通车型（奥迪 MIB3 / 宝马 MGU / 别克 Cinemo）的对时行为未经新时钟域回归，
 *   按项目红线不能默认改；
 * - 只有 DiPlay 这类「自己发 timesync 请求且按绝对 NTP 解释」的接收端需要它。
 *
 * 启动时 [load] 一次，界面拨动 [save] 立即改进程内值；下次连接起效。
 */
object WallClockTimingOption {
    private const val PREFS_NAME = "settings"
    private const val KEY = "wall_clock_timing_v1"

    @Volatile
    var enabled: Boolean = false
        private set

    fun load(context: Context) {
        enabled = prefs(context).getBoolean(KEY, false)
    }

    fun save(
        context: Context,
        value: Boolean,
    ) {
        enabled = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
