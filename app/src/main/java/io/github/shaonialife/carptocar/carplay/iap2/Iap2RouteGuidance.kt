package io.github.shaonialife.carptocar.carplay.iap2

import io.github.shaonialife.carptocar.carlife.CarLifeNaviGuide
import io.github.shaonialife.carptocar.carlife.CarLifeNaviNextTurn
import java.util.EnumMap

/**
 * CarLife 导航诱导 → Apple iAP2 `0x5201/0x5202` 的编码与分发状态。
 *
 * 报文布局按 Apple Maps 实测格式校准（iPhone → DiPlay，覆盖导航开始/诱导/结束全过程）：
 *
 * ```
 * 0x5201 RouteGuidanceUpdate
 *   field 0x00 u16   固定 42（Apple 每帧都带，DiPlay 忽略但车机可能校验）
 *   field 0x01 u8    状态：3=路线就绪 6=诱导中 0=路线清除
 *   field 0x03 str   空串（Apple 实测为空；真正的当前道路在 0x04）
 *   field 0x04 str   当前道路（NUL 结尾 UTF-8）
 *   field 0x07 u32   全程剩余米数
 *   field 0x0a u32   到下一转向米数
 *   field 0x0d u32   4 字节索引字，实测 00 00 00 02
 *   field 0x13 str   导航来源 App 名
 *   field 0x14 u8    固定 1
 *
 * 0x5202 RouteGuidanceManeuverUpdate
 *   field 0x00 u16   固定 42
 *   field 0x01 u16   索引
 *   field 0x02 str    maneuvers 文字（如「从某路出发」）
 *   field 0x03 u8    Apple 转向类型
 *   field 0x04 str   转向后道路（NUL 结尾 UTF-8）
 *   field 0x07 u8    驾驶侧：2=右行（实测），1=左行
 *   field 0x08 str   空串
 * ```
 *
 * 实测关键证据：
 * - 0x5202 `[3]` 转向类型：**2026-12-22 起全量切 Apple `CPManeuverType` 规范口径**
 *   （直行=3、左转=1、缓左/右=49/50、急左/右=47/48），对齐 hypercar 的
 *   `NavigationTurn.wireType`；切换前的 DiPlay gaode 方言（直行=11、缓左/右=13/14）
 *   保留在 [CarLifeNaviGuide.appleManeuverTypeDiPlay] 供一行回退。**DiPlay 直行需实车复验**。
 * - 左转的 0x5202 `[3] u8=1`，对应 CarLife 高德 ICON 2（protobuf raw 7），
 *   **不是** protobuf raw 值本身；转换在 [CarLifeNaviGuide.rawToIcon] 完成；
 * - 驾驶侧实测 `u8=2`（不是 0），把 0 发成左行会让箭头左右颠倒；
 * - 0x5201 的 0x0d 是 **4 字节** `00 00 00 02`，DiPlay 按 u16 读前两字节得 0，
 *   指向索引 0 的「从…出发」maneuver；车机据此显示当前诱导。
 *   我们同时把同一条诱导写在索引 0 和索引 2，兼容两种读法。
 *
 * 结束策略（2026-11-22 二次修正）：CarLife 显式 `action=3` 或引擎控制通道意外断开时，
 * 立即把最新快照换成 0x5201 state=0（`0x00=42`、`0x01=0`、`0x07=0`，不附 0x5202）
 * 并同步扇出到所有已订阅链路，车机据此马上清 HUD。不能只停心跳等 DiPlay 的 30s
 * 陈旧兜底——那样会多留一段 HUD 残影。只有「引擎静默但会话仍在」才靠心跳保活，
 * 这两条路径互不重叠。
 *
 * 心跳策略：CarLife 引擎长时间不刷新诱导时，周期性重发最近一帧 0x5201（只发 update，
 * 不重发 0x5202），把 DiPlay 的 `lastRouteUpdateNs` 一直往后推，避免 30s 陈旧超时
 * 误判为「导航结束」。心跳由 SessionController 的 10s 节拍驱动，结束/断链即停。
 *
 * 分发是**按链路**的：车机可能在蓝牙链路上订阅但没在 WiFi 隧道订阅（或相反），
 * 单一全局「已订阅」标志会丢这个粒度。订阅状态在 0x5203 / 会话重建时清掉。
 */
