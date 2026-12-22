package io.github.shaonialife.carptocar.carlife

import io.github.shaonialife.carptocar.carplay.iap2.AccessoryDeclaration
import io.github.shaonialife.carptocar.carplay.iap2.Iap2Csm
import io.github.shaonialife.carptocar.carplay.iap2.Iap2RouteGuidance
import io.github.shaonialife.carptocar.carplay.iap2.Iap2SubscriptionReplies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CarLife 0x10030 解析与 iAP2 0x5201/0x5202 编码回归。
 *
 * 字段号来自反编译 APK 的 `CarlifeNaviNextTurnInfoProto` 生成类；
 * 期望的 Apple 侧取值：0x5202 按 `CPManeuverType` 规范（直行=3、左转=1、到达=12；
 * 2026-12-22 从 DiPlay 方言直行=11 全量切换）、drivingSide=2、
 * 0x5201 的 0x0d 是 4 字节 `00 00 00 02`。
 */
class CarLifeNaviGuideTest {
    private fun varint(value: Int): ByteArray {
        val out = ArrayList<Byte>()
        var v = value
        while (true) {
            val b = v and 0x7F
            v = v ushr 7
            if (v == 0) {
                out.add(b.toByte())
                break
            }
            out.add((b or 0x80).toByte())
        }
        return out.toByteArray()
    }

    private fun varintField(
        field: Int,
        value: Int,
    ): ByteArray = byteArrayOf((field shl 3).toByte()) + varint(value)

