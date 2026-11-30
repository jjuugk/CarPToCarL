package io.github.shaonialife.carptocar.bt

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import androidx.annotation.RequiresApi
import io.github.shaonialife.carptocar.util.DebugFileLog

/**
 * 系统伴生设备的回调接收者（2026-11-30）。
 *
 * 清单声明 `BIND_COMPANION_DEVICE_SERVICE` + `android.companion.CompanionDeviceService`
 * intent-filter；系统按 association 直接绑定本服务，因此冷启动、锁屏、进程被杀都能收到。
 *
 * 回调里**不建链**：与 ACL 广播一样，只把事件交给 [CarApproachWake]，由它统一判定后
 * 拉起 MainActivity。1.2.2 实车结论——后台直连握手能过但车机收不到数据——对伴生通道
 * 同样成立，FGS 后台启动豁免只是保活，不能替代 Activity 上的 CarLife 接管/编码/授权。
 *
 * API 31/32 用 `onDeviceAppeared(String)`，33+ 用 `AssociationInfo` 重载；两个都覆写，
 * 由系统按版本挑选。
 */
class CarCompanionService : CompanionDeviceService() {
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(address: String) {
        DebugFileLog.append(this, "COMPANION: 系统回调 onDeviceAppeared(String) addr=$address")
        CarCompanionWake.onAppeared(this, address)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        val address = associationInfo.deviceMacAddress?.toString() ?: return
        DebugFileLog.append(this, "COMPANION: 系统回调 onDeviceAppeared(AssociationInfo) addr=$address")
        CarCompanionWake.onAppeared(this, address)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onDeviceDisappeared(address: String) {
        DebugFileLog.append(this, "COMPANION: 关联设备离开 addr=$address（收摊仍由 ACL_DISCONNECTED 负责）")
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        val address = associationInfo.deviceMacAddress?.toString() ?: return
        DebugFileLog.append(this, "COMPANION: 关联设备离开 addr=$address（收摊仍由 ACL_DISCONNECTED 负责）")
    }
}
