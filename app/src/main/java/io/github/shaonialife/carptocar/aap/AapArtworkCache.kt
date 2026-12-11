package io.github.shaonialife.carptocar.aap

/** 仅对播放器的同一源图编码一次；CarLife 已编码的字节原样兜底。由单个后台线程使用。 */
internal class AapArtworkCache<T : Any>(
    private val encode: (T) -> ByteArray?,
) {
    private var source: T? = null
    private var encoded: ByteArray? = null

    fun resolve(
        bitmap: T?,
        fallback: ByteArray?,
    ): ByteArray? {
        if (bitmap == null) {
            clear()
        } else if (source !== bitmap || encoded == null) {
            // 编码失败不缓存成成功，下次更新仍可重试。
            encoded = encode(bitmap)?.takeIf { it.isNotEmpty() }
            source = bitmap
        }
        return encoded ?: fallback?.takeIf { it.isNotEmpty() }
    }

    fun clear() {
        source = null
        encoded = null
    }

    companion object {
        /** 两个播放器可能同时保留会话；不能给 CarLife 的另一首歌套上系统播放器封面。 */
        fun sameTrack(
            sessionTitle: String?,
            sessionArtist: String?,
            carLifeTitle: String?,
            carLifeArtist: String?,
        ): Boolean =
            !sessionTitle.isNullOrBlank() &&
                sessionTitle.trim().equals(carLifeTitle?.trim(), ignoreCase = true) &&
                (
                    sessionArtist.isNullOrBlank() ||
                        carLifeArtist.isNullOrBlank() ||
                        sessionArtist.trim().equals(carLifeArtist.trim(), ignoreCase = true)
                )
    }
}
