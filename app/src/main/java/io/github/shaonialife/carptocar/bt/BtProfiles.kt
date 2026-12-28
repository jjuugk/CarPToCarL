package io.github.shaonialife.carptocar.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.shaonialife.carptocar.util.DebugFileLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 蓝牙「**只配对、不连接**」策略。
 *
 * 奥迪 MIB3 实测（2026-10-18，用户报告）：手机与车机处于蓝牙**已连接**状态
 * （HFP 通话 / A2DP 媒体配置文件在线）时，车机不开放无线 CarPlay 的 iAP2 服务
 * 窗口——表现为 `BT-C: 连接失败（车机未就绪或不在无线配对窗口）` 每 3 秒重试。
 * 真 iPhone 的无线 CarPlay 也不依赖这些配置文件：控制通道走 iAP2 RFCOMM（独立
 * SDP 服务），声音走 WiFi 上的 AirPlay。因此正确形态是：**系统级配对 + iAP2
 * RFCOMM，其余配置文件一律不连**。
 *
 * 实现说明：`BluetoothHeadset/A2dp/LeAudio.disconnect(BluetoothDevice)` 是
 * **@SystemApi**——编译期不可见，但运行时注解只要求 `BLUETOOTH_CONNECT`
 * （本应用已持有），因此反射可调。查询状态用公开的 `getProfileProxy` +
 * `connectedDevices`（需要主 Looper，应用进程有）。
 *
 * 曾试过把这段挪到 Shizuku UserService（shell uid）执行，实测不可行：
 * UserService 里 `BluetoothManager.getAdapter()` 返回 null（无主 Looper 的应用
 * 上下文），查询恒为「未连接」，反而掩盖真实状态。故固定在应用进程内做。
 */
object BtProfiles {
    private const val TAG = "BT-PROFILE"

    /** 守卫一直拿不到对端地址时，空转多久就收工（毫秒）。 */
    private const val NO_PEER_GIVE_UP_MILLIS = 60_000L

    /** 关心的配置文件（按断开优先级排列）。 */
    private val profiles: List<Int> =
        listOf(
            BluetoothProfile.HEADSET,
            BluetoothProfile.A2DP,
            BluetoothProfile.LE_AUDIO,
        )

    /** 仅媒体音频配置文件——「保持蓝牙连接」开关打开时只断这两项，保留通话(HFP)。 */
    private val mediaProfiles: List<Int> =
        listOf(
            BluetoothProfile.A2DP,
            BluetoothProfile.LE_AUDIO,
        )

    /**
     * 本轮应断开的配置文件清单（纯逻辑，便于单测）。
     *
     * [BtKeepConnectedOption] 打开时只选媒体音频，通话(HFP)与 iAP2 RFCOMM 控制通道常连；
     * 关闭时保持原行为（三项全断）。
     */
    internal fun profilesToDrop(keepConnected: Boolean): List<Int> =
        if (keepConnected) mediaProfiles else profiles

    private fun profileName(profile: Int): String =
        when (profile) {
            BluetoothProfile.HEADSET -> "通话(HFP)"
            BluetoothProfile.A2DP -> "音频(A2DP)"
            BluetoothProfile.LE_AUDIO -> "低功耗音频(LE)"
            else -> "profile#$profile"
        }

    /** profile id → 已获取的代理（进程内复用；代理本身无会话状态）。 */
    private val proxies = HashMap<Int, BluetoothProfile>()

    /**
     * 蓝牙服务重启日志的节流时间戳（2026-11-21 诊断）。
     *
     * onServiceDisconnected 会在蓝牙栈重启时对每个 profile 都回调一次，不节流会一次刷 3 行；
     * 这里按进程时间限流，保证「有一次重启」这件事可见，又不淹没断开动作的时间线。
     */
    @Volatile
    private var lastServiceLostLogAt = 0L

    /** 该地址当前在线（已连接）的配置文件名称。 */
    fun connectedNames(
        context: Context,
        address: String,
    ): List<String> =
        connectedProfileIds(context, address, profiles).map(::profileName)

    /** 指定配置文件集合中，该地址当前在线的 id。 */
    private fun connectedProfileIds(
        context: Context,
        address: String,
        ids: List<Int>,
    ): List<Int> =
        ids.filter { id ->
            val p = proxy(context, id) ?: return@filter false
            try {
                @Suppress("DEPRECATION")
                p.connectedDevices.any { it.address.equals(address, ignoreCase = true) }
            } catch (_: Throwable) {
                false
            }
        }

