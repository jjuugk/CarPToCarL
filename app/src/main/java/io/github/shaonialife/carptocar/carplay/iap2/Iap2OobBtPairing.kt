package io.github.shaonialife.carptocar.carplay.iap2

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 0x00B0~0x00B4 OOB 蓝牙配对（无线 CarPlay 二次连接的 link key 交换）。
 *
 * 方向与 TLV 按 iAP2 消息定义，与 iOS 27.2.1 `accessoryd` 中
 * `_iap2_oobBtPairing_*Handler` 逐条对应：
 *
 * ```
 * 手机(Device)                              车机(Accessory)
 *   0x00B0 StartOOBBTPairing          ───▶   （空体）
 *                                     ◀───   0x00B1 OOBBTPairingAccessoryInformation
 *                                            param0=u16 蓝牙传输组件ID, param1=u32 deviceClass
 *   0x00B2 OOBBTPairingLinkKeyInformation ─▶ （手机把现有 BT link key 交给车机）
 *          param0=16B linkKey, param1=6B 手机蓝牙 MAC
 *                                     ◀───   0x00B3 OOBBTPairingCompletionInformation
 *                                            param0=u8 resultCode（0=成功）
 *   0x00B4 StopOOBBTPairing           ───▶   （空体，收尾）
 * ```
 *
 * **为什么发送端需要它**：无线 CarPlay 首次连接后，车机可能切换/重建蓝牙传输组件
 * （MIB3 已启用该模块），二次连接时通过 iAP2 向 iPhone 索取 BT link key 以完成
 * 免 PIN 回连。iOS 侧由 `ACCOOBBTPairingServerRemote linkKeyInfo:...` 从蓝牙栈取出
 * 已配对 link key 下发；Android 应用层默认读不到 Bluedroid 的 link key，因此
 * **拿不到就发 0x00B4 体面中止，绝不伪造 key 写进车机配对表**——伪造的 16B 会
 * 破坏系统级蓝牙回连，比不发更糟。
 *
 * [LinkKeyProvider] 把「密钥来源」与协议状态机解耦；root 设备可注入
 * [BluedroidLinkKeyProvider] 从 `/data/misc/bluedroid/bt_config.conf` 只读提取。
 */
object Iap2OobBtPairing {
    const val LINK_KEY_BYTES = 16
    const val MAC_BYTES = 6

    const val RESULT_SUCCESS = 0
    const val RESULT_CANCELLED = 1

    /** 0x00B1 的参数号（iAP2 消息定义）。 */
    const val PARAM_BLUETOOTH_TRANSPORT_COMPONENT_ID = 0
    const val PARAM_DEVICE_CLASS = 1

    /** 0x00B2 的参数号（iAP2 消息定义）。 */
    const val PARAM_LINK_KEY = 0
    const val PARAM_DEVICE_MAC_ADDRESS = 1

    /** 0x00B3 的参数号（iAP2 消息定义）。 */
    const val PARAM_RESULT_CODE = 0

    data class AccessoryInformation(
        val bluetoothTransportComponentId: Int,
        val deviceClass: Long,
    )

    /**
     * 是否由本端发起 OOB 配对。
     *
     * 判据取车机 `0x1D01` 声明：可收清单里要有 `0x00B0`（或至少能收 `0x00B2`），
     * 会发清单里要有 `0x00B1` / `0x00B3` 之一。未声明的车机**完全不触发**，
     * 保证现有真车连接逐字节不变，也不会被 [AccessoryDeclaration] 严格模式裁掉。
     */
    fun shouldOffer(
        canReceive: Set<Int>,
        canSend: Set<Int>,
    ): Boolean {
        val acceptsStartOrLinkKey =
            Iap2MessageIds.START_OOB_BT_PAIRING in canReceive ||
                Iap2MessageIds.OOB_BT_PAIRING_LINK_KEY_INFORMATION in canReceive
        val repliesAccessoryInfoOrCompletion =
            Iap2MessageIds.OOB_BT_PAIRING_ACCESSORY_INFORMATION in canSend ||
                Iap2MessageIds.OOB_BT_PAIRING_COMPLETION_INFORMATION in canSend
        return acceptsStartOrLinkKey && repliesAccessoryInfoOrCompletion
    }