object Iap2RouteGuidance {
    enum class Link { TUNNEL, BT }

    private data class Snapshot(
        val clear: Boolean,
        val state: Int,
        val road: String,
        val remainDistance: Int,
        val maneuverType: Int,
        val description: String,
        val sourceName: String,
        /** 0x5202 当前条目索引；默认固定 2，轮换开关打开后每条诱导换新值。 */
        val maneuverIndex: Int = APPLE_MANEUVER_ACTIVE,
    )

    /** 无数据时给订阅的合法空体。 */
    val IDLE_BODY: ByteArray = ByteArray(0)

    /**
     * 车机是否**明确**不接受 iAP2 导航引导（0x1D01 可收清单无 0x52xx）。
     *
     * 这是「不发送」的唯一判据，三条发送路径共用：0x5200 订阅应答、主动推帧、心跳。
     * 清单未到（null）返回 false —— 按未知放行，沿用「清单只能证明有、不能证明没有」；
     * 只有清单真的到过且里面没有 0x52xx，才认定这台车机不支持并彻底停发。
     */
    fun blockedByDeclaration(): Boolean = AccessoryDeclaration.acceptsRouteGuidance() == false

    const val DEFAULT_COMPONENT_ID = 42
    const val DEFAULT_SOURCE_APP = "CarLife"

    private const val APPLE_MANEUVER_DEPART = 0
    private const val APPLE_MANEUVER_ACTIVE = 2
    private const val STATE_ROUTE_READY = 3
    private const val STATE_GUIDING = 6
    private const val STATE_CLEARED = 0
    private const val DRIVING_SIDE_RIGHT = 2
    private const val MAX_ROAD_BYTES = 64
    internal const val MAX_COMPONENTS_PER_LINK = 4

    /** 轮换索引上限：0x5201 的 0x0d 是 u16 对（0, index），留 2..255 足够一整程。 */
    private const val MAX_MANEUVER_INDEX = 255

    /** 默认关：关掉时逐字节保持旧行为（0x5202 索引恒为 0/2）。 */
    @Volatile
    private var rotateManeuverIndex = false

    fun setManeuverRotation(enabled: Boolean) {
        rotateManeuverIndex = enabled
    }

    private val lock = Any()
    private val subscribed = EnumMap<Link, LinkedHashSet<Int>>(Link::class.java)

    /**
     * 每条链路的订阅选项（2026-12-22 借鉴 hypercar 的 0x5200 param1/param2）：
     * - source = 车机在 0x5200 带空体 param1 → 要 0x13 来源名；
     * - support = 车机带空体 param2 → 要 0x14 支持标志。
     *
     * 默认**两者都 true**：车机没带标志时沿用旧行为（恒带 0x13/0x14），
     * 已通车型逐字节不变。只有明确带标志才按标志裁剪。
     */
    private data class SubscribeOptions(
        val source: Boolean = true,
        val support: Boolean = true,
    )

    private val subscribeOptions = EnumMap<Link, SubscribeOptions>(Link::class.java)
    private val lastUpdateSeq = mutableMapOf<Pair<Link, Int>, Int>()
    private val lastManeuverSeq = mutableMapOf<Pair<Link, Int>, Int>()
    private var current: Snapshot? = null
    private var sequence = 0
    private var maneuverIndexCursor = 0

    /**
     * 上一次已分配索引的 maneuver 身份（转向类型 + 文案 + 路名）。
     *
     * 诱导本身是 1Hz 推的，剩余距离每秒都在变；只有「换转向 / 换路名」才算身份变化。
     * 每条 1Hz 都换索引会让车机每秒重新定义一次 maneuver，仪表箭头反而停在旧条目上。
     */
    private var lastManeuverKey: String? = null

    /** 是否还在导航活跃期；只有它为 true 时才允许心跳刷新 DiPlay 的 30s 超时。 */
    private var routeActive = false

