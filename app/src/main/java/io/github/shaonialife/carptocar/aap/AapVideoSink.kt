package io.github.shaonialife.carptocar.aap

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import io.github.shaonialife.carptocar.aap.AapAppLog as Log
import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.protocol.SourceRouter
import io.github.shaonialife.carptocar.protocol.media.VideoSink
import net.prototux.aare.aap.host.AapFrameBridge

/**
 * AA source validation and delivery to the car head unit.
 *
 * 三条路径，按开销从低到高：
 * - 直通：源帧尺寸 == 车机画布（1920×1080）时原样交给 [AapFrameBridge]（零转码）。
 * - 摆位重编码：车机声明了边距、且开着「按有效区申请」时，CarLife 按有效区
 *   （1412×654）编码，这里解码 → GL 画进 1920×1080 画布的中心矩形 → 重编码。
 *   车机只显示中间那块，所以画面既不变形也不被裁。
 * - 本地彩条：设置页的测试开关打开时自产一条 Baseline 码流，不接 CarLife 源。
 */
class AapVideoSink(
    private val onDiagnostic: ((String) -> Unit)? = null,
) : VideoSink {
    private var bridge: AapFrameBridge? = null
    /** 彩条或摆位重编码时存在；直通时为 null。 */
    private var pipeline: AaCodecPipeline? = null
    /** 有效区在整帧画布里的矩形；null = 直通。 */
    private var placement: Rect? = null
    private var sourceGate = AaVideoGate(null, null)
    private var outputGate = AaVideoGate(null, null)
    private var sourceConfig: AaAnnexB.Config? = null
    private var sentConfig: AaAnnexB.Config? = null
    private var testPattern = false
    private var expectedWidth = 0
    private var expectedHeight = 0
    private var frameCount = 0L
    private var acceptedCount = 0L
    private var lastReportMs = 0L
    private var lastReason = ""
    private var firstIdr = false
    private var lastPts = 0L
    /** AAP media DATA timestamps are relative to this video stream, not phone uptime. */
    private var ptsOriginUs: Long? = null
    private var lastKeyRequestMs = Long.MIN_VALUE
    private var sizeRecoveryAttempts = 0

    @Synchronized
    internal fun attachBridge(
        bridge: AapFrameBridge,
        context: Context,
        width: Int,
        height: Int,
        fps: Int,
        placement: Rect? = null,
    ) {
        detachBridge()
        this.bridge = bridge
        expectedWidth = width
        expectedHeight = height
        testPattern = AaVideoOptions.read(context).testPattern
        // 只有「有效区确实小于整帧」才需要摆位；尺寸相同的车机保持直通（逐字节不变）。
        this.placement =
            if (testPattern) {
                null
            } else {
                placement?.takeIf { it.width() > 0 && it.height() > 0 && (it.width() != width || it.height() != height) }
            }
        val content = this.placement
        sourceGate =
            when {
                testPattern -> AaVideoGate(null, null)
                content != null -> AaVideoGate(content.width(), content.height())
                else -> AaVideoGate(width, height)
            }
        outputGate = if (testPattern) AaVideoGate(null, null) else AaVideoGate(width, height)
        frameCount = 0
        acceptedCount = 0
        lastReportMs = 0
        firstIdr = false
        lastPts = 0
        ptsOriginUs = null
        lastKeyRequestMs = Long.MIN_VALUE
        sizeRecoveryAttempts = 0
        lastReason = ""
        val mode =
            when {
                testPattern -> "test-pattern"
                content != null -> "transcode"
                else -> "passthrough"
            }
        diagnostic(
            "AA video mode=$mode target=${width}x$height@$fps profile=Baseline " +
                (content?.let { "layout=inset content=${it.left},${it.top}+${it.width()}x${it.height()}" } ?: "layout=full"),
        )
        when {
            testPattern ->
                pipeline =
                    AaCodecPipeline(
                        width,
                        height,
                        fps,
                        testPattern = true,
                        output = { bytes, pts -> synchronized(this) { if (this.bridge === bridge) deliver(bytes, pts) } },
                        requestSourceIdr = { SourceRouter.requestKeyFrame() },
                        log = ::diagnostic,
                    )
            content != null ->
                pipeline =
                    AaCodecPipeline(
                        width,
                        height,
                        fps,
                        testPattern = false,
                        output = { bytes, pts -> synchronized(this) { if (this.bridge === bridge) deliver(bytes, pts) } },
                        requestSourceIdr = { SourceRouter.requestKeyFrame() },
                        log = ::diagnostic,
                        content = content,
                    )
        }
    }

    @Synchronized
    internal fun detachBridge() {
        bridge = null
        pipeline?.close()
        pipeline = null
        placement = null
        sourceConfig = null
        sentConfig = null
    }

    override val isRunning: Boolean get() = synchronized(this) { bridge != null }

    @Synchronized
    internal fun stageStats(): Pair<Long, Boolean> = if (bridge == null) 0L to false else acceptedCount to (sentConfig != null)

    @Synchronized
    override fun seedCsd(annexB: ByteArray) {
        if (testPattern || bridge == null) return
        if (sourceGate.seed(annexB)) {
            sourceConfig = sourceGate.config
            diagnostic("AA source parameters ${sourceConfig?.describe()}")
        }
    }

    @Synchronized
    override fun submitH264(
        data: ByteArray,
        keyFrame: Boolean,
        sourceTimestampMs: Long?,
    ): Boolean {
        if (bridge == null || testPattern) return false
        frameCount++
        val nals = AaAnnexB.nals(data)
        val actualIdr = nals.any { it.type == 5 }
        AaAnnexB.config(data)?.let { next ->
            if (!next.sameAs(sourceConfig)) {
                sourceConfig = next
                diagnostic("AA source parameters ${next.describe()} nals=${nals.map { it.type }}")
            }
        }
        // 摆位重编码：源帧就是有效区（1412×654），尺寸与车机画布不同，这里不再做尺寸门控，
        // 交给解码器按 SPS 解、GL 画进中心矩形、编码器重编 1920×1080。
        if (placement != null) {
            val pipe = pipeline ?: return false
            if (actualIdr && !firstIdr) {
                firstIdr = true
                diagnostic("AA source first IDR nals=${nals.map { it.type }} ${sourceConfig?.describe()} engineKey=$keyFrame")
            }
            // 解码器靠码流里的 SPS 定位尺寸；IDR 前补一组当前 SPS/PPS，引擎没随帧带参数时也不会卡死。
            val bytes =
                if (actualIdr && sourceConfig != null) {
                    sourceConfig!!.annexB() + AaAnnexB.normalize(data)
                } else {
                    AaAnnexB.normalize(data)
                }
            return pipe.submit(bytes, mediaPtsUs())
        }
        if (!sourceGate.accept(data)) {
            reportGate(sourceGate.reason)
            return false
        }
        val cfg = sourceGate.config ?: return false
        if (actualIdr && !firstIdr) {
            firstIdr = true
            diagnostic("AA source first IDR nals=${nals.map { it.type }} ${cfg.describe()} engineKey=$keyFrame")
        }
        if (AaAnnexB.hasBSlice(nals)) diagnosticThrottled("source-B-slice-present")
        if (cfg.profile != 66) diagnosticThrottled("source-profile-${cfg.profile}-differs-from-AA-Baseline")
        val bytes = if (actualIdr) cfg.annexB() + AaAnnexB.normalize(data) else AaAnnexB.normalize(data)
        val pts = mediaPtsUs()
        val accepted = deliver(bytes, pts)
        reportFlow(accepted)
        return accepted
    }

    private fun deliver(
        data: ByteArray,
        pts: Long,
    ): Boolean {
        val b = bridge ?: return false
        val nals = AaAnnexB.nals(data)
        val idr = nals.any { it.type == 5 }
        val nextConfig = AaAnnexB.config(data)
        val hasSlice = nals.any { it.type == 1 || it.type == 5 }

        // MediaCodec reports the encoder's SPS/PPS in a config-only output buffer before
        // the first IDR.  That buffer is required by AARE/3874, but AaVideoGate quite
        // correctly calls it "parameters-only" and would otherwise reject it before it
        // can reach the bridge.  Seed the wire codec config first, then wait for a slice.
        if (nextConfig != null && !nextConfig.sameAs(sentConfig)) {
            if (sentConfig != null) b.onSourceRestart()
            outputGate.seed(nextConfig.annexB())
            b.seedCsd(nextConfig.annexB())
            sentConfig = nextConfig
            diagnostic("AA output parameters ${nextConfig.describe()} nals=${nals.map { it.type }}")
        }
        if (!hasSlice) return nextConfig != null

        if (!outputGate.accept(data)) return false
        val cfg = outputGate.config ?: return false
        if (!cfg.sameAs(sentConfig)) {
            b.onSourceRestart()
            b.seedCsd(cfg.annexB())
            sentConfig = cfg
            diagnostic("AA output parameters ${cfg.describe()} nals=${nals.map { it.type }}")
        }
        val stamp = maxOf(pts, lastPts + 1)
        lastPts = stamp
        val accepted = b.feed(data, stamp, idr, config = false)
        if (accepted) acceptedCount++
        if (testPattern || placement != null) reportFlow(accepted)
        return accepted
    }

    private fun reportGate(reason: String) {
        if (reason != lastReason) {
            diagnostic("AA video gate=$reason target=${expectedWidth}x$expectedHeight source=${sourceGate.config?.describe()}")
            lastReason = reason
        }
        if (reason == "source-size-mismatch" && sizeRecoveryAttempts < 2 && requestSourceIdr()) sizeRecoveryAttempts++
    }

    private fun diagnosticThrottled(reason: String) {
        if (reason != lastReason) {
            lastReason = reason
            diagnostic("AA video diagnostic: $reason")
        }
    }

    private fun reportFlow(accepted: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastReportMs < 2_000) return
        lastReportMs = now
        diagnostic("AA video flow sourceFrames=$frameCount accepted=$acceptedCount lastEnqueued=$accepted ${bridge?.diagnosticState()}")
    }

    private fun diagnostic(line: String) {
        Log.i("AapVideoSink", line)
        onDiagnostic?.invoke(line)
    }

    private fun mediaPtsUs(): Long {
        val now = SystemClock.elapsedRealtimeNanos() / 1_000
        val origin = ptsOriginUs ?: now.also { ptsOriginUs = it }
        return (now - origin).coerceAtLeast(lastPts + 1)
    }

    @Synchronized
    override fun onSourceRestart(reason: String) {
        if (testPattern) return
        diagnostic("AA source restart: $reason")
        sourceGate = AaVideoGate(placement?.width() ?: expectedWidth, placement?.height() ?: expectedHeight)
        outputGate = AaVideoGate(expectedWidth, expectedHeight)
        sourceConfig = null
        firstIdr = false
        pipeline?.resetSource()
        bridge?.onSourceRestart()
        // 转码路径的编码器实例没换，MediaCodec 只会在 start() 后发一次 CSD，
        // 帧里也不会带 SPS/PPS（prepend-sps-pps-to-idr-frames=0）。而 bridge 刚被
        // onSourceRestart 置成 configSeeded=false、outputGate 也是空门控 —— 不补种就是
        // 「bridge 等 config、sink 等帧里带 config」的死锁，整场零帧（1.3.13 重连后不出画面的根因）。
        // 参数集没变，直接用发送过的那组重新补种，再要一帧 IDR 即可恢复。
        val csd = sentConfig
        if (placement != null) {
            pipeline?.requestKeyFrame()
            if (csd != null) {
                outputGate.seed(csd.annexB())
                bridge?.seedCsd(csd.annexB())
                diagnostic("AA source restart: 复用编码器 CSD ${csd.describe()} 补种，等下一帧 IDR")
            } else {
                sentConfig = null
            }
        } else {
            sentConfig = null
        }
    }

    private fun requestSourceIdr(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastKeyRequestMs != Long.MIN_VALUE && now - lastKeyRequestMs < 3_000) return false
        lastKeyRequestMs = now
        return SourceRouter.requestKeyFrame()
    }

    @Synchronized
    override fun requestKeyFrame(): Boolean {
        val b = bridge ?: return false
        b.requestKeyFrame()
        outputGate.requestIdr()
        return if (pipeline != null) {
            pipeline?.requestKeyFrame()
            true
        } else {
            sourceGate.requestIdr()
            requestSourceIdr()
        }
    }

    override fun noteWriteStall() = Unit

    override fun pushNotice(lines: List<String>): Boolean = false

    override fun stop() = detachBridge()
}
