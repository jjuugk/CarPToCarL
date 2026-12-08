package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.navigationstatus.message.NavigationDistanceOuterClass.NavigationDistance
import aap_protobuf.service.navigationstatus.message.NavigationManeuverOuterClass.NavigationManeuver
import aap_protobuf.service.navigationstatus.message.NavigationNextTurnEventOuterClass.NavigationNextTurnEvent
import io.github.shaonialife.carptocar.carlife.CarLifeNaviGuide
import io.github.shaonialife.carptocar.carlife.CarLifeNaviNextTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `AapNaviGuide` 的映射表测试。
 *
 * 重点是**两套枚举都要对**：1.6+ 车机读 `NavigationState.steps[].maneuver`（细粒度），
 * 1.5 及更老读 `NavigationNextTurnEvent`（粗粒度 + turn_side）。只测一套，
 * 另一套车机的仪表就是空白或错箭头，而这两种错在 DHU 上都看不出来（DHU 只声明一档）。
 */
// 老车机那套报文在 proto 里标了 deprecated，但 AARE 仍在 1.5 及更老分支发它们，见 AapNaviGuide。
@Suppress("DEPRECATION")
class AapNaviGuideTest {
    private fun turn(
        icon: Int,
        remain: Int = 200,
        road: String = "人民路",
        action: Int = CarLifeNaviGuide.ACTION_UPDATE,
    ) = CarLifeNaviNextTurn(
        action = action,
        nextTurn = icon,
        rawNextTurn = 0,
        roadName = road,
        totalDistance = 3000,
        remainDistance = remain,
    )

    @Test
    fun `左转右转映射到规范转向`() {
        assertEquals(
            NavigationManeuver.NavigationType.TURN_NORMAL_LEFT,
            AapNaviGuide.maneuverType(CarLifeNaviGuide.LEFT_TURN),
        )
        assertEquals(
            NavigationManeuver.NavigationType.TURN_NORMAL_RIGHT,
            AapNaviGuide.maneuverType(CarLifeNaviGuide.RIGHT_TURN),
        )
    }

    @Test
    fun `前后方向映射到轻微与急转`() {
        assertEquals(
            NavigationManeuver.NavigationType.TURN_SLIGHT_LEFT,
            AapNaviGuide.maneuverType(CarLifeNaviGuide.LEFT_FRONT),
        )
        assertEquals(
            NavigationManeuver.NavigationType.TURN_SLIGHT_RIGHT,
            AapNaviGuide.maneuverType(CarLifeNaviGuide.RIGHT_FRONT),
        )
        assertEquals(
            NavigationManeuver.NavigationType.TURN_SHARP_LEFT,
            AapNaviGuide.maneuverType(CarLifeNaviGuide.LEFT_BACK),
        )
        assertEquals(
            NavigationManeuver.NavigationType.TURN_SHARP_RIGHT,
            AapNaviGuide.maneuverType(CarLifeNaviGuide.RIGHT_BACK),
        )
    }

    @Test
    fun `环岛按中国右行取逆时针`() {
        assertEquals(
            NavigationManeuver.NavigationType.ROUNDABOUT_ENTER_CCW,
            AapNaviGuide.maneuverType(CarLifeNaviGuide.ROUNDABOUT_ENTER),
        )
        assertEquals(
            NavigationManeuver.NavigationType.ROUNDABOUT_EXIT_CCW,
            AapNaviGuide.maneuverType(CarLifeNaviGuide.ROUNDABOUT_EXIT),
        )
    }

    @Test
    fun `到达类统一成目的地`() {
        for (icon in
            listOf(
                CarLifeNaviGuide.ARRIVE_WAYPOINT,
                CarLifeNaviGuide.ARRIVE_SERVICE,
                CarLifeNaviGuide.ARRIVE_TOLL,
                CarLifeNaviGuide.ARRIVE_DEST,
            )) {
            assertEquals(
                "icon=$icon",
                NavigationManeuver.NavigationType.DESTINATION,
                AapNaviGuide.maneuverType(icon),
            )
        }
    }

