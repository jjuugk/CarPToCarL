package io.github.shaonialife.carptocar.carplay.airplay

import io.github.shaonialife.carptocar.carplay.airplay.AirPlayTransportOption
import io.github.shaonialife.carptocar.carplay.iap2.AccessoryDeclaration
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkDedupe
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkProtocolOption
import io.github.shaonialife.carptocar.carplay.iap2.CarPlayNowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.Iap2ArtworkSupport
import io.github.shaonialife.carptocar.carplay.iap2.Iap2ArtworkTransfer
import io.github.shaonialife.carptocar.carplay.iap2.Iap2Csm
import io.github.shaonialife.carptocar.carplay.iap2.Iap2LinkEngine
import io.github.shaonialife.carptocar.carplay.iap2.Iap2NowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.MfiLengthMemory
import io.github.shaonialife.carptocar.carplay.iap2.NowPlayingFireAndForgetOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * MIB3 WiFi 隧道握手（VirtualIap2Link 服务端 × 裸引擎扮演车机客户端）。
 *
 * 时序即 AADisplay 以 Frida 抓到的真机行为：手机 arm（发一次 detect）→ 车机 SYN →
 * 手机 SYN|ACK →（链路 NORMAL）手机 0x1D00 → 车机 0x1D01 → 手机 0x1D02+0xAA00 →
 * （0xAA06 → 0xAA00）→ 0xAA01 → 手机 0xAA02 挑战 **20B** → 车机 0xAA03 → 手机
 * 0xAA05 + 突发 → 车机订阅（0x5000/0x4157/0x4154/0x4170）→ 对应空态应答。
 */

/**
 * 按链路帧头拆分（FF5A + u16 长度 + 9B 头）：引擎一次 takeOutput 可能拼多帧，
 * marker（6B，非 FF5A）跳过。
 */
private fun splitLinkFrames(chunk: ByteArray): List<ByteArray> {
    val out = ArrayList<ByteArray>()
    var off = 0
    while (off + 9 <= chunk.size) {
        if (chunk[off] != 0xFF.toByte() || chunk[off + 1] != 0x5A.toByte()) {
            off += 1
            continue
        }
        // 长度字段 = 整帧长度（含 9B 头），非载荷长
        val frameLen = ((chunk[off + 2].toInt() and 0xFF) shl 8) or (chunk[off + 3].toInt() and 0xFF)
        // 帧结构：9B 头（含头校验）+ 载荷 + 1B 尾部载荷校验（len=整帧长度）；
        // 裸 ACK/回显帧无载荷（整帧恰 9B）——跳过而非中断，同块其后的数据帧照常解析
        if (frameLen < 9 || off + frameLen > chunk.size) break
        if (frameLen > 9) out.add(chunk.copyOfRange(off + 9, off + frameLen - 1))
        off += frameLen
    }
    return out
}

class VirtualIap2LinkTest {
    /**
     * 生产默认值 2026-11-29 起改为开，但这些快照用例断言的是**旧字节路径**。
     * 统一在每个用例前重置为关；需要 v2 的专项用例自己再显式打开。
     */
    @Before
    fun resetFeatureOptions() {
        ArtworkProtocolOption.setEnabledForTest(false)
        AirPlayTransportOption.setForTest(enhanced = false, keepAlive = false)
        NowPlayingFireAndForgetOption.setEnabledForTest(false)
    }

    private class Harness(
        controlChannelEnabled: Boolean = true,
        deviceUuid: String? = null,
        holdLyricsDuringGaps: Boolean = false,
        deviceName: String? = null,
    ) {
        val controlSent = java.util.Collections.synchronizedList(ArrayList<ByteArray>())
        val allControl = java.util.Collections.synchronizedList(ArrayList<ByteArray>())
        val eventSent = ArrayList<ByteArray>()
        val logs = java.util.Collections.synchronizedList(ArrayList<String>())

        /** v2 分片泵是独立线程，读日志必须先拿快照。 */
        fun snapshotLogs(): List<String> = synchronized(logs) { logs.toList() }
        val car = Iap2LinkEngine()
        /** 可变歌名源：测试「订阅先于歌名」「内容变化」两条路径。 */
        var nowPlaying: CarPlayNowPlaying? = null
        var nowPlayingOverride: CarPlayNowPlaying? = null
        var artwork: Map<Int, ByteArray> = emptyMap()
        var musicArtwork: ArtworkDedupe? = null
        var musicArtworkBytes: ByteArray? = null
        /** 宿主侧收到的 CANCEL 通知（经 D1 锁外队列派发）。 */
        val cancelledArtworkIds = java.util.Collections.synchronizedList(ArrayList<Int>())
        val link =
            VirtualIap2Link(
                log = { logs.add(it) },
                sendEventIap = {
                    eventSent.add(it)
                    true
                },
                sendControlIap = { bytes, isCurrentEpoch ->
                    if (isCurrentEpoch()) {
                        controlSent.add(bytes)
                        allControl.add(bytes)
                    }
                },
                tunnelWriter = { null },
                // 关闭节拍线程：测试内确定性驱动（无重传干扰）
                alive = { false },
                nowMillis = { clock },
                nowPlayingProvider = {
                    val state = musicArtwork
                    val np = nowPlaying
                    if (state == null) np else np?.copy(artworkId = state.offer(musicArtworkBytes))
                },
                artworkProvider = { musicArtwork?.bytesFor(it) ?: artwork[it] },
                nowPlayingOverride = { nowPlayingOverride },
                controlChannelEnabled = { controlChannelEnabled },
                deviceUuidProvider = deviceUuid?.let { fixed -> { fixed } },
                deviceNameProvider = deviceName?.let { fixed -> { fixed } },
                holdLyricsDuringGaps = holdLyricsDuringGaps,
            ).also { link ->
                link.onArtworkCancelled = { id ->
                    cancelledArtworkIds += id
                    if (musicArtwork?.cancel(id) == ArtworkDedupe.Cancellation.RETRY) link.pushNowPlaying()
                }
            }
        var clock = 0L
        var now = 1L

        /** 手动驱动一次节拍：空字节对链路引擎是 no-op，只会跑一遍 drainLocked。 */
        fun tick() = link.onCarBytes(ByteArray(0))

        /** 车机→手机：喂字节并冲刷链路出站。 */
        fun carToLink() {
            val out = car.takeOutput()
            if (out.isNotEmpty()) link.onCarBytes(out)
        }

        /** 手机→车机：把控制通道出站字节喂回车机引擎。 */
        fun linkToCar() {
            while (true) {
                var empty = false
                val batch =
                    synchronized(controlSent) {
                        empty = controlSent.isEmpty()
                        val copy = controlSent.toList()
                        controlSent.clear()
                        copy
                    }
                if (empty) break
                batch.forEach { car.feed(it, now) }
            }
        }

        fun exchange() {
            carToLink()
            linkToCar()
            now += 600
            clock += 600
            // 车机侧驱动计时器：采纳对端表后按超时机制补裸 ACK（真机行为同此——
            // BT 日志里我们的 SYN|ACK 之后车机立即回 ACK）
            car.advanceTime(now)
            linkToCar()
        }

        /** Drive the pacer and deliver the peer's ACKs without advancing either transfer timeout. */
        fun flushWire() {
            tick()
            repeat(64) {
                linkToCar()
                carToLink()
                if (controlSent.isEmpty()) return
            }
            error("Peer exchange did not settle: ${snapshotLogs().takeLast(16)}")
        }

        fun exchangeUntilNormal(rounds: Int = 8) {
            repeat(rounds) {
                exchange()
                if (car.state == Iap2LinkEngine.State.NORMAL) return
            }
        }

        /**
         * 一直跑到出站不再增长为止。
         *
         * 发送窗口按**对端声明的 maxOutgoing** 计（本 harness 的车机用引擎默认 4），
         * 所以一次突发（MFi 之后那 8 条）会分成几批发：先发满窗口，等车机 ACK 再放下一批。
         * 生产环境由 ACK + 节拍线程驱动，测试里没有线程，必须显式多跑几轮——
         * 否则只能看到第一批，断言会误判成「后面几条没发」。
         */
        fun settle(maxRounds: Int = 8) {
            var last = -1
            var rounds = 0
            while (rounds++ < maxRounds && allControl.size != last) {
                last = allControl.size
                exchange()
                // exchange 的末尾可能刚让车机收到第一批；先交付它新生成的 ACK，
                // 再判断出站是否静止，否则会把「下一批还在等 ACK」误判成收敛。
                carToLink()
            }
        }

        /** 车机发一条 CSM，返回手机随后经控制通道发出的 CSM 消息号序列。 */
        fun carSends(
            messageId: Int,
            body: ByteArray = ByteArray(0),
        ): List<Int> {
            val before = controlFrames().size
            assertTrue(car.sendControl(Iap2Csm.encode(messageId, body), now))
            exchange()
            val ids = controlFrames().drop(before).map { it.second }
            return ids
        }

        /** 车机→手机：在文件传输会话上送一条数据报（START / SUCCESS / CANCEL）。 */
        fun carSendsFileTransfer(vararg datagrams: ByteArray) {
            datagrams.forEach { assertTrue(car.sendOnSession(it, Iap2LinkEngine.SESSION_FILE_TRANSFER, now)) }
            exchange()
        }

        /** 手机→车机的文件传输会话载荷（含 SETUP / 数据块）。 */
        fun fileTransferPayloads(): List<ByteArray> {
            val out = ArrayList<ByteArray>()
            for (chunk in allControl) {
                var off = 0
                while (off + 9 <= chunk.size) {
                    if (chunk[off] != 0xFF.toByte() || chunk[off + 1] != 0x5A.toByte()) {
                        off++
                        continue
                    }
                    val len = ((chunk[off + 2].toInt() and 0xFF) shl 8) or (chunk[off + 3].toInt() and 0xFF)
                    if (len < 10 || off + len > chunk.size) break
                    val sid = chunk[off + 7].toInt() and 0xFF
                    if (sid == Iap2LinkEngine.SESSION_FILE_TRANSFER) {
                        out.add(chunk.copyOfRange(off + 9, off + len - 1))
                    }
                    off += len
                }
            }
            return out
        }

        fun artworkSetupIds(): List<Int> =
            fileTransferPayloads()
                .filter { it[1] == Iap2ArtworkTransfer.CMD_SETUP.toByte() }
                .map { it[0].toInt() and 0xFF }

        fun lastNowPlayingArtworkId(): Int? {
            val media =
                controlFrames().asReversed().asSequence()
                    .filter { (_, id) -> id == 0x5001 }
                    .mapNotNull { (raw, _) ->
                        Iap2Csm.parseParams(raw.copyOfRange(6, raw.size)).firstOrNull { it.id == 0 }
                    }.first()
            return Iap2Csm.parseParams(media.value)
                .firstOrNull { it.id == 0x001A }?.value?.single()?.toInt()?.and(0xFF)
        }

        /** 控制通道出站 →（链路帧拆分）→ 完整 CSM 帧字节与其消息号。
         *  每个链路帧载荷恰好一条 CSM：必须逐帧新建 Parser——SYN|ACK 的 LSP 载荷
         *  不是 CSM，共用有状态解析器会污染后续帧的边界。 */
        fun controlFrames(): List<Pair<ByteArray, Int>> {
            val out = ArrayList<Pair<ByteArray, Int>>()
            val snapshot = synchronized(allControl) { allControl.toList() }
            for (chunk in snapshot) {
                splitLinkFrames(chunk).forEach { payload ->
                    Iap2Csm.Parser().offer(payload).forEach { frame ->
                        out.add(payload to frame.messageId)
                    }
                }
            }
            return out
        }

        /** 最近一条指定消息号的完整 CSM 帧字节（Frida 常量逐字节比对用）。 */
        fun lastRawFrameOf(messageId: Int): ByteArray? = controlFrames().lastOrNull { it.second == messageId }?.first

        /** 已发 0xAA02 挑战的长度序列（param 0 长度；多条时按出现顺序）。 */
        fun challengeLengths(): List<Int> =
            controlFrames()
                .filter { it.second == 0xAA02 }
                .map { (raw, _) ->
                    Iap2Csm
                        .parseParams(raw.copyOfRange(6, raw.size))
                        .first()
                        .value.size
                }
    }

