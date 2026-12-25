package io.github.shaonialife.carptocar.carplay.iap2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0x00B0~0x00B4 OOB 蓝牙配对的 iAP2 规格 TLV 与声明门控测试。 */
class Iap2OobBtPairingTest {

    @Test
    fun messageIdsAndCatalogNamesMatchIap2Spec() {
        assertEquals(0x00B0, Iap2MessageIds.START_OOB_BT_PAIRING)
        assertEquals(0x00B1, Iap2MessageIds.OOB_BT_PAIRING_ACCESSORY_INFORMATION)
        assertEquals(0x00B2, Iap2MessageIds.OOB_BT_PAIRING_LINK_KEY_INFORMATION)
        assertEquals(0x00B3, Iap2MessageIds.OOB_BT_PAIRING_COMPLETION_INFORMATION)
        assertEquals(0x00B4, Iap2MessageIds.STOP_OOB_BT_PAIRING)
        assertEquals("StartOOBBTPairing", Iap2MessageIds.nameOf(0x00B0))
        assertEquals("OOBBTPairingAccessoryInformation", Iap2MessageIds.nameOf(0x00B1))
        assertEquals("OOBBTPairingLinkKeyInformation", Iap2MessageIds.nameOf(0x00B2))
        assertEquals("OOBBTPairingCompletionInformation", Iap2MessageIds.nameOf(0x00B3))
        assertEquals("StopOOBBTPairing", Iap2MessageIds.nameOf(0x00B4))
    }

    @Test
    fun shouldOfferOnlyWhenAccessoryDeclaresBothSides() {
        assertTrue(
            Iap2OobBtPairing.shouldOffer(
                canReceive = setOf(0x00B0, 0x00B2, 0x00B4),
                canSend = setOf(0x00B1, 0x00B3),
            ),
        )
        // 缺 0x00B0/0x00B2 可收
        assertFalse(Iap2OobBtPairing.shouldOffer(emptySet(), setOf(0x00B1, 0x00B3)))
        // 缺 0x00B1/0x00B3 会发
        assertFalse(Iap2OobBtPairing.shouldOffer(setOf(0x00B0), emptySet()))
        // 只有 0x00B3（无 0x00B1）也足够发起
        assertTrue(Iap2OobBtPairing.shouldOffer(setOf(0x00B0), setOf(0x00B3)))
    }

    @Test
    fun parseAccessoryInformationStrict() {
        val body = Iap2Csm.u16(0, 0x0003) + Iap2Csm.u32(1, 0x000A0CL)
        val info = Iap2OobBtPairing.parseAccessoryInformation(body)
        assertEquals(3, info?.bluetoothTransportComponentId)
        assertEquals(0x000A0CL, info?.deviceClass)

        // 缺参 1
        assertNull(Iap2OobBtPairing.parseAccessoryInformation(Iap2Csm.u16(0, 3)))
        // 参 0 长度错误
        assertNull(
            Iap2OobBtPairing.parseAccessoryInformation(
                Iap2Csm.param(0, byteArrayOf(3)) + Iap2Csm.u32(1, 0x000A0CL),
            ),
        )
        // 尾部脏字节（TLV 未完整覆盖）
        assertNull(Iap2OobBtPairing.parseAccessoryInformation(body + byteArrayOf(0x00)))
    }

    @Test
    fun encodeLinkKeyInformationExactWireLayout() {
        val linkKey = ByteArray(16) { it.toByte() }
        val mac = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte())
        val body = Iap2OobBtPairing.encodeLinkKeyInformation(linkKey, mac)
        assertEquals(4 + 16 + 4 + 6, body?.size)
        val params = Iap2Csm.parseParams(body!!)
        assertEquals(2, params.size)
        assertEquals(0, params[0].id)
        assertArrayEquals(linkKey, params[0].value)
        assertEquals(1, params[1].id)
        assertArrayEquals(mac, params[1].value)

