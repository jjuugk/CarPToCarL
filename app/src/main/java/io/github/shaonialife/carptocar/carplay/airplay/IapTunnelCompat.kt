package io.github.shaonialife.carptocar.carplay.airplay

import java.security.MessageDigest

/**
 * type-130 隧道协议增强的纯函数集合（可 JVM 单测，不碰 socket / Context）。
 */
object IapTunnelCompat {
    /**
     * SETUP 的 `channelID`：`02:` + 本机标识 SHA-256 前 5 字节 + `-RCS-1`。
     *
     * 首字节固定 02（本地管理地址段），其余 5 字节从 MAC/配对标识派生；
     * 这样同一台车每次得到稳定值，不同设备之间不撞。
     */
    fun channelId(identifier: String): String {
        val source = identifier.ifBlank { "02:00:00:00:00:00" }
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.US_ASCII))
        val bytes = byteArrayOf(0x02) + digest.copyOfRange(0, 5)
        return bytes.joinToString(":") { "%02X".format(it) } + "-RCS-1"
    }

    /**
     * `iAPChannel` 能力门控。
     *
     * **只有明确否定才拒绝**：SETUP 应答的 `enabledFeatures` 非空且不含 `iAPChannel`
     * 时判不支持；拿不到能力信息一律放行（保持现有行为）。
     *
     * 之所以不做「`/info.features` 位图缺位就拒绝」：真 iPhone 在奥迪上成功会话的
     * `iAPChannel FeatureKey = 0`（协商完成后的零隧道结果），不能据此断定它没参与协商。
     */
    fun iapChannelAllowed(
        enabledFeatures: List<String>?,
        infoFeatures: Any? = null,
    ): Boolean {
        if (!enabledFeatures.isNullOrEmpty() && "iAPChannel" !in enabledFeatures) return false
        when (infoFeatures) {
            is List<*> -> {
                val names = infoFeatures.map { it.toString() }
                if (names.isNotEmpty() && "iAPChannel" !in names) return false
            }
        }
        return true
    }

    /** 双向独立密钥：读用 Input label、写用 Output label。 */
    fun tunnelKeys(
        sessionKey: ByteArray,
        seed: Long,
    ): Pair<ByteArray, ByteArray> {
        val salt = "DataStream-Salt$seed".toByteArray(Charsets.US_ASCII)
        val readKey =
            AirPlayCrypto.hkdfSha512(
                sessionKey,
                salt,
                "DataStream-Input-Encryption-Key".toByteArray(Charsets.US_ASCII),
            )
        val writeKey =
            AirPlayCrypto.hkdfSha512(
                sessionKey,
                salt,
                "DataStream-Output-Encryption-Key".toByteArray(Charsets.US_ASCII),
            )
        return readKey to writeKey
    }
}
