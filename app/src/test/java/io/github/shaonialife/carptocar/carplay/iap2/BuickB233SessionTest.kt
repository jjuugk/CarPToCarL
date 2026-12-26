package io.github.shaonialife.carptocar.carplay.iap2

import io.github.shaonialife.carptocar.buick.B233Identity
import io.github.shaonialife.carptocar.carplay.transport.Iap2LinkChannel
import io.github.shaonialife.carptocar.transport.InMemoryStreamPair
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * 别克 E5（B233）无线 CarPlay iAP2 建链端到端回环测试。
 *
 * Mock 车机复刻 B233 的识别清单形态：发送清单含 0xAA06 / 0x4301，可收清单 9 项
 * 不含 0x5702 与 0x4E0D。锁定专用规则：
 * - MFi 只发一次 32B 挑战、不索取 0xAA06 序列号；
 * - 绝不发 0x5702；0x4E0D 问候豁免照发一次，顺序 4E0D → 4E0A(zh-CN) → 4E09 → 4E0B → 4E0C；
 * - 0x4300 固定双 group 且 group1 为本机真实蓝牙 MAC；发后 1.5s 内不发任何业务帧；
 * - 收到 0x4301 后正常返回热点端点。
 */
class BuickB233SessionTest {

    @Before
    fun setUp() {
        AccessoryDeclaration.reset()
        B233Identity.sessionConfirmed = false
    }

    @After
    fun tearDown() {
        AccessoryDeclaration.reset()
        B233Identity.sessionConfirmed = false
    }

    @Test
    fun buickB233BringUpUsesDedicatedSequenceAndReturnsEndpoint() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")

        val receivedIds = CopyOnWriteArrayList<Int>()
        val challengeLengths = CopyOnWriteArrayList<Int>()
        val postAvailabilityFrames = CopyOnWriteArrayList<Int>()
        val availabilityBodies = CopyOnWriteArrayList<ByteArray>()
        val failure = AtomicReference<Throwable?>()

        val mockThread =
            Thread({
                try {
                    runMockBuick(
                        channel = accessoryChannel,
                        receivedIds = receivedIds,
                        challengeLengths = challengeLengths,
                        postAvailabilityFrames = postAvailabilityFrames,
                        availabilityBodies = availabilityBodies,
                        bluetoothMac = "AA:BB:CC:DD:EE:FF",
                    )
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }, "mock-b233-accessory").apply {
                isDaemon = true
                start()
            }

        try {
            val endpoint =
                Iap2SenderSession(
                    phoneChannel,
                    log = { line -> println("PHONE $line") },
                    bluetoothMac = "AA:BB:CC:DD:EE:FF",
                ).run(timeoutMillis = 20_000L)

            mockThread.join(10_000L)
            failure.get()?.let { throw AssertionError("mock 车机脚本失败", it) }

            assertEquals("B233MockAP", endpoint.ssid)
            assertEquals("mock-b233-pass", endpoint.passphrase)
            assertEquals(36, endpoint.channel)
            assertEquals(2, endpoint.securityType)
            assertEquals(49152, endpoint.airPlayPort)
            assertEquals("b233-mock-device", endpoint.deviceIdentifier)
            assertNotNull(endpoint.publicKey)
            assertTrue("B233Identity.sessionConfirmed 应被置为 true", B233Identity.sessionConfirmed)

            // MFi：只一次 32B 挑战，未先发空参 0xAA00 索取序列号
            assertEquals(listOf(32), challengeLengths.toList())
            assertFalse("不应发 0x5702 请求旧协议热点凭据", Iap2MessageIds.REQUEST_ACCESSORY_WIFI_CONFIGURATION in receivedIds)

            // 问候：0x4E0D 只出现一次，且严格在 4E0A 之前按成功序列排列
            val greetingIds = listOf(0x4E0D, 0x4E0A, 0x4E09, 0x4E0B, 0x4E0C)
            val firstGreetingIdx = receivedIds.indexOf(0x4E0D)
            assertTrue("应发出 0x4E0D 问候豁免帧", firstGreetingIdx >= 0)
            assertEquals(greetingIds, receivedIds.subList(firstGreetingIdx, firstGreetingIdx + greetingIds.size).toList())
            assertEquals("0x4E0D 整轮只应发一次", 1, receivedIds.count { it == 0x4E0D })

            // 0x4300 双 group：group0 24 位大写 hex，group1 本机真实 MAC
            assertEquals(1, availabilityBodies.size)
            val groups = Iap2Csm.parseParams(availabilityBodies.first()).filter { it.id == 0 || it.id == 1 }
            assertEquals(listOf(0, 1), groups.map { it.id })
            val group0Children = Iap2Csm.parseParams(groups[0].value)
            val group1Children = Iap2Csm.parseParams(groups[1].value)
            val group0Id = group0Children.first { it.id == 1 }.value.toString(Charsets.UTF_8).trimEnd('\u0000')
            val group1Mac = group1Children.first { it.id == 1 }.value.toString(Charsets.UTF_8).trimEnd('\u0000')
            assertTrue("group0 标识应为 24 位大写 hex，实际 $group0Id", group0Id.matches(Regex("[0-9A-F]{24}")))
            assertEquals("AA:BB:CC:DD:EE:FF", group1Mac)

            // 0x4300 发出时刻到 0x4301 到达前（>1.5s）无任何手机侧 CSM 业务帧
            assertTrue(
                "0x4300 后的静默窗口内不应收到业务帧，实际收到 $postAvailabilityFrames",
                postAvailabilityFrames.isEmpty(),
            )
        } finally {
            phoneChannel.close()
            accessoryChannel.close()
        }
    }

