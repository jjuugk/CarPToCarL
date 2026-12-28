package io.github.shaonialife.carptocar.bt

import android.content.Context
import io.github.shaonialife.carptocar.carplay.iap2.AudiPpcSignature

/**
 * 蓝牙 iAP2 起步形态门控（1.3.27 全局响应方起步回退后的唯一特殊通道）。
 *
 * ## 背景
 *
 * 1.3.27（issue #29）把 [io.github.shaonialife.carptocar.carplay.transport.Iap2LinkChannel]
 * 的 `responderStart=true` 硬编码到了两条真车蓝牙链路：只发 DETECT marker，等车机先发 SYN。
 * 换代奥迪 PPC（A5L，`Audi_MMI_5247`）需要这个形态，但「等手机先发 SYN」的车机
 * （DiPlay / xcertplay 等）会双方互等 DETECT、直到协商超时。
 *
 * ## 策略（默认按 1.3.26 原版发起方起步，逐字节不动）
 *
 * 1. **已确认奥迪 PPC** → `responderStart=true`（响应方起步）；
 * 2. 非 PPC → 原版发起方起步（`engine.start()`，marker + SYN）；
 * 3. 原版起步**链路协商连续失败 ≥ [FAILURE_THRESHOLD] 次**（按对端持久化）→ 兜底切
 *    `responderStart=true` 并记住，供未知换代车机自愈，不影响其他已配对设备。
 *
 * 识别信号来自 [AudiPpcSignature]（0x1D01 参 4/5、mDNS TXT `fv`、AirPlay `/info`），
 * 只做门控，不改任何已跑通车型的首包与默认报文。
 */
object Iap2ResponderGate {
    /** 「失败 5 次以上」的阈值（连续 5 次原版起步未进入链路 NORMAL 即兜底）。 */
    const val FAILURE_THRESHOLD = 5

    private const val PREFS_NAME = "iap2_responder_gate_v1"
    private const val PREFIX_PPC = "ppc:"
    private const val PREFIX_FALLBACK = "fallback:"
    private const val PREFIX_FAILS = "fails:"
    private const val PREFIX_ADDR_TO_NAME = "a2n:"
    private const val PREFIX_NAME_TO_ADDR = "n2a:"

    /** 纯判定所需的一台对端状态。 */
    data class State(
        val ppc: Boolean = false,
        val fallback: Boolean = false,
        val failures: Int = 0,
    )

    data class Decision(
        val responderStart: Boolean,
        val reason: String,
        val failures: Int,
    )

    /** 纯状态机，供 JVM 单测直接覆盖门控与失败计数，不依赖 Android SharedPreferences。 */
    object Policy {
        fun decide(states: List<State>): Decision {
            val ppc = states.any { it.ppc }
            val fallback = states.any { it.fallback }
            val failures = states.maxOfOrNull { it.failures } ?: 0
            return when {
                ppc ->
                    Decision(
                        responderStart = true,
                        reason = "已识别奥迪 PPC（E³1.2/TQ3C/Exynos Auto V9）→ 响应方起步",
                        failures = failures,
                    )

                fallback || failures >= FAILURE_THRESHOLD ->
                    Decision(
                        responderStart = true,
                        reason = "原版发起方连续失败 $failures 次（≥$FAILURE_THRESHOLD）→ 兜底响应方起步",
                        failures = failures,
                    )

                else ->
                    Decision(
                        responderStart = false,
                        reason = "按原版发起方起步（未识别 PPC，连续失败 $failures/$FAILURE_THRESHOLD）",
                        failures = failures,
                    )
            }
        }

        /**
         * 一轮蓝牙 iAP2 会话结束后的状态更新。
         *
         * 只对「本轮按原版发起方起步」的会话计数：链路进入 NORMAL 清零，否则 +1；
         * 达到阈值时置 [State.fallback]，之后「继续直接发」不再被单次成功打回。
         * 已处于响应方起步的轮次不改计数（不能把特殊通道的失败算成「原版失败」）。
         */
        fun afterSession(
            state: State,
            responderStart: Boolean,
            linkEstablished: Boolean,
        ): State {
            if (responderStart) return state
            if (linkEstablished) return state.copy(failures = 0)
            val failures = state.failures + 1
            return state.copy(
                failures = failures,
                fallback = state.fallback || failures >= FAILURE_THRESHOLD,
            )
        }
    }

    @Volatile
    private var appContext: Context? = null

    fun load(context: Context) {
        appContext = context.applicationContext
    }

    /** 建链前调用：登记地址↔名字别名，并给出本轮起步形态。 */
    fun decide(
        address: String?,
        name: String?,
        log: (String) -> Unit = {},
    ): Decision {
        val ctx = appContext
        if (ctx == null) {
            return Decision(false, "门控未加载上下文，按原版发起方起步", 0)
        }
        notePeer(ctx, address, name)
        val keys = candidateKeys(ctx, address, name)
        val decision = Policy.decide(keys.map { readState(ctx, it) })
        if (decision.responderStart) {
            log("BT-IAP2: 起步形态=响应方（${decision.reason}）")
        } else {
            log("BT-IAP2: 起步形态=发起方（${decision.reason}）")
        }
        return decision
    }

