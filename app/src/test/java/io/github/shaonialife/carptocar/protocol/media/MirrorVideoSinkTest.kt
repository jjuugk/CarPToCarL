package io.github.shaonialife.carptocar.protocol.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MirrorVideoSink]：同一批帧原样转发给主屏与仪表屏两个 sink。
 *
 * 重点守住：主屏返回值决定源侧语义；仪表屏为空时退化为纯主屏；各生命周期方法两边都到。
 */
class MirrorVideoSinkTest {
    private class FakeSink(
        var running: Boolean = true,
        var accept: Boolean = true,
    ) : VideoSink {
        val events = ArrayList<String>()
        var frames = 0

        override val isRunning: Boolean get() = running

        override fun seedCsd(annexB: ByteArray) {
            events += "seed:${annexB.size}"
        }

        override fun submitH264(
            data: ByteArray,
            keyFrame: Boolean,
            sourceTimestampMs: Long?,
        ): Boolean {
            frames++
            events += "frame:${String(data)}:$keyFrame:$sourceTimestampMs"
            return accept
        }

        override fun onSourceRestart(reason: String) {
            events += "restart:$reason"
        }

        override fun noteWriteStall() {
            events += "stall"
        }

        override fun requestKeyFrame(): Boolean {
            events += "keyframe"
            return true
        }

        override fun pushNotice(lines: List<String>): Boolean {
            events += "notice:${lines.joinToString("|")}"
            return true
        }

        override fun stop() {
            events += "stop"
        }
    }

    @Test
    fun framesAndLifecycleReachBothSinks() {
        val main = FakeSink()
        val alt = FakeSink()
        val mirror = MirrorVideoSink({ main }, { alt })

        mirror.seedCsd(byteArrayOf(1, 2, 3))
        assertTrue(mirror.submitH264("frame".toByteArray(), true, 123L))
        mirror.onSourceRestart("carplay-lost")
        mirror.noteWriteStall()
        mirror.requestKeyFrame()
        mirror.pushNotice(listOf("hello"))
        mirror.stop()

        assertEquals(main.events, alt.events)
        assertEquals(1, main.frames)
        assertEquals(1, alt.frames)
        assertTrue(main.events.contains("frame:frame:true:123"))
        assertTrue(main.events.contains("restart:carplay-lost"))
        assertTrue(main.events.contains("stop"))
    }

    @Test
    fun withoutAltSenderBehavesLikeSinglePrimary() {
        val main = FakeSink()
        val mirror = MirrorVideoSink({ main }, { null })

        assertTrue(mirror.isRunning)
        assertTrue(mirror.submitH264("f".toByteArray(), false, null))
        assertFalse(main.events.contains("stop"))
        assertEquals(1, main.frames)
    }

    @Test
    fun primaryResultDecidesReturnValueAndRunning() {
        val rejected = FakeSink(accept = false)
        val alt = FakeSink(accept = true)
        val mirror = MirrorVideoSink({ rejected }, { alt })

        assertFalse(mirror.submitH264("f".toByteArray(), false, null))
        // 主屏丢弃时仪表屏仍会收到同一帧（两边各自独立校验 IDR/配置）
        assertEquals(1, alt.frames)

        rejected.running = false
        assertFalse(mirror.isRunning)
    }

    @Test
    fun noPrimaryIsNoOp() {
        val alt = FakeSink()
        val mirror = MirrorVideoSink({ null }, { alt })
        assertFalse(mirror.isRunning)
        assertFalse(mirror.submitH264("f".toByteArray(), false, null))
        assertEquals(1, alt.frames)
    }
}
