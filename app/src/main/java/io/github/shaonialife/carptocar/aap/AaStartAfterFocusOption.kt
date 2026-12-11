package io.github.shaonialife.carptocar.aap

import android.content.Context

/**
 * AA 视频 START 时机（默认开）。
 *
 * 历史顺序是 `video SETUP → CONFIG → START → VIDEO_FOCUS_REQUEST`，注释里的理由是
 * 「不能要求车机显示一个它还没启动的流」。奥迪 3874 实测的时序是：
 * `tx START` 比车机回 `VIDEO_FOCUS_PROJECTED changed=true` 早 117 ms，
 * 也就是说 START 到达时车机 HMI 仍停在它自己的连接页（NATIVE 态）。
 *
 * 打开后：先发 `VIDEO_FOCUS_REQUEST`，收到车机的焦点通知（PROJECTED）后再发
 * `video START`，让 START 一定落在车机已经处于投影态之后。车机不回焦点就 1 秒后
 * 按历史顺序 START，不会把画面卡死。
 *
 * 只影响主屏视频通道，音频/输入/传感器/蓝牙路径不变。下次连接生效。
 */
object AaStartAfterFocusOption {
    private const val PREFS = "aa_video"
    private const val KEY = "start_after_focus_v2"

    /** 本构建默认值：开。 */
    internal const val DEFAULT = true

    @Volatile
    var enabled: Boolean = DEFAULT
        private set

    fun load(context: Context) {
        enabled =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY, DEFAULT)
    }

    fun save(
        context: Context,
        value: Boolean,
    ) {
        context
            .applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY, value)
            .apply()
        enabled = value
    }

    val label: String
        get() = if (enabled) "开" else "关"

    val note: String
        get() =
            if (enabled) {
                "已开启：先向车机申请投影，收到投影焦点通知后再发视频 START（最多等 1 秒）。" +
                    "用于验证「START 早于车机进入投影态导致解码器未初始化」。只改主屏视频时序，音频/触控不变。下次连接生效。"
            } else {
                "已关闭：保持历史时序（发 START 后立刻申请焦点），与本项目已跑通车型一致。"
            }
}
