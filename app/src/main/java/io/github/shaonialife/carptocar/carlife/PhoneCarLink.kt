package io.github.shaonialife.carptocar.carlife

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * 手机车联入口识别与拉起（2026-12-22 借鉴 `fw867/hypercar` 的
 * `CarLifeConnectionShortcuts` / `StartupRequirements` / `CarWithSourceProvider`）。
 *
 * ## 为什么需要它
 *
 * 我们原本只「守候 7240」：用户自己进车联点无线连接，端口一开就接管。
 * 打开 App 时手机引擎还没 listen，所以我们**永远接不上**，除非用户手动先开。
 * 本类补上「识别手机 → 判定车联方式 → 拉起入口让 7240 开」，守候逻辑不变。
 *
 * ## 核心纪律（与 hypercar 一致，别放宽）
 *
 * 1. **只认能真正拉起的明确路由**：不是查包存在就拉起。Activity 必须 enabled、
 *    exported、应用 enabled、权限已授予；解析不出明确组件就返回 null——绝不退化成
 *    通用 launcher / chooser（那会弹一个无关页面，用户不知道点哪）。
 * 2. **不发明路由**：常量全部来自 hypercar 实测的组件/action/uri；厂商与包名
 *    不确定的机型一律返回「未识别」，不猜。
 * 3. **拉起是「尝试」不是「保证」**：startActivity 成功只代表 intent 提交成功，
 *    7240 是否真的开了由 [CarLifeHijack] 的守候结果说话。
 *
 * 纯逻辑部分（[detect] / [routeFor]）可 JVM 单测；Android 调用集中在 [identify] /
 * [launch] 两个包装函数。
 */
internal object PhoneCarLink {
    /** 识别到的车联方式。优先级即列表顺序。 */
    enum class Source(val label: String) {
        HONOR_SYSTEM("荣耀车联（系统 CarLife）"),
        VIVO_JOVI("vivo Jovi 智能车载"),
        SAMSUNG("三星 CarLife"),
        XIAOMI_CARWITH("小米 CarWith"),
        OPPO_CARPLUS("OPPO Car+"),
    }

