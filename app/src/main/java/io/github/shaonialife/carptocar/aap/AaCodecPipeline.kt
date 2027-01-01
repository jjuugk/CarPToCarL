package io.github.shaonialife.carptocar.aap

import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware H.264 encoder: 解码源帧 → GL 摆位 → 按车机画布重编码（`content` 非空），
 * 以及本地彩条（`testPattern=true`）。输出恒为 Baseline、单组 SPS/PPS、`width×height`。
 *
 * `content` 是**有效区**在整帧画布里的矩形（奥迪 3874：1920×1080 画布内
 * 254,213+1412×654）。非空时先清黑整帧，再把源帧画进这个矩形——车机只显示
 * 中间那块，边距由它自己的边框/HUD 占掉。为空则是历史的全画布拉伸。
 */
internal class AaCodecPipeline(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val testPattern: Boolean,
    private val output: (ByteArray, Long) -> Unit,
    private val requestSourceIdr: () -> Unit,
    private val log: (String) -> Unit,
    private val content: Rect? = null,
    private val hardwareOnly: Boolean = true,
) {
    private val thread = HandlerThread("aa-video-codecs").apply { start() }
    private val handler = Handler(thread.looper)
    private val closed = AtomicBoolean(false)
    private val queueLock = Any()

    private data class Input(
        val bytes: ByteArray,
        val ptsUs: Long,
        val idr: Boolean,
    )

    private val inputs = ArrayDeque<Input>()
    private var awaitingInputIdr = true
    private var config: AaAnnexB.Config? = null
    private var encoder: MediaCodec? = null
    private var decoder: MediaCodec? = null
    private var encoderSurface: Surface? = null
    private var textureSurface: Surface? = null
    private var texture: SurfaceTexture? = null
    private var gl: CodecGl? = null
    private var frameReady = false
    private var pendingRenderPts: Long? = null
    private var nextTestNs = 0L
    private var testPtsOriginUs: Long? = null
    private var frame = 0
    private var failed = false

    init {
        handler.post {
            attempt {
                startEncoder()
                tick.run()
            }
        }
    }

    fun submit(
        data: ByteArray,
        ptsUs: Long,
    ): Boolean {
        if (closed.get()) return false
        val idr = AaAnnexB.nals(data).any { it.type == 5 }
        synchronized(queueLock) {
            if (inputs.size >= 12) {
                inputs.clear()
                awaitingInputIdr = true
                handler.post { requestSourceIdr() }
            }
            if (awaitingInputIdr && !idr) return false
            if (idr) awaitingInputIdr = false
            inputs.addLast(Input(data.copyOf(), ptsUs, idr))
        }
        return true
    }

    fun requestKeyFrame() {
        if (!closed.get()) {
            handler.post {
                attempt { encoder?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
            }
        }
    }

    fun resetSource() {
        synchronized(queueLock) {
            inputs.clear()
            awaitingInputIdr = true
        }
        if (!closed.get()) {
            handler.post {
                releaseDecoder()
                config = null
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        handler.post {
            handler.removeCallbacks(tick)
            releaseAll()
            thread.quitSafely()
        }
    }

    private fun startEncoder() {
        val targetBps = targetBitrate(width, height)
        val format =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, targetBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LEVEL, levelFor(width, height, fps))
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
        val codec = selectCodec(format, true)
        // 码率与引擎帧率解耦，且不随黑边/静态画面被 VBR 压到 1 Mbps 以下：
        // 优先 CBR 打满目标码率，保证任何源帧率下文字/UI 细节都清晰；
        // 设备不支持 CBR 时退回 VBR，但目标码率仍固定。
        val bitrateMode =
            runCatching {
                val caps =
                    codec.codecInfo
                        .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                        .encoderCapabilities
                if (caps.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)) {
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                } else {
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                }
            }.getOrDefault(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        format.setInteger(MediaFormat.KEY_BITRATE_MODE, bitrateMode)
        var effectiveMode = bitrateMode
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            if (bitrateMode != MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) throw e
            // 少数芯片声明支持 CBR 却拒绝该码率配置：退回 VBR，保持目标码率不变，不能因此黑屏。
            log("AA encoder CBR configure failed (${e.message}); falling back to VBR")
            effectiveMode = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            format.setInteger(MediaFormat.KEY_BITRATE_MODE, effectiveMode)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        encoder = codec
        val surface = codec.createInputSurface()
        encoderSurface = surface
        gl = CodecGl(surface, width, height, content)
        codec.start()
        log(
            "AA encoder=${codec.name} hardware=${codec.codecInfo.isHardwareAccelerated} " +
                "Baseline ${width}x$height@$fps B=0 bitrate=$targetBps " +
                "rateMode=${if (effectiveMode == MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) "CBR" else "VBR"} " +
                "mode=${if (testPattern) "test" else "transcode"}" +
                (content?.let { " content=${it.left},${it.top}+${it.width()}x${it.height()}" } ?: " content=full"),
        )
    }

    private fun startDecoder(next: AaAnnexB.Config) {
        releaseDecoder()
        val size = next.dimensions ?: error("invalid source SPS")
        val codecGl = gl ?: error("GL unavailable")
        val st = SurfaceTexture(codecGl.textureId)
        texture = st
        st.setDefaultBufferSize(size.visibleWidth, size.visibleHeight)
        st.setOnFrameAvailableListener({ frameReady = true }, handler)
        val surface = Surface(st)
        textureSurface = surface
        val format =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.visibleWidth, size.visibleHeight).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + next.sps))
                setByteBuffer("csd-1", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + next.pps))
            }
        val codec = selectCodec(format, false)
        decoder = codec
        codec.configure(format, surface, null, 0)
        codec.start()
        config = next
        requestKeyFrame()
        log("AA decoder=${codec.name} hardware=${codec.codecInfo.isHardwareAccelerated} ${next.describe()} → ${width}x$height")
    }

    private val tick =
        object : Runnable {
            override fun run() {
                if (closed.get() || failed) return
                attempt {
                    drainEncoder()
                    if (testPattern) drawTest() else decode()
                    drainEncoder()
                }
                if (!closed.get() && !failed) handler.postDelayed(this, 5)
            }
        }

    private fun decode() {
        if (frameReady && pendingRenderPts != null) {
            frameReady = false
            val pts = pendingRenderPts!!
            texture?.let { gl?.drawTexture(it, width, height, pts) }
            pendingRenderPts = null
        }
        if (pendingRenderPts == null) {
            val info = MediaCodec.BufferInfo()
            val index = decoder?.dequeueOutputBuffer(info, 0) ?: MediaCodec.INFO_TRY_AGAIN_LATER
            if (index >= 0) {
                if (info.size > 0) {
                    pendingRenderPts = info.presentationTimeUs
                    decoder?.releaseOutputBuffer(index, true)
                } else {
                    decoder?.releaseOutputBuffer(index, false)
                }
            }
        }
        if (pendingRenderPts != null) return
        val input = synchronized(queueLock) { inputs.firstOrNull() } ?: return
        val next = AaAnnexB.config(input.bytes)
        if (next != null && !next.sameAs(config)) {
            if (!input.idr) return
            startDecoder(next)
        }
        val codec = decoder ?: return
        val index = codec.dequeueInputBuffer(0)
        if (index < 0) return
        val buffer = codec.getInputBuffer(index) ?: error("decoder input unavailable")
        check(input.bytes.size <= buffer.capacity()) { "access unit exceeds decoder buffer" }
        buffer.clear()
        buffer.put(input.bytes)
        codec.queueInputBuffer(index, 0, input.bytes.size, input.ptsUs, 0)
        synchronized(queueLock) { if (inputs.firstOrNull() === input) inputs.removeFirst() }
    }

    private fun drawTest() {
        val now = SystemClock.elapsedRealtimeNanos()
        if (now < nextTestNs) return
        nextTestNs = now + 1_000_000_000L / fps
        val nowUs = now / 1_000
        val origin = testPtsOriginUs ?: nowUs.also { testPtsOriginUs = it }
        gl?.drawBars(width, height, frame++, nowUs - origin)
    }

    private fun drainEncoder() {
        val codec = encoder ?: return
        val info = MediaCodec.BufferInfo()
        repeat(8) {
            when (val index = codec.dequeueOutputBuffer(info, 0)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    log("AA encoder output=$format")
                    val csd =
                        (0..1)
                            .mapNotNull { n ->
                                format.getByteBuffer("csd-$n")?.duplicate()?.let { b -> ByteArray(b.remaining()).also { b.get(it) } }
                            }.fold(byteArrayOf()) { all, b -> all + b }
                    // Never kill the pipeline over a profile mismatch: the platform encoder
                    // reports High as 100 and Baseline as 66, and some silicon ignores the
                    // requested profile. A wrong-but-decodable stream still beats no frames.
                    AaAnnexB.config(csd)?.let { cfg ->
                        if (cfg.profile != 66) {
                            log("AA encoder profile=${cfg.profile} expected=66 ${cfg.describe()}; continuing")
                        }
                    }
                    if (csd.isNotEmpty()) output(csd, 0L)
                }
                else ->
                    if (index >= 0) {
                        try {
                            if (info.size > 0) {
                                val b = codec.getOutputBuffer(index) ?: error("encoder output unavailable")
                                b.position(info.offset).limit(info.offset + info.size)
                                output(ByteArray(info.size).also { b.get(it) }, info.presentationTimeUs)
                            }
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                    }
            }
        }
    }

    private fun attempt(block: () -> Unit) {
        if (failed) return
        try {
            block()
        } catch (e: Exception) {
            failed = true
            log("AA video codec failed: ${e.javaClass.simpleName}: ${e.message}; reconnect after changing video settings")
            releaseAll()
        }
    }

    private fun releaseDecoder() {
        decoder?.let { c ->
            runCatching { c.stop() }
            runCatching { c.release() }
        }
        decoder = null
        textureSurface?.release()
        textureSurface = null
        texture?.release()
        texture = null
        frameReady = false
        pendingRenderPts = null
    }

    private fun releaseAll() {
        releaseDecoder()
        encoder?.let { c ->
            runCatching { c.stop() }
            runCatching { c.release() }
        }
        encoder = null
        gl?.close()
        gl = null
        encoderSurface?.release()
        encoderSurface = null
    }

    private fun selectCodec(
        format: MediaFormat,
        encode: Boolean,
    ): MediaCodec {
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val info =
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { c ->
                c.isEncoder == encode &&
                    (!hardwareOnly || c.isHardwareAccelerated) &&
                    c.supportedTypes.any { it.equals(mime, true) } &&
                    runCatching { c.getCapabilitiesForType(mime).isFormatSupported(format) }.getOrDefault(false)
            } ?: error("no hardware ${if (encode) "encoder" else "decoder"} for $format")
        return MediaCodec.createByCodecName(info.name)
    }

    companion object {
        /**
         * 目标码率只由画布面积决定，**不含 fps**：引擎输出 15/30/60 帧时画质预算不变。
         * 上限 8 Mbps 对齐 H.264 Baseline Level 4.2 的 VCL 上限，不会超出车机解码能力。
         */
        internal fun targetBitrate(width: Int, height: Int): Int =
            (width.toLong() * height * 4).coerceIn(2_000_000L, 8_000_000L).toInt()

        internal fun levelFor(
            width: Int,
            height: Int,
            fps: Int,
        ): Int {
            val mbs = ((width + 15) / 16) * ((height + 15) / 16) * fps
            return when {
                mbs <= 108_000 -> MediaCodecInfo.CodecProfileLevel.AVCLevel31
                mbs <= 216_000 -> MediaCodecInfo.CodecProfileLevel.AVCLevel32
                mbs <= 245_760 -> MediaCodecInfo.CodecProfileLevel.AVCLevel4
                else -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
            }
        }
    }
}

