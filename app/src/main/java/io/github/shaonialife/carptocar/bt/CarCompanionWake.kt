package io.github.shaonialife.carptocar.bt

import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import io.github.shaonialife.carptocar.util.DebugFileLog
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 系统伴生设备 presence 主通道（2026-11-30，Android 12+）。
 *
 * 关联目标车机后调用 [CompanionDeviceManager.startObservingDevicePresence]，车机蓝牙
 * 连上时系统直接绑定 [CarCompanionService] 并投递 `onDeviceAppeared`——进程被杀、锁屏
 * 都能收到，且自带后台启动前台服务豁免。这是比 ACL 广播更可靠的主通道。
 *
 * ## 两条红线
 *
 * 1. **回调不建链**。1.2.2 实车结论：后台直连握手能过但车机收不到数据（CarLife 7240
 *    接管、编码器、MediaProjection 授权都挂在 Activity 上）。所以 [onAppeared] 只把
 *    事件交给 [CarApproachWake]，由它走 `MainActivity + EXTRA_CAR_APPROACH`。
 * 2. **关联必须用户确认**。`associate()` 会弹系统对话框，且受「目标车机」严格绑定；
 *    关掉自动启动开关时 [sync] 会停掉系统观察，换车机时解除旧关联。
 *
 * API 兼容：presence 观察与 `onDeviceAppeared(String)` 都是 API 31 起；API 33 增加
 * `AssociationInfo` 重载与 `myAssociations`。这里两条路都覆盖，minSdk 31 可用。
 * 参考实现 `.tmp/hypercar/CarCompanionWake.kt` 把 supported() 卡在 33 是保守做法，
 * 本项目为了覆盖 Android 12 自行做了双分支。
 */
object CarCompanionWake {
    /** 系统关联确认对话框的 requestCode。 */
    const val REQUEST_ASSOCIATION = 4401

    private const val ASSOCIATION_TIMEOUT_MILLIS = 30_000L

    // 懒创建：object 初始化期构造 Looper Handler 会在 JVM 单测里崩掉引用它的类初始化。
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val associating = AtomicBoolean(false)
    private var timeout: Runnable? = null

    // minSdk 31 已经覆盖 Android 12，只需看系统是否带 companion device setup 特性。
    fun supported(context: Context): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    private fun manager(context: Context): CompanionDeviceManager? = context.getSystemService(CompanionDeviceManager::class.java)