    /** 解析 0x00B1；两个参数长度不对就判为无效（不猜组件）。 */
    fun parseAccessoryInformation(body: ByteArray): AccessoryInformation? {
        val params = Iap2Csm.parseParams(body)
        if (params.sumOf { it.value.size + 4 } != body.size) return null
        val componentBytes =
            params.firstOrNull { it.id == PARAM_BLUETOOTH_TRANSPORT_COMPONENT_ID }?.value
                ?.takeIf { it.size == 2 }
                ?: return null
        val classBytes =
            params.firstOrNull { it.id == PARAM_DEVICE_CLASS }?.value
                ?.takeIf { it.size == 4 }
                ?: return null
        val componentId = ((componentBytes[0].toInt() and 0xFF) shl 8) or (componentBytes[1].toInt() and 0xFF)
        var deviceClass = 0L
        for (b in classBytes) deviceClass = (deviceClass shl 8) or (b.toLong() and 0xFF)
        return AccessoryInformation(componentId, deviceClass)
    }

    /** 编码 0x00B2：param0=16B linkKey，param1=6B 手机 MAC（packed u8[6]）。 */
    fun encodeLinkKeyInformation(
        linkKey: ByteArray,
        deviceMac: ByteArray,
    ): ByteArray? {
        if (linkKey.size != LINK_KEY_BYTES || deviceMac.size != MAC_BYTES) return null
        return Iap2Csm.param(PARAM_LINK_KEY, linkKey) +
            Iap2Csm.param(PARAM_DEVICE_MAC_ADDRESS, deviceMac)
    }

    /**
     * 从 0x1D01 的蓝牙传输组件组（参 17）按 componentId 反查车机蓝牙 MAC。
     *
     * iAP2 `BluetoothTransportComponent` 定义：子参 0 = u16 componentId，
     * 子参 3 = 6 字节车机 BT MAC。iOS `accessoryd` 的 0x00B1 处理函数正是用
     * componentID 回查 `accessoryMacAddr`；这里同法取 MAC 供 [LinkKeyProvider]
     * 精确匹配已配对设备的 LinkKey，绝不拿别的设备的 key 顶替。
     */
    fun parseAccessoryBtAddress(
        identificationBody: ByteArray,
        componentId: Int,
    ): String? {
        val groups = Iap2Csm.parseParams(identificationBody).filter { it.id == 17 }
        for (group in groups) {
            val fields = Iap2Csm.parseParams(group.value)
            val idBytes = fields.firstOrNull { it.id == 0 }?.value?.takeIf { it.size == 2 } ?: continue
            val id = ((idBytes[0].toInt() and 0xFF) shl 8) or (idBytes[1].toInt() and 0xFF)
            if (id != componentId) continue
            val macBytes = fields.firstOrNull { it.id == 3 }?.value?.takeIf { it.size == MAC_BYTES }
                ?: return null
            return macBytes.joinToString(":") { "%02X".format(it) }
        }
        return null
    }

    /** 解析 0x00B3 的 u8 resultCode；0=成功，1=取消。 */
    fun parseCompletionInformation(body: ByteArray): Int? {
        val params = Iap2Csm.parseParams(body)
        if (params.sumOf { it.value.size + 4 } != body.size) return null
        val value =
            params.firstOrNull { it.id == PARAM_RESULT_CODE }?.value
                ?.takeIf { it.size == 1 }
                ?: return null
        return value[0].toInt() and 0xFF
    }

    fun describeResult(code: Int): String =
        when (code) {
            RESULT_SUCCESS -> "Success"
            RESULT_CANCELLED -> "Cancelled"
            else -> "Error($code)"
        }

