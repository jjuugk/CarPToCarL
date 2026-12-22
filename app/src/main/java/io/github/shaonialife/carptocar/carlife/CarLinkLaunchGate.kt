package io.github.shaonialife.carptocar.carlife

/**
 * 车联入口自动拉起闸门（2026-12-22 借鉴 hypercar 的 CarWithEntryGate）。
 *
 * ## 两类拉起，纪律不同
 *
 * 用户明确：拉起是**画面源**（让手机车联引擎 listen 7240），与车机连接方式无关，
 * 所以总开关**默认开**。但两类入口的骚扰程度不同，分开处理：
 *
 * - **画面源入口**（小米 CarWith / OPPO Car+）：开关开即可拉，首次也拉——它就是
 *   画面来源本身，不拉就没有画面源；
 * - **系统车联管理页**（荣耀 / 三星 / vivo 的设置页）：只有近
 *   [RECENT_PROJECTION_WINDOW_MS] 内成功投过屏的重连才弹，首次使用绝不弹设置页
 *   （hypercar 纪律，避免一开 App 就弹无关设置页）。
 *
 * 共同闸门：识别到**可拉起**的方式（不是"装了引擎"）、[claim] 保证每轮只拉一次、
 * `sourceLive` 为 true（连上引擎且帧率 >10fps，画面源已被真正接管）时**一律不拉**——系统车联页会重启引擎、
 * 关掉正在监听的 7240，把已劫持的链路打断（hypercar 文档同样警告不要重开系统页）。
 * 新轮次由 [beginRound] 开闸（每次真正断开/重连时调用）。
 */
internal class CarLinkLaunchGate {
    /** 最近一次成功投屏时刻（elapsedRealtime），0 = 从没成功过。 */
    private var lastProjectionAt = 0L

    /** 当前轮次是否已自动拉起过。 */
    private var claimed = false

    /** 当前轮次序号（用于日志/重置）。 */
    private var round = 0L

    /** 总开关（默认开——拉起是画面源，不是车机连接方式；设置页可关）。 */
    @Volatile
    var enabled: Boolean = true

    /** 开一轮新的连接尝试：重置「本轮已拉起」标记。 */
    fun beginRound(now: Long): Long {
        round++
        claimed = false
        lastRoundAt = now
        return round
    }

    private var lastRoundAt = 0L

    /** 记录一次成功投屏（首帧送达车机时调用）。 */
    fun noteProjection(now: Long) {
        lastProjectionAt = now
    }

    /** 断流/断开时清掉「本轮已拉起」，让重连可以再拉一次。 */
    fun onDisconnected() {
        claimed = false
    }

    /**
     * 是否应该自动拉起。纯判断，不改状态。
     *
     * @param launchable 识别结果里是否有可拉起的方式
     * @param isSystemManagerPage 拉的是系统车联**管理页**（设置页）还是画面源入口。
     *   - 画面源入口（CarWith / Car+）：开开关即可拉——它就是画面来源本身，
     *     首次使用也必须拉，否则根本没有画面源；
     *   - 系统管理页（荣耀/三星/vivo 的车联设置）：只有近 2 分钟成功投过屏的
     *     重连才弹，首次使用绝不弹设置页（hypercar 纪律）。
     * @param sourceLive 画面源当前是否已被真正接管（7240 连上且实测帧率 >10fps）。
     *   true 时一律不拉——再开连接页会重启引擎，反而切断已有链路；
     *   只连上但低帧率（欢迎页/心跳帧）不算接管，仍允许拉起恢复。
     */
    fun shouldAutoLaunch(
        now: Long,
        launchable: Boolean,
        isSystemManagerPage: Boolean,
        sourceLive: Boolean = false,
    ): Boolean {
        if (!enabled) return false
        if (!launchable) return false
        if (claimed) return false
        if (sourceLive) return false
        if (!isSystemManagerPage) return true
        if (lastProjectionAt <= 0L) return false
        return now - lastProjectionAt in 0L..RECENT_PROJECTION_WINDOW_MS
    }

    /** 领取本轮的自动拉起机会（判断通过后调用，领取后本轮不再触发）。 */
    fun claim(): Boolean {
        if (claimed) return false
        claimed = true
        return true
    }

    fun snapshot(now: Long): String =
        "enabled=$enabled round=$round claimed=$claimed " +
            "lastProjection=${if (lastProjectionAt <= 0L) "never" else "${now - lastProjectionAt}ms ago"}"

    companion object {
        /** 近 2 分钟成功投过屏才算重连（与 hypercar 一致）。 */
        const val RECENT_PROJECTION_WINDOW_MS = 120_000L
    }
}