    /** 一条可拉起的明确路由。 */
    data class Route(
        val packageName: String,
        val action: String,
        val activityName: String? = null,
        val uri: String? = null,
    ) {
        /** 这条路由在当前手机上能否真正拉起（校验 Activity 三要素 + 权限）。 */
        fun resolve(context: Context): Intent? {
            return try {
                val intent = Intent().setPackage(packageName)
                if (action.isNotEmpty()) intent.action = action
                if (uri != null) {
                    intent.data = android.net.Uri.parse(uri)
                    intent.addCategory(Intent.CATEGORY_BROWSABLE)
                    intent.addCategory(Intent.CATEGORY_DEFAULT)
                }
                val pm = context.packageManager
                val info =
                    if (activityName != null) {
                        pm.getActivityInfo(ComponentName(packageName, activityName), 0)
                    } else {
                        pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo ?: return null
                    }
                val permission = info.permission
                if (info.packageName != packageName || !info.applicationInfo.enabled || !info.enabled ||
                    !info.exported ||
                    !permission.isNullOrEmpty() && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
                ) {
                    return null
                }
                intent.setClassName(info.packageName, info.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } catch (_: Throwable) {
                null
            }
        }
    }

    /** 车联引擎包名（用于「装了引擎」的兜底识别，不用于拉起）。 */
    object Engine {
        const val HONOR = "com.baidu.carlife.honor"
        const val BAIDU = "com.baidu.carlife"
        const val VIVO = "com.baidu.carlife.vivo"
        const val XIAOMI = "com.baidu.carlife.xiaomi"
        const val SAMSUNG = "com.baidu.carlife.samsung"
        const val CARWITH_HOST = "com.miui.carlink"
        const val CARPLUS_HOST = "com.oplus.ocar"
    }

    /** 路由表。顺序 = 自动拉起优先级。 */
    private val ROUTES: List<Pair<Source, Route>> =
        listOf(
            Source.HONOR_SYSTEM to
                Route("com.hihonor.auto", "com.hihonor.auto.action.CAR_LIFE_MANAGER_VIEW", "com.hihonor.auto.settings.ManagerActivity"),
            // MagicOS 可能挪走 Activity：同 action 再试一次无 activityName 的解析。
            Source.HONOR_SYSTEM to Route("com.hihonor.auto", "com.hihonor.auto.action.CAR_LIFE_MANAGER_VIEW"),
            Source.VIVO_JOVI to
                Route("com.vivo.carlauncher", "vivo.carlauncher.intent.action.CARLIFE_WLAN"),
            Source.VIVO_JOVI to
                Route(
                    "com.vivo.carlauncher",
                    "vivo.carlauncher.intent.action.CARLIFE_WLAN",
                    "com.vivo.connectguide.activity.connect.CarLifeWlanConnectActivity",
                ),
            Source.SAMSUNG to
                Route("com.samsung.android.carlink", "", "com.samsung.android.carlink.setting.activity.carlife.CarLifeConnectCarActivity"),
            Source.XIAOMI_CARWITH to
                Route("com.miui.carlink", "", "com.miui.carlink.castfwk.usb.CarlifeAdbActivity"),
            Source.OPPO_CARPLUS to Route("com.oplus.ocar", "", "com.oplus.ocar.CarlifeActivity"),
        )

    /** 识别结果。 */
    data class Detection(
        val manufacturer: String,
        val model: String,
        /** 当前手机上真正可拉起的车联方式（去重，按优先级）。 */
        val launchable: List<Source>,
        /** 装了引擎但入口不可拉起的车联方式（只展示，不自动拉起）。 */
        val installedOnly: List<Source>,
    ) {
        val recommended: Source? get() = launchable.firstOrNull()
        val isEmpty: Boolean get() = launchable.isEmpty() && installedOnly.isEmpty()
    }

    /**
     * 纯逻辑识别：给定厂商、每个路由能否拉起、每个引擎包是否安装，产出识别结果。
     *
     * @param canOpen 路由能否拉起——Android 层传 `route.resolve(context) != null`，单测传桩。
     * @param isInstalled 引擎/宿主包是否安装且启用——Android 层传 PackageManager 查询。
     */
    fun detect(
        manufacturer: String,
        canOpen: (Route) -> Boolean,
        isInstalled: (String) -> Boolean,
    ): Detection {
        val launchable = LinkedHashSet<Source>()
        for ((source, route) in ROUTES) {
            if (source !in launchable && canOpen(route)) launchable += source
        }
        val installedOnly = LinkedHashSet<Source>()
        val enginePackages =
            mapOf(
                Source.HONOR_SYSTEM to listOf(Engine.HONOR, Engine.BAIDU),
                Source.VIVO_JOVI to listOf(Engine.VIVO),
                Source.SAMSUNG to listOf(Engine.SAMSUNG),
                Source.XIAOMI_CARWITH to listOf(Engine.CARWITH_HOST, Engine.XIAOMI),
                Source.OPPO_CARPLUS to listOf(Engine.CARPLUS_HOST),
            )
        for ((source, packages) in enginePackages) {
            if (source !in launchable && packages.any(isInstalled)) installedOnly += source
        }
        // 未识别但厂商明确是荣耀且装了荣耀引擎：算「装了但不可拉起」，不猜路由。
        if (manufacturer.equals("HONOR", true) && Engine.HONOR.isInstalledBy(isInstalled) &&
            Source.HONOR_SYSTEM !in launchable && Source.HONOR_SYSTEM !in installedOnly
        ) {
            installedOnly += Source.HONOR_SYSTEM
        }
        return Detection(
            manufacturer = manufacturer,
            model = "",
            launchable = launchable.toList(),
            installedOnly = installedOnly.toList(),
        )
    }

    private fun String.isInstalledBy(isInstalled: (String) -> Boolean): Boolean = isInstalled(this)

    /** Android 层：完整识别（含机型）。 */
    fun identify(context: Context): Detection {
        val detected =
            detect(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                canOpen = { it.resolve(context) != null },
                isInstalled = { pkg ->
                    try {
                        context.packageManager.getApplicationInfo(pkg, 0).enabled
                    } catch (_: Throwable) {
                        false
                    }
                },
            )
        return detected.copy(model = Build.MODEL.orEmpty())
    }

    /** 取某方式的第一条可拉起路由（供手动按钮/自动拉起共用）。 */
    fun routeFor(
        context: Context,
        source: Source,
    ): Route? = ROUTES.firstOrNull { (s, route) -> s == source && route.resolve(context) != null }?.second

    /** 拉起指定车联方式。返回 true 仅代表 intent 提交成功。 */
    fun launch(
        context: Context,
        source: Source,
    ): Boolean {
        val route = routeFor(context, source) ?: return false
        val intent = route.resolve(context) ?: return false
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
