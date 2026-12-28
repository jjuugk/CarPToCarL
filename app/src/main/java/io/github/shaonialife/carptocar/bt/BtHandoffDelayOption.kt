package io.github.shaonialife.carptocar.bt

import android.content.Context

/**
 * 延迟关闭蓝牙 · CarLife 链接稳定性测试开关（默认开；关 = 原行为）。
 *
 * ## 原行为（关）
 *
 * 首个 `RECORD 200 OK` 后立刻按 Apple Table 23-26 发 `POST /command disableBluetooth`，
 * 通知车机把 iAP2 控制通道从经典蓝牙交接到 Wi-Fi，并由 [BtSessionGate] 禁止反向补拨。
 *
 * ## 默认行为（开，稳定性测试）
 *
 * `RECORD 200 OK` 后不立刻发 `disableBluetooth`，而是先给 Wi-Fi iAP2 与 CarLife 源
 * 留出 [BtHandoffDelayPolicy.DELAY_MS] 的稳定窗口；窗口内若本会话 CarLife 已送达帧数
 * **超过** [BtHandoffDelayPolicy.FRAME_FAST_PATH] 帧，说明源已稳定出帧，立刻按原版交接，
 * 不再等待。窗口到点或提前达标后仍走原来的 `postDisableBluetooth()` + `markBluetoothHandedOff()`，
 * 会话取消/换代则立即退出，不会多等。
 *
 * 用途：验证「交接太早、经典蓝牙 ACL 断开过快」是否通过厂商车联宿主 App 间接触发
 * CarLife 无帧输出。默认开启是有意的行为变更；需要严格逐字节原行为时手动关掉此项。
 */
object BtHandoffDelayOption {
    private const val PREFS_NAME = "settings"
    private const val KEY = "bt_handoff_delay_v1"
    private const val DEFAULT_ENABLED = true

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
            "延迟关闭蓝牙 · CarLife 链接稳定性测试（默认开）：" +
                "开启后 RECORD 成功先等 ${BtHandoffDelayPolicy.DELAY_MS / 1000} 秒再交接蓝牙到 Wi-Fi；" +
                "若本会话 CarLife 已送达 > ${BtHandoffDelayPolicy.FRAME_FAST_PATH} 帧则立刻按原版交接。" +
                "关闭则恢复原行为（RECORD 后立即交接）。下次连接起效。"
}

/** 纯判定：返回交接前需要等待的毫秒数（0 = 立刻按原版发）。 */
internal object BtHandoffDelayPolicy {
    const val DELAY_MS = 4_000L
    const val FRAME_FAST_PATH = 10L

    fun delayMs(
        optionEnabled: Boolean,
        deliveredFrames: Long,
    ): Long =
        if (!optionEnabled || deliveredFrames > FRAME_FAST_PATH) 0L else DELAY_MS

    /**
     * 结合「保持蓝牙连接」开关的交接判定。
     *
     * `@return null` = 跳过本次蓝牙 → Wi-Fi 交接（不发 `disableBluetooth`，也不置位
     * `BtSessionGate.bluetoothHandedOff`）；`0L` = 立即按原版交接；`>0` = 等待窗口后再交接。
     */
    fun delayMsOrNull(
        keepConnected: Boolean,
        optionEnabled: Boolean,
        deliveredFrames: Long,
    ): Long? = if (keepConnected) null else delayMs(optionEnabled, deliveredFrames)
}