    /**
     * 仅断开该设备的媒体音频（A2DP / LE_AUDIO），**保留通话(HFP)与 iAP2 RFCOMM 控制链路**。
     *
     * 用于 [BtKeepConnectedOption]：经典蓝牙不交接、通话不断，但车机媒体音频必须让位给
     * CarPlay 音频流。与 [disconnectAddress] 的关键差别是**绝不**升级到设备级
     * `BluetoothDevice.disconnect()`——那会连同整条 ACL、HFP 与 RFCOMM 一起拆掉。
     *
     * @return 断开前在线的媒体音频配置文件名称（空 = 本来就没连，无需动作）
     */
    fun disconnectMediaAudio(
        context: Context,
        address: String,
    ): List<String> {
        val beforeIds =
            try {
                connectedProfileIds(context, address, mediaProfiles)
            } catch (_: SecurityException) {
                return emptyList()
            }
        if (beforeIds.isEmpty()) return emptyList()
        val before = beforeIds.map(::profileName)
        val device = remoteDevice(context, address)
        adapterState(context)?.let { state ->
            DebugFileLog.append(
                context,
                "BT-PROFILE: 请求断开媒体音频 $before · 适配器态=${stateName(state)} · $address",
            )
        }
        for (id in beforeIds) {
            val proxy = proxy(context, id)
            if (proxy != null && device != null) disconnectProfile(proxy, device)
        }
        val deadline = SystemClock.uptimeMillis() + 1_500L
        while (SystemClock.uptimeMillis() < deadline) {
            if (connectedProfileIds(context, address, mediaProfiles).isEmpty()) break
            try {
                Thread.sleep(120)
            } catch (_: InterruptedException) {
                break
            }
        }
        return before
    }

    /**
     * 尽力断开该设备的全部配置文件连接。
     *
     * @return 断开前在线的配置文件（空 = 本来就没连接，无需任何动作）
     */
    fun disconnect(
        context: Context,
        device: BluetoothDevice,
    ): List<String> {
        val address =
            try {
                device.address
            } catch (_: SecurityException) {
                return emptyList()
            }
        return disconnectAddress(context, address, device)
    }

    /** 同 [disconnect]，只给地址（守卫按地址轮询时用）。 */
    fun disconnectAddress(
        context: Context,
        address: String,
        deviceHint: BluetoothDevice? = null,
    ): List<String> {
        val before = connectedNames(context, address)
        if (before.isEmpty()) return emptyList()
        val device = deviceHint ?: remoteDevice(context, address)
        // 2026-11-21 诊断：记下断开动作发生时的蓝牙适配器状态 + 时间戳。判「断 HFP 会不会
        // 把手机蓝牙栈踢重启」就靠这条和 BT-STATE 广播、onServiceDisconnected 三者对齐：
        // 若断开后紧跟着 TURNING_OFF / service 断开，则假设成立。
        adapterState(context)?.let { state ->
            DebugFileLog.append(
                context,
                "BT-PROFILE: 请求断开 $before · 适配器态=${stateName(state)} · $address",
            )
        }
        for (id in profiles) {
            if (profileName(id) !in before) continue
            val proxy = proxy(context, id)
            if (proxy != null && device != null) disconnectProfile(proxy, device)
        }
        if (!awaitDisconnected(context, address, 1_500L) && device != null) {
            // 配置级断开未生效（个别 ROM 限流）：设备级断开兜底（@hide，同样只要求
            // BLUETOOTH_CONNECT）。车载/耳机当前连接的设备可能被一并断开，属预期。
            // 这一步是「断 HFP 却把整机蓝牙带崩」的最大嫌疑点，单独记一行。
            DebugFileLog.append(context, "BT-PROFILE: 配置级断开超时 → 升级为设备级 disconnect() 兜底")
            runCatching { BluetoothDevice::class.java.getMethod("disconnect").invoke(device) }
            awaitDisconnected(context, address, 500L)
        }
        return before
    }

    /** 蓝牙适配器当前状态；读不到返回 null（日志里缺一行无妨，不能因此中断断开动作）。 */
    private fun adapterState(context: Context): Int? =
        try {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
                ?.adapter
                ?.state
        } catch (_: Throwable) {
            null
        }

    /** 适配器状态值 → 可读名，纯函数。 */
    internal fun stateName(state: Int): String =
        when (state) {
            BluetoothAdapter.STATE_OFF -> "OFF(10)"
            BluetoothAdapter.STATE_TURNING_ON -> "TURNING_ON(11)"
            BluetoothAdapter.STATE_ON -> "ON(12)"
            BluetoothAdapter.STATE_TURNING_OFF -> "TURNING_OFF(13)"
            else -> "UNKNOWN($state)"
        }

