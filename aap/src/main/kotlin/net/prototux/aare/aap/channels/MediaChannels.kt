package net.prototux.aare.aap.channels

import aap_protobuf.service.ServiceOuterClass.Service
import aap_protobuf.service.control.message.UpdateUiConfigReplyOuterClass.UpdateUiConfigReply
import aap_protobuf.service.control.message.UpdateUiConfigRequestOuterClass.UpdateUiConfigRequest
import aap_protobuf.service.media.shared.message.AudioConfigurationOuterClass.AudioConfiguration
import aap_protobuf.service.media.shared.message.ConfigOuterClass.Config
import aap_protobuf.service.media.shared.message.MediaCodecTypeOuterClass.MediaCodecType
import aap_protobuf.service.media.shared.message.MediaOptionsOuterClass.MediaOptions
import aap_protobuf.service.media.shared.message.MediaStatsOuterClass.MediaStats
import aap_protobuf.service.media.shared.message.SetupOuterClass.Setup
import aap_protobuf.service.media.shared.message.StartOuterClass.Start
import aap_protobuf.service.media.shared.message.StopOuterClass.Stop
import aap_protobuf.service.media.shared.message.UiConfigOuterClass.UiConfig
import aap_protobuf.service.media.sink.message.AudioStreamTypeOuterClass.AudioStreamType
import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration
import aap_protobuf.service.media.source.message.AckOuterClass.Ack
import aap_protobuf.service.media.source.message.MicrophoneRequestOuterClass.MicrophoneRequest
import aap_protobuf.service.media.source.message.MicrophoneResponseOuterClass.MicrophoneResponse
import aap_protobuf.service.media.video.message.VideoFocusModeOuterClass.VideoFocusMode
import aap_protobuf.service.media.video.message.VideoFocusNotificationOuterClass.VideoFocusNotification
import aap_protobuf.service.media.video.message.VideoFocusReasonOuterClass.VideoFocusReason
import aap_protobuf.service.media.video.message.VideoFocusRequestNotificationOuterClass.VideoFocusRequestNotification
import net.prototux.aare.aap.AapMessage
import net.prototux.aare.aap.MediaMsg
import net.prototux.aare.aap.Priority
import net.prototux.aare.aap.ServiceChannel
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Common part of the phone→head unit media streams (video and audio sinks on the head unit):
 * setup, config, start/stop, and ack-based flow control.
 *
 * The head unit tells us in its Config how many media messages may be in flight without an ack
 * ([maxUnacked]); every DATA message is acked. We never exceed that window.
 */
abstract class MediaSinkChannel(service: Service, name: String, private val codec: MediaCodecType) : ServiceChannel(service, name) {
    @Volatile var ready = false
        private set
    @Volatile var maxUnacked = 1
        private set
    @Volatile var started = false
        protected set
    protected var configIndices: List<Int> = emptyList()
    /**
     * The id the next START announces. The first session is 0 and the
     * id moves on at each STOP, so a restart after a stop is a new session.
     */
    private val sessionCounter = AtomicInteger(0)
    @Volatile protected var mediaSession = 0
    /** The session before the current one (the one last stopped), -1 before any. */
    @Volatile private var previousSession = -1
    /**
     * The head unit has acked with the running session's id. Until it has, acks aren't checked
     * against the session at all: a head unit that sends another id (or none) keeps being paced
     * by every ack it sends.
     */
    @Volatile private var sessionEchoed = false
    /** [sessionEchoed] for the session last stopped, for its late acks. */
    @Volatile private var previousEchoed = false
    protected val unacked = AtomicInteger(0)
    /**
     * Some head units don't ack (newer protocol versions), and some ack for a while then go quiet
     * mid-stream. Either way we eventually stop counting acks rather than stall the stream; an ack
     * arriving later turns counting back on. A [dropsOverflow] stream is ackless from its START.
     */
    @Volatile var ackless = false
        private set
    /**
     * Escape from the ackless one-way door. A head unit that stops ACKing after a process freeze
     * would otherwise keep this stream ackless for the rest of the session. See [AcklessRecovery].
     */
    private val acklessRecovery = AcklessRecovery()
    /** No ACK for this long after going ackless: re-arm ACK pacing and resync the stream. */
    @Volatile var acklessRecoverMs = ACKLESS_RECOVER_MS
    /** Messages tried (sent or dropped) since the last ack, or since the stream started. */
    private val sinceAck = AtomicInteger(0)
    @Volatile private var ackSeen = false
    /** When the last ack arrived (System.nanoTime), or the stream started. */
    @Volatile private var lastAckNs = System.nanoTime()
    /** How long a head unit that has acked may go without one, window full, before we stop waiting (#82). */
    @Volatile var ackStallMs = ACK_STALL_MS
    /** This stream (since START), for diagnostics: DATA messages sent, ack messages, longest wait for an ack with data in flight. */
    @Volatile var streamSent = 0
        private set
    /** DATA writes completed by the session's transport writer (not merely queued). */
    @Volatile var streamWrites = 0
        private set
    @Volatile var streamAcks = 0
        private set
    @Volatile var maxAckGapMs = 0L
        private set
    /** The head unit's latest playback statistics (MEDIA_STATS), for diagnostics; null until one comes. */
    @Volatile var mediaStats: MediaStats? = null
        private set

    override fun onOpened() {
        send(MediaMsg.SETUP, Setup.newBuilder().setType(codec).build())
    }

