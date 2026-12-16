package io.github.shaonialife.carptocar.protocol

import io.github.shaonialife.carptocar.protocol.media.VideoSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRouterEngineTest {
    @Test
    fun absentSourceRejectsInputAndDoesNotPretendToBeAttached() {
        val router = SourceRouterEngine()
        assertFalse(router.isAttached)
        assertFalse(router.isActive)
        assertEquals(0, router.canvasWidthPx)
        assertFalse(router.sendMediaKey(85))
        assertFalse(router.sendVoiceKey(1))
        assertFalse(router.startVoiceControl())
        assertFalse(router.sendHardKey(2))
        assertFalse(router.touch(0, 0, 0, false))
        assertFalse(router.requestKeyFrame())
        router.detachVideo()
    }

    @Test
    fun inputRetainsPayloadIncludingZeroCoordinateFingerRelease() {
        val source = FakeSource()
        val router = SourceRouterEngine().apply { install(source) }
        assertTrue(router.sendMediaKey(85))
        assertTrue(router.sendVoiceKey(7))
        assertTrue(router.startVoiceControl())
        assertTrue(router.sendHardKey(9))
        assertTrue(router.touch(2, 0, 0, false))
        assertTrue(router.requestKeyFrame())
        assertEquals(listOf("media:85", "voice:7", "assistant", "hard:9", "touch:2:0:0:false", "idr"), source.events)
        assertEquals(1280, router.canvasWidthPx)
        assertEquals(720, router.canvasHeightPx)
    }

    @Test
    fun sourceSwitchDoesNotStartOrStopEitherEngineImplicitly() {
        val first = FakeSource()
        val second = FakeSource().apply { accepted = false }
        val router = SourceRouterEngine().apply { install(first) }
        assertTrue(router.sendMediaKey(1))
        router.install(second)
        assertFalse(router.sendMediaKey(2))
        assertEquals(listOf("media:1"), first.events)
        assertEquals(listOf("media:2"), second.events)
    }

    @Test
    fun sourceKeepsSameFacadeWhileProtocolSwitchChangesVideoDestination() {
        val cp = FakeVideoSink()
        val aa = FakeVideoSink()
        val store =
            object : ProtocolStore {
                override fun load(): String = "carplay"

                override fun save(value: String) = Unit
            }
        val link = LinkRouterEngine(store)
        link.register(LinkProtocol.CARPLAY, ProtocolSinks(video = cp))
        link.register(LinkProtocol.AA, ProtocolSinks(video = aa))
        val source = FakeSource()
        val router = SourceRouterEngine().apply { install(source) }
        val messages = mutableListOf<String>()
        router.attachVideo(link.video) { messages += it }
        assertSame(link.video, source.sink)
        assertTrue(router.isAttached)
        source.sink!!.submitH264(byteArrayOf(1), true, null)
        link.select(LinkProtocol.AA)
        source.sink!!.submitH264(byteArrayOf(2), true, null)
        assertSame(link.video, source.sink)
        assertEquals(listOf(1), cp.frames)
        assertEquals(listOf(2), aa.frames)
        assertTrue(cp.stopped)
        assertEquals(listOf("attached"), messages)
        router.detachVideo()
        assertFalse(router.isAttached)
    }

    private class FakeSource : ProjectionSource {
        val events = mutableListOf<String>()
        var sink: VideoSink? = null
        var accepted = true
        override val isAttached: Boolean get() = sink != null
        override val isActive = true
        override val canvasWidthPx = 1280
        override val canvasHeightPx = 720

        override fun attachVideo(
            sink: VideoSink,
            log: (String) -> Unit,
        ) {
            this.sink = sink
            log("attached")
        }

        override fun detachVideo() {
            sink = null
        }

        override fun sendMediaKey(keyCode: Int): Boolean = record("media:$keyCode")

        override fun sendVoiceKey(keyCode: Int): Boolean = record("voice:$keyCode")

        override fun startVoiceControl(): Boolean = record("assistant")

        override fun sendHardKey(keyCode: Int): Boolean = record("hard:$keyCode")

        override fun touch(
            slot: Int,
            x: Int,
            y: Int,
            down: Boolean,
        ): Boolean = record("touch:$slot:$x:$y:$down")

        override fun requestKeyFrame(): Boolean = record("idr")

        private fun record(event: String): Boolean {
            events += event
            return accepted
        }
    }

    private class FakeVideoSink : VideoSink {
        val frames = mutableListOf<Int>()
        var stopped = false
        override val isRunning = true

        override fun seedCsd(annexB: ByteArray) = Unit

        override fun submitH264(
            data: ByteArray,
            keyFrame: Boolean,
            sourceTimestampMs: Long?,
        ): Boolean {
            frames += data[0].toInt()
            return true
        }

        override fun onSourceRestart(reason: String) = Unit

        override fun noteWriteStall() = Unit

        override fun requestKeyFrame(): Boolean = true

        override fun pushNotice(lines: List<String>): Boolean = false

        override fun stop() {
            stopped = true
        }
    }
}
