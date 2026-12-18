package io.github.shaonialife.carptocar.video

import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.carlife.CarLifeHuClient
import io.github.shaonialife.carptocar.carplay.airplay.AirPlayCrypto
import io.github.shaonialife.carptocar.carplay.airplay.StreamFrameCipher
import io.github.shaonialife.carptocar.carplay.media.video.VideoSender
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLifeVideoReplayOrderTest {
    @Test
    fun `ordered encoder init requires both versionMatched and featureConfigAcked`() {
        assertFalse(
            CarLifeHuClient.canSendOrderedEncoderInit(
                orderedInit = true,
                versionMatched = false,
                featureConfigAcked = false,
            ),
        )
        assertFalse(
            CarLifeHuClient.canSendOrderedEncoderInit(
                orderedInit = true,
                versionMatched = true,
                featureConfigAcked = false,
            ),
        )
        assertFalse(
            CarLifeHuClient.canSendOrderedEncoderInit(
                orderedInit = true,
                versionMatched = false,
                featureConfigAcked = true,
            ),
        )
        assertTrue(
            CarLifeHuClient.canSendOrderedEncoderInit(
                orderedInit = true,
                versionMatched = true,
                featureConfigAcked = true,
            ),
        )
        assertTrue(
            CarLifeHuClient.canSendOrderedEncoderInit(
                orderedInit = false,
                versionMatched = false,
                featureConfigAcked = false,
            ),
        )
    }

    @Test
    fun `ack timeout escapes the gate so engines that never confirm 98386 still get 98311`() {
        // 宝马 MGU-81 的引擎从不回 MD_FEATURE_CONFIG_DONE：featureConfigAcked 永远 false。
        // 1.2.51~1.2.53 因门禁永久拦住 98311 而黑屏。等满窗口后 ackTimedOut 置位必须放行。
        assertTrue(
            CarLifeHuClient.canSendOrderedEncoderInit(
                orderedInit = true,
                versionMatched = true,
                featureConfigAcked = false,
                ackTimedOut = true,
            ),
        )
        // 版本都没匹配时即使超时也不放行（逃生只解决 ACK，不解决版本协商）。
        assertFalse(
            CarLifeHuClient.canSendOrderedEncoderInit(
                orderedInit = true,
                versionMatched = false,
                featureConfigAcked = false,
                ackTimedOut = true,
            ),
        )
        // 未开启有序初始化时，逃生与否都无所谓，恒放行。
        assertTrue(
            CarLifeHuClient.canSendOrderedEncoderInit(
                orderedInit = false,
                versionMatched = true,
                featureConfigAcked = false,
                ackTimedOut = true,
            ),
        )
    }

    @Test
    fun `pending encoder init escapes after ack wait so reconnect cannot deadlock forever`() {
        // 视频口重连会重新 pushFeatureConfig，把 featureConfigAcked 清回 false；
        // 若引擎不回 65570，98311 会一直挂在 pending，看门狗每次重发也只是再压一次。
        // 等满窗口必须放行，否则「握手成功但引擎永不出帧」成了稳态。
        assertTrue(
            CarLifeHuClient.shouldEscapePendingEncoderInit(
                versionMatched = true,
                orderedInit = true,
                featureConfigAcked = false,
                ackTimedOut = false,
                pending = true,
                waitedMs = 2_000L,
            ),
        )
        // 版本都没匹配时，等再久也不能逃生——视频口可能在版本协商完成前就重连并压 pending，
        // 放行会把 98311 抢在 MD_VERSION_MATCH 之前发出去（2026-12-18 自查补漏）。
        assertFalse(
            CarLifeHuClient.shouldEscapePendingEncoderInit(
                versionMatched = false,
                orderedInit = true,
                featureConfigAcked = false,
                ackTimedOut = false,
                pending = true,
                waitedMs = 10_000L,
            ),
        )
        // 正常车 550~750ms 就回 ACK：窗口内绝不抢跑，防 98311 抢在 98386 前定档的语义不变。
        assertFalse(
            CarLifeHuClient.shouldEscapePendingEncoderInit(
                versionMatched = true,
                orderedInit = true,
                featureConfigAcked = false,
                ackTimedOut = false,
                pending = true,
                waitedMs = 1_950L,
            ),
        )
        // 没有 pending 说明 98311 已经发出或还没被门禁拦，不需要逃生。
        assertFalse(
            CarLifeHuClient.shouldEscapePendingEncoderInit(
                versionMatched = true,
                orderedInit = true,
                featureConfigAcked = false,
                ackTimedOut = false,
                pending = false,
                waitedMs = 10_000L,
            ),
        )
        // 已确认或本会话已超时逃生过：不该重复放行刷日志。
        assertFalse(
            CarLifeHuClient.shouldEscapePendingEncoderInit(
                versionMatched = true,
                orderedInit = true,
                featureConfigAcked = true,
                ackTimedOut = false,
                pending = true,
                waitedMs = 5_000L,
            ),
        )
        assertFalse(
            CarLifeHuClient.shouldEscapePendingEncoderInit(
                versionMatched = true,
                orderedInit = true,
                featureConfigAcked = false,
                ackTimedOut = true,
                pending = true,
                waitedMs = 5_000L,
            ),
        )
        // 有序模式关闭时本来就没有门禁，pending 逃生无意义。
        assertFalse(
            CarLifeHuClient.shouldEscapePendingEncoderInit(
                versionMatched = true,
                orderedInit = false,
                featureConfigAcked = false,
                ackTimedOut = false,
                pending = true,
                waitedMs = 5_000L,
            ),
        )
    }

    @Test
    fun `passthrough emits cropped sps VideoConfig before first encrypted IDR and local stop suppresses onEnded`() {
        val endedCalled = AtomicBoolean(false)
        val key = ByteArray(32) { (it + 3).toByte() }
        // Baseline 4:2:0: coded 1424x656, cropped visible 1412x654
        val sps = hex("67 42 80 28 da 01 64 14 f9 e9")
        val pps = hex("68 ce 3c 80")
        val idr = byteArrayOf(0x65, 0x11, 0x22, 0x33, 0x44)
        val pFrame = byteArrayOf(0x41, 0x55, 0x66, 0x77)
        val annexBKey = annexB(sps, pps, idr)
        val annexBP = annexB(pFrame)

        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val sender =
                VideoSender(
                    host = "127.0.0.1",
                    dataPort = server.localPort,
                    frameCipher = StreamFrameCipher.ChaCha(key),
                    width = 1280,
                    height = 720,
                    log = {},
                    onEnded = { endedCalled.set(true) },
                    liveSize = { 1280 to 720 },
                )
            try {
                assertTrue(sender.startPassthrough())
                val accepted = server.accept()
                accepted.soTimeout = 2_000
                val input = DataInputStream(accepted.getInputStream())

                // 新流首帧前到达的 P 帧必须被挡住，绝不能抢在 VideoConfig+IDR 前写出。
                assertFalse(sender.submitH264(annexBP, keyFrame = false, sourceTimestampMs = null))

                // 注入带裁剪 SPS 的 IDR + 紧随的 P 帧。
                assertTrue(sender.submitH264(annexBKey, keyFrame = true, sourceTimestampMs = null))
                assertTrue(sender.submitH264(annexBP, keyFrame = false, sourceTimestampMs = null))

                // 第 1 包必须是 VideoConfig (opcode=1)，且头部声明的是裁剪后 visible 1412x654。
                val cfgHead = ByteArray(128)
                input.readFully(cfgHead)
                assertEquals(1, cfgHead[4].toInt() and 0xFF)
                val cfgBodyLen = ByteBuffer.wrap(cfgHead, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val cfgDims = ByteBuffer.wrap(cfgHead, 16, 8).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(1412f, cfgDims.float, 0.001f)
                assertEquals(654f, cfgDims.float, 0.001f)
                val cfgBody = ByteArray(cfgBodyLen)
                input.readFully(cfgBody)
                assertEquals(1, cfgBody[0].toInt() and 0xFF) // avcC configurationVersion=1

                // 第 2 包必须是加密 IDR 帧 (opcode=0, nonce=0)，第 3 包是后续 P 帧 (nonce=1)。
                val idrHead = ByteArray(128)
                input.readFully(idrHead)
                assertEquals(0, idrHead[4].toInt() and 0xFF)
                val idrLen = ByteBuffer.wrap(idrHead, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val idrCipher = ByteArray(idrLen)
                input.readFully(idrCipher)
                val idrPlain = AirPlayCrypto.chachaOpen(key, AirPlayCrypto.nonce64(0), idrCipher, idrHead)
                assertEquals((4 + sps.size) + (4 + pps.size) + (4 + idr.size), idrPlain.size)
                assertEquals(listOf(7, 8, 5), nalTypesOfLengthPrefixed(idrPlain))

                val pHead = ByteArray(128)
                input.readFully(pHead)
                assertEquals(0, pHead[4].toInt() and 0xFF)
                val pLen = ByteBuffer.wrap(pHead, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val pCipher = ByteArray(pLen)
                input.readFully(pCipher)
                val pPlain = AirPlayCrypto.chachaOpen(key, AirPlayCrypto.nonce64(1), pCipher, pHead)
                assertEquals(4 + pFrame.size, pPlain.size)
                assertEquals(0x41, pPlain[4].toInt() and 0xFF)

                // 本地主动 stop() + detach() 不得误触发「对端断开」的 onEnded。
                CarLifeHijack.detach()
                sender.stop()
                accepted.close()
                Thread.sleep(50)
                assertFalse(endedCalled.get())
            } finally {
                sender.stop()
            }
        }
    }

    @Test
    fun `source restart keeps sending cached IDR keepalive until new IDR refreshes VideoConfig without nonce reuse`() {
        val clock = AtomicLong(1_000L)
        val key = ByteArray(32) { (it + 7).toByte() }
        val sps = hex("67 42 80 28 da 01 64 14 f9 e9")
        val pps = hex("68 ce 3c 80")
        val idr1 = byteArrayOf(0x65, 0x10, 0x20, 0x30)
        val idr2 = byteArrayOf(0x65, 0x41, 0x42, 0x43, 0x44)
        val pFrame = byteArrayOf(0x41, 0x70, 0x71)

        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val sender =
                VideoSender(
                    host = "127.0.0.1",
                    dataPort = server.localPort,
                    frameCipher = StreamFrameCipher.ChaCha(key),
                    width = 1280,
                    height = 720,
                    log = {},
                    clockMillis = { clock.get() },
                )
            try {
                assertTrue(sender.startPassthrough())
                val accepted = server.accept()
                accepted.soTimeout = 2_000
                val input = DataInputStream(accepted.getInputStream())

                // 1) 首帧 SPS+PPS+IDR1：发出 VideoConfig + IDR1 (nonce=0)
                assertTrue(sender.submitH264(annexB(sps, pps, idr1), keyFrame = true, sourceTimestampMs = null))
                readPacket(input).also { (op, _, _) -> assertEquals(1, op) }
                readPacket(input).also { (op, head, body) ->
                    assertEquals(0, op)
                    val plain = AirPlayCrypto.chachaOpen(key, AirPlayCrypto.nonce64(0), body, head)
                    assertEquals(listOf(7, 8, 5), nalTypesOfLengthPrefixed(plain))
                }

                // 2) CarLife 源重建空窗期：P 帧必须挡住，但空闲保活仍必须能重发旧 IDR1 (nonce=1)，防止车机 30s 零帧拆链
                sender.onSourceRestart("CarLife 会话重建")
                clock.addAndGet(200L)
                assertFalse(sender.submitH264(annexB(pFrame), keyFrame = false, sourceTimestampMs = null))
                clock.addAndGet(1_500L)
                sender.resendIdleFrameForTest()
                readPacket(input).also { (op, head, body) ->
                    assertEquals(0, op)
                    val plain = AirPlayCrypto.chachaOpen(key, AirPlayCrypto.nonce64(1), body, head)
                    assertEquals(listOf(7, 8, 5), nalTypesOfLengthPrefixed(plain))
                }

                // 3) 新会话首个裸 IDR2 到达（无内联 SPS，走缓存 csd 兜底）：重发 VideoConfig + IDR2 (nonce=2，绝不归零)
                clock.addAndGet(100L)
                assertTrue(sender.submitH264(annexB(idr2), keyFrame = true, sourceTimestampMs = null))
                readPacket(input).also { (op, _, _) -> assertEquals(1, op) }
                readPacket(input).also { (op, head, body) ->
                    assertEquals(0, op)
                    val plain = AirPlayCrypto.chachaOpen(key, AirPlayCrypto.nonce64(2), body, head)
                    assertEquals(listOf(5), nalTypesOfLengthPrefixed(plain))
                    assertEquals(0x41, plain[5].toInt() and 0xFF)
                }
                accepted.close()
            } finally {
                sender.stop()
            }
        }
    }

    @Test
    fun `codec reinit with in-band SPS resets delivery gate PTS baseline without false resync after PDC return`() {
        val clock = AtomicLong(10_000L)
        val key = ByteArray(32) { (it + 11).toByte() }
        val sps = hex("67 42 80 28 da 01 64 14 f9 e9")
        val pps = hex("68 ce 3c 80")
        val idr = byteArrayOf(0x65, 0x11, 0x22, 0x33)
        val pFrame = byteArrayOf(0x41, 0x55, 0x66)

        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val sender =
                VideoSender(
                    host = "127.0.0.1",
                    dataPort = server.localPort,
                    frameCipher = StreamFrameCipher.ChaCha(key),
                    width = 1280,
                    height = 720,
                    log = {},
                    clockMillis = { clock.get() },
                )
            val drain =
                Thread {
                    runCatching {
                        server.accept().use { s ->
                            val buf = ByteArray(4096)
                            while (s.getInputStream().read(buf) >= 0) {
                                // drain
                            }
                        }
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
            try {
                assertTrue(sender.startPassthrough())
                // 第一代编码器建立低 offset 基线（now=10_000, ts=9_990 -> offset=10ms）
                assertTrue(sender.submitH264(annexB(sps, pps, idr), keyFrame = true, sourceTimestampMs = 9_990L))
                repeat(25) {
                    val now = clock.addAndGet(50L)
                    assertTrue(sender.submitH264(annexB(pFrame), keyFrame = false, sourceTimestampMs = now - 10L))
                }

                // 倒车雷达退回后触发 98311 编码器重建：新编码器携带 SPS+PPS+IDR，但 PTS 起点整体回退 2240ms
                val reinitAt = clock.addAndGet(50L)
                assertTrue(sender.submitH264(annexB(sps, pps, idr), keyFrame = true, sourceTimestampMs = reinitAt - 2_250L))
                // 连续送 3 秒 P 帧（> SUSTAIN_MS=2000ms）：不应误判为排队延迟而跳帧丢弃任何 P 帧
                repeat(60) {
                    val now = clock.addAndGet(50L)
                    assertTrue(sender.submitH264(annexB(pFrame), keyFrame = false, sourceTimestampMs = now - 2_250L))
                }
            } finally {
                sender.stop()
                drain.join(1_000)
            }
        }
    }

    private fun readPacket(input: DataInputStream): Triple<Int, ByteArray, ByteArray> {
        val head = ByteArray(128)
        input.readFully(head)
        val op = head[4].toInt() and 0xFF
        val len = ByteBuffer.wrap(head, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val body = ByteArray(len)
        if (len > 0) input.readFully(body)
        return Triple(op, head, body)
    }

    private fun annexB(vararg nals: ByteArray): ByteArray {
        val total = nals.sumOf { 4 + it.size }
        val out = ByteBuffer.allocate(total)
        nals.forEach { nal ->
            out.put(byteArrayOf(0, 0, 0, 1))
            out.put(nal)
        }
        return out.array()
    }

    private fun nalTypesOfLengthPrefixed(data: ByteArray): List<Int> {
        val types = ArrayList<Int>()
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        while (buf.remaining() >= 4) {
            val len = buf.int
            types += buf.get().toInt() and 0x1F
            buf.position(buf.position() + len - 1)
        }
        return types
    }

    private fun hex(value: String): ByteArray =
        value
            .split(" ")
            .map { it.toInt(16).toByte() }
            .toByteArray()
}