    /**
     * 音频配置守卫：**建链期持续**把该设备的 HFP/A2DP 断开（2026-11-08 按宝马 fork 移植）。
     *
     * 为什么一次性 [disconnect] 不够：车机（以及它那一侧的蓝牙栈）会在我们断开后
     * 自己把配置文件再拉回来——宝马 NBT EVO + 荣耀实测，握手期会有 2~4 分钟的
     * 「连上又断」循环，期间车机只要看到 HFP/A2DP 在线就不开放 iAP2 窗口。所以要在
     * 整段建链期反复确认它没被拉起来，iAP2 会话一建立（或用户断开）就收工。
     *
     * ## 2026-11-19 收紧（v1.2.70 之后）
     *
     * 原实现只在**循环头**看退出条件，而一次 `connectedNames()` + `disconnectAddress()`
     * 往返可以花 1~2 秒（代理查询 + 等断开确认 + 设备级兜底）。这几百毫秒里首帧完全
     * 可能已经到了、CarPlay 端点也已经拿到，于是守卫还是把已经连上的 HFP/A2DP 掐了
     * 一次——用户听到的就是「声音在车机和手机之间来回跳」。现在两点改了：
     * 1. **断开前二次确认**：真到要动手那一刻再看一次 [shouldStop]，命中就保持在线；
     * 2. **退出原因显式化**：[stopLabel] 由调用方给出「哪个条件让它收的工」，
     *    日志里能一眼区分「用户断开 / iAP2 bring-up / 端点拿到 / 已在推流」。
     *
     * 跑在独立后台线程上；本方法阻塞到退出为止，返回「实际断开了几次」。
     */
    fun guardAudioProfiles(
        context: Context,
        addressProvider: () -> String?,
        shouldStop: () -> Boolean,
        onEvent: (String) -> Unit,
        stopLabel: () -> String = { "会话已激活" },
        /** 本轮 RFCOMM 是否已连入；连入即收工，不再踢 HFP/A2DP。 */
        controlConnected: () -> Boolean = { false },
    ): Int {
        val started = SystemClock.uptimeMillis()
        var drops = 0
        var idlePolls = 0
        val targetProfiles = profilesToDrop(BtKeepConnectedOption.enabled)
        // 断开一次之后不再按固定轮询追踢：车机把 HFP/A2DP 拉回来的间隔比 POLL 还短时，
        // 「连上→被断→ACL 掉→RFCOMM 建链失败→再拉回」会锁死成死循环（MGU-81 一轮 13 次）。
        var sleepMillis = AudioProfileGuardPolicy.POLL_MILLIS
        onEvent(
            "BT-GUARD: 开始盯音频配置文件" +
                (if (BtKeepConnectedOption.enabled) "（仅媒体音频 A2DP/LE，保留通话 HFP）" else "") +
                "（每 ${AudioProfileGuardPolicy.POLL_MILLIS}ms 一次，" +
                "最多断开 ${AudioProfileGuardPolicy.MAX_DROPS} 次且逐次退避，" +
                "上限 ${AudioProfileGuardPolicy.MAX_MILLIS / 1000}s，iAP2 会话建立即收工）",
        )
        while (true) {
            if (shouldStop()) {
                onEvent("BT-GUARD: ${stopLabel()} → 立即收工（本次共断开 $drops 次）")
                return drops
            }
            // 车机已经连进 iAP2 服务：守卫的使命到此为止。我们以前等的是更晚的
            // iap2Ready，卡在 0x4300 ACK 时会一直踢 HFP（08:17 那轮 90 秒踢 6 次），
            // 而踢 HFP 会带 ACL 一起断，只会让控制链路更不稳。
            if (controlConnected()) {
                onEvent("BT-GUARD: RFCOMM 已连入 → 立即收工（本次共断开 $drops 次）")
                return drops
            }
            val elapsed = SystemClock.uptimeMillis() - started
            if (!AudioProfileGuardPolicy.shouldKeepGuarding(elapsed, drops)) {
                onEvent(
                    "BT-GUARD: " +
                        (if (drops >= AudioProfileGuardPolicy.MAX_DROPS) "已断开 $drops 次达到上限，不再追踢" else
                            "已盯满 ${AudioProfileGuardPolicy.MAX_MILLIS / 1000}s") +
                        " → 收工（本次共断开 $drops 次）——把蓝牙控制权交回车机",
                )
                return drops
            }
            val address = addressProvider()
            if (address == null) {
                // 还没有对端（没指定目标、也还没建链）：空转 60 秒就收工，别留一条
                // 白睡的线程跑到 5 分钟上限。
                idlePolls++
                if (idlePolls * AudioProfileGuardPolicy.POLL_MILLIS >= NO_PEER_GIVE_UP_MILLIS) {
                    onEvent("BT-GUARD: 一直没有对端可盯（未指定目标、也没建链）→ 收工")
                    return drops
                }
            } else {
                idlePolls = 0
                val before = connectedProfileIds(context, address, targetProfiles).map(::profileName)
                if (before.isNotEmpty()) {
                    // 二次确认（并再查一次 RFCOMM）：这几步本身要几十~几百毫秒，
                    // 车机可能刚好在这期间连进来。连接既已建立就别再动它——
                    // 保持现有配置文件，别在控制链路刚起来时把车机的音频路径掐断。
                    val connectedNow = controlConnected()
                    if (shouldStop() || connectedNow) {
                        onEvent(
                            "BT-GUARD: ${if (connectedNow) "RFCOMM 已连入" else stopLabel()} → " +
                                "取消本次断开（${before.joinToString("/")} 保持在线），" +
                                "收工（本次共断开 $drops 次）",
                        )
                        return drops
                    }
                    val dropped =
                        if (BtKeepConnectedOption.enabled) {
                            disconnectMediaAudio(context, address)
                        } else {
                            disconnectAddress(context, address)
                        }
                    if (dropped.isNotEmpty()) {
                        drops++
                        onEvent(
                            "BT-GUARD: 车机把 ${dropped.joinToString("/")} 拉回来了 → " +
                                "再次断开（第 $drops 次）",
                        )
                        // 硬上限：RFCOMM 连入后最多再踢 1 次，防「查询→断开」竞态里
                        // 守卫追着刚建好的控制链路继续踢（bmw134 的 ACL 抖动）。
                        if (controlConnected() && drops >= AudioProfileGuardPolicy.MAX_DROPS_AFTER_RFCOMM) {
                            onEvent("BT-GUARD: RFCOMM 已连入且已断开 $drops 次 → 提前收工")
                            return drops
                        }
                        if (drops >= AudioProfileGuardPolicy.MAX_DROPS) {
                            onEvent(
                                "BT-GUARD: 连续断开 $drops 次仍没等到 iAP2/RFCOMM → 停止追踢" +
                                    "（再踢只会把 ACL 一起打掉，车机永远建不成控制链路）",
                            )
                            return drops
                        }
                        sleepMillis = AudioProfileGuardPolicy.sleepAfterDrop(drops)
                    }
                }
            }
            try {
                Thread.sleep(sleepMillis)
                // 只在「刚断开」的那一轮退避；没动手的轮次回到常规轮询，别把窗口整个拖长
                sleepMillis = AudioProfileGuardPolicy.POLL_MILLIS
            } catch (_: InterruptedException) {
                onEvent("BT-GUARD: 线程被中断 → 收工（本次共断开 $drops 次）")
                return drops
            }
        }
    }

