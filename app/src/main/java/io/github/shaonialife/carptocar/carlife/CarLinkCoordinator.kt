package io.github.shaonialife.carptocar.carlife

import android.content.Context
import android.os.SystemClock

/**
 * 手机车联识别 + 拉起的统一入口（2026-12-22）。
 *
 * 把 [PhoneCarLink]（识别/路由）与 [CarLinkLaunchGate]（自动拉起闸门）接起来，
 * 并负责开关的持久化。MainActivity 与设置页都只调本类。
 *
 * ## 唯一判据：开始连接时有没有画面源
 *
 * 自动拉起开关**默认开**，且与「画面源接管（CarLife 劫持）」开关相互独立——
 * 用户明确：拉起是**画面源**（让手机车联引擎 listen 7240），与车机连接方式无关。
 * 每轮开始时：没有画面源就拉起，有就不拉；关闭自动拉起后不再自动拉起车联，
 * 但首页的「拉起车联画面源」按钮仍可手动拉起（[launchManually] 不走本闸门）。
 * 不再区分系统页/画面源入口，也不再看「近 2 分钟投过屏」——窗口一过就变成
 * 「没画面却不拉引擎」（2026-12-22 荣耀 Magic7 Pro 实测）。
 * 每轮连接只拉一次；拉起失败只记日志，不影响守候线程继续跑。
 */
internal object CarLinkCoordinator {
    /**
     * prefs 用 v2：v1 的 auto_launch 曾与「画面源接管」开关共用（关接管会顺手写成 false），
     * 升级后想让独立出来的「自动拉起」开关按默认开生效，故丢弃旧值。
     */
    private const val PREFS = "car_link_launch_v2"
    private const val KEY_AUTO_LAUNCH = "auto_launch"

    /** 自动拉起总开关（默认开——画面源基础设施）。 */
    @Volatile
    var autoLaunchEnabled: Boolean = true
        private set

    /** 最近一次识别结果（打开设置页/首次 prewarm 时刷新）。 */
    @Volatile
    var detection: PhoneCarLink.Detection? = null
        private set

    private val gate = CarLinkLaunchGate()

    /** 启动时加载开关。 */
    fun load(context: Context?) {
        val app = context?.applicationContext ?: return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        autoLaunchEnabled = prefs.getBoolean(KEY_AUTO_LAUNCH, true)
        gate.enabled = autoLaunchEnabled
    }

    fun setAutoLaunchEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        autoLaunchEnabled = enabled
        gate.enabled = enabled
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_LAUNCH, enabled)
            .apply()
    }

    /** 刷新识别结果（打开设置页、或首次 prewarm 时调用）。 */
    fun refreshDetection(context: Context): PhoneCarLink.Detection {
        val result = PhoneCarLink.identify(context)
        detection = result
        return result
    }

    /** 画面源已接管（首帧开始推流）：本轮的拉起机会到此为止，不再重复。 */
    fun noteProjection() {
        gate.claim()
    }

    /** 开一轮新的连接尝试（真正断开/重连时调用）。 */
    fun beginRound(now: Long = SystemClock.elapsedRealtime()): Long = gate.beginRound(now)

    /** 断流/断开时调用，让重连可以再拉一次。 */
    fun onDisconnected() = gate.onDisconnected()

    /**
     * App 启动/prewarm 时调用：按闸门判断要不要自动拉起车联入口。
     *
     * @param sourceLive 实时查询「画面源是否已被真正接管」（连上引擎且实测帧率 >10fps）。
     *   已接管时一律不拉——系统车联页会重启引擎、关掉 7240，把已有链路打断；
     *   低帧率（欢迎页/心跳帧）不算接管，仍允许拉起恢复。提交 intent 前再查一次，
     *   避免识别/判断期间链路刚好接上。
     * @return 是否真的提交了拉起 intent（成功提交 ≠ 7240 已开，那由守候结果说话）。
     */
    fun maybeAutoLaunch(
        context: Context,
        log: (String) -> Unit,
        sourceLive: () -> Boolean = { false },
    ): Boolean {
        val detected = detection ?: refreshDetection(context)
        val now = SystemClock.elapsedRealtime()
        val launchable = detected.recommended
        val live = sourceLive()
        if (!gate.shouldAutoLaunch(now, launchable != null, sourceLive = live)) {
            log(
                "CARLINK: 不自动拉起（${gate.snapshot(now)}；" +
                    "画面源${if (live) "已接管" else "未接管"}；识别=${detected.recommended?.label ?: "无"}）",
            )
            return false
        }
        val source = launchable ?: return false
        if (!gate.claim()) return false
        if (sourceLive()) {
            log("CARLINK: 放弃拉起——判断期间画面源已接管，保持现有链路")
            return false
        }
        val ok = PhoneCarLink.launch(context, source)
        log(
            "CARLINK: 自动拉起 ${source.label} → ${if (ok) "intent 已提交" else "拉起失败"}" +
                "（7240 是否开由守候结果确认）",
        )
        return ok
    }

    /** 手动拉起（设置页按钮）：不受闸门限制，但只认可拉起路由。 */
    fun launchManually(
        context: Context,
        source: PhoneCarLink.Source,
        log: (String) -> Unit,
    ): Boolean {
        val ok = PhoneCarLink.launch(context, source)
        log("CARLINK: 手动拉起 ${source.label} → ${if (ok) "intent 已提交" else "拉起失败（入口不可解析）"}")
        return ok
    }
}
