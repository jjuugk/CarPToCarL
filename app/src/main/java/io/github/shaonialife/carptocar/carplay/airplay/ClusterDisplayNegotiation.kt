package io.github.shaonialife.carptocar.carplay.airplay

import java.util.Locale

/**
 * 仪表/副屏（AirPlay `type=111`）协商协议层——2026-12-22 借鉴 `fw867/hypercar`
 * 的 `cluster_screen.rs`：`showUI`/`stopUI` 事件解析、`initialURL` 地图页判定、
 * 车机显示的地图选项（ETA/指南针/限速）解析。
 *
 * ## 边界（重要，别越界）
 *
 * 只做**协议解析与诊断**，不改推流行为：
 * - 我们是「原样镜像主画面」到副屏，车机何时 showUI 由车机自己的 HMI 决定；
 *   我们不因 showUI/stopUI 开始/停止推流——那会改变已通车型行为。
 * - 不引入 Shizuku 取高德窗口、不做 viewAreas 安全区布局（那些属于「取图」链路）。
 *
 * 价值在于补齐排查证据：车机在 type111 屏发出 `showUI(url=maps:/car/instrumentcluster/map?...)`
 * 就证明它认了这块屏、且切到了地图页——正是「连上了没画面」最缺的一刀。
 *
 * ## 与 hypercar 的行为对齐
 *
 * - 地图路径只认 [INSTRUMENT_ROOT] 与 [MAP_URL]（不猜别的 scheme）；
 * - query 容忍未知扩展键（厂商 layout 提示），但**拒绝重复键、编码键名、控制字符**，
 *   防止绕过 ETA 等选项的重复校验；
 * - `mapsPresentation` 只接受 map / anycontent——选卡片内容不算地图页；
 * - `showCompass`/`showETA`/`showSpeedLimit` 的 yes/no/1/0/user 语义与 hypercar 一致
 *   （user 按「允许」处理）；
 * - 日志只记选项掩码与规范化 URL，**不回显厂商扩展键/值**（脱敏红线）。
 */
internal object ClusterDisplayNegotiation {
    const val INSTRUMENT_ROOT = "maps:/car/instrumentcluster"
    const val MAP_URL = "maps:/car/instrumentcluster/map"

    /** 显示类型：110 主屏 / 111 仪表副屏。 */
    const val TYPE_MAIN = 110
    const val TYPE_CLUSTER = 111

    /** 地图选项位（与 hypercar `map_url_options` 的 flag 语义一致）。 */
    const val OPT_COMPASS = 1
    const val OPT_ETA_VISIBLE = 2
    const val OPT_ETA_HIDDEN = 4
    const val OPT_SPEED_LIMIT_HIDDEN = 8
    const val OPT_PRESENTATION = 16

    /** showUI/stopUI 事件解析结果。 */
    data class Selection(
        val command: String,
        val displayUuid: String?,
        val url: String?,
        /** 地图选项掩码；非地图 URL 或 stopUI 为 null。 */
        val mapOptions: Int?,
        /** 规范化后的地图路径（只含 INSTRUMENT_ROOT/MAP_URL），用于日志；非地图为 null。 */
        val mapPath: String?,
    ) {
        val isMap: Boolean get() = mapOptions != null
    }

    /**
     * 解析事件通道里的一帧 showUI/stopUI。返回 null = 不是可识别的仪表选择事件。
     *
     * 输入是车机 plist 命令字典：`type` = showUI/stopUI，`displayUUID`（或嵌套在
     * params 里）= 目标屏，`url`（或 params.url）= 选择的内容。两层 url 不一致时整帧丢弃
     * （与 hypercar `Selection::parse` 同纪律）。
     */
    fun parseSelection(command: Map<*, *>): Selection? {
        val name =
            command["type"]?.toString()?.lowercase(Locale.ROOT)
                ?: return null
        if (name != "showui" && name != "stopui") return null
        val params = command["params"] as? Map<*, *>
        val uuid =
            command["displayUUID"]?.toString()
                ?: command["displayUuid"]?.toString()
                ?: params?.get("displayUUID")?.toString()
        // 两层 url：顶层与 params 内；一致的才算数。
        val topUrl = command["url"]?.toString()
        val nestedUrl = params?.get("url")?.toString()
        val url =
            when {
                topUrl != null && nestedUrl != null && topUrl != nestedUrl -> return null
                else -> nestedUrl ?: topUrl
            }
        val options =
            if (name == "stopui") {
                null
            } else {
                url?.let(::parseMapOptions)
            }
        return Selection(
            command = if (name == "showui") "showUI" else "stopUI",
            displayUuid = uuid,
            url = url,
            mapOptions = options,
            mapPath = url?.let(::mapPathOf),
        )
    }