    /** 本应用已关联的全部设备地址（大写，便于大小写不敏感比对）。 */
    fun associatedAddresses(context: Context): Set<String> {
        if (!supported(context)) return emptySet()
        val cdm = manager(context) ?: return emptySet()
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.myAssociations
                    .mapNotNull { it.deviceMacAddress?.toString()?.uppercase(Locale.ROOT) }
                    .toSet()
            } else {
                @Suppress("DEPRECATION")
                cdm.associations.map { it.uppercase(Locale.ROOT) }.toSet()
            }
        }.getOrElse {
            DebugFileLog.append(context, "COMPANION: 读取系统关联列表失败（${it.javaClass.simpleName}）")
            emptySet()
        }
    }

    fun isAssociated(context: Context): Boolean {
        val target = TargetDevicePrefs.get(context) ?: return false
        return associatedAddresses(context).any { it.equals(target.address, ignoreCase = true) }
    }

    /**
     * 设置页显式发起关联。成功/失败都通过 [result] 回传文案，不能在后台静默关联。
     *
     * @param pending 把系统给的 IntentSender 交给 Activity 调 `startIntentSenderForResult`
     */
    fun associate(
        context: Context,
        pending: (IntentSender) -> Unit,
        result: (String) -> Unit,
    ): Boolean {
        if (!supported(context)) {
            result("此功能需要 Android 12+ 且系统支持伴生设备")
            return false
        }
        val target =
            TargetDevicePrefs.get(context)
                ?: run {
                    result("请先在下方「蓝牙配对」里指定目标车机")
                    return false
                }
        if (!CarApproachPrefs.enabled(context)) {
            result("请先开启「靠近车机自动启动」")
            return false
        }
        if (!associating.compareAndSet(false, true)) {
            result("系统授权正在处理中，请先完成或取消当前申请")
            return false
        }
        val cdm =
            manager(context)
                ?: run {
                    associating.set(false)
                    result("系统伴生设备服务不可用")
                    return false
                }
        timeout =
            Runnable {
                if (associating.compareAndSet(true, false)) {
                    result("增强发现授权超时，请确认车机蓝牙已开启后重试")
                }
            }.also { mainHandler.postDelayed(it, ASSOCIATION_TIMEOUT_MILLIS) }

        val filter = BluetoothDeviceFilter.Builder().setAddress(target.address).build()
        val request =
            AssociationRequest
                .Builder()
                .addDeviceFilter(filter)
                .setSingleDevice(true)
                .build()
        val callback =
            object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) {
                    if (!associating.get()) return
                    runCatching { pending(intentSender) }.onFailure { finish(context, "无法打开系统确认：${it.message}", result) }
                }

                @RequiresApi(Build.VERSION_CODES.TIRAMISU)
                override fun onAssociationCreated(associationInfo: AssociationInfo) {
                    val address = associationInfo.deviceMacAddress?.toString()
                    if (address == null || !address.equals(target.address, ignoreCase = true)) {
                        runCatching { cdm.disassociate(associationInfo.id) }
                        finish(context, "关联到的不是目标车机，已解除，请重试", result)
                        return
                    }
                    sync(context)
                    finish(context, "增强发现已授权，车机出现时系统会直接唤醒本应用", result)
                }

                override fun onFailure(error: CharSequence?) {
                    finish(context, "关联未完成：${error ?: "系统未找到车机"}", result)
                }
            }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // 带 Executor 的重载是 API 33 才有的（lint 会拦 API 31 调用）。
                cdm.associate(request, context.mainExecutor, callback)
            } else {
                // API 31/32 只能走带 Handler 的旧重载；回调完成后由 onActivityResult 收口。
                @Suppress("DEPRECATION")
                cdm.associate(request, callback, mainHandler)
            }
        }.onFailure { finish(context, "无法关联车机：${it.message}", result) }
        return true
    }

    /**
     * 系统确认对话框返回后调用（API 31/32 没有 `onAssociationCreated` 回调，
     * 只能在这里读系统关联列表判断是否真的建好了）。
     */
    fun onAssociationResult(
        context: Context,
        result: (String) -> Unit,
    ) {
        val target = TargetDevicePrefs.get(context) ?: return
        val ok = associatedAddresses(context).any { it.equals(target.address, ignoreCase = true) }
        if (!ok) {
            finish(context, "未检测到目标车机的伴生关联，请重试", result)
            return
        }
        sync(context)
        finish(context, "增强发现已授权，车机出现时系统会直接唤醒本应用", result)
    }

    private fun finish(
        context: Context,
        message: String,
        result: (String) -> Unit,
    ) {
        timeout?.let { mainHandler.removeCallbacks(it) }
        timeout = null
        associating.set(false)
        DebugFileLog.append(context, "COMPANION: $message")
        result(message)
    }

    /**
     * 按「目标车机 + 自动启动开关」同步系统观察状态；非目标关联一律解除。
     * 在开关切换、目标车机变更、应用启动时调用。
     */
    @Suppress("DEPRECATION")
    fun sync(context: Context): Boolean {
        if (!supported(context)) return false
        val cdm = manager(context) ?: return false
        val targetAddress = TargetDevicePrefs.get(context)?.address
        val enabled = CarApproachPrefs.enabled(context)
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                for (info in cdm.myAssociations) {
                    val address = info.deviceMacAddress?.toString() ?: continue
                    if (!address.equals(targetAddress, ignoreCase = true)) {
                        runCatching { cdm.stopObservingDevicePresence(address) }
                        runCatching { cdm.disassociate(info.id) }
                    } else if (enabled) {
                        cdm.startObservingDevicePresence(address)
                    } else {
                        cdm.stopObservingDevicePresence(address)
                    }
                }
            } else {
                for (address in cdm.associations) {
                    if (!address.equals(targetAddress, ignoreCase = true)) {
                        runCatching { cdm.stopObservingDevicePresence(address) }
                        runCatching { cdm.disassociate(address) }
                    } else if (enabled) {
                        cdm.startObservingDevicePresence(address)
                    } else {
                        cdm.stopObservingDevicePresence(address)
                    }
                }
            }
            true
        }.onFailure {
            DebugFileLog.append(
                context,
                "COMPANION: 系统观察更新失败（${it.javaClass.simpleName}）——继续用 ACL 广播兜底",
            )
        }.getOrDefault(false)
    }

    /** 设置页「取消关联」：停观察 + 解除全部关联。 */
    @Suppress("DEPRECATION")
    fun remove(context: Context): Boolean {
        if (!supported(context)) return false
        val cdm = manager(context) ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                for (info in cdm.myAssociations) {
                    info.deviceMacAddress?.toString()?.let { runCatching { cdm.stopObservingDevicePresence(it) } }
                    runCatching { cdm.disassociate(info.id) }
                }
            } else {
                for (address in cdm.associations) {
                    runCatching { cdm.stopObservingDevicePresence(address) }
                    runCatching { cdm.disassociate(address) }
                }
            }
            true
        }.onFailure {
            DebugFileLog.append(context, "COMPANION: 解除关联失败（${it.javaClass.simpleName}）")
        }.getOrDefault(false)
    }

    /** 系统回调：只做「是不是目标车机 + 关联还在不在」两道校验，然后交给统一入口。 */
    @Synchronized
    fun onAppeared(
        context: Context,
        address: String,
    ) {
        val target = TargetDevicePrefs.get(context) ?: return
        if (!CarApproachPrefs.enabled(context)) return
        if (!address.equals(target.address, ignoreCase = true)) return
        // 用户刚取消关联时系统可能还有一条迟到回调，别把它当新的靠近。
        if (!associatedAddresses(context).any { it.equals(address, ignoreCase = true) }) return
        DebugFileLog.append(context, "COMPANION: 目标车机出现，交给统一唤醒入口 addr=$address")
        CarApproachWake.onCarAppeared(context, address, CarApproachWake.Source.COMPANION)
    }

    /** 设置页说明文案。 */
    fun status(context: Context): String =
        when {
            !supported(context) -> "此设备不支持系统伴生设备唤醒（需要 Android 12+）"
            TargetDevicePrefs.get(context) == null -> "请先指定目标车机，再申请系统关联"
            isAssociated(context) ->
                if (CarApproachPrefs.enabled(context)) {
                    "已关联目标车机：锁屏/冷启动时系统直接唤醒本应用（不后台直连）"
                } else {
                    "已关联，开启「靠近车机自动启动」后生效"
                }
            else -> "未关联。关联后系统可直接唤醒本应用，比蓝牙广播更可靠"
        }
}