    /** 0x1D01 身份到达时确认 PPC（按车机名反查已登记的地址，保证两端键一致）。 */
    fun onIdentification(
        ids: AudiPpcSignature.Ids,
        log: (String) -> Unit = {},
    ): Boolean {
        if (!AudiPpcSignature.matches(ids)) return false
        val ctx = appContext ?: return false
        val keys = LinkedHashSet<String>()
        ids.name?.let { normalizeName(it) }
            ?.takeIf { it.startsWith("Audi_MMI_", ignoreCase = true) }
            ?.let { nameKey ->
                keys += nameKey
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PREFIX_NAME_TO_ADDR + nameKey, null)
                ?.let { keys += it }
        }
        confirmPpc(ctx, keys, ids, log)
        return true
    }

    /** AirPlay `/info` 字段到达时确认 PPC（含 `bluetoothIDs`，可直接按地址落键）。 */
    fun onAirPlayInfo(
        root: Map<*, *>?,
        log: (String) -> Unit = {},
    ): Boolean {
        val ctx = appContext ?: return false
        val ids = AudiPpcSignature.fromInfoMap(root)
        if (!AudiPpcSignature.matches(ids)) return false
        val keys = LinkedHashSet<String>()
        @Suppress("UNCHECKED_CAST")
        val btIds = root?.get("bluetoothIDs") as? List<*> ?: emptyList<Any?>()
        btIds.mapNotNull { it?.toString()?.trim()?.uppercase()?.takeIf { mac -> MAC_REGEX.matches(mac) } }
            .forEach { keys += it }
        if (keys.isEmpty()) return false
        confirmPpc(ctx, keys, ids, log)
        return true
    }

    /** 一轮会话结束后按起步形态记账（只有原版起步的链路协商失败才计入 5 次）。 */
    fun onSessionEnded(
        address: String?,
        name: String?,
        responderStart: Boolean,
        linkEstablished: Boolean,
        log: (String) -> Unit = {},
    ) {
        val ctx = appContext ?: return
        val before = candidateKeys(ctx, address, name).map { readState(ctx, it) }
        val primaryKey = primaryKey(ctx, address, name) ?: return
        val beforePrimary = readState(ctx, primaryKey)
        val afterPrimary = Policy.afterSession(beforePrimary, responderStart, linkEstablished)
        if (afterPrimary == beforePrimary) return
        writeState(ctx, primaryKey, afterPrimary)
        val beforeDecision = Policy.decide(before)
        val afterDecision = Policy.decide(candidateKeys(ctx, address, name).map { readState(ctx, it) })
        if (!beforeDecision.responderStart && afterDecision.responderStart) {
            log("BT-IAP2: ★ ${afterDecision.reason}（下次连接起效）")
        }
    }

    // ---- 内部 ----

    private fun confirmPpc(
        ctx: Context,
        keys: Collection<String>,
        ids: AudiPpcSignature.Ids,
        log: (String) -> Unit,
    ) {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        keys.forEach { key ->
            editor.putBoolean(PREFIX_PPC + key, true)
            editor.putInt(PREFIX_FAILS + key, 0)
        }
        editor.apply()
        log("BT-IAP2: ★ 识别到奥迪 PPC（${AudiPpcSignature.describe(ids)}）→ 后续蓝牙 iAP2 响应方起步")
    }

    private fun notePeer(
        ctx: Context,
        address: String?,
        name: String?,
    ) {
        val addr = normalizeAddress(address) ?: return
        val nameKey = normalizeName(name) ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(PREFIX_ADDR_TO_NAME + addr, null) != nameKey ||
            prefs.getString(PREFIX_NAME_TO_ADDR + nameKey, null) != addr
        ) {
            prefs.edit()
                .putString(PREFIX_ADDR_TO_NAME + addr, nameKey)
                .putString(PREFIX_NAME_TO_ADDR + nameKey, addr)
                .apply()
        }
    }

    private fun candidateKeys(
        ctx: Context,
        address: String?,
        name: String?,
    ): List<String> {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val keys = LinkedHashSet<String>()
        normalizeAddress(address)?.let { addr ->
            keys += addr
            prefs.getString(PREFIX_ADDR_TO_NAME + addr, null)?.let { keys += it }
        }
        normalizeName(name)?.let { nameKey ->
            keys += nameKey
            prefs.getString(PREFIX_NAME_TO_ADDR + nameKey, null)?.let { keys += it }
        }
        return keys.toList()
    }

    private fun primaryKey(
        ctx: Context,
        address: String?,
        name: String?,
    ): String? = candidateKeys(ctx, address, name).firstOrNull()

    private fun readState(
        ctx: Context,
        key: String,
    ): State {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return State(
            ppc = prefs.getBoolean(PREFIX_PPC + key, false),
            fallback = prefs.getBoolean(PREFIX_FALLBACK + key, false),
            failures = prefs.getInt(PREFIX_FAILS + key, 0),
        )
    }

    private fun writeState(
        ctx: Context,
        key: String,
        state: State,
    ) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(PREFIX_PPC + key, state.ppc)
            .putBoolean(PREFIX_FALLBACK + key, state.fallback)
            .putInt(PREFIX_FAILS + key, state.failures)
            .apply()
    }

    private fun normalizeAddress(address: String?): String? =
        address?.trim()?.uppercase()?.takeIf { MAC_REGEX.matches(it) }

    private fun normalizeName(name: String?): String? =
        name?.trim()?.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) && it != "未知设备" }

    private val MAC_REGEX = Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$")
}
