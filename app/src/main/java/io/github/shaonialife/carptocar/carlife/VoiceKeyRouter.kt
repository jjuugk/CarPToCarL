package io.github.shaonialife.carptocar.carlife

/**
 * 车机语音键状态机（2026-11-30 按用户新规格重写）。
 *
 * 两路输入统一成内部「按下 / 松开」事件：
 *  - AirPlay `requestSiri`：`2`=按下、`3`=松开、`1`（预热）忽略；
 *  - HID 消费页语音键 `0xCF`：按下 / 松开（[onHidDown] / [onHidUp]）。
 *
 * 手势（对讲 PTT 语义）：
 *  - **按下瞬间立即启动**，同时开 60s 租约兜底，不再等 500ms 长按确认；
 *  - 语音仍在活跃时**再次按下 = 关闭**（直接发 VR_STOP）；
 *  - 松手只有按住时长落在 [STOP_MIN_HOLD_MILLIS]～[STOP_MAX_HOLD_MILLIS] 才发 VR_STOP；
 *    短按松手**不打断**语音，交给引擎的 `语音=0` 或租约收尾。
 *
 * 下发链路：`0x68008` 硬键（`VR_START=0x21` / `VR_STOP=0x22`）由外部走 **9340 touch 通道**；
 * 发完 START 后 [FALLBACK_MILLIS] 内没等到引擎 `MD_MODULE_STATUS` 的 `语音=1`，
 * 再走命令通道补一条 `0x10066 HU_VOICE_CONTROL` 启动指令（[sendVoiceControl]）。
 *
 * 引擎状态同步：VR=1 刷新租约，VR=0 视为会话结束（只清状态，不补发停止）。
 * `iAP2 0x6803 STOP_HID` 只静默清按住态（[onStopHid]），不伪造松开。
 *
 * 本类只做纯状态判定，不碰 socket；真正写 socket 由 [send] / [sendVoiceControl]
 * 回调决定在哪个线程执行。
 */
