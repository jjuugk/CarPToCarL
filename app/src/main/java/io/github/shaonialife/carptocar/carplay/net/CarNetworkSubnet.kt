package io.github.shaonialife.carptocar.carplay.net

/**
 * 用「车机热点的 /24 网段」认领那些**读不到 SSID 的网络**（2026-12-22）。
 *
 * 为什么需要它：这台荣耀 Magic7 Pro 上应用专属网络 / 建议网络的 `transportInfo`
 * 经常不给 SSID，`findAssociatedNetwork` 读不到就返回 null → 复用判定成 ABSENT
 * → 重新发 specifier，而 `joinCarPlayNetwork` 第一行 release() 又把系统已经关联好的
 * 热点亲手拆掉，于是「连着热点却一直卡在等待入网」。
 *
 * 判据不用猜：0x4301 本轮下发的网关就是车机自己（如 192.168.137.1），
 * 手机挂在车机热点上的地址必然与它同 /24（如 192.168.137.210）。
 * 家里 WiFi 的 192.168.1.x 不会撞进来，比「读不到 SSID 就当没连」可靠得多。
 *
 * 只做纯字符串处理，不碰 Android API——可以在 JVM 单测里直接验。
 */
internal object CarNetworkSubnet {
    /** IPv4 的前三段（/24）；非 IPv4 或占位地址返回 null。 */
    fun prefix(ip: String?): String? {
        if (ip.isNullOrBlank()) return null
        val clean = ip.trim().substringBefore('/').substringBefore('%')
        val parts = clean.split('.')
        if (parts.size != 4) return null
        val bytes =
            parts.map { part ->
                val value = part.toIntOrNull() ?: return null
                if (value !in 0..255) return null
                value
            }
        // 0.0.0.0 / 127.x 是占位地址，不是车机热点网关
        if (bytes[0] == 0 || bytes[0] == 127) return null
        return "${bytes[0]}.${bytes[1]}.${bytes[2]}"
    }

    /** 两个 IPv4 是否同 /24；任一方读不出就 false（不猜）。 */
    fun sameSubnet(
        a: String?,
        b: String?,
    ): Boolean {
        val left = prefix(a) ?: return false
        val right = prefix(b) ?: return false
        return left == right
    }
}
