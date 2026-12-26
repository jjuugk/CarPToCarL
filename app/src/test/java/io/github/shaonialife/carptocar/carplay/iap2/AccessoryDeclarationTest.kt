package io.github.shaonialife.carptocar.carplay.iap2

import io.github.shaonialife.carptocar.protocol.ProtocolAudit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 车机 `0x1D01` 声明快照：跨链路合并、越权取证、宽松/严格两档裁剪。
 *
 * 这些断言锁的是真机结论，别「顺手推广」：
 *  - 宽松模式（老协议 / 清单未到）：清单只能证明「有」不能证明「没有」→ 普通消息越权照发；
 *  - 0xA100 / 0xFFF0 在任何模式下都按声明硬裁，且不关整条隧道；
 *  - 严格模式（新协议 [ReceiverProfile.WifiGen.NEW]）：清单之外一律不发，
 *    但协议骨架（识别/MFi/0x4300）永不裁——裁掉等于不连接。
 */
class AccessoryDeclarationTest {

    private val lines = mutableListOf<String>()

    @Before
    fun setUp() {
        AccessoryDeclaration.reset()
        ProtocolAudit.reset()
        lines.clear()
    }

    private fun note(
        id: Int,
        channel: String = "bt",
    ): Boolean = AccessoryDeclaration.noteSend(id, channel) { lines += it }

    private fun identification(
        receiveIds: Set<Int>?,
        sendIds: Set<Int>? = null,
        components: AccessoryDeclaration.Components = AccessoryDeclaration.Components(),
        source: String = "bt",
    ) = AccessoryDeclaration.onIdentification(sendIds, receiveIds, components, source)

    @Test
    fun noIdentificationMeansUnknownAndEverythingPasses() {
        assertNull(AccessoryDeclaration.declaresReceive(0xA100))
        assertNull(AccessoryDeclaration.acceptsRouteGuidance())
        assertTrue(note(0xA100))
        assertTrue(note(0xFFF0, "tunnel"))
        assertTrue(lines.isEmpty())
    }

