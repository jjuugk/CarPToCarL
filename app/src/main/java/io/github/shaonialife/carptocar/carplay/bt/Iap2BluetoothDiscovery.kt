package io.github.shaonialife.carptocar.carplay.bt

/** 一次客户端启动内的出站发现状态；独立于 …cafe 入站监听。 */
internal class Iap2BluetoothDiscovery {
    enum class Service { HAS, MISSING, UNKNOWN }

    enum class Attempt {
        ADVERTISED,
        KNOWN,
        TARGET_WITHOUT_SERVICE,
        SOFT_PROBE;

        fun allowsAudioRetry(personalAudio: Boolean): Boolean =
            !personalAudio && (this == ADVERTISED || this == KNOWN)
    }

    private val sdp = HashMap<String, Service>()
    private val softProbeFailures = HashSet<String>()

    /** UNKNOWN 省去重复 SDP 等待；迟到的正面记录仍可让设备重新入选。 */
    fun cachedService(
        address: String,
        advertisesService: () -> Boolean,
    ): Service? {
        val previous = sdp[address]
        if (previous == Service.HAS || previous == Service.MISSING) return previous
        return if (advertisesService()) recordService(address, Service.HAS) else previous
    }

    fun recordService(address: String, service: Service): Service {
        sdp[address] = service
        return service
    }

    fun attempt(
        address: String,
        service: Service?,
        selected: Boolean,
        rememberedPeer: String?,
        personalAudio: Boolean,
    ): Attempt? =
        when {
            service == Service.HAS -> Attempt.ADVERTISED
            service == Service.MISSING && !selected -> null
            service != Service.MISSING && address.equals(rememberedPeer, ignoreCase = true) -> Attempt.KNOWN
            personalAudio -> if (selected && address !in softProbeFailures) Attempt.SOFT_PROBE else null
            service == Service.MISSING -> Attempt.TARGET_WITHOUT_SERVICE
            selected -> Attempt.KNOWN
            address in softProbeFailures -> null
            else -> Attempt.SOFT_PROBE
        }

    /** 无确证的设备只做一次无损试拨。失败不是 SDP 结论，入站或新证据仍能恢复其资格。 */
    fun recordFailure(address: String, attempt: Attempt) {
        if (attempt == Attempt.SOFT_PROBE) softProbeFailures.add(address)
    }
}
