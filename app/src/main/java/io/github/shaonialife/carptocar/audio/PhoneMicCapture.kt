package io.github.shaonialife.carptocar.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 手机麦克风 → CarLife VR 通道（9242）的录音源。
 *
 * **为什么需要它**：这台车机（荣耀车联 + CarLife+ 8.8.5）在语音态下既不给车机麦克风，
 * 引擎自己也不录手机麦克风——2026-11-30 实测三次按键，`dumpsys audio` 的录音活动里
 * `com.baidu.carlife.honor` 一次都没出现，AirPlay 侧独立开的 `input=true` 流虽然回 200
 * 但 `packets=0 / control=0`（SETUP 响应里连 `streamID` 都没有）。引擎发完 `0x10024`
 * 就在原地等外部 PCM，等不到 3.6 秒自己报 `语音=0` 收场。
 *
 * 所以这里用手机麦克风顶上：录 16kHz 单声道 PCM16LE，20ms 一帧（640B），
 * 交给 [io.github.shaonialife.carptocar.carlife.AmcarMicWriter] 按 `0x58001` 写回引擎——
 * 载荷要求与车机麦那条路完全一致，只是数据来源换成了本机麦克风。
 *
 * 采集源优先 `VOICE_RECOGNITION`（系统自带降噪/AGC，ASR 效果更好），
 * 建不起来再回落 `MIC`。两种情况都失败就回调 [onError]，由上层决定是否打日志收场。
 */
