package io.github.shaonialife.carptocar.carplay.iap2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SYN 版本分叉、参数夹取与严格按序重组 / EAK 专项测试。 */
class Iap2LinkEngineReorderTest {
    @Test
    fun versionTwoSynWithExtensionsAndUnrelFlagIsAdopted() {
        val phone = Iap2LinkEngine()
        phone.enterNegotiating()

        // extCount=1, ext=[AA], sessionCount=2, 会话表 {1:kind0/unrel0/v2, 12:kind1/unrel1/v2}
        val extra =
            byteArrayOf(
                1, 0xAA.toByte(), 2,
                1, 0, 2,
                12, 0x81.toByte(), 2,
            )
        val lsp = ByteArray(10 + extra.size)
        lsp[0] = 2
        lsp[1] = 0x7F.toByte()
        lsp[2] = 0x04
        lsp[3] = 0x00
        lsp[4] = 0x0B
        lsp[5] = 0xB8.toByte()
        lsp[6] = 0x00
        lsp[7] = 0x64
        lsp[8] = 10
        lsp[9] = 3
        extra.copyInto(lsp, 10)

        phone.feed(frame(0x80, 33, 0, 10, lsp), 1)

        assertEquals(Iap2LinkEngine.State.NORMAL, phone.state)
        val sync = phone.peerSynchronization
        assertNotNull(sync)
        assertEquals(2, sync!!.sessions.size)
        assertEquals(Iap2LinkEngine.SessionDescriptor(1, 0, 2, false), sync.sessions[0])
        assertEquals(Iap2LinkEngine.SessionDescriptor(12, 1, 2, true), sync.sessions[1])
        // 回显仍为 version 1 的 3B/项会话表，且未把 unrel 位写进 kind
        val echo = parseDataFrames(phone.takeOutput()).last()
        assertNotNull(echo)
        assertEquals(0x80 or 0x40, echo!!.control and (0x80 or 0x40))
        assertEquals(1, echo.payload[0].toInt())
        assertEquals(2, (echo.payload.size - 10) / 3)
        assertEquals(0, echo.payload[10 + 1].toInt())
        assertEquals("回显的 kind 必须去掉 unrel 位", 1, echo.payload[10 + 4].toInt())
    }

    @Test
    fun versionZeroSynHasNoSessionTable() {
        val phone = Iap2LinkEngine()
        phone.enterNegotiating()
        val lsp = ByteArray(10)
        lsp[0] = 0
        lsp[1] = 0x7F.toByte()
        lsp[2] = 0x04
        lsp[3] = 0x00
        lsp[4] = 0x0B
        lsp[5] = 0xB8.toByte()
        lsp[6] = 0x00
        lsp[7] = 0x64
        lsp[8] = 10
        lsp[9] = 3
        phone.feed(frame(0x80, 17, 0, 10, lsp), 1)
        assertEquals(Iap2LinkEngine.State.NORMAL, phone.state)
        assertTrue(phone.peerSynchronization!!.sessions.isEmpty())
    }

    @Test
    fun invalidSynParametersAreClampedButNoAckIsPreserved() {
        val phone = Iap2LinkEngine()
        phone.enterNegotiating()
        val lsp = ByteArray(13) // 10B 头 + 1 个 3B 会话项
        lsp[0] = 1
        lsp[1] = 0 // maxOutstanding 越界 → 1
        lsp[2] = 0x04
        lsp[3] = 0x00
        lsp[4] = 0x03
        lsp[5] = 0xE8.toByte()
        lsp[6] = 0x00
        lsp[7] = 0x05 // cumAckTimeout 5 < 10 → 10
        lsp[8] = 40 // maxRetransmissions > 30 → 30
        lsp[9] = 0x7F // maxCumAck > maxOutstanding → 1
        lsp[10] = 10
        lsp[11] = 0
        lsp[12] = 2
        phone.feed(frame(0x80, 21, 0, 10, lsp), 1)
        val sync = phone.peerSynchronization
        assertNotNull(sync)
        assertEquals(1, sync!!.maxOutgoing)
        assertEquals(30, sync.maxRetransmissions)
        assertEquals(1, sync.maxAcknowledgements)
        assertEquals(10, sync.acknowledgementTimeoutMillis)
        assertEquals(1, sync.sessions.size)

        // noAck（四参数全 0）不得被夹取成非零，否则会破坏零 ACK 链路
        val noAckLsp = ByteArray(10)
        noAckLsp[0] = 1
        noAckLsp[1] = 0
        noAckLsp[2] = 0xFF.toByte()
        noAckLsp[3] = 0xFF.toByte()
        val noAckEngine = Iap2LinkEngine()
        noAckEngine.enterNegotiating()
        noAckEngine.feed(frame(0x80, 55, 0, 10, noAckLsp), 1)
        val noAckSync = noAckEngine.peerSynchronization
        assertNotNull(noAckSync)
        assertEquals(0, noAckSync!!.maxOutgoing)
        assertEquals(0, noAckSync.maxRetransmissions)
        assertEquals(0, noAckSync.maxAcknowledgements)
        assertEquals(0, noAckSync.acknowledgementTimeoutMillis)
    }