    private fun strField(
        field: Int,
        value: String,
    ): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_8)
        return byteArrayOf(((field shl 3) or 2).toByte(), bytes.size.toByte()) + bytes
    }

    private fun guidance(
        action: Int,
        nextTurn: Int,
        road: String,
        remain: Int,
        total: Int,
    ): ByteArray =
        varintField(1, action) +
            varintField(2, nextTurn) +
            strField(3, road) +
            varintField(4, total) +
            varintField(5, remain)

    @Test
    fun `解析左转诱导的全部字段`() {
        // protobuf field2 的 raw=7 在车机端 b8/a.c 里映射到「左转」ICON=2。
        // 绝不能把 raw 7 当成高德 RIGHT_BACK(7) 直接发出去。
        val info = CarLifeNaviGuide.parse(guidance(2, 7, "测试路A", 300, 12000))
        assertNotNull(info)
        assertEquals(2, info!!.action)
        assertEquals(CarLifeNaviGuide.LEFT_TURN, info.nextTurn)
        assertEquals(7, info.rawNextTurn)
        assertEquals("测试路A", info.roadName)
        assertEquals(300, info.remainDistance)
        assertEquals(12000, info.totalDistance)
        assertEquals(2, CarLifeNaviGuide.amapIcon(info.nextTurn))
    }

    @Test
    fun `protobuf raw 码映射为高德 ICON`() {
        assertEquals(CarLifeNaviGuide.LEFT_TURN, CarLifeNaviGuide.rawToIcon(7))
        assertEquals(CarLifeNaviGuide.RIGHT_FRONT, CarLifeNaviGuide.rawToIcon(2))
        assertEquals(CarLifeNaviGuide.RIGHT_TURN, CarLifeNaviGuide.rawToIcon(3))
        assertEquals(CarLifeNaviGuide.RIGHT_BACK, CarLifeNaviGuide.rawToIcon(4))
        assertEquals(CarLifeNaviGuide.STRAIGHT, CarLifeNaviGuide.rawToIcon(1))
        assertEquals(CarLifeNaviGuide.ARRIVE_DEST, CarLifeNaviGuide.rawToIcon(24))
        assertEquals(0, CarLifeNaviGuide.rawToIcon(-1))
    }

    @Test
    fun `解析导航开始与结束`() {
        val start = CarLifeNaviGuide.parse(guidance(1, 0, "", 0, 0))
        assertEquals(CarLifeNaviGuide.ACTION_START, start!!.action)
        val end = CarLifeNaviGuide.parse(varintField(1, 3))
        assertEquals(CarLifeNaviGuide.ACTION_END, end!!.action)
    }

    @Test
    fun `畸形包返回 null 且不抛异常`() {
        assertNull(CarLifeNaviGuide.parse(byteArrayOf()))
        // field3 声明 100 字节，实际只有 2 字节：必须被静默吞掉
        assertNull(CarLifeNaviGuide.parse(byteArrayOf(0x1A, 0x64, 0x01, 0x02)))
        assertNull(CarLifeNaviGuide.parse(byteArrayOf(0x08)))
    }

    @Test
    fun `Apple 转向码映射采用 CPManeuverType 规范口径`() {
        // 2026-12-22 全量切 hypercar/Apple 规范：直行=3（原 DiPlay 方言=11）。
        assertEquals(1, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.LEFT_TURN))
        assertEquals(2, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.RIGHT_TURN))
        assertEquals(3, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.STRAIGHT))
        assertEquals(4, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.U_TURN_LEFT))
        assertEquals(6, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.ROUNDABOUT_ENTER))
        assertEquals(7, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.ROUNDABOUT_EXIT))
        assertEquals(11, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.CAR_SELF))
        assertEquals(12, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.ARRIVE_DEST))
        assertEquals(49, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.LEFT_FRONT))
        assertEquals(50, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.RIGHT_FRONT))
        assertEquals(47, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.LEFT_BACK))
        assertEquals(48, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.RIGHT_BACK))
        // Apple 规范无「隧道转向」枚举，猜方向不如留空。
        assertEquals(0, CarLifeNaviGuide.appleManeuverType(CarLifeNaviGuide.ENTER_TUNNEL))
    }

    @Test
    fun `旧 DiPlay 方言映射完整保留供回退`() {
        // 回退对照：若某台 DiPlay 直行画错，一行换回 appleManeuverTypeDiPlay 即可。
        assertEquals(11, CarLifeNaviGuide.appleManeuverTypeDiPlay(CarLifeNaviGuide.STRAIGHT))
        assertEquals(13, CarLifeNaviGuide.appleManeuverTypeDiPlay(CarLifeNaviGuide.LEFT_FRONT))
        assertEquals(14, CarLifeNaviGuide.appleManeuverTypeDiPlay(CarLifeNaviGuide.RIGHT_FRONT))
        assertEquals(1, CarLifeNaviGuide.appleManeuverTypeDiPlay(CarLifeNaviGuide.LEFT_TURN))
        assertEquals(2, CarLifeNaviGuide.appleManeuverTypeDiPlay(CarLifeNaviGuide.RIGHT_TURN))
        assertEquals(12, CarLifeNaviGuide.appleManeuverTypeDiPlay(CarLifeNaviGuide.ARRIVE_DEST))
    }

    @Test
    fun `编码出 Apple 形态的 0x5202 先于 0x5201`() {
        Iap2RouteGuidance.reset()
        Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL)
        Iap2RouteGuidance.publish(
            CarLifeNaviNextTurn(
                action = CarLifeNaviGuide.ACTION_UPDATE,
                nextTurn = CarLifeNaviGuide.STRAIGHT,
                rawNextTurn = 1,
                roadName = "测试路B",
                remainDistance = 120,
                totalDistance = 2500,
            ),
        )
        val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
        assertEquals(3, frames.size)
        // 规范要求 0x5202 路口定义先于引用它的 0x5201 发送
        assertEquals(Iap2RouteGuidance.ROUTE_GUIDANCE_MANEUVER_UPDATE, frames[0].first)
        assertEquals(Iap2RouteGuidance.ROUTE_GUIDANCE_MANEUVER_UPDATE, frames[1].first)
        assertEquals(Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE, frames[2].first)

        val maneuver = Iap2Csm.parseParams(frames[0].second).associateBy { it.id }
        assertEquals(42, u16(maneuver[0x00]!!.value))
        assertEquals(0, u16(maneuver[0x01]!!.value))
        assertEquals(3, maneuver[0x03]!!.value[0].toInt() and 0xFF) // Apple 规范直行=3
        assertEquals(2, maneuver[0x07]!!.value[0].toInt() and 0xFF) // 右行实测值
        assertEquals("测试路B", maneuver[0x04]!!.value.decodeToString().trimEnd('\u0000'))
        assertEquals(2, u16(Iap2Csm.parseParams(frames[1].second).first { it.id == 0x01 }.value))

        val update = Iap2Csm.parseParams(frames[2].second).associateBy { it.id }
        assertEquals(42, u16(update[0x00]!!.value))
        assertEquals(6, update[0x01]!!.value[0].toInt() and 0xFF) // 诱导中，真机值 6
        assertNull(update[0x07]) // 路段总距离不误填入 iAP2 全程剩余字段 0x07
        assertEquals(120, u32(update[0x0a]!!.value))
        assertEquals(4, update[0x0d]!!.value.size) // Apple 实测 4 字节
        assertEquals(2, u32(update[0x0d]!!.value))
        assertEquals("CarLife", update[0x13]!!.value.decodeToString().trimEnd('\u0000'))

        // 同一条诱导不重复推
        assertTrue(Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL).isEmpty())
    }

    @Test
    fun `轮换开关打开后换转向会换 maneuver 索引且 0x5201 同步引用`() {
        Iap2RouteGuidance.reset()
        Iap2RouteGuidance.setManeuverRotation(true)
        try {
            Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL)

            fun publishAndReadIndex(turn: Int): Int {
                Iap2RouteGuidance.publish(
                    CarLifeNaviNextTurn(
                        action = CarLifeNaviGuide.ACTION_UPDATE,
                        nextTurn = turn,
                        rawNextTurn = turn,
                        roadName = "测试路",
                        remainDistance = 100,
                    ),
                )
                val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
                assertEquals(3, frames.size)
                val definition = Iap2Csm.parseParams(frames[1].second).first { it.id == 0x01 }
                val reference = Iap2Csm.parseParams(frames[2].second).first { it.id == 0x0d }
                // 0x0d 是 4 字节（两个 u16），低 16 位才是当前条目索引。
                assertEquals(u16(definition.value), u32(reference.value))
                return u16(definition.value)
            }

            val first = publishAndReadIndex(CarLifeNaviGuide.LEFT_TURN)
            val second = publishAndReadIndex(CarLifeNaviGuide.RIGHT_TURN)
            assertTrue("换转向必须换索引，否则车机按索引缓存不重画", second != first)
        } finally {
            Iap2RouteGuidance.setManeuverRotation(false)
            Iap2RouteGuidance.reset()
        }
    }

    @Test
    fun `轮换开关打开时同一转向只推进距离不得换索引`() {
        Iap2RouteGuidance.reset()
        Iap2RouteGuidance.setManeuverRotation(true)
        try {
            Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL)

            fun publishAndReadIndex(turn: Int, remain: Int): Pair<Int, Int> {
                Iap2RouteGuidance.publish(
                    CarLifeNaviNextTurn(
                        action = CarLifeNaviGuide.ACTION_UPDATE,
                        nextTurn = turn,
                        rawNextTurn = turn,
                        roadName = "测试路",
                        remainDistance = remain,
                    ),
                )
                val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
                assertEquals(3, frames.size)
                val definition = Iap2Csm.parseParams(frames[1].second).first { it.id == 0x01 }
                val reference = Iap2Csm.parseParams(frames[2].second).first { it.id == 0x0d }
                return u16(definition.value) to u32(reference.value)
            }

            val first = publishAndReadIndex(CarLifeNaviGuide.LEFT_TURN, 100)
            val sameTurnCloser = publishAndReadIndex(CarLifeNaviGuide.LEFT_TURN, 80)
            assertEquals("距离变化不算换 maneuver，索引必须保持", first, sameTurnCloser)
            val changedTurn = publishAndReadIndex(CarLifeNaviGuide.RIGHT_TURN, 60)
            assertTrue("换转向才换索引", changedTurn.first != first.first)
            assertEquals("0x5201 引用必须跟 0x5202 定义同步", changedTurn.first, changedTurn.second)
        } finally {
            Iap2RouteGuidance.setManeuverRotation(false)
            Iap2RouteGuidance.reset()
        }
    }

    @Test
    fun `轮换开关关闭时索引保持固定 2`() {
        Iap2RouteGuidance.reset()
        Iap2RouteGuidance.setManeuverRotation(false)
        Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL)
        val indices =
            listOf(CarLifeNaviGuide.LEFT_TURN, CarLifeNaviGuide.RIGHT_TURN).map { turn ->
                Iap2RouteGuidance.publish(
                    CarLifeNaviNextTurn(
                        action = CarLifeNaviGuide.ACTION_UPDATE,
                        nextTurn = turn,
                        rawNextTurn = turn,
                        roadName = "测试路",
                        remainDistance = 100,
                    ),
                )
                val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
                u16(Iap2Csm.parseParams(frames[1].second).first { it.id == 0x01 }.value)
            }
        assertEquals(listOf(2, 2), indices)
    }

    @Test
    fun `保留 0x5200 声明的组件 ID 且 0x5203 按组件退订`() {
        Iap2RouteGuidance.reset()
        val subBody = Iap2Csm.u16(0x00, 1) + Iap2Csm.u16(0x00, 7)
        Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL, subBody)
        Iap2RouteGuidance.publish(
            CarLifeNaviNextTurn(
                action = CarLifeNaviGuide.ACTION_UPDATE,
                nextTurn = CarLifeNaviGuide.LEFT_TURN,
                rawNextTurn = 7,
                roadName = "测试路C",
                remainDistance = 80,
            ),
        )
        val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
        assertEquals(6, frames.size)
        val componentIds = frames.map { u16(Iap2Csm.parseParams(it.second).first { p -> p.id == 0x00 }.value) }
        assertEquals(listOf(1, 1, 1, 7, 7, 7), componentIds)

        // 仅退订组件 1，组件 7 仍保持活跃并可继续收到更新与心跳
        Iap2RouteGuidance.onUnsubscribe(Iap2RouteGuidance.Link.TUNNEL, Iap2Csm.u16(0x00, 1))
        assertTrue(Iap2RouteGuidance.isSubscribed(Iap2RouteGuidance.Link.TUNNEL))
        val heartbeats = Iap2RouteGuidance.nextHeartbeatsFor(Iap2RouteGuidance.Link.TUNNEL)
        assertEquals(1, heartbeats.size)
        assertEquals(7, u16(Iap2Csm.parseParams(heartbeats[0].second).first { it.id == 0x00 }.value))

        // 退订剩余组件后整链取消订阅
        Iap2RouteGuidance.onUnsubscribe(Iap2RouteGuidance.Link.TUNNEL, Iap2Csm.u16(0x00, 7))
        assertTrue(!Iap2RouteGuidance.isSubscribed(Iap2RouteGuidance.Link.TUNNEL))
    }

    @Test
    fun `订阅应答直接带回已缓存的真载荷`() {
        Iap2RouteGuidance.reset()
        Iap2RouteGuidance.publish(
            CarLifeNaviNextTurn(
                action = 2,
                nextTurn = CarLifeNaviGuide.LEFT_TURN,
                rawNextTurn = 7,
                roadName = "测试路A",
            ),
        )
        val reply = Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.BT)
        assertTrue(reply.isNotEmpty())
        // 订阅应答已经带回 0x5201，下一次只补 0x5202（不能把 maneuver 一起吞掉）
        val pending = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.BT)
        assertEquals(2, pending.size)
        assertTrue(pending.all { it.first == Iap2RouteGuidance.ROUTE_GUIDANCE_MANEUVER_UPDATE })
    }

    @Test
    fun `导航结束立即推 clear 帧且心跳立即停`() {
        Iap2RouteGuidance.reset()
        Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL)
        Iap2RouteGuidance.publish(
            CarLifeNaviNextTurn(
                action = CarLifeNaviGuide.ACTION_UPDATE,
                nextTurn = CarLifeNaviGuide.STRAIGHT,
                rawNextTurn = 1,
                roadName = "测试路B",
            ),
        )
        // 先把首帧消费掉，确保后面测到的是「结束那一刻」冒出来的新帧
        assertEquals(3, Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL).size)

        Iap2RouteGuidance.publish(CarLifeNaviNextTurn(action = CarLifeNaviGuide.ACTION_END))
        val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
        assertEquals(1, frames.size)
        assertEquals(Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE, frames[0].first)
        val params = Iap2Csm.parseParams(frames[0].second).associateBy { it.id }
        assertEquals(42, u16(params[0x00]!!.value))
        assertEquals(0, params[0x01]!!.value[0].toInt() and 0xFF) // 真机结束态 0
        assertEquals(0, u32(params[0x07]!!.value))
        assertTrue(params[0x0a] == null) // 结束帧不带 0x0a/0x0d/0x5202
        assertNull(Iap2RouteGuidance.nextHeartbeatFor(Iap2RouteGuidance.Link.TUNNEL))
        assertTrue(!Iap2RouteGuidance.hasActiveRoute())
        // 结束后晚订阅拿到的是 clear，而不是上一轮旧引导
        val late = Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.BT)
        assertTrue(late.isNotEmpty())
        val lateParams = Iap2Csm.parseParams(late).associateBy { it.id }
        assertEquals(0, lateParams[0x01]!!.value[0].toInt() and 0xFF)
    }

    @Test
    fun `CarLife 引擎断开立即推 clear 帧`() {
        Iap2RouteGuidance.reset()
        Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.BT)
        Iap2RouteGuidance.publish(
            CarLifeNaviNextTurn(
                action = CarLifeNaviGuide.ACTION_UPDATE,
                nextTurn = CarLifeNaviGuide.LEFT_TURN,
                rawNextTurn = 7,
                roadName = "测试路A",
            ),
        )
        assertEquals(3, Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.BT).size)

        // 引擎控制通道断开：走与 ACTION_END 相同的 clear 快照
        Iap2RouteGuidance.endRoute()
        val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.BT)
        assertEquals(1, frames.size)
        val params = Iap2Csm.parseParams(frames[0].second).associateBy { it.id }
        assertEquals(0, params[0x01]!!.value[0].toInt() and 0xFF)
        assertEquals(0, u32(params[0x07]!!.value))
        assertNull(Iap2RouteGuidance.nextHeartbeatFor(Iap2RouteGuidance.Link.BT))
        assertTrue(!Iap2RouteGuidance.hasActiveRoute())
    }

    @Test
    fun `心跳只刷 0x5201 不重发 0x5202`() {
        Iap2RouteGuidance.reset()
        Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.BT)
        Iap2RouteGuidance.publish(
            CarLifeNaviNextTurn(
                action = CarLifeNaviGuide.ACTION_UPDATE,
                nextTurn = CarLifeNaviGuide.LEFT_TURN,
                rawNextTurn = 7,
                roadName = "测试路A",
                remainDistance = 300,
                totalDistance = 12000,
            ),
        )
        val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.BT)
        assertEquals(3, frames.size)

        val heartbeat = Iap2RouteGuidance.nextHeartbeatFor(Iap2RouteGuidance.Link.BT)
        assertNotNull(heartbeat)
        assertEquals(Iap2SubscriptionReplies.ROUTE_GUIDANCE_UPDATE, heartbeat!!.first)
        val params = Iap2Csm.parseParams(heartbeat.second).associateBy { it.id }
        assertEquals(6, params[0x01]!!.value[0].toInt() and 0xFF) // 诱导中，不是 clear
        assertNull(params[0x07]) // 活跃更新不把路段距离误填进全程剩余 0x07
        assertEquals(300, u32(params[0x0a]!!.value))
        assertTrue(Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.BT).isEmpty())
        // 但下一拍心跳仍可取到同一帧（不走去重），这样才能持续刷新 DiPlay 计时器
        assertNotNull(Iap2RouteGuidance.nextHeartbeatFor(Iap2RouteGuidance.Link.BT))
    }

    @Test
    fun `车机声明文本上限时按组件裁剪且中文不切半字`() {
        Iap2RouteGuidance.reset()
        // 组件 42 声明：当前道路 5 字节、下条路 5 字节、文案 12 字节。
        val group =
            Iap2Csm.u16(0, 42) +
                Iap2Csm.u16(2, 5) +
                Iap2Csm.u16(4, 5) +
                Iap2Csm.u16(5, 12)
        AccessoryDeclaration.onIdentification(
            sendIds = null,
            receiveIds = setOf(0x5201, 0x5202),
            components = AccessoryDeclaration.parseComponents(Iap2Csm.param(30, group)),
            source = "test",
        )
        Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL)
        // 每个中文字 3 字节：5 字节上限只能放 1 个字（3 字节，放第 2 个会变 6 超限）。
        Iap2RouteGuidance.publish(
            CarLifeNaviNextTurn(
                action = CarLifeNaviGuide.ACTION_UPDATE,
                nextTurn = CarLifeNaviGuide.LEFT_TURN,
                rawNextTurn = 7,
                roadName = "中山北路",
                remainDistance = 100,
            ),
        )
        val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
        val update = Iap2Csm.parseParams(frames.last().second).associateBy { it.id }
        val road = update[0x04]!!.value.decodeToString().trimEnd('\u0000')
        assertEquals("中", road) // 5 字节装不下 2 个中文字，整字截断
        val maneuver = Iap2Csm.parseParams(frames[0].second).associateBy { it.id }
        val desc = maneuver[0x02]!!.value.decodeToString().trimEnd('\u0000')
        assertEquals("左转中山", desc) // 12 字节 = 4 个中文字，整字截断
        Iap2RouteGuidance.reset()
        AccessoryDeclaration.reset()
    }

    @Test
    fun `未声明文本上限时保持旧行为路名按64字节`() {
        Iap2RouteGuidance.reset()
        AccessoryDeclaration.reset()
        val longRoad = "路".repeat(40) // 120 字节
        Iap2RouteGuidance.onSubscribe(Iap2RouteGuidance.Link.TUNNEL)
        Iap2RouteGuidance.publish(
            CarLifeNaviNextTurn(
                action = CarLifeNaviGuide.ACTION_UPDATE,
                nextTurn = CarLifeNaviGuide.STRAIGHT,
                rawNextTurn = 1,
                roadName = longRoad,
                remainDistance = 100,
            ),
        )
        val frames = Iap2RouteGuidance.nextFramesFor(Iap2RouteGuidance.Link.TUNNEL)
        val update = Iap2Csm.parseParams(frames.last().second).associateBy { it.id }
        val road = update[0x04]!!.value.decodeToString().trimEnd('\u0000')
        assertEquals(21, road.length) // 64 字节 / 3 = 21 个中文字（63 字节）
        Iap2RouteGuidance.reset()
    }

    private fun u16(bytes: ByteArray): Int = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)

    private fun u32(bytes: ByteArray): Int =
        ((bytes[0].toInt() and 0xFF) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
}