/** EGL owns the encoder Surface. Decoder output uses an external OES texture. */
private class CodecGl(
    surface: Surface,
    private val canvasWidth: Int,
    private val canvasHeight: Int,
    private val content: Rect?,
) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    val textureId: Int
    private val program: Int
    private val matrix = FloatArray(16)
    private val vertices =
        ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f))
            position(0)
        }

    init {
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY)
            check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1))
            val configs = arrayOfNulls<EGLConfig>(1)
            val attrs =
                intArrayOf(
                    EGL14.EGL_RED_SIZE,
                    8,
                    EGL14.EGL_GREEN_SIZE,
                    8,
                    EGL14.EGL_BLUE_SIZE,
                    8,
                    EGL14.EGL_RENDERABLE_TYPE,
                    EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142,
                    1,
                    EGL14.EGL_NONE,
                )
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0)
            context =
                EGL14.eglCreateContext(
                    display,
                    configs[0],
                    EGL14.EGL_NO_CONTEXT,
                    intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                    0,
                )
            window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, window, window, context))
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textureId = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(
                program,
                shader(
                    GLES20.GL_VERTEX_SHADER,
                    "attribute vec4 p; attribute vec4 uv; uniform mat4 m; varying vec2 v; void main(){gl_Position=p;v=(m*uv).xy;}",
                ),
            )
            GLES20.glAttachShader(
                program,
                shader(
                    GLES20.GL_FRAGMENT_SHADER,
                    "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES tex; varying vec2 v; void main(){gl_FragColor=texture2D(tex,v);}",
                ),
            )
            GLES20.glLinkProgram(program)
            val status = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            check(status[0] != 0) { GLES20.glGetProgramInfoLog(program) }
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun drawTexture(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
        pts: Long,
    ) {
        texture.updateTexImage()
        texture.getTransformMatrix(matrix)
        // 先清黑整帧：有效区之外的边距留黑，绝不把源帧拉伸到整帧。
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val vp = contentViewport() ?: intArrayOf(0, 0, width, height)
        GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "tex"), 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, matrix, 0)
        val p = GLES20.glGetAttribLocation(program, "p")
        val uv = GLES20.glGetAttribLocation(program, "uv")
        vertices.position(0)
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 16, vertices)
        vertices.position(2)
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        swap(pts)
    }

    /**
     * 有效区 → GL 视口。GL 原点在左下角，而 [content] 按左上角描述，纵向要翻一次；
     * 矩形越界时夹回画布内，宁可少一像素也不要让 GL 报错。
     */
    private fun contentViewport(): IntArray? {
        val c = content ?: return null
        val left = c.left.coerceIn(0, canvasWidth - 1)
        val top = c.top.coerceIn(0, canvasHeight - 1)
        val w = c.width().coerceAtMost(canvasWidth - left).coerceAtLeast(1)
        val h = c.height().coerceAtMost(canvasHeight - top).coerceAtLeast(1)
        return intArrayOf(left, canvasHeight - (top + h), w, h)
    }

    fun drawBars(
        width: Int,
        height: Int,
        frame: Int,
        pts: Long,
    ) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        val colors =
            arrayOf(
                floatArrayOf(1f, 1f, 1f),
                floatArrayOf(1f, 1f, 0f),
                floatArrayOf(0f, 1f, 1f),
                floatArrayOf(0f, 1f, 0f),
                floatArrayOf(1f, 0f, 1f),
                floatArrayOf(1f, 0f, 0f),
                floatArrayOf(0f, 0f, 1f),
            )
        colors.forEachIndexed { i, c ->
            GLES20.glScissor(i * width / 7, 0, (i + 1) * width / 7 - i * width / 7, height)
            GLES20.glClearColor(c[0], c[1], c[2], 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }
        GLES20.glScissor((frame * 8) % width, height / 3, width / 12, height / 3)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        swap(pts)
    }

    private fun swap(pts: Long) {
        check(EGLExt.eglPresentationTimeANDROID(display, window, pts * 1_000))
        check(EGL14.eglSwapBuffers(display, window)) { "encoder surface swap failed" }
    }

    fun close() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        window = EGL14.EGL_NO_SURFACE
    }

    private fun shader(
        type: Int,
        source: String,
    ): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { GLES20.glGetShaderInfoLog(shader) }
        return shader
    }
}