class VoiceKeyRouter(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val send: (Int) -> Unit,
    /** 800ms 内未见 `语音=1` 时补的 `0x10066`（命令通道）。 */
    private val sendVoiceControl: () -> Unit = {},
    private val log: (String) -> Unit = {},
    /** 用户说完（1.5s～15s 松手确认结束）后通知上层，用于等回答播完再处理音频。 */
    private val onVoiceEnd: () -> Unit = {},
    /** 可注入的延时调度；JVM 单测传假实现即可，绝不触碰 Android Looper。 */
    scheduleDelay: ((Long, () -> Unit) -> Unit)? = null,
) {
    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val scheduler: (Long, () -> Unit) -> Unit =
        scheduleDelay ?: { delay, action -> handler.postDelayed(action, delay) }

    companion object {
        /** `AirPlayCommon.h` 的 AirPlaySiriAction：1 预热，不当作按下。 */
        const val SIRI_ACTION_PREWARM = 1

        /** 车机按下语音键。 */
        const val SIRI_ACTION_DOWN = 2

        /** 车机松开语音键。 */
        const val SIRI_ACTION_UP = 3

        /** 松手发停止的下限：短于这个时长算短按，不打断语音。 */
        const val STOP_MIN_HOLD_MILLIS = 1_500L

        /** 松手发停止的上限：超长按超出手势区间，交给租约/引擎收尾。 */
        const val STOP_MAX_HOLD_MILLIS = 15_000L

        /** 没有引擎状态回报时靠租约收尾：宁可早收，别让麦克风一直被占。 */
        const val LEASE_MILLIS = 60_000L

        /** START 之后等引擎 `语音=1` 的窗口，过期补 `0x10066`。 */
        const val FALLBACK_MILLIS = 800L
    }

    /** 本次按下的时刻（0 = 没有按下状态）。 */
    private var pressedAt = 0L

    /** 最近一次启动的时刻，用于过滤「启动尚未确认时」的陈旧 `语音=0` 上报。 */
    private var startedAt = 0L

    /** 当前是否处于「已启动、等结束」状态。 */
    @Volatile
    private var active = false

    /** 本次启动是否已经收到引擎 `语音=1`（收到后 800ms 兜底不再补 0x10066）。 */
    private var startConfirmed = false

    /** 租约令牌：每次启动/续租自增，旧租约到点后不再补结束键。 */
    private var leaseToken = 0L

    /** 兜底令牌：每次启动自增，旧兜底任务作废。 */
    private var fallbackToken = 0L

    @Synchronized
    fun onSiriAction(action: Int?) {
        when (action) {
            SIRI_ACTION_PREWARM -> log("VOICE-BUTTON: requestSiri=1 预热（忽略）")

            SIRI_ACTION_DOWN -> {
                log("VOICE-BUTTON: requestSiri=2 按下")
                onPress("requestSiri=2")
            }

            SIRI_ACTION_UP -> {
                log("VOICE-BUTTON: requestSiri=3 松开")
                onRelease("requestSiri=3")
            }

            else -> log("VOICE-BUTTON: 未识别的 siriAction=$action（忽略）")
        }
    }

    /** HID Consumer `0xCF` 兜底入口：按下。 */
    @Synchronized
    fun onHidDown(source: String = "0xCF") {
        log("VOICE-BUTTON: HID $source 按下")
        onPress("HID $source")
    }

    /** HID Consumer `0xCF` 兜底入口：松开。 */
    @Synchronized
    fun onHidUp(source: String = "0xCF") {
        log("VOICE-BUTTON: HID $source 松开")
        onRelease("HID $source")
    }

    /**
     * iAP2 `0x6803 STOP_HID`：车机要求停止 HID 上报。
     *
     * 只静默清掉「按住中」的记账，**不当作松开**、不发 VR_STOP——
     * 否则车机只是停上报，我们就误发一条停止语音，把正在说的助手掐掉。
     */
    @Synchronized
    fun onStopHid() {
        if (pressedAt != 0L) {
            pressedAt = 0L
            log("VOICE-BUTTON: 收到 0x6803 STOP_HID——静默清按住态（不伪造松开）")
        }
    }

    /**
     * 引擎 `MD_MODULE_STATUS` 的 VR 模块状态（`语音=1/0`）。
     *
     * - `1`：本次启动确认生效（800ms 兜底作废），并把租约续上 60s；
     * - `0`：会话结束，清租约。启动后 800ms 内的 `语音=0` 视为连接初期的陈旧上报，忽略。
     */
    @Synchronized
    fun onEngineVoice(engineActive: Boolean) {
        if (engineActive) {
            val wasConfirmed = startConfirmed
            startConfirmed = true
            if (!active) active = true
            val token = ++leaseToken
            scheduleLease(token)
            log(
                if (wasConfirmed) {
                    "VOICE-BUTTON: 引擎语音=1 → 续租 ${LEASE_MILLIS / 1000}s"
                } else {
                    "VOICE-BUTTON: 引擎语音=1 → 启动已确认（800ms 兜底作废），租约 ${LEASE_MILLIS / 1000}s"
                },
            )
            return
        }
        if (!active) return
        val sinceStart = if (startedAt != 0L) nowMillis() - startedAt else Long.MAX_VALUE
        if (!startConfirmed && sinceStart < FALLBACK_MILLIS) {
            log("VOICE-BUTTON: 引擎语音=0（启动后 ${sinceStart}ms，尚未确认）——按陈旧上报忽略")
            return
        }
        active = false
        startConfirmed = false
        leaseToken++
        fallbackToken++
        log("VOICE-BUTTON: 引擎语音=0 → 语音会话结束，清租约（不发 VR_STOP）")
    }

    /** 新一轮会话：别把上一轮的按下/租约带过来。 */
    @Synchronized
    fun reset() {
        pressedAt = 0L
        startedAt = 0L
        startConfirmed = false
        active = false
        leaseToken++
        fallbackToken++
    }

    @Synchronized
    private fun onPress(source: String) {
        val now = nowMillis()
        if (pressedAt != 0L) {
            log("VOICE-BUTTON: $source 重复按下（已在按住中，忽略）")
            return
        }
        if (active) {
            // 「再次按即关闭」：语音还活着，这一次按下当成关闭动作。
            pressedAt = 0L
            active = false
            startConfirmed = false
            leaseToken++
            fallbackToken++
            send(CarLifeProtocol.HardKey.VR_STOP)
            log("VOICE-BUTTON: $source 语音仍在活跃 → 再次按即关闭，发 VR_STOP（2c/34）")
            return
        }
        pressedAt = now
        startedAt = now
        startConfirmed = false
        active = true
        send(CarLifeProtocol.HardKey.VR_START)
        val token = ++leaseToken
        val fbToken = ++fallbackToken
        scheduleLease(token)
        scheduleFallback(token, fbToken)
        log(
            "VOICE-BUTTON: $source 立即启动语音（0x68008 VR_START/0x21 → touch 通道），" +
                "租约 ${LEASE_MILLIS / 1000}s；${FALLBACK_MILLIS}ms 内等引擎「语音=1」",
        )
    }

    @Synchronized
    private fun onRelease(source: String) {
        val downAt = pressedAt
        pressedAt = 0L
        if (downAt == 0L) {
            log("VOICE-BUTTON: $source 松开但没有按住记录（已用于关闭或已 STOP_HID），不发停止")
            return
        }
        val held = nowMillis() - downAt
        if (!active) {
            log("VOICE-BUTTON: $source 松开（按住 ${held}ms），语音已不在活跃态——不发停止")
            return
        }
        when {
            held < STOP_MIN_HOLD_MILLIS ->
                log(
                    "VOICE-BUTTON: $source 短按松开（${held}ms < ${STOP_MIN_HOLD_MILLIS}ms）——" +
                        "不打断语音，交给引擎「语音=0」或租约收尾",
                )

            held > STOP_MAX_HOLD_MILLIS ->
                log(
                    "VOICE-BUTTON: $source 超长按松开（${held}ms > ${STOP_MAX_HOLD_MILLIS}ms）——" +
                        "超出手势区间，不发停止，交给租约收尾",
                )

            else -> {
                active = false
                startConfirmed = false
                leaseToken++
                fallbackToken++
                send(CarLifeProtocol.HardKey.VR_STOP)
                log("VOICE-BUTTON: $source 按住 ${held}ms 松手（PTT 区间）→ 发 VR_STOP（34）收尾")
                onVoiceEnd()
            }
        }
    }

    private fun scheduleLease(token: Long) {
        scheduler(LEASE_MILLIS) {
            synchronized(this) {
                if (active && leaseToken == token) {
                    active = false
                    startConfirmed = false
                    send(CarLifeProtocol.HardKey.VR_STOP)
                    log("VOICE-BUTTON: ${LEASE_MILLIS / 1000}s 租约到期——补发结束键（34）")
                }
            }
        }
    }

    private fun scheduleFallback(token: Long, fbToken: Long) {
        scheduler(FALLBACK_MILLIS) {
            synchronized(this) {
                if (active && leaseToken == token && fallbackToken == fbToken && !startConfirmed) {
                    log(
                        "VOICE-BUTTON: ${FALLBACK_MILLIS}ms 内未见引擎「语音=1」——" +
                            "补发 0x10066 HU_VOICE_CONTROL（命令通道兜底）",
                    )
                    sendVoiceControl()
                }
            }
        }
    }
}