    /**
     * 收到一条 CarLife 0x10030 后调用：编码并置为最新快照。
     * 真正发送由各链路在 [nextFramesFor] 里拉取，保证只发给已订阅的车机，
     * 也避免业务层绕过 iAP2 的发送闸门。
     *
     * `ACTION_END` 是显式结束：立刻换成 clear 快照并停活跃态；调用方紧接着
     * 扇出 [nextFramesFor]，车机会同步收到 0x5201 state=0 并清 HUD。
     */
    fun publish(
        info: CarLifeNaviNextTurn,
        sourceName: String = DEFAULT_SOURCE_APP,
    ) {
        val snapshot = toSnapshot(info, sourceName)
        install(snapshot, active = !snapshot.clear)
    }

    /**
     * CarLife+ 引擎断开（非本进程主动停止）时调用：与 [CarLifeNaviGuide.ACTION_END]
     * 同样处理，让车机立即结束 HUD 引导，不等 30s 陈旧兜底。
     */
    fun endRoute() {
        install(clearSnapshot(), active = false)
    }

    private fun install(
        snapshot: Snapshot,
        active: Boolean,
    ) {
        synchronized(lock) {
            // 2026-11-30：参照 docs/archive/封面延时诊断-20261129.md §3 的原则——
            // nowPlayingKey() 把 artworkId 计入内容键，变化的内容必须同时改变身份键，
            // 否则车机侧去重/缓存会把它当成同一条吞掉。0x5202 的 0x01 索引就是这条身份键：
            // 固定用 2 时，转向内容变了但身份没变，车机只刷 0x5201 文字、不重画箭头。
            //
            // 2026-12-01 修正：身份键只含转向类型/文案/路名，**不含剩余距离**。
            // 之前每条 1Hz 诱导都换索引，车机每秒收到一条「新」maneuver 定义，
            // BMW MGU-81 上表现为仪表箭头一直停在旧索引的画面；同时 0x5201 引用的
            // 索引必须跟着沿用，否则也会指回一个已经不再刷新的旧条目。
            val previous = current
            val maneuverKey =
                if (snapshot.clear) {
                    null
                } else {
                    "${snapshot.maneuverType}|${snapshot.description}|${snapshot.road}"
                }
            val rotationKey = if (rotateManeuverIndex) maneuverKey else null
            val rotate = rotationKey != null && (previous == null || previous.clear || rotationKey != lastManeuverKey)
            current =
                when {
                    !rotateManeuverIndex || snapshot.clear -> snapshot
                    rotate -> snapshot.copy(maneuverIndex = nextManeuverIndexLocked())
                    else -> snapshot.copy(maneuverIndex = previous?.maneuverIndex ?: APPLE_MANEUVER_ACTIVE)
                }
            lastManeuverKey = rotationKey
            routeActive = active
            sequence++
        }
    }

    /** 必须在 [lock] 内调用；索引 2..255 循环，相邻两次不会相同。 */
    private fun nextManeuverIndexLocked(): Int {
        val index = 2 + (maneuverIndexCursor % (MAX_MANEUVER_INDEX - 1))
        maneuverIndexCursor++
        return index
    }

    /**
     * 车机 0x5200 订阅：从 TLV param 0（u16）解析组件 ID（未带时回退 [DEFAULT_COMPONENT_ID]
     * 兼容 DiPlay 等空体订阅），记录链路并返回应回的首组件 0x5201 载荷体（无数据时为空体）。
     */
    fun onSubscribe(
        link: Link,
        body: ByteArray = ByteArray(0),
    ): ByteArray {
        synchronized(lock) {
            // 严格校验（2026-12-22）：非空体但 TLV 不完整时整帧丢弃，不按半截订阅登记。
            // 空体仍按旧行为回退组件 42（DiPlay 等空体订阅不能破坏）。
            if (body.isNotEmpty() && !bodyWellFormed(body)) return IDLE_BODY
            val ids = parseComponentIds(body).ifEmpty { listOf(DEFAULT_COMPONENT_ID) }
            val linkComponents = subscribed.getOrPut(link) { linkedSetOf() }
            for (id in ids) {
                if (linkComponents.size < MAX_COMPONENTS_PER_LINK || id in linkComponents) {
                    linkComponents.add(id)
                }
            }
            // 0x5200 的 param1(source) / param2(support)：空体表示车机要该项。
            // 都未带时保持默认 true（旧行为）；明确带了才按值裁剪。
            val params = Iap2Csm.parseParams(body)
            val source = if (params.any { it.id == 1 }) params.any { it.id == 1 && it.value.isEmpty() } else true
            val support = if (params.any { it.id == 2 }) params.any { it.id == 2 && it.value.isEmpty() } else true
            subscribeOptions[link] = SubscribeOptions(source, support)
            val snapshot = current ?: return IDLE_BODY
            val primaryId = ids.first()
            // 订阅应答本身就是一帧 0x5201，只标记该组件 update 已发；0x5202 详情
            // 及额外组件留给紧随其后的下一拍补上，否则晚订阅的车机永远拿不到 maneuver。
            lastUpdateSeq[link to primaryId] = sequence
            return encodeUpdate(snapshot, primaryId, subscribeOptions[link] ?: SubscribeOptions())
        }
    }

