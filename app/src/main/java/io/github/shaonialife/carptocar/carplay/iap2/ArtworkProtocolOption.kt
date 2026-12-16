package io.github.shaonialife.carptocar.carplay.iap2

import android.content.Context

/**
 * 封面协议 v2 增强开关（**默认开**，2026-11-29 起）。
 *
 * 启用一组来自外部规范的行为：
 * - `FT_SUCCESS` 手机侧回发；
 * - `FT_PAUSE` / `FT_START` 从原 offset 续传 + 15ms 分片泵；
 * - `0x5001` 450ms playback-only 进度心跳；
 * - 按对端 `maxLength` 动态计算分片上限（封顶 1800B）；
 * - 封面字节 SHA-256 去重（同一张图不重复传）。
 *
 * 设置页入口按「测试台」方式隐藏（默认 gone，连点标题 10 次解锁），需要回退时用
 * 解锁后的开关关掉，或用 adb 改偏好 `iap2_artwork_protocol_v2=false`。
 *
 * 工程依据是外部规范与本仓库实车证据在分片大小、id 区间、心跳周期、超时策略上
 * 均有差异（见 `封面协议规范对齐方案-20261128.md`）。2026-11-29 宝马 G38 实车日志
 * 显示 v2 的 SUCCESS 回发与分片泵工作正常。
 */
object ArtworkProtocolOption {
    private const val PREFS_NAME = "settings"
    private const val KEY_ENABLED = "iap2_artwork_protocol_v2"

    /** 当前进程生效值；每次会话加载一次，改开关即时生效。默认开。 */
    @Volatile
    var enabled: Boolean = true
        private set

    fun load(context: Context) {
        enabled =
            context
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)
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
