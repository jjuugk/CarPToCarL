package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.navigationstatus.message.NavigationCurrentPositionOuterClass.NavigationCurrentPosition
import aap_protobuf.service.navigationstatus.message.NavigationDestinationOuterClass.NavigationDestination
import aap_protobuf.service.navigationstatus.message.NavigationDistanceOuterClass.NavigationDistance
import aap_protobuf.service.navigationstatus.message.NavigationManeuverOuterClass.NavigationManeuver
import aap_protobuf.service.navigationstatus.message.NavigationNextTurnDistanceEventOuterClass.NavigationNextTurnDistanceEvent
import aap_protobuf.service.navigationstatus.message.NavigationNextTurnEventOuterClass.NavigationNextTurnEvent
import aap_protobuf.service.navigationstatus.message.NavigationRoadOuterClass.NavigationRoad
import aap_protobuf.service.navigationstatus.message.NavigationStateOuterClass.NavigationState
import aap_protobuf.service.navigationstatus.message.NavigationStepDistanceOuterClass.NavigationStepDistance
import aap_protobuf.service.navigationstatus.message.NavigationStepOuterClass.NavigationStep
import io.github.shaonialife.carptocar.carlife.CarLifeNaviGuide
import io.github.shaonialife.carptocar.carlife.CarLifeNaviNextTurn

/**
 * CarLife / 高德导航诱导 → Android Auto `NavigationStatusService` 报文。
 *
 * ## 为什么有两套映射
 *
 * AA 车机按协议版本读**不同的字段**，这一点在 AARE 的
 * [net.prototux.aare.aap.channels.NavigationStatusChannel.sendStep] 里写死了：
 *
 * - **1.6+**（现代车机）只读 `NavigationState` + `NavigationCurrentPosition`，
 *   转向在 `NavigationState.steps[].maneuver.type`，是细粒度枚举
 *   （`TURN_NORMAL_LEFT` / `TURN_SHARP_RIGHT` / `U_TURN_LEFT`…），方向自带。
 * - **1.5 及更老**读 `NavigationNextTurnEvent` + `NavigationNextTurnDistanceEvent`，
 *   转向是粗粒度 `NextTurnEnum`（`TURN` / `SLIGHT_TURN` / `U_TURN`…），
 *   **方向要另外用 `turn_side` 表达**。
 *
 * 所以同一份引导要出两个形态。少做一套，老车机的仪表就是空的。
 *
 * ## 编码边界
 *
 * 入参的 `nextTurn` 是**高德 ICON 码**（[CarLifeNaviGuide] 已把 protobuf raw 转过
 * 一次），不是 raw 码。直接拿 raw 查这张表会得到错的箭头——raw 7 是左转，
 * 而 ICON 7 是右后方。
 *
 * 零 Android 依赖，可 JVM 单测。
 */
// 老车机那套 `NavigationNextTurnEvent` / `NavigationNextTurnDistanceEvent` 在 proto 里标了
// deprecated（官方推 `NavigationState`），但 AARE 的 sendStep 仍在 1.5 及更老分支发它们。
// 不接这套，老车机仪表就是空的——这里按实际协议需要继续用，不是遗漏。
@Suppress("DEPRECATION")
internal object AapNaviGuide {
    /**
     * 高德 ICON → AA 细粒度 maneuver（1.6+ 用）。
     *
     * 只做**类别对齐**，不发明方向：左前方是 `TURN_SLIGHT_LEFT` 而不是
     * `KEEP_LEFT`——后者在 AA 语义里是「保持左侧车道」，车机会画成分叉而不是转向。
     *
     * 环岛固定走**逆时针**（`_CCW`）：中国是右行，进环岛必然逆时针。AA 另有
     * `ENTER_AND_EXIT` 组合枚举，但 CarLife 的诱导是「进」和「出」两条独立帧，
     * 用组合枚举会让出口那条看起来像又要进一次。
     */
    fun maneuverType(icon: Int): NavigationManeuver.NavigationType =
        when (icon) {
            CarLifeNaviGuide.LEFT_TURN -> NavigationManeuver.NavigationType.TURN_NORMAL_LEFT
            CarLifeNaviGuide.RIGHT_TURN -> NavigationManeuver.NavigationType.TURN_NORMAL_RIGHT
            CarLifeNaviGuide.LEFT_FRONT -> NavigationManeuver.NavigationType.TURN_SLIGHT_LEFT
            CarLifeNaviGuide.RIGHT_FRONT -> NavigationManeuver.NavigationType.TURN_SLIGHT_RIGHT
            CarLifeNaviGuide.LEFT_BACK -> NavigationManeuver.NavigationType.TURN_SHARP_LEFT
            CarLifeNaviGuide.RIGHT_BACK -> NavigationManeuver.NavigationType.TURN_SHARP_RIGHT
            CarLifeNaviGuide.U_TURN_LEFT -> NavigationManeuver.NavigationType.U_TURN_LEFT
            CarLifeNaviGuide.STRAIGHT, CarLifeNaviGuide.ENTER_TUNNEL -> NavigationManeuver.NavigationType.STRAIGHT
            CarLifeNaviGuide.CAR_SELF -> NavigationManeuver.NavigationType.NAME_CHANGE
            CarLifeNaviGuide.ROUNDABOUT_ENTER -> NavigationManeuver.NavigationType.ROUNDABOUT_ENTER_CCW
            CarLifeNaviGuide.ROUNDABOUT_EXIT -> NavigationManeuver.NavigationType.ROUNDABOUT_EXIT_CCW
            CarLifeNaviGuide.ARRIVE_WAYPOINT,
            CarLifeNaviGuide.ARRIVE_SERVICE,
            CarLifeNaviGuide.ARRIVE_TOLL,
            CarLifeNaviGuide.ARRIVE_DEST,
            -> NavigationManeuver.NavigationType.DESTINATION
            // 未知/无转向：UNKNOWN 比猜一个方向好，车机画空白而不是画错。
            else -> NavigationManeuver.NavigationType.UNKNOWN
        }