    /**
     * 判定 URL 是否是仪表地图页，并解析选项位；不是地图返回 null。
     *
     * 不回显厂商扩展值：调用方只拿 [Selection.mapOptions] 位掩码记日志。
     */
    fun parseMapOptions(url: String): Int? {
        val (path, query) = if ('?' in url) url.split('?', limit = 2) else listOf(url, "")
        if (path != INSTRUMENT_ROOT && path != MAP_URL) return null
        if (query.isEmpty()) return 0
        if ('#' in query || query.any { it.code < 0x20 }) return null
        var options = 0
        var seen = 0
        for (entry in query.split('&')) {
            if (entry.isEmpty()) continue
            val (name, value) = if ('=' in entry) entry.split('=', limit = 2) else listOf(entry, "")
            // 编码键名不允许，避免绕过重复检查。
            if (name.isEmpty() || '%' in name) return null
            val flag: Int
            when (name) {
                "showCompass" -> {
                    val on = parseBool(value) ?: return null
                    if (seen and 1 != 0) return null
                    seen = seen or 1
                    flag = if (on) OPT_COMPASS else 0
                }

                "showETA" -> {
                    val on = parseBool(value) ?: return null
                    if (seen and 6 != 0) return null
                    seen = seen or 6
                    flag = if (on) OPT_ETA_VISIBLE else OPT_ETA_HIDDEN
                }

                "showSpeedLimit" -> {
                    val on = parseBool(value) ?: return null
                    if (seen and 8 != 0) return null
                    seen = seen or 8
                    flag = if (on) 0 else OPT_SPEED_LIMIT_HIDDEN
                }

                "mapsPresentation" -> {
                    if (!value.equals("map", true) && !value.equals("anycontent", true)) return null
                    if (seen and OPT_PRESENTATION != 0) return null
                    seen = seen or OPT_PRESENTATION
                    flag = OPT_PRESENTATION
                }

                // 厂商扩展键（如 maneuverLayout）：容忍但不进选项位、不回显。
                else -> continue
            }
            options = options or flag
        }
        return options
    }

    /** 只返回规范化的地图路径，非地图 URL 返回 null（用于日志脱敏）。 */
    fun mapPathOf(url: String): String? {
        val path = if ('?' in url) url.substringBefore('?') else url
        return path.takeIf { it == INSTRUMENT_ROOT || it == MAP_URL }
    }

    /**
     * 车机 /info 里 type=111 的那块屏是否是可用的仪表候选。
     *
     * 借鉴 hypercar 的 `Display::parse` 纪律：uuid 必须非空、非全零、在 displays 里唯一。
     * 不校验 UUID 格式（真车存在 "0"/"1" 这种短 uuid，CarDisplayGeometry 已兼容），
     * 只做「能指名一块屏」的最小校验——避免把短 uuid 车机误判掉。
     */
    fun usableClusterUuid(
        displays: List<CarDisplayGeometry.Screen>,
        uuid: String?,
    ): Boolean {
        if (uuid.isNullOrBlank()) return false
        if (uuid.all { it == '0' || it == '-' }) return false // nil UUID
        return displays.count { it.uuid == uuid } == 1
    }

    private fun parseBool(value: String): Boolean? =
        when (value.lowercase(Locale.ROOT)) {
            "1", "yes", "user" -> true
            "0", "no" -> false
            else -> null
        }
}