    /** `AA:BB:CC:DD:EE:FF` / `AA-BB-CC-DD-EE-FF` / `aabbccddeeff` → 6 字节。 */
    fun parseMacBytes(mac: String): ByteArray? {
        val hex = mac.filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
        if (hex.length != MAC_BYTES * 2) return null
        val out = ByteArray(MAC_BYTES)
        for (i in 0 until MAC_BYTES) {
            val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
            val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** BT link key 来源。返回 null = 不提供（调用方应发 0x00B4 中止）。 */
    fun interface LinkKeyProvider {
        fun linkKeyFor(accessoryMac: String?): ByteArray?
    }

    /**
     * 只读提取 Bluedroid 的已配对 link key（需 root/shell 权限）。
     *
     * 不会往蓝牙栈写任何东西：只 `cat /data/misc/bluedroid/bt_config.conf`，
     * 取 `[<车机MAC>]` 段内的 `LinkKey=<32 hex>`。读不到一律返回 null，
     * 由会话层体面收尾。按 MAC 缓存，避免每轮重连都起 su。
     */
    class BluedroidLinkKeyProvider(
        private val commandRunner: (String) -> String? = ::defaultRootCat,
    ) : LinkKeyProvider {
        private val cache = HashMap<String, ByteArray?>()

        @Synchronized
        override fun linkKeyFor(accessoryMac: String?): ByteArray? {
            val key = accessoryMac?.uppercase() ?: "local"
            if (cache.containsKey(key)) return cache[key]
            val result =
                runCatching {
                    val text = commandRunner(BT_CONFIG_CONF) ?: return@runCatching null
                    parseLinkKey(text, key)
                }.getOrNull()
            cache[key] = result
            return result
        }

        internal fun parseLinkKey(
            configText: String,
            accessoryMac: String,
        ): ByteArray? {
            val normalized = parseMacBytes(accessoryMac)?.joinToString("") { "%02X".format(it) } ?: return null
            var inSection = false
            for (rawLine in configText.lineSequence()) {
                val line = rawLine.trim()
                if (line.startsWith("[") && line.endsWith("]")) {
                    val section = line.substring(1, line.length - 1).replace(":", "").replace("-", "").uppercase()
                    inSection = section == normalized
                    continue
                }
                if (!inSection || !line.startsWith("LinkKey=")) continue
                val hex = line.substringAfter("LinkKey=").trim()
                if (hex.length != LINK_KEY_BYTES * 2) return null
                val out = ByteArray(LINK_KEY_BYTES)
                for (i in 0 until LINK_KEY_BYTES) {
                    val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
                    val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
                    out[i] = ((hi shl 4) or lo).toByte()
                }
                return out
            }
            return null
        }

        companion object {
            const val BT_CONFIG_CONF = "/data/misc/bluedroid/bt_config.conf"

            private fun defaultRootCat(path: String): String? {
                val process =
                    runCatching {
                        ProcessBuilder("su", "-c", "cat $path")
                            .redirectErrorStream(true)
                            .start()
                    }.getOrNull() ?: return null
                val result =
                    java.util.concurrent.FutureTask {
                        process.inputStream.bufferedReader().use { it.readText() }
                    }
                val reader = Thread(result, "oob-bt-cat")
                reader.isDaemon = true
                reader.start()
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroy()
                    return null
                }
                return runCatching { result.get(500, TimeUnit.MILLISECONDS) }.getOrNull()
            }
        }
    }

    /**
     * 默认密钥提供者：只有设备预置了 su 二进制才启用（纯文件检查，不主动弹授权）。
     * 无 root 设备返回 null，OOB 流程会发 0x00B4 体面中止而非伪造 link key。
     */
    private val defaultOobProvider: LinkKeyProvider? by lazy {
        val suExists =
            listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/data/local/tmp/su")
                .any { File(it).exists() }
        if (suExists) BluedroidLinkKeyProvider() else null
    }

    fun defaultProvider(): LinkKeyProvider? = defaultOobProvider
}
