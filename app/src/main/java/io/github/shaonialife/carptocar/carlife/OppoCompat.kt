package io.github.shaonialife.carptocar.carlife

import android.content.Context
import android.os.Build

/**
 * OPPO / ColorOS 兼容判定。
 *
 * 本项目主线为荣耀 / 百度版 CarLife 引擎设计；OPPO / OnePlus / realme 的
 * ColorOS 使用的是另一套宿主（`com.oplus.ocar`，即「Car+」）和它拉起的
 * `carlife.oppo` 引擎。两套引擎在「能否自动拉起」「协议版本」「客户端标识」
 * 上行为不同，所以相关适配必须先判定设备是不是 OPPO 阵营，再走对应分支，
 * 不能无条件覆盖官方荣耀路径。
 *
 * 判定两条证据，任一成立即认为是 OPPO 阵营：
 *  1. 系统里装了 ColorOS 的 Car+（包名 `com.oplus.ocar`）——最直接；
 *  2. 品牌是 OPPO / OnePlus / realme——覆盖尚未装 Car+ 但属同系 ROM 的情况。
 */
object OppoCompat {
    /** ColorOS「Car+」宿主包名（同时提供 CarLife 自动拉起入口的 exported Activity）。 */
    const val OPPO_CAR_PACKAGE = "com.oplus.ocar"

    /** 品牌是否属于 ColorOS 家族（OPPO / OnePlus / realme）。 */
    fun isOppoFamily(): Boolean {
        val brand = "${Build.BRAND.orEmpty()} ${Build.MANUFACTURER.orEmpty()}".lowercase()
        return brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme")
    }

    /** 是否安装了 ColorOS Car+（`com.oplus.ocar`）。 */
    fun hasOppoCarPlus(context: Context): Boolean =
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(OPPO_CAR_PACKAGE, 0)
            true
        }.getOrDefault(false)

    /**
     * 是否启用 OPPO / ColorOS 适配路径（非 OPPO 设备保持官方荣耀 / 百度行为）。
     */
    fun isOppo(context: Context?): Boolean {
        if (isOppoFamily()) return true
        return context != null && hasOppoCarPlus(context)
    }
}
