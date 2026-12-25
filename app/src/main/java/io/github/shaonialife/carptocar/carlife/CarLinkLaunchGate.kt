package io.github.shaonialife.carptocar.carlife

/**
 * 车联入口自动拉起闸门（2026-12-22）。
 *
 * ## 唯一判据：开始连接时有没有画面源
 *
 * 用户明确：拉起是**画面源**（让手机车联引擎 listen 7240），不是车机连接方式。
 * 所以规则就一条——**这一轮开始时没有画面源就拉起，有就不拉**：
 *
 * - 没有画面源（7240 未监听 / 未接管）：拉起荣耀/三星/vivo 车联页或 CarWith/Car+
 *   入口，让引擎开始监听；不拉就永远没画面。
 * - 已有画面源（`sourceLive` = 连上引擎且实测帧率 >10fps）：不拉——系统车联页会
 *   重启引擎、关掉 7240，把正在推的链路打断。
 *
 * 不再区分「系统管理页 / 画面源入口」，也不再看「近 2 分钟投过屏」：那个窗口一过
 * 就变成「没画面却不拉引擎」（2026-12-22 荣耀 Magic7 Pro 实测 13:36 那轮）。
 *
 * 共同闸门：识别到**可拉起**的方式（不是"装了引擎"）、[claim] 保证每轮只拉一次。
 * 新轮次由 [beginRound] 开闸（每次真正断开/重连时调用）。
 */
internal class CarLinkLaunchGate {
    /** 当前轮次是否已自动拉起过。 */
    private var claimed = false

    /** 当前轮次序号（用于日志/重置）。 */
    private var round = 0L

    /** 自动拉起总开关（默认开——拉起是画面源，不是车机连接方式；首页卡片独立开关可关）。 */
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

    /**
     * 画面源已接管：占住本轮拉起机会（有画面就不拉）。
     * 不再记投屏时间——判据是「这一轮有没有画面源」，不是「多久前投过屏」。
     */
    fun noteProjection() {
        claimed = true
    }

    /** 断流/断开时清掉「本轮已拉起」，让重连可以再拉一次。 */
    fun onDisconnected() {
        claimed = false
    }

    /**
     * 是否应该自动拉起。纯判断，不改状态。
     *
     * @param launchable 识别结果里是否有可拉起的方式
     * @param sourceLive 画面源当前是否已被真正接管（7240 连上且实测帧率 >10fps）。
     *   true 一律不拉（会重启引擎断链）；false（含刚连上但低帧率）就拉。
     */
    fun shouldAutoLaunch(
        now: Long,
        launchable: Boolean,
        sourceLive: Boolean = false,
    ): Boolean {
        if (!enabled) return false
        if (!launchable) return false
        if (claimed) return false
        // 唯一判据：这一轮有没有画面源
        if (sourceLive) return false
        return true
    }

    /** 领取本轮的自动拉起机会（判断通过后调用，领取后本轮不再触发）。 */
    fun claim(): Boolean {
        if (claimed) return false
        claimed = true
        return true
    }

    fun snapshot(now: Long): String = "enabled=$enabled round=$round claimed=$claimed lastRound=$lastRoundAt"
}