    /** 断开后仍在线的配置文件（用于日志判断是否真的断开）。 */
    fun stillConnected(
        context: Context,
        address: String,
    ): List<String> = connectedNames(context, address)

    private fun awaitDisconnected(
        context: Context,
        address: String,
        timeoutMillis: Long,
    ): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (connectedNames(context, address).isEmpty()) return true
            try {
                Thread.sleep(120)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return connectedNames(context, address).isEmpty()
    }

    @SuppressLint("MissingPermission")
    private fun remoteDevice(
        context: Context,
        address: String,
    ): BluetoothDevice? =
        try {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
                ?.adapter
                ?.getRemoteDevice(address)
        } catch (_: Throwable) {
            null
        }

    private fun proxy(
        context: Context,
        profile: Int,
    ): BluetoothProfile? {
        synchronized(proxies) { proxies[profile]?.let { return it } }
        val adapter =
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
                ?.adapter
                ?: return null
        val latch = CountDownLatch(1)
        val ref = AtomicReference<BluetoothProfile?>(null)
        val requested =
            try {
                adapter.getProfileProxy(
                    context.applicationContext,
                    object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(
                            id: Int,
                            service: BluetoothProfile,
                        ) {
                            ref.set(service)
                            latch.countDown()
                        }

                        override fun onServiceDisconnected(id: Int) {
                            // 蓝牙服务重启后旧代理失效：清缓存，下次重新获取
                            synchronized(proxies) { proxies.remove(id) }
                            // 2026-11-21 诊断：profile 代理被系统收回 = 蓝牙栈重了的直接信号
                            // （通常伴随 com.android.bluetooth 进程重启）。节流后记一行，
                            // 用来和断开动作的时间戳对齐。
                            val now = SystemClock.uptimeMillis()
                            if (now - lastServiceLostLogAt > 3_000L) {
                                lastServiceLostLogAt = now
                                DebugFileLog.append(
                                    context.applicationContext,
                                    "BT-PROFILE: profile 服务断开（${profileName(id)}）——蓝牙栈重启信号",
                                )
                            }
                            latch.countDown()
                        }
                    },
                    profile,
                )
            } catch (_: Throwable) {
                false
            }
        if (!requested) return null
        // `getProfileProxy` 的回调经**主线程 Handler** 投递：若本方法跑在主线程，
        // 回调永远无法执行 → 必然白等到超时（1.2s）并返回 null。宁可显式失败也不
        // 静默卡顿——调用方必须转到后台线程（本对象所有入口都是后台调用）。
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            Log.w(TAG, "proxy() 在主线程调用——getProfileProxy 回调会被阻塞，返回 null")
            return null
        }
        if (!latch.await(1_200, TimeUnit.MILLISECONDS)) return null
        return ref.get()?.also { synchronized(proxies) { proxies[profile] = it } }
    }

    /**
     * 断开某配置文件的连接。`disconnect(BluetoothDevice)` 是 @SystemApi（编译期
     * 不可见），反射调用；失败不抛，由调用方按最终状态判定。
     */
    private fun disconnectProfile(
        proxy: BluetoothProfile,
        device: BluetoothDevice,
    ): Boolean =
        try {
            proxy.javaClass
                .getMethod("disconnect", BluetoothDevice::class.java)
                .invoke(proxy, device)
                ?.let { it as? Boolean }
                ?: true
        } catch (_: Throwable) {
            false
        }
}