    @Test
    fun `未知转向不猜方向`() {
        assertEquals(NavigationManeuver.NavigationType.UNKNOWN, AapNaviGuide.maneuverType(0))
        assertEquals(NavigationManeuver.NavigationType.UNKNOWN, AapNaviGuide.maneuverType(99))
    }

    @Test
    fun `粗粒度枚举与左右侧互补`() {
        assertEquals(
            NavigationNextTurnEvent.NextTurnEnum.TURN,
            AapNaviGuide.nextTurnEnum(CarLifeNaviGuide.LEFT_TURN),
        )
        assertEquals(
            NavigationNextTurnEvent.TurnSide.LEFT,
            AapNaviGuide.turnSide(CarLifeNaviGuide.LEFT_TURN),
        )
        assertEquals(
            NavigationNextTurnEvent.TurnSide.RIGHT,
            AapNaviGuide.turnSide(CarLifeNaviGuide.RIGHT_BACK),
        )
        // 直行没有方向，必须是 UNSPECIFIED：填 LEFT 会让车机画一个「向左直行」。
        assertEquals(
            NavigationNextTurnEvent.TurnSide.UNSPECIFIED,
            AapNaviGuide.turnSide(CarLifeNaviGuide.STRAIGHT),
        )
        assertEquals(
            NavigationNextTurnEvent.NextTurnEnum.STRAIGHT,
            AapNaviGuide.nextTurnEnum(CarLifeNaviGuide.STRAIGHT),
        )
    }

    @Test
    fun `距离显示值按单位换算`() {
        assertEquals("999" to NavigationDistance.DistanceUnits.METERS, AapNaviGuide.displayDistance(999))
        // 1000m 起切公里，值是十分之一公里：1000m → 10 → 车机显示 1.0km
        assertEquals("10" to NavigationDistance.DistanceUnits.KILOMETERS_P1, AapNaviGuide.displayDistance(1000))
        assertEquals("12" to NavigationDistance.DistanceUnits.KILOMETERS_P1, AapNaviGuide.displayDistance(1234))
        // 高德未定位会给负数，夹到 0 而不是让车机显示「-1m」
        assertEquals("0" to NavigationDistance.DistanceUnits.METERS, AapNaviGuide.displayDistance(-1))
    }

    @Test
    fun `现代报文带转向 路名 距离`() {
        val info = turn(CarLifeNaviGuide.LEFT_TURN, remain = 450)
        val state = AapNaviGuide.state(info)
        assertEquals(1, state.stepsCount)
        assertEquals(NavigationManeuver.NavigationType.TURN_NORMAL_LEFT, state.getSteps(0).maneuver.type)
        assertEquals("人民路", state.getSteps(0).road.name)
        // 只声明有一个目的地，不填距离（CarLife 的 totalDistance 是路段总长）
        assertEquals(1, state.destinationsCount)

        val position = AapNaviGuide.position(info)
        assertEquals(450, position.stepDistance.distance.meters)
        assertEquals("450", position.stepDistance.distance.displayValue)
        assertEquals(NavigationDistance.DistanceUnits.METERS, position.stepDistance.distance.displayUnits)
        assertEquals("人民路", position.currentRoad.name)
    }

    @Test
    fun `老车机报文带路名与距离`() {
        val info = turn(CarLifeNaviGuide.RIGHT_TURN, remain = 1200)
        val event = AapNaviGuide.turnEvent(info)
        assertEquals("人民路", event.road)
        assertEquals(NavigationNextTurnEvent.NextTurnEnum.TURN, event.event)
        assertEquals(NavigationNextTurnEvent.TurnSide.RIGHT, event.turnSide)

        val distance = AapNaviGuide.distanceEvent(info)
        assertEquals(1200, distance.distanceMeters)
        // display_* 的缩放语义未实证，刻意不发，格式化交给车机
        assertTrue(!distance.hasDisplayDistanceE3())
    }

    @Test
    fun `brief 含转向与路名便于对照日志`() {
        val line = AapNaviGuide.brief(turn(CarLifeNaviGuide.U_TURN_LEFT, remain = 80))
        assertTrue(line.contains("掉头"))
        assertTrue(line.contains("U_TURN_LEFT"))
        assertTrue(line.contains("人民路"))
        assertTrue(line.contains("80m"))
    }
}
