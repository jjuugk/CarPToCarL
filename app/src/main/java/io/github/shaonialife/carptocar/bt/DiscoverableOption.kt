package io.github.shaonialife.carptocar.bt

import android.content.Context

/**
 * 「请求蓝牙可被发现」开关（2026-11-30，**默认关**）。
 *
 * `ACTION_REQUEST_DISCOVERABLE` 会弹系统确认框，且 Android 不允许应用替用户点「允许」；
 * 隐藏的 `setScanMode()` 需要系统签名，API 31+ 反射也被拦。所以唯一能「不弹窗」的办法
 * 就是不请求。
 *
 * 车机与手机已经配对时，连接走 `SCAN_MODE_CONNECTABLE` 就够了——车机按配对关系主动
 * 回连手机，手机不需要回应 inquiry。可发现只在「车机扫描列表里根本看不到这台手机」
 * 时才有意义（2026-11-26 的 MBUX NTG7 场景），因此做成 opt-in。
 */
object DiscoverableOption {
    const val DEFAULT_ENABLED = false

    private const val PREFS_NAME = "settings"
    private const val KEY = "bt_request_discoverable_v1"

    fun enabled(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY, DEFAULT_ENABLED)

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY, enabled)
            .apply()
    }

    fun note(context: Context): String =
        if (enabled(context)) {
            "手动点「启动连接」时会弹一次系统授权（系统最长 120 秒），让车机扫描列表能发现本机；自动拉起不弹"
        } else {
            "已配对车机按配对关系回连，不需要可被发现。仅当车机扫描列表里看不到本机时再开"
        }
}
