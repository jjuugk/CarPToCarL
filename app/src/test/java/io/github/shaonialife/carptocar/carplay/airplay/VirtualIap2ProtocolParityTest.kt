package io.github.shaonialife.carptocar.carplay.airplay

import android.view.KeyEvent
import io.github.shaonialife.carptocar.carlife.CarLifeNaviGuide
import io.github.shaonialife.carptocar.carlife.CarLifeNaviNextTurn
import io.github.shaonialife.carptocar.carplay.iap2.AccessoryDeclaration
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkProtocolOption
import io.github.shaonialife.carptocar.carplay.iap2.CarPlayNowPlaying
import io.github.shaonialife.carptocar.carplay.iap2.Iap2Csm
import io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance
import io.github.shaonialife.carptocar.carplay.iap2.MfiLengthMemory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VirtualIap2ProtocolParityTest {
    private var originalArtworkOption = true

    @Before
    fun prepare() {
        originalArtworkOption = ArtworkProtocolOption.enabled
        ArtworkProtocolOption.setEnabledForTest(false)
        resetSessionState()
    }

    @After
    fun cleanup() {
        ArtworkProtocolOption.setEnabledForTest(originalArtworkOption)
        resetSessionState()
    }

    @Test
    fun negotiatedCeilingFragmentsAndReassemblesWholeCsmsInOrderAcrossAcks() {
        Peer(maxLength = 26, window = 2, noAck = false).use { car ->
            car.open()
            car.requestChallenge()

            // At a 16B payload ceiling, AA05 and only the first fragment fit in the first two-frame window.
            val first = car.sendCsm(0xAA03, Iap2Csm.param(0, byteArrayOf(1)), confirm = false)
            assertEquals(listOf(6, 16), first.filter { it.isData }.map { it.payload.size })
            val data = car.acknowledge(first).filter { it.isData }
            assertTrue(data.all { it.session == 1 && it.payload.size <= 16 })

            val uuid = byteArrayOf(0x40, 0x40, 0, 47, 0x4E, 0x0C, 0, 41, 0, 0) +
                DEVICE_UUID.encodeToByteArray() + byteArrayOf(0)
            val language = byteArrayOf(0x40, 0x40, 0, 13, 0x4E, 0x0A, 0, 7, 0, 0, 0x7A, 0x68, 0)
            assertEquals(listOf(6, 16, 16, 15, 13), data.take(5).map { it.payload.size })
            assertArrayEquals(uuid, data.subList(1, 4).fold(ByteArray(0)) { bytes, frame -> bytes + frame.payload })
            assertArrayEquals(language, data[4].payload)
            assertEquals(listOf(0xAA05, 0x4E0C, 0x4E0A, 0x4E0B, 0x4E09), car.messages(data).map { it.messageId })
        }
    }

    @Test
    fun earlyBusinessWaitsForMfiAndReplaysOnlyTheLatestEligibleSubscriptions() {
        // Enable the playback-only heartbeat to catch a second Now Playing path leaking before MFi.
        ArtworkProtocolOption.setEnabledForTest(true)
        publishRoute()
        Peer().use { car ->
            car.nowPlaying = song()
            val keys = mutableListOf<Int>()
            car.link.onMediaKey = { keys += it }
            car.open()
            car.requestChallenge()
            val premature = buildList {
                addAll(car.sendCsm(0x5000))
                addAll(car.sendCsm(0x5000))
                addAll(car.sendCsm(0x4154))
                addAll(car.sendCsm(0x5200, Iap2Csm.u16(0, 3)))
                addAll(car.sendCsm(0x4157, Iap2Csm.param(0, ByteArray(0))))
                addAll(car.sendCsm(0x4170))
                addAll(car.sendCsm(0xAE00))
                addAll(car.sendCsm(0x6802, Iap2Csm.param(1, byteArrayOf(0xB5.toByte()))))
                addAll(car.sendCsm(0xAA03)) // An empty signature must not open the gate.
                addAll(car.tick(500))
            }
            assertTrue(car.messages(premature).isEmpty())
            assertFalse(car.link.controlSessionReady)
            assertEquals(listOf(KeyEvent.KEYCODE_MEDIA_NEXT), keys)

            val afterAuth = car.messages(car.finishChallenge())
            assertEquals(0xAA05, afterAuth.first().messageId)
            for (id in listOf(0x4155, 0x4158, 0x4171, 0x5201, 0xAE01)) {
                assertEquals("deferred 0x${id.toString(16)}", 1, afterAuth.count { it.messageId == id })
            }
            val call = afterAuth.single { it.messageId == 0x4155 }
            assertArrayEquals(byteArrayOf(0, 5, 0, 2, 3), call.body)
            val trackReports = afterAuth.filter { it.messageId == 0x5001 && Iap2Csm.parseParams(it.body).any { p -> p.id == 0 } }
            assertEquals(1, trackReports.size)
            assertTrue(trackReports.single().body.decodeToString().contains("Current track"))
            assertTrue(car.link.controlSessionReady)
        }
    }

    @Test
    fun type130CallStateIsReplayedAfterAuthenticationAndTracksSubscriptionLifetime() {
        Peer(type130 = true).use { car ->
            car.open()
            car.requestChallenge()
            val before = car.sendCsm(0x4154) + car.sendCsm(0x4154)
            assertTrue(car.messages(before).isEmpty())
            val after = car.messages(car.finishChallenge())
            assertEquals(listOf(0xAA05, 0x4155), after.map { it.messageId })
            assertArrayEquals(byteArrayOf(0, 5, 0, 2, 3), after.last().body)

            car.callState = 0
            car.link.pushCallState()
            val ended = car.messages(car.tick(1)).single()
            assertEquals(0x4155, ended.messageId)
            assertArrayEquals(byteArrayOf(0, 5, 0, 2, 0), ended.body)
            car.sendCsm(0x4156)
            car.link.pushCallState()
            assertTrue(car.messages(car.tick(1)).isEmpty())

            car.open(restart = true)
            car.requestChallenge()
            car.sendCsm(0x4154)
            car.sendCsm(0x4156)
            assertEquals(listOf(0xAA05), car.messages(car.finishChallenge()).map { it.messageId })
            assertEquals(listOf(0x4155), car.messages(car.sendCsm(0x4154)).map { it.messageId })
        }
    }

    @Test
    fun anUndeclaredCallSubscriptionAllowsUnsolicitedUpdatesOnlyOnTheLegacyControlPath() {
        for (type130 in listOf(false, true)) {
            Peer(type130 = type130).use { car ->
                car.open()
                car.requestChallenge(declaresCallSubscription = false)
                car.finishChallenge()
                car.callState = 1
                car.link.pushCallState()
                val reports = car.messages(car.tick(1)).filter { it.messageId == 0x4155 }
                if (type130) assertTrue(reports.isEmpty())
                else assertArrayEquals(byteArrayOf(0, 5, 0, 2, 1), reports.single().body)
            }
        }
    }

    @Test
    fun earlyUnsubscribeAndDetectRestartDiscardOnlyTheCancelledOrStaleRequests() {
        publishRoute()
        Peer().use { car ->
            car.nowPlaying = song()
            car.open()
            car.requestChallenge()
            car.sendCsm(0x5000)
            car.sendCsm(0x5002)
            car.sendCsm(0x4154)
            car.sendCsm(0x4156)
            car.sendCsm(0x5200, Iap2Csm.u16(0, 3))
            car.sendCsm(0x5200, Iap2Csm.u16(0, 7))
            car.sendCsm(0x5203, Iap2Csm.u16(0, 3))
            val firstCycle = car.messages(car.finishChallenge())
            assertTrue(firstCycle.none { it.messageId == 0x5001 || it.messageId == 0x4155 })
            val route = firstCycle.single { it.messageId == 0x5201 }
            assertArrayEquals(byteArrayOf(0, 7), Iap2Csm.parseParams(route.body).first { it.id == 0 }.value)

            car.open(restart = true)
            car.requestChallenge()
            car.sendCsm(0x5000)
            car.sendCsm(0x4154)
            car.sendCsm(0x5200)
            car.open(restart = true)
            car.requestChallenge()
            val newCycle = car.messages(car.finishChallenge())
            assertEquals(0xAA05, newCycle.first().messageId)
            assertTrue(newCycle.none { it.messageId in listOf(0x5001, 0x4155, 0x5201, 0x5202) })
        }
    }

    @Test
    fun artworkSetupUsesNegotiatedFileVersionAndDatagramsStayIntactAtTheCeiling() {
        val image = ByteArray(31) { (0x80 + it).toByte() }
        // Use opposing control versions; one explicit file session reuses the local default EA ID.
        for ((fileSession, fileVersion) in listOf(11 to 1, 12 to 2)) {
            Peer(maxLength = 26, controlVersion = 3 - fileVersion, fileSession = fileSession, fileVersion = fileVersion).use { car ->
                car.nowPlaying = song(artworkId = 7)
                car.artwork = image
                car.open()
                car.requestChallenge()
                car.sendDatagram(byteArrayOf(7, 0x02)) // A stale pre-auth CANCEL must not poison ID 7.
                car.finishChallenge()

                val setupPacket = car.sendCsm(0x5000).filter { it.session != 1 }.single()
                assertEquals(fileSession, setupPacket.session)
                val v1 = byteArrayOf(7, 4, 0, 0, 0, 0, 0, 0, 0, 31)
                val setup = if (fileVersion == 1) v1 else v1 + byteArrayOf(0, 2)
                assertArrayEquals(setup, setupPacket.payload)

                val frames = car.sendDatagram(byteArrayOf(7, 0x01))
                assertEquals(listOf(fileSession, fileSession, fileSession), frames.map { it.session })
                assertEquals(listOf(16, 16, 5), frames.map { it.payload.size })
                assertArrayEquals(byteArrayOf(7, 0x80.toByte()) + image.copyOfRange(0, 14), frames[0].payload)
                assertArrayEquals(byteArrayOf(7, 0x00) + image.copyOfRange(14, 28), frames[1].payload)
                assertArrayEquals(byteArrayOf(7, 0x40) + image.copyOfRange(28, 31), frames[2].payload)
            }
        }
    }

    @Test
    fun nowPlayingAnnouncesArtworkOnlyWhenTheNegotiatedSetupFits() {
        val v1Setup = byteArrayOf(7, 4, 0, 0, 0, 0, 0, 0, 0, 1)
        val cases = listOf(
            Triple(1, 10, v1Setup),
            Triple(2, 10, null),
            Triple(2, 11, null),
            Triple(2, 12, v1Setup + byteArrayOf(0, 2)),
        )
        for ((version, ceiling, expectedSetup) in cases) {
            Peer(maxLength = 10 + ceiling, fileVersion = version).use { car ->
                car.nowPlaying = song(artworkId = 7)
                car.artwork = byteArrayOf(0x6C)
                car.open()
                car.requestChallenge()
                car.finishChallenge()

                val packets = car.sendCsm(0x5000)
                val update = car.messages(packets).single { it.messageId == 0x5001 }
                val media = Iap2Csm.parseParams(Iap2Csm.parseParams(update.body).single { it.id == 0 }.value)
                assertEquals("Current track\u0000", media.single { it.id == 0x0001 }.value.decodeToString())
                val artworkIds = media.filter { it.id == 0x001A }.map { it.value.toList() }
                val filePackets = packets.filter { it.session == 12 }
                if (expectedSetup == null) {
                    assertTrue("FTv$version at $ceiling B must not advertise an unusable ID", artworkIds.isEmpty())
                    assertTrue(filePackets.isEmpty())
                } else {
                    assertEquals(listOf(listOf<Byte>(7)), artworkIds)
                    assertArrayEquals(expectedSetup, filePackets.single().payload)
                    val data = car.sendDatagram(byteArrayOf(7, 1)).single()
                    assertEquals(12, data.session)
                    assertArrayEquals(byteArrayOf(7, 0xC0.toByte(), 0x6C), data.payload)
                }
            }
        }
    }

    private class Peer(
        private val maxLength: Int = 2048,
        private val window: Int = 5,
        private val noAck: Boolean = true,
        private val controlVersion: Int = 2,
        private val fileSession: Int = 12,
        private val fileVersion: Int = 2,
        private val type130: Boolean = false,
    ) : AutoCloseable {
        private val outgoing = mutableListOf<Packet>()
        private var clock = 1_000L
        private var sequence = 0xF0
        private var ack = 0
        var nowPlaying: CarPlayNowPlaying? = null
        var artwork: ByteArray? = null
        var callState = 3
        private val tunnel = if (!type130) null else VirtualIap2Link.TunnelWriter { bytes ->
            if (bytes[1] == 0x5A.toByte()) outgoing += Packet.parse(bytes)
            true
        }
        val link = VirtualIap2Link(
            log = {},
            sendEventIap = { error("unexpected event-channel write") },
            sendControlIap = { bytes, current ->
                check(!type130) { "type-130 response went to the control channel" }
                if (current() && bytes[1] == 0x5A.toByte()) outgoing += Packet.parse(bytes)
            },
            tunnelWriter = { tunnel },
            alive = { false },
            nowMillis = { clock },
            nowPlayingProvider = { nowPlaying },
            callStateProvider = { callState },
            artworkProvider = { artwork },
            deviceUuidProvider = { DEVICE_UUID },
        )

        fun open(restart: Boolean = false) {
            if (restart) {
                clock += 1_000
                link.onCarBytes(byteArrayOf(0xFF.toByte(), 0x55, 2, 0, 0xEE.toByte(), 0x10))
                sequence = (sequence + 37) and 0xFF
                ack = 0
            } else if (type130) {
                link.begin()
            } else {
                link.armMib3()
            }
            val timing = if (noAck) byteArrayOf(0, 0, 0, 0, 0, 0) else byteArrayOf(0x07, 0xD0.toByte(), 0, 100, 3, 1)
            val lsp = byteArrayOf(1, window.toByte(), (maxLength ushr 8).toByte(), maxLength.toByte()) + timing +
                byteArrayOf(1, 0, controlVersion.toByte(), fileSession.toByte(), 1, fileVersion.toByte())
            val handshake = transmit(0x80, 0, lsp)
            assertEquals(1, handshake.count { it.control == 0xC0 })
            assertEquals(listOf(0x1D00), messages(acknowledge(handshake)).map { it.messageId })
        }

        fun requestChallenge(declaresCallSubscription: Boolean = true) {
            val sends = byteArrayOf(0x50, 0, 0x52, 0, 0x68, 0)
            val identification = Iap2Csm.string(0, IDENTITY) +
                Iap2Csm.param(6, if (declaresCallSubscription) sends + byteArrayOf(0x41, 0x54) else sends) +
                Iap2Csm.param(7, byteArrayOf(0x52, 1, 0x52, 2, 0x50, 1, 0x41, 0x55))
            assertEquals(listOf(0x1D02, 0xAA00), messages(sendCsm(0x1D01, identification)).map { it.messageId })
            assertEquals(listOf(0xAA02), messages(sendCsm(0xAA01, Iap2Csm.param(0, byteArrayOf(1)))).map { it.messageId })
        }

        fun finishChallenge(): List<Packet> = sendCsm(0xAA03, Iap2Csm.param(0, byteArrayOf(1)))

        fun sendCsm(id: Int, body: ByteArray = ByteArray(0), confirm: Boolean = true): List<Packet> {
            val request = Iap2Csm.encode(id, body)
            val output = mutableListOf<Packet>()
            val limit = maxLength - 10
            for (offset in request.indices step limit) {
                val batch = sendData(1, request.copyOfRange(offset, minOf(offset + limit, request.size)))
                output += if (confirm) acknowledge(batch) else batch
            }
            return output
        }

        fun sendDatagram(bytes: ByteArray): List<Packet> = acknowledge(sendData(fileSession, bytes))

        fun tick(millis: Long): List<Packet> {
            clock += millis
            link.onCarBytes(ByteArray(0))
            return acknowledge(takeOutput())
        }

        fun messages(packets: List<Packet>): List<Iap2Csm.Frame> {
            val parser = Iap2Csm.Parser()
            return packets.filter { it.isData && it.session == 1 }.flatMap { parser.offer(it.payload) }
        }

        fun acknowledge(first: List<Packet>): List<Packet> {
            if (noAck) return first
            val output = first.toMutableList()
            var batch = first
            repeat(20) {
                if (batch.none { it.isData }) return output
                batch = transmit(0x40, 0, null)
                output += batch
            }
            error("iAP2 output did not settle after ACKs")
        }

        private fun sendData(session: Int, payload: ByteArray): List<Packet> {
            sequence = (sequence + 1) and 0xFF
            return transmit(0x40, session, payload)
        }

        private fun transmit(control: Int, session: Int, payload: ByteArray?): List<Packet> {
            val length = if (payload == null) 9 else 10 + payload.size
            val header = byteArrayOf(
                0xFF.toByte(), 0x5A, (length ushr 8).toByte(), length.toByte(),
                control.toByte(), sequence.toByte(), ack.toByte(), session.toByte(),
            )
            val frame = header + checksum(header)
            link.onCarBytes(if (payload == null) frame else frame + payload + checksum(payload))
            return takeOutput()
        }

        private fun takeOutput(): List<Packet> {
            val batch = outgoing.toList()
            outgoing.clear()
            batch.lastOrNull { it.isData || it.control == 0xC0 }?.let { ack = it.sequence }
            return batch
        }

        override fun close() = link.close()
    }

    private class Packet(val control: Int, val sequence: Int, val session: Int, val payload: ByteArray) {
        val isData: Boolean get() = control == 0x40 && payload.isNotEmpty()

        companion object {
            fun parse(raw: ByteArray): Packet {
                val length = ((raw[2].toInt() and 0xFF) shl 8) or (raw[3].toInt() and 0xFF)
                assertEquals(length, raw.size)
                assertEquals(raw[8], checksum(raw.copyOfRange(0, 8)))
                val body = if (length == 9) ByteArray(0) else raw.copyOfRange(9, length - 1)
                if (length > 9) assertEquals(raw.last(), checksum(body))
                return Packet(raw[4].toInt() and 0xFF, raw[5].toInt() and 0xFF, raw[7].toInt() and 0xFF, body)
            }
        }
    }

    companion object {
        private const val IDENTITY = "VirtualParityFixture"
        private const val DEVICE_UUID = "A81232B8-BDE3-4083-BCDC-794428546565"

        private fun checksum(bytes: ByteArray): Byte = (-bytes.sumOf { it.toInt() }).toByte()

        private fun resetSessionState() {
            AccessoryDeclaration.reset()
            Iap2RouteGuidance.reset()
            MfiLengthMemory.forget(null, "$IDENTITY tunnel")
        }

        private fun song(artworkId: Int? = null) = CarPlayNowPlaying(
            title = "Current track",
            artist = "Artist",
            album = "Album",
            durationMs = 180_000,
            status = 1,
            elapsedMs = 500,
            appName = "Player",
            artworkId = artworkId,
        )

        private fun publishRoute() {
            Iap2RouteGuidance.publish(
                CarLifeNaviNextTurn(
                    action = CarLifeNaviGuide.ACTION_START,
                    nextTurn = CarLifeNaviGuide.LEFT_TURN,
                    rawNextTurn = 7,
                    roadName = "Example Road",
                    remainDistance = 120,
                ),
            )
        }
    }
}
