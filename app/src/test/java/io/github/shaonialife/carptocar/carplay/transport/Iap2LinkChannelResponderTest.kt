package io.github.shaonialife.carptocar.carplay.transport

import io.github.shaonialife.carptocar.carplay.iap2.Iap2LinkEngine
import io.github.shaonialife.carptocar.transport.InMemoryStreamPair
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 蓝牙 iAP2 链路「响应方起步」（issue #29）在 [Iap2LinkChannel] 层的验证。
 *
 * 换代奥迪 A5L 在收到我方主动 SYN 后数毫秒内直接关闭 RFCOMM（0 字节回包）；
 * 改 responderStart=true 后，本端只发 DETECT marker，等车机 SYN 再回 SYN|ACK。
 */
class Iap2LinkChannelResponderTest {

    @Test
    fun responderStartEmitsOnlyMarkerUntilPeerSynThenEchoesSynAck() {
        val pair = InMemoryStreamPair()
        val channel = Iap2LinkChannel(pair.sideA, name = "phone", responderStart = true)
        val completed = CountDownLatch(1)
        val failure = AtomicReference<String?>(null)
        val synAckControl = AtomicReference<Int?>(null)

        val peer =
            Thread({
                try {
                    val buffer = ByteArray(4096)
                    val beforePeerSyn = ByteArrayOutputStream()
                    // 等首包（DETECT marker），再观察 250ms，确认本端没有主动发 SYN。
                    val first = pair.sideB.read(buffer)
                    assertTrue("首包应可读", first > 0)
                    beforePeerSyn.write(buffer, 0, first)
                    Thread.sleep(250)
                    while (pair.sideB.read(buffer).also { if (it > 0) beforePeerSyn.write(buffer, 0, it) } > 0) {
                        // 端口未关闭时 read 会一直阻塞，这里只在有数据时循环一次后跳出
                        break
                    }
                    val before = beforePeerSyn.toByteArray()
                    assertTrue("响应方起步不应出现链路帧 FF5A，实际=${before.hex()}", !before.containsSynFrame())
                    assertTrue("响应方起步应发出 DETECT marker，实际=${before.hex()}", before.containsDetectMarker())

                    // 车机发纯 SYN（seq=33，模拟 issue #29 中的 A5L 车机）。
                    pair.sideB.write(peerSynFrame(33))

                    // 本端应回 SYN|ACK（ctl=0xC0）。
                    val deadline = System.currentTimeMillis() + 3_000L
                    val afterPeerSyn = ByteArrayOutputStream()
                    while (System.currentTimeMillis() < deadline && synAckControl.get() == null) {
                        val count = pair.sideB.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        afterPeerSyn.write(buffer, 0, count)
                        val frames = afterPeerSyn.toByteArray().extractLinkFrames()
                        frames.firstOrNull { it.control == 0xC0 }?.let { synAckControl.set(it.control) }
                    }
                    assertEquals("车机 SYN 后应回 SYN|ACK", 0xC0, synAckControl.get())
                } catch (error: Throwable) {
                    failure.set(error.message ?: error.javaClass.simpleName)
                } finally {
                    completed.countDown()
                }
            }, "mock-a5l-peer")
        peer.isDaemon = true
        peer.start()

        assertTrue("回显 SYN|ACK 超时：${failure.get()}", completed.await(6, TimeUnit.SECONDS))
        assertEquals(null, failure.get())
        assertTrue("链路应进入 NORMAL", channel.awaitReady(3_000L))
        channel.close()
    }

    @Test
    fun defaultInitiatorStartStillEmitsSynFirst() {
        val pair = InMemoryStreamPair()
        val channel = Iap2LinkChannel(pair.sideA, name = "phone")
        val buffer = ByteArray(4096)
        val count = pair.sideB.read(buffer)
        assertTrue("首包应可读", count > 0)
        val frames = buffer.copyOf(count).extractLinkFrames()
        assertTrue("默认发起方应先发纯 SYN，实际帧数=${frames.size}", frames.isNotEmpty())
        assertEquals("默认发起方首帧 ctl 应为 0x80", 0x80, frames.first().control)
        channel.close()
    }

    private class LinkFrame(val control: Int, val sequence: Int)

    private fun ByteArray.containsDetectMarker(): Boolean {
        val marker = byteArrayOf(0xFF.toByte(), 0x55, 0x02, 0x00, 0xEE.toByte(), 0x10)
        for (i in 0..size - marker.size) {
            if (marker.indices.all { this[i + it] == marker[it] }) return true
        }
        return false
    }

    private fun ByteArray.containsSynFrame(): Boolean = extractLinkFrames().isNotEmpty()

    /** 提取 `FF5A | u16 len | ctl | seq | ack | session | checksum ...` 帧摘要。 */
    private fun ByteArray.extractLinkFrames(): List<LinkFrame> {
        val out = ArrayList<LinkFrame>()
        var offset = 0
        while (offset + 9 <= size) {
            if ((this[offset].toInt() and 0xFF) != 0xFF || (this[offset + 1].toInt() and 0xFF) != 0x5A) {
                offset++
                continue
            }
            val length = ((this[offset + 2].toInt() and 0xFF) shl 8) or (this[offset + 3].toInt() and 0xFF)
            if (length < 9 || offset + length > size) break
            out += LinkFrame(this[offset + 4].toInt() and 0xFF, this[offset + 5].toInt() and 0xFF)
            offset += length
        }
        return out
    }

    /** 用引擎生成一份合法车机 SYN（marker + FF5A SYN + LSP），再改写序号与头校验和。 */
    private fun peerSynFrame(peerSequence: Int): ByteArray {
        val engine = Iap2LinkEngine()
        engine.start(0)
        val raw = engine.takeOutput()
        val synOffset = 6
        raw[synOffset + 5] = peerSequence.toByte()
        var sum = 0
        for (index in synOffset until synOffset + 8) sum += raw[index].toInt() and 0xFF
        raw[synOffset + 8] = (-sum and 0xFF).toByte()
        return raw
    }

    private fun ByteArray.hex(): String = joinToString(" ") { "%02x".format(it) }
}