    /** 高德 ICON → AA 粗粒度 `NextTurnEnum`（1.5 及更老用）。 */
    fun nextTurnEnum(icon: Int): NavigationNextTurnEvent.NextTurnEnum =
        when (icon) {
            CarLifeNaviGuide.LEFT_TURN,
            CarLifeNaviGuide.RIGHT_TURN,
            -> NavigationNextTurnEvent.NextTurnEnum.TURN
            CarLifeNaviGuide.LEFT_FRONT,
            CarLifeNaviGuide.RIGHT_FRONT,
            -> NavigationNextTurnEvent.NextTurnEnum.SLIGHT_TURN
            CarLifeNaviGuide.LEFT_BACK,
            CarLifeNaviGuide.RIGHT_BACK,
            -> NavigationNextTurnEvent.NextTurnEnum.SHARP_TURN
            CarLifeNaviGuide.U_TURN_LEFT -> NavigationNextTurnEvent.NextTurnEnum.U_TURN
            CarLifeNaviGuide.STRAIGHT, CarLifeNaviGuide.ENTER_TUNNEL -> NavigationNextTurnEvent.NextTurnEnum.STRAIGHT
            CarLifeNaviGuide.CAR_SELF -> NavigationNextTurnEvent.NextTurnEnum.NAME_CHANGE
            CarLifeNaviGuide.ROUNDABOUT_ENTER -> NavigationNextTurnEvent.NextTurnEnum.ROUNDABOUT_ENTER
            CarLifeNaviGuide.ROUNDABOUT_EXIT -> NavigationNextTurnEvent.NextTurnEnum.ROUNDABOUT_EXIT
            CarLifeNaviGuide.ARRIVE_WAYPOINT,
            CarLifeNaviGuide.ARRIVE_SERVICE,
            CarLifeNaviGuide.ARRIVE_TOLL,
            CarLifeNaviGuide.ARRIVE_DEST,
            -> NavigationNextTurnEvent.NextTurnEnum.DESTINATION
            else -> NavigationNextTurnEvent.NextTurnEnum.UNKNOWN
        }

    /** 高德 ICON → 左右侧。粗粒度枚举靠它补方向，直行/到达给 UNSPECIFIED。 */
    fun turnSide(icon: Int): NavigationNextTurnEvent.TurnSide =
        when (icon) {
            CarLifeNaviGuide.LEFT_TURN,
            CarLifeNaviGuide.LEFT_FRONT,
            CarLifeNaviGuide.LEFT_BACK,
            CarLifeNaviGuide.U_TURN_LEFT,
            CarLifeNaviGuide.ROUNDABOUT_ENTER,
            CarLifeNaviGuide.ROUNDABOUT_EXIT,
            -> NavigationNextTurnEvent.TurnSide.LEFT
            CarLifeNaviGuide.RIGHT_TURN,
            CarLifeNaviGuide.RIGHT_FRONT,
            CarLifeNaviGuide.RIGHT_BACK,
            -> NavigationNextTurnEvent.TurnSide.RIGHT
            else -> NavigationNextTurnEvent.TurnSide.UNSPECIFIED
        }

