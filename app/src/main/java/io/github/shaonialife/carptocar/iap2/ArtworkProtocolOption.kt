package io.github.shaonialife.carptocar.iap2

import android.content.Context

/**
 * 封面协议 v2 增强开关（**默认关**）。
 *
 * 打开后启用一组来自外部规范、但尚未在本仓库实车逐项验证的行为：
 * - `FT_SUCCESS` 手机侧回发；
 * - `FT_PAUSE` / `FT_START` 从原 offset 续传 + 15ms 分片泵；
 * - `0x5001` 450ms playback-only 进度心跳；
 * - 按对端 `maxLength` 动态计算分片上限（封顶 1800B）；
 * - 封面字节 SHA-256 去重（同一张图不重复传）。
 *
 * 关掉时所有既有路径逐字节不变——奥迪 MIB3 / Cinemo / 宝马 / DiPlay 的首包与默认报文
 * 都不受这个文件影响。工程依据是外部规范与本仓库实车证据在分片大小、id 区间、
 * 心跳周期、超时策略上均不一致（见 `封面协议规范对齐方案-20261128.md`）。
 */
object ArtworkProtocolOption {
    private const val PREFS_NAME = "settings"
    private const val KEY_ENABLED = "iap2_artwork_protocol_v2"

    /** 当前进程生效值；每次会话加载一次，改开关即时生效。 */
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
