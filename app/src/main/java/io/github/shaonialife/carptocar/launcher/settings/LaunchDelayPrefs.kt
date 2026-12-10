package io.github.shaonialife.carptocar.launcher.settings

import android.content.Context

/**
 * 「启动后延迟连接」偏好。
 *
 * 解决"顺序反了"：App 一启动就自动连车机时，手机上的 CarLife/荣耀车联引擎
 * 往往还没起来（尚未监听 7240），此时连上车机也拿不到画面帧，车机黑屏。
 * 打开本开关后，冷启动/靠近拉起/免责声明接受后的自动连接会延后 [delaySeconds] 秒，
 * 给用户留出"先打开车联引擎、停在连接中"的时间窗口，再发起连接。
 *
 * 两个偏好：
 * - [enabled]：是否启用延迟。默认**关闭**——不改变绝大多数用户的现有行为，
 *   只在确实遇到"连上没画面"的人手动打开。
 * - [delaySeconds]：延迟秒数，默认 8 秒，可在设置里从预设档位中选。
 */
object LaunchDelayPrefs {
    const val DEFAULT_ENABLED = false
    const val DEFAULT_DELAY_SECONDS = 8

    /** 可选秒数档位。 */
    val OPTIONS = intArrayOf(3, 5, 8, 10, 15, 20, 30, 45, 60)

    private const val PREFS_NAME = "settings"
    private const val KEY_ENABLED = "launch_delay_enabled"
    private const val KEY_SECONDS = "launch_delay_seconds"

    fun enabled(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, DEFAULT_ENABLED)

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun delaySeconds(context: Context): Int =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_SECONDS, DEFAULT_DELAY_SECONDS)

    fun setDelaySeconds(
        context: Context,
        seconds: Int,
    ) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_SECONDS, seconds)
            .apply()
    }

    /** 把任意值归一到最接近的合法档位，防脏数据。 */
    fun normalize(seconds: Int): Int =
        if (seconds in OPTIONS) seconds else DEFAULT_DELAY_SECONDS
}
