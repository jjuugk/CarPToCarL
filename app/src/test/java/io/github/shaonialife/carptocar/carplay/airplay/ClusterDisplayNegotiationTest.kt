package io.github.shaonialife.carptocar.carplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 仪表 type111 协商协议层回归（2026-12-22 借鉴 hypercar 的 cluster_screen.rs）。
 *
 * 只测解析与诊断：不改推流、不取图。
 */
class ClusterDisplayNegotiationTest {

    @Test
    fun parseMapOptionsReadsInstrumentUrls() {
        assertEquals(0, ClusterDisplayNegotiation.parseMapOptions(ClusterDisplayNegotiation.INSTRUMENT_ROOT))
        assertEquals(0, ClusterDisplayNegotiation.parseMapOptions(ClusterDisplayNegotiation.MAP_URL))
        // 非地图 scheme 一律 null（不猜）
        assertNull(ClusterDisplayNegotiation.parseMapOptions("maps:/car/instrumentcluster/instructioncard"))
        assertNull(ClusterDisplayNegotiation.parseMapOptions("https://example.com/map"))
    }

    @Test
    fun parseMapOptionsReadsEtaCompassSpeedLimitAndPresentation() {
        val options =
            ClusterDisplayNegotiation.parseMapOptions(
                "${ClusterDisplayNegotiation.MAP_URL}?showCompass=1&showETA=yes&showSpeedLimit=0",
            )
        assertNotNull(options)
        assertEquals(
            ClusterDisplayNegotiation.OPT_COMPASS or
                ClusterDisplayNegotiation.OPT_ETA_VISIBLE or
                ClusterDisplayNegotiation.OPT_SPEED_LIMIT_HIDDEN,
            options!!,
        )
        // user 按允许处理（与 hypercar 一致）
        assertEquals(
            ClusterDisplayNegotiation.OPT_ETA_VISIBLE,
            ClusterDisplayNegotiation.parseMapOptions("${ClusterDisplayNegotiation.MAP_URL}?showETA=user"),
        )
        // mapsPresentation=map 才是地图页；card 不算
        assertEquals(
            ClusterDisplayNegotiation.OPT_PRESENTATION,
            ClusterDisplayNegotiation.parseMapOptions("${ClusterDisplayNegotiation.MAP_URL}?mapsPresentation=map"),
        )
        assertNull(ClusterDisplayNegotiation.parseMapOptions("${ClusterDisplayNegotiation.MAP_URL}?mapsPresentation=card"))
    }

    @Test
    fun parseMapOptionsRejectsDuplicatesEncodedKeysAndControlChars() {
        // 重复键必须拒绝（防绕过）
        assertNull(ClusterDisplayNegotiation.parseMapOptions("${ClusterDisplayNegotiation.MAP_URL}?showETA=1&showETA=0"))
        // 编码键名必须拒绝（不能绕过重复检查）
        assertNull(ClusterDisplayNegotiation.parseMapOptions("${ClusterDisplayNegotiation.MAP_URL}?%73howETA=1"))
        // 控制字符 / 片段符必须拒绝
        assertNull(ClusterDisplayNegotiation.parseMapOptions("${ClusterDisplayNegotiation.MAP_URL}?showETA=1#frag"))
        assertNull(ClusterDisplayNegotiation.parseMapOptions("${ClusterDisplayNegotiation.MAP_URL}?showETA=1\u0001"))
        // 扩展键容忍，且不进选项位
        val withExtension = ClusterDisplayNegotiation.parseMapOptions("${ClusterDisplayNegotiation.MAP_URL}?maneuverLayout=compact")
        assertEquals(0, withExtension)
    }

    @Test
    fun parseSelectionHandlesShowAndStopUI() {
        val show =
            ClusterDisplayNegotiation.parseSelection(
                mapOf(
                    "type" to "showUI",
                    "displayUUID" to "dd44b566-fa53-4893-b573-b6344b262958",
                    "url" to "${ClusterDisplayNegotiation.MAP_URL}?showETA=1",
                ),
            )
        assertNotNull(show)
        assertEquals("showUI", show!!.command)
        assertEquals("dd44b566-fa53-4893-b573-b6344b262958", show.displayUuid)
        assertEquals(ClusterDisplayNegotiation.MAP_URL, show.mapPath)
        assertTrue(show.isMap)

        val stop =
            ClusterDisplayNegotiation.parseSelection(
                mapOf("type" to "stopUI", "displayUUID" to "dd44b566-fa53-4893-b573-b6344b262958"),
            )
        assertNotNull(stop)
        assertEquals("stopUI", stop!!.command)
        assertFalse(stop.isMap)
        assertNull(stop.mapOptions)
    }

    @Test
    fun parseSelectionReadsNestedParamsAndRejectsConflictingUrls() {
        // params 内嵌 url/displayUUID
        val nested =
            ClusterDisplayNegotiation.parseSelection(
                mapOf(
                    "type" to "showUI",
                    "params" to
                        mapOf(
                            "displayUUID" to "b7e6c5a0-2222-4000-8000-000000000002",
                            "url" to ClusterDisplayNegotiation.INSTRUMENT_ROOT,
                        ),
                ),
            )
        assertNotNull(nested)
        assertEquals(ClusterDisplayNegotiation.INSTRUMENT_ROOT, nested!!.mapPath)

        // 顶层与 params 的 url 不一致 → 整帧丢弃
        val conflict =
            ClusterDisplayNegotiation.parseSelection(
                mapOf(
                    "type" to "showUI",
                    "url" to ClusterDisplayNegotiation.MAP_URL,
                    "params" to mapOf("url" to ClusterDisplayNegotiation.INSTRUMENT_ROOT),
                ),
            )
        assertNull(conflict)
    }

    @Test
    fun parseSelectionIgnoresUnrelatedCommands() {
        assertNull(ClusterDisplayNegotiation.parseSelection(mapOf("type" to "hidSendReport")))
        assertNull(ClusterDisplayNegotiation.parseSelection(emptyMap<String, Any>()))
    }

    @Test
    fun usableClusterUuidRequiresUniqueNonNullUuid() {
        val screens =
            listOf(
                CarDisplayGeometry.Screen(0, 1920, 720, 110, "main-uuid", 60, null, null, "widthPixels", "heightPixels"),
                CarDisplayGeometry.Screen(1, 1280, 480, 111, "cluster-uuid", 30, null, null, "widthPixels", "heightPixels"),
            )
        assertTrue(ClusterDisplayNegotiation.usableClusterUuid(screens, "cluster-uuid"))
        assertFalse(ClusterDisplayNegotiation.usableClusterUuid(screens, "00000000-0000-0000-0000-000000000000"))
        assertFalse(ClusterDisplayNegotiation.usableClusterUuid(screens, "not-exist"))
        assertFalse(ClusterDisplayNegotiation.usableClusterUuid(screens, null))
    }
}