    @Test
    fun mib3ArmSendsExactlyOneDetectOnControlChannel() {
        val h = Harness()
        h.link.armMib3()
        h.link.armMib3()
        assertEquals(listOf(Iap2LinkEngine.MARKER.toList()), h.controlSent.map { it.toList() })
        assertTrue(h.eventSent.isEmpty())
    }

    @Test
    fun plaintextSessionPreArmMarkerGetsNoReply() {
        val h = Harness(controlChannelEnabled = false)
        h.link.begin()
        h.link.onCarBytes(Iap2LinkEngine.MARKER)
        assertTrue(h.controlSent.isEmpty())
        assertTrue(h.eventSent.isEmpty())
    }

    /**
     * Honda HFT（2026-10-20 实测）：车机在事件通道上 1Hz 反复发 marker，说明它卡在
     * 探测态、在等**我们**的会话表。连着第 2 个 marker 起必须升级为「marker + 本表
     * 同步包」，且**只能走控制通道**——出站写在事件通道上车机不读（r6 踩过的坑）。
     */
    @Test
    fun repeatedMarkersUpgradeToControlChannelHandshake() {
        val h = Harness()
        h.link.armMib3()
        val detect = h.controlSent.size
        // 首个对端 DETECT 立即回显 marker，随后再次收到 DETECT 而仍无 SYN 时升级发会话同步表
        h.link.onCarBytes(Iap2LinkEngine.MARKER)
        assertEquals(Iap2LinkEngine.MARKER.toList(), h.controlSent.last().toList())
        assertEquals(detect + 1, h.controlSent.size)
        val afterFirst = h.controlSent.size
        h.clock += 1_000
        h.link.onCarBytes(Iap2LinkEngine.MARKER)
        val sent = h.controlSent.drop(afterFirst)
        assertTrue("重复 marker 后必须补发协商字节", sent.isNotEmpty())
        val payload = sent.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
        assertTrue(
            "补发的第一批必须含 marker（FF 55）",
            payload.size >= 6 && payload[0] == 0xFF.toByte() && payload[1] == 0x55.toByte(),
        )
        assertTrue(
            "marker 之后必须紧跟 FF5A 会话表（车机等的就是它）",
            payload.size >= 12 && payload[6] == 0xFF.toByte() && payload[7] == 0x5A.toByte(),
        )
        assertTrue(
            "会话表必须带 SYN 位（0x80）",
            (payload[10].toInt() and 0x80) != 0,
        )
        assertTrue("出站绝不能落到事件通道", h.eventSent.isEmpty())
    }

    @Test
    fun fullMib3HandshakeWithBurstAndSubscriptions() {
        val h = Harness()
        h.link.armMib3()
        h.car.start(0)
        h.exchangeUntilNormal()
        assertEquals(Iap2LinkEngine.State.NORMAL, h.car.state)
        // detect(1) + SYN|ACK + 0x1D00 已走控制通道；车机已收到 0x1D00
        assertTrue(h.controlFrames().map { it.second }.contains(0x1D00))

        // 0x1D01 → 0x1D02 + 0xAA00
        assertEquals(
            listOf(0x1D02, 0xAA00),
            h.carSends(0x1D01, Iap2Csm.string(0, "Audi_MMI_0000") + Iap2Csm.string(1, "AUDI 0000")),
        )

        // 0xAA06（auth serial）→ 再发 0xAA00
        assertEquals(listOf(0xAA00), h.carSends(0xAA06, Iap2Csm.string(0, "serial")))

        // 0xAA01（证书）→ 0xAA02 挑战 20B（MIB3 真机长度；DiPlay 形态为 32B）
        val challengeFrames = h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
        assertEquals(listOf(0xAA02), challengeFrames)
        val challengeBody =
            h
                .lastRawFrameOf(0xAA02)!!
                .copyOfRange(6, h.lastRawFrameOf(0xAA02)!!.size)
                .let { Iap2Csm.parseParams(it).first() }
        assertEquals(20, challengeBody.value.size)

        // 0xAA03（签名应答）→ 0xAA05 + 突发（0x4E0C/0x4E0A/0x4E0B/0x4E09）。
        // **0xA100 / 0xFFFA / 0xFFF0 自 1.2.36 起不发**：它们是抓包常量，别克与宝马
        // 收到后数十毫秒到数秒内重置 WiFi/CarPlay 组件（2026-11-11 日志）。
        // 窗口按对端声明的 4 计：这 5 条会分成 4+1 两批，靠车机 ACK 放行；顺序不变。
        val burstFrom = h.controlFrames().size
        h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
        h.settle()
        assertEquals(
            listOf(0xAA05, 0x4E0C, 0x4E0A, 0x4E0B, 0x4E09),
            h.controlFrames().drop(burstFrom).map { it.second },
        )

        // 订阅应答：0x5000 → 0x5001 空态；0x4157 → 0x4158；0x4154 → 0x4155；0x4170 → 0x4171
        assertEquals(listOf(0x5001), h.carSends(0x5000))
        assertEquals(listOf(0x4158), h.carSends(0x4157))
        assertEquals(listOf(0x4155), h.carSends(0x4154))
        assertEquals(listOf(0x4171), h.carSends(0x4170))
    }

