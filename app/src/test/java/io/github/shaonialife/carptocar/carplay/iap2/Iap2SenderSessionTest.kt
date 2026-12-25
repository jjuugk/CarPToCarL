package io.github.shaonialife.carptocar.carplay.iap2

import io.github.shaonialife.carptocar.carplay.transport.Iap2LinkChannel
import io.github.shaonialife.carptocar.transport.DuplexStream
import io.github.shaonialife.carptocar.transport.InMemoryStreamPair
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发送端会话对 mock 配件端的端到端回环测试：
 * 内存双工流两端各跑一个链路通道，mock 按 DiPlay/xcertplay 的配件侧时序应答，
 * 验证 Phase 1 全序列（识别→MFi 跳过→HID→WiFi 配置→CarPlay 启动→通知）。
 */
class Iap2SenderSessionTest {

    /**
     * [AccessoryDeclaration] 是**进程内单例**（跨蓝牙/隧道两条链路共享），生产里每轮
     * `SessionController.startConnection()` 都会 reset 一次。同一个 JVM 里连跑多个用例时
     * 必须手动清，否则上一个 mock 的清单与严格模式会漏进下一个用例。
     *
     * 2026-11-10 加严格模式后这一点变得致命：GM/Cinemo 形态的用例跑在前面会留下
     * `wifiGen=NEW` 的判定，紧接着的老协议用例**清单是并集**（20 项）→ 判 NEW →
     * 0x5702 被裁 → 拿不到 0x5703 → 端点为空，用例报「晚到 0x4301 未触发」。
     */
    @org.junit.Before
    fun resetSharedDeclaration() {
        AccessoryDeclaration.reset()
    }

