package io.github.shaonialife.carptocar.carlife

import android.content.Context

/**
 * CarLife 歌词通道切换（**默认关 = 8.6.8 老通道**）。
 *
 * 两个版本的歌词走完全不同的报文，必须二选一，不能同时开（会双份推送）：
 *
 * - **关（8.6.8 / 8.8.5 老通道）**：逐行歌词嵌在 `0x10035` 媒体信息的 `song` 字段里，
 *   由 [LyricLines] 识别。这是上游既有行为，关闭时本文件的所有改动逐字节不生效。
 * - **开（8.9.1 新通道）**：百度把逐行歌词搬进了 `0x10036` 进度报文的 protobuf
 *   field 2 `mediaLyric`，`0x10035` 里只剩真实歌名。此时需要 [LyricProgressBridge]
 *   把新字段合成老歌词行走既有管线，并配合去重键/换行闸门防止推送风暴。
 *
 * 为什么做成开关而不是自动探测：两台车/两个手机版本可能混用，自动探测一旦判错就是
 * 「歌词消失」或「一秒刷三帧全量 0x5001 打死车机」（后者有 2026-12-02 宝马 G38 实车日志）。
 * 交给用户按自己手机上的 CarLife 版本明确选择，最稳。下次连接起效。
 */
object CarLifeLyricChannelOption {
    private const val PREFS_NAME = "settings"
    private const val KEY = "carlife_lyric_channel_891_v1"

    /** 进程内当前值。启动时 [load] 一次；界面拨动时 [save] 立即改字段。 */
    @Volatile
    var enabled891: Boolean = false
        private set

    fun load(context: Context) {
        enabled891 =
            context
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY, false)
    }

    fun save(
        context: Context,
        value: Boolean,
    ) {
        enabled891 = value
        context
            .applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY, value)
            .apply()
    }

    /** 仅供 JVM 单测注入，生产代码不要调用。 */
    internal fun setEnabledForTest(value: Boolean) {
        enabled891 = value
    }

    /** 界面文案。 */
    val label: String
        get() = if (enabled891) "8.9.1" else "8.6.8"

    val note: String
        get() =
            if (enabled891) {
                "8.9.1 新通道：歌词从 0x10036 的 mediaLyric 读取并桥接（含去重/换行闸门）。下次连接起效。"
            } else {
                "8.6.8 老通道：歌词从 0x10035 的 song 字段读取（原版行为）。8.9.1 用户请打开。下次连接起效。"
            }
}
