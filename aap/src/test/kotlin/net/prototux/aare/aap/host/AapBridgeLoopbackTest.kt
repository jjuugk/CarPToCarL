package net.prototux.aare.aap.host

import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration
import aap_protobuf.service.control.message.UserSwitchStatusOuterClass.UserSwitchStatus
import net.prototux.aare.aap.SocketTransport
import net.prototux.aare.aap.sim.HeadUnitSimulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 端到端验证搬入主仓后的 AA 协议栈 + [AapFrameBridge] + [AapSessionHost]：
 *  - 自签证书完成握手/服务发现（AapSessionHost 建 channels）；
 *  - CarLife 形态的 Annex-B 帧经 bridge 送到车机，逐字节一致；
 *  - config 不重复推、源重启不重置帧计数。
 *
 * 这是本机无车机/无 adb 时能证伪的全部；真车证书 + BT/WiFi transport 属于 M3。
 */
class AapBridgeLoopbackTest {

    private val sps = byteArrayOf(0, 0, 0, 1, 0x67.toByte(), 0x42.toByte(), 0, 0x1e.toByte())
    private val pps = byteArrayOf(0, 0, 0, 1, 0x68.toByte(), 0xce.toByte(), 0x3c.toByte(), 0x80.toByte())
    private val keyFrame = byteArrayOf(0, 0, 0, 1, 0x65.toByte(), 0x88.toByte(), 0x84.toByte(), 0x21.toByte(), 0xa0.toByte(), 1)

    @Test
    fun bridgeRejectsPFramesAfterRestartAndRequestsUntilARealKeyFrameArrives() {
        val server = ServerSocket(0)
        val carSocket = Socket("127.0.0.1", server.localPort)
        val phoneSocket = server.accept()
        server.close()
        val hu = HeadUnitSimulator(SocketTransport(carSocket))
        val focus = CountDownLatch(1)
        val host = AapSessionHost(
            transportFactory = { SocketTransport(phoneSocket) },
            deviceName = "loopback",
            listener = object : AapSessionHost.Listener {
                override fun onVideoReady(channel: net.prototux.aare.aap.channels.VideoChannel, config: VideoConfiguration) = Unit
                override fun onVideoFocus(projected: Boolean) { if (projected) focus.countDown() }
            },
        )
        try {
            assertTrue(host.start())
            hu.start()
            assertTrue(focus.await(10, TimeUnit.SECONDS))
            val bridge = AapFrameBridge(host.video!!)
            val delta = byteArrayOf(0, 0, 1, 0x41, 0xe0.toByte())
            assertTrue(!bridge.feed(keyFrame, 1, true, false))
            bridge.seedCsd(sps + pps)
            assertTrue(!bridge.feed(delta, 2, false, false))
            assertTrue(bridge.feed(keyFrame, 3, true, false))
            assertTrue(bridge.feed(delta, 4, false, false))
            bridge.requestKeyFrame()
            assertTrue(!bridge.feed(delta, 5, false, false))
            assertTrue(bridge.feed(keyFrame, 6, true, false))
            bridge.onSourceRestart()
            assertTrue(!bridge.feed(keyFrame, 7, true, false))
            bridge.seedCsd(sps + pps)
            assertTrue(bridge.feed(keyFrame, 8, true, false))
        } finally {
            host.stop()
            hu.stop()
        }
    }

    @Test
    fun aapFrameBridgeDeliversExactAnnexBThroughHost() {
        // 建本地回环：phone socket ↔ head-unit simulator socket
        val server = ServerSocket(0)
        val huSocket = Socket("127.0.0.1", server.localPort)
        val phoneSocket = server.accept()
        server.close()

        val recorded = ByteArrayOutputStream()
        val hu = HeadUnitSimulator(SocketTransport(huSocket), maxUnacked = 2, videoOut = recorded)
        val running = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val focus = CountDownLatch(1)
        val encoding = AtomicBoolean(false)
        var closeError: Throwable? = null

        val bridgeRef = arrayOfNulls<AapFrameBridge>(1)
        val host = AapSessionHost(
            transportFactory = { SocketTransport(phoneSocket) },
            deviceName = "loopback",
            listener = object : AapSessionHost.Listener {
                override fun onVideoReady(channel: net.prototux.aare.aap.channels.VideoChannel, config: VideoConfiguration) {
                    bridgeRef[0] = AapFrameBridge(channel)
                    bridgeRef[0]?.seedCsd(sps + pps)
                    ready.countDown()
                }
                override fun onVideoFocus(projected: Boolean) {
                    // AARE 在 focus 批准前会丢弃帧，IDR 必须在 PROJECTED 后推（M0 同款）。
                    if (projected) {
                        bridgeRef[0]?.feed(keyFrame, ptsUs = 0, key = true, config = false)
                        focus.countDown()
                    }
                }
                override fun onRunning() = running.countDown()
                override fun onClosed(reason: String, error: Throwable?) { closeError = error }
            },
        )

        assertTrue("session RUNNING", host.start())
        hu.start()
        assertTrue("running", running.await(10, TimeUnit.SECONDS))
        assertTrue("video ready", ready.await(5, TimeUnit.SECONDS))
        assertTrue("projected focus", focus.await(5, TimeUnit.SECONDS))
        assertTrue("first frame", hu.firstVideoFrame.await(5, TimeUnit.SECONDS))
        Thread.sleep(200)
        host.stop()
        hu.stop()

        val received = recorded.toByteArray()
        assertTrue("SPS+PPS intact", contains(received, sps + pps))
        assertTrue("IDR payload intact", contains(received, keyFrame))
        assertTrue("frames delivered", hu.videoFrames.get() >= 1)
        assertEquals("no close error", null, closeError)
    }