    /** TLV 必须完整覆盖整帧（字节和 == body 大小），否则是半截/畸形订阅。 */
    private fun bodyWellFormed(body: ByteArray): Boolean =
        Iap2Csm.parseParams(body).sumOf { it.value.size + 4 } == body.size

    /** 车机 0x5203 停止订阅：带组件 ID 时仅移除对应组件，空体时清掉整条链路。 */
    fun onUnsubscribe(
        link: Link,
        body: ByteArray = ByteArray(0),
    ) {
        synchronized(lock) {
            val ids = parseComponentIds(body)
            if (ids.isEmpty()) {
                subscribed.remove(link)
                subscribeOptions.remove(link)
                lastUpdateSeq.keys.removeAll { it.first == link }
                lastManeuverSeq.keys.removeAll { it.first == link }
                return
            }
            val linkComponents = subscribed[link] ?: return
            for (id in ids) {
                linkComponents.remove(id)
                lastUpdateSeq.remove(link to id)
                lastManeuverSeq.remove(link to id)
            }
            if (linkComponents.isEmpty()) subscribed.remove(link)
        }
    }

    fun isSubscribed(link: Link): Boolean = synchronized(lock) { !subscribed[link].isNullOrEmpty() }

    /**
     * 取出该链路尚未发过的帧：先发 0x5202（索引 0 与 2）定义转向条目，再发引用它们的 0x5201。
     * update 与 maneuver 分别按 (链路, 组件ID) 序号去重：订阅应答已经发过 0x5201 时，
     * 这里只补 0x5202，不会重复刷同一个状态帧。
     */
    fun nextFramesFor(link: Link): List<Pair<Int, ByteArray>> {
        synchronized(lock) {
            if (blockedByDeclaration()) return emptyList()
            val components = subscribed[link] ?: return emptyList()
            if (components.isEmpty()) return emptyList()
            val snapshot = current ?: return emptyList()
            val options = subscribeOptions[link] ?: SubscribeOptions()
            val out = ArrayList<Pair<Int, ByteArray>>(components.size * 3)
            for (componentId in components) {
                val key = link to componentId
                if (!snapshot.clear && lastManeuverSeq[key] != sequence) {
                    lastManeuverSeq[key] = sequence
                    out += ROUTE_GUIDANCE_MANEUVER_UPDATE to encodeManeuver(snapshot, componentId, APPLE_MANEUVER_DEPART)
                    out += ROUTE_GUIDANCE_MANEUVER_UPDATE to encodeManeuver(snapshot, componentId, snapshot.maneuverIndex)
                }
                if (lastUpdateSeq[key] != sequence) {
                    lastUpdateSeq[key] = sequence
                    out += Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE to encodeUpdate(snapshot, componentId, options)
                }
            }
            return out
        }
    }

    /** 当前是否处于导航活跃期（心跳节拍据此决定是否继续跑）。 */
    fun hasActiveRoute(): Boolean = synchronized(lock) { routeActive && current != null }

    /**
     * 心跳帧（首组件）：只重发最近一版 0x5201，**不走序号去重**（同一版也要反复刷），
     * 且不带 0x5202——DiPlay 只更新 `lastRouteUpdateNs`，不需要重画 maneuver。
     *
     * 发过之后把该组件的 update 序号标记为已发，避免紧接着的 200ms 常规拍
     * 又重复推一帧完全相同的 0x5201。
     */
    fun nextHeartbeatFor(link: Link): Pair<Int, ByteArray>? {
        synchronized(lock) {
            if (blockedByDeclaration()) return null
            if (!routeActive) return null
            val componentId = subscribed[link]?.firstOrNull() ?: return null
            val snapshot = current ?: return null
            lastUpdateSeq[link to componentId] = sequence
            return Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE to
                encodeUpdate(snapshot, componentId, subscribeOptions[link] ?: SubscribeOptions())
        }
    }

