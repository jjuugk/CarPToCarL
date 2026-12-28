package io.github.shaonialife.carptocar.bt

import io.github.shaonialife.carptocar.carplay.iap2.AudiPpcSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 奥迪 PPC 识别 + 蓝牙 iAP2 起步形态门控（1.3.27 全局 responderStart 回退后）。
 *
 * 0x1D01 原始体直接取自 2026-12-28 实车日志 `Audi_MMI_5247`（E³ 1.2 / TQ3C），
 * 保证识别判据对着真车字节有效，且不会误伤老 MIB3 / 其他车机。
 */
class AudiPpcGateTest {

    @Test
    fun `真实奥迪PPC的0x1D01原始体能识别出平台与SoC`() {
        val ids = AudiPpcSignature.fromIdentificationBody(hex(PPC_1D01_BODY_HEX))
        assertEquals("Audi_MMI_5247", ids.name)
        assertEquals("Harman Becker Automotive System Kft.", ids.manufacturer)
        assertEquals("JTH076020326359105F9", ids.serial)
        assertEquals(
            "AUDI/hcp3_e3_1_2/hcp3_vm:13/TQ3C.230901.001.B1/547:user/release-keys",
            ids.fingerprint,
        )
        assertEquals("exynosauto9", ids.soc)
        assertTrue("实车 PPC 必须命中", AudiPpcSignature.matches(ids))
        assertTrue(
            "PROFILE 依据应可读",
            AudiPpcSignature.describe(ids).contains("hcp3_e3_1_2"),
        )
    }

    @Test
    fun `老MIB3与其他品牌不误命中PPC`() {
        assertFalse(
            AudiPpcSignature.matches(
                AudiPpcSignature.Ids(
                    name = "Audi_MMI_8349",
                    fingerprint = "AUDI/mib3_e3/hcp3_vm:9/...",
                    soc = "msm8996au",
                ),
            ),
        )
        assertFalse(
            AudiPpcSignature.matches(
                AudiPpcSignature.Ids(
                    name = "Audi_MMI_0000",
                    fingerprint = "audi/delphi/mib3:...",
                    soc = "unknown",
                ),
            ),
        )
        assertFalse(
            AudiPpcSignature.matches(
                AudiPpcSignature.Ids(
                    name = "BUICK_3138",
                    fingerprint = "AUDI/hcp3_e3_1_2/hcp3_vm:13/TQ3C...",
                    soc = "exynosauto9",
                ),
            ),
        )
        assertFalse(
            "只有蓝牙名像奥迪、无平台特征时不能猜",
            AudiPpcSignature.matches(AudiPpcSignature.Ids(name = "Audi_MMI_5247")),
        )
    }

    @Test
    fun `AirPlay info字段也能提前识别PPC`() {
        val ids =
            AudiPpcSignature.fromInfoMap(
                mapOf(
                    "name" to "CarPlay",
                    "oemIconLabel" to "Audi",
                    "manufacturer" to "Harman Becker Automotive System Kft.",
                    "firmwareRevision" to "AUDI/hcp3_e3_1_2/hcp3_vm:13/TQ3C.230901.001.B1/547:user/release-keys",
                    "hardwareRevision" to "exynosauto9",
                    "bluetoothIDs" to listOf("20:58:43:77:44:C1"),
                ),
            )
        assertTrue(AudiPpcSignature.matches(ids))
    }

    @Test
    fun `默认按原版发起方起步，仅识别到PPC才响应方起步`() {
        val unknown = Iap2ResponderGate.Policy.decide(listOf(Iap2ResponderGate.State()))
        assertFalse("非 PPC 必须先按原版起步", unknown.responderStart)
        assertEquals(0, unknown.failures)
        assertNotNull(unknown.reason)

        val ppc = Iap2ResponderGate.Policy.decide(listOf(Iap2ResponderGate.State(ppc = true)))
        assertTrue("识别到 PPC 才直接走响应方起步", ppc.responderStart)
        assertTrue(ppc.reason.contains("PPC"))
    }