    @Test
    fun answersConnectedDeviceAndUserSwitchRequestsWithoutInventingDevices() {
        val server = ServerSocket(0)
        val huSocket = Socket("127.0.0.1", server.localPort)
        val phoneSocket = server.accept()
        server.close()

        val hu = HeadUnitSimulator(SocketTransport(huSocket))
        val running = CountDownLatch(1)
        val host = AapSessionHost(
            transportFactory = { SocketTransport(phoneSocket) },
            deviceName = "loopback",
            listener = object : AapSessionHost.Listener {
                override fun onVideoReady(channel: net.prototux.aare.aap.channels.VideoChannel, config: VideoConfiguration) = Unit
                override fun onRunning() = running.countDown()
            },
        )

        assertTrue("session starts", host.start())
        hu.start()
        assertTrue("session runs", running.await(10, TimeUnit.SECONDS))

        assertTrue("phone requests the car's device list", host.requestCarConnectedDevices())
        assertTrue("car receives device-list request", hu.connectedDeviceRequests.poll(5, TimeUnit.SECONDS) != null)

        hu.requestUserSwitch("loopback", 7)
        val accepted = hu.userSwitchResponses.poll(5, TimeUnit.SECONDS)
        assertTrue("user switch response", accepted != null)
        assertEquals(UserSwitchStatus.STATUS_OK, accepted!!.status)
        assertEquals("loopback", accepted.selectedDevice.deviceName)
        assertEquals(7, accepted.selectedDevice.deviceId)

        hu.requestUserSwitch("another phone", 8)
        val rejected = hu.userSwitchResponses.poll(5, TimeUnit.SECONDS)
        assertTrue("mismatched device response", rejected != null)
        assertEquals(UserSwitchStatus.ERROR_INVALID_REQUEST, rejected!!.status)

        host.stop()
        hu.stop()
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (start in 0..haystack.size - needle.size) {
            for (i in needle.indices) if (haystack[start + i] != needle[i]) continue@outer
            return true
        }
        return false
    }

    @Test
    fun videoRecoversAfterAnAckWindowStallsAndReturnsToPacing() {
        val server = ServerSocket(0)
        val huSocket = Socket("127.0.0.1", server.localPort)
        val phoneSocket = server.accept()
        server.close()
        val hu = HeadUnitSimulator(SocketTransport(huSocket), maxUnacked = 2)
        val focused = CountDownLatch(1)
        val host = AapSessionHost(
            transportFactory = { SocketTransport(phoneSocket) },
            deviceName = "loopback",
            listener = object : AapSessionHost.Listener {
                override fun onVideoReady(channel: net.prototux.aare.aap.channels.VideoChannel, config: VideoConfiguration) {
                    channel.ackStallMs = 100
                    channel.sendCodecConfig(sps + pps, 0, sps.size + pps.size)
                }
                override fun onVideoFocus(projected: Boolean) {
                    if (projected) focused.countDown()
                }
            },
        )
        try {
            assertTrue(host.start())
            hu.start()
            assertTrue(focused.await(10, TimeUnit.SECONDS))
            val ch = host.video!!
            val bridge = AapFrameBridge(ch)
            bridge.seedCsd(sps + pps)
            hu.ackVideo = false
            repeat(4) { bridge.feed(keyFrame, it * 33_333L, true, false) }
            val sent = ch.streamSent
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (ch.streamSent <= sent && System.nanoTime() < deadline) {
                Thread.sleep(20)
                bridge.feed(keyFrame, 200_000, true, false)
            }
            assertTrue("stalled window resumes sending", ch.streamSent > sent)
            assertTrue("recovery enters ackless mode", ch.ackless)
            hu.ackVideo = true
            val ackDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (ch.ackless && System.nanoTime() < ackDeadline) {
                bridge.feed(keyFrame, 300_000, true, false)
                Thread.sleep(20)
            }
            assertTrue("ACK restores pacing", !ch.ackless)
        } finally {
            host.stop()
            hu.stop()
        }
    }
}