    /** 心跳帧（该链路所有已订阅组件）：逐组件重发最近一版 0x5201。 */
    fun nextHeartbeatsFor(link: Link): List<Pair<Int, ByteArray>> {
        synchronized(lock) {
            if (blockedByDeclaration()) return emptyList()
            if (!routeActive) return emptyList()
            val components = subscribed[link] ?: return emptyList()
            if (components.isEmpty()) return emptyList()
            val snapshot = current ?: return emptyList()
            val options = subscribeOptions[link] ?: SubscribeOptions()
            val out = ArrayList<Pair<Int, ByteArray>>(components.size)
            for (componentId in components) {
                lastUpdateSeq[link to componentId] = sequence
                out += Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE to encodeUpdate(snapshot, componentId, options)
            }
            return out
        }
    }

    /** 会话重建时清掉「上一轮已订阅/已发送」快照。 */
    fun reset() {
        synchronized(lock) {
            subscribed.clear()
            subscribeOptions.clear()
            lastUpdateSeq.clear()
            lastManeuverSeq.clear()
            current = null
            routeActive = false
            sequence = 0
            maneuverIndexCursor = 0
            lastManeuverKey = null
        }
    }

    private fun clearSnapshot(): Snapshot =
        Snapshot(
            clear = true,
            state = STATE_CLEARED,
            road = "",
            remainDistance = 0,
            maneuverType = 0,
            description = "",
            sourceName = DEFAULT_SOURCE_APP,
        )

    private fun toSnapshot(
        info: CarLifeNaviNextTurn,
        sourceName: String,
    ): Snapshot {
        if (info.action == CarLifeNaviGuide.ACTION_END) return clearSnapshot()
        val state =
            if (info.action == CarLifeNaviGuide.ACTION_START) STATE_ROUTE_READY else STATE_GUIDING
        // 2026-12-22：Snapshot 保留 NUL 清洗后的完整路名，按组件声明的字节上限在
        // encode 时裁剪（车机声明 >64 时能真正放大）。未声明时 encode 仍按 64 字节，
        // 与旧行为逐字节一致。
        val road = cleanRoad(info.roadName)
        val type = CarLifeNaviGuide.appleManeuverType(info.nextTurn)
        // 真机 0x5202 的 field2 是 maneuvers 文字；用「<转向><道路>」这个形态，
        // 车机即使不认识 field3 也能从文字里读出意图。
        val description = "${CarLifeNaviGuide.label(info.nextTurn)}${clipUtf8(road, MAX_ROAD_BYTES)}"
        val cleanSource = sanitizeRoad(sourceName).ifEmpty { DEFAULT_SOURCE_APP }
        return Snapshot(
            clear = false,
            state = state,
            road = road,
            remainDistance = info.remainDistance.coerceAtLeast(0),
            maneuverType = type,
            description = description,
            sourceName = cleanSource,
        )
    }

    /**
     * 取该组件的导航文本上限（2026-12-22 借鉴 hypercar 的 0x1d01 参数30 解析）。
     * 车机未声明 / 数值非法时返回 null → 调用方沿用旧行为，已通车型逐字节不变。
     */
    private fun limitsFor(componentId: Int): AccessoryDeclaration.GuidanceLimits? =
        AccessoryDeclaration.components().guidanceLimits[componentId]

