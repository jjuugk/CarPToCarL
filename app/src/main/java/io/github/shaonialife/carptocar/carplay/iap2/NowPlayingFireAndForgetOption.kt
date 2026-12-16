package io.github.shaonialife.carptocar.carplay.iap2

import android.content.Context

/**
 * `0x5001 NowPlayingUpdate` 是否发后不管（**默认关**）。
 *
 * 代码注释一直写「0x5001 发后不管」，但 `VirtualIap2Link.sendRawCsmLocked()` 实际调用
 * `engine.sendControl()` 时走了默认 `awaitAck=true`——每条 0x5001 都进 `unacknowledged`、占发送窗口。
 * 频繁切歌/歌词滚动时 0x5001 很多，封面分片因此可能被顶在窗口后面。
 *
 * 打开本开关后 0x5001（含 450ms 心跳）走 `awaitAck=false`，回到注释描述的行为；
 * 关掉时保持现有逐字节与窗口行为不变。尚未逐车型实车验证。
 */
object NowPlayingFireAndForgetOption {
    private const val PREFS_NAME = "settings"
    private const val KEY_ENABLED = "nowplaying_fire_and_forget_v1"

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
}
