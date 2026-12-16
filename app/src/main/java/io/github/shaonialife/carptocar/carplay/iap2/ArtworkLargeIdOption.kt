package io.github.shaonialife.carptocar.carplay.iap2

import android.content.Context

/**
 * 封面 transferId 是否使用规范建议的 **128..254** 区间（实验，**默认关**）。
 *
 * 外部参考规范 `carplay_artwork_protocol_spec.md` §4.1 要求 transferId 取 128..254，
 * 避开 0..127（车机自用/保留）与 255；仓库现行实现是 `artworkSeq % 254 + 1`（1..254），
 * 且 HYDRA 实车用过 id=6 正常工作，所以这条一直按 B1 结论保持不动。
 *
 * 本开关只用于对照实验：打开后 [allocateArtworkId] 从 128 起循环到 254；
 * 关闭时逐字节回到 1..254 的旧行为。切开关后下一张新封面起效，不需要重连。
 * 尚未逐车型实车验证。
 */
object ArtworkLargeIdOption {
    private const val PREFS_NAME = "settings"
    private const val KEY_ENABLED = "artwork_large_id_v1"

    /** 规范区间下界与上界（含）。 */
    const val MIN_ID = 128
    const val MAX_ID = 254

    @Volatile
    var enabled: Boolean = false
        private set

    fun load(context: Context) {
        enabled =
            context
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(
        context: Context,
        value: Boolean,
    ) {
        enabled = value
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, value)
            .apply()
    }

    /** 仅供 JVM 单测注入，生产代码不要调用。 */
    internal fun setEnabledForTest(value: Boolean) {
        enabled = value
    }

    /** 给定一个当前序号，算出下一个 id；两种模式都循环，且不会死循环。 */
    fun nextId(current: Int): Int =
        if (enabled) {
            if (current < MIN_ID || current >= MAX_ID) MIN_ID else current + 1
        } else {
            current % MAX_ID + 1
        }
}