    override fun onMessage(msg: AapMessage) {
        when (msg.id) {
            MediaMsg.CONFIG -> {
                if (ignoresConfig()) return session.log.i("$name: another Config while the stream runs, ignored")
                val cfg = Config.parseFrom(msg.bodyBytes())
                maxUnacked = if (cfg.hasMaxUnacked() && cfg.maxUnacked > 0) cfg.maxUnacked else 1
                // At least this window applies in drop overflow mode (it never waits on it).
                if (dropsOverflow) maxUnacked = maxOf(maxUnacked, DROP_OVERFLOW_MIN_UNACKED)
                configIndices = cfg.configurationIndicesList
                ready = cfg.status == Config.Status.STATUS_READY
                onConfig(cfg)
            }
            MediaMsg.ACK -> {
                // Acks on a drop overflow stream pace nothing: they are ignored.
                if (dropsOverflow) return
                val ack = Ack.parseFrom(msg.bodyBytes())
                val now = System.nanoTime()
                if (!ackCounts(ack)) {
                    // Still the head unit acking: a run of ignored acks is no stall.
                    lastAckNs = now
                    return
                }
                sinceAck.set(0)
                ackSeen = true
                if (unacked.get() > 0) maxAckGapMs = maxOf(maxAckGapMs, (now - lastAckNs) / 1_000_000)
                streamAcks++
                lastAckNs = now
                // Acks are back: let the car pace us again (its window is its flow control).
                if (ackless) { ackless = false; acklessRecovery.cleared(); unacked.set(0) }
                val n = ackedCount(ack)
                // Never go negative: some head units ack frames sent before a restart.
                unacked.updateAndGet { maxOf(0, it - n) }
                onAcked()
            }
            MediaMsg.MEDIA_STATS -> onMediaStats(msg)
            else -> onOtherMessage(msg)
        }
    }

    /**
     * Whether an ack is for this stream's window. Once the head unit has acked with the running
     * session's id, only that session's acks count (ids compared modulo 256, as the head unit may
     * keep only a byte), and while stopped only the late acks of the session just stopped (compared
     * the same way); before that, every ack counts. An ack for more than [MAX_ACKED] messages is
     * logged and ignored. An ignored ack still shows the link is alive (see [noteAttempt]).
     */
    private fun ackCounts(ack: Ack): Boolean {
        val id = ack.sessionId
        if (started && id % 256 == mediaSession % 256) sessionEchoed = true
        if (if (started) sessionEchoed else previousEchoed) {
            val forUs = id % 256 == (if (started) mediaSession else previousSession) % 256
            if (!forUs) {
                // The previous session's late acks are expected right after a restart: not worth a line.
                if (!started || id % 256 != previousSession % 256) session.log.d("$name: ack for session $id ignored (current $mediaSession, started=$started)")
                return false
            }
        }
        val n = ackedCount(ack)
        if (n > MAX_ACKED) {
            session.log.w("$name: ack for $n messages ignored (at most $MAX_ACKED)")
            return false
        }
        return true
    }

    /**
     * How many messages an ack is for: one receive time each when the head unit sends them,
     * otherwise its count. An ack without either, or with a count of 0, is taken for one.
     */
    private fun ackedCount(ack: Ack): Int = when {
        ack.receiveTimestampNsCount > 0 -> ack.receiveTimestampNsCount
        ack.hasAck() && ack.ack > 0 -> ack.ack
        else -> 1
    }

    /**
     * A head unit reports how playback goes every few seconds when the START's media options ask
     * for it, as some do. Kept and logged only; one we can't read is dropped.
     */
    private fun onMediaStats(msg: AapMessage) {
        val stats = runCatching { MediaStats.parseFrom(msg.bodyBytes()) }.getOrNull()
            ?: return session.log.d("$name: unreadable media stats (${msg.bodyLength} bytes)")
        mediaStats = stats
        session.log.d("$name media stats: ${describe(stats)}")
    }

    private fun describe(s: MediaStats) = buildList {
        if (s.hasFrameCount()) add("frames ${s.frameCount}")
        if (s.hasAudioUnderrunCount()) add("underruns ${s.audioUnderrunCount}")
        if (s.hasAudioOverflowCount()) add("overflows ${s.audioOverflowCount}")
        if (s.hasVideoOverflowCount()) add("video overflows ${s.videoOverflowCount}")
        if (s.hasAudioDelayUs()) add("audio delay ${s.audioDelayUs.avg} us")
        if (s.hasVideoDelayUs()) add("video delay ${s.videoDelayUs.avg} us")
    }.joinToString()

    /**
     * Send priority of this stream's DATA. START and STOP use it too, so they stay in order with
     * the data around them instead of overtaking it at control priority.
     */
    protected abstract val dataPriority: Int

    /**
     * Whether this stream runs in "drop overflow" mode: its START says so (field 3 = 2) and
     * carries media options (field 4), and from then on it sends without waiting for acks and
     * ignores those that come; the head unit drops what it can't take. Only when asked for this
     * car (vehicles.json `dropOverflow`), and only to head units new enough for it (video 6.0 and
     * later, audio 5.0 and later): every other head unit keeps the ack-paced stream. Valid once the
     * channel is attached (the head unit's version is known before any channel opens).
     */
    abstract val dropsOverflow: Boolean

    /** The media options a [dropsOverflow] stream's START carries. */
    protected abstract fun startMediaOptions(): MediaOptions

    protected open fun onConfig(cfg: Config) {}
    /** Whether a Config now is ignored altogether (its window, indices and status included). */
    protected open fun ignoresConfig(): Boolean = false
    protected open fun onAcked() {}
    protected open fun onOtherMessage(msg: AapMessage) {}

