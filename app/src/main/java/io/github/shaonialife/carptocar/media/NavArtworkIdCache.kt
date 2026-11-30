package io.github.shaonialife.carptocar.media

/**
 * 导航箭头图「内容指纹 → 车机编号」的缓存。
 *
 * 为什么单独成类：这里有一条必须钉死的规则——车机 CANCEL 了某个编号后，
 * 该编号**不能再从缓存里复活**。否则「相同箭头图不重复发送」会让同一张图
 * 继续用那个已作废的编号，车机认为收过了不再来要图，屏幕上就一直挂着
 * 上一张成功收下的箭头（2026-11-29 宝马实车：文字左转、箭头右转）。
 *
 * 只做纯数据，不碰 Android，便于 JVM 单测。
 */
internal class NavArtworkIdCache(
    private val maxSize: Int = 32,
) {
    private class Entry(
        val id: Int,
        val bytes: ByteArray,
    )

    private val entries = LinkedHashMap<String, Entry>()

    /** 命中的编号与已传字节；未命中返回 null。 */
    fun get(fingerprint: String): Pair<Int, ByteArray>? =
        entries[fingerprint]?.let { it.id to it.bytes }

    /** 记住这张图用过的编号；超过容量整表清空（编号空间仍由调用方分配）。 */
    fun put(
        fingerprint: String,
        id: Int,
        bytes: ByteArray,
    ) {
        if (entries.size >= maxSize) entries.clear()
        entries[fingerprint] = Entry(id, bytes)
    }

    /** 车机拒收了这个编号：所有指向它的指纹都要失效，下次必须换新编号重传。 */
    fun removeId(id: Int) {
        entries.entries.removeAll { it.value.id == id }
    }

    fun clear() = entries.clear()

    val size: Int get() = entries.size
}
