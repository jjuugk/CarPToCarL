package io.github.shaonialife.carptocar.protocol

import io.github.shaonialife.carptocar.protocol.media.AudioSink
import io.github.shaonialife.carptocar.protocol.media.VideoSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动态委托的关键契约：facade 身份恒定，但每次调用读 provider 的当前值。
 * 这保证会话重建时替换 SessionController.videoSender 后，源侧无需重新 attach。
 */
class DelegatingSinksTest {
    private class FakeVideo(var running: Boolean = false) : VideoSink {
        val frames = mutableListOf<ByteArray>()
        var stops = 0
        override val isRunning: Boolean get() = running
        override fun seedCsd(annexB: ByteArray) = Unit
        override fun submitH264(data: ByteArray, keyFrame: Boolean, sourceTimestampMs: Long?): Boolean {
            frames += data
            return running
        }
        override fun onSourceRestart(reason: String) = Unit
        override fun noteWriteStall() = Unit
        override fun requestKeyFrame(): Boolean = running
        override fun pushNotice(lines: List<String>): Boolean = running
        override fun stop() { stops++; running = false }
    }

    private class FakeAudio(var running: Boolean = false) : AudioSink {
        val chunks = mutableListOf<Int>()
        override val isRunning: Boolean get() = running
        override fun feedPcm(srcPcm: ByteArray, size: Int, srcRate: Int, srcChannels: Int) { chunks += size }
        override fun onRecorded() = Unit
        override fun noteUnderflow(): Boolean = true
        override fun clearPcm() = Unit
        override fun restartPipeline(reason: String): Boolean = true
        override fun stop() { running = false }
    }

    @Test
    fun `video delegate follows provider reassignment`() {
        var current: VideoSink? = null
        val delegate = DelegatingVideoSink { current }

        // 尚未设置：no-op
        assertFalse(delegate.isRunning)
        assertFalse(delegate.submitH264(byteArrayOf(1), true, null))

        val first = FakeVideo(running = true)
        current = first
        assertTrue(delegate.isRunning)
        assertTrue(delegate.submitH264(byteArrayOf(1), true, null))
        assertEquals(1, first.frames.size)

        // 会话重建换成新实例——同一个 delegate 自动命中新对象
        val second = FakeVideo(running = true)
        current = second
        assertTrue(delegate.submitH264(byteArrayOf(2), false, null))
        assertEquals(1, first.frames.size)
        assertEquals(1, second.frames.size)

        // 字段清空后回落 no-op
        current = null
        assertFalse(delegate.isRunning)
        assertFalse(delegate.submitH264(byteArrayOf(3), true, null))
    }

    @Test
    fun `audio delegate follows provider reassignment`() {
        var current: AudioSink? = null
        val delegate = DelegatingAudioSink { current }
        val first = FakeAudio(running = true)
        current = first
        delegate.feedPcm(byteArrayOf(0), 8, 48000, 2)
        assertEquals(listOf(8), first.chunks)

        val second = FakeAudio(running = true)
        current = second
        delegate.feedPcm(byteArrayOf(0), 16, 48000, 2)
        assertEquals(listOf(16), second.chunks)
        assertEquals(1, first.chunks.size)
    }

    @Test
    fun `stop through delegate targets current instance only`() {
        var current: VideoSink? = null
        val delegate = DelegatingVideoSink { current }
        val first = FakeVideo(running = true)
        current = first
        val second = FakeVideo(running = true)
        current = second

        delegate.stop()
        assertEquals("旧实例不该被停", 0, first.stops)
        assertEquals("当前实例应被停", 1, second.stops)
    }
}
