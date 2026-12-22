package io.github.shaonialife.carptocar.carlife

import android.content.Context
import android.os.SystemClock

/**
 * 手机车联识别 + 拉起的统一入口（2026-12-22）。
 *
 * 把 [PhoneCarLink]（识别/路由）与 [CarLinkLaunchGate]（自动拉起闸门）接起来，
 * 并负责开关与「最近成功投屏时间」的持久化。MainActivity 与设置页都只调本类。
 *
 * ## 默认行为
 *
 * 自动拉起开关**默认开**——用户明确：拉起是**画面源**（让手机车联引擎 listen 7240），
 * 与车机连接方式无关，关了就没有画面源。区分两类入口：
 * - 画面源入口（小米 CarWith / OPPO Car+）：开关开即拉，首次也拉；
 * - 系统车联管理页（荣耀/三星/vivo）：只在近 2 分钟成功投屏过的重连弹，首次不弹。
 * 每轮连接只拉一次；拉起失败只记日志，不影响守候线程继续跑。
 *
 * 「最近成功投屏时间」存 SharedPreferences（不是纯内存）：App 进程被杀后重启，
 * 若距离上次成功投屏仍在窗口内，重连仍可自动拉起一次——与 hypercar 的
 * 「2 分钟内成功投屏」语义一致，只是跨了进程重启。
 */
internal object CarLinkCoordinator {
    private const val PREFS = "car_link_launch_v1"
    private const val KEY_AUTO_LAUNCH = "auto_launch"
    private const val KEY_LAST_PROJECTION_WALL = "last_projection_wall"
    private const val KEY_LAST_PROJECTION_ELAPSED = "last_projection_elapsed"

    /** 自动拉起总开关（默认开——画面源基础设施）。 */
    @Volatile
    var autoLaunchEnabled: Boolean = true
        private set

    /** 最近一次识别结果（打开设置页/首次 prewarm 时刷新）。 */
    @Volatile
    var detection: PhoneCarLink.Detection? = null
        private set

    private val gate = CarLinkLaunchGate()

    /** 启动时加载开关与最近投屏时间。 */
    fun load(context: Context?) {
        val app = context?.applicationContext ?: return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        autoLaunchEnabled = prefs.getBoolean(KEY_AUTO_LAUNCH, true)
        gate.enabled = autoLaunchEnabled
        val wall = prefs.getLong(KEY_LAST_PROJECTION_WALL, 0L)
        val elapsed = prefs.getLong(KEY_LAST_PROJECTION_ELAPSED, 0L)
        if (wall > 0L && elapsed > 0L) {
            // 只恢复「仍在窗口内」的记录：进程重启后 elapsedRealtime 归零，
            // 用 wall clock 差值判断是否还在 2 分钟内。
            val wallAge = System.currentTimeMillis() - wall
            if (wallAge in 0L..CarLinkLaunchGate.RECENT_PROJECTION_WINDOW_MS) {
                gate.noteProjection(SystemClock.elapsedRealtime() - wallAge)
            }
        }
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

    /** 记录一次成功投屏（首帧写进车机通道时调用）。 */
    fun noteProjection(context: Context) {
        val now = SystemClock.elapsedRealtime()
        gate.noteProjection(now)
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_PROJECTION_WALL, System.currentTimeMillis())
            .putLong(KEY_LAST_PROJECTION_ELAPSED, now)
            .apply()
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
        // 系统车联管理页才受「近2分钟投屏」限制；CarWith/Car+ 是画面源入口，首次也拉。
        val systemPage =
            launchable in setOf(
                PhoneCarLink.Source.HONOR_SYSTEM,
                PhoneCarLink.Source.VIVO_JOVI,
                PhoneCarLink.Source.SAMSUNG,
            )
        if (sourceLive()) {
            log("CARLINK: 不自动拉起——画面源已接管（7240 连上且帧率 >10fps），再开连接页会重启引擎断链")
            return false
        }
        if (!gate.shouldAutoLaunch(now, launchable != null, systemPage, sourceLive = false)) {
            log("CARLINK: 不自动拉起（${gate.snapshot(now)}；识别=${detected.recommended?.label ?: "无"}）")
            return false
        }
        val source = launchable ?: return false
        if (!gate.claim()) return false
        if (sourceLive()) {
            log("CARLINK: 放弃拉起——判断期间画面源已接管（连上且帧率 >10fps），保持现有链路")
            return false
        }
        val ok = PhoneCarLink.launch(context, source)
        log(
            "CARLINK: 重连自动拉起 ${source.label} → ${if (ok) "intent 已提交" else "拉起失败"}" +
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