    @Test
    fun fullBringUpAgainstMockAccessory() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val endpoint =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "AA:BB:CC:DD:EE:FF",
            ).run(timeoutMillis = 10_000L)

        assertEquals("MockAP", endpoint.ssid)
        assertEquals("secret-passphrase", endpoint.passphrase)
        assertEquals(36, endpoint.channel)
        assertEquals(2, endpoint.securityType)
        assertEquals(49152, endpoint.airPlayPort)
        assertEquals("mock-device-id", endpoint.deviceIdentifier)
        assertNotNull(endpoint.publicKey)
        assertEquals(listOf("192.168.49.1", "fd00::1"), endpoint.ipAddresses)

        phoneChannel.close()
        accessoryChannel.close()
    }

    /**
     * OOB 蓝牙配对完整交换（0x00B0 → 0x00B1 → 0x00B2 → 0x00B3 → 0x00B4）。
     *
     * 车机在 0x1D01 声明支持 OOBBTPairing，并提供蓝牙传输组件（componentId=3，
     * MAC=11:22:33:44:55:66）。发送端须按该 componentId 反查车机 MAC 从 provider
     * 取已配对 linkKey，以 16B key + 6B 本机 MAC 组成 0x00B2，再依 0x00B3 结果收尾，
     * 且不打断后续 MFi/WiFi/CarPlay bring-up。
     */
    @Test
    fun oobBtPairingExchangesLinkKeyAndContinuesBringUp() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel, oobBtPairing = true)
        val expectedKey = ByteArray(16) { (it * 11).toByte() }
        val expectedMac = Iap2OobBtPairing.parseMacBytes("AA:BB:CC:DD:EE:FF")!!
        val queriedMacs = java.util.concurrent.CopyOnWriteArrayList<String?>()

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val endpoint =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "AA:BB:CC:DD:EE:FF",
                oobBtPairingKeyProvider =
                    Iap2OobBtPairing.LinkKeyProvider { mac ->
                        queriedMacs += mac
                        expectedKey
                    },
            ).run(timeoutMillis = 10_000L)

        assertEquals("MockAP", endpoint.ssid)
        assertEquals(listOf("11:22:33:44:55:66"), queriedMacs)
        assertEquals(1, accessory.oobStopCount.get())
        assertEquals(1, accessory.oobLinkKeyBodies.size)
        val params = Iap2Csm.parseParams(accessory.oobLinkKeyBodies.first())
        assertEquals(2, params.size)
        assertEquals(0, params[0].id)
        org.junit.Assert.assertArrayEquals(expectedKey, params[0].value)
        assertEquals(1, params[1].id)
        org.junit.Assert.assertArrayEquals(expectedMac, params[1].value)

        phoneChannel.close()
        accessoryChannel.close()
    }

    /**
     * 无 root / 未配对导致拿不到 linkKey 时，只发 0x00B0 + 0x00B4 体面中止，
     * 绝不发 0x00B2 伪造 key，也不打断正常 bring-up。
     */
    @Test
    fun oobBtPairingStopsCleanlyWhenLinkKeyUnavailable() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel, oobBtPairing = true, oobExpectLinkKey = false)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val endpoint =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "AA:BB:CC:DD:EE:FF",
                oobBtPairingKeyProvider = Iap2OobBtPairing.LinkKeyProvider { null },
            ).run(timeoutMillis = 10_000L)

        assertEquals("MockAP", endpoint.ssid)
        assertEquals(1, accessory.oobStopCount.get())
        assertTrue(accessory.oobLinkKeyBodies.isEmpty())

        phoneChannel.close()
        accessoryChannel.close()
    }

    /**
     * 0x4E09 自报的是 **iAP2 身份**，不是本机蓝牙名。
     *
     * 真 iPhone 与市售 CarPlay 盒子这一层都是 `iPhone`（MIB3 隧道 Frida 抓包的逐字节
     * 常量同款）。2026-11-07 别克 E2LB 现场为了修车机蓝牙列表的「未知设备」，把
     * 0x4E09 改成发手机本地蓝牙名（BKQ-AN10）——修好了展示，却把自报身份弄偏了。
     * 本用例锁住两者分离：蓝牙名归蓝牙名，0x4E09 固定 iPhone。
     */
    @Test
    fun deviceInformationUpdateAlwaysReportsIPhone() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        Iap2SenderSession(
            phoneChannel,
            log = { line -> println("PHONE $line") },
            bluetoothMac = "AA:BB:CC:DD:EE:FF",
        ).run(timeoutMillis = 10_000L)

        phoneChannel.close()
        accessoryChannel.close()

        assertTrue("mock 没收到 0x4E09——脚本可能已错位", accessory.deviceNames.isNotEmpty())
        assertTrue(
            "0x4E09 必须自报 iPhone，实际=${accessory.deviceNames}",
            accessory.deviceNames.all { it == Iap2SenderSession.IAP2_DEVICE_NAME },
        )
    }

    /**
     * 奥迪 MMI 0000 形态：识别帧只声明发 0x5703/0xea03（不发 0x4301），Phase 1
     * 因此不等待；车机在保活期间（Phase 1 之后）才补发 0x4301。
     * 旧实现把这条消息当 keep-alive 只记长度，配对永远不会重启——本用例锁住
     * 「晚到 0x4301 必须解析成端点并回调」这一行为。
     */
    @Test
    fun lateStartSessionAfterPhaseOneTriggersEndpointUpdate() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel, audiDeclarations = true, lateStartSession = true)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val updates = AtomicReference<Iap2SenderSession.CarPlayEndpoint?>()
        val updateLatch = CountDownLatch(1)
        val session =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "AA:BB:CC:DD:EE:FF",
                onEndpointUpdate = {
                    updates.set(it)
                    updateLatch.countDown()
                },
            )

        val phaseOne = session.run(timeoutMillis = 10_000L)
        // 车机声明不发 0x4301：Phase 1 必须立即返回空端点，而不是白等 3s 窗口
        assertTrue(phaseOne.ipAddresses.isEmpty())

        val pump = Thread({ session.pumpIncomingForever() }, "phone-pump")
        pump.isDaemon = true
        pump.start()

        assertTrue("晚到 0x4301 未触发端点回调", updateLatch.await(5, TimeUnit.SECONDS))
        val late = updates.get()
        assertNotNull(late)
        assertEquals("MockAP", late!!.ssid)
        assertEquals(49152, late.airPlayPort)
        assertEquals(listOf("192.168.49.1", "fd00::1"), late.ipAddresses)
        assertEquals("mock-device-id", late.deviceIdentifier)

        phoneChannel.close()
        accessoryChannel.close()
        pump.join(2_000)
    }

    /**
     * 凯迪拉克 CT5（GM/Cinemo，对应上游 cardeck PR #19）：新协议车机声明会发 0x4301，
     * 但窗口内未到——**不拆链**，返回空端点进入保活；保活泵把晚到的 0x4301 解析成
     * 完整端点经 onEndpointUpdate 回调（奥迪 MMI 9310 晚到 2 分 35 秒的同族形态）。
     *
     * 旧实现在这里抛 IOException 拆链重连，CT5 实测 6 轮循环车机始终静默、
     * 车机屏「无法连接到 CarPlay 请重试」——本用例锁住新的不拆链行为。
     */
    @Test
    fun newProtocolCarWithoutCredentialsKeepsLinkForLateStartSession() = checkLateStartSession()

    @Test
    fun noAckPeerWithoutCredentialsKeepsLinkForLateStartSession() = checkLateStartSession(noAck = true)

    private fun checkLateStartSession(noAck: Boolean = false) {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(if (noAck) pair.sideA.advertisingNoAck() else pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(if (noAck) pair.sideB.advertisingNoAck() else pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel, newProtocol = true, lateStartSession = true)
        val phaseOneDone = if (noAck) CountDownLatch(1) else null

        val accessoryThread = Thread({ accessory.run(phaseOneDone) }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val updates = AtomicReference<Iap2SenderSession.CarPlayEndpoint?>()
        val updateLatch = CountDownLatch(1)
        val session =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "34:86:DA:BE:EF:01",
                onEndpointUpdate = {
                    updates.set(it)
                    updateLatch.countDown()
                },
            )

        val pumpThread = Thread({ session.pumpIncomingForever() }, "phone-pump").apply { isDaemon = true }
        try {
            val endpoint = session.run(timeoutMillis = if (noAck) 3_000L else 20_000L)
            // 没有任何 AP 信息，但车机声明会发 0x4301 —— 返回空端点而不是抛异常
            assertEquals("", endpoint.ssid)
            phaseOneDone?.countDown()

            pumpThread.start()
            assertTrue("晚到 0x4301 未经 onEndpointUpdate 回调", updateLatch.await(if (noAck) 3 else 10, TimeUnit.SECONDS))
            val late = updates.get()
            assertNotNull(late)
            assertEquals("MockAP", late!!.ssid)
            assertEquals("secret-passphrase", late.passphrase)
            assertEquals(49152, late.airPlayPort)
        } finally {
            phoneChannel.close()
            accessoryChannel.close()
            accessoryThread.interrupt()
            pumpThread.join(2_000)
        }
    }

    /** Negotiate four-zero timing on the wire, without changing either link's production defaults. */
    private fun DuplexStream.advertisingNoAck(): DuplexStream =
        object : DuplexStream by this {
            override fun write(bytes: ByteArray) {
                for (frame in Iap2LinkPacket.splitFrames(bytes)) {
                    val packet = Iap2LinkPacket.decode(frame)
                    val wire = if (packet?.isSyn == true) {
                        packet.payload.fill(0, fromIndex = 4, toIndex = 10)
                        Iap2LinkPacket.encode(packet)
                    } else {
                        frame
                    }
                    this@advertisingNoAck.write(wire)
                }
            }
        }

    /**
     * 宝马 MGU iD8.5（2026-11-15 实车日志）：新协议车机、发送清单 14 项里**没有 0x4301**、
     * 也没有 0x5702/0x5703，而且 `0x1D01` 参 24（无线 CarPlay 组件）**未声明**。
     *
     * 这一形态下「等 8 秒」是无意义的：车机自己声明没有无线能力，等多久都不会发
     * 0x4301。1.2.48 的 `#wait4301` 曾无条件等 8 秒、没到还进保活占住连接槽 5 分钟，
     * 反而挡住了车机重新建链那次真正的成功（第二轮 `参24=已声明` 后 87ms 回 0x5703）。
     *
     * 1.2.49 起：参 24 未声明 → **不等待、立即失败**，把连接槽让给下一轮。
     * 本用例锁住「快速」这一条：耗时必须远小于 8s 窗口。
     */
    @Test
    fun undeclaredStartSessionWithoutWirelessComponentFailsFast() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory =
            MockAccessory(
                accessoryChannel,
                newProtocol = true,
                undeclaredStartSession = true,
                wirelessComponentDeclared = false, // 参 24 未声明：车机这一刻没有无线能力
                lateStartSession = true,
            )

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val session =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "88:54:8E:67:2F:C4",
            )

        val startedAt = System.nanoTime()
        var failure: Throwable? = null
        try {
            session.run(timeoutMillis = 20_000L)
        } catch (error: Throwable) {
            failure = error
        }
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L

        assertNotNull("参24 未声明 + 无 0x5703 时必须判失败，而不是返回空端点进保活", failure)
        assertTrue(
            "失败原因要说清「车机无线 CarPlay 未就绪」，实际：${failure!!.message}",
            failure.message.orEmpty().contains("未就绪"),
        )
        // 原来会等满 8s；现在必须秒失败（留 3s 余量给 mock 的识别+MFi 握手）
        assertTrue(
            "参24 未声明时不该等 0x4301 窗口，实际耗时 ${elapsedMillis}ms",
            elapsedMillis < 3_000L,
        )

        phoneChannel.close()
        accessoryChannel.close()
    }

    /**
     * 车机**声明了**参 24（有无线 CarPlay 能力）但发送清单漏列 0x4301、也没有 0x5703。
     *
     * 清单只能证明「有」，不能证明「没有」——这种车机值得给一次窗口。窗口到点仍没有回音就
     * 直接失败（不再进保活占槽）。本用例锁住「等满窗口」这一条。
     */
    @Test
    fun undeclaredStartSessionWithWirelessComponentWaitsThenFails() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory =
            MockAccessory(
                accessoryChannel,
                newProtocol = true,
                undeclaredStartSession = true,
                wirelessComponentDeclared = true, // 有无线能力，只是清单没列 0x4301
                lateStartSession = true,
            )

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val session =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "88:54:8E:67:2F:C4",
            )

        val startedAt = System.nanoTime()
        var failure: Throwable? = null
        try {
            session.run(timeoutMillis = 20_000L)
        } catch (error: Throwable) {
            failure = error
        }
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L

        assertNotNull("窗口到点仍没有 0x4301 时必须判失败（不再进保活占连接槽）", failure)
        assertTrue(
            "声明了参24 的车机应给满 8s 窗口，实际只等了 ${elapsedMillis}ms",
            elapsedMillis >= 6_500L,
        )

        phoneChannel.close()
        accessoryChannel.close()
    }

    /**
     * 首轮 0x4300 没换来 0x4301 时，必须在同一链路重开一轮识别+认证，再重发 0x4300。
     *
     * iAP2 的无线流程里，手机首次在某个配件上启用无线 CarPlay、以及传输通道切换后，
     * 配件可以要求重新认证：它重开 IDPS 会话，手机要重跑 0x1D00 → 0x1D01 → 0x1D02 →
     * 0xAA00 段 → 0xAA05，然后重新宣告 0x4300，配件才下发 0x4301。
     *
     * 不实现这一步的现场形态就是 2026-11-10 BUICK_3138：问候逐条 ACK 到最后一条、
     * 0x4301 一帧不来、最后一帧后约 14 秒车机自己关 RFCOMM 重连。
     *
     * 注意这条路只对**非**通用系车机生效：通用系（Cinemo 栈）从 2026-11-14 起不在
     * 本链路重认证，见 [cinemoStackSkipsInlineReauthentication]。
     */
    @Test
    fun firstAvailabilityWithoutAnswerTriggersReauthentication() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory =
            MockAccessory(accessoryChannel, newProtocol = true, requireReauthentication = true)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val session =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "34:86:DA:BE:EF:02",
            )
        // 整轮预算给足：首轮 0x4301 空等 8s，重认证再走一遍识别与 MFi
        val endpoint = session.run(timeoutMillis = 30_000L)
        assertEquals("MockAP", endpoint.ssid)
        assertEquals("secret-passphrase", endpoint.passphrase)
        assertEquals(49152, endpoint.airPlayPort)

        phoneChannel.close()
        accessoryChannel.close()
        accessoryThread.join(2_000)
    }

    /**
     * 通用系 Cinemo（别克 E2LB / 凯迪拉克）在 `0x4301` 没来时**不许在本链路重认证**。
     *
     * 原因（2026-11-14）：下一轮重连本来就从 `0x1D00 + MFi` 重跑一遍，现场这次重认证等于
     * 提前预支下一轮的工作，最坏吃掉 19 秒；而宽限是从首帧 `0x4300` 起算、不因重发重置的，
     * 于是「等车机慢慢醒来」的余量被挤到只剩几秒。同源工程 link_plus 对别克也不重认证，
     * 只留一条 90 秒总预算。
     *
     * 断言用「`0x1d00` 只出现一次」：如果哪天把这条门禁去掉，重认证会在 8 秒窗口后
     * 立刻发出第二帧 `0x1d00`，用例会直接失败，而不是悄悄多花 19 秒。
     */
    @Test
    fun cinemoStackSkipsInlineReauthentication() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory =
            MockAccessory(accessoryChannel, newProtocol = true, cinemoIdentity = true)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val updates = AtomicReference<Iap2SenderSession.CarPlayEndpoint?>()
        val updateLatch = CountDownLatch(1)
        val session =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "34:86:DA:BE:EF:03",
                onEndpointUpdate = {
                    updates.set(it)
                    updateLatch.countDown()
                },
            )

        val endpoint = session.run(timeoutMillis = 20_000L)
        // 不拆链（没抛异常）是第一个结论；mock 在 8.6s 补发 0x4301，而宽限现在有 90 秒，
        // 所以本轮通常就能把它收下——这正是放宽时限想要的形态。
        // 慢机器上 0x4301 也可能落在 run() 之后，那就靠保活泵的「晚到补发」接住。
        if (endpoint.ssid.isEmpty()) {
            val pumpThread = Thread({ session.pumpIncomingForever() }, "phone-pump")
            pumpThread.isDaemon = true
            pumpThread.start()
            assertTrue("晚到的 0x4301 未在 10s 内经 onEndpointUpdate 回调", updateLatch.await(10, TimeUnit.SECONDS))
            assertNotNull(updates.get())
            assertEquals("MockAP", updates.get()!!.ssid)
            pumpThread.join(2_000)
        } else {
            assertEquals("MockAP", endpoint.ssid)
            assertEquals(49152, endpoint.airPlayPort)
        }

        assertEquals(
            "通用系 Cinemo 不许在拆链前重跑识别（第二帧 0x1d00）——" +
                "实际收到的 0x1d00 次数：${accessory.receivedIds.count { it == Iap2MessageIds.START_IDENTIFICATION }}",
            1,
            accessory.receivedIds.count { it == Iap2MessageIds.START_IDENTIFICATION },
        )

        phoneChannel.close()
        accessoryChannel.close()
    }

    /**
     * 别克 E2LB（GM/Cinemo）在 0x1D01 的「会发」清单里列了 0xAA06 认证序列号——
     * 真 iPhone 是「先要序列号、拿到后再要完整证书」。旧实现直接要证书，车机那条
     * 「发序列号」的分支从头到尾没被触发过（2026-11-07 12:45 日志 6 轮里 0xaa06 零次）。
     *
     * 本用例锁住这条握手：收到 0xAA06 必须再发一次 0xAA00，否则两边互等到超时。
     */
    @Test
    fun authSerialNumberIsRequestedBeforeCertificate() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel, newProtocol = true, serialNumberFirst = true)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val endpoint =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "84:A1:B7:D1:95:33",
            ).run(timeoutMillis = 20_000L)

        assertEquals("MockAP", endpoint.ssid)
        assertEquals(49152, endpoint.airPlayPort)

        phoneChannel.close()
        accessoryChannel.close()
    }

    /**
     * Audi MMI 0000 形态：0x4301 的地址字段按定长 NUL 填充（IPv6 后 22 个、IPv4 后 5 个）。
     * 旧实现只去掉**一个**尾部 NUL，得到 `"10.174.189.1\0\0\0\0\0"`——它 contains('.')=true、
     * contains(':')=false，能骗过所有「是不是 IPv4」的判断，但 Android 的 getaddrinfo 解不了，
     * 表现为 `Unable to resolve host "10.174.189.1"`（2026-10-18 实测：配对成功后视频端口
     * 与 keepAlive 全挂、会话 10 秒被拆）。
     */
    @Test
    fun nulPaddedAddressesAreStrippedCompletely() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel, padAddresses = true)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val endpoint =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "AA:BB:CC:DD:EE:FF",
            ).run(timeoutMillis = 10_000L)

        // 每个地址都必须干净：没有 NUL、没有空白
        endpoint.ipAddresses.forEach { address ->
            check(address.none { it == '\u0000' }) { "地址含 NUL：${address.toByteArray().toList()}" }
            check(address.trim() == address) { "地址含首尾空白：'$address'" }
        }
        assertEquals(listOf("192.168.49.1", "fd00::1"), endpoint.ipAddresses)
        // 端口解析不受填充影响（同一帧里的 u32 参数）
        assertEquals(49152, endpoint.airPlayPort)

        phoneChannel.close()
        accessoryChannel.close()
    }

    @Test
    fun subscriptionsAndStartHidArrivingDuringMfiChallengeAreRepliedAfterAuth() {
        val pair = InMemoryStreamPair()
        val phoneChannel = Iap2LinkChannel(pair.sideA, name = "phone")
        val accessoryChannel = Iap2LinkChannel(pair.sideB, name = "accessory")
        val accessory = MockAccessory(accessoryChannel, subscriptionsBeforeAuthResponse = true)

        val accessoryThread = Thread({ accessory.run() }, "mock-accessory-preauth")
        accessoryThread.isDaemon = true
        accessoryThread.start()

        val endpoint =
            Iap2SenderSession(
                phoneChannel,
                log = { line -> println("PHONE $line") },
                bluetoothMac = "AA:BB:CC:DD:EE:FF",
            ).run(timeoutMillis = 10_000L)
        accessoryThread.join(10_000L)

        assertEquals(49152, endpoint.airPlayPort)
        val authIdx = accessory.receivedIds.indexOf(Iap2MessageIds.MFI_AUTHENTICATION_SUCCEEDED)
        val powerIdx = accessory.receivedIds.indexOf(Iap2SubscriptionReplies.POWER_UPDATE)
        val hidIdx = accessory.receivedIds.indexOf(Iap2MessageIds.DEVICE_HID_REPORT)
        assertTrue("应收到 0xAA05，实际=${accessory.receivedIds.map { "0x%04x".format(it) }}", authIdx >= 0)
        assertTrue("认证前早到的 0xAE00 应在 0xAA05 后回 0xAE01", powerIdx > authIdx)
        assertTrue("认证前早到的 0x6800 应在 0xAA05 后回 0x6801", hidIdx > authIdx)

        phoneChannel.close()
        accessoryChannel.close()
    }

    /** 按 DiPlay Iap2WirelessControlClient 的时序脚本化应答。 */
    private class MockAccessory(
        private val channel: Iap2LinkChannel,
        /** 奥迪形态：识别帧声明只发 0x5703/0xea03（不发 StartHID/0x4301）。 */
        private val audiDeclarations: Boolean = false,
        /** Phase 1 结束后再补发 0x4301（车机窗口晚开的真实时序）。 */
        private val lateStartSession: Boolean = false,
        /**
         * 地址字段按真实车机的定长填充（Audi MMI 0000 实测：IPv6 后跟 22 个 NUL、
         * IPv4 后跟 5 个）。用于锁定「必须去掉全部尾部 NUL」这一行为。
         */
        private val padAddresses: Boolean = false,
        /**
         * 凯迪拉克 CT5（GM/Cinemo）形态：清单完整但无 0x5702/0x5703，
         * 且应等到 Phase 1 结束（保活期）才补发 0x4301。
         */
        private val newProtocol: Boolean = false,
        /**
         * 宝马 MGU（iD8.5，2026-11-15 实车）：新协议车机，但发送清单 14 项里**没有 0x4301**，
         * 也没有 0x5702/0x5703。旧实现在这种形态上「跳过等待 + 无 AP 信息 → 抛异常拆链」，
         * 从没给过车机一次机会。用于锁住 1.2.48「未声明也给窗口、且不拆链」。
         */
        private val undeclaredStartSession: Boolean = false,
        /**
         * `0x1D01` 参 24（无线 CarPlay 组件）是否声明。
         *
         * 1.2.49 起这条是「未声明 0x4301 时要不要给等待窗口」的唯一判据：
         * 2026-11-15 宝马 iD8.5 实测第一轮 `参24=false`（车机自己说没有无线能力），
         * 第二轮起 `参24=已声明` 才连上——所以只给「有能力的车机」留窗口。
         */
        private val wirelessComponentDeclared: Boolean = false,
        /**
         * 车机先回 0xAA06（MFi 序列号）、再给完整证书——真 iPhone 与参考实现的
         * modernBootstrap 分支都是这个次序（别克 E2LB 的发送清单里就列着 0xAA06）。
         */
        private val serialNumberFirst: Boolean = false,
        /**
         * 「首次联网要求重新认证」的车机：收到第一轮 0x4300 **不回** 0x4301，
         * 等发送端重开识别会话（第二条 0x1D00）后走完认证，才吐出 0x4301。
         *
         * 对应 2026-11-10 BUICK_3138 实车形态：问候全部 ACK、0x4301 一帧不来、
         * 最后一帧之后约 14 秒车机自己关 RFCOMM。
         */
        private val requireReauthentication: Boolean = false,
        /**
         * 通用系（SAIC-GM / Cinemo）身份：0x1D01 的 manufacturer 里带 `Cinemo`。
         *
         * 发送端按栈判而不是按品牌判（[Iap2SenderSession] 的 `isCinemoStack`），
         * 因此这一条就足以让它走「宽限 90 秒 + 拆链前不重认证」那条路。
         */
        private val cinemoIdentity: Boolean = false,
        /** 在 0xAA02 与 0xAA03 之间提前发送 0xAE00 与 0x6800，验证挑战循环不会丢弃订阅。 */
        private val subscriptionsBeforeAuthResponse: Boolean = false,
        /** 0x1D01 声明支持 OOBBTPairing（0x00B0~0x00B4），按 iAP2 规格应答二次连接交换。 */
        private val oobBtPairing: Boolean = false,
        /** 声明 OOB 时是否期望收到 0x00B2（false = 本端无 link key，应直接 0x00B4 中止）。 */
        private val oobExpectLinkKey: Boolean = true,
    ) {
        /** 收到的 0x00B2 报文体（按到达顺序），供断言 linkKey 与 6B MAC。 */
        val oobLinkKeyBodies = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        val oobStopCount = java.util.concurrent.atomic.AtomicInteger(0)
        private val parser = Iap2Csm.Parser()
        private val pending = ArrayDeque<Iap2Csm.Frame>()

        /**
         * 收到的 0x4E09 自报设备名（解析出的可打印部分）。
         *
         * 用来锁住「iAP2 身份固定 iPhone」这条：真机 / 盒子的 0x4E09 都是 `iPhone`，
         * 发本地蓝牙名会让车机把发送端归类成普通蓝牙设备。
         */
        val deviceNames = java.util.concurrent.CopyOnWriteArrayList<String>()

        /** 早到、但当前脚本还没轮到看的目标帧（如先于 StartHID 到达的 0x4300）。 */
        private val stashed = ArrayDeque<Iap2Csm.Frame>()

        /** 收到过的「车机可收清单未声明」的消息（新协议严格模式下应当一条都收不到）。 */
        private val seenUndeclared = HashSet<Int>()

        /**
         * 收到的**每一条**控制帧的消息 ID（按到达顺序）。
         *
         * 用来数「识别会话被重开过几次」：`0x1d00` 出现两次就说明发送端在本链路里
         * 又跑了一遍重认证（通用系 Cinemo 不允许这么做，见
         * [cinemoStackSkipsInlineReauthentication]）。
         */
        val receivedIds = java.util.concurrent.CopyOnWriteArrayList<Int>()

        fun run(releaseLateStartSession: CountDownLatch? = null) {
            check(channel.awaitReady(10_000)) { "mock link not ready" }

            expect(Iap2MessageIds.START_IDENTIFICATION)
            // 重认证时车机要把同一份识别信息再发一遍，先把 body 拼好复用
            val oobSendIds = if (oobBtPairing) intArrayOf(0x00B1, 0x00B3) else intArrayOf()
            val oobReceiveIds = if (oobBtPairing) intArrayOf(0x00B0, 0x00B2, 0x00B4) else intArrayOf()
            val identificationBody =
                Iap2Csm.string(0, "MockCarPlay") +
                    Iap2Csm.string(1, "MU-1") +
                    Iap2Csm.string(2, if (cinemoIdentity) "Cinemo Mock Manufacturer" else "Mock Manufacturer") +
                    (
                        if (audiDeclarations) {
                            Iap2Csm.u16List(6, intArrayOf(0x5703, 0xea03) + oobSendIds) +
                                (if (oobBtPairing) Iap2Csm.u16List(7, oobReceiveIds) else ByteArray(0))
                        } else if (newProtocol) {
                            // 凯迪拉克 CT5（GM/Cinemo）实测清单：发 11 项含 0x4301、收 9 项，
                            // 两个清单都不含 0x57xx —— AP 信息只能在 0x4301 里
                            Iap2Csm.u16List(
                                6,
                                if (undeclaredStartSession) {
                                    // 宝马 MGU iD8.5 的 14 项发送清单（2026-11-15 实车日志）：
                                    // 0x5000 0x5002 0x5003 0x6800 0x6802 0x6803 0x4c00 0x4c02
                                    // 0x4c03 0x4c05 0x4c07 0xae00 0xae02 0xea03 —— 没有 0x4301
                                    intArrayOf(
                                        0x5000, 0x5002, 0x5003, 0x6800, 0x6802, 0x6803,
                                        0x4c00, 0x4c02, 0x4c03, 0x4c05, 0x4c07,
                                        0xae00, 0xae02, 0xea03,
                                    )
                                } else {
                                    intArrayOf(0xaa06, 0x6800, 0x6802, 0x6803, 0x4c00, 0x4c02, 0x4c03, 0x4c05, 0x5000, 0x5002, 0x4301)
                                },
                            ) +
                                (if (oobBtPairing) Iap2Csm.u16List(6, oobSendIds) else ByteArray(0)) +
                                Iap2Csm.u16List(
                                    7,
                                    intArrayOf(0x6801, 0x4c01, 0x4c04, 0x5001, 0x4e09, 0x4e0a, 0x4e0b, 0x4e0c, 0x4300) +
                                        oobReceiveIds,
                                )
                        } else if (oobBtPairing) {
                            Iap2Csm.u16List(6, oobSendIds) + Iap2Csm.u16List(7, oobReceiveIds)
                        } else {
                            ByteArray(0)
                        }
                    ) +
                    if (wirelessComponentDeclared) {
                        // 参 24 = 无线 CarPlay 组件组（组内子参 1 是组件名）
                        Iap2Csm.param(24, Iap2Csm.u8(0, 3) + Iap2Csm.string(1, "WirelessCarPlay"))
                    } else {
                        ByteArray(0)
                    } +
                    if (oobBtPairing) {
                        // iAP2 规格：0x1D01 参 17 = BluetoothTransportComponent，
                        // 子参 0=componentId(3)，子参 3=车机 6B BT MAC。
                        Iap2Csm.group(
                            17,
                            Iap2Csm.u16(0, 3),
                            Iap2Csm.string(1, "MockBTComponent"),
                            Iap2Csm.u8(2, 1),
                            Iap2Csm.param(3, byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)),
                        )
                    } else {
                        ByteArray(0)
                    }
            send(Iap2MessageIds.IDENTIFICATION_INFORMATION, identificationBody)
            expect(Iap2MessageIds.IDENTIFICATION_ACCEPTED)

            if (oobBtPairing) {
                expect(Iap2MessageIds.START_OOB_BT_PAIRING)
                send(
                    Iap2MessageIds.OOB_BT_PAIRING_ACCESSORY_INFORMATION,
                    Iap2Csm.u16(0, 3),
                    Iap2Csm.u32(1, 0x000A0CL),
                )
                if (oobExpectLinkKey) {
                    val linkKeyFrame = expect(Iap2MessageIds.OOB_BT_PAIRING_LINK_KEY_INFORMATION)
                    oobLinkKeyBodies += linkKeyFrame.body
                    send(Iap2MessageIds.OOB_BT_PAIRING_COMPLETION_INFORMATION, Iap2Csm.u8(0, 0))
                }
                expect(Iap2MessageIds.STOP_OOB_BT_PAIRING)
                oobStopCount.incrementAndGet()
            }

            expect(Iap2MessageIds.MFI_REQUEST_CERTIFICATE)
            if (serialNumberFirst) {
                // 车机把序列号先推过来：发送端必须再要一次完整证书，否则双方互等。
                send(
                    Iap2MessageIds.MFI_AUTH_SERIAL_NUMBER,
                    Iap2Csm.param(0, byteArrayOf(0x49, 0x50, 0x41, 0x5f, 0x01, 0x02)),
                )
                expect(Iap2MessageIds.MFI_REQUEST_CERTIFICATE)
            }
            send(Iap2MessageIds.MFI_CERTIFICATE, Iap2Csm.param(0, ByteArray(64) { it.toByte() }))
            expect(Iap2MessageIds.MFI_REQUEST_CHALLENGE)
            if (subscriptionsBeforeAuthResponse) {
                send(Iap2MessageIds.START_POWER_UPDATES)
                send(
                    Iap2MessageIds.START_HID,
                    Iap2Csm.u16(0, 0),
                    Iap2Csm.u16(1, 2),
                    Iap2Csm.u16(2, 1),
                    Iap2Csm.param(4, byteArrayOf(0x05, 0x0c)),
                )
            }
            send(Iap2MessageIds.MFI_RESPONSE, Iap2Csm.param(0, ByteArray(70) { (it * 7).toByte() }))
            expect(Iap2MessageIds.MFI_AUTHENTICATION_SUCCEEDED)
            // 设备状态问候**紧跟 0xAA05**（2026-10-26 起；上游 PR #17 的结论：
            // 车机据这批消息判定发送端已就绪，晚发会被当成还没起来）。
            //
            // 0x4E0D 是否发，看代际：老协议（奥迪/清单未提供）无条件发；新协议车机
            // （两清单合计 ≥10 项仍无 0x57xx，如 GM/Cinemo）只在它声明能收时才发。
            // 凯迪拉克 CT5 的 9 项可收清单里没有 0x4E0D —— 本 mock 就是那个形态，
            // 因此这里不该 expect 它，断言在 assertUndeclaredFramesCut 里做。
            if (!newProtocol) {
                expect(Iap2MessageIds.WIRELESS_CARPLAY_UPDATE)
            }
            // 顺序不限（新协议代按真 iPhone 的 UUID→时间→语言→名称，旧代保持原序）
            expectAll(
                Iap2MessageIds.DEVICE_UUID_UPDATE,
                Iap2MessageIds.DEVICE_TIME_UPDATE,
                Iap2MessageIds.DEVICE_LANGUAGE_UPDATE,
                Iap2MessageIds.DEVICE_INFORMATION_UPDATE,
            )

            // 订阅 + StartHID（奥迪形态不发，发送端应直接跳过等待）
            if (!audiDeclarations && !subscriptionsBeforeAuthResponse) {
                send(Iap2MessageIds.START_NOW_PLAYING_UPDATES)
                send(Iap2MessageIds.START_POWER_UPDATES)
                send(
                    Iap2MessageIds.START_HID,
                    Iap2Csm.u16(0, 0),
                    Iap2Csm.u16(1, 2),
                    Iap2Csm.u16(2, 1),
                    Iap2Csm.param(4, byteArrayOf(0x05, 0x0c)),
                )
                expect(Iap2MessageIds.DEVICE_HID_REPORT)
            } else if (subscriptionsBeforeAuthResponse) {
                expectAll(
                    Iap2MessageIds.DEVICE_HID_REPORT,
                    Iap2SubscriptionReplies.POWER_UPDATE,
                )
            }

            // WiFi 配置：GM/Cinemo 形态的清单里没有 0x5702，发送端因此根本不会发它
            if (!newProtocol) {
                expect(Iap2MessageIds.REQUEST_ACCESSORY_WIFI_CONFIGURATION)
            }
            // 迟到一条订阅请求（真实车机 bring-up 常见：0x5000 与 0x5703 相邻到达）。
            // 它必须被暂存而不是在 expectOrNull 里被反复重读——旧实现把非预期帧塞回
            // 「自己下一轮优先读取」的队列，同一帧无限循环（2026-10-18 日志刷屏根因）。
            send(Iap2MessageIds.START_NOW_PLAYING_UPDATES)
            // GM/Cinemo 形态：没有凭据可发（0x4301 才是唯一来源）
            if (!newProtocol) {
                send(
                    Iap2MessageIds.ACCESSORY_WIFI_CONFIGURATION,
                    Iap2Csm.string(1, "MockAP"),
                    Iap2Csm.string(2, "secret-passphrase"),
                    Iap2Csm.u8(3, 2),
                    Iap2Csm.u8(4, 36),
                )
            }

            // CarPlay 启动（问候已在 0xAA05 之后收过，此处不再重复期望）
            expect(Iap2MessageIds.CARPLAY_AVAILABILITY)
            if (!lateStartSession) {
                sendStartSession()
            }

            if (newProtocol && requireReauthentication) {
                // 首轮 0x4300 故意不回 0x4301：等发送端按「首次联网要重新认证」自己重开
                // 识别会话。窗口比 8s 略短，免得把重认证的第一帧（0x1d00）当越权帧吞掉。
                assertUndeclaredFramesCut(7_900)
                expect(Iap2MessageIds.START_IDENTIFICATION)
                send(Iap2MessageIds.IDENTIFICATION_INFORMATION, identificationBody)
                expect(Iap2MessageIds.IDENTIFICATION_ACCEPTED)
                expect(Iap2MessageIds.MFI_REQUEST_CERTIFICATE)
                send(Iap2MessageIds.MFI_CERTIFICATE, Iap2Csm.param(0, ByteArray(64) { it.toByte() }))
                expect(Iap2MessageIds.MFI_REQUEST_CHALLENGE)
                send(Iap2MessageIds.MFI_RESPONSE, Iap2Csm.param(0, ByteArray(70) { (it * 7).toByte() }))
                expect(Iap2MessageIds.MFI_AUTHENTICATION_SUCCEEDED)
                // 重认证完成后，发送端要重新走一遍问候再宣告 0x4300
                expectAll(
                    Iap2MessageIds.DEVICE_UUID_UPDATE,
                    Iap2MessageIds.DEVICE_TIME_UPDATE,
                    Iap2MessageIds.DEVICE_LANGUAGE_UPDATE,
                    Iap2MessageIds.DEVICE_INFORMATION_UPDATE,
                )
                expect(Iap2MessageIds.CARPLAY_AVAILABILITY)
                sendStartSession()
            } else if (newProtocol) {
                // 凯迪拉克的可收清单里没有 0x4E0D（无线可用）与 0x4E0E（传输标识）。
                // 2026-11-10 起新协议车机走严格模式：两条都按声明裁掉。
                // 判据见 assertUndeclaredFramesCut。
                // 窗口给够 8.6 秒（> 新协议 0x4301 的 8s 等待窗），期间把收到的帧都记下来，
                // 窗口过后再补发 0x4301——这样才真正落在「Phase 1 已结束、晚到补发」的时序上。
                if (releaseLateStartSession == null) {
                    assertUndeclaredFramesCut(8_600)
                } else {
                    check(releaseLateStartSession.await(5, TimeUnit.SECONDS)) { "Phase 1 did not complete" }
                }
                sendStartSession()
            } else {
                expect(Iap2MessageIds.DEVICE_TRANSPORT_IDENTIFIER)
                if (lateStartSession) {
                    // 车机打开 CarPlay 窗口后补发（Phase 1 早已结束）
                    Thread.sleep(150)
                    sendStartSession()
                }
            }
        }

        /**
         * 断言「车机没声明能收」的两条消息在新协议车机上一律**不发**。
         *
         * 来源是凯迪拉克 CT5（GM/Cinemo）的可收清单
         * `0x6801 0x4c01 0x4c04 0x5001 0x4e09 0x4e0a 0x4e0b 0x4e0c 0x4300`——
         * 其中没有 0x4E0D（无线可用）也没有 0x4E0E（传输标识）。
         *
         * 2026-11-10 定案（严格模式）：
         * - **0x4E0D 裁掉**：奥迪 MMI 3232（唯一完整连通过的那台）蓝牙清单 7 项里
         *   **有** 0x4e0d，所以裁掉对奥迪零影响；而 GM/Cinemo 三台（E2LB /
         *   BUICK_3138 / CT5）清单都没有，也全部在「ACK 完我们最后一帧」之后只剩心跳。
         *   旧的「照发」依据是「ACK 逐条都回了」，但链路层 ACK 只证明 CRC 通过。
         * - **0x4E0E 一起裁掉**：它同样不在清单里，且只在 Phase 1 结束/催问时发，
         *   裁掉不影响会话建立（0x4300 才是驱动 0x4301 的请求，属协议骨架，永不裁）。
         *
         * 老协议（[audiDeclarations] / 清单未到）**不裁**，仍照发——另一条分支的
         * `expect(DEVICE_TRANSPORT_IDENTIFIER)` 就是锁这一点。
         */
        private fun assertUndeclaredFramesCut(windowMillis: Long) {
            val deadlineAt = System.nanoTime() + windowMillis * 1_000_000L
            while (true) {
                val remaining = (deadlineAt - System.nanoTime()) / 1_000_000L
                if (remaining <= 0) break
                recvFrame(remaining) ?: continue
            }
            check(Iap2MessageIds.WIRELESS_CARPLAY_UPDATE !in seenUndeclared) {
                "新协议车机的可收清单里没有 0x4E0D，应当按声明裁掉，但实际发了"
            }
            check(Iap2MessageIds.DEVICE_TRANSPORT_IDENTIFIER !in seenUndeclared) {
                "新协议严格模式下 0x4E0E（传输标识）也应裁掉，但实际收到 " +
                    seenUndeclared.joinToString(" ") { "0x%04x".format(it) }
            }
        }

        private fun sendStartSession() {
            send(
                Iap2MessageIds.CARPLAY_START_SESSION,
                Iap2Csm.group(
                    1,
                    Iap2Csm.string(0, "MockAP"),
                    Iap2Csm.string(1, "secret-passphrase"),
                    Iap2Csm.u8(2, 36),
                    addressParam(3, "192.168.49.1", padTo = 17),
                    addressParam(3, "fd00::1", padTo = 47),
                    Iap2Csm.u8(4, 2),
                ),
                Iap2Csm.u32(2, 49152L),
                Iap2Csm.string(3, "mock-device-id"),
                Iap2Csm.string(4, "a".repeat(64) + "publickeyhex"),
                Iap2Csm.string(5, "560.20"),
            )
        }

        /** 地址参数：真实车机按定长 NUL 填充；默认（不填充）与之前行为一致。 */
        private fun addressParam(
            id: Int,
            value: String,
            padTo: Int,
        ): ByteArray {
            val raw = value.encodeToByteArray()
            if (!padAddresses) return Iap2Csm.param(id, raw + byteArrayOf(0))
            // 至少保留一个 NUL 结尾（CSM 字符串语义），其余补到固定宽度
            val width = maxOf(padTo, raw.size + 1)
            val padded = raw + ByteArray(width - raw.size)
            return Iap2Csm.param(id, padded)
        }

        private fun send(
            messageId: Int,
            vararg body: ByteArray,
        ) {
            val joined =
                when (body.size) {
                    0 -> ByteArray(0)
                    1 -> body[0]
                    else -> body.reduce { acc, bytes -> acc + bytes }
                }
            val frame = Iap2Csm.encode(messageId, joined)
            check(channel.sendControl(frame)) { "mock send failed" }
        }

        /**
         * 期望收到 [messageId]。
         *
         * 允许其间穿插「设备状态问候 / 传输标识 / 可用性」这类**可随时补发**的消息：
         * 2026-10-26 起问候紧跟 `0xAA05` 发送（上游 PR #17 的结论），而等待 0x4301
         * 期间还会周期性催问——两者都会打乱「严格一问一答」的脚本。这里改成
         * 「跳过非目标消息」并记数，跳太多仍然判定失败（防止真的抓错帧）。
         */
        private fun expect(messageId: Int): Iap2Csm.Frame {
            println("MOCK expect 0x${messageId.toString(16)}")
            // 已经收到过、只是当时还没轮到它看的目标帧：直接拿走
            stashed.firstOrNull { it.messageId == messageId }?.let {
                stashed.remove(it)
                println("MOCK got 0x${it.messageId.toString(16)}（暂存区）")
                return it
            }
            val deadlineAt = System.nanoTime() + 10_000_000_000L
            var skipped = 0
            while (System.nanoTime() < deadlineAt) {
                val frame =
                    recvFrame(10_000)
                        ?: error("mock timed out waiting 0x${messageId.toString(16)}")
                if (frame.messageId == messageId) {
                    println("MOCK got 0x${frame.messageId.toString(16)}")
                    return frame
                }
                if (frame.messageId in UNDECLARED_FOR_CADILLAC) seenUndeclared += frame.messageId
                // 0x5702/0x4300 可能先于 StartHID 应答到达（不再在 0x6800 上墙钟空等）：
                // 不能像其它帧那样丢掉，否则后面永远等不到它。
                if (frame.messageId == Iap2MessageIds.CARPLAY_AVAILABILITY ||
                    frame.messageId == Iap2MessageIds.REQUEST_ACCESSORY_WIFI_CONFIGURATION
                ) {
                    stashed += frame
                    continue
                }
                skipped++
                println("MOCK skip 0x${frame.messageId.toString(16)}（在等 0x${messageId.toString(16)}）")
                check(skipped <= 64) {
                    "mock 等 0x${messageId.toString(16)} 期间跳过了 $skipped 条消息——脚本可能已错位"
                }
            }
            error("mock timed out waiting 0x${messageId.toString(16)}")
        }

        /**
         * 期望收到 [messageIds] 里的每一条，**顺序不限**。
         *
         * 问候那 4 条的顺序是实现细节（真 iPhone / 参考实现是 UUID→时间→语言→名称，
         * 老实现是语言→名称→时间→UUID），脚本按固定顺序断言只会在换序时误报。
         */
        private fun expectAll(vararg messageIds: Int) {
            val remaining = messageIds.toMutableSet()
            val deadlineAt = System.nanoTime() + 10_000_000_000L
            var skipped = 0
            while (remaining.isNotEmpty() && System.nanoTime() < deadlineAt) {
                val frame =
                    recvFrame(10_000)
                        ?: error("mock timed out waiting ${remaining.joinToString { "0x%04x".format(it) }}")
                if (frame.messageId in remaining) {
                    remaining -= frame.messageId
                    println("MOCK got 0x${frame.messageId.toString(16)}")
                    continue
                }
                if (frame.messageId in UNDECLARED_FOR_CADILLAC) seenUndeclared += frame.messageId
                skipped++
                check(skipped <= 64) { "mock 等问候期间跳过了 $skipped 条消息——脚本可能已错位" }
            }
            check(remaining.isEmpty()) {
                "mock 没等到问候：" + remaining.joinToString(" ") { "0x%04x".format(it) }
            }
        }

        private fun recvFrame(timeoutMillis: Long): Iap2Csm.Frame? {
            pending.firstOrNull()?.let {
                pending.removeFirst()
                if (it.messageId in UNDECLARED_FOR_CADILLAC) seenUndeclared += it.messageId
                receivedIds += it.messageId
                noteDeviceName(it)
                return it
            }
            val bytes = channel.recvControl(timeoutMillis) ?: return null
            val frames = parser.offer(bytes)
            if (frames.isEmpty()) return null
            frames.forEachIndexed { index, frame -> if (index > 0) pending += frame }
            frames.first().let {
                if (it.messageId in UNDECLARED_FOR_CADILLAC) seenUndeclared += it.messageId
                receivedIds += it.messageId
                noteDeviceName(it)
            }
            return frames.first()
        }

        /** 记下 0x4E09 的报文体（CSM 参数头里有二进制长度，只取可打印字符）。 */
        private fun noteDeviceName(frame: Iap2Csm.Frame) {
            if (frame.messageId != Iap2MessageIds.DEVICE_INFORMATION_UPDATE) return
            val text = String(frame.body, Charsets.UTF_8).filter { it.code in 32..126 }
            if (text.isNotEmpty()) deviceNames += text
        }

        private companion object {
            /**
             * 凯迪拉克 CT5 可收清单里缺的两条（见 [assertUndeclaredFramesCut]）。
             *
             * 只用来「记录有没有出现」：新协议严格模式下两条都该被裁掉，
             * 出现任意一条都会让断言失败。
             */
            val UNDECLARED_FOR_CADILLAC =
                setOf(
                    Iap2MessageIds.WIRELESS_CARPLAY_UPDATE,
                    Iap2MessageIds.DEVICE_TRANSPORT_IDENTIFIER,
                )
        }
    }
}
