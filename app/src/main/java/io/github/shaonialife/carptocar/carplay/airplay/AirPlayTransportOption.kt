package io.github.shaonialife.carptocar.carplay.airplay

import android.content.Context

/**
 * AirPlay 承载通道增强开关（**两个都默认开**，2026-11-29 起）。
 *
 * [enhanced] 控制 A1/A3/A4/A5/A6/A7：type-130 SETUP 补全字段、独立收发密钥、
 * `sync`/`rply` 保活、裸 `0x4040` CSM 旁路、`/feedback` 5s + 非 200 关 socket、
 * `iAPChannel` 能力门控。
 *
 * [keepAlive] 单独控制 A2：只给 type-130 隧道 socket 开 TCP KeepAlive。
 * 单独拆出来的原因是 1.0.11 曾在控制/事件通道开 KeepAlive 后出现「导航播报无声」，
 * 那次回退记录仍然有效；隧道 socket 是另一条数据口，但仍需独立可回退。
 *
 * 设置页入口按「测试台」方式隐藏（默认 gone，连点标题 10 次解锁）。需要回退时：
 * 解锁后用开关关掉，或 adb 改偏好 `airplay_transport_enhanced_v1` /
 * `airplay_tunnel_keepalive_v1` = false（KeepAlive 出问题时可单独关它）。
 */
object AirPlayTransportOption {
    private const val PREFS_NAME = "settings"
    private const val KEY_ENHANCED = "airplay_transport_enhanced_v1"
    private const val KEY_KEEP_ALIVE = "airplay_tunnel_keepalive_v1"

    @Volatile
    var enhanced: Boolean = true
        private set

    @Volatile
    var keepAlive: Boolean = true
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        enhanced = prefs.getBoolean(KEY_ENHANCED, true)
        keepAlive = prefs.getBoolean(KEY_KEEP_ALIVE, true)
    }

    fun setEnhanced(
        context: Context,
        value: Boolean,
    ) {
        enhanced = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENHANCED, value).apply()
    }

    fun setKeepAlive(
        context: Context,
        value: Boolean,
    ) {
        keepAlive = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_KEEP_ALIVE, value).apply()
    }

    /** 仅供 JVM 单测注入，生产代码不要调用。 */
    internal fun setForTest(
        enhanced: Boolean? = null,
        keepAlive: Boolean? = null,
    ) {
        if (enhanced != null) this.enhanced = enhanced
        if (keepAlive != null) this.keepAlive = keepAlive
    }
}