    @Test
    fun buickB233RejectsPlaceholderBluetoothMacInsteadOfSendingAvailability() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")

        val mockThread =
            Thread({
                runCatching {
                    val parser = Iap2Csm.Parser()
                    val pending = ArrayDeque<Iap2Csm.Frame>()
                    fun recv(timeoutMs: Long): Iap2Csm.Frame? {
                        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
                        while (true) {
                            pending.firstOrNull()?.let {
                                pending.removeFirst()
                                return it
                            }
                            val remaining = (deadline - System.nanoTime()) / 1_000_000L
                            if (remaining <= 0) return null
                            val bytes = accessoryChannel.recvControl(remaining) ?: return null
                            val frames = parser.offer(bytes)
                            if (frames.isNotEmpty()) {
                                pending.addAll(frames.drop(1))
                                return frames.first()
                            }
                        }
                    }
                    fun send(id: Int, body: ByteArray = ByteArray(0)) {
                        accessoryChannel.sendControl(Iap2Csm.encode(id, body))
                    }
                    accessoryChannel.awaitReady(10_000)
                    // 收到 0x4300 之前的流程照跑；0x4300 本身因占位 MAC 在本地被拒，不会发出。
                    var lastSeen4300 = 0L
                    while (System.nanoTime() - lastSeen4300 < 6_000_000_000L || lastSeen4300 == 0L) {
                        val f = recv(1_500) ?: break
                        lastSeen4300 = System.nanoTime()
                        when (f.messageId) {
                            Iap2MessageIds.START_IDENTIFICATION -> {
                                send(Iap2MessageIds.IDENTIFICATION_INFORMATION, b233IdentificationBody())
                                check(recv(5_000)?.messageId == Iap2MessageIds.IDENTIFICATION_ACCEPTED)
                                send(Iap2MessageIds.MFI_CERTIFICATE, Iap2Csm.param(0, ByteArray(64)))
                            }
                            Iap2MessageIds.MFI_REQUEST_CHALLENGE -> {
                                send(Iap2MessageIds.MFI_RESPONSE, Iap2Csm.param(0, ByteArray(70)))
                            }
                        }
                    }
                }
            }, "mock-b233-placeholder").apply {
                isDaemon = true
                start()
            }