    /** Starts a media session with the given configuration index. */
    protected fun startStream(configIndex: Int) {
        mediaSession = sessionCounter.get()
        sessionEchoed = false
        unacked.set(0)
        sinceAck.set(0)
        lastAckNs = System.nanoTime()
        streamSent = 0; streamWrites = 0; streamAcks = 0; maxAckGapMs = 0
        val start = Start.newBuilder().setSessionId(mediaSession).setConfigurationIndex(configIndex)
        if (dropsOverflow) {
            start.setAckMode(ACK_MODE_DROP_OVERFLOW).setMediaOptions(startMediaOptions())
            ackless = true
            acklessRecovery.marked(System.nanoTime())
        } else {
            acklessRecovery.cleared()
        }
        send(MediaMsg.START, start.build(), dataPriority)
        started = true
    }

    protected fun stopStream() {
        if (!started) return
        started = false
        previousSession = mediaSession
        previousEchoed = sessionEchoed
        sessionCounter.incrementAndGet()
        send(MediaMsg.STOP, Stop.getDefaultInstance(), dataPriority)
    }

    /**
     * Counts a message we tried to send (sent or dropped for lack of window). Head units may stop
     * acking: some never ack (newer protocol versions), some ack for a while then go quiet mid-
     * stream (#82: music plays a second, then the in-flight window fills and never drains, so every
     * chunk is dropped and the car falls silent until reconnect). Either way, once we are well past
     * the window with no ack in sight, stop waiting for acks so the stream keeps flowing.
     *
     * A head unit that has acked is only given up on after [ackStallMs] without an ack: holding
     * acks back while its buffer is full is how a car slows us down, and counting messages
     * mistook that for a stall (a few hundred ms of held acks), so the stream went unpaced for
     * good, overran the car (crackling) and the car eventually dropped the channel. Dropped
     * messages count too, or a full, stuck window would hide the stall.
     */
    protected fun noteAttempt() {
        if (ackless) return
        val count = sinceAck.incrementAndGet()
        val now = System.nanoTime()
        val stalled = if (!ackSeen) count > 2 * maxUnacked + ACKLESS_AFTER
            else count > 2 * maxUnacked + ACKLESS_AFTER && (now - lastAckNs) / 1_000_000 >= ackStallMs
        if (stalled) {
            ackless = true
            acklessRecovery.marked(now)
            unacked.set(0)
        }
    }

    /** Whether the in-flight window has room for one more message. */
    protected fun canSend(): Boolean {
        if (ackless || unacked.get() < maxUnacked) return true
        val now = System.nanoTime()
        if ((now - lastAckNs) / 1_000_000 < ackStallMs) return false
        // A full window prevents noteAttempt from running. Recover only after silence;
        // the next valid ACK restores normal pacing in onMessage.
        session.log.w("$name: ACK window stalled for ${ackAgeMs}ms, resuming without ACK pacing")
        ackless = true
        acklessRecovery.marked(now)
        unacked.set(0)
        return true
    }

    /**
     * Escape hatch for the ackless one-way door: a head unit that stops ACKing after a process
     * freeze (or any long silence) would otherwise stay ackless for the whole session. Once the
     * head unit has been [ackless] and un-answered for [acklessRecoverMs], re-arm the window and
     * give the stream a chance to resynchronise; a real ACK then puts us back under its pacing.
     * Called from the send path so it needs no extra timer thread. Skipped for [dropsOverflow],
     * where ackless-from-START is the intended, permanent mode.
     */
    protected fun maybeRecoverAckless() {
        if (!ackless || dropsOverflow) return
        if (!acklessRecovery.due(System.nanoTime(), acklessRecoverMs)) return
        ackless = false
        acklessRecovery.cleared()
        unacked.set(0)
        sinceAck.set(0)
        lastAckNs = System.nanoTime()
        session.log.w("$name: no ACK for ${acklessRecoverMs}ms while ackless, re-arming window and resyncing")
        onAckStallRecovered()
    }

    /** Called when a long ackless stretch is re-armed; subclasses resend config/keyframe here. */
    protected open fun onAckStallRecovered() {}

    val inFlight: Int get() = unacked.get()
    val ackAgeMs: Long get() = (System.nanoTime() - lastAckNs) / 1_000_000
    fun outputDiagnostics(): String = session.outputDiagnostics()

    /**
     * Sends a DATA message. [buf] must have 10 bytes of headroom before [offset] (id + timestamp),
     * which this fills in so the payload is never copied.
     */
    protected fun sendData(buf: ByteArray, offset: Int, length: Int, timestampUs: Long, priority: Int, onSent: (() -> Unit)? = null) {
        maybeRecoverAckless()
        val start = offset - 10
        require(start >= 0) { "need 10 bytes of headroom" }
        buf[start] = (MediaMsg.DATA shr 8).toByte()
        buf[start + 1] = MediaMsg.DATA.toByte()
        for (i in 0 until 8) buf[start + 2 + i] = (timestampUs ushr (56 - 8 * i)).toByte()
        unacked.incrementAndGet()
        streamSent++
        noteAttempt()
        if (ackless) unacked.set(0)
        val plain = if (start == 0) buf else buf.copyOfRange(start, offset + length)
        session.sendRaw(id, plain, length + 10, priority = priority, onSent = {
            streamWrites++
            onSent?.invoke()
        })
    }

    protected fun sendCodecConfigData(data: ByteArray, offset: Int, length: Int, priority: Int) {
        val plain = ByteArray(2 + length)
        plain[0] = (MediaMsg.CODEC_CONFIG shr 8).toByte()
        plain[1] = MediaMsg.CODEC_CONFIG.toByte()
        System.arraycopy(data, offset, plain, 2, length)
        session.sendRaw(id, plain, priority = priority)
    }

    override fun onClosed() {
        ready = false
        started = false
        acklessRecovery.cleared()
    }

