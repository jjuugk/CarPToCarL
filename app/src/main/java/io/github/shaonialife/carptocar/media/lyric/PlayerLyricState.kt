package io.github.shaonialife.carptocar.media.lyric

/**
 * 通知歌词与当前媒体会话及曲目**共同绑定**，切歌后不复用旧文本。
 *
 * 没有这层绑定，切歌瞬间旧歌的歌词会挂到新曲上（通知移除/更新有延迟，新曲的通知
 * 也可能先到）。绑定项取「包名 + mediaId + 歌名 + 歌手 + 专辑」——这几个在切歌时
 * 一定变，同一首歌暂停/恢复/拖动进度都不变。
 *
 * **刻意不含 session token**：`MediaSession.Token` 的哈希不保证跨查询稳定，
 * 而 `refresh()` 每秒跑一次，拿它做身份会让每轮都被判成「换曲」，歌词永远发不出去。
 */
internal data class PlayerLyricIdentity(
    val packageName: String,
    val mediaId: String?,
    val title: String,
    val artist: String,
    val album: String,
)

/** 一份已接受的歌词（全文或实时句）。 */
internal data class AcceptedLyric(
    val text: String,
    val live: Boolean,
    val notificationKey: String,
    val postedAtMs: Long,
    val receivedAtMs: Long,
)

internal class PlayerLyricState {
    private var identity: PlayerLyricIdentity? = null
    private var selectedAtMs = 0L
    private var full: AcceptedLyric? = null
    private var line: AcceptedLyric? = null
    private var lastPostedAtMs = Long.MIN_VALUE

    /** 全文与实时句分开保留，后续实时通知不会丢掉已收到的完整时间轴。 */
    val fullText: AcceptedLyric? get() = full

    /** 元数据补齐后重新绑定，避免显示上一首歌词。 */
    fun select(
        value: PlayerLyricIdentity?,
        wallTimeMs: Long,
    ): Boolean {
        if (identity == value) return false
        identity = value
        selectedAtMs = wallTimeMs
        full = null
        line = null
        lastPostedAtMs = Long.MIN_VALUE
        return true
    }

    /** 只接收本次选曲之后发布的明确歌词，普通通知内容不能调用此入口。 */
    fun accept(
        packageName: String,
        notificationKey: String,
        postedAtMs: Long,
        receivedAtMs: Long,
        text: String,
        live: Boolean,
        titleHint: String? = null,
    ): Boolean {
        val target = identity ?: return false
        if (target.packageName != packageName || (target.title.isBlank() && target.mediaId.isNullOrBlank())) return false
        val titleMatches =
            !titleHint.isNullOrBlank() &&
                PlayerLyricPolicy.normalize(titleHint) == PlayerLyricPolicy.normalize(target.title)
        if (!titleHint.isNullOrBlank() && !titleMatches) return false
        // 全文与当前歌名明确一致时，允许通知略早于本次元数据回调，避免丢掉唯一一份全文。
        val justPublishedFullText = !live && titleMatches && selectedAtMs - postedAtMs in 0L..2_000L
        if (postedAtMs < selectedAtMs && !justPublishedFullText) return false
        if (postedAtMs < lastPostedAtMs) return false
        if (!PlayerLyricPolicy.validText(text, live)) return false
        val value = AcceptedLyric(text.trim(), live, notificationKey, postedAtMs, receivedAtMs)
        if (live) line = value else full = value
        lastPostedAtMs = postedAtMs
        return true
    }

    /** 实时通道长时间停更时清除旧句，暂停时保留当前句而不伪造下一句。 */
    fun current(
        elapsedMs: Long,
        playing: Boolean,
    ): AcceptedLyric? {
        val value = line
        if (value != null && playing && elapsedMs - value.receivedAtMs >= STALE_AFTER_MS) {
            line = null
        }
        return line ?: full
    }

    /** 同通知编号的旧移除回调不能清掉后来更新的内容。 */
    fun remove(
        notificationKey: String,
        postedAtMs: Long,
    ): Boolean {
        var removed = false
        full?.let { value ->
            if (value.notificationKey == notificationKey && postedAtMs >= value.postedAtMs) {
                full = null
                removed = true
            }
        }
        line?.let { value ->
            if (value.notificationKey == notificationKey && postedAtMs >= value.postedAtMs) {
                line = null
                removed = true
            }
        }
        return removed
    }

    /** 服务退役后同时撤销曲目身份和最后一份歌词。 */
    fun clear() {
        identity = null
        selectedAtMs = 0L
        full = null
        line = null
        lastPostedAtMs = Long.MIN_VALUE
    }

    private companion object {
        /**
         * 实时句多久没更新就作废。
         *
         * 播放器只在**换行**时更新通知，一句四五秒很正常，所以窗口给到 20 秒：
         * 短了会在间奏时误清，长了切歌后旧句会挂太久（切歌本身由 [select] 兜住）。
         */
        const val STALE_AFTER_MS = 20_000L
    }
}
