package io.github.shaonialife.carptocar.aap

import android.content.Context

/**
 * AA 下 CarLife 分辨率申请的口径（**默认开**，按有效区申请）。
 *
 * ## 为什么
 *
 * 奥迪 3874 的 `VideoConfiguration` 是 1920×1080 **外加** `width_margin=508`、
 * `height_margin=426`：车机自己的边框/HUD 占用这 508×426，真正的投影画面只有
 * 中间 1412×654。按整帧申请会让 CarLife 用 16:9 的画布去铺一个 2.16:1 的窗口：
 * 文字被纵向压扁、左右边缘的内容被裁掉。
 *
 * 打开后：98311 申请 **1412×654**（有效区），CarLife 按这个比例排版；sink 再把
 * 1412×654 的源帧解码 → GL 画进 1920×1080 画布的中心矩形（254,213+1412×654）
 * → 重编码给车机。车机只显示中间那块，所以画面既不变形也不被裁。
 *
 * ## 边界
 *
 * - 车机未声明边距（有效区 == 整帧）时，申请值与整帧相同，走零转码直通，
 *   行为与历史版本逐字节一致；
 * - 摆位重编码只在「有效区 < 整帧」时启用，多一次解码 + 一次编码的开销
 *   （实测 c2.qti 硬编硬解，60fps 无压力）；
 * - 关掉本开关就是历史行为：申请整帧 1920×1080、源帧原样直通，但车机会把
 *   16:9 的画面压进 2.16:1 的窗口，文字会变形。
 *
 * 下次连接生效。
 */
object AaEffectiveSizeOption {
    private const val PREFS = "aa_video"
    private const val KEY = "effective_canvas_v2"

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
                "已开启：CarLife 按车机「有效区」申请分辨率（如 1920×1080 减边距 508×426 = 1412×654），" +
                    "再由本机解码 → GL 摆进整帧画布的中心矩形 → 重编码给车机；画面不变形、不裁边。" +
                    "边距为 0 的车机自动走直通。下次连接生效。"
            } else {
                "已关闭：按整帧申请（1920×1080），CarLife 画面原样直通给车机（零转码）。" +
                    "车机边距不为 0 时，画面会被压进有效区，文字会变形。"
            }
}
