package io.github.shaonialife.carptocar.aap

import android.content.Context

/**
 * AA 专属「申请 48k 直通」开关（默认开）。
 *
 * 2026-12-11 奥迪 MIB3 日志：AA 媒体通道车机只声明 48000/2ch，而 CarLife 引擎宣告
 * 44100Hz，于是每帧都要做 44.1k→48k 重采样。本开关打开时，在 AA 会话建引擎时
 * 强制下发 98386 `MEDIA_SAMPLE_RATE=1`，让引擎直接输出 48k PCM，与 AA 通道同率直通。
 *
 * **只作用于 AA**：共用下发点按 `LinkRouter.current` 分流，非 AA（CarPlay）仍读
 * `AudioRatePreference`，设置项、UI、取值逐字节不变。本开关有独立的 SharedPreferences，
 * 不读写 `AudioRatePreference` 的任何键。
 *
 * 边界（引擎侧固有限制）：`is48k` 是 CarLife 引擎自己的持久化偏好，只在它从未写过时
 * 才认我们下发的值；若用户已在引擎里手动选过率，下发会被偏好覆盖。所以本开关是
 * 「尽力申请」，实际输出率以引擎宣告（`onAudioFormat`）为准。下次连接生效。
 */
object AaForce48kOption {
    private const val PREFS = "aa_force_48k"
    private const val KEY = "enabled_v1"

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
}
