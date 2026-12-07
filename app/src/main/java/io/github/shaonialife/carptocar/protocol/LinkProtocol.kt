package io.github.shaonialife.carptocar.protocol

/**
 * 车机连接协议的选择项。
 *
 * 与「车机连接方式」一一对应：选中哪个协议，[LinkRouter] 就把 CarLife 源的数据
 * 直通给该协议的 sink 实现。新增协议只需在这里加一个枚举值 + 在 [LinkRouter]
 * 注册对应的 [ProtocolSinks]，源侧（carlife 包）与已有协议实现都不用动。
 */
enum class LinkProtocol(
    /** 落盘用的稳定 key，改名不影响历史偏好。 */
    val prefKey: String,
    /** 设置页展示名。 */
    val label: String,
) {
    /** 现有 AirPlay/CarPlay 链路（默认，逐字节旧行为）。 */
    CARPLAY("carplay", "CarPlay / AirPlay"),

    /** Android Auto 协议栈（GPL-3.0，实验）。 */
    AA("aa", "Android Auto（实验）"),
    ;

    companion object {
        /** prefKey → 枚举，未知值回落 CARPLAY（防止历史脏数据 / 未来版本降级）。 */
        fun fromPrefKey(key: String?): LinkProtocol =
            entries.firstOrNull { it.prefKey == key } ?: CARPLAY
    }
}
