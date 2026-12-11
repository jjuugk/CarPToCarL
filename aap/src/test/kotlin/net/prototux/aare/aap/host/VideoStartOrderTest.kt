package net.prototux.aare.aap.host

import net.prototux.aare.aap.SocketTransport
import net.prototux.aare.aap.channels.VideoChannel
import net.prototux.aare.aap.sim.HeadUnitSimulator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * `startAfterFocus` 这个实验开关的作用只有一个：**把 video START 挪到车机回
 * `VIDEO_FOCUS_PROJECTED` 之后**。历史顺序是 START 先发、焦点请求紧随其后，奥迪 3874
 * 实测 START 比焦点授予早 117 ms，怀疑车机在那一刻仍处于 NATIVE，解码器分配被跳过。
 *
 * 这里用回环 + [HeadUnitSimulator] 把两种顺序都跑一遍，断言 `onVideoReady` 触发时通道
 * 的焦点状态：历史顺序必须尚未拿到投影，开关打开必须已经拿到。不涉及真车、不涉及编码器。
 */
class VideoStartOrderTest {

    /**
     * 跑一轮服务发现 + 视频通道启动，返回 `onVideoReady` 那一刻通道的焦点状态。
     * 模拟器收到 VIDEO_FOCUS_REQUEST 会立刻回 PROJECTED 通知，所以两种顺序都能走完。
     */
    private fun focusSeenAtVideoReady(startAfterFocus: Boolean): Boolean {
        val server = ServerSocket(0)
        val carSocket = Socket("127.0.0.1", server.localPort)
        val phoneSocket = server.accept()
        server.close()

        val hu = HeadUnitSimulator(SocketTransport(carSocket))
        val ready = CountDownLatch(1)
        var focusedAtReady = true

        val host =
            AapSessionHost(
                transportFactory = { SocketTransport(phoneSocket) },
                deviceName = "loopback",
                startAfterFocus = startAfterFocus,
                listener =
                    object : AapSessionHost.Listener {
                        override fun onVideoReady(
                            channel: VideoChannel,
                            config: aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration,
                        ) {
                            focusedAtReady = channel.focused
                            ready.countDown()
                        }
                    },
            )
        try {
            assertTrue("session started", host.start())
            hu.start()
            assertTrue("video ready", ready.await(10, TimeUnit.SECONDS))
            return focusedAtReady
        } finally {
            host.stop()
            hu.stop()
        }
    }

    @Test
    fun `historical order starts the stream before any focus notification`() {
        assertFalse(
            "START 先发时，onVideoReady 早于焦点授予（这正是奥迪 3874 上的可疑时序）",
            focusSeenAtVideoReady(startAfterFocus = false),
        )
    }

    @Test
    fun `start after focus starts the stream once the head unit reports PROJECTED`() {
        assertTrue(
            "开关打开后，START 必须落在车机已授予投影之后",
            focusSeenAtVideoReady(startAfterFocus = true),
        )
    }
}
