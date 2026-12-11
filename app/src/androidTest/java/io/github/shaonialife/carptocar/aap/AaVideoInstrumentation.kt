package io.github.shaonialife.carptocar.aap

import android.app.Instrumentation
import android.os.Bundle
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs real EGL/MediaCodec on a test device; software codecs allowed only in this harness. */
class AaVideoInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val result = Bundle()
        try {
            val frames = Collections.synchronizedList(mutableListOf<ByteArray>())
            val ready = CountDownLatch(12)
            val generator =
                AaCodecPipeline(
                    320,
                    240,
                    30,
                    true,
                    output = { data, _ ->
                        frames += data
                        if (AaAnnexB.nals(data).any { it.type == 1 || it.type == 5 }) ready.countDown()
                    },
                    requestSourceIdr = {},
                    log = { logs += it },
                    hardwareOnly = false,
                )
            try {
                check(ready.await(20, TimeUnit.SECONDS)) { "test pattern failed: $logs" }
            } finally {
                generator.close()
            }
            val sample = synchronized(frames) { frames.toList() }
            val csd = sample.firstNotNullOfOrNull { AaAnnexB.config(it) } ?: error("test pattern has no SPS/PPS")
            check(csd.profile == 66) { "test output not Baseline: ${csd.describe()}" }
            check(csd.dimensions?.visible == (320 to 240))
            val idr = sample.first { AaAnnexB.nals(it).any { n -> n.type == 5 } }
            val decoded = CountDownLatch(1)
            var decodeResult = ""
            AaDecodeProbe.check(csd, csd.annexB() + idr) {
                logs += it
                decodeResult = it
                decoded.countDown()
            }
            check(decoded.await(8, TimeUnit.SECONDS) && "probe=PASS" in decodeResult) { "real decode probe failed: $logs" }

            val converted = CountDownLatch(3)
            val resumed = CountDownLatch(1)
            val convertedFrames = Collections.synchronizedList(mutableListOf<ByteArray>())
            var targetConfig: AaAnnexB.Config? = null
            val transcode =
                AaCodecPipeline(
                    640,
                    480,
                    30,
                    false,
                    output = { data, _ ->
                        AaAnnexB.config(data)?.let { targetConfig = it }
                        if (AaAnnexB.nals(data).any { it.type == 5 || it.type == 1 }) {
                            convertedFrames += data
                            if (converted.count == 0L) resumed.countDown() else converted.countDown()
                        }
                    },
                    requestSourceIdr = {},
                    log = { logs += it },
                    hardwareOnly = false,
                )
            try {
                var started = false
                sample.forEachIndexed { index, data ->
                    val nals = AaAnnexB.nals(data)
                    if (nals.any { it.type == 5 }) started = true
                    if (started && nals.any { it.type == 5 || it.type == 1 }) {
                        transcode.submit(if (nals.any { it.type == 5 }) csd.annexB() + data else data, 1_000_000L + index * 33_333L)
                    }
                }
                check(converted.await(20, TimeUnit.SECONDS)) { "transcode failed: $logs" }
                check(targetConfig?.profile == 66 && targetConfig?.dimensions?.visible == (640 to 480)) {
                    "transcode format mismatch: ${targetConfig?.describe()}"
                }
                val targetDecoded = CountDownLatch(1)
                var targetDecodeResult = ""
                val convertedIdr =
                    synchronized(convertedFrames) {
                        convertedFrames.first { AaAnnexB.nals(it).any { n -> n.type == 5 } }
                    }
                AaDecodeProbe.check(targetConfig!!, targetConfig!!.annexB() + convertedIdr) {
                    targetDecodeResult = it
                    logs += it
                    targetDecoded.countDown()
                }
                check(
                    targetDecoded.await(8, TimeUnit.SECONDS) && "probe=PASS" in targetDecodeResult,
                ) { "transcoded output not decodable: $logs" }
                transcode.resetSource()
                transcode.requestKeyFrame()
                check(transcode.submit(csd.annexB() + idr, 3_000_000))
                check(resumed.await(10, TimeUnit.SECONDS)) { "no frames after source reset: $logs" }
            } finally {
                transcode.close()
            }
            val hdReady = CountDownLatch(3)
            var hdConfig: AaAnnexB.Config? = null
            val hd =
                AaCodecPipeline(
                    1920,
                    1080,
                    60,
                    true,
                    output = { data, _ ->
                        AaAnnexB.config(data)?.let { hdConfig = it }
                        if (AaAnnexB.nals(data).any { it.type == 5 || it.type == 1 }) hdReady.countDown()
                    },
                    requestSourceIdr = {},
                    log = { logs += it },
                    hardwareOnly = false,
                )
            try {
                check(hdReady.await(20, TimeUnit.SECONDS)) { "1080p60 test failed: $logs" }
                check(hdConfig?.profile == 66 && hdConfig?.dimensions?.visible == (1920 to 1080))
            } finally {
                hd.close()
            }
            result.putString(
                "stream",
                "PASS: dynamic test bars, real H264 decode, 320x240 → 640x480 transcode, source reset\n" + logs.joinToString("\n"),
            )
            finish(-1, result)
        } catch (e: Throwable) {
            result.putString("stream", "FAILED: $e\n" + e.stackTrace.joinToString("\n") + "\n" + logs.joinToString("\n"))
            finish(0, result)
        }
    }
}
