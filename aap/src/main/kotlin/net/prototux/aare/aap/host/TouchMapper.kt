package net.prototux.aare.aap.host

/**
 * 把 Android Auto 的车机触控事件翻译成"逐槽 down 边沿"，供 CarLife handleTouch 回注。
 * 纯 JVM、无 Android/protobuf 依赖，便于单测；调用方负责把 protobuf 类型映射成 [Point]。
 *
 * AA 的 action 语义（PointerAction）：
 *  - DOWN：首指按下，pointer 列表含该点；
 *  - POINTER_DOWN：新增手指；
 *  - MOVED：所有活动手指移动（坐标更新，down 保持 true）；
 *  - POINTER_UP：某手指抬起（可带该点坐标，也可能空列表）；
 *  - UP：最后手指抬起（列表常为空）。
 *
 * CarLife 只支持 2 槽（slot 0/1），且接口只有 (slot, x, y, down) 边沿，没有 action 概念。
 * 本类维护 pointerId→slot 的稳定映射，输出每个槽的 down 变化：
 *  - 新点分配空闲槽，发 down=true；
 *  - 消失的点发 down=false 并释放槽；
 *  - MOVED 对仍存在的槽发 down=true + 新坐标（CarLife 靠重复 down=true 表示拖动）。
 */
class TouchMapper {
    data class Point(val id: Int, val x: Int, val y: Int)
    data class Edge(val slot: Int, val x: Int, val y: Int, val down: Boolean)

    private val slotOf = mutableMapOf<Int, Int>() // pointerId -> slot(0/1)
    private val lastPos = mutableMapOf<Int, Pair<Int, Int>>()

    /** 当前活动槽数量（单测/诊断用）。 */
    val activeCount: Int get() = slotOf.size

    /**
     * 处理一个 AA 触控帧，返回要回注给 CarLife 的边沿列表。
     *
     * @param action PointerAction 的数值（0=DOWN 1=UP 2=MOVED 5=POINTER_DOWN 6=POINTER_UP）
     * @param points 本帧携带的点（空列表表示无坐标，UP/POINTER_UP 常见）
     */
    fun onEvent(action: Int, points: List<Point>): List<Edge> {
        val out = ArrayList<Edge>(2)
        when (action) {
            ACTION_DOWN, ACTION_POINTER_DOWN -> {
                for (p in points) {
                    if (slotOf.containsKey(p.id)) {
                        // 已存在（重复 DOWN）：按移动处理。
                        lastPos[p.id] = p.x to p.y
                        val slot = slotOf.getValue(p.id)
                        out += Edge(slot, p.x, p.y, true)
                        continue
                    }
                    val slot = (0..1).firstOrNull { s -> slotOf.values.none { it == s } } ?: continue
                    slotOf[p.id] = slot
                    lastPos[p.id] = p.x to p.y
                    out += Edge(slot, p.x, p.y, true)
                }
            }
            ACTION_MOVED -> {
                for (p in points) {
                    val slot = slotOf[p.id] ?: continue
                    lastPos[p.id] = p.x to p.y
                    out += Edge(slot, p.x, p.y, true)
                }
            }
            ACTION_POINTER_UP -> {
                // 优先用报文里的点定位抬起的指头；空列表时抬起最近分配的槽。
                val ids = points.map { it.id }.ifEmpty { slotOf.keys.toList().takeLast(1) }
                for (id in ids) {
                    val slot = slotOf.remove(id) ?: continue
                    val pos = lastPos.remove(id) ?: (points.firstOrNull { it.id == id }?.let { it.x to it.y } ?: (0 to 0))
                    out += Edge(slot, pos.first, pos.second, false)
                }
            }
            ACTION_UP -> {
                // 最后抬起：所有仍活动槽发 down=false（空列表时用缓存坐标）。
                val ids = slotOf.keys.toList()
                for (id in ids) {
                    val slot = slotOf.remove(id) ?: continue
                    val pos = lastPos.remove(id) ?: (0 to 0)
                    out += Edge(slot, pos.first, pos.second, false)
                }
            }
            else -> Unit
        }
        return out
    }

    /** 会话关闭/重连时重置状态，避免残留幽灵槽。 */
    fun reset() {
        slotOf.clear()
        lastPos.clear()
    }

    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVED = 2
        const val ACTION_POINTER_DOWN = 5
        const val ACTION_POINTER_UP = 6
    }
}