    @Test
    fun `原版连续失败四次仍按原版，第五次起兜底切响应方并粘住`() {
        var state = Iap2ResponderGate.State()
        repeat(4) {
            state = Iap2ResponderGate.Policy.afterSession(state, responderStart = false, linkEstablished = false)
            assertFalse("第 ${it + 1} 次失败仍应保持原版", Iap2ResponderGate.Policy.decide(listOf(state)).responderStart)
        }
        state = Iap2ResponderGate.Policy.afterSession(state, responderStart = false, linkEstablished = false)
        val decision = Iap2ResponderGate.Policy.decide(listOf(state))
        assertTrue("第 5 次失败应兜底切响应方", decision.responderStart)
        assertTrue(decision.reason.contains("连续失败 5 次"))

        // 兜底后即使偶发成功也不退回原版（「才继续直接发」）
        val afterSuccess = Iap2ResponderGate.Policy.afterSession(state, responderStart = true, linkEstablished = true)
        assertTrue(Iap2ResponderGate.Policy.decide(listOf(afterSuccess)).responderStart)
    }

    @Test
    fun `原版成功清零失败计数，响应方轮次不计入原版失败`() {
        var state = Iap2ResponderGate.Policy.afterSession(Iap2ResponderGate.State(), false, false)
        assertEquals(1, state.failures)
        state = Iap2ResponderGate.Policy.afterSession(state, responderStart = true, linkEstablished = false)
        assertEquals("响应方轮次失败不能算原版失败", 1, state.failures)
        state = Iap2ResponderGate.Policy.afterSession(state, responderStart = false, linkEstablished = true)
        assertEquals("原版链路建起来应清零", 0, state.failures)
        assertFalse(Iap2ResponderGate.Policy.decide(listOf(state)).responderStart)
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }

    private companion object {
        // 2026-12-28 20:08:48.595 实车 0x1D01 原始体（Audi_MMI_5247 / PPC E³ 1.2）
        const val PPC_1D01_BODY_HEX =
            "00120000417564695f4d4d495f3532343700000800014d4d4900002900024861726d616e204265636b6572204175746f6d6f746976652053797374656d204b66742e" +
                "00001900034a544830373630323033323633353931303546390000490004415544492f686370335f65335f315f322f686370335f766d3a31332f545133432e3233303930312e3030312e42312f3534373a757365722f72656c656173652d6b657973" +
                "00001000056578796e6f736175746f390000240006aa06680068026803ea035000500250034c004c024c034c054c074c084c094301001800074e094e0a4e0c6801ea00ea0150014c014c044300" +
                "0005000800000600090000003c000a0005000000002a000164652e617564692e636172706c61792e6175746f6d616b65722e696170322e6d79617564690000050002000004000400" +
                "3d000a0005000001002b0001636f6d2e617564692e636172706c61792e6175746f6d616b65722e696170322e6d79617564690000050002000004000400" +
                "33000a00050000020021000164652e617564692e636172706c61792e6175746f6d616b65722e70610000050002000004000400" +
                "34000a000500000300220001636f6d2e617564692e636172706c61792e6175746f6d616b65722e70610000050002000004000400" +
                "36000a00050000040024000164652e617564692e636172706c61792e6175746f6d616b65722e73746167650000050002000004000400" +
                "37000a000500000500250001636f6d2e617564692e636172706c61792e6175746f6d616b65722e73746167650000050002000004000400" +
                "33000a00050000060021000164652e617564692e636172706c61792e6175746f6d616b65722e63730000050002000004000400" +
                "34000a000500000700220001636f6d2e617564692e636172706c61792e6175746f6d616b65722e63730000050002000004000400" +
                "35000a00050000080023000164652e617564692e636172706c61792e6175746f6d616b65722e617070730000050002000004000400" +
                "36000a000500000900240001636f6d2e617564692e636172706c61792e6175746f6d616b65722e617070730000050002000004000400" +
                "2e000a000500000a00200001746563686e6f6c6f67792e6361726961642e6361723270686f6e650000050002000007000c7a68000007000d6465000007000d656e000007000d6672000007000d6974000007000d6573000007000d7074000007000d6e6c000007000d7275000007000d6373000007000d706c000007000d7376000007000d7472000007000d6875000007000d6e62000007000d6461000007000d6669000007000d656c000007000d726f000007000d736c000007000d756b000007000d736b000007000d7372000007000d6273000007000d6872000007000d6172000007000d7a68000007000d6a61000007000d6b6f000007000d6d73" +
                "00002a001000060000123400130001486f7374205472616e73706f72740000040002000500030100040004" +
                "00260011000600001235000e0001426c7565746f6f74680000040002000a00032058437744c1" +
                "00260012000600001238001700014d6564696152656d6f7465436f6e74726f6c0000050002010032" +
                "00140006000012370011000156656869636c6520496e666f00000500020000" +
                "120006417564695f4d4d495f35323437" +
                "00001e0018000600001236000c0001636172706c617900000400020004000400" +
                "1500226331636165663437313133353464353400"
    }
}