    @Test
    fun postAuthDeviceStateUsesNulTerminatedUtf8AndNegotiatedAccessoryLanguage() {
        AccessoryDeclaration.reset()
        try {
            val h = Harness(deviceName = "BKQ-AN10")
            h.link.armMib3()
            h.car.start(0)
            h.exchangeUntilNormal()

            // 模拟车机在 0x1D01 参数 12 声明当前语言为 en（仅支持 en/de，不支持硬编码 zh）
            h.carSends(
                0x1D01,
                Iap2Csm.string(0, "CarPlay_HU") +
                    Iap2Csm.string(1, "HU_GEN2") +
                    Iap2Csm.string(12, "en"),
            )
            h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(608)))
            val burstFrom = h.controlFrames().size
            h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(68)))
            h.settle()

            val burst = h.controlFrames().drop(burstFrom)
            assertEquals(listOf(0xAA05, 0x4E0C, 0x4E0A, 0x4E0B, 0x4E09), burst.map { it.second })

            for (msgId in listOf(0x4E0C, 0x4E0A, 0x4E09)) {
                val raw = h.lastRawFrameOf(msgId)!!
                val param0 = Iap2Csm.parseParams(raw.copyOfRange(6, raw.size)).first { it.id == 0 }.value
                assertTrue("0x${msgId.toString(16)} UTF-8 参数必须以 NUL 结尾", param0.isNotEmpty() && param0.last() == 0.toByte())
            }
            val nameRaw = h.lastRawFrameOf(0x4E09)!!
            val nameParam0 = Iap2Csm.parseParams(nameRaw.copyOfRange(6, nameRaw.size)).first { it.id == 0 }.value
            assertEquals("BKQ-AN10\u0000", String(nameParam0, Charsets.UTF_8))
            val langRaw = h.lastRawFrameOf(0x4E0A)!!
            val langBytes = Iap2Csm.parseParams(langRaw.copyOfRange(6, langRaw.size)).first { it.id == 0 }.value
            assertEquals(listOf('e'.code.toByte(), 'n'.code.toByte(), 0.toByte()), langBytes.toList())
        } finally {
            AccessoryDeclaration.reset()
        }
    }

    @Test
    fun nowPlayingIdleReplyIsTheFridaConstantVerbatim() {
        val h = Harness()
        h.link.armMib3()
        h.car.start(0)
        h.exchangeUntilNormal()
        h.carSends(0x1D01, Iap2Csm.string(0, "x"))
        h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
        h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
        h.settle() // 突发先走完（窗口只放 4 条），否则订阅应答会排在它后面
        h.carSends(0x5000)
        // 逐字节等于 Frida 抓包常量——字段布局只存在于真机行为里，重新编码极易走样
        assertEquals(
            VirtualIap2Link.MIB3_NOW_PLAYING_UPDATE_IDLE.toList(),
            h.lastRawFrameOf(0x5001)!!.toList(),
        )
        assertEquals(
            VirtualIap2Link.MIB3_COMMUNICATIONS_UPDATE_IDLE.toList(),
            run {
                h.carSends(0x4157)
                h.lastRawFrameOf(0x4158)!!.toList()
            },
        )
    }

    /** 走完 MIB3 识别 + MFi，停在「车机即将订阅」之前。 */
    private fun Harness.readyForSubscriptions() {
        link.armMib3()
        car.start(0)
        exchangeUntilNormal()
        carSends(0x1D01, Iap2Csm.string(0, "Audi") + Iap2Csm.string(1, "MMI"))
        carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
        carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
        settle() // 突发按对端窗口分批发，先走完再让车机订阅
    }

    private fun song(
        title: String,
        elapsedMs: Int = 0,
    ) = CarPlayNowPlaying(
        title = title,
        artist = "歌手",
        album = "专辑",
        durationMs = 180_000,
        status = Iap2NowPlaying.STATUS_PLAYING,
        elapsedMs = elapsedMs,
        appName = "CarLife+",
    )

    /**
     * 真机（vivo Android 17 / 通知监听器晚绑定）复现：车机先订阅 0x5000 拿到空态，
     * 歌名稍后才存在且**再也不会有事件**。旧实现永久停在空态；现在由链路节拍自愈。
     */
    @Test
    fun nowPlayingArrivingAfterSubscriptionIsPushedByPoll() {
        val h = Harness()
        h.readyForSubscriptions()
        assertEquals(listOf(0x5001), h.carSends(0x5000))
        assertEquals(
            VirtualIap2Link.MIB3_NOW_PLAYING_UPDATE_IDLE.toList(),
            h.lastRawFrameOf(0x5001)!!.toList(),
        )

        // 歌名晚到，且不触发任何 MediaSession / CarLife 事件
        h.nowPlaying = song("晚到的歌")
        h.clock += VirtualIap2Link.NOW_PLAYING_POLL_MILLIS
        h.tick()
        val updates = h.controlFrames().filter { it.second == 0x5001 }
        assertEquals("订阅空态 + 周期补推应恰好两条 0x5001", 2, updates.size)
        assertTrue(
            "补推必须是带歌名的真帧而非空态常量：${updates.last().first.size}B",
            String(updates.last().first, Charsets.UTF_8).contains("晚到的歌"),
        )

        // 内容未变：再过一周期也不重发（进度 elapsedMs 变化不算换歌）
        h.nowPlaying = song("晚到的歌", elapsedMs = 9_000)
        h.clock += VirtualIap2Link.NOW_PLAYING_POLL_MILLIS
        h.tick()
        assertEquals("内容未变不该重发", 2, h.controlFrames().count { it.second == 0x5001 })

        // 换歌（逐行歌词写进 title 同理）→ 再推一次
        h.nowPlaying = song("下一首")
        h.clock += VirtualIap2Link.NOW_PLAYING_POLL_MILLIS
        h.tick()
        assertEquals("换歌应再推一次", 3, h.controlFrames().count { it.second == 0x5001 })
    }

    /** 周期补推只在车机订阅过 0x5000 之后生效，避免改变既有会话形态。 */
    @Test
    fun nowPlayingPollRequiresSubscriptionAndKeyIgnoresProgress() {
        val h = Harness()
        h.readyForSubscriptions()
        h.nowPlaying = song("未订阅的歌")
        h.clock += VirtualIap2Link.NOW_PLAYING_POLL_MILLIS * 2
        h.tick()
        assertEquals(
            "车机没订阅 0x5000 时不该主动发 0x5001",
            0,
            h.controlFrames().count { it.second == 0x5001 },
        )

        val np = song("同一首歌")
        assertEquals(
            "播放进度变化不该触发重推",
            h.link.nowPlayingKey(np),
            h.link.nowPlayingKey(np.copy(elapsedMs = 9_000)),
        )
        assertNotEquals(
            "换歌必须改变内容键",
            h.link.nowPlayingKey(np),
            h.link.nowPlayingKey(np.copy(title = "另一首")),
        )
    }

    @Test
    fun navigationOverrideRequiresSubscriptionAndRestoresTheSameSong() {
        val h = Harness()
        h.readyForSubscriptions()
        h.nowPlaying = song("音乐标题")
        h.nowPlayingOverride = song("转向指引")

        h.link.pushNowPlaying()
        h.tick()
        h.settle()
        assertTrue(String(h.lastRawFrameOf(0x5001)!!, Charsets.UTF_8).contains("音乐标题"))

        h.carSends(0x5000)
        h.settle()
        assertTrue(String(h.lastRawFrameOf(0x5001)!!, Charsets.UTF_8).contains("转向指引"))
        h.nowPlayingOverride = null
        h.clock += VirtualIap2Link.NOW_PLAYING_POLL_MILLIS
        h.tick()
        h.settle()
        assertTrue(String(h.lastRawFrameOf(0x5001)!!, Charsets.UTF_8).contains("音乐标题"))

        h.carSends(0x5002)
        h.nowPlayingOverride = song("迟到指引")
        h.link.pushNowPlaying()
        h.tick()
        h.settle()
        assertTrue(String(h.lastRawFrameOf(0x5001)!!, Charsets.UTF_8).contains("音乐标题"))
    }

    /**
     * 导航覆盖层即使挂着歌词（现实里不会这样构造，但门控得自己兜住），也不得被
     * 两阶段歌词改写 title——它的 title 是转向文案，被歌词顶掉就等于卡片丢了指引。
     */
    @Test
    fun navigationOverlayIsNeverStagedIntoLyrics() {
        val h = Harness()
        h.readyForSubscriptions()
        h.nowPlayingOverride =
            song("300米右转").copy(
                navigationOverlay = true,
                lyricTrack = CarPlayNowPlaying.LyricTrack("晴天", "歌手", "故事的小黄花"),
            )
        h.carSends(0x5000)
        h.settle()
        assertTrue(String(h.lastRawFrameOf(0x5001)!!, Charsets.UTF_8).contains("300米右转"))

        // 越过歌名停留窗口：普通歌曲此时早该切歌词，导航覆盖层必须原地不动。
        h.clock += VirtualIap2Link.LYRIC_TITLE_HOLD_MILLIS + 1_000
        h.link.pushNowPlaying()
        h.tick()
        h.settle()
        val text = String(h.lastRawFrameOf(0x5001)!!, Charsets.UTF_8)
        assertTrue("转向文案必须原样保留：$text", text.contains("300米右转"))
        assertFalse("歌词行不得顶掉转向文案：$text", text.contains("故事的小黄花"))
    }

    @Test
    fun navigationArtworkTimeoutDoesNotDisableMusicArtwork() {
        Iap2ArtworkSupport.reset()
        try {
            val h = Harness()
            h.readyForSubscriptions()
            val guide = song("转向指引").copy(artworkId = 21, navigationArtwork = true)
            h.nowPlayingOverride = guide
            h.artwork = mapOf(21 to byteArrayOf(1), 22 to byteArrayOf(2))

            h.carSends(0x5000)
            h.settle()
            assertEquals(Iap2NowPlaying.encode(guide).toList(), h.lastRawFrameOf(0x5001)?.toList())

            h.clock += VirtualIap2Link.ARTWORK_START_TIMEOUT_MILLIS
            h.tick()
            h.link.pushNowPlaying()
            h.tick()
            h.settle()
            assertFalse(Iap2ArtworkSupport.unsupported)
            assertEquals(Iap2NowPlaying.encode(guide.copy(artworkId = null)).toList(), h.lastRawFrameOf(0x5001)?.toList())

            val music = song("音乐标题").copy(artworkId = 22)
            h.nowPlaying = music
            h.nowPlayingOverride = null
            h.link.pushNowPlaying()
            h.tick()
            h.settle()
            assertEquals(Iap2NowPlaying.encode(music).toList(), h.lastRawFrameOf(0x5001)?.toList())
        } finally {
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun tunnelMfiUsesRememberedLengthPerCar() {
        // 与其它测试不同身份，避免进程内记忆串扰
        val identity = "MemCar MemModel MemMfr tunnel"
        MfiLengthMemory.recordSuccess(null, identity, 32)
        val h = Harness()
        h.link.armMib3()
        h.car.start(0)
        h.exchangeUntilNormal()
        h.carSends(0x1D01, Iap2Csm.string(0, "MemCar") + Iap2Csm.string(1, "MemModel") + Iap2Csm.string(2, "MemMfr"))
        h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
        // 记忆命中：32B 直接排第一，不再从 20B 试起
        assertEquals(listOf(32), h.challengeLengths())
    }

    @Test
    fun silentChallengeRetriesNextLengthWithinSession() {
        val h = Harness()
        h.link.armMib3()
        h.car.start(0)
        h.exchangeUntilNormal()
        h.carSends(0x1D01, Iap2Csm.string(0, "SilCar") + Iap2Csm.string(1, "SilMfr"))
        h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
        assertEquals(listOf(20), h.challengeLengths())
        // 推进时钟越过 6s 静默窗口并驱动节拍，不注入额外 marker 以免重置已认证链路周期
        h.clock += 7_000
        h.tick()
        assertEquals(listOf(20, 32), h.challengeLengths())
        // 32B 得到应答 → 0xAA05 + 突发照常
        val after = h.controlFrames().size
        h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
        h.settle() // 突发分两批（窗口 4）
        val emitted = h.controlFrames().drop(after).map { it.second }
        assertTrue("frames=$emitted", emitted.containsAll(listOf(0xAA05, 0x4E0C, 0x4E09)))
        // 抓包常量那三条必须**一条都不再发**：它们是车机 CarPlay 组件崩溃的嫌疑源。
        assertFalse("不应再发 0xFFFA：frames=$emitted", emitted.contains(0xFFFA))
        assertFalse("不应再发 0xFFF0：frames=$emitted", emitted.contains(0xFFF0))
        assertFalse("不应再发 0xA100（对端声明可收也不发）：frames=$emitted", emitted.contains(0xA100))
    }

    @Test
    fun allChallengeLengthsSilentStillSendsAuthenticationSucceededLikeBluetoothPath() {
        val h = Harness()
        h.link.armMib3()
        h.car.start(0)
        h.exchangeUntilNormal()
        h.carSends(0x1D01, Iap2Csm.string(0, "MuteCar") + Iap2Csm.string(1, "MuteMfr"))
        h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
        assertTrue("认证前不得应答通话订阅", h.carSends(0x4154).isEmpty())
        val before = h.controlFrames().size
        // 三档都不应答：每次越过该档的静默窗口再驱动节拍
        repeat(3) {
            h.clock += 7_000
            h.tick()
        }
        h.settle()
        assertEquals(listOf(20, 32, 16), h.challengeLengths())
        val emitted = h.controlFrames().drop(before).map { it.second }
        assertTrue("挑战全部无应答也要跳过校验发 0xAA05 和问候：frames=$emitted", emitted.containsAll(listOf(0xAA05, 0x4E0C, 0x4E09)))
        assertEquals("跳过校验也必须在 AA05 和问候后补办早到的订阅", 0x4155, emitted.last())
        assertTrue(h.link.controlSessionReady)
    }

    @Test
    fun ecdsaCertificateSelects32ByteChallengeFirstOnColdStart() {
        val h = Harness()
        h.link.armMib3()
        h.car.start(0)
        h.exchangeUntilNormal()
        h.carSends(0x1D01, Iap2Csm.string(0, "EcdsaCar") + Iap2Csm.string(1, "EcdsaMfr"))
        val certWithEcdsaOid =
            ByteArray(64) +
                byteArrayOf(0x06, 0x07, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x02, 0x01) +
                ByteArray(64)
        h.carSends(0xAA01, Iap2Csm.param(0, certWithEcdsaOid))
        assertEquals("ECDSA P-256 证书冷启动应直接首选 32B 挑战", listOf(32), h.challengeLengths())
    }

    @Test
    fun linkInterruptDuringChallengeHardRejectsStaleSucceededLength() {
        io.github.shaonialife.carptocar.carplay.iap2.MfiLengthMemory
            .recordSuccess(null, "InterruptCar InterruptMfr tunnel", 20)
        val first = Harness()
        first.link.armMib3()
        first.car.start(0)
        first.exchangeUntilNormal()
        first.carSends(0x1D01, Iap2Csm.string(0, "InterruptCar") + Iap2Csm.string(1, "InterruptMfr"))
        first.carSends(0xAA01, Iap2Csm.param(0, ByteArray(512)))
        assertEquals(listOf(20), first.challengeLengths())
        // 20B 挑战等待期间车机拆链关闭：必须按硬拒绝推翻旧的 succeeded=20 记忆
        first.link.close()

        val second = Harness()
        second.link.armMib3()
        second.car.start(0)
        second.exchangeUntilNormal()
        second.carSends(
            0x1D01,
            Iap2Csm.string(0, "InterruptCar") + Iap2Csm.string(1, "InterruptMfr"),
        )
        // RSA 证书的冷启动基线本是 20B 优先：硬拒绝后 20B 必须让位
        second.carSends(0xAA01, Iap2Csm.param(0, ByteArray(512)))
        assertEquals("硬拒绝 20B 后下一轮必须首选 32B", listOf(32), second.challengeLengths())
    }

    /**
     * 0x6802 取参数：本田 HFT 实测帧 `00 06 00 00 00 03 | 00 05 00 01 04`。
     *
     * param 0 恒为 `00 03`（报告类型），param 1 才是 HID 报文（0x04 = 下一首）。
     * 旧实现取「第一个短参数」→ 永远拿到 00 03 → 位图全 0 → 按键点不出动作。
     */
    @Test
    fun hidReportComesFromParamOneNotParamZero() {
        // 单行书写：ktlint 对该规则要求「多行则一参数一行」，单行更贴近原始帧的可读形式
        val body = byteArrayOf(0x00, 0x06, 0x00, 0x00, 0x00, 0x03, 0x00, 0x05, 0x00, 0x01, 0x04)
        val report = VirtualIap2Link.hidReportFromParams(Iap2Csm.parseParams(body))
        assertEquals(listOf<Byte>(0x04), report?.toList())
    }

    @Test
    fun hidReportFallsBackToLastShortParamWhenOnlyOneGiven() {
        val body = byteArrayOf(0x00, 0x05, 0x00, 0x00, 0x08)
        val report = VirtualIap2Link.hidReportFromParams(Iap2Csm.parseParams(body))
        assertEquals(listOf<Byte>(0x08), report?.toList())
    }

    @Test
    fun startPowerUpdatesRepliesSingleCombinedPowerUpdateFrameAndStopsOnAe02() {
        AccessoryDeclaration.reset()
        try {
            val h = Harness()
            h.link.armMib3()
            h.car.start(0)
            h.exchangeUntilNormal()
            h.carSends(0x1D01, Iap2Csm.string(0, "TestCar") + Iap2Csm.string(1, "Mfr"))
            h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
            h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
            h.settle()

            val before = h.controlFrames().size
            h.carSends(0xAE00, Iap2Csm.param(4, ByteArray(0)) + Iap2Csm.param(5, ByteArray(0)) + Iap2Csm.param(6, ByteArray(0)))
            h.settle()
            val replies = h.controlFrames().drop(before)
            assertEquals(listOf(0xAE01), replies.map { it.second })
            val params = Iap2Csm.parseParams(replies.single().first.copyOfRange(6, replies.single().first.size))
            assertEquals(listOf(4, 5, 6), params.map { it.id })

            val beforeStop = h.controlFrames().size
            h.carSends(0xAE02)
            h.settle()
            assertTrue(h.controlFrames().drop(beforeStop).isEmpty())
        } finally {
            AccessoryDeclaration.reset()
        }
    }

    @Test
    fun earlyPowerUpdatesDeferredUntilAuthFinishedAndCancelledByAe02AndLinkRestart() {
        AccessoryDeclaration.reset()
        try {
            // 1) 认证前 0xAE00 延后到 0xAA03 完成后发 1 次 0xAE01
            val deferred = Harness()
            deferred.link.armMib3()
            deferred.car.start(0)
            deferred.exchangeUntilNormal()
            deferred.carSends(0x1D01, Iap2Csm.string(0, "TestCar") + Iap2Csm.string(1, "Mfr"))
            deferred.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
            val beforeEarly = deferred.controlFrames().size
            deferred.carSends(0xAE00)
            deferred.settle()
            assertTrue("认证完成前不应先发 0xAE01", deferred.controlFrames().drop(beforeEarly).none { it.second == 0xAE01 })
            val beforeAuth = deferred.controlFrames().size
            deferred.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
            deferred.settle()
            assertEquals(1, deferred.controlFrames().drop(beforeAuth).count { it.second == 0xAE01 })

            // 2) 认证前 0xAE00 紧跟 0xAE02 取消：0xAA03 后绝不再补发 0xAE01
            val cancelled = Harness()
            cancelled.link.armMib3()
            cancelled.car.start(0)
            cancelled.exchangeUntilNormal()
            cancelled.carSends(0x1D01, Iap2Csm.string(0, "TestCar") + Iap2Csm.string(1, "Mfr"))
            cancelled.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
            cancelled.carSends(0xAE00)
            cancelled.carSends(0xAE02)
            cancelled.settle()
            val beforeCancelledAuth = cancelled.controlFrames().size
            cancelled.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
            cancelled.settle()
            assertEquals(0, cancelled.controlFrames().drop(beforeCancelledAuth).count { it.second == 0xAE01 })

            // 3) 认证前 0xAE00 后对端重发 DETECT 重启链路：旧挂起标志必须清零，新链路认证完不发旧 0xAE01
            val restarted = Harness()
            restarted.link.armMib3()
            restarted.car.start(0)
            restarted.exchangeUntilNormal()
            restarted.carSends(0x1D01, Iap2Csm.string(0, "TestCar") + Iap2Csm.string(1, "Mfr"))
            restarted.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
            restarted.carSends(0xAE00)
            restarted.settle()
            val freshCar = Iap2LinkEngine()
            restarted.link.onCarBytes(Iap2LinkEngine.MARKER)
            restarted.controlSent.clear()
            freshCar.start(0)
            repeat(8) {
                val out = freshCar.takeOutput()
                if (out.isNotEmpty()) restarted.link.onCarBytes(out)
                while (restarted.controlSent.isNotEmpty()) {
                    val batch = restarted.controlSent.toList()
                    restarted.controlSent.clear()
                    batch.forEach { freshCar.feed(it, restarted.now) }
                }
                restarted.now += 600
                restarted.clock += 600
                freshCar.advanceTime(restarted.now)
                if (freshCar.state == Iap2LinkEngine.State.NORMAL) return@repeat
            }
            assertEquals(Iap2LinkEngine.State.NORMAL, freshCar.state)
            fun freshSend(id: Int, body: ByteArray = ByteArray(0)) {
                assertTrue(freshCar.sendControl(Iap2Csm.encode(id, body), restarted.now))
                repeat(6) {
                    val out = freshCar.takeOutput()
                    if (out.isNotEmpty()) restarted.link.onCarBytes(out)
                    while (restarted.controlSent.isNotEmpty()) {
                        val batch = restarted.controlSent.toList()
                        restarted.controlSent.clear()
                        batch.forEach { freshCar.feed(it, restarted.now) }
                    }
                    restarted.now += 600
                    restarted.clock += 600
                    freshCar.advanceTime(restarted.now)
                }
            }
            freshSend(0x1D01, Iap2Csm.string(0, "TestCar") + Iap2Csm.string(1, "Mfr"))
            freshSend(0xAA01, Iap2Csm.param(0, ByteArray(642)))
            val beforeNewAuth = restarted.controlFrames().size
            freshSend(0xAA03, Iap2Csm.param(0, ByteArray(96)))
            assertEquals(0, restarted.controlFrames().drop(beforeNewAuth).count { it.second == 0xAE01 })
        } finally {
            AccessoryDeclaration.reset()
        }
    }

    @Test
    fun mib3BurstOmitsVehicleStatusUpdateEvenWhenDeclaredInIdentification() {
        AccessoryDeclaration.reset()
        try {
            val h = Harness()
            h.link.armMib3()
            h.car.start(0)
            h.exchangeUntilNormal()
            val receiveList = byteArrayOf(0xA1.toByte(), 0x00, 0x4E, 0x0C, 0x4E, 0x0A, 0x4E, 0x0B, 0x4E, 0x09)
            h.carSends(
                0x1D01,
                Iap2Csm.string(0, "TestCar") + Iap2Csm.string(1, "Mfr") + Iap2Csm.param(7, receiveList),
            )
            h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
            val burstFrom = h.controlFrames().size
            h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
            h.settle()
            val burst = h.controlFrames().drop(burstFrom)
            // 五帧突发（0xAA05 + 4×0x4E0x）刚好落入 peerWindow=5，不再夹带 0xA100
            assertEquals(listOf(0xAA05, 0x4E0C, 0x4E0A, 0x4E0B, 0x4E09), burst.map { it.second })
        } finally {
            AccessoryDeclaration.reset()
        }
    }

    @Test
    fun startRouteGuidanceWithoutActiveRouteDoesNotSendEmpty5201AndPushesWhenRouteStarts() {
        AccessoryDeclaration.reset()
        io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance.reset()
        try {
            val h = Harness()
            h.link.armMib3()
            h.car.start(0)
            h.exchangeUntilNormal()
            val receiveList = byteArrayOf(0x52, 0x01, 0x52, 0x02, 0x4E, 0x0C, 0x4E, 0x0A, 0x4E, 0x0B, 0x4E, 0x09)
            h.carSends(
                0x1D01,
                Iap2Csm.string(0, "TestCar") + Iap2Csm.string(1, "Mfr") + Iap2Csm.param(7, receiveList),
            )
            h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
            h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
            h.settle()

            // 尚无活跃导航时收到 0x5200：只登记订阅，绝不发 0 字节空 0x5201
            val beforeSub = h.controlFrames().size
            h.carSends(0x5200, Iap2Csm.u16(0, 1))
            h.settle()
            assertTrue(
                "无活跃导航时不应发送空 0x5201：frames=${h.controlFrames().drop(beforeSub).map { it.second }}",
                h.controlFrames().drop(beforeSub).none { it.second == 0x5201 },
            )
            assertTrue(
                io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance.isSubscribed(
                    io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance.Link.TUNNEL,
                ),
            )

            // 导航开始后主动推送 0x5202 + 0x5201，且携带车机订阅的 componentId=1
            val beforeNav = h.controlFrames().size
            io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance.publish(
                io.github.shaonialife.carptocar.carlife.CarLifeNaviNextTurn(
                    action = io.github.shaonialife.carptocar.carlife.CarLifeNaviGuide.ACTION_START,
                    nextTurn = io.github.shaonialife.carptocar.carlife.CarLifeNaviGuide.LEFT_TURN,
                    rawNextTurn = 7,
                    roadName = "测试路",
                    remainDistance = 120,
                ),
            )
            h.link.pushRouteGuidance()
            h.tick()
            h.settle()
            val navFrames = h.controlFrames().drop(beforeNav)
            assertEquals(listOf(0x5202, 0x5202, 0x5201), navFrames.map { it.second })
            navFrames.forEach { (raw, _) ->
                val comp = Iap2Csm.parseParams(raw.copyOfRange(6, raw.size)).first { it.id == 0 }
                assertEquals(listOf<Byte>(0x00, 0x01), comp.value.toList())
            }
        } finally {
            io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance.reset()
            AccessoryDeclaration.reset()
        }
    }

    @Test
    fun controlChannelTrimsCommunicationsAndListRepliesToRequestedFields() {
        val h = Harness()
        h.link.armMib3()
        h.car.start(0)
        h.exchangeUntilNormal()
        h.carSends(0x1D01, Iap2Csm.string(0, "TestCar"))
        h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
        h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
        h.settle()

        val commsReq = listOf(0, 1, 7, 9, 17).fold(ByteArray(0)) { acc, id -> acc + Iap2Csm.param(id, ByteArray(0)) }
        assertEquals(listOf(0x4158), h.carSends(0x4157, commsReq))
        val commsRaw = h.lastRawFrameOf(0x4158)!!
        val commsParams = Iap2Csm.parseParams(commsRaw.copyOfRange(6, commsRaw.size))
        assertEquals(listOf(0, 1, 7, 9, 17), commsParams.map { it.id })
        assertEquals(31, commsRaw.size)

        val listReq =
            Iap2Csm.param(0x0001, ByteArray(0)) +
                Iap2Csm.u16(0x0003, 0) +
                Iap2Csm.u8(0x0004, 0)
        assertEquals(listOf(0x4171), h.carSends(0x4170, listReq))
        val listRaw = h.lastRawFrameOf(0x4171)!!
        val listParams = Iap2Csm.parseParams(listRaw.copyOfRange(6, listRaw.size))
        assertEquals(listOf(0x0000), listParams.map { it.id })
        assertEquals(11, listRaw.size)
    }

    @Test
    fun unsolicitedOrEmptyMfiResponseDoesNotCompleteControlSession() {
        val h = Harness()
        h.link.armMib3()
        h.car.start(0)
        h.exchangeUntilNormal()
        h.carSends(0x1D01, Iap2Csm.string(0, "SpoofCar"))

        // 尚未发出 0xAA02 挑战前就收到 0xAA03：绝不能置为就绪
        h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
        assertFalse(h.link.controlSessionReady)

        // 收到 0xAA01 后手机发了 0xAA02，但车机回空载荷 0xAA03：仍不能置为就绪
        h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(642)))
        h.carSends(0xAA03, ByteArray(0))
        h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(0)))
        assertFalse(h.link.controlSessionReady)

        // 真正带非空参数 0 的签名到达后才完成认证
        h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(96)))
        assertTrue(h.link.controlSessionReady)
    }

    @Test
    fun unsolicitedPushesWaitForMfiAndDeclaredSubscriptions() {
        AccessoryDeclaration.reset()
        io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance.reset()
        try {
            val h = Harness()
            h.nowPlaying = song("抢跑歌名").copy(artworkId = 1)
            h.artwork = mapOf(1 to byteArrayOf(1, 2, 3, 4))
            h.link.armMib3()
            h.car.start(0)
            h.exchangeUntilNormal()

            // 0x1D01 声明车机会发 0x5000 和 0x4154，此时尚未完成 MFi（0xAA03）
            val sendList = byteArrayOf(0x50, 0x00, 0x41, 0x54)
            val recvList = byteArrayOf(0x50, 0x01, 0x41, 0x55, 0x52, 0x01, 0x52, 0x02)
            h.carSends(
                0x1D01,
                Iap2Csm.string(0, "BMW 14431") +
                    Iap2Csm.param(6, sendList) +
                    Iap2Csm.param(7, recvList),
            )
            h.carSends(0xAA01, Iap2Csm.param(0, ByteArray(612)))

            // MFi 进行中：任何主动补推都不得发出 0x5001 / 0x4155 / 0x5201 / 封面 SETUP
            val beforeMidMfi = h.allControl.size
            assertFalse("MFi 完成前不得主动推 0x5001", h.link.pushNowPlaying())
            h.link.pushCallState()
            h.link.pushRouteGuidance()
            h.link.pushRouteGuidanceHeartbeat()
            h.tick()
            assertEquals("MFi 完成前主动补推不得向控制通道排入任何帧", beforeMidMfi, h.allControl.size)

            // MFi 完成，但车机声明会发 0x5000/0x4154 且尚未订阅：仍不得抢推 0x5001/0x4155
            h.carSends(0xAA03, Iap2Csm.param(0, ByteArray(64)))
            h.settle()
            val beforePreSub = h.controlFrames().size
            assertFalse("车机声明会发 0x5000 且未订阅前不得抢推 0x5001", h.link.pushNowPlaying())
            h.link.pushCallState()
            h.tick()
            assertTrue(
                "未收到 0x5000/0x4154 前不得抢推",
                h.controlFrames().drop(beforePreSub).isEmpty(),
            )

            // 车机发 0x5000 订阅后才推送 0x5001，后续 pushNowPlaying 正常放行
            assertEquals(listOf(0x5001), h.carSends(0x5000))
            h.nowPlaying = song("订阅后新歌")
            assertTrue(h.link.pushNowPlaying())
            h.tick()
            h.settle()
            assertTrue(String(h.lastRawFrameOf(0x5001)!!, Charsets.UTF_8).contains("订阅后新歌"))
        } finally {
            io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance.reset()
            AccessoryDeclaration.reset()
        }
    }

    @Test
    fun supersedingPendingArtworkCancelsPreviousSetupBeforeSendingNext() {
        Iap2ArtworkSupport.reset()
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork = mapOf(1 to byteArrayOf(1, 2, 3), 2 to byteArrayOf(4, 5, 6))
            h.nowPlaying = song("第一首").copy(artworkId = 1)
            h.carSends(0x5000)
            h.settle()

            val beforeSecond = h.allControl.size
            h.nowPlaying = song("第二首").copy(artworkId = 2)
            assertTrue(h.link.pushNowPlaying())
            h.tick()
            h.settle()

            val ftPayloads =
                h.allControl.drop(beforeSecond).flatMap { chunk ->
                    val out = ArrayList<ByteArray>()
                    var off = 0
                    while (off + 9 <= chunk.size) {
                        if (chunk[off] != 0xFF.toByte() || chunk[off + 1] != 0x5A.toByte()) {
                            off++
                            continue
                        }
                        val len = ((chunk[off + 2].toInt() and 0xFF) shl 8) or (chunk[off + 3].toInt() and 0xFF)
                        if (len < 9 || off + len > chunk.size) break
                        val sid = chunk[off + 7].toInt() and 0xFF
                        if (sid == Iap2LinkEngine.SESSION_FILE_TRANSFER && len > 9) {
                            out.add(chunk.copyOfRange(off + 9, off + len - 1))
                        }
                        off += len
                    }
                    out
                }
            assertTrue(
                "新封面取代未完成旧封面时必须先发 CANCEL(id=1) 再发 SETUP(id=2)：actual=${ftPayloads.map { it.take(2) }}",
                ftPayloads.size >= 2 &&
                    ftPayloads[0].size == 2 &&
                    ftPayloads[0][0] == 1.toByte() &&
                    ftPayloads[0][1] == io.github.shaonialife.carptocar.carplay.iap2.Iap2ArtworkTransfer.CMD_CANCEL.toByte() &&
                    ftPayloads[1][0] == 2.toByte() &&
                    ftPayloads[1][1] == io.github.shaonialife.carptocar.carplay.iap2.Iap2ArtworkTransfer.CMD_SETUP.toByte(),
            )
        } finally {
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun carCancelStopsPendingArtworkChunksAndRemovesArtworkId() {
        Iap2ArtworkSupport.reset()
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork = mapOf(6 to ByteArray(4_500) { (it % 251).toByte() })
            h.nowPlaying = song("HYDRA").copy(artworkId = 6)
            h.carSends(0x5000)
            h.settle()

            h.carSendsFileTransfer(byteArrayOf(6, Iap2ArtworkTransfer.CMD_START.toByte()))
            h.settle()
            val beforeCancel = h.fileTransferPayloads().count { payload ->
                payload.size >= 2 &&
                    payload[0] == 6.toByte() &&
                    payload[1] != Iap2ArtworkTransfer.CMD_SETUP.toByte()
            }
            assertTrue("车机 START 后应已排队封面数据块", beforeCancel > 0)

            val payloadCount = h.fileTransferPayloads().size
            h.carSendsFileTransfer(byteArrayOf(6, Iap2ArtworkTransfer.CMD_CANCEL.toByte()))
            h.settle()
            assertTrue(
                "车机 CANCEL 必须进到文件传输回调：actual=${h.logs.filter { "CANCEL" in it }}",
                h.logs.any { "封面传输 id=6 被车机 CANCEL" in it },
            )
            assertEquals(
                "车机 CANCEL 后不得再发这张封面的剩余分块或重发 SETUP",
                payloadCount,
                h.fileTransferPayloads().size,
            )
            assertEquals(
                "CANCEL 必须回调宿主清封面状态（否则同一张图会沿用旧 id 永久等图）",
                listOf(6),
                h.cancelledArtworkIds,
            )
            // 迟到的重复 CANCEL 不应重复通知宿主，避免新一轮重传循环。
            h.carSendsFileTransfer(byteArrayOf(6, Iap2ArtworkTransfer.CMD_CANCEL.toByte()))
            h.settle()
            assertEquals(
                "同一 id 的重复 CANCEL 只能通知宿主一次",
                listOf(6),
                h.cancelledArtworkIds,
            )

            // 同一张图也不再在 0x5001 里宣告编号：去掉 5B 的 media_item_artwork_file_transfer_identifier。
            h.nowPlaying = song("HYDRA", elapsedMs = 1_234).copy(artworkId = 6)
            assertTrue(h.link.pushNowPlaying())
            repeat(4) { h.exchange() }
            assertTrue(
                "CANCEL 后的 0x5001 必须已去掉封面编号字段：actual=${h.logs.filter { "隧道 tx 0x5001" in it }}",
                h.logs.any { it.startsWith("IAPLINK: 隧道 tx 0x5001") && " 90B raw ok=true" in it },
            )
        } finally {
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun cancelAfterSuccessIsCompletionNotRejection() {
        Iap2ArtworkSupport.reset()
        try {
            val h = Harness()
            h.readyForSubscriptions()
            val np = song("SUCCESS 后收尾").copy(artworkId = 6)
            h.artwork = mapOf(6 to byteArrayOf(1, 2, 3))
            h.nowPlaying = np
            h.carSends(0x5000)
            h.settle()

            h.carSendsFileTransfer(byteArrayOf(6, Iap2ArtworkTransfer.CMD_START.toByte()))
            h.carSendsFileTransfer(byteArrayOf(6, Iap2ArtworkTransfer.CMD_SUCCESS.toByte()))
            h.settle()
            assertTrue("前置条件：车机确实报了 SUCCESS", h.snapshotLogs().any { "封面传输 SUCCESS id=6" in it })
            val setupsBeforeCancel = h.fileTransferPayloads().count { p ->
                p.size >= 2 && p[1] == Iap2ArtworkTransfer.CMD_SETUP.toByte()
            }

            // MGU-81 实测：每张图 SUCCESS 后还会补一条 CANCEL 作收尾。
            // 不能拉黑 id、不能回调宿主换新编号，否则 203 次后编号空间耗尽、箭头卡死。
            h.carSendsFileTransfer(byteArrayOf(6, Iap2ArtworkTransfer.CMD_CANCEL.toByte()))
            h.settle()
            assertTrue(
                "SUCCESS 后的 CANCEL 必须识别为收尾：actual=${h.snapshotLogs().filter { "CANCEL" in it }}",
                h.snapshotLogs().any { "封面 id=6 在 SUCCESS 后收到 CANCEL" in it },
            )
            assertEquals(
                "收尾 CANCEL 不得回调宿主清封面状态",
                emptyList<Int>(),
                h.cancelledArtworkIds,
            )
            assertEquals(
                "收尾 CANCEL 不得触发新一轮 SETUP",
                setupsBeforeCancel,
                h.fileTransferPayloads().count { p ->
                    p.size >= 2 && p[1] == Iap2ArtworkTransfer.CMD_SETUP.toByte()
                },
            )

            assertTrue(h.link.pushNowPlaying())
            repeat(4) { h.exchange() }
            val raw = h.lastRawFrameOf(0x5001)!!
            val top = Iap2Csm.parseParams(raw.copyOfRange(6, raw.size)).associateBy { it.id }
            val media = Iap2Csm.parseParams(top.getValue(0).value).associateBy { it.id }
            assertEquals(
                "0x5001 仍须声明原编号，车机才会沿用已收下的图",
                6,
                media.getValue(Iap2NowPlaying.MEDIA_ARTWORK_ID).value[0].toInt() and 0xFF,
            )
        } finally {
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun musicArtworkRetriesStayBoundedAcrossIdsAndPeriodicLyrics() {
        Iap2ArtworkSupport.reset()
        val h = Harness()
        try {
            var id = 10
            val original = byteArrayOf(1, 2, 3)
            h.musicArtwork = ArtworkDedupe { ++id }
            h.musicArtworkBytes = original
            h.nowPlaying = song("街道上人来人往 我手心里的空荡")
            h.readyForSubscriptions()
            h.carSends(0x5000)
            h.flushWire()
            assertEquals(11, h.lastNowPlayingArtworkId())

            // 网易云逐行改 title，播放器还可以为同一张图交回新图对象。
            for (attempt in 11..13) {
                h.carSendsFileTransfer(byteArrayOf(attempt.toByte(), Iap2ArtworkTransfer.CMD_START.toByte()))
                h.musicArtworkBytes = original.copyOf()
                h.nowPlaying = song("以后会有 谁会前来造访 $attempt")
                h.carSendsFileTransfer(byteArrayOf(attempt.toByte(), Iap2ArtworkTransfer.CMD_CANCEL.toByte()))
                h.flushWire()
                if (attempt < 13) {
                    assertEquals(h.snapshotLogs().takeLast(16).joinToString("\n"), attempt + 1, h.lastNowPlayingArtworkId())
                }
            }
            assertEquals(listOf(11, 12, 13), h.cancelledArtworkIds)

            repeat(6) { poll ->
                h.musicArtworkBytes = if (poll == 0) null else original.copyOf()
                h.nowPlaying = song("歌词 $poll")
                h.clock += VirtualIap2Link.NOW_PLAYING_POLL_MILLIS
                h.flushWire()
                assertNull("周期补推不能给预算用完的图片重新分配编号", h.lastNowPlayingArtworkId())
                assertEquals("歌词 $poll", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))
            }
            assertEquals(listOf(11, 12, 13), h.artworkSetupIds())

            h.musicArtworkBytes = byteArrayOf(4, 5, 6)
            h.nowPlaying = song("真换歌")
            h.clock += VirtualIap2Link.NOW_PLAYING_POLL_MILLIS
            h.flushWire()
            assertEquals(14, h.lastNowPlayingArtworkId())
            h.carSendsFileTransfer(byteArrayOf(14, Iap2ArtworkTransfer.CMD_CANCEL.toByte()))
            h.flushWire()
            assertEquals("新图片有自己的重试额度", 15, h.lastNowPlayingArtworkId())
            assertEquals(listOf(11, 12, 13, 14, 15), h.artworkSetupIds())
        } finally {
            h.link.close()
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun appleOidCertifiedChallengeLengthSurvivesLinkInterruptAndHealsStaleHardReject() {
        val identity = "OidCar OidModel tunnel"
        MfiLengthMemory.forget(null, identity)
        // 预置旧版遗留的误判硬拒绝记忆（模拟手机 SharedPreferences 已被前版污染）
        MfiLengthMemory.recordHardRejected(null, identity, 32)
        try {
            // 含 Apple 扩展 OID 1.2.840.113635.100.6.36（明确认证 32B）
            val oid32Cert =
                byteArrayOf(
                    0x30, 0x0B,
                    0x06, 0x09,
                    0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x63, 0x64, 0x06, 0x24,
                )
            val first = Harness()
            first.link.armMib3()
            first.car.start(0)
            first.exchangeUntilNormal()
            first.carSends(0x1D01, Iap2Csm.string(0, "OidCar") + Iap2Csm.string(1, "OidModel"))
            first.carSends(0xAA01, Iap2Csm.param(0, oid32Cert))
            assertEquals("Apple OID 明确认证的 32B 必须压过旧 hardRejected 排在首位", listOf(32), first.challengeLengths())

            // 挑战期间外部断链关闭：不得把 OID 认证长度记进 hardRejected
            first.link.close()
            MfiLengthMemory.forget(null, identity)
            val second = Harness()
            second.link.armMib3()
            second.car.start(0)
            second.exchangeUntilNormal()
            second.carSends(0x1D01, Iap2Csm.string(0, "OidCar") + Iap2Csm.string(1, "OidModel"))
            second.carSends(0xAA01, Iap2Csm.param(0, oid32Cert))
            second.link.close()
            val afterInterrupt = MfiLengthMemory.load(null, identity)
            assertFalse("Apple OID 认证长度在外部断链时不得记入 hardRejected", 32 in afterInterrupt.hardRejected)
        } finally {
            MfiLengthMemory.forget(null, identity)
        }
    }

    // ---- 订阅掩码与歌词分阶段（2026-11-27）----

    /** 取一条 0x5001 的（组0 字段集, 组1 字段集）。 */
    private fun nowPlayingFieldIds(payload: ByteArray): Pair<Set<Int>, Set<Int>> {
        val body = Iap2Csm.Parser().offer(payload).first { it.messageId == 0x5001 }.body
        val top = Iap2Csm.parseParams(body).associateBy { it.id }
        return Iap2Csm.parseParams(top.getValue(0).value).map { it.id }.toSet() to
            Iap2Csm.parseParams(top.getValue(1).value).map { it.id }.toSet()
    }

    private fun nowPlayingText(
        payload: ByteArray,
        group: Int,
        field: Int,
    ): String {
        val body = Iap2Csm.Parser().offer(payload).first { it.messageId == 0x5001 }.body
        val top = Iap2Csm.parseParams(body).associateBy { it.id }
        val value = Iap2Csm.parseParams(top.getValue(group).value).associateBy { it.id }.getValue(field).value
        assertTrue("字符串字段必须以 NUL 结尾", value.isNotEmpty() && value.last() == 0.toByte())
        return value.copyOf(value.size - 1).decodeToString()
    }

    /**
     * 车机在 `0x5000` 里点名了哪些字段，我们就补哪些。
     *
     * 掩码只认订阅里点到的 ID：点名的补上，没点的一个不加——这样宝马 MGU、
     * DiPlay、WinPlay 这些发空订阅体的接收端拿到的帧与改动前逐字节一致。
     */
    @Test
    fun subscriptionMaskDecidesWhichExtraFieldsAreSent() {
        val h = Harness()
        h.readyForSubscriptions()
        h.nowPlaying =
            song("带掩码的歌").copy(
                itemId = 7L,
                trackNumber = 2,
                queueCount = 9,
                appBundleId = "com.tencent.qqmusic",
            )
        // 点名：组0 曲目号 0x07；组1 队列长度 0x03。故意不点 0x00 与 0x10。
        val mask =
            Iap2Csm.param(0, Iap2Csm.u16(0x0007, 2)) +
                Iap2Csm.param(1, Iap2Csm.u32(0x0003, 9))
        assertEquals(listOf(0x5001), h.carSends(0x5000, mask))
        val (media, playback) = nowPlayingFieldIds(h.lastRawFrameOf(0x5001)!!)
        assertTrue("订阅了曲目号就要发 0x0007", 0x0007 in media)
        assertFalse("没订阅曲目持久 ID，不得多发 0x0000", 0x0000 in media)
        assertTrue("订阅了队列长度就要发 0x0003", 0x0003 in playback)
        assertFalse("没订阅包名，不得多发 0x0010", 0x0010 in playback)
    }

    /** 空订阅体（旧接收端）：可选字段一个都不加，报文与旧版一致。 */
    @Test
    fun emptySubscriptionKeepsLegacyNowPlayingFields() {
        val h = Harness()
        h.readyForSubscriptions()
        h.nowPlaying =
            song("老接收端").copy(
                itemId = 7L,
                trackNumber = 2,
                queueCount = 9,
                appBundleId = "com.tencent.qqmusic",
            )
        assertEquals(listOf(0x5001), h.carSends(0x5000))
        val (media, playback) = nowPlayingFieldIds(h.lastRawFrameOf(0x5001)!!)
        assertEquals(setOf(0x0001, 0x0004, 0x0006, 0x000C), media)
        assertEquals(setOf(0x0000, 0x0001, 0x0005, 0x0006, 0x0007), playback)
    }

    /**
     * 奥迪 MIB3（3874 / 3801）真实订阅面：只点名 7 个媒体字段 + 4 个播放字段，
     * 车机用 **CsmFlag**（`len=4 + id`、无值）声明（2026-10-31 实车抓包：
     * `00 20 00 00 00 04 00 01 ... 00 04 00 1a`）。
     *
     * 结论（对应「按订阅裁剪对奥迪有没有影响」）：
     * - 媒体组：车机点名 0x0001/0x0004/0x0006/0x000C/0x0010(流派)/0x0012(作曲)/0x001A(封面)，
     *   我们**只多带流派与作曲**（有值时），其余基础九项与改动前逐字节一致；
     * - 播放组：车机点名 status/elapsed/shuffle/repeat，**没点 0x0010 包名** →
     *   `appBundleId` 不进稳态帧；这是「决定要不要带 appBundleId」在奥迪上的实际取值。
     * - 没订阅的 itemId(0x0000)/曲目号(0x0007)/队列长度(0x0003) 一个都不发。
     */
    @Test
    fun audiMib3FlagSubscriptionKeepsAudiFrameShape() {
        val h = Harness()
        h.readyForSubscriptions()
        h.nowPlaying =
            song("奥迪订阅").copy(
                itemId = 7L,
                trackNumber = 2,
                queueCount = 9,
                genre = "流行",
                composer = "某作曲",
                appBundleId = "com.tencent.qqmusic",
            )
        // 真机 flag 形状：顶层两个 group，group 的 value 是若干 len=4 的 CsmFlag。
        fun flag(id: Int) = Iap2Csm.param(id, ByteArray(0))
        val mediaFlags =
            listOf(0x0001, 0x0004, 0x0006, 0x000C, 0x0010, 0x0012, 0x001A)
                .fold(byteArrayOf()) { acc, id -> acc + flag(id) }
        val playbackFlags =
            listOf(0x0000, 0x0001, 0x0005, 0x0006)
                .fold(byteArrayOf()) { acc, id -> acc + flag(id) }
        val body = Iap2Csm.param(0, mediaFlags) + Iap2Csm.param(1, playbackFlags)

        assertEquals(listOf(0x5001), h.carSends(0x5000, body))
        val (media, playback) = nowPlayingFieldIds(h.lastRawFrameOf(0x5001)!!)
        // 基础项保持原样 + 车机点名的流派/作曲；未订阅的 itemId/曲目号不出现。
        assertEquals(setOf(0x0001, 0x0004, 0x0006, 0x000C, 0x0010, 0x0012), media)
        // 奥迪没订阅 playback 0x0010 → appBundleId 不进帧；没订阅 0x0003 → 队列长度不发。
        assertEquals(setOf(0x0000, 0x0001, 0x0005, 0x0006, 0x0007), playback)
    }

    /**
     * 新曲先给「歌名/歌手」，[VirtualIap2Link.LYRIC_TITLE_HOLD_MILLIS] 之后歌词才上位
     * （title=歌词行、artist=歌名），否则首句歌词会抢掉曲目信息。
     */
    @Test
    fun newTrackShowsTitleBeforeLyricLineTakesOver() {
        val h = Harness()
        h.readyForSubscriptions()
        h.nowPlaying =
            song("总有春风为你而来").copy(
                lyricTrack = CarPlayNowPlaying.LyricTrack("总有春风为你而来", "悠禾", "要相信所有缘分上天"),
            )
        assertEquals(listOf(0x5001), h.carSends(0x5000))
        // 订阅应答：窗口内只给歌名/歌手
        assertEquals("总有春风为你而来", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))
        assertEquals("悠禾", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x000C))

        // 窗口没到：即使宿主主动补推，也不让歌词顶掉歌名
        // （carSends 内部的 exchange 已把时钟推进 600ms，这里只再加 200）
        h.clock += 200
        assertTrue(h.link.pushNowPlaying())
        h.tick() // 出站字节由节拍冲入控制通道
        assertEquals("总有春风为你而来", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))

        // 窗口到期：歌词行上位，第二行变成歌名
        h.clock += VirtualIap2Link.LYRIC_TITLE_HOLD_MILLIS + 200
        assertTrue(h.link.pushNowPlaying())
        h.tick()
        val last = h.lastRawFrameOf(0x5001)!!
        assertEquals("要相信所有缘分上天", nowPlayingText(last, 0, 0x0001))
        assertEquals("总有春风为你而来", nowPlayingText(last, 0, 0x000C))
    }

    /** 没有已校验歌词行时（普通歌曲），title/artist 原样透传，不启用分阶段。 */
    @Test
    fun plainSongKeepsTitleWithoutLyricStaging() {
        val h = Harness()
        h.readyForSubscriptions()
        h.nowPlaying = song("普通歌名")
        assertEquals(listOf(0x5001), h.carSends(0x5000))
        h.clock += VirtualIap2Link.LYRIC_TITLE_HOLD_MILLIS * 4
        assertTrue(h.link.pushNowPlaying())
        val last = h.lastRawFrameOf(0x5001)!!
        assertEquals("普通歌名", nowPlayingText(last, 0, 0x0001))
        assertEquals("歌手", nowPlayingText(last, 0, 0x000C))
    }

    @Test
    fun mbuxKeepsCurrentLyricThroughInstrumentalAndClearsItOnTrackChange() {
        val h = Harness(holdLyricsDuringGaps = true)
        h.readyForSubscriptions()
        val first = song("第一首").copy(itemId = 11L, appBundleId = "example.player")
        h.nowPlaying = first.copy(lyricTrack = CarPlayNowPlaying.LyricTrack(first.title, first.artist, "第一句"))
        h.carSends(0x5000)
        h.clock += VirtualIap2Link.LYRIC_TITLE_HOLD_MILLIS
        assertTrue(h.link.pushNowPlaying())
        h.flushWire()
        assertEquals("第一句", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))

        h.nowPlaying = first.copy(elapsedMs = 16_000)
        repeat(15) {
            h.clock += 1_000
            h.flushWire()
        }
        assertTrue(h.link.pushNowPlaying())
        h.flushWire()
        assertEquals("第一句", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))
        assertEquals("第一首", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x000C))

        h.nowPlaying = first.copy(lyricTrack = CarPlayNowPlaying.LyricTrack(first.title, first.artist, "下一句"))
        assertTrue(h.link.pushNowPlaying())
        h.flushWire()
        assertEquals("下一句", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))

        // Same title and artist, different recording.
        h.nowPlaying = first.copy(itemId = 12L)
        assertTrue(h.link.pushNowPlaying())
        h.flushWire()
        assertEquals("第一首", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))
        assertEquals("歌手", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x000C))

        h.nowPlaying = first
        assertTrue(h.link.pushNowPlaying())
        h.flushWire()
        assertEquals("第一首", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))
    }

    @Test
    fun otherReceiversKeepOrdinaryMetadataWhenLyricSourceExpires() {
        val h = Harness()
        h.readyForSubscriptions()
        val track = song("第一首")
        h.nowPlaying = track.copy(lyricTrack = CarPlayNowPlaying.LyricTrack(track.title, track.artist, "第一句"))
        h.carSends(0x5000)
        h.clock += VirtualIap2Link.LYRIC_TITLE_HOLD_MILLIS
        assertTrue(h.link.pushNowPlaying())
        h.flushWire()
        assertEquals("第一句", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))

        h.nowPlaying = track
        h.clock += VirtualIap2Link.NOW_PLAYING_POLL_MILLIS
        h.flushWire()
        assertEquals("第一首", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x0001))
        assertEquals("歌手", nowPlayingText(h.lastRawFrameOf(0x5001)!!, 0, 0x000C))
    }

    @Test
    fun inboundAndOutboundThreadsDoNotDeadlock() {
        Iap2ArtworkSupport.reset()
        ArtworkProtocolOption.setEnabledForTest(true)
        NowPlayingFireAndForgetOption.setEnabledForTest(true)
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork = mapOf(81 to ByteArray(6_000) { (it % 251).toByte() })
            h.nowPlaying = song("并发起点").copy(artworkId = 81)
            h.carSends(0x5000)

            val deadline = System.nanoTime() + 5_000L * 1_000_000L
            val start = java.util.concurrent.CountDownLatch(1)
            val errors = java.util.Collections.synchronizedList(ArrayList<Throwable>())
            val outbound =
                Thread({
                    start.await()
                    var n = 0
                    while (System.nanoTime() < deadline) {
                        try {
                            h.nowPlaying = song("并发 $n").copy(artworkId = 81)
                            h.link.pushNowPlaying()
                            n++
                            Thread.sleep(2)
                        } catch (t: Throwable) {
                            errors.add(t)
                            break
                        }
                    }
                }, "test-outbound").apply { isDaemon = true }
            val inbound =
                Thread({
                    start.await()
                    while (System.nanoTime() < deadline) {
                        try {
                            // 只驱动链路层入站；harness 里的裸 car 引擎不是并发安全的，
                            // 压测目标是 VirtualIap2Link 的锁边界，不是测试夹具本身。
                            h.link.onCarBytes(ByteArray(0))
                        } catch (t: Throwable) {
                            errors.add(t)
                            break
                        }
                    }
                }, "test-inbound").apply { isDaemon = true }
            outbound.start()
            inbound.start()
            start.countDown()
            outbound.join(6_000)
            inbound.join(6_000)
            assertTrue("出站线程超时/死锁", !outbound.isAlive)
            assertTrue("入站线程超时/死锁", !inbound.isAlive)
            assertTrue("并发期间不应抛异常：${errors.map { it.toString() }}", errors.isEmpty())
            h.link.close()
        } finally {
            ArtworkProtocolOption.setEnabledForTest(false)
            NowPlayingFireAndForgetOption.setEnabledForTest(false)
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun nowPlayingFireAndForgetSwitchChangesAckBehavior() {
        Iap2ArtworkSupport.reset()
        NowPlayingFireAndForgetOption.setEnabledForTest(true)
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.nowPlaying = song("ACK 开关").copy(artworkId = 71)
            h.artwork = mapOf(71 to byteArrayOf(1, 2, 3))
            h.carSends(0x5000)
            val before = h.snapshotLogs().size
            assertTrue(h.link.pushNowPlaying())
            h.tick()
            val fresh = h.snapshotLogs().drop(before)
            assertTrue(
                "开关打开后 0x5001 必须标记为发后不管：actual=$fresh",
                fresh.any { "隧道 tx 0x5001" in it && "发后不管" in it },
            )
        } finally {
            NowPlayingFireAndForgetOption.setEnabledForTest(false)
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun bareCsmBypassesLinkAndClosesArtwork() {
        Iap2ArtworkSupport.reset()
        AirPlayTransportOption.setForTest(enhanced = true)
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork = mapOf(9 to byteArrayOf(1, 2, 3))
            h.nowPlaying = song("裸 CSM 测试").copy(artworkId = 9)
            h.carSends(0x5000)
            h.settle()

            // 裸 0x4040 CSM 帧不经过 FF5A 链路层，直接喂 CSM 解析器
            h.link.onCarBytes(Iap2Csm.encode(0x5000, ByteArray(0)))
            assertTrue("必须识别裸 CSM 形态", h.snapshotLogs().any { "裸 0x4040 CSM" in it })
            assertTrue("裸 CSM 没有文件会话，必须关封面", Iap2ArtworkSupport.unsupported)
            assertTrue("旁路后仍要能应答 0x5000", h.controlFrames().any { it.second == 0x5001 })
        } finally {
            AirPlayTransportOption.setForTest(enhanced = false)
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun v2HeartbeatCarriesPlaybackOnly() {
        Iap2ArtworkSupport.reset()
        ArtworkProtocolOption.setEnabledForTest(true)
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.nowPlaying = song("心跳测试").copy(artworkId = 51)
            h.artwork = mapOf(51 to byteArrayOf(1, 2, 3))
            h.carSends(0x5000)
            h.settle()
            val before = h.controlFrames().count { it.second == 0x5001 }
            h.clock += VirtualIap2Link.ARTWORK_HEARTBEAT_MILLIS
            h.tick()
            h.exchange()
            val frames = h.controlFrames().filter { it.second == 0x5001 }
            assertTrue("450ms 后应多出一帧心跳", frames.size > before)
            val groups = Iap2Csm.parseParams(frames.last().first.copyOfRange(6, frames.last().first.size)).map { it.id }
            assertEquals("心跳只能带 playback 组，绝不能带 media 组/0x001A", listOf(1), groups)
        } finally {
            ArtworkProtocolOption.setEnabledForTest(false)
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun v2SuccessReplyAndPauseResume() {
        Iap2ArtworkSupport.reset()
        ArtworkProtocolOption.setEnabledForTest(true)
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork = mapOf(61 to ByteArray(4_000) { (it % 251).toByte() })
            h.nowPlaying = song("v2 封面").copy(artworkId = 61)
            h.carSends(0x5000)
            h.carSendsFileTransfer(byteArrayOf(61, Iap2ArtworkTransfer.CMD_START.toByte()))
            assertTrue("v2 应启用分片泵", h.snapshotLogs().any { "v2 分片泵" in it })

            h.carSendsFileTransfer(byteArrayOf(61, Iap2ArtworkTransfer.CMD_PAUSE.toByte()))
            assertTrue("FT_PAUSE 必须记录 offset", h.snapshotLogs().any { "收到 FT_PAUSE——停在 offset=" in it })
            h.carSendsFileTransfer(byteArrayOf(61, Iap2ArtworkTransfer.CMD_START.toByte()))
            assertTrue("FT_START 必须从原 offset 续传", h.snapshotLogs().any { "从 offset=" in it && "续传" in it })

            h.carSendsFileTransfer(byteArrayOf(61, Iap2ArtworkTransfer.CMD_SUCCESS.toByte()))
            assertTrue("v2 必须回发 FT_SUCCESS 完成握手", h.snapshotLogs().any { "回发 FT_SUCCESS" in it })
            h.link.close()
        } finally {
            ArtworkProtocolOption.setEnabledForTest(false)
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun v2LateCancelAfterSuccessPreservesFinishedIdAndDoesNotStopNextPump() {
        Iap2ArtworkSupport.reset()
        ArtworkProtocolOption.setEnabledForTest(true)
        val h = Harness()
        try {
            val nextBytes = ByteArray(4_000) { (it % 251).toByte() }
            h.artwork = mapOf(61 to byteArrayOf(1), 62 to nextBytes)
            h.nowPlaying = song("车机已有缓存").copy(artworkId = 61)
            h.readyForSubscriptions()
            h.carSends(0x5000)
            h.exchange()
            val success = byteArrayOf(61, Iap2ArtworkTransfer.CMD_SUCCESS.toByte())
            val lateCancel = byteArrayOf(61, Iap2ArtworkTransfer.CMD_CANCEL.toByte())
            h.carSendsFileTransfer(success, lateCancel)
            assertTrue("v2 仍须完成 FT_SUCCESS 握手", h.fileTransferPayloads().any { it.contentEquals(success) })
            assertTrue(h.link.pushNowPlaying())
            h.tick()
            h.exchange()
            assertEquals(61, h.lastNowPlayingArtworkId())
            assertEquals(listOf(61), h.artworkSetupIds())

            h.nowPlaying = song("下一张封面").copy(artworkId = 62)
            assertTrue(h.link.pushNowPlaying())
            h.tick()
            h.exchange()
            assertEquals(listOf(61, 62), h.artworkSetupIds())
            // 车机把两帧一起送来，上一张的 CANCEL 到达前新泵没有机会先把图发完。
            h.carSendsFileTransfer(byteArrayOf(62, Iap2ArtworkTransfer.CMD_START.toByte()), lateCancel)
            val deadline = System.nanoTime() + 1_000_000_000L
            var received: List<Byte>
            do {
                h.flushWire()
                received =
                    h.fileTransferPayloads()
                        .filter { it[0] == 62.toByte() && it[1] != Iap2ArtworkTransfer.CMD_SETUP.toByte() }
                        .flatMap { it.drop(2) }
                if (received.size >= nextBytes.size) break
                Thread.sleep(5)
            } while (System.nanoTime() < deadline)
            assertEquals(nextBytes.toList(), received)
            assertTrue("已成功的旧 id 不应通知宿主重试", h.cancelledArtworkIds.isEmpty())
        } finally {
            h.link.close()
            ArtworkProtocolOption.setEnabledForTest(false)
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun switchingArtworkDropsPreviouslyQueuedChunksBeforeCancel() {
        Iap2ArtworkSupport.reset()
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork =
                mapOf(
                    1 to ByteArray(4_500) { (it % 251).toByte() },
                    2 to byteArrayOf(9),
                )
            h.nowPlaying = song("第一首").copy(artworkId = 1)
            h.carSends(0x5000)
            h.carSendsFileTransfer(byteArrayOf(1, Iap2ArtworkTransfer.CMD_START.toByte()))
            assertTrue("旧封面应已收到 START 并开始排队", h.logs.any { "封面传输 START id=1" in it })

            h.nowPlaying = song("第二首").copy(artworkId = 2)
            assertTrue(h.link.pushNowPlaying())
            repeat(2) {
                h.tick()
                h.exchange()
            }

            // 字节序由 supersedingPendingArtworkCancelsPreviousSetupBeforeSendingNext 覆盖；
            // 这里验证「先撤队列再排 CANCEL」的状态机顺序。
            val dropIndex = h.logs.indexOfFirst { "撤回" in it && "id=1" in it }
            val cancelIndex = h.logs.indexOfFirst { "封面传输 CANCEL id=1" in it }
            val setupIndex = h.logs.indexOfFirst { "封面传输 SETUP id=2" in it }
            assertTrue("切歌必须先撤回旧 id 的排队分块", dropIndex >= 0)
            assertTrue("撤回后要给旧 id 发 CANCEL", cancelIndex > dropIndex)
            assertTrue("新 id 的 SETUP 要在 CANCEL 之后", setupIndex > cancelIndex)
        } finally {
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun stopNowPlayingUpdatesCancelsArtworkAndStopsPolling() {
        Iap2ArtworkSupport.reset()
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork = mapOf(7 to ByteArray(3_000) { (it % 251).toByte() })
            h.nowPlaying = song("订阅中").copy(artworkId = 7)
            h.carSends(0x5000)
            h.settle()
            assertTrue("订阅后应发起封面传输", h.logs.any { "封面传输 SETUP id=7" in it })

            h.carSends(0x5002)
            assertTrue("退订必须取消在途封面", h.logs.any { "0x5002 退订——取消在途封面 id=7" in it })
            val before = h.controlFrames().count { it.second == 0x5001 }
            h.clock += 5_000
            repeat(5) {
                h.tick()
                h.exchange()
            }
            assertEquals("退订后不得再推 0x5001", before, h.controlFrames().count { it.second == 0x5001 })
        } finally {
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun artworkIdleTimeoutOnlyInvalidatesCurrentId() {
        Iap2ArtworkSupport.reset()
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork = mapOf(31 to byteArrayOf(1), 32 to byteArrayOf(2))
            h.nowPlaying = song("第一首").copy(artworkId = 31)
            h.carSends(0x5000)
            h.settle()

            h.clock += VirtualIap2Link.ARTWORK_IDLE_TIMEOUT_MILLIS
            // 在节拍判超时前收到迟到的 CANCEL，不能把超时误当成可重试的主动拒绝。
            h.carSendsFileTransfer(byteArrayOf(31, Iap2ArtworkTransfer.CMD_CANCEL.toByte()))
            assertTrue(h.cancelledArtworkIds.isEmpty())
            assertTrue("空闲超时只作废当前 id", h.logs.any { "封面 id=31 失败" in it })
            assertFalse("不得再全局关掉封面", Iap2ArtworkSupport.unsupported)

            h.nowPlaying = song("第二首").copy(artworkId = 32)
            assertTrue(h.link.pushNowPlaying())
            h.tick()
            h.settle()
            assertTrue("下一首歌的新 id 必须照常发起传输", h.logs.any { "封面传输 SETUP id=32" in it })
        } finally {
            Iap2ArtworkSupport.reset()
        }
    }

    @Test
    fun artworkTotalTimeoutAfterStartWithoutSuccess() {
        Iap2ArtworkSupport.reset()
        try {
            val h = Harness()
            h.readyForSubscriptions()
            h.artwork = mapOf(41 to ByteArray(3_000) { (it % 251).toByte() })
            h.nowPlaying = song("等待 SUCCESS").copy(artworkId = 41)
            h.carSends(0x5000)
            h.carSendsFileTransfer(byteArrayOf(41, Iap2ArtworkTransfer.CMD_START.toByte()))
            h.clock += VirtualIap2Link.ARTWORK_TOTAL_TIMEOUT_MILLIS
            h.tick()
            assertTrue(
                "START 后 SUCCESS 不来必须有总超时兜底：actual=${h.logs.filter { "封面" in it }}",
                h.logs.any { "封面 id=41 失败" in it && "没有 SUCCESS" in it },
            )
        } finally {
            Iap2ArtworkSupport.reset()
        }
    }
}
