package io.github.shaonialife.carptocar.util

import android.content.Context

/**
 * 息屏卡顿「一次性定性」的共享诊断状态（2026-12-02）。
 *
 * 目的：把「锁屏时刻」「锁是否持有」「音频停顿」三条独立线索并到同一条时间轴上。
 * 改动前日志只有停顿结果（`AUDIO: 静音停顿 3015ms`），既没有屏幕事件，
 * 也不知道锁在不在，只能靠猜。四点改动后一次导出即可按下表定论：
 *
 * | 组合 | 结论 |
 * |---|---|
 * | `SCREEN=OFF` 后紧跟停顿 + 全模块日志真空 | 锁屏触发系统级冻结 |
 * | 停顿但其他模块日志不断、只有 AUDIO 断 | 音频线程/音频源被单独挂起 |
 * | 停顿行 `cpu=H wifi=H` 仍冻结 | 唤醒锁被 ROM 无视，不是代码能修 |
 * | 停顿行 `pcmAlive=0` | 音频源没给数据，链路本身没问题 |
 *
 * ## 为什么自己存状态而不每次去读系统
 *
 * 广播接收器、服务、音频线程分属不同组件，读系统状态要 Context 且耗时；
 * 这里用 `@Volatile` 缓存，写入方只有 SenderApp 的屏幕广播和 CarPlayService，
 * 读取方是音频停顿日志。冻结时所有线程一起挂起，恢复后第一件事就是读这些字段，
 * 正好还原冻结瞬间的屏幕与锁状态。
 *
 * ## 单测安全
 *
 * [inlineSnapshot] 只依赖 `System.nanoTime()`（JVM 可用），不碰 `SystemClock`，
 * 因此 `AudioSender` 的 JVM 单测即使触发静音停顿日志也不会因 Android stub 崩溃。
 */
object ScreenStateDiag {
    /** 当前屏幕状态。进程启动时未知，按「亮屏」初始化（无 SCREEN 广播前不误报息屏）。 */
    @Volatile
    var screenOn: Boolean = true
        private set

    /** CPU 唤醒锁是否持有。 */
    @Volatile
    var cpuLockHeld: Boolean = false
        private set

    /** Wi-Fi 低延迟锁是否持有。 */
    @Volatile
    var wifiLockHeld: Boolean = false
        private set

    /** 上一次屏幕事件到达时刻（System.nanoTime，单调）。0 = 本进程还没收到过。 */
    @Volatile
    private var lastScreenEventNanos: Long = 0L

    /** 上一次屏幕事件的标签，用于日志里写清自上一条是什么。 */
    @Volatile
    private var lastScreenEventLabel: String = "INIT"

    /**
     * 收到 `ACTION_SCREEN_ON/OFF` 时调用。
     *
     * `gap` 是**广播到达间隔**（单调时钟），不是屏幕状态变化的真实间隔：
     * 进程被冻结时广播同样会迟到，迟到的差距本身就是冻结的间接证据——
     * 正常的两次锁屏/解锁间隔通常是几十秒到几分钟，若 gap 恰好是 3 秒量级，
     * 说明广播在冻结恢复后才送到。
     */
    fun onScreenEvent(
        context: Context,
        on: Boolean,
    ) {
        val now = System.nanoTime()
        val previous = lastScreenEventNanos
        val gapMillis = if (previous == 0L) -1L else (now - previous) / 1_000_000L
        lastScreenEventNanos = now
        lastScreenEventLabel = if (on) "ON" else "OFF"
        screenOn = on
        DebugFileLog.append(
            context,
            "DIAG: SCREEN=${lastScreenEventLabel}" +
                " gap=${gapMillis}ms" +
                " cpu=${held(cpuLockHeld)} wifi=${held(wifiLockHeld)}",
        )
    }

    /**
     * 锁状态变化后调用。[context] 非空时额外写一行 `DIAG: LOCK`；
     * 周期刷新传 null，只更新字段不刷日志。
     */
    fun onLocksChanged(
        context: Context? = null,
        cpu: Boolean,
        wifi: Boolean,
    ) {
        cpuLockHeld = cpu
        wifiLockHeld = wifi
        if (context != null) {
            DebugFileLog.append(
                context,
                "DIAG: LOCK cpu=${held(cpu)} wifi=${held(wifi)}",
            )
        }
    }

    /**
     * 给 `AUDIO: 静音停顿` 行追加的单行归因字段。
     *
     * `screenAge` = 距上一条屏幕事件过去了多久；负值表示本进程还没收到过屏幕广播
     * （例如导出的是旧版本会话，或广播被 ROM 拦掉）。
     */
    fun inlineSnapshot(): String {
        val age =
            if (lastScreenEventNanos == 0L) {
                -1L
            } else {
                (System.nanoTime() - lastScreenEventNanos) / 1_000_000L
            }
        return "screen=${if (screenOn) "ON" else "OFF"}" +
            " cpu=${held(cpuLockHeld)} wifi=${held(wifiLockHeld)}" +
            " screenAge=${age}ms"
    }

    private fun held(value: Boolean): String = if (value) "H" else "-"
}
