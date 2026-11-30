package io.github.shaonialife.carptocar.carlife

import android.content.Context

/**
 * 「AMcar 式车机麦克风上行」实验开关（偏好 `amcar_car_mic_uplink_v1`，**默认关**）。
 *
 * 打开后才会做：
 * 1. 响应引擎的 `0x10024`，按 `/info` 挑 speechRecognition/LPCM24k 档开一路输入流；
 * 2. 解密车机麦 PCM、24k→16k；
 * 3. 用 `0x58001` 写回 CarLife VR(9242) 供语音助手识别。
 *
 * 单档单次、失败不重试、不拆会话。开关下次连接生效；会话中途关闭会立刻停输入流。
 * CarWith 侧「语音助手 → 麦克风来源」必须切到「车机」，否则引擎不发 `0x10024`。
 */
object AmcarMicUplinkOption {
    private const val PREFS = "amcar_car_mic_uplink_v1"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SOURCE = "source"
    private const val DEFAULT_ENABLED = false

    /**
     * 麦克风来源。
     *
     * - [Source.CAR]（默认）：车机麦路径——AirPlay `input=true` SETUP + 解密 + 重采样写回。
     *   开关打开时的原行为，车机愿意推流时才有意义。
     * - [Source.PHONE]：直接录手机麦克风，按 `0x58001` 写回 9242。
     *   2026-11-30 实测这台车机在语音态既不推麦、引擎自己也不录手机麦（语音态 3.6 秒后
     *   自动放弃），只有切到这个来源才可能让助手听见说话。
     */
    enum class Source {
        CAR,
        PHONE,
    }

    @Volatile
    var enabled: Boolean = DEFAULT_ENABLED
        private set

    @Volatile
    var source: Source = Source.CAR
        private set

    fun load(context: Context?) {
        val app = context?.applicationContext ?: return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enabled = prefs.getBoolean(KEY_ENABLED, DEFAULT_ENABLED)
        source =
            when (prefs.getString(KEY_SOURCE, null)) {
                "phone" -> Source.PHONE
                else -> Source.CAR
            }
    }

    fun save(
        context: Context?,
        value: Boolean,
    ) {
        enabled = value
        val app = context?.applicationContext ?: return
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, value)
            .apply()
    }

    fun saveSource(
        context: Context?,
        value: Source,
    ) {
        source = value
        val app = context?.applicationContext ?: return
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SOURCE, if (value == Source.PHONE) "phone" else "car")
            .apply()
    }

    /** 设置页展示用。 */
    val sourceLabel: String get() = if (source == Source.PHONE) "手机麦克风" else "车机麦克风"
}