        try {
            Iap2SenderSession(
                phoneChannel,
                log = {},
                bluetoothMac = "02:00:00:00:00:00",
            ).run(timeoutMillis = 15_000L)
            fail("占位 MAC 应抛 IOException")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("MAC"))
        } finally {
            phoneChannel.close()
            accessoryChannel.close()
        }
        assertFalse("占位 MAC 失败轮不应污染全局 sessionConfirmed", B233Identity.sessionConfirmed)
    }

    private fun runMockBuick(
        channel: Iap2LinkChannel,
        receivedIds: MutableList<Int>,
        challengeLengths: MutableList<Int>,
        postAvailabilityFrames: MutableList<Int>,
        availabilityBodies: MutableList<ByteArray>,
        bluetoothMac: String,
    ) {
        val parser = Iap2Csm.Parser()
        val pending = ArrayDeque<Iap2Csm.Frame>()

        fun recv(timeoutMs: Long): Iap2Csm.Frame? {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (true) {
                pending.firstOrNull()?.let {
                    pending.removeFirst()
                    receivedIds += it.messageId
                    return it
                }
                val remaining = (deadline - System.nanoTime()) / 1_000_000L
                if (remaining <= 0) return null
                val bytes = channel.recvControl(remaining) ?: return null
                val frames = parser.offer(bytes)
                if (frames.isNotEmpty()) {
                    pending.addAll(frames.drop(1))
                    val first = frames.first()
                    receivedIds += first.messageId
                    return first
                }
            }
        }

        fun expect(id: Int, timeoutMs: Long = 8_000): Iap2Csm.Frame {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (true) {
                val remaining = (deadline - System.nanoTime()) / 1_000_000L
                check(remaining > 0) { "mock 等待 0x${id.toString(16)} 超时，已收到=$receivedIds" }
                val frame = recv(remaining) ?: error("mock 链路关闭，等待 0x${id.toString(16)}")
                if (frame.messageId == id) return frame
                error("mock 期望 0x${id.toString(16)}，却收到 0x${frame.messageId.toString(16)}（全序列=$receivedIds）")
            }
        }

        fun send(id: Int, vararg parts: ByteArray) {
            val body = parts.reduceOrNull { a, b -> a + b } ?: ByteArray(0)
            check(channel.sendControl(Iap2Csm.encode(id, body))) { "mock send 0x${id.toString(16)} failed" }
        }

        check(channel.awaitReady(10_000)) { "mock link not ready" }
        expect(Iap2MessageIds.START_IDENTIFICATION)
        send(Iap2MessageIds.IDENTIFICATION_INFORMATION, b233IdentificationBody())
        expect(Iap2MessageIds.IDENTIFICATION_ACCEPTED)

        // MFi：车机声明会发 0xAA06，但 B233 不应先索取空参序列号，而是直接发空体 0xAA00。
        val certReq = expect(Iap2MessageIds.MFI_REQUEST_CERTIFICATE)
        check(certReq.body.isEmpty()) { "B233 不应走 wantsAuthSerial 空参索取序列号分支，实际 body=${certReq.body.size}B" }
        send(Iap2MessageIds.MFI_CERTIFICATE, Iap2Csm.param(0, ByteArray(64) { it.toByte() }))
        val ch = expect(Iap2MessageIds.MFI_REQUEST_CHALLENGE)
        val chParam = Iap2Csm.parseParams(ch.body).first { it.id == 0 }
        challengeLengths += chParam.value.size
        send(Iap2MessageIds.MFI_RESPONSE, Iap2Csm.param(0, ByteArray(70) { (it * 7).toByte() }))

        // 问候：0xAA05 后紧跟 4E0D → 4E0A(zh-CN) → 4E09 → 4E0B → 4E0C
        expect(Iap2MessageIds.MFI_AUTHENTICATION_SUCCEEDED)
        expect(0x4E0D)
        val lang = expect(0x4E0A)
        check(String(lang.body, Charsets.UTF_8).contains("zh-CN")) { "B233 0x4E0A 应使用 zh-CN，实际 ${String(lang.body)}" }
        expect(0x4E09)
        expect(0x4E0B)
        expect(0x4E0C)

        // StartHID 在 2s 可选等待窗口内到达：手机应回 0x6801
        send(
            Iap2MessageIds.START_HID,
            Iap2Csm.u16(0, 0),
            Iap2Csm.u16(1, 2),
            Iap2Csm.u16(2, 1),
            Iap2Csm.param(4, byteArrayOf(0x05, 0x0c)),
        )
        expect(Iap2MessageIds.DEVICE_HID_REPORT)

        // 0x4300 前 settle（300ms）后收到 0x4300；随后 1.5s 硬静默窗口内手机不得发任何业务帧。
        val avail = expect(Iap2MessageIds.CARPLAY_AVAILABILITY, timeoutMs = 8_000)
        availabilityBodies += avail.body
        val silenceEnd = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_600)
        while (System.nanoTime() < silenceEnd) {
            val remainingMs = ((silenceEnd - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
            val f = recv(remainingMs)
            if (f != null) {
                postAvailabilityFrames += f.messageId
            }
        }

        // 1.6s 时回 0x4301（在 6s 早期判负闸之前）
        send(
            Iap2MessageIds.CARPLAY_START_SESSION,
            Iap2Csm.group(
                1,
                Iap2Csm.string(0, "B233MockAP"),
                Iap2Csm.string(1, "mock-b233-pass"),
                Iap2Csm.u8(2, 36),
                Iap2Csm.param(3, "192.168.49.1".toByteArray() + byteArrayOf(0)),
                Iap2Csm.u8(4, 2),
            ),
            Iap2Csm.u32(2, 49152L),
            Iap2Csm.string(3, "b233-mock-device"),
            Iap2Csm.string(4, "a".repeat(64) + "publickeyhex"),
            Iap2Csm.string(5, "560.20"),
        )
    }

    private fun b233IdentificationBody(): ByteArray =
        Iap2Csm.string(0, "BUICK_MockE5") +
            Iap2Csm.string(1, "B233") +
            Iap2Csm.string(2, "SAIC General Motors") +
            Iap2Csm.u16List(
                6,
                intArrayOf(0xaa06, 0x6800, 0x6802, 0x6803, 0x4c00, 0x4c02, 0x4c03, 0x4c05, 0x5000, 0x5002, 0x4301),
            ) +
            Iap2Csm.u16List(
                7,
                intArrayOf(0x6801, 0x4c01, 0x4c04, 0x5001, 0x4e09, 0x4e0a, 0x4e0b, 0x4e0c, 0x4300),
            ) +
            Iap2Csm.param(24, Iap2Csm.u8(0, 3) + Iap2Csm.string(1, "WirelessCarPlay"))
}