    @Test
    fun strictReorderingBuffersGapAndSendsEakThenDrainsInOrder() {
        val phone = Iap2LinkEngine(strictReordering = true)
        val accessory = Iap2LinkEngine()
        phone.start(0)
        accessory.start(0)
        var lastSentAck = 0
        phone.onFrameSent = { _, _, ack, _, _ -> lastSentAck = ack }
        exchangeUntilNormal(phone, accessory)
        phone.takeOutput()
        val base = lastSentAck

        val outOfOrderEvents = ArrayList<Int>()
        phone.onOutOfOrderFrame = { sequence, buffered -> outOfOrderEvents += sequence * 100 + buffered }

        val msg1 = Iap2Csm.encode(0x1D00)
        val msg2 = Iap2Csm.encode(0x1D01)
        val aheadSequence = (base + 2) and 0xFF
        phone.feed(frame(0x40, aheadSequence, 0, 10, msg2), 1)

        assertEquals(1, outOfOrderEvents.size)
        assertEquals(aheadSequence * 100 + 1, outOfOrderEvents[0])
        assertTrue("缺口帧不得提前上抛", pollControls(phone).isEmpty())
        val eakFrames = parseDataFrames(phone.takeOutput())
        assertTrue("必须主动发出 EAK（control=0x60）", eakFrames.any { it.control == 0x60 && it.ack == base })

        phone.feed(frame(0x40, (base + 1) and 0xFF, 0, 10, msg1), 2)
        val delivered = pollControls(phone)
        assertEquals(2, delivered.size)
        assertArrayEquals(msg1, delivered[0])
        assertArrayEquals(msg2, delivered[1])
        assertEquals(
            "按序排空后 ACK 水位必须推进到最后一帧",
            aheadSequence,
            parseDataFrames(phone.takeOutput()).last()!!.ack,
        )
    }

    @Test
    fun strictReorderingRetransmitsWholeGapWindowOnInboundEak() {
        val phone = Iap2LinkEngine(strictReordering = true)
        val accessory = Iap2LinkEngine()
        phone.start(0)
        accessory.start(0)
        exchangeUntilNormal(phone, accessory)
        phone.takeOutput()

        val payload = Iap2Csm.encode(0x1D00)
        repeat(4) { assertTrue(phone.sendControl(payload, 1)) }
        val sent = phone.takeOutput()
        val firstSeq = parseDataFrames(sent).first().seq
        phone.advanceTime(10)

        // 对端用 EAK 声明从首帧开始整段缺口
        val eak = frame(0x60, 99, firstSeq, 10, null)
        phone.feed(eak, 20)
        val retransmitted = parseDataFrames(phone.takeOutput())
        val dataFrames = retransmitted.filter { it.control == 0x40 && it.payload.isNotEmpty() }
        assertTrue("必须一次补发整个缺口窗口（>=2 帧），而非只补最靠前 1 帧", dataFrames.size >= 2)
        assertFalse("补发帧不得超出单次上限 4", dataFrames.size > 4)
    }

