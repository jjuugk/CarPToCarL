package io.github.shaonialife.carptocar.carplay.airplay

import io.github.shaonialife.carptocar.carplay.media.audio.AudioCompatExperiment
import io.github.shaonialife.carptocar.carplay.media.video.VideoSender
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 资源归属 → 屏幕/音频流启停，全部串行在一条工作线程上：事件读线程要立即应答车机的
 * `changeModes`，不能等 SETUP/RECORD/TEARDOWN 这些阻塞 RTSP。
 *
 * 车机借走屏幕（倒车影像/雷达 PDC）不是会话断开：默认按 `TEARDOWN` 屏幕流、归还或收到
 * `requestUI` 后重新 `SETUP` + `RECORD` 恢复画面；**实验开关**（[keepScreenStreamOnTake]）
 * 打开时改为保留视频流、只承认归属不是手机，归还后补关键帧即可——车机反复改判时不再付
 * 每次都重建的代价（别克 6369 实测每轮 100~170ms 就被夺，一帧留不住）。
 * 主音频同理：手机持有且有播放意图才起音频流，车机接管/静音借走时退役，归还后按播放意图恢复。
 */
internal class CarPlayResourceStreams(
    private val client: AirPlayClient,
    private val sessionKey: ByteArray?,
    private val displayUuid: String?,
    private val audioIntent: CarPlayAudioIntent,
    initialSender: VideoSender?,
    private val createSender: (AirPlayClient.ScreenStreamInfo) -> VideoSender,
    /** 仪表屏（Alt Screen）目标 uuid；null = 车机未声明 altScreen 或不具备第二块屏。 */
    private val altDisplayUuid: String? = null,
    initialAltSender: VideoSender? = null,
    /** 恢复主屏时顺带重建仪表屏流；null = 不投仪表屏。 */
    private val createAltSender: ((AirPlayClient.ScreenStreamInfo) -> VideoSender)? = null,
    /** 仪表屏发送器被替换 / 退役 / 启动失败时同步会话字段（null = 当前无仪表屏流）。 */
    private val onAltSenderChanged: (VideoSender?) -> Unit = {},
    /** [streamKept] = true 表示实验开关生效、视频流被保留（调用方不要 detach 采集）。 */
    private val onScreenPaused: (Boolean) -> Unit,
    /** [soft] = true 表示沿用现有视频流（没有重新 SETUP），只需补关键帧与重武装 HID。 */
    private val onScreenResumed: (VideoSender, Boolean) -> Boolean,
    /** true = 起音频流并激活，false = 退役；返回此后音频流是否仍在推。 */
    private val onAudioOwnership: (Boolean) -> Boolean,
    private val onFailure: (String) -> Unit,
    private val log: (String) -> Unit,
    /** 本轮会话是否具备可发送的导航独立音频流能力；false 时仅为导航意图不借用主音频。 */
    private val canPlayNavigationAudio: () -> Boolean = { true },
    /** 单调时钟（只用于日志里的「存活多久 / 等了多久」，可注入便于单测）。 */
    private val nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {

    private val worker =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "carplay-resource-streams").apply { isDaemon = true }
        }

    /**
     * 屏幕申请的重试定时器。车机「还屏 → 几十毫秒内又借走」时，SETUP 期间归属会再翻一次，
     * 恢复挂载被拒；旧代码把这次请求彻底丢掉，只能等车机下一次 requestUI，概率性再也不来。
     * 这里让请求带次数地活一小会儿，等车机抖动过去再试一次。
     */
    private val retryScheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "carplay-resource-retry").apply { isDaemon = true }
        }

    /** 每次新请求或放弃请求都 +1，让已经排队的旧重试自动失效。 */
    @Volatile
    private var retryGeneration = 0

    @Volatile
    private var closed = false

    // 以下状态只在工作线程上读写
    private var sender: VideoSender? = initialSender
    private var altSender: VideoSender? = initialAltSender
    private var screenNegotiated = initialSender != null
    private var altNegotiated = initialAltSender != null
    private var screenStreaming = false
    private var screenStarted = false
    private var audioStarted = false
    private var audioActive = false
    private var screenRequested = initialSender == null
    private var screenRequestFromCarUi = false
    /** 只在工作线程上读写；申请未被接受/恢复被拒后的剩余重试次数。 */
    private var screenRequestAttempts = 0

    /** 下一次允许做「申请主屏 / 屏幕 SETUP」的最早时刻（elapsedRealtime）；防止密集 changeModes 绕过延迟重试。 */
    private var nextScreenActionAtMs = 0L

    /** 是否已排了一个「冷却到期唤醒」任务，避免重复排入。 */
    private var cooldownWakePending = false

    /**
     * 实验开关下的「软挂起」：归属已不是手机，但视频流没拆、编码器还在跑。
     *
     * 与 [screenPaused] 的区别：后者 = 流已 TEARDOWN，恢复要重新 SETUP；这里只等归属回来。
     */
    private var softHold = false

    // 诊断计数（只在工作线程上读写）：一轮会话里「让屏 → 等 → 起流 → 又被抢」到底循环了几次、
    // 每次送流实际活了多久。没有这两个数就只能靠人工比对时间戳，且看不出「越抢越快」。
    @Volatile private var screenLosses = 0
    @Volatile private var screenResumes = 0
    private var streamStartedAtMs = 0L

    /** 连接阶段卡片只读：让屏次数 / 重新起流次数（工作线程写，UI 每 1s 取一次）。 */
    val screenLossCount: Int get() = screenLosses
    val screenResumeCount: Int get() = screenResumes
    private var waitStartedAtMs = 0L
    /** 仅在导航流不可用且跳过借用时记录一次，避免每条播报包刷屏。 */
    private var navBorrowSkippedLogged = false

    /** 车机持有主屏、视频暂停中（控制会话仍在）。 */
    @Volatile
    var screenPaused = initialSender == null
        private set

    /** 首次 RECORD 与挂载完成后接管屏幕流。 */
    fun activate(initialScreenAttached: Boolean) =
        post {
            screenStarted = true
            screenStreaming = initialScreenAttached && sender?.isRunning == true
            if (sender == null) onScreenPaused(false) else streamStartedAtMs = nowMs()
        }

    /** 建链阶段的音频处理完成后接管音频流；[initialAudioActive] = 音频已随 RECORD 激活。 */
    fun activateAudio(initialAudioActive: Boolean) =
        post {
            audioStarted = true
            audioActive = initialAudioActive
        }

    /**
     * 视频数据通道异常断开、但 AirPlay 控制会话仍存活时：只恢复屏幕流，不拆整轮会话。
     * 当前车机正借着屏（倒车等）时，归属归还的 `changeModes` 会触发 `reconcile` 继续恢复。
     */
    fun recoverScreenStream(reason: String) =
        post {
            retryGeneration++
            screenRequestAttempts = 0
            softHold = false
            screenStreaming = false
            screenPaused = true
            runCatching { sender?.stop() }
            sender = null
            screenNegotiated = false
            screenRequested = true
            screenRequestFromCarUi = true
            log("MODE: 屏幕流原地恢复（$reason）——保留控制会话与配对，不拆整轮 CarPlay")
            onScreenPaused(false)
        }

    /** 申请主屏；[fromRequestUi] = 车机 `requestUI` 主动请回手机画面。 */
    fun requestScreen(fromRequestUi: Boolean = false) =
        post {
            retryGeneration++
            screenRequestAttempts = 0
            screenRequested = true
            if (fromRequestUi) screenRequestFromCarUi = true
        }

    /** 车机改判资源或源端播放意图变化后对齐屏幕/音频流。 */
    fun reconcile() = post {}

    fun close() {
        closed = true
        screenPaused = true
        retryGeneration++
        worker.shutdownNow()
        retryScheduler.shutdownNow()
    }

    private fun alive(): Boolean = !closed && !client.cancelled && client.controlSessionAlive

    private fun post(update: () -> Unit) {
        if (closed) return
        worker.execute {
            update()
            if (!alive()) return@execute
            try {
                if (screenStarted) applyScreen()
                if (audioStarted && alive()) applyAudio()
            } catch (error: Exception) {
                if (alive()) {
                    log("MODE: 资源切换异常（保留 CarPlay 会话与控制通道）- ${error.message ?: error.javaClass.simpleName}")
                    if (screenStarted) rearmScreenRequest("资源切换异常")
                }
            }
        }
    }

    private fun fail(reason: String) {
        log("MODE: 资源流故障 - $reason")
        onFailure(reason)
    }

    private fun applyScreen() {
        var published = false
        val fromUi = screenRequestFromCarUi
        if (screenRequested && !client.phoneOwnsScreen) {
            when {
                // 只有实验开关打开时才尊重「车机还借着屏」；常规模式保留原有
                // overrideBorrow 行为（requestUI 能越过借用拿回画面），不能在这里改掉。
                (keepScreenStreamOnTake && client.screenBorrowedByCar) || client.screenTakeBlocked -> {
                    log(
                        "MODE: 屏幕申请被车机约束挡住——放弃本次请求" +
                            "（尊重借屏开关=$keepScreenStreamOnTake 车机借屏=${client.screenBorrowedByCar}" +
                            " 接管禁抢=${client.screenTakeBlocked}）· ${client.resourceDescription}",
                    )
                    clearScreenRequest()
                }
                // 保留流模式下，普通切窗 Take（transferType=1，非借用、非 requestUI）不主动 modesChanged
                // 抢屏：抢屏后紧跟着的改判风暴容易触发车机重启 iAP2 隧道。让流活着挂起，等归属归还或 requestUI。
                keepScreenStreamOnTake && !fromUi -> {
                    log(
                        "MODE: 保留流模式下尊重车机占用（普通切窗不主动抢屏）——保留视频流，等归属归还或 requestUI" +
                            " · ${client.resourceDescription}",
                    )
                    clearScreenRequest()
                }
                nowMs() < nextScreenActionAtMs -> {
                    // 冷却中：事件流再密集也不发 modesChanged / SETUP，只排一个到期唤醒。
                    scheduleCooldownWake(nextScreenActionAtMs - nowMs())
                    return
                }
                else -> {
                    published = client.acquireScreenResource(fromUi, respectBorrow = keepScreenStreamOnTake)
                    log("MODE: 申请主屏 fromRequestUi=$fromUi acquired=$published")
                    nextScreenActionAtMs = nowMs() + SCREEN_REQUEST_RETRY_DELAY_MS
                    if (published) {
                        clearScreenRequest()
                    } else if (screenRequestAttempts < MAX_SCREEN_REQUEST_RETRIES) {
                        screenRequestAttempts++
                        scheduleScreenRetry("申请未被接受")
                        return
                    } else {
                        log("MODE: 屏幕申请连续 ${screenRequestAttempts + 1} 次未被接受——放弃")
                        clearScreenRequest()
                    }
                }
            }
        }
        val owned = client.phoneOwnsScreen
        if (owned && screenStreaming) {
            screenPaused = false
            clearScreenRequest()
            return
        }
        if (!owned && !screenNegotiated) return
        // 车机改判后复述一次当前归属（已由本机申请发布过的除外）
        if (!published) client.republishModes()
        if (softHoldScreen(owned)) return
        // 普通 SETUP 恢复路径同样走冷却节流（changeModes 风暴不能绕过退避连续 SETUP/TEARDOWN）
        if (owned && nowMs() < nextScreenActionAtMs) {
            scheduleCooldownWake(nextScreenActionAtMs - nowMs())
            return
        }
        if (screenNegotiated && !retireScreen(if (owned) "屏幕未挂载" else "让出主屏")) return
        if (owned) {
            nextScreenActionAtMs = nowMs() + SCREEN_REQUEST_RETRY_DELAY_MS
            resumeScreen()
            if (screenStreaming) clearScreenRequest()
        }
    }

    /** 冷却到期后的单次唤醒：不改动重试计数与请求标志，只重新跑一次 `applyScreen`。 */
    private fun scheduleCooldownWake(delayMs: Long) {
        if (cooldownWakePending) return
        cooldownWakePending = true
        val generation = retryGeneration
        retryScheduler.schedule(
            {
                cooldownWakePending = false
                worker.execute {
                    if (!closed && alive() && generation == retryGeneration) {
                        applyScreen()
                    }
                }
            },
            delayMs.coerceAtLeast(50L),
            TimeUnit.MILLISECONDS,
        )
    }

    /** 请求已达成或已被放弃：作废可能还排着的重试，同时清掉一次性 `requestUI` 标记（不跨事件残留抢屏权限）。 */
    private fun clearScreenRequest() {
        retryGeneration++
        screenRequested = false
        screenRequestAttempts = 0
        screenRequestFromCarUi = false
    }

    private fun scheduleScreenRetry(reason: String) {
        val generation = ++retryGeneration
        retryScheduler.schedule(
            {
                worker.execute {
                    if (generation == retryGeneration && alive() && screenRequested) {
                        log(
                            "MODE: 屏幕请求重试（$reason）第 $screenRequestAttempts 次" +
                                " · ${client.resourceDescription}",
                        )
                        applyScreen()
                    }
                }
            },
            SCREEN_REQUEST_RETRY_DELAY_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    /** SETUP 期间车机又改判导致恢复被拒时，把请求留下来等它抖动过去。 */
    private fun rearmScreenRequest(reason: String) {
        if (screenRequestAttempts >= MAX_SCREEN_REQUEST_RETRIES) {
            log("MODE: $reason 且重试已用尽——放弃本次请求")
            clearScreenRequest()
            return
        }
        screenRequestAttempts++
        screenRequested = true
        scheduleScreenRetry(reason)
    }

    /**
     * 实验开关 `keepScreenStreamOnTake`：车机占屏/还屏时**不拆流**，只切换归属与计数。
     *
     * @return true = 已按软挂起/软恢复处理完，调用方不要再走 TEARDOWN/SETUP。
     */
    private fun softHoldScreen(owned: Boolean): Boolean {
        if (!keepScreenStreamOnTake) {
            // 开关在会话中途被关掉：软挂起的流要退回常规路径，由调用方拆干净
            if (softHold) {
                log("MODE: 保留视频流开关已关闭——软挂起退回常规让屏")
                softHold = false
            }
            return false
        }
        val current = sender
        if (current == null || !current.isRunning || !screenNegotiated) return false
        if (!owned) {
            if (softHold) return true
            softHold = true
            screenPaused = true
            screenStreaming = false
            waitStartedAtMs = nowMs()
            screenLosses++
            val aliveMs = if (streamStartedAtMs == 0L) -1L else nowMs() - streamStartedAtMs
            log(
                "MODE: 车机占用主屏——保留视频流（实验开关：不 TEARDOWN、不停编码器）" +
                    " · 本轮第 $screenLosses 次让屏" +
                    if (aliveMs >= 0) " · 这次送流已活 ${aliveMs}ms" else "",
            )
            onScreenPaused(true)
            return true
        }
        if (!softHold) return false
        softHold = false
        screenPaused = false
        screenStreaming = true
        val waited = if (waitStartedAtMs == 0L) -1L else nowMs() - waitStartedAtMs
        waitStartedAtMs = 0L
        streamStartedAtMs = nowMs()
        screenResumes++
        log(
            "MODE: 主屏归还——沿用现有视频流（实验开关）· 补关键帧 + 重武装 HID" +
                if (waited >= 0) " · 车机占屏 ${waited}ms" else "",
        )
        if (!onScreenResumed(current, true)) {
            log("MODE: 沿用现有视频流被拒——退回重申请屏幕流")
            screenStreaming = false
            softHold = false
            if (!retireScreen("沿用视频流被拒")) return true
            resumeScreen()
        }
        return true
    }

    private fun retireScreen(reason: String): Boolean {
        // 本轮流活了多久：车机「给屏→抢屏」的间隔就藏在这个数里。反复在 100~300ms
        // 被杀说明是它一收到我们的帧就出事，而不是用户切走。
        val aliveMs = if (streamStartedAtMs == 0L) -1L else nowMs() - streamStartedAtMs
        streamStartedAtMs = 0L
        waitStartedAtMs = nowMs()
        softHold = false
        screenLosses++
        log(
            "MODE: 停止屏幕流（$reason）· 本轮第 $screenLosses 次让屏" +
                if (aliveMs >= 0) " · 这次送流活了 ${aliveMs}ms" else "",
        )
        screenPaused = true
        screenStreaming = false
        onScreenPaused(false)
        sender?.stop()
        sender = null
        screenNegotiated = false
        // 仪表屏随主屏一起让出：停止发送并拆掉 type=111 流，主屏归还后成对恢复。
        altSender?.stop()
        altSender = null
        if (altNegotiated) {
            client.teardownStream(TYPE_ALT_SCREEN, altDisplayUuid)
            altNegotiated = false
        }
        onAltSenderChanged(null)
        if (!client.teardownStream(TYPE_SCREEN, displayUuid)) {
            // 单流 TEARDOWN 失败不杀掉整轮会话：车机借屏时固件常不答或回非 200。
            log("MODE: 主屏 TEARDOWN 未获确认——保留控制会话，继续按归属协调（不拆整轮 CarPlay）")
            return alive()
        }
        return alive()
    }

    private fun resumeScreen() {
        if (!client.phoneOwnsScreen) {
            log("MODE: SETUP 前归属已被车机收回——本轮不发 SETUP，等下一次归属变化")
            screenStreaming = false
            screenPaused = true
            return
        }
        val screen = client.runScreenStream(sessionKey, displayUuid)
        if (screen == null) {
            log("MODE: 主屏资源归还后 SETUP 失败——保留会话，稍后自动重试")
            screenStreaming = false
            screenPaused = true
            screenNegotiated = false
            if (alive()) rearmScreenRequest("主屏资源归还后 SETUP 失败")
            return
        }
        if (!alive()) return
        // 仪表屏流（type=111）：只在车机声明 altScreen 时重建；失败只丢仪表屏，不影响主屏恢复
        val altScreen =
            if (altDisplayUuid != null && createAltSender != null) {
                client.runAltScreenStream(sessionKey, altDisplayUuid)?.also {
                    if (!alive()) return
                }
            } else {
                null
            }
        if (altDisplayUuid != null && createAltSender != null && altScreen == null) {
            log("MODE: 仪表屏流恢复 SETUP 失败——本次仅恢复主屏")
        }
        val replacement = createSender(screen)
        // 先把仪表屏数据口连上（车机看门狗要求 RECORD 前端口已通），再走 RECORD
        var altReplacement: VideoSender? = null
        val altFactory = createAltSender
        if (altScreen != null && altFactory != null) {
            val created = runCatching { altFactory(altScreen) }.getOrNull()
            if (created != null && created.openDataPort()) {
                altReplacement = created
            } else {
                created?.stop()
                log("MODE: 仪表屏数据口未连通——本次仅恢复主屏")
            }
        }
        sender = replacement
        screenNegotiated = true
        if (!(replacement.openDataPort() && client.record() && replacement.startPassthrough())) {
            runCatching { replacement.stop() }
            sender = null
            screenStreaming = false
            screenPaused = true
            screenNegotiated = false
            altReplacement?.stop()
            altSender = null
            altNegotiated = false
            onAltSenderChanged(null)
            log("MODE: 主屏资源归还后视频通道未能恢复——保留会话，稍后自动重试")
            if (alive()) rearmScreenRequest("主屏资源归还后视频通道未能恢复")
            return
        }
        if (altReplacement != null) {
            if (altReplacement.startPassthrough()) {
                altSender = altReplacement
                altNegotiated = true
                log("MODE: 仪表屏投屏已恢复（type=111，原样镜像主画面）")
            } else {
                altReplacement.stop()
                log("MODE: 仪表屏直通启动失败——本次仅恢复主屏")
            }
        }
        // 先同步会话字段再挂载源：attach 会立刻回放缓存帧，仪表屏必须已经就绪
        onAltSenderChanged(altSender)
        if (!onScreenResumed(replacement, false)) {
            // SETUP/RECORD 期间车机又改判（日志里的 RVC_END → POPUP 只隔 20ms）：
            // 回调因为 !phoneOwnsScreen 拒绝挂载。旧代码拆完流就结束，只能等下一轮
            // requestUI；车机不来就一直黑屏。这里保留请求，抖动过去后再试一次。
            retireScreen("屏幕恢复挂载被拒")
            rearmScreenRequest("恢复挂载被拒")
            return
        }
        val waited = if (waitStartedAtMs == 0L) -1L else nowMs() - waitStartedAtMs
        waitStartedAtMs = 0L
        streamStartedAtMs = nowMs()
        screenResumes++
        log(
            "MODE: 主屏恢复 · 第 $screenResumes 次起流" +
                if (waited >= 0) " · 车机占屏 ${waited}ms" else "",
        )
        screenStreaming = true
        screenPaused = false
    }

    private fun applyAudio() {
        val media = audioIntent.media
        val rawNavigation = audioIntent.navigation
        val navSupported = !rawNavigation || canPlayNavigationAudio()
        if (rawNavigation && !navSupported && !media && !navBorrowSkippedLogged) {
            navBorrowSkippedLogged = true
            log("AUDIO-INTENT: 车机无可用导航独立音频流，跳过主音频临时借用（避免误静音原车音源）")
        } else if (navSupported) {
            navBorrowSkippedLogged = false
        }
        // 音频兼容实验 B：对所有车型生效，拨了就算。判据在 applyAudio 里现算——切换
        // 档位后下次 reconcile 就按新策略，不必重连。OFF 时与改动前逐字节一致。
        val plan =
            planAudioStep(
                media = media,
                navigation = rawNavigation,
                canPlayNavigationAudio = navSupported,
                phoneOwnsAudio = client.phoneOwnsAudio,
                phoneBorrowsAudio = client.phoneBorrowsAudio,
                borrowMediaAudio = AudioCompatExperiment.current.borrowAudio,
            )
        val acquirePriority = plan.acquirePriority
        if (acquirePriority != null) {
            val acquired =
                client.acquireAudioResource(
                    acquirePriority,
                    temporary = plan.acquireTemporary,
                )
            log(
                "AUDIO-INTENT: media=$media navigation=${plan.effectiveNavigation} " +
                    "acquired=$acquired ${client.resourceDescription}" +
                    if (plan.borrowMediaAudio) " · 音频兼容实验 B：媒体按临时借用申请" else "",
            )
        }
        if (plan.releaseBorrow) {
            // 导航播报结束：先停音频流，再把临时借用的主音频还给车机
            if (audioActive) audioActive = onAudioOwnership(false)
            if (!audioActive) client.releaseAudioBorrow()
        }
        val wanted = client.phoneOwnsAudio && (audioActive || media || plan.effectiveNavigation)
        if (wanted != audioActive) audioActive = onAudioOwnership(wanted)
    }

    internal data class AudioStepPlan(
        val effectiveNavigation: Boolean,
        val acquirePriority: Int?,
        val acquireTemporary: Boolean,
        val releaseBorrow: Boolean,
        /** 诊断标记：本次媒体申请走了音频兼容实验 B 的临时借用。 */
        val borrowMediaAudio: Boolean = false,
    )

    companion object {
        const val TYPE_SCREEN = 110L

        /** 仪表屏/副屏（Alt Screen）流类型。 */
        const val TYPE_ALT_SCREEN = 111L

        /** 车机「还屏 → 立刻又借走」的抖动窗口：1.5s 后重试（倒车 HMI 切换通常需要 1~3s），不连续抢。 */
        private const val SCREEN_REQUEST_RETRY_DELAY_MS = 1500L

        /** 最多重试 5 次：覆盖倒车影像退出的过渡态；真被约束挡住就留给下次 requestUI/changeModes。 */
        private const val MAX_SCREEN_REQUEST_RETRIES = 5

        /**
         * 纯状态转移决策：根据播放意图、导航流可用性与当前归属决定是否借用/申请/归还主音频。
         *
         * 当车机无可用导航独立流（例如 101/default 仅声明当前未编码的 Opus）时，导航播报本身无法送出，
         * 此时若仍临时借用主音频只会把原车收音机/媒体掐成静音却无播报声，因此将有效导航意图视作 false。
         */
        internal fun planAudioStep(
            media: Boolean,
            navigation: Boolean,
            canPlayNavigationAudio: Boolean,
            phoneOwnsAudio: Boolean,
            phoneBorrowsAudio: Boolean,
            /**
             * 音频兼容实验 B：媒体主音频也走临时借用（优先级仍是 USER，保证能借到），
             * 而不是永久 claim。默认 false —— 所有既有调用与单测保持原行为。
             *
             * `borrowForPhone(USER)` 在永久归属是车机时设 `phoneBorrowing=true`，此时
             * `entity == ENTITY_PHONE`，[startAudioChannel] 的 `phoneOwnsAudio` 门禁照过，
             * 音频流照常建；区别只在 `modesChanged` 里永久归属留车机、多一条借用标记。
             */
            borrowMediaAudio: Boolean = false,
        ): AudioStepPlan {
            val effectiveNavigation = navigation && canPlayNavigationAudio
            val shouldAcquire =
                (media || effectiveNavigation) && (!phoneOwnsAudio || (media && phoneBorrowsAudio))
            val acquirePriority =
                when {
                    !shouldAcquire -> null
                    media -> AirPlayResourceState.PRIORITY_USER
                    else -> AirPlayResourceState.PRIORITY_BACKGROUND
                }
            val releaseBorrow = !media && !effectiveNavigation && phoneBorrowsAudio
            return AudioStepPlan(
                effectiveNavigation = effectiveNavigation,
                acquirePriority = acquirePriority,
                acquireTemporary = shouldAcquire && (!media || borrowMediaAudio),
                releaseBorrow = releaseBorrow,
                borrowMediaAudio = shouldAcquire && media && borrowMediaAudio,
            )
        }

        /**
         * 车机拿走主屏时保留视频流（实验开关，默认关；持久化见 `DisplayPrefs`）。
         *
         * 放静态字段是因为它要能**即时生效**（连线中拨开关就改变下一轮处置），
         * 与 `CarLifeHijack.adaptiveTouchDomain` 同一套做法。
         */
        @Volatile
        var keepScreenStreamOnTake: Boolean = false
    }
}