    @Test
    fun ordinaryUndeclaredMessageStillGoesOut() {
        identification(setOf(0x4300, 0x4E09))
        assertTrue(note(0x4E0D))
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("仍照常发送"))
    }

    @Test
    fun declaredMessagePassesWithoutAnyLog() {
        identification(setOf(0x4300, 0xA100))
        assertTrue(note(0xA100))
        assertTrue(lines.isEmpty())
    }

    @Test
    fun mib3OnlyMessagesAreDroppedWhenNotDeclared() {
        identification(setOf(0x4300, 0x4E09, 0xFFFA))
        assertFalse(note(AccessoryDeclaration.MIB3_AUX_STATUS))
        assertFalse(note(AccessoryDeclaration.MIB3_GPRMC_STATUS, "tunnel"))
        assertEquals(2, lines.size)
        assertTrue(lines.all { it.contains("裁掉") })
    }

    @Test
    fun mib3OnlyMessagesAreKeptWhenDeclared() {
        identification(setOf(0xA100, 0xFFF0))
        assertTrue(note(0xA100))
        assertTrue(note(0xFFF0, "tunnel"))
        assertTrue(lines.isEmpty())
    }

    @Test
    fun emptyReceiveListIsDifferentFromMissingList() {
        identification(emptySet())
        assertFalse(AccessoryDeclaration.declaresReceive(0x4E09) ?: true)
        assertFalse(note(0xA100))
    }

    @Test
    fun twoLinksMergeTheirLists() {
        identification(setOf(0x4300), source = "bt")
        identification(setOf(0xA100), source = "tunnel")
        assertTrue(note(0x4300))
        assertTrue(note(0xA100))
        assertTrue(AccessoryDeclaration.describe().contains("来源=tunnel"))
    }

    @Test
    fun resetClearsEverythingIncludingDedup() {
        identification(setOf(0x4300))
        assertTrue(note(0x4E0D))
        assertEquals(1, lines.size)
        AccessoryDeclaration.reset()
        assertNull(AccessoryDeclaration.declaresReceive(0x4300))
        assertTrue(note(0xA100)) // 清单已清空：按未知放行，也不再被旧去重挡住
        assertEquals(1, lines.size)
    }

    @Test
    fun sameChannelAndIdIsLoggedOnlyOnce() {
        identification(setOf(0x4300))
        assertTrue(note(0x4E0D))
        assertTrue(note(0x4E0D))
        assertTrue(note(0x4E0D, "tunnel"))
        assertEquals(2, lines.size)
    }

    @Test
    fun routeGuidanceCapabilityFollowsTheReceiveList() {
        identification(setOf(0x5200, 0x5201))
        assertEquals(true, AccessoryDeclaration.acceptsRouteGuidance())
        identification(setOf(0x4300))
        // 并集语义：同轮另一条链路补进来的声明不会被覆盖掉
        assertEquals(true, AccessoryDeclaration.acceptsRouteGuidance())
        AccessoryDeclaration.reset()
        identification(setOf(0x4300))
        assertEquals(false, AccessoryDeclaration.acceptsRouteGuidance())
    }

    @Test
    fun parseComponentsReadsLanguageWirelessAndNavigationButNotEa() {
        val body =
            Iap2Csm.string(12, "zh-CN") +
                Iap2Csm.string(13, "zh") +
                Iap2Csm.string(13, "en") +
                Iap2Csm.param(24, Iap2Csm.u8(0, 3) + Iap2Csm.string(1, "WirelessCarPlay")) +
                Iap2Csm.param(30, Iap2Csm.u8(0, 7) + Iap2Csm.string(1, "HUD")) +
                // 参数 10 = EA 协议组：按需求不解析，出现也不该影响其它字段
                Iap2Csm.param(10, Iap2Csm.u8(0, 1) + Iap2Csm.string(1, "com.apple.external"))
        val c = AccessoryDeclaration.parseComponents(body)
        assertEquals("zh-CN", c.currentLanguage)
        assertEquals(listOf("zh", "en"), c.supportedLanguages)
        assertTrue(c.wirelessCarPlayDeclared)
        assertEquals(listOf("WirelessCarPlay"), c.wirelessCarPlayNames)
        assertTrue(c.navigationDisplayDeclared)
        assertEquals(listOf("HUD"), c.navigationDisplayNames)
        assertFalse(c.isEmpty)
    }

    @Test
    fun deviceLanguageUsesIso639OneCodeWhenDeclared() {
        assertEquals("zh", AccessoryDeclaration.normalizeIso639("zh-CN"))
        assertEquals("en", AccessoryDeclaration.normalizeIso639("en_US"))
        assertNull(AccessoryDeclaration.normalizeIso639("???"))
        assertEquals("zh-CN", AccessoryDeclaration.deviceLanguage("zh-CN")) // 无声明 → 兜底不动
        val c = AccessoryDeclaration.Components(currentLanguage = "de_DE")
        identification(setOf(0x4300), components = c)
        assertEquals("de", AccessoryDeclaration.deviceLanguage("zh-CN"))
    }

    // ---- 严格模式（新协议车机）：清单之外不发 ----

    /** 别克 BUICK_3138 / 凯迪拉克 CT5 的 9 项可收清单（2026-11-10 日志原文）。 */
    private val gmReceiveList =
        setOf(0x6801, 0x4C01, 0x4C04, 0x5001, 0x4E09, 0x4E0A, 0x4E0B, 0x4E0C, 0x4300)

    @Test
    fun strictModeCutsUndeclaredWirelessMessages() {
        identification(gmReceiveList)
        AccessoryDeclaration.setStrictDeclaredOnly(true)
        assertFalse(note(0x4E0D))
        assertFalse(note(0x4E0E))
        assertFalse(note(0x4E0E, "tunnel"))
        assertFalse(AccessoryDeclaration.wouldSend(0x4E0E))
        assertTrue(
            "严格模式的日志必须点名是哪一档裁的：" + lines.joinToString(" | "),
            lines.first().contains("新协议严格模式"),
        )
    }

    @Test
    fun strictModeKeepsDeclaredMessagesSilently() {
        identification(gmReceiveList)
        AccessoryDeclaration.setStrictDeclaredOnly(true)
        assertTrue(note(0x4E09))
        assertTrue(note(0x4E0C))
        assertTrue(note(0x4300))
        assertTrue(lines.isEmpty())
    }

    @Test
    fun protocolSkeletonSurvivesStrictMode() {
        identification(gmReceiveList)
        AccessoryDeclaration.setStrictDeclaredOnly(true)
        // 车机清单里没有这四条，但它们是会话下限：裁掉就永远连不上
        assertTrue(note(0x1D02))
        assertTrue(note(0xAA00))
        assertTrue(note(0xAA02))
        assertTrue(note(0xAA05))
        assertEquals(4, lines.size)
        assertTrue(lines.all { it.contains("协议骨架") })
    }

    @Test
    fun looseModeKeepsSendingUndeclaredMessages() {
        identification(gmReceiveList)
        // 不设严格模式 = 老协议/未知代际的既有行为，必须逐字节保持
        assertTrue(note(0x4E0D))
        assertTrue(note(0x4E0E))
        assertTrue(lines.all { it.contains("仍照常发送") })
    }

    @Test
    fun resetClearsStrictMode() {
        identification(gmReceiveList)
        AccessoryDeclaration.setStrictDeclaredOnly(true)
        assertTrue(AccessoryDeclaration.isStrictDeclaredOnly)
        AccessoryDeclaration.reset()
        assertFalse(AccessoryDeclaration.isStrictDeclaredOnly)
        identification(gmReceiveList)
        assertTrue(note(0x4E0D))
    }

    @Test
    fun parseGuidanceLimitsReadsPerComponentTextCaps() {
        // 参数30 组：field0=u16 组件ID(42)，field2=当前道路上限 30，field4=下条路 40，
        // field5=文案 60，field6=路口槽位 2，field8=车道组容量 0（明确不收车道）。
        val group =
            Iap2Csm.u16(0, 42) +
                Iap2Csm.u16(2, 30) +
                Iap2Csm.u16(4, 40) +
                Iap2Csm.u16(5, 60) +
                Iap2Csm.u16(6, 2) +
                Iap2Csm.u16(8, 0)
        val c = AccessoryDeclaration.parseComponents(Iap2Csm.param(30, group))
        val limits = c.guidanceLimits[42]
        assertNotNull(limits)
        assertEquals(30, limits!!.currentRoad)
        assertEquals(40, limits.nextRoad)
        assertEquals(60, limits.instruction)
        assertEquals(2, limits.maneuverCapacity)
        assertEquals(0, limits.laneGuidanceCapacity)
    }

    @Test
    fun parseGuidanceLimitsIgnoresMalformedAndDuplicateGroups() {
        // field0 只有 1 字节 → 不是合法 u16 组件ID，整组跳过
        val badId = Iap2Csm.param(30, Iap2Csm.u8(0, 7) + Iap2Csm.u16(2, 30))
        assertTrue(AccessoryDeclaration.parseComponents(badId).guidanceLimits.isEmpty())

        // 同一组件重复声明 → 丢弃（无法判断哪个是真的）
        val dup =
            Iap2Csm.param(30, Iap2Csm.u16(0, 42) + Iap2Csm.u16(2, 30)) +
                Iap2Csm.param(30, Iap2Csm.u16(0, 42) + Iap2Csm.u16(2, 50))
        assertTrue(AccessoryDeclaration.parseComponents(dup).guidanceLimits.isEmpty())

        // 参数30 只带名字（field0=1字节）时，不产生 limits（旧行为）
        val nameOnly = Iap2Csm.param(30, Iap2Csm.u8(0, 7) + Iap2Csm.string(1, "HUD"))
        assertTrue(AccessoryDeclaration.parseComponents(nameOnly).guidanceLimits.isEmpty())
    }
    // ---- 别克 E5（B233）0x4E0D 问候豁免 ----

    @Test
    fun buickE5ExemptLetsUndeclaredWirelessUpdateThroughStrictMode() {
        identification(gmReceiveList)
        AccessoryDeclaration.setStrictDeclaredOnly(true)
        AccessoryDeclaration.buickE5WirelessExempt = true
        assertTrue(note(0x4E0D))
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("别克 B233 问候豁免"))
        // 豁免只管 0x4E0D：同轮 0x4E0E 仍按严格模式裁掉
        assertFalse(note(0x4E0E))
        assertEquals(2, lines.size)
        // 第二次 0x4E0D 走去重，不重复刷日志
        assertTrue(note(0x4E0D))
        assertEquals(2, lines.size)
    }

    @Test
    fun buickE5ExemptIsClearedByReset() {
        identification(gmReceiveList)
        AccessoryDeclaration.setStrictDeclaredOnly(true)
        AccessoryDeclaration.buickE5WirelessExempt = true
        AccessoryDeclaration.reset()
        identification(gmReceiveList)
        AccessoryDeclaration.setStrictDeclaredOnly(true)
        assertFalse(AccessoryDeclaration.buickE5WirelessExempt)
        assertFalse(note(0x4E0D))
    }
}