internal class PhoneMicCapture(
    private val context: Context?,
    private val onFrame: (ByteArray) -> Boolean,
    private val log: (String) -> Unit,
    private val onError: (String) -> Unit = {},
) : AutoCloseable {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_MILLIS = 20

        /** 20ms @16kHz 单声道 PCM16 = 320 采样 = 640 字节。 */
        const val FRAME_BYTES = SAMPLE_RATE / 1000 * FRAME_MILLIS * 2
    }

    private val closed = AtomicBoolean(false)
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    val ready: Boolean get() = !closed.get() && record != null

    /** 建 AudioRecord 并起读帧线程；失败返回 false（调用方据此决定是否打「未授权」）。 */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (closed.get() || record != null) return false
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            onError("手机麦克风不可用（getMinBufferSize=$minBuffer）")
            return false
        }
        // 两帧余量：读线程按 640B 粒度取，缓冲太小会在调度抖动时丢帧。
        val bufferSize = maxOf(minBuffer, FRAME_BYTES * 4)

        val built =
            open(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferSize)
                ?: open(MediaRecorder.AudioSource.MIC, bufferSize)?.also {
                    log("CAR-MIC: VOICE_RECOGNITION 源不可用，回落 MIC")
                }
        if (built == null) {
            onError("手机麦克风建不起来（可能未授权 RECORD_AUDIO 或被其他应用占用）")
            return false
        }
        record = built
        log("CAR-MIC: 手机麦克风已开（16kHz 单声道 PCM16，20ms/帧）")
        thread =
            Thread(::readLoop, "phone-mic").apply {
                isDaemon = true
                start()
            }
        return true
    }

    @Suppress("MissingPermission")
    private fun open(
        source: Int,
        bufferSize: Int,
    ): AudioRecord? {
        val rec =
            runCatching {
                AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize)
            }.getOrNull() ?: return null
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return null
        }
        preferBuiltinMic(rec)
        if (runCatching { rec.startRecording() }.isFailure) {
            runCatching { rec.release() }
            return null
        }
        return rec
    }

    /**
     * 把录音设备锁到本机麦克风。
     *
     * 手机上常驻蓝牙（车机 HFP/A2DP、耳机）时，`VOICE_RECOGNITION` 源的默认路由可能被
     * 指到蓝牙 SCO——SCO 未激活时读出来就是一串 0，表现为「帧数正常、下游全接受、
     * 引擎一个字都听不见」。这里显式选 `TYPE_BUILTIN_MIC` 把这条路堵死，
     * 并打印实际路由与是否设置成功，方便下次直接判定。
     */
    private fun preferBuiltinMic(rec: AudioRecord) {
        val manager = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (manager == null) {
            log("CAR-MIC: 拿不到 AudioManager，沿用系统默认录音路由")
            return
        }
        val builtin =
            manager
                .getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (builtin == null) {
            log("CAR-MIC: 输入设备里没有本机麦克风，沿用系统默认路由")
            return
        }
        val ok = runCatching { rec.setPreferredDevice(builtin) }.getOrDefault(false)
        log("CAR-MIC: 录音设备锁定本机麦克风 ok=$ok（${builtin.productName}）")
    }

    private fun readLoop() {
        val rec = record ?: return
        val frame = ByteArray(FRAME_BYTES)
        var frames = 0L
        var accepted = 0L
        var secondFrames = 0L
        var secondPeak = 0
        var secondSquares = 0.0
        var silentSeconds = 0
        try {
            while (!closed.get()) {
                var offset = 0
                // 一次 read 可能短读，凑满一帧再交出去，避免把半帧塞进 0x58001。
                while (offset < FRAME_BYTES && !closed.get()) {
                    val n = rec.read(frame, offset, FRAME_BYTES - offset)
                    if (n <= 0) {
                        if (n < 0) {
                            onError("手机麦克风读取失败（read=$n）")
                            return
                        }
                        break
                    }
                    offset += n
                }
                if (offset < FRAME_BYTES) continue
                frames++
                if (onFrame(frame.copyOf())) accepted++
                if (frames == 1L) log("CAR-MIC: 手机麦克风首帧已产出 ${FRAME_BYTES}B")

                // 每秒打一次音量：值是判「引擎听不见」的关键——RMS/峰值长期为 0 就是静音。
                secondFrames++
                for (i in 0 until FRAME_BYTES step 2) {
                    val sample = ((frame[i].toInt() and 0xFF) or (frame[i + 1].toInt() shl 8)).toShort().toInt()
                    val magnitude = abs(sample)
                    if (magnitude > secondPeak) secondPeak = magnitude
                    secondSquares += sample.toDouble() * sample
                }
                if (secondFrames >= 50) {
                    val rms = sqrt(secondSquares / (secondFrames * (FRAME_BYTES / 2))).toInt()
                    // 全 0 不是「环境安静」，是系统把数据换成静音了：AppOps 对 RECORD_AUDIO
                    // 的默认模式是 foreground，进程在后台时录音不报错但只给 0。
                    // 连续 3 秒全 0 打一条判据，免得下次又只看到一堆 `峰值=0` 无从下手。
                    if (secondPeak == 0 && rms == 0) {
                        silentSeconds++
                        if (silentSeconds == 3) {
                            log(
                                "CAR-MIC: 连续 3 秒读到全 0——系统把录音静音了" +
                                    "（AppOps RECORD_AUDIO=foreground，前台服务需带 microphone 类型）",
                            )
                        }
                    } else {
                        silentSeconds = 0
                    }
                    log(
                        "CAR-MIC: 手机麦克风 ${frames / 50}s 统计 frames=$frames 接受=$accepted " +
                            "峰值=$secondPeak RMS=$rms 路由=${routeName(rec)}",
                    )
                    secondFrames = 0
                    secondPeak = 0
                    secondSquares = 0.0
                }
            }
        } catch (error: Exception) {
            if (!closed.get()) onError("手机麦克风读线程异常：${error.javaClass.simpleName} ${error.message}")
        } finally {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
    }

    private fun routeName(rec: AudioRecord): String {
        val device = runCatching { rec.routedDevice }.getOrNull() ?: return "未知"
        return when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "本机麦"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "蓝牙SCO"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "有线耳麦"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
            else -> "type=${device.type}"
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        record = null
        val t = thread
        thread = null
        runCatching { t?.join(300) }
    }
}
