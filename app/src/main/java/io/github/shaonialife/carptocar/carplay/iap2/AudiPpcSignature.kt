package io.github.shaonialife.carptocar.carplay.iap2

/**
 * 奥迪 PPC（Premium Platform Combustion，E³ 1.2 / TQ3C / Exynos Auto V9）车机识别。
 *
 * 用途**仅限**蓝牙 iAP2 起步形态门控（[io.github.shaonialife.carptocar.bt.Iap2ResponderGate]）：
 * 这类换代车机在收到我方主动 SYN 后会数毫秒内 0 字节关闭 RFCOMM，需要响应方起步；
 * 老 MIB3 / 其他品牌必须保持原版发起方起步，逐字节不动。
 *
 * 识别依据（三处出现同一组硬信号，任一命中即可确认，绝不靠蓝牙名单独猜）：
 *  1. 0x1D01 参 4 = Android build fingerprint `AUDI/hcp3_e3_1_2/hcp3_vm:13/TQ3C...`
 *     与参 5 = SoC `exynosauto9`；
 *  2. mDNS TXT `fv` = 同一 fingerprint；
 *  3. AirPlay `/info` 的 `firmwareRevision` + `hardwareRevision`。
 *
 * 老 MIB3（audi/delphi、Audi_MMI_8349/0000 等）不含 `hcp3` / `e3_1_2` / `TQ3C`，不会误命中。
 */
object AudiPpcSignature {
    data class Ids(
        val name: String? = null,
        val manufacturer: String? = null,
        val serial: String? = null,
        val fingerprint: String? = null,
        val soc: String? = null,
        /** AirPlay `/info` 的 oemIconLabel（如 `Audi`）；0x1D01 无此字段。 */
        val oemLabel: String? = null,
    ) {
        val isPpc: Boolean get() = matches(this)
    }

    /** 从 0x1D01 IdentificationInformation 原始体解析参 0/2/3/4/5。 */
    fun fromIdentificationBody(body: ByteArray): Ids {
        val params = Iap2Csm.parseParams(body).associateBy { it.id }
        return Ids(
            name = params[0]?.value?.csmString(),
            manufacturer = params[2]?.value?.csmString(),
            serial = params[3]?.value?.csmString(),
            fingerprint = params[4]?.value?.csmString(),
            soc = params[5]?.value?.csmString(),
        )
    }

    /** 从 AirPlay `/info` 的顶层 Map 解析 firmwareRevision / hardwareRevision / oemIconLabel。 */
    fun fromInfoMap(root: Map<*, *>?): Ids =
        Ids(
            name = root?.get("name")?.toString(),
            manufacturer = root?.get("manufacturer")?.toString(),
            fingerprint = root?.get("firmwareRevision")?.toString(),
            soc = root?.get("hardwareRevision")?.toString(),
            oemLabel = root?.get("oemIconLabel")?.toString(),
        )

    /**
     * 命中判据：奥迪身份 + PPC 平台特征 + 新一代 SoC 三者同时成立。
     *
     * `hcp3_e3_1_2` 是 E³ 1.2 架构代号（PPC 平台），`TQ3C` 是项目硬件代号，
     * `exynosauto9` 是新一代车机 SoC。严格条件避免误伤老 MIB3 与非奥迪车机。
     */
    fun matches(ids: Ids): Boolean {
        val fingerprint = ids.fingerprint.orEmpty()
        val soc = ids.soc.orEmpty()
        val isAudiIdentity =
            ids.name.orEmpty().startsWith("Audi_MMI_", ignoreCase = true) ||
                (ids.oemLabel.orEmpty().equals("Audi", ignoreCase = true) &&
                    fingerprint.contains("AUDI/", ignoreCase = true) &&
                    ids.manufacturer.orEmpty().contains("Harman Becker", ignoreCase = true))
        val isPpcPlatform =
            fingerprint.contains("hcp3", ignoreCase = true) ||
                fingerprint.contains("e3_1_2", ignoreCase = true) ||
                fingerprint.contains("TQ3C", ignoreCase = true)
        val isPpcSoc =
            soc.contains("exynosauto", ignoreCase = true) ||
                fingerprint.contains("e3_1_2", ignoreCase = true)
        return isAudiIdentity && isPpcPlatform && isPpcSoc
    }

    /** 一行可读依据（进日志，判错时能看出是哪条信号命中的）。 */
    fun describe(ids: Ids): String =
        "name=${ids.name ?: "?"} fingerprint=${ids.fingerprint ?: "?"} soc=${ids.soc ?: "?"}"

    private fun ByteArray.csmString(): String? {
        if (isEmpty()) return null
        var end = size
        while (end > 0 && this[end - 1] == 0.toByte()) end--
        return copyOf(end).decodeToString().takeIf { it.isNotEmpty() }
    }
}
