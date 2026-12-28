package io.github.shaonialife.carptocar.bt

import android.content.Context

/**
 * 保持蓝牙连接（不做蓝牙 → Wi-Fi 交接）开关，**默认关**（关 = 原行为）。
 *
 * ## 原行为（关，默认）
 *
 * 首个加密 `RECORD 200 OK` 后按 Apple Table 23-26 发 `POST /command disableBluetooth`，
 * 通知车机把 iAP2 控制通道从经典蓝牙交接到 Wi-Fi，并由 [BtSessionGate] 禁止反向补拨。
 *
 * ## 开启后（参考 CarMode 3.0 的连接策略 + 媒体音频让位）
 *
 * **不发 `disableBluetooth`**，经典蓝牙 RFCOMM/iAP2 控制通道与通话(HFP)保持常连，
 * 也不置位 [BtSessionGate.markBluetoothHandedOff]（蓝牙没交接，对端断链仍按普通掉线恢复处理）。
 * 但**主动断开车机媒体音频(A2DP / LE_AUDIO)**：建链期只断媒体音频、RECORD 成功后再断一次，
 * 让位给 CarPlay 音频流；断开只用 profile 级接口，绝不升级到设备级 `disconnect()`
 * （否则会把 ACL、HFP 与 iAP2 一并拆掉）。
 * 优先级高于 [BtHandoffDelayOption]：打开时直接跳过延迟窗口与交接，避免白等。
 *
 * 用途：规避「交接太早、经典蓝牙 ACL 断开过快」间接触发厂商车联宿主 App（CarLife）
 * 掉线/无帧输出；代价是不属于规范完整交接，蓝牙通道持续占用，且对严格要求
 * Table 23-26 的车机可能与预期不同。下次连接起效。
 */
object BtKeepConnectedOption {
    private const val PREFS_NAME = "settings"
    private const val KEY = "bt_keep_connected_v1"
    internal const val DEFAULT_ENABLED = false

    /** 进程内当前值。启动时 [load] 一次；界面拨动时 [save] 立即改字段。 */
    @Volatile
    var enabled: Boolean = DEFAULT_ENABLED
        private set

    fun load(context: Context) {
        enabled = prefs(context).getBoolean(KEY, DEFAULT_ENABLED)
    }

    fun save(
        context: Context,
        value: Boolean,
    ) {
        enabled = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val label: String
        get() = if (enabled) "开" else "关"

    val note: String
        get() =
            "保持蓝牙连接（默认关）：开启后 RECORD 成功不发 disableBluetooth，" +
                "经典蓝牙控制通道与通话(HFP)常连，但主动断开车机媒体音频(A2DP/LE)让位给 CarPlay 音频；" +
                "优先于「延迟关闭蓝牙」。用于规避蓝牙 ACL 早断连累原厂车联宿主 App。" +
                "下次连接起效。"
}