    private fun encodeUpdate(
        snapshot: Snapshot,
        componentId: Int,
        options: SubscribeOptions = SubscribeOptions(),
    ): ByteArray {
        if (snapshot.clear) {
            // 与真机结束帧一致：只带 0x00=componentId、0x01=0、0x07=0，不附 0x5202。
            return Iap2Csm.u16(0x00, componentId) +
                Iap2Csm.u8(0x01, STATE_CLEARED) +
                Iap2Csm.u32(0x07, 0L)
        }
        // 车机声明的当前道路字节上限（field 0x03）；未声明沿用 64 字节。
        val roadLimit = limitsFor(componentId)?.currentRoad?.coerceIn(1, 512) ?: MAX_ROAD_BYTES
        val road = clipUtf8(snapshot.road, roadLimit)
        // CarLife 0x10030 field 4（totalDistance）是路段总距离而非全程剩余里程，
        // 不填入 iAP2 0x07（RouteGuidanceDistanceRemaining，规范可选字段），避免仪表显示错误总剩余里程。
        return Iap2Csm.u16(0x00, componentId) +
            Iap2Csm.u8(0x01, snapshot.state) +
            Iap2Csm.string(0x03, "") +
            (if (road.isEmpty()) ByteArray(0) else Iap2Csm.string(0x04, road)) +
            Iap2Csm.u32(0x0a, snapshot.remainDistance.toLong()) +
            // Apple 实测是 4 字节（两个 u16：0 与当前条目索引）；DiPlay 按 u16 读前两字节得 0。
            // 轮换开关打开后索引随每条诱导变化，必须与上面 0x5202 定义的索引一致。
            Iap2Csm.u32(0x0d, snapshot.maneuverIndex.toLong()) +
            // 来源名/支持标志按车机 0x5200 的 param1/param2 决定；未带标志时默认都发（旧行为）。
            (if (options.source) Iap2Csm.string(0x13, snapshot.sourceName) else ByteArray(0)) +
            (if (options.support) Iap2Csm.u8(0x14, 1) else ByteArray(0))
    }

    private fun encodeManeuver(
        snapshot: Snapshot,
        componentId: Int,
        index: Int,
    ): ByteArray {
        val limits = limitsFor(componentId)
        // maneuverCapacity=0 = 车机明确不收路口描述 → 省略 0x02（描述），仍发转向类型 field 3。
        val instruction = if (limits?.instruction == 0) "" else snapshot.description
        val instructionLimit = limits?.instruction?.coerceIn(1, 512) ?: Int.MAX_VALUE
        val nextRoadLimit = limits?.nextRoad?.coerceIn(1, 512) ?: MAX_ROAD_BYTES
        return Iap2Csm.u16(0x00, componentId) +
            Iap2Csm.u16(0x01, index) +
            Iap2Csm.string(0x02, clipUtf8(instruction, instructionLimit)) +
            Iap2Csm.u8(0x03, snapshot.maneuverType) +
            (if (snapshot.road.isEmpty()) ByteArray(0) else Iap2Csm.string(0x04, clipUtf8(snapshot.road, nextRoadLimit))) +
            Iap2Csm.u8(0x07, DRIVING_SIDE_RIGHT) +
            Iap2Csm.string(0x08, "")
    }

    internal fun parseComponentIds(body: ByteArray): List<Int> {
        if (body.isEmpty()) return emptyList()
        val out = ArrayList<Int>(2)
        for (param in Iap2Csm.parseParams(body)) {
            if (param.id == 0x00 && param.value.size == 2) {
                val id = ((param.value[0].toInt() and 0xFF) shl 8) or (param.value[1].toInt() and 0xFF)
                if (id !in out) out += id
            }
        }
        return out
    }

    /** iAP2 字符串是 NUL 结尾 UTF-8，且路名过长会挤爆 CSM 分片预算。 */
    private fun sanitizeRoad(raw: String): String = clipUtf8(raw, MAX_ROAD_BYTES)

    /** 只清 NUL / 首尾空白，不截断——给「按组件上限在 encode 时再裁」留完整数据。 */
    private fun cleanRoad(raw: String): String = raw.replace('\u0000', ' ').trim()

    /**
     * 按 UTF-8 字节数截断，不切半个多字节字符（中文路名必须整字截断）。
     * [limit] 是文本可用字节数（不含 NUL，由 [Iap2Csm.string] 追加）。
     */
    private fun clipUtf8(raw: String, limit: Int): String {
        val cleaned = raw.replace('\u0000', ' ').trim()
        val bytes = cleaned.encodeToByteArray()
        if (bytes.size <= limit) return cleaned
        var end = limit.coerceAtLeast(0)
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    const val ROUTE_GUIDANCE_MANEUVER_UPDATE = 0x5202
}