    companion object {
        /** The most messages one ack may be for. */
        const val MAX_ACKED = 4096

        /** START field 3 for a stream the head unit paces by dropping, not by holding acks back. */
        const val ACK_MODE_DROP_OVERFLOW = 2
        const val DROP_OVERFLOW_MIN_UNACKED = 24
        const val ACKLESS_AFTER = 16
        /** No ack for this long (window full) from a head unit that did ack: it has stalled (#82). */
        const val ACK_STALL_MS = 2_000L
        /** Ackless with no reply for this long: re-arm the window and resync (freeze recovery). */
        const val ACKLESS_RECOVER_MS = 8_000L
    }
}

/**
 * Tracks how long a stream has been ackless without a reply, so [MediaSinkChannel] can escape a
 * stall that would otherwise last the whole session. Deliberately tiny and clock-injected: the
 * timing rules are covered by unit tests with a fake clock instead of real sleeps.
 */
internal class AcklessRecovery {
    @Volatile private var markedNs = 0L

    /** Note that ackless mode was just entered; a second mark while still ackless is ignored. */
    fun marked(nowNs: Long) {
        if (markedNs == 0L) markedNs = nowNs
    }

    /** A real ACK (or a fresh stream) ends the ackless stretch. */
    fun cleared() {
        markedNs = 0L
    }

    /** Whether [afterMs] elapsed since the mark without being cleared. */
    fun due(nowNs: Long, afterMs: Long): Boolean =
        markedNs != 0L && (nowNs - markedNs) / 1_000_000 >= afterMs
}

/**
 * The projected display. The phone picks one of the head unit's video configurations, streams
 * H.264 and reacts to video focus (the driver switching to the car's own screens and back).
 */