/**
 * [BtProfiles.guardAudioProfiles] 的节奏与上限（纯逻辑，便于单测）。
 *
 * 轮询取 1.5 秒：车机把 HFP 拉回来到它真正听到「在线」之间通常只有几百毫秒，
 * 间隔再长就会漏掉；再短则每次都要走一遍 `getProfileProxy` 查询，白耗电。
 *
 * 上限 5 分钟：宝马 fork 实测的抖动窗口是 2~4 分钟，留 1 分钟余量。到点还在抖
 * 说明这条路走不通（车机根本不打算开 iAP2 窗口），继续断只会让用户看着蓝牙
 * 反复连断，不如停下来把控制权交回去。
 *
 * ## 2026-11-23 加次数上限与退避（MGU-81「无限重启」日志）
 *
 * 原实现唯一的上限是 5 分钟，中间可以毫无代价地踢几十次。MGU-81 那轮实测在
 * RFCOMM 连入前踢了 13 次：车机每次把 HFP/A2DP 拉回来我们都立刻再断，ACL 只活
 * 1~3 秒，控制链路根本建不起来，车机随后把整套 CarPlay 服务撤掉重开。现在
 * 3 次封顶，且每次断开后按 3/6/12 秒退避——给车机一个能建链的安静窗口。
 */
object AudioProfileGuardPolicy {
    const val POLL_MILLIS = 1_500L
    const val MAX_MILLIS = 300_000L

    /** 一轮守卫主动断开 HFP/A2DP 的次数上限（MGU-81 实测 13 次，远超合理范围）。 */
    const val MAX_DROPS = 3

    /** RFCOMM 连入后最多再踢 1 次（竞态兜底；正常路径一连入就收工）。 */
    const val MAX_DROPS_AFTER_RFCOMM = 1

    /** 第 n 次断开后的退避（毫秒）；超出数组长度沿用最后一档。 */
    private val DROP_BACKOFF_MILLIS = longArrayOf(3_000L, 6_000L, 12_000L)

    /** 守卫是否还该继续盯：从开始计时起，未到时间上限就一直盯。 */
    fun shouldKeepGuarding(
        elapsedMillis: Long,
        maxMillis: Long = MAX_MILLIS,
    ): Boolean = elapsedMillis < maxMillis

    /** 时间 + 次数双上限：任一到点都收工。 */
    fun shouldKeepGuarding(
        elapsedMillis: Long,
        drops: Int,
        maxMillis: Long = MAX_MILLIS,
        maxDrops: Int = MAX_DROPS,
    ): Boolean = elapsedMillis < maxMillis && drops < maxDrops

    /** 断开 [drops] 次后下一次轮询前要等多久；未断开过时用常规轮询间隔。 */
    fun sleepAfterDrop(drops: Int): Long =
        if (drops <= 0) POLL_MILLIS
        else DROP_BACKOFF_MILLIS[(drops - 1).coerceAtMost(DROP_BACKOFF_MILLIS.lastIndex)]
}
