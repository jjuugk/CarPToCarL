package io.github.shaonialife.carptocar.aap

import android.content.Context

/**
 * AA 播报流（GUIDANCE）按需 START / 静默 STOP（**默认开**，只影响 AA）。
 *
 * ## 为什么
 *
 * 2026-12-11 奥迪 MIB3 实车：首页「车机侧声音」显示关闭、方向盘/旋钮调音量却落在
 * **导航音量**组。日志证据（`CarPToCarL-log-20261211-150800.txt`）：
 *
 * - `tx audio:AUDIO_STREAM_GUIDANCE START` 在每场会话开头各一次（14:59:52 / 15:01:54 /
 *   15:02:44 / 15:03:38 / 15:04:48），**全程没有一条 GUIDANCE STOP**；
 * - GUIDANCE 的 PCM 只在播报时才有（`inputBytes=1280 … sent=1 written=0 ack=0`，
 *   之后静默 2 分钟，通道仍停在 `started=true`）；
 * - 同一条流还有一条 132 秒未写出的 DATA（`ackAgeMs=132061`），在车机看来就是「导航一直在播」。
 *
 * 车机的音量旋钮是它自己的混音器管的，绑哪一组只看「哪路 AA 流在用」。GUIDANCE 常开
 * 就等于把旋钮钉在导航组上——这也是 Google AA 社区里「旋钮卡在导航音量、不回媒体」的
 * 同款症状（车机侧修不了，只能手机侧在播报结束后 STOP）。
 *
 * ## 打开后（默认）
 *
 * - 播报流不再在会话就绪时 START（`startOnRecord=false`），**有真人 PCM 才 START**；
 * - 连续 [IDLE_STOP_MS] 没有新 PCM 就 STOP，下一次播报再 START；
 * - 媒体流完全不变（常开、零新增报文）。
 *
 * ## 关闭后
 *
 * 回到改动前的逐字节行为：会话就绪即 START GUIDANCE 并保持到会话结束。
 * 注意这是 `AapAudioSink` 的构造参数，**下次连接生效**。
 */
object AaGuidanceIdleStopOption {
    private const val PREFS = "aa_guidance_idle_stop"
    private const val KEY = "on_demand_v1"

    /** 静默多久就 STOP。4s 不会被一句话中间的换气误判（句间停顿通常 0.3–2s）。 */
    const val IDLE_STOP_MS = 4_000L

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
                "已开启：AA 导航播报流按需 START，静默 ${IDLE_STOP_MS}ms 就 STOP——" +
                    "车机音量旋钮在播报结束后交回媒体组。默认开启，下次连接生效。"
            } else {
                "已关闭：导航播报流在会话内常开（改动前行为）。" +
                    "车机可能把音量旋钮一直绑在导航组。"
            }
}