class VideoChannel(
    service: Service,
    private val listener: Listener,
    /** H.264 Baseline unless the head unit only offers H.265 and the phone can encode it. */
    val codec: MediaCodecType = MediaCodecType.MEDIA_CODEC_VIDEO_H264_BP,
    /** Allow drop overflow mode on this head unit (see [dropsOverflow]); off by default. */
    private val allowDropOverflow: Boolean = false,
    /**
     * 先申请投影、等车机说「投影在屏上了」再 START（默认关）。
     *
     * 历史顺序是 START 先发、焦点请求紧随其后，注释里的理由是「不能要求车机显示一个它
     * 还没启动的流」。但奥迪 3874 上出现过相反的症状：START 到达时车机 HMI 仍停在连接页
     * （NATIVE），解码器分配被跳过；117 ms 后车机切到 PROJECTED 也不会回头补 init，
     * 于是链路层 ACK 一直正常而 `videoAvailable` 永远为 false，3 秒后弹「请查看移动设备」。
     * 打开这个开关就能单变量验一次「START 时机」。
     */
    private val startAfterFocus: Boolean = false,
) : MediaSinkChannel(service, "video", codec) {

    interface Listener {
        /** Choose among the head unit's configurations; return the index into [configs]. */
        fun chooseConfiguration(configs: List<VideoConfiguration>, preferred: List<Int>): Int

        /** Start (or restart) the encoder for this configuration. */
        fun onVideoStart(index: Int, config: VideoConfiguration)

        /** Projection visible or not. When it becomes visible, send a key frame. */
        fun onVideoFocus(projected: Boolean)

        /** Frames were dropped to catch up: the next frame sent must be a key frame. */
        fun onKeyFrameNeeded()

        /**
         * The head unit changed the UI layout (insets, margins) of the running stream: lay the
         * projection out with [config], then call [applied]. The head unit gets its reply once a
         * frame has followed.
         */
        fun onUiConfig(config: UiConfig, applied: () -> Unit) = applied()
    }

    val configs: List<VideoConfiguration> = service.mediaSinkService.videoConfigsList
    @Volatile var chosen: VideoConfiguration? = null
        private set
    /** The configuration index of the running stream, to START a new session on the same one. */
    @Volatile private var startIndex = 0
    @Volatile var focused = false
        private set
    /** The head unit has sent a focus notification or request since the stream started. */
    @Volatile var focusHeard = false
        private set

    private class Pending(val buf: ByteArray, val offset: Int, val length: Int, val ptsUs: Long, val key: Boolean, val recycle: (ByteArray) -> Unit)
    private val pending = ArrayDeque<Pending>()
    private val lock = Any()
    @Volatile private var codecConfig: ByteArray? = null
    /** A UI config request that came before the configuration was chosen: applied once it is. */
    @Volatile private var earlyUiRequest: UpdateUiConfigRequest? = null
    /** Applied UI configs, confirmed to the head unit after the next frame sent. */
    private val uiReplies = ConcurrentLinkedQueue<UiConfig>()
    private var needKeyFrame = true
    @Volatile var droppedFrames = 0L
        private set

    // How well the head unit keeps up, for the phone's adaptive bitrate.
    /** Frames waiting for room in the ack window. */
    @Volatile var pendingFrames = 0
        private set
    /** Times the backlog overflowed and was dropped (not the drops while waiting for a key frame). */
    @Volatile var congestionDrops = 0L
        private set
    /** Send to ack of the latest acked frame: transport, head-unit queue and decode. */
    @Volatile var ackLatencyMs = 0L
        private set
    /** Session queue to socket write of the latest frame: grows when the link (TCP) backs up. */
    @Volatile var sendLatencyMs = 0L
        private set
    private val sentAt = ArrayDeque<Long>()

    override val openPriority = 0
    override val dataPriority = Priority.VIDEO
    override val dropsOverflow: Boolean get() = allowDropOverflow && session.headUnitAtLeast(6, 0)
    override fun startMediaOptions() = StartMediaOptions.video()

    /** The stream was started from a Config; later ones are ignored (a restart mid-stream helps no one). */
    @Volatile private var configured = false
    /** A start after a WAIT Config is pending. */
    @Volatile private var waitTimer = false
    /** Moves on when the channel closes, so a pending start from an older Config is dropped. */
    @Volatile private var generation = 0
    /** [startAfterFocus]：档位已选、焦点已申请，START 还没发（等车机的焦点通知或超时）。 */
    @Volatile private var startPending = false

    override fun ignoresConfig() = configured

    /**
     * A READY Config starts the stream at once. A WAIT one (or one without a status) starts it
     * only if no READY follows within [WAIT_CONFIG_START_MS]: a head unit that says "wait" and
     * never says more would otherwise never get video.
     */
    override fun onConfig(cfg: Config) {
        if (ready) return startFromConfig(generation)
        if (waitTimer) return
        waitTimer = true
        val gen = generation
        session.schedule({ startFromConfig(gen) }, WAIT_CONFIG_START_MS, TimeUnit.MILLISECONDS)
    }

    private fun startFromConfig(gen: Int) {
        synchronized(lock) {
            if (configured || gen != generation) return
            configured = true
        }
        val index = listener.chooseConfiguration(configs, configIndices).coerceIn(0, configs.size - 1)
        chosen = configs[index]
        startIndex = index
        focusHeard = false
        synchronized(lock) { sentAt.clear() }
        if (startAfterFocus) {
            // 实验顺序：先要投影，等车机把投影页放上屏（或超时兜底）再 START。
            startPending = true
            session.log.i("video: start-after-focus on - asking for PROJECTED before START")
            send(MediaMsg.VIDEO_FOCUS_REQUEST, projectedFocusRequest(), dataPriority)
            session.schedule({ startWithoutFocus(gen) }, START_AFTER_FOCUS_MS, TimeUnit.MILLISECONDS)
            return
        }
        beginStream(index, gen)
        // Ask to be shown; head units answer with a focus notification. At the data priority so
        // it follows START: the head unit must not be asked to show a stream it hasn't started.
        send(MediaMsg.VIDEO_FOCUS_REQUEST, projectedFocusRequest(), dataPriority)
    }

    /** START the stream (if this generation is still current) and hand the config to the encoder. */
    private fun beginStream(index: Int, gen: Int) {
        synchronized(lock) {
            if (gen != generation) return
        }
        startStream(index)
        listener.onVideoStart(index, configs[index])
        earlyUiRequest?.let { earlyUiRequest = null; onUiConfigRequest(it) }
    }

    /**
     * [startAfterFocus] 的兜底：车机既不回焦点通知也不肯投影时，按历史顺序照常 START，
     * 否则这条通道永远不出帧。1 秒足够覆盖真车的焦点往返（实测 60~300 ms）。
     */
    private fun startWithoutFocus(gen: Int) {
        if (!startPending) return
        startPending = false
        session.log.w("video: no focus notification within ${START_AFTER_FOCUS_MS} ms - STARTing anyway")
        beginStream(startIndex, gen)
    }

    private fun projectedFocusRequest() =
        VideoFocusRequestNotification.newBuilder()
            .setMode(VideoFocusMode.VIDEO_FOCUS_PROJECTED).setReason(VideoFocusReason.UNKNOWN).build()

    override fun onOtherMessage(msg: AapMessage) {
        when (msg.id) {
            MediaMsg.VIDEO_FOCUS_NOTIFICATION -> {
                val n = VideoFocusNotification.parseFrom(msg.bodyBytes())
                setFocus(n.focus)
            }
            MediaMsg.VIDEO_FOCUS_REQUEST -> {
                // Some head units ask us to change focus; we comply and confirm.
                val r = VideoFocusRequestNotification.parseFrom(msg.bodyBytes())
                val projected = isProjected(r.mode)
                // Confirm the projected mode it asked for (with or without input focus).
                send(MediaMsg.VIDEO_FOCUS_NOTIFICATION, VideoFocusNotification.newBuilder()
                    .setFocus(if (projected) r.mode else VideoFocusMode.VIDEO_FOCUS_NATIVE)
                    .setUnsolicited(false).build())
                setFocus(r.mode)
            }
            MediaMsg.UPDATE_UI_CONFIG_REQUEST -> onUiConfigRequest(UpdateUiConfigRequest.parseFrom(msg.bodyBytes()))
            MediaMsg.UPDATE_UI_CONFIG_REPLY -> Unit
            else -> Unit
        }
    }

    /**
     * The head unit changes the layout at runtime (insets, margins), as [UiConfigUpdate] says.
     * Every request gets a reply with the config now in use. It goes once the projection is laid
     * out with it and a frame has followed, or [UI_REPLY_WAIT_MS] after the layout at the latest,
     * so a still screen (no new frame) doesn't hold it back.
     */
    private fun onUiConfigRequest(request: UpdateUiConfigRequest) {
        val current = chosen ?: run { earlyUiRequest = request; return }
        val ui = current.uiConfig.takeIf { current.hasUiConfig() }
        val next = UiConfigUpdate.apply(ui, request, session.headUnitAtLeast(4, 3))
        if (!request.hasUiConfig()) {
            session.log.w("video: UI config request without a config; answering with the one in use")
            return sendUiConfigReply(next)
        }
        if (request.uiConfig.hasUiTheme()) session.log.i("video: UI config update names a theme; the theme is left as it is")
        chosen = current.toBuilder().setUiConfig(next).build()
        listener.onUiConfig(next) {
            if (started && focused) {
                uiReplies.add(next)
                session.schedule({ if (uiReplies.remove(next)) sendUiConfigReply(next) }, UI_REPLY_WAIT_MS, TimeUnit.MILLISECONDS)
            } else {
                sendUiConfigReply(next) // nothing on the car's screen to wait for
            }
        }
    }

    private fun sendUiConfigReply(config: UiConfig) =
        send(MediaMsg.UPDATE_UI_CONFIG_REPLY, UpdateUiConfigReply.newBuilder().setUiConfig(config).build(), dataPriority)

    private fun setFocus(mode: VideoFocusMode) {
        focusHeard = true
        val projected = isProjected(mode)
        val changed = projected != focused
        focused = projected
        session.log.i("video focus $mode projected=$projected changed=$changed")
        if (projected) {
            // 实验顺序（[startAfterFocus]）：车机已经把投影页放到屏上，现在才 START——此时
            // 它处于 PROJECTED，解码器会按投影画布分配。
            if (startPending) {
                startPending = false
                session.log.i("video: projection granted before START - starting the stream now")
                beginStream(startIndex, generation)
            } else if (!started) {
                // Some head units throw their decoder away while they show their own screen (the
                // reverse camera on LG GEN5, #109) and only build a new one on a START: if we stopped
                // the stream for a full native focus, start a fresh session now so the picture returns.
                startStream(startIndex)
            }
            synchronized(lock) { needKeyFrame = true; while (pending.isNotEmpty()) pending.removeFirst().let { it.recycle(it.buf) } }
            // Resend the codec config after the (re)start, the same as at connection.
            codecConfig?.let { sendCodecConfigData(it, 0, it.size, Priority.VIDEO) }
        } else if (mode == VideoFocusMode.VIDEO_FOCUS_NATIVE) {
            // Full native: the head unit shows its own screen (reverse, "exit to car"). Stop the
            // stream so it can tear its decoder down cleanly; we re-START when projection returns.
            // A transient native (a brief overlay) keeps the stream open; we just stop feeding it.
            stopStream()
        }
        if (changed || projected) listener.onVideoFocus(projected)
    }

    /** Asks the head unit to show its own UI (e.g. the driver chose "exit" on the phone). */
    fun requestNativeFocus() {
        send(MediaMsg.VIDEO_FOCUS_REQUEST, VideoFocusRequestNotification.newBuilder()
            .setMode(VideoFocusMode.VIDEO_FOCUS_NATIVE).setReason(VideoFocusReason.LAUNCH_NATIVE).build())
    }

    fun requestProjectedFocus() {
        send(MediaMsg.VIDEO_FOCUS_REQUEST, VideoFocusRequestNotification.newBuilder()
            .setMode(VideoFocusMode.VIDEO_FOCUS_PROJECTED).setReason(VideoFocusReason.UNKNOWN).build())
    }

    fun sendCodecConfig(data: ByteArray, offset: Int, length: Int) {
        codecConfig = data.copyOfRange(offset, offset + length)
        if (started) sendCodecConfigData(data, offset, length, Priority.VIDEO)
    }

    /**
     * Queues an encoded frame (with 10 bytes of headroom before [offset]). [recycle] gets the
     * buffer back once it has been written or dropped.
     */
    fun sendFrame(buf: ByteArray, offset: Int, length: Int, ptsUs: Long, keyFrame: Boolean, recycle: (ByteArray) -> Unit): Boolean {
        if (!started || !focused) { recycle(buf); return false }
        synchronized(lock) {
            if (needKeyFrame && !keyFrame) {
                droppedFrames++
                recycle(buf)
                return false
            }
            if (keyFrame) {
                // A key frame supersedes everything still waiting.
                while (pending.isNotEmpty()) { pending.removeFirst().let { it.recycle(it.buf) }; droppedFrames++ }
                needKeyFrame = false
            } else if (pending.size >= MAX_PENDING) {
                // The head unit can't keep up: drop the backlog and resync on a key frame.
                while (pending.isNotEmpty()) { pending.removeFirst().let { it.recycle(it.buf) }; droppedFrames++ }
                recycle(buf); droppedFrames++
                congestionDrops++; pendingFrames = 0
                needKeyFrame = true
                // Avoid channel-lock → sink-lock inversion against the source delivery thread.
                session.schedule({ listener.onKeyFrameNeeded() }, 0, TimeUnit.MILLISECONDS)
                return false
            }
            pending.addLast(Pending(buf, offset, length, ptsUs, keyFrame, recycle))
            pump()
            return true
        }
    }

    /** Drop queued reference frames when the source encoder changes generation. */
    fun awaitKeyFrame() {
        synchronized(lock) {
            needKeyFrame = true
            while (pending.isNotEmpty()) { pending.removeFirst().let { it.recycle(it.buf) }; droppedFrames++ }
            pendingFrames = 0
        }
    }

    override fun onAcked() {
        synchronized(lock) {
            // Acks are cumulative: whatever is beyond the in-flight count has been acked, and the
            // newest of those gives the latency.
            var acked = -1L
            while (sentAt.size > unacked.get()) acked = sentAt.removeFirst()
            if (acked >= 0) ackLatencyMs = (System.nanoTime() - acked) / 1_000_000
            pump()
        }
    }

    /**
     * Called from inside [pump] (channel lock already held) after a long ackless stretch. The head
     * unit may have torn its decoder down during the freeze, so give the next frames everything
     * they need to restart on its side: fresh codec config, a forced key frame, and a new request
     * to show the projection. Nothing here opens a new media session — the running one still owns
     * the buffers — we only re-prime it.
     */
    override fun onAckStallRecovered() {
        needKeyFrame = true
        while (pending.isNotEmpty()) {
            pending.removeFirst().let { it.recycle(it.buf) }
            droppedFrames++
        }
        pendingFrames = 0
        sentAt.clear()
        codecConfig?.let { sendCodecConfigData(it, 0, it.size, Priority.VIDEO) }
        if (started) {
            send(MediaMsg.VIDEO_FOCUS_REQUEST, VideoFocusRequestNotification.newBuilder()
                .setMode(VideoFocusMode.VIDEO_FOCUS_PROJECTED).setReason(VideoFocusReason.UNKNOWN).build(), dataPriority)
        }
        // The encoder lives on the source thread; ask off-lock so a synchronous callback can't
        // re-enter this channel while its lock is held.
        session.schedule({ listener.onKeyFrameNeeded() }, 0, TimeUnit.MILLISECONDS)
        session.log.w("video: ACK stall recovery - resent codec config, forced key frame, re-requested projected focus")
    }

    /**
     * Re-prime the stream from an external (off-lock) caller such as the focus-retry path:
     * resend codec config, force a fresh IDR and re-request projected focus so a head unit
     * that dropped its decoder can resync. Mirrors the NATIVE→PROJECTED / fresh-picture
     * recovery used by other AA head-unit implementations. Does not open a new media session.
     */
    fun reprimeForFocusRetry() {
        synchronized(lock) {
            needKeyFrame = true
            while (pending.isNotEmpty()) {
                pending.removeFirst().let { it.recycle(it.buf) }
                droppedFrames++
            }
            pendingFrames = 0
            sentAt.clear()
            codecConfig?.let { sendCodecConfigData(it, 0, it.size, Priority.VIDEO) }
            if (started) {
                send(MediaMsg.VIDEO_FOCUS_REQUEST, VideoFocusRequestNotification.newBuilder()
                    .setMode(VideoFocusMode.VIDEO_FOCUS_PROJECTED).setReason(VideoFocusReason.UNKNOWN).build(), dataPriority)
            }
        }
        // The encoder lives on the source thread; ask off-lock so a synchronous callback can't
        // re-enter this channel while its lock is held.
        session.schedule({ listener.onKeyFrameNeeded() }, 0, TimeUnit.MILLISECONDS)
        session.log.w("video: focus-retry re-prime - resent codec config, forced key frame, re-requested projected focus")
    }

    private fun pump() {
        while (pending.isNotEmpty() && canSend()) {
            val p = pending.removeFirst()
            val t = System.nanoTime()
            if (ackless) sentAt.clear() else sentAt.addLast(t)
            sendData(p.buf, p.offset, p.length, p.ptsUs, Priority.VIDEO) {
                sendLatencyMs = (System.nanoTime() - t) / 1_000_000
                p.recycle(p.buf)
            }
            // Layout changes applied since the last frame are confirmed behind this one.
            var reply = uiReplies.poll()
            while (reply != null) { sendUiConfigReply(reply); reply = uiReplies.poll() }
        }
        pendingFrames = pending.size
    }

    override fun onClosed() {
        super.onClosed()
        focused = false
        configured = false; waitTimer = false; generation++
        startPending = false
        uiReplies.clear(); earlyUiRequest = null
        synchronized(lock) { while (pending.isNotEmpty()) pending.removeFirst().let { it.recycle(it.buf) }; sentAt.clear(); pendingFrames = 0 }
    }

    companion object {
        /** About a quarter second at 30 fps: more than that and we're just adding latency. */
        const val MAX_PENDING = 8
        /** How long a WAIT Config waits for a READY one before the stream starts anyway. */
        const val WAIT_CONFIG_START_MS = 500L
        /** The longest a UI config reply waits for a frame with the new layout. */
        const val UI_REPLY_WAIT_MS = 250L
        /** [startAfterFocus]：等车机焦点通知的兜底时间，超时就按历史顺序 START。 */
        const val START_AFTER_FOCUS_MS = 1000L

        /** Our projection is on screen, with or without input focus (native, transient native: not). */
        private fun isProjected(mode: VideoFocusMode) =
            mode == VideoFocusMode.VIDEO_FOCUS_PROJECTED || mode == VideoFocusMode.VIDEO_FOCUS_PROJECTED_NO_INPUT_FOCUS
    }
}

