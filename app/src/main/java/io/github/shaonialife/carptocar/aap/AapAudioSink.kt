package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.media.sink.message.AudioStreamTypeOuterClass.AudioStreamType
import io.github.shaonialife.carptocar.protocol.media.AudioSink
import java.util.concurrent.atomic.AtomicBoolean
import net.prototux.aare.aap.channels.AudioChannel

/**
 * AA 协议的音频落点（实现主仓 [AudioSink] 契约）。
 *
 * CarLife 源的裸 PCM 经 LinkRouter 直通到这里，按 AA 协商出的配置重采样（44.1k → 48k，
 * 立体声/单声道互转），再装进带 10B 线路头的缓冲交给 [AudioChannel.sendPcm]。
 *
 * 媒体与播报由两个独立实例承载，attachChannels 时按 streamType 过滤（Media / Guidance），
 * feedPcm 投给自己列表里第一个 ready 的通道；目标采样率/声道数在 attach 时读出，避免每帧反射。
 *
 * 重采样用主仓**有状态**的 [io.github.shaonialife.carptocar.audio.PcmResampler]（Catmull-Rom，
 * 相位跨块连续）。不能用 :aap 里那个无状态线性版：它每块把相位重置为 0，44.1k→48k 时
 * 块边界周期性跳变，听感是「发毛/金属音」（CarPlay 路径早已因此换成有状态版）。
 *
 * ## 播报流的「按需 START」（[idleStopMs]，2026-12-11）
 *
 * 奥迪 MIB3 实测：GUIDANCE 流只要处于 START 状态（哪怕一帧数据都没有），车机就把方向盘/
 * 旋钮的音量旋钮绑到**导航音量**组，媒体音量调不动；播报结束后也不会自己交回媒体。
 * 标准 AA 应用的做法是「播报开始 START、静音一小段后 STOP」。所以播报实例走
 * [startOnRecord] = false + [idleStopMs] > 0：没有真人 PCM 就不 START，静默超过阈值就 STOP，
 * 下一次有 PCM 再 START。媒体实例保持历史行为（常开），逐字节不变。
 *
 * ## 首句播报（2026-12-11，1.3.17）
 *
 * 刚连上时不导航是常态，所以「没有 TTS 就没有 GUIDANCE START」正是要的行为。但通道从未
 * START 时 `started == false`，`sendPcm` 会把所有块直接丢掉——只靠「静默 STOP 过才 START」
 * 会让**第一句播报整段静音**。现在改为「通道没开就开」（[AudioChannel.startPlayback] 幂等），
 * 并把整块全 0 的数字静音视作静默（CarLife 播报间隙的零填充不许把流一直钉在 STARTED）。
 */
