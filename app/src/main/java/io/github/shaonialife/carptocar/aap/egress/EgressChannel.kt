package io.github.shaonialife.carptocar.aap.egress

import android.content.Context
import android.content.pm.PackageManager

/**
 * 通道选择的轻量替身（无 root）。
 *
 * 上游 AADisplay 的 [EgressChannel] 还负责写 /data/system 镜像、唤醒 system_server 的
 * BootArm —— 那些需要 root/LSPosed，本替身一律不做。这里只保留 USB 入口/probe 判定
 * 「当前是否处于 AAP 通道」所需的最小契约：
 *  - 常量值逐字对齐上游（CHANNEL_AAP=3 等），保证行为一致；
 *  - 选择状态存在 app 私有 SharedPreferences，不写系统目录；
 *  - 默认值跟随是否安装 Google Android Auto（与上游一致）。
 *
 * 真正决定数据出口的是主仓的 [io.github.shaonialife.carptocar.protocol.LinkRouter]，
 * 本对象只是让原样搬入的 USB 入口代码能编译并正确判定。
 */
object EgressChannel {
    const val CHANNEL_AA = 0
    const val CHANNEL_CARPLAY = 1
    const val CHANNEL_CARPLAY_USB = 2
    const val CHANNEL_AAP = 3

    const val GEARHEAD_PACKAGE = "com.google.android.projection.gearhead"

    private const val PREFS = "aap_egress_channel_v1"
    private const val KEY = "channel"

    fun isAndroidAutoInstalled(context: Context): Boolean =
        try {
            context.packageManager.getPackageInfo(GEARHEAD_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Throwable) {
            false
        }

    fun defaultChannel(context: Context): Int = if (isAndroidAutoInstalled(context)) CHANNEL_AAP else CHANNEL_CARPLAY

    fun get(context: Context): Int {
        val app = context.applicationContext
        val stored =
            try {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, -1)
            } catch (_: Throwable) {
                -1
            }
        return when (stored) {
            CHANNEL_CARPLAY -> CHANNEL_CARPLAY
            CHANNEL_AAP -> CHANNEL_AAP
            else -> defaultChannel(app)
        }
    }

    fun set(
        context: Context,
        channel: Int,
    ) {
        val app = context.applicationContext
        val value =
            when (channel) {
                CHANNEL_CARPLAY -> CHANNEL_CARPLAY
                CHANNEL_AAP -> CHANNEL_AAP
                else -> defaultChannel(app)
            }
        try {
            app
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY, value)
                .apply()
        } catch (_: Throwable) {
        }
    }

    fun useAapEgress(context: Context): Boolean = get(context) == CHANNEL_AAP

    fun useCarPlayEgress(context: Context): Boolean = get(context) == CHANNEL_CARPLAY
}