        assertNull(Iap2OobBtPairing.encodeLinkKeyInformation(ByteArray(15), mac))
        assertNull(Iap2OobBtPairing.encodeLinkKeyInformation(linkKey, ByteArray(5)))
    }

    @Test
    fun parseCompletionInformationAndDescribeResult() {
        assertEquals(0, Iap2OobBtPairing.parseCompletionInformation(Iap2Csm.u8(0, 0)))
        assertEquals(1, Iap2OobBtPairing.parseCompletionInformation(Iap2Csm.u8(0, 1)))
        assertEquals(7, Iap2OobBtPairing.parseCompletionInformation(Iap2Csm.u8(0, 7)))
        assertNull(Iap2OobBtPairing.parseCompletionInformation(ByteArray(0)))
        assertNull(Iap2OobBtPairing.parseCompletionInformation(Iap2Csm.u16(0, 0)))
        assertEquals("Success", Iap2OobBtPairing.describeResult(0))
        assertEquals("Cancelled", Iap2OobBtPairing.describeResult(1))
        assertEquals("Error(9)", Iap2OobBtPairing.describeResult(9))
    }

    @Test
    fun parseMacBytesAcceptsCommonFormats() {
        val expected = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte())
        assertArrayEquals(expected, Iap2OobBtPairing.parseMacBytes("AA:BB:CC:DD:EE:FF"))
        assertArrayEquals(expected, Iap2OobBtPairing.parseMacBytes("aa-bb-cc-dd-ee-ff"))
        assertArrayEquals(expected, Iap2OobBtPairing.parseMacBytes("aabbccddeeff"))
        assertNull(Iap2OobBtPairing.parseMacBytes("AA:BB:CC:DD:EE"))
        assertNull(Iap2OobBtPairing.parseMacBytes("02:00:00:00:00:0G"))
    }

    @Test
    fun parseAccessoryBtAddressFromIdentificationTransportComponent() {
        // iAP2 规格：0x1D01 参 17 = BluetoothTransportComponent，
        // 子参 0=u16 componentId，子参 3=6 字节车机 BT MAC。
        val group3 =
            Iap2Csm.group(
                17,
                Iap2Csm.u16(0, 3),
                Iap2Csm.string(1, "CinemoBTComponent"),
                Iap2Csm.u8(2, 1),
                Iap2Csm.param(3, byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)),
            )
        val group4 =
            Iap2Csm.group(
                17,
                Iap2Csm.u16(0, 4),
                Iap2Csm.string(1, "SecondaryBT"),
                Iap2Csm.u8(2, 1),
                Iap2Csm.param(3, byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte())),
            )
        val identification = group3 + group4
        assertEquals("11:22:33:44:55:66", Iap2OobBtPairing.parseAccessoryBtAddress(identification, 3))
        assertEquals("AA:BB:CC:DD:EE:FF", Iap2OobBtPairing.parseAccessoryBtAddress(identification, 4))
        assertNull(Iap2OobBtPairing.parseAccessoryBtAddress(identification, 9))
    }

    @Test
    fun bluedroidProviderParsesOnlyMatchingSectionLinkKey() {
        val conf = """
            [00:11:22:33:44:55]
            Name=OtherPhone
            LinkKey=000102030405060708090A0B0C0D0E0F

            [AA:BB:CC:DD:EE:FF]
            Name=MockCarPlay
            LinkKey=00112233445566778899AABBCCDDEEFF
        """.trimIndent()
        val provider = Iap2OobBtPairing.BluedroidLinkKeyProvider { conf }
        val key = provider.linkKeyFor("aa-bb-cc-dd-ee-ff")
        assertEquals(16, key?.size)
        assertEquals(0x00, key!![0].toInt() and 0xFF)
        assertEquals(0xFF, key[15].toInt() and 0xFF)
        assertNull(provider.linkKeyFor("11:22:33:44:55:66"))
        assertNull(provider.linkKeyFor(null))
    }
}