class AapAudioSink(
    /** 连续这么久没有新 PCM 就 STOP 这条流（下次有数据再 START）。0 = 常开（历史行为）。 */
    private val idleStopMs: Long = 0L,
    /** 会话就绪时是否立即 START。播报流传 false：等真的有 PCM 再 START。 */
    private val startOnRecord: Boolean = true,
) : AudioSink {
    private data class Target(
        val channel: AudioChannel,
        val rate: Int,
        val channels: Int,
    )

    @Volatile private var targets: List<Target> = emptyList()
    private val running = AtomicBoolean(false)
    private val pool = ArrayDeque<ByteArray>()
    private val clock = AapPcmClock()
    private var inputBytes = 0L
    private var sentBytes = 0L
    private var droppedBytes = 0L
    private var lastInputNs = 0L
    private var maxInputGapMs = 0L
    private var reportAtNs = 0L
    private var lastPtsUs = 0L
    /** 最近一次真的收到 PCM 的时刻（[idleStopMs] 的计时基准）。 */
    @Volatile private var lastFeedNs = 0L
    /** 已经因为静默 STOP 过这条流（下一次 PCM 要先 START）。 */
    @Volatile private var idleStopped = false
    /** 「通道没就绪导致播报被丢」只报一次，免得每块都刷日志。 */
    @Volatile private var notReadyLogged = false
    private var idleThread: Thread? = null
    private val resampler =
        io.github.shaonialife.carptocar.audio
            .PcmResampler()

    @Synchronized
    internal fun attachChannels(
        channels: List<AudioChannel>,
        accept: (AudioStreamType) -> Boolean = { true },
    ) {
        val next =
            channels
                .filter { accept(it.streamType) }
                .map { ch ->
                    val cfg = ch.config
                    Target(
                        channel = ch,
                        rate = cfg?.samplingRate?.takeIf { it > 0 } ?: 48_000,
                        channels = cfg?.numberOfChannels?.takeIf { it > 0 } ?: 2,
                    )
                }
        if (next == targets) return
        targets = next
        running.set(next.isNotEmpty())
        clock.reset()
        inputBytes = 0
        sentBytes = 0
        droppedBytes = 0
        lastInputNs = 0
        maxInputGapMs = 0
        reportAtNs = 0
        lastFeedNs = 0
        idleStopped = false
        notReadyLogged = false
        resampler.reset()
        if (idleStopMs > 0) startIdleWatchdog()
    }

    @Synchronized
    internal fun detachChannels() {
        running.set(false)
        targets = emptyList()
        focusPaused = false
        lastFeedNs = 0
        idleStopped = false
        notReadyLogged = false
        stopIdleWatchdog()
        resampler.reset()
    }

    override val isRunning: Boolean get() = running.get() && targets.isNotEmpty()

    /** 声音此刻真的在往外推（通道在推且没被焦点暂停）——首页「车机侧声音」标签用它。 */
    val audible: Boolean get() = isRunning && !focusPaused

    /**
     * 车机把音频焦点收回时置真（来电、车机自己的音源）。
     *
     * 只在**明确收到 LOSS / LOSS_TRANSIENT** 时才暂停：从没收到过通知（多数 DHU、
     * 部分车机根本不发）时保持 false，音频照常送——不能因为「没批准」就静音。
     */
    @Volatile private var focusPaused = false

    @Synchronized
    internal fun setFocusPaused(paused: Boolean) {
        if (paused == focusPaused) return
        focusPaused = paused
        if (!paused) {
            resampler.reset()
        }
    }

    @Synchronized
    override fun feedPcm(
        srcPcm: ByteArray,
        size: Int,
        srcRate: Int,
        srcChannels: Int,
    ) {
        if (size <= 0) return
        require(size <= srcPcm.size)
        val now = System.nanoTime()
        inputBytes += size
        if (lastInputNs != 0L) maxInputGapMs = maxOf(maxInputGapMs, (now - lastInputNs) / 1_000_000)
        lastInputNs = now
        val target = targets.firstOrNull()
        if (focusPaused || target == null) {
            droppedBytes += size
            report(now, if (focusPaused) "focus-paused" else "no-channel")
            return
        }
        // 数字静音（整块全 0）不算「在场」：CarLife 有时在播报间隙持续喂零 PCM 保活，
        // 若把这种块当成内容，GUIDANCE 会永远 STARTED，旋钮又被钉回导航组。
        if (idleStopMs > 0 && isSilent(srcPcm, size)) {
            droppedBytes += size
            report(now, "silent")
            return
        }
        // 真有 PCM 才算「这条流在用」：静默期不喂数据，计时不前移，看门狗到点就 STOP。
        lastFeedNs = now
        // 按需 START：会话就绪时我们**故意不 START**（刚连上通常不导航，没有 TTS 就零报文），
        // 所以第一句播报到来时通道还是 stopped。只认 idleStopped 是不够的——那样首句播报
        // 会因 `!started` 被 sendPcm 整段丢掉。这里统一按「通道没开就开」处理（幂等）。
        if (!target.channel.started) {
            val wasStoppedByIdle = idleStopped
            target.channel.startPlayback()
            if (target.channel.started) {
                idleStopped = false
                AapAppLog.i(
                    "AapAudioSink",
                    "AA PCM ${target.channel.streamType} " +
                        (if (wasStoppedByIdle) "有新播报" else "首句播报") +
                        " → START（把车机音量旋钮交回导航播报）",
                )
            } else if (!notReadyLogged) {
                notReadyLogged = true
                AapAppLog.w(
                    "AapAudioSink",
                    "AA PCM ${target.channel.streamType} 通道未就绪（车机还没 READY），这段播报先丢",
                )
            }
        }
        // 只取前 size 字节：调用方可能复用更大的 buffer，尾部残留不能混进音频。
        val src = if (size == srcPcm.size) srcPcm else srcPcm.copyOf(size)
        // 先对齐声道（有状态重采样器不处理声道数），再重采样到车机协商档位。
        val channelAligned = alignChannels(src, srcChannels, target.channels)
        val pcm =
            resampler.convert(
                channelAligned,
                channelAligned.size,
                srcRate,
                target.rate,
                target.channels,
            )
        val payloadSize = pcm.size
        if (payloadSize == 0) return
        val buf = acquire(payloadSize)
        System.arraycopy(pcm, 0, buf, HEADROOM, payloadSize)
        lastPtsUs = clock.advance(payloadSize / (target.channels * 2), target.rate, now / 1_000)
        val accepted = target.channel.sendPcm(buf, HEADROOM, payloadSize, lastPtsUs)
        if (accepted) sentBytes += payloadSize else droppedBytes += size
        report(now, if (accepted) "queued" else "window-or-stopped")
    }

    private fun report(
        nowNs: Long,
        reason: String,
    ) {
        if (reportAtNs != 0L && nowNs - reportAtNs < 5_000_000_000L) return
        reportAtNs = nowNs
        val target = targets.firstOrNull()
        val ch = target?.channel
        AapAppLog.i(
            "AapAudioSink",
            "AA PCM ${ch?.streamType ?: "unbound"} inputBytes=$inputBytes queuedBytes=$sentBytes " +
                "droppedSourceBytes=$droppedBytes reason=$reason maxInputGapMs=$maxInputGapMs ptsUs=$lastPtsUs " +
                "format=${target?.rate}/${target?.channels} started=${ch?.started} focusPaused=$focusPaused " +
                "sent=${ch?.streamSent} written=${ch?.streamWrites} ack=${ch?.streamAcks} " +
                "inFlight=${ch?.inFlight}/${ch?.maxUnacked} ackAgeMs=${ch?.ackAgeMs} underflows=${ch?.underflows}",
        )
        maxInputGapMs = 0
    }

    /** 整块 16bit PCM 全 0 = 数字静音（播报间隙保活用的填充），不算内容。 */
    private fun isSilent(
        buf: ByteArray,
        size: Int,
    ): Boolean {
        for (i in 0 until size) {
            if (buf[i].toInt() != 0) return false
        }
        return true
    }

    /** 单声道↔立体声互转（16bit 小端交织）；相同声道原样返回。 */
    private fun alignChannels(
        src: ByteArray,
        from: Int,
        to: Int,
    ): ByteArray {
        val inCh = if (from == 1) 1 else 2
        val outCh = if (to == 1) 1 else 2
        if (inCh == outCh) return src
        val frames = src.size / (inCh * 2)
        if (outCh == 2) {
            // 单声道 → 立体声：每个采样复制到左右。
            val out = ByteArray(frames * 4)
            var i = 0
            while (i < frames) {
                val b = i * 2
                out[b * 2] = src[b]
                out[b * 2 + 1] = src[b + 1]
                out[b * 2 + 2] = src[b]
                out[b * 2 + 3] = src[b + 1]
                i++
            }
            return out
        }
        // 立体声 → 单声道：左右取平均（丢一边会让只在单侧的音源消失）。
        val out = ByteArray(frames * 2)
        var i = 0
        while (i < frames) {
            val b = i * 4
            val l = ((src[b].toInt() and 0xFF) or (src[b + 1].toInt() shl 8)).toShort().toInt()
            val r = ((src[b + 2].toInt() and 0xFF) or (src[b + 3].toInt() shl 8)).toShort().toInt()
            val v = ((l + r) / 2).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            i++
        }
        return out
    }

    override fun onRecorded() {
        // 播报流按需 START：`startOnRecord=false` 时留到真的收到 PCM 再开，
        // 否则车机在整场会话里都会把音量旋钮绑在导航组上（见类注释）。
        if (!startOnRecord) return
        targets.forEach { it.channel.startPlayback() }
    }

    /**
     * 播报流的静默看门狗：连续 [idleStopMs] 没有新 PCM 就 STOP 这条流。
     *
     * 只对 [idleStopMs] > 0 的实例起线程（媒体实例仍是零线程、零新增报文）。
     * 检查间隔固定 200ms：播报句间停顿通常 0.3–2s，4s 阈值不会被一句话中间的换气误判。
     */
    @Synchronized
    private fun startIdleWatchdog() {
        if (idleThread != null) return
        val thread =
            Thread({
                // 线程只在 detach 时被中断退出：running 在会话重连期间会短暂为 false，
                // 用 running 当循环条件会让线程提前死掉，重连后再也没人看门。
                while (true) {
                    try {
                        Thread.sleep(WATCHDOG_TICK_MS)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                    if (running.get()) stopIfIdle()
                }
            }, "aa-audio-idle")
        thread.isDaemon = true
        idleThread = thread
        thread.start()
    }

    @Synchronized
    private fun stopIdleWatchdog() {
        idleThread?.interrupt()
        idleThread = null
    }

    @Synchronized
    private fun stopIfIdle() {
        val last = lastFeedNs
        if (idleStopped || last == 0L) return
        if (System.nanoTime() - last < idleStopMs * 1_000_000) return
        val target = targets.firstOrNull() ?: return
        idleStopped = true
        target.channel.stopPlayback()
        AapAppLog.i(
            "AapAudioSink",
            "AA PCM ${target.channel.streamType} 静默超 ${idleStopMs}ms → STOP" +
                "（播报结束；车机音量旋钮应回到媒体组）",
        )
    }

    @Synchronized
    override fun noteUnderflow(): Boolean {
        reportAtNs = 0
        report(System.nanoTime(), "HU-underflow")
        return false
    }

    @Synchronized
    override fun clearPcm() {
        // Keep the running session clock: a pause/STOP must not rewind PTS to zero.
        resampler.reset()
    }

    @Synchronized
    override fun restartPipeline(reason: String): Boolean {
        resampler.reset()
        synchronized(pool) { pool.clear() }
        return true
    }

    override fun stop() {
        targets.forEach { runCatching { it.channel.stopPlayback() } }
        detachChannels()
    }

    private fun acquire(payloadSize: Int): ByteArray {
        val need = HEADROOM + payloadSize
        synchronized(pool) {
            val i = pool.indexOfFirst { it.size >= need }
            if (i >= 0) return pool.removeAt(i)
        }
        return ByteArray(need)
    }

    private companion object {
        const val HEADROOM = 10
        /** 静默看门狗轮询间隔。 */
        const val WATCHDOG_TICK_MS = 200L
    }
}