    @Test
    fun defaultModeStillAcceptsSequenceJumpForCompatibility() {
        val phone = Iap2LinkEngine()
        val accessory = Iap2LinkEngine()
        phone.start(0)
        accessory.start(0)
        var lastSentAck = 0
        phone.onFrameSent = { _, _, ack, _, _ -> lastSentAck = ack }
        exchangeUntilNormal(phone, accessory)
        phone.takeOutput()
        val base = lastSentAck

        val msg = Iap2Csm.encode(0x1D00)
        phone.feed(frame(0x40, (base + 3) and 0xFF, 0, 10, msg), 1)
        val delivered = pollControls(phone)
        assertEquals("默认模式仍接受跳号，不破坏既有真车账法兼容", 1, delivered.size)
        assertArrayEquals(msg, delivered[0])
    }

    private fun lastAck(bytes: ByteArray): Int = parseDataFrames(bytes).lastOrNull()?.ack ?: 0

    /** 从含 marker 的出向字节流中逐个提取 FF5A 数据帧。 */
    private fun parseDataFrames(bytes: ByteArray): List<Iap2LinkPacket.LinkPacket> {
        val out = ArrayList<Iap2LinkPacket.LinkPacket>()
        var offset = 0
        while (offset + Iap2LinkPacket.HEADER_BYTES <= bytes.size) {
            if (bytes[offset] == 0xFF.toByte() && bytes[offset + 1] == 0x5A.toByte()) {
                val length =
                    ((bytes[offset + 2].toInt() and 0xFF) shl 8) or (bytes[offset + 3].toInt() and 0xFF)
                if (length >= Iap2LinkPacket.HEADER_BYTES && offset + length <= bytes.size) {
                    var sum = 0
                    for (index in offset until offset + 8) sum += bytes[index].toInt() and 0xFF
                    if ((-sum and 0xFF) == (bytes[offset + 8].toInt() and 0xFF)) {
                        out +=
                            Iap2LinkPacket.LinkPacket(
                                control = bytes[offset + 4].toInt() and 0xFF,
                                seq = bytes[offset + 5].toInt() and 0xFF,
                                ack = bytes[offset + 6].toInt() and 0xFF,
                                sessionId = bytes[offset + 7].toInt() and 0xFF,
                                payload =
                                    if (length > Iap2LinkPacket.HEADER_BYTES) {
                                        bytes.copyOfRange(offset + Iap2LinkPacket.HEADER_BYTES, offset + length - 1)
                                    } else {
                                        ByteArray(0)
                                    },
                            )
                    }
                    offset += length
                    continue
                }
            }
            offset++
        }
        return out
    }

    private fun pollControls(engine: Iap2LinkEngine): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        while (true) {
            when (val event = engine.pollEvent() ?: return out) {
                is Iap2LinkEngine.Event.Control -> out += event.bytes
                is Iap2LinkEngine.Event.Dead -> error("engine died: ${event.reason}")
            }
        }
    }

    private fun exchangeUntilNormal(
        a: Iap2LinkEngine,
        b: Iap2LinkEngine,
    ) {
        var guard = 0
        while ((a.state != Iap2LinkEngine.State.NORMAL || b.state != Iap2LinkEngine.State.NORMAL) && guard++ < 10) {
            b.feed(a.takeOutput(), guard.toLong())
            a.feed(b.takeOutput(), guard.toLong())
        }
        assertEquals(Iap2LinkEngine.State.NORMAL, a.state)
        assertEquals(Iap2LinkEngine.State.NORMAL, b.state)
    }

    private fun frame(
        control: Int,
        sequence: Int,
        ack: Int,
        sessionId: Int,
        payload: ByteArray?,
    ): ByteArray {
        val length = payload?.size?.plus(Iap2LinkEngine.HEADER_BYTES + 1) ?: Iap2LinkEngine.HEADER_BYTES
        val out = ByteArray(length)
        out[0] = 0xFF.toByte()
        out[1] = 0x5A
        out[2] = (length ushr 8).toByte()
        out[3] = length.toByte()
        out[4] = control.toByte()
        out[5] = sequence.toByte()
        out[6] = ack.toByte()
        out[7] = sessionId.toByte()
        var sum = 0
        for (index in 0 until 8) sum += out[index].toInt() and 0xFF
        out[8] = (-sum and 0xFF).toByte()
        if (payload != null) {
            payload.copyInto(out, 9)
            var pSum = 0
            for (b in payload) pSum += b.toInt() and 0xFF
            out[out.size - 1] = (-pSum and 0xFF).toByte()
        }
        return out
    }
}