    /**
     * 米 → `(显示值, 单位)`。
     *
     * `display_value` 是**字符串**：车机把它原样画在仪表上，只按单位补符号。
     * 1km 以下给米；以上给 `KILOMETERS_P1`（十分之一公里），值 = 米 / 100 的整数。
     * 所以 1234m 报 `("12", KILOMETERS_P1)` → 车机显示 1.2km，与媒体卡片的
     * `"1.2km"`（[io.github.shaonialife.carptocar.media.NavigationText]）一致。
     *
     * 负数（高德未定位会给 -1）夹到 0：车机上写「-1m 右转」比写「0m」更让人怀疑。
     */
    fun displayDistance(meters: Int): Pair<String, NavigationDistance.DistanceUnits> {
        val m = meters.coerceAtLeast(0)
        return if (m < 1000) {
            m.toString() to NavigationDistance.DistanceUnits.METERS
        } else {
            (m / 100).toString() to NavigationDistance.DistanceUnits.KILOMETERS_P1
        }
    }

    /** `NavigationState`：1.6+ 车机画箭头与路名用的那一帧。 */
    fun state(info: CarLifeNaviNextTurn): NavigationState {
        val road = road(info.roadName)
        val step =
            NavigationStep
                .newBuilder()
                .setManeuver(NavigationManeuver.newBuilder().setType(maneuverType(info.nextTurn)))
                .setRoad(road)
                .build()
        return NavigationState
            .newBuilder()
            .addSteps(step)
            // 只声明「有一个目的地」，不填地址与距离：CarLife 的 totalDistance 是
            // 路段总距离而非全程剩余，填进 destination_distance 会让车机显示错的
            // 「剩余里程」。空目的地够让车机知道导航在进行中。
            .addDestinations(NavigationDestination.getDefaultInstance())
            .build()
    }

    /** `NavigationCurrentPosition`：到下一动作的距离 + 当前路名。 */
    fun position(info: CarLifeNaviNextTurn): NavigationCurrentPosition {
        val (value, unit) = displayDistance(info.remainDistance)
        val distance =
            NavigationDistance
                .newBuilder()
                .setMeters(info.remainDistance.coerceAtLeast(0))
                .setDisplayValue(value)
                .setDisplayUnits(unit)
                .build()
        return NavigationCurrentPosition
            .newBuilder()
            .setStepDistance(NavigationStepDistance.newBuilder().setDistance(distance))
            .setCurrentRoad(road(info.roadName))
            .build()
    }

    /** `NavigationNextTurnEvent`：1.5 及更老车机的转向帧。这里的 `road` 是裸字符串。 */
    fun turnEvent(info: CarLifeNaviNextTurn): NavigationNextTurnEvent =
        NavigationNextTurnEvent
            .newBuilder()
            .setRoad(info.roadName)
            .setEvent(nextTurnEnum(info.nextTurn))
            .setTurnSide(turnSide(info.nextTurn))
            .build()

    /**
     * `NavigationNextTurnDistanceEvent`：老车机的距离帧。
     *
     * `display_distance_e3` / `display_distance_unit` 刻意不填：这两个字段的
     * 缩放语义（e3 到底是 ×1000 还是 1/1000）在 AARE 与参考实现里都没有实证，
     * 填错会让车机显示「1234.0km」。只给 `distance_meters`，格式化交给车机。
     */
    fun distanceEvent(info: CarLifeNaviNextTurn): NavigationNextTurnDistanceEvent =
        NavigationNextTurnDistanceEvent
            .newBuilder()
            .setDistanceMeters(info.remainDistance.coerceAtLeast(0))
            .build()

    /** 一行日志，与 `CarLifeNaviNextTurn.brief()` 同格式，便于和 CarPlay 侧对照。 */
    fun brief(info: CarLifeNaviNextTurn): String =
        "${CarLifeNaviGuide.label(info.nextTurn)}(${info.nextTurn}) → " +
            "${maneuverType(info.nextTurn).name} · ${info.roadName.ifBlank { "-" }} · ${info.remainDistance}m"

    private fun road(name: String): NavigationRoad = NavigationRoad.newBuilder().setName(name).build()
}