/** One of the head unit's audio outputs: media, guidance (navigation voice), system sounds, telephony. */
class AudioChannel(
    service: Service,
    private val listener: Listener? = null,
    /** Allow drop overflow mode on this head unit (see [dropsOverflow]); off by default. */
    private val allowDropOverflow: Boolean = false,
) :
    MediaSinkChannel(service, "audio:${service.mediaSinkService.audioType}", MediaCodecType.MEDIA_CODEC_AUDIO_PCM) {

    interface Listener {
        fun onAudioReady(channel: AudioChannel, config: AudioConfiguration)
        /** The car ran out of sound to play on this stream (reader thread). */
        fun onUnderflow(channel: AudioChannel) {}
    }

    val streamType: AudioStreamType = service.mediaSinkService.audioType
    override val dataPriority = Priority.AUDIO
    override val dropsOverflow: Boolean get() = allowDropOverflow && session.headUnitAtLeast(5, 0)
    override fun startMediaOptions() = StartMediaOptions.audio(streamType, session.headUnitVersion?.first ?: 0)
    /** Underflows the car reported on this stream (0x800B). */
    @Volatile var underflows = 0
        private set

    override fun onOtherMessage(msg: AapMessage) {
        if (msg.id != MediaMsg.AUDIO_UNDERFLOW_NOTIFICATION) return
        // Body (session id) is optional in practice: some head units send it empty.
        underflows++
        listener?.onUnderflow(this)
    }
    /** The configuration this stream plays, the one its START announces (see [chooseConfig]). */
    val config: AudioConfiguration?
        get() = service.mediaSinkService.audioConfigsList.getOrNull(configIndex)

    /** All configurations the head unit advertised for this stream (for host-side selection). */
    val allConfigs: List<AudioConfiguration>
        get() = service.mediaSinkService.audioConfigsList

    private val configIndex: Int
        get() = chooseConfig(streamType, service.mediaSinkService.audioConfigsList, configIndices, session.headUnitAtLeast(1, 6))
    @Volatile var droppedChunks = 0L
        private set

    override fun onConfig(cfg: Config) {
        if (ready) config?.let { listener?.onAudioReady(this, it) }
    }

    /** Opens a playback session on the head unit (call when sound starts). */
    fun startPlayback() {
        if (ready && !started) startStream(configIndex)
    }

    /** Closes the session (call after a short silence, so the head unit can restore its own audio). */
    fun stopPlayback() = stopStream()

    /**
     * Sends a PCM chunk (10 bytes of headroom before [offset]). Returns false, dropping the chunk,
     * when the head unit is too far behind: audio must stay in real time.
     */
    /** Whether [sendPcm] would send a chunk now rather than drop it. */
    val hasRoom: Boolean get() = started && (ackless || unacked.get() < maxUnacked + SLACK)

    fun sendPcm(buf: ByteArray, offset: Int, length: Int, timestampUs: Long): Boolean {
        if (!started) return false
        if (!ackless && unacked.get() >= maxUnacked + SLACK) { droppedChunks++; noteAttempt(); return false }
        sendData(buf, offset, length, timestampUs, Priority.AUDIO)
        return true
    }

    companion object {
        /** Head units ack audio in bursts; allow a little beyond the window before dropping. */
        const val SLACK = 4

        /**
         * The audio configuration played on a stream: the head unit's preferred one when its
         * Config names one in the list. Otherwise by format from the list: 48 kHz stereo for
         * media; for the others 48 kHz mono on head units 1.6 and later, falling back to 16 kHz
         * mono (16 kHz mono before 1.6); the first when none of these is listed. Returns an index
         * into [configs].
         */
        internal fun chooseConfig(type: AudioStreamType, configs: List<AudioConfiguration>, preferred: List<Int>, headUnitAtLeast16: Boolean): Int {
            preferred.firstOrNull()?.takeIf { it in configs.indices }?.let { return it }
            fun find(rate: Int, stereo: Boolean) = configs.indexOfFirst { it.samplingRate == rate && (it.numberOfChannels == 2) == stereo }
            val wanted = when {
                type == AudioStreamType.AUDIO_STREAM_MEDIA -> find(48_000, stereo = true)
                headUnitAtLeast16 -> find(48_000, stereo = false).takeIf { it >= 0 } ?: find(16_000, stereo = false)
                else -> find(16_000, stereo = false)
            }
            return wanted.takeIf { it >= 0 } ?: 0
        }
    }
}

