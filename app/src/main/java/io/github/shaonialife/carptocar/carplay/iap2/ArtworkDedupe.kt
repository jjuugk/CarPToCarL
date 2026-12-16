package io.github.shaonialife.carptocar.carplay.iap2

/**
 * 封面去重：**一张图一个编号**，别再跟着歌名/歌词行走。
 *
 * ## 血泪来历（2026-11-15 奥迪 MIB3 实车日志）
 *
 * 网易云把**逐行歌词**写进 MediaSession 的 `title`，于是 `title` 每 5~8 秒变一次。
 * 旧的封面缓存键是 `"${title}|${artist}"`，一行歌词就成了「新歌」：
 *
 * ```
 * 18:04:48  ART: 封面就绪 id=2 25091B   ← 同一张 25KB 的图，重新编码、换了编号
 * 18:04:58  ART: 封面就绪 id=3 25091B
 * ...
 * 18:06:57  ART: 封面就绪 id=19 25091B  ← 2 分钟里 19 次 SETUP，车机 0 次 START
 * ```
 *
 * 每一次换编号都等于告诉车机「还有一张新封面要来」，19 次全是空头支票。
 *
 * 同一源图的编码结果由调用方缓存；播放器若换了源图实例，再按实际字节判断是否换图。
 * 重试换的是传输编号，不是图片身份。即使这张图不再宣告编号，也要记住它的字节；
 * 否则周期补推或暂时拿不到源图都可能让已耗尽重试额度的封面重新开始传输。
 */
internal class ArtworkDedupe(private val allocateId: () -> Int) {
    private class Transfer(val id: Int, val bytes: ByteArray)

    internal enum class Cancellation { IGNORED, RETRY, EXHAUSTED }

    /** 调用方串行修改；文件传输 provider 从同一个快照按编号取字节。 */
    @Volatile
    private var transfer: Transfer? = null
    private var lastBytes: ByteArray? = null
    private var cancellations = 0

    val currentId: Int
        get() = transfer?.id ?: 0

    fun bytesFor(id: Int): ByteArray? = transfer?.takeIf { it.id == id }?.bytes

    fun offer(bytes: ByteArray?): Int? {
        if (bytes == null || bytes.isEmpty()) return null
        val previous = lastBytes
        if (bytes !== previous) {
            lastBytes = bytes
            if (previous == null || !previous.contentEquals(bytes)) {
                cancellations = 0
                return declare(bytes)
            }
        }
        if (cancellations > MAX_RETRIES) return null
        return transfer?.id ?: declare(bytes)
    }

    private fun declare(bytes: ByteArray): Int =
        allocateId().also { transfer = Transfer(it, bytes) }

    fun cancel(id: Int): Cancellation {
        if (transfer?.id != id) return Cancellation.IGNORED
        transfer = null
        cancellations++
        return if (cancellations <= MAX_RETRIES) Cancellation.RETRY else Cancellation.EXHAUSTED
    }

    fun reset() {
        transfer = null
        lastBytes = null
        cancellations = 0
    }

    private companion object {
        // HYDRA 拒收时也要继续发歌名/歌词，不能陷入 CANCEL ↔ SETUP 循环。
        const val MAX_RETRIES = 2
    }
}
