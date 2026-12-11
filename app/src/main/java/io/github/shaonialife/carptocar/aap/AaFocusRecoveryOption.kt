package io.github.shaonialife.carptocar.aap

import android.content.Context

/**
 * AA 音频焦点兜底开关（默认开）——只门控 [AapLinkManager] 的
 * `onAudioFocus` 在收到 `GAIN_TRANSIENT_GUIDANCE_ONLY(7)` 时主动申请回媒体焦点。
 *
 * 2026-12-11 奥迪 MIB3 日志（`CarPToCarL-log-20261211-134010.txt`）：车机进入原生语音助手后
 * 下发 `AUDIO_FOCUS_STATE_GAIN_TRANSIENT_GUIDANCE_ONLY`，AA 会话只把 `LOSS/LOSS_TRANSIENT`
 * 判为暂停，对这条状态不恢复，于是媒体流照推但车机只放导航播报，听感上锁死在语音通道。
 *
 * 打开后（默认）：收到该状态时主动 `requestAudioFocus(AUDIO_FOCUS_GAIN)` 抢回媒体焦点，
 * 带 1 秒节流避免车机反复下发造成申请风暴；同时解除媒体/导航两路的焦点暂停。
 * 关闭后：`onAudioFocus` 保持改动前的逐字节行为。
 *
 * 只影响 AA 会话的音频焦点处理——语音键映射（KEYCODE_SEARCH 兜底）、语音状态机、
 * 手动重启音频均不受本开关影响，始终生效。运行时即时生效（回调每次读本字段）。
 */
object AaFocusRecoveryOption {
    private const val PREFS = "aa_focus_recovery"
    private const val KEY = "guidance_only_v1"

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
                "已开启：焦点被车机锁到「仅导航播报」时，主动申请回媒体通道（带节流）。默认开启，即时生效。"
            } else {
                "已关闭：音频焦点沿用原逻辑，被锁到导航通道时不再主动恢复。与改动前逐字节一致。"
            }
}