/** The car's microphone (a media source on the head unit). */
class MicrophoneChannel(
    service: Service,
    private val listener: Listener,
    /** Send SETUP when the channel opens; a head unit can be told not to get it (vehicles.json micSetup). */
    private val sendSetup: Boolean = true,
) : ServiceChannel(service, "mic") {

    interface Listener {
        fun onMicReady(config: AudioConfiguration?) {}
        fun onMicOpened(ok: Boolean) {}
        /** PCM from the car (usually 16 kHz mono 16-bit). Called on the reader thread. */
        fun onMicData(data: ByteArray, offset: Int, length: Int, timestampUs: Long)
    }

    val config: AudioConfiguration? = service.mediaSourceService.audioConfig
    @Volatile var open = false
        private set
    /** We asked for the mic and haven't closed it since: a late answer must not reopen it. */
    @Volatile private var requested = false
    private var sessionId = 0

    override fun onOpened() {
        if (sendSetup) send(MediaMsg.SETUP, Setup.newBuilder().setType(MediaCodecType.MEDIA_CODEC_AUDIO_PCM).build())
    }

    fun openMic() {
        requested = true
        send(MediaMsg.MICROPHONE_REQUEST, MicrophoneRequest.newBuilder().setOpen(true)
            .setAncEnabled(false).setEcEnabled(false).setMaxUnacked(2).build())
    }

    fun closeMic() {
        requested = false
        open = false
        send(MediaMsg.MICROPHONE_REQUEST, MicrophoneRequest.newBuilder().setOpen(false).build())
    }

    override fun onMessage(msg: AapMessage) {
        when (msg.id) {
            MediaMsg.CONFIG -> listener.onMicReady(config)
            MediaMsg.MICROPHONE_RESPONSE -> {
                // An answer to a request since closed (or to the close itself) changes nothing.
                if (!requested) return
                val r = MicrophoneResponse.parseFrom(msg.bodyBytes())
                open = r.status == 0
                sessionId = r.sessionId
                listener.onMicOpened(open)
            }
            MediaMsg.DATA -> {
                if (msg.bodyLength < 8) return
                var ts = 0L
                for (i in 0 until 8) ts = (ts shl 8) or (msg.body[msg.bodyOffset + i].toLong() and 0xff)
                session.send(id, MediaMsg.ACK, Ack.newBuilder().setSessionId(sessionId).setAck(1).build(), priority = Priority.AUDIO)
                if (open) listener.onMicData(msg.body, msg.bodyOffset + 8, msg.bodyLength - 8, ts)
            }
            MediaMsg.CODEC_CONFIG -> Unit
        }
    }

    override fun onClosed() {
        open = false
        requested = false
    }
}
