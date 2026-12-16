package io.github.shaonialife.carptocar.protocol

import io.github.shaonialife.carptocar.protocol.media.AudioSink
import io.github.shaonialife.carptocar.protocol.media.VideoSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 协议路由核心的契约测试。新增协议实现前先跑这里，确保「切协议只换目标、源不感知」。
 */
class LinkRouterEngineTest {
    private class FakeVideo(
        var running: Boolean = false,
    ) : VideoSink {
        val frames = mutableListOf<ByteArray>()
        var csd: ByteArray? = null
        var restarts = 0
        var stalls = 0
        var keyFrames = 0
        var notices = 0
        var stops = 0

        override val isRunning: Boolean get() = running
        override fun seedCsd(annexB: ByteArray) { csd = annexB }
        override fun submitH264(data: ByteArray, keyFrame: Boolean, sourceTimestampMs: Long?): Boolean {
            frames += data
            return running
        }
        override fun onSourceRestart(reason: String) { restarts++ }
        override fun noteWriteStall() { stalls++ }
        override fun requestKeyFrame(): Boolean { keyFrames++; return running }
        override fun pushNotice(lines: List<String>): Boolean { notices++; return running }
        override fun stop() { stops++; running = false }
    }

    private class FakeAudio(
        var running: Boolean = false,
    ) : AudioSink {
        val chunks = mutableListOf<Int>()
        var recorded = 0
        var underflows = 0
        var clears = 0
        var restarts = 0
        var stops = 0

        override val isRunning: Boolean get() = running
        override fun feedPcm(srcPcm: ByteArray, size: Int, srcRate: Int, srcChannels: Int) {
            chunks += size
        }
        override fun onRecorded() { recorded++ }
        override fun noteUnderflow(): Boolean { underflows++; return true }
        override fun clearPcm() { clears++ }
        override fun restartPipeline(reason: String): Boolean { restarts++; return true }
        override fun stop() { stops++; running = false }
    }

    private fun engine(initial: String? = null): LinkRouterEngine =
        LinkRouterEngine(InMemoryProtocolStore(initial))

    @Test
    fun `defaults to carplay and facades are no-op before registration`() {
        val router = engine()
        assertEquals(LinkProtocol.CARPLAY, router.current)
        assertFalse(router.video.isRunning)
        assertFalse(router.mediaAudio.isRunning)
        assertFalse(router.navAudio.isRunning)
        // no-op 不抛异常，返回安全值
        assertFalse(router.video.submitH264(byteArrayOf(1), true, null))
        assertFalse(router.video.requestKeyFrame())
        assertFalse(router.mediaAudio.noteUnderflow())
        router.video.onSourceRestart("before registration")
        router.mediaAudio.feedPcm(byteArrayOf(0), 1, 48000, 2)
    }

    @Test
    fun `facades forward to currently selected protocol sinks`() {
        val router = engine()
        val cpVideo = FakeVideo(running = true)
        val cpMedia = FakeAudio(running = true)
        val aaVideo = FakeVideo(running = true)
        val aaMedia = FakeAudio(running = true)

        router.register(LinkProtocol.CARPLAY, ProtocolSinks(cpVideo, cpMedia, null))
        router.register(LinkProtocol.AA, ProtocolSinks(aaVideo, aaMedia, null))

        // 默认 CARPLAY：帧进 cp，不进 aa
        assertTrue(router.video.isRunning)
        assertTrue(router.video.submitH264(byteArrayOf(1, 2, 3), true, 100L))
        assertEquals(1, cpVideo.frames.size)
        assertEquals(0, aaVideo.frames.size)
        router.mediaAudio.feedPcm(byteArrayOf(0), 8, 48000, 2)
        assertEquals(listOf(8), cpMedia.chunks)
        assertEquals(0, aaMedia.chunks.size)

        // 切 AA：帧进 aa，cp 被停
        assertTrue(router.select(LinkProtocol.AA))
        assertEquals(1, cpVideo.stops)
        assertEquals(1, cpMedia.stops)
        assertTrue(router.video.submitH264(byteArrayOf(9), false, 200L))
        assertEquals(1, cpVideo.frames.size) // 不变
        assertEquals(1, aaVideo.frames.size)
        router.mediaAudio.feedPcm(byteArrayOf(0), 16, 48000, 2)
        assertEquals(listOf(16), aaMedia.chunks)
    }

    @Test
    fun `select is idempotent and stops old sinks exactly once`() {
        val router = engine()
        val cpVideo = FakeVideo(running = true)
        router.register(LinkProtocol.CARPLAY, ProtocolSinks(cpVideo, null, null))
        router.register(LinkProtocol.AA, ProtocolSinks(FakeVideo(running = true), null, null))

        assertFalse("选当前协议应返回 false", router.select(LinkProtocol.CARPLAY))
        assertEquals(0, cpVideo.stops)

        assertTrue(router.select(LinkProtocol.AA))
        assertEquals(1, cpVideo.stops)
        assertFalse("重复切到 AA 不应再停", router.select(LinkProtocol.AA))
        assertEquals(1, cpVideo.stops)
    }

    @Test
    fun `bad persisted value falls back to carplay`() {
        val router = engine("a-future-protocol")
        assertEquals(LinkProtocol.CARPLAY, router.current)
    }

    @Test
    fun `persisted selection is honored and select writes through`() {
        val store = InMemoryProtocolStore()
        val router = LinkRouterEngine(store)

        assertTrue(router.select(LinkProtocol.AA))
        assertEquals(LinkProtocol.AA.prefKey, store.load())

        // 新引擎读同一存储，应恢复 AA
        val restored = LinkRouterEngine(store)
        assertEquals(LinkProtocol.AA, restored.current)
    }

    @Test
    fun `nav audio routes independently from media audio`() {
        val router = engine()
        val nav = FakeAudio(running = true)
        router.register(LinkProtocol.CARPLAY, ProtocolSinks(null, null, nav))

        router.navAudio.feedPcm(byteArrayOf(0), 32, 48000, 1)
        assertEquals(listOf(32), nav.chunks)
        assertTrue(router.navAudio.isRunning)
        assertFalse(router.mediaAudio.isRunning)
    }

    @Test
    fun `unregister turns protocol facades into no-op`() {
        val router = engine()
        val cpVideo = FakeVideo(running = true)
        router.register(LinkProtocol.CARPLAY, ProtocolSinks(cpVideo, null, null))
        assertTrue(router.video.isRunning)

        router.unregister(LinkProtocol.CARPLAY)
        assertFalse(router.video.isRunning)
        assertFalse(router.video.submitH264(byteArrayOf(1), true, null))
    }
}
