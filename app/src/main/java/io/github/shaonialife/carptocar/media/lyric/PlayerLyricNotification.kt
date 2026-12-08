package io.github.shaonialife.carptocar.media.lyric

import android.app.Notification
import android.media.session.MediaSession
import android.os.Build
import android.os.Bundle
import java.text.Normalizer
import java.util.Locale

/**
 * 从**播放器自己的通知**里取逐行歌词（通知使用权那条路）。
 *
 * ## 为什么要有这条路
 *
 * CarLife 的歌词只有引擎在推（`0x10036` field2 / `0x10035` 歌词行）才有，走的是
 * CarLife 内置播放器。用户直接在手机上用 QQ 音乐、网易云、酷狗放歌时，CarLife
 * 那条链一个字都没有——但国内这几家都会把当前歌词行放进自己的常驻媒体通知里
 * （ticker 或正文），通知使用权读得到。
 *
 * ## 为什么不猜
 *
 * 普通通知的正文里什么都有（推广语、广告、「点击继续播放」），拿它当歌词会直接
 * 把仪表刷成噪声。所以这里只认三种**明确**来源，其余一律拒绝：
 *
 * 1. 通知 extras 里名字就叫歌词的字段（`lyrics` / `lrc` / `syncedLyrics` …）；
 * 2. 魅族系歌词标志位（`0x01000000` / `0x02000000`，酷狗/网易云/酷我在用）；
 * 3. 白名单播放器的**常驻媒体通知**正文/ticker，且经 [PlayerLyricPolicy.isLyricBody]
 *    排除了元数据与 UI 噪词。
 *
 * 另外用 `EXTRA_MEDIA_SESSION` 的 token 校验归属：通知必须属于当前正在播的那个会话，
 * 否则别的 App 的通知会被当成本曲的歌词。
 *
 * 移植自 `buicklinkplus` 的同名实现（已实车验证过 QQ 音乐/网易云/酷狗/酷我）。
 */
internal data class PlayerLyricValue(
    val text: String,
    val live: Boolean,
    val titleHint: String?,
)

internal object PlayerLyricNotification {
    private val unsafeKey = Regex("[^A-Za-z0-9_.:-]")

    /** 仅记录字段名和专用标志，不记录通知正文或歌词内容（诊断用）。 */
    fun schema(notification: Notification): String =
        runCatching {
            val extras = notification.extras
            val keys =
                extras
                    ?.keySet()
                    ?.take(128)
                    .orEmpty()
                    .sorted()
                    .take(24)
            "flags=${notification.flags.toString(16)} ticker=${notification.tickerText != null} " +
                "字段=${keys.joinToString(",") { unsafeKey.replace(it.take(64), "?") }}"
        }.getOrDefault("通知结构无法读取")

    /**
     * 解析一条通知里的歌词。
     *
     * @param targetToken 当前播放会话的 token（`MediaSessionsState.activeController`），
     *   用于拒绝不属于本会话的通知。
     * @param targetTitle 当前曲目的真实歌名，用于排除「歌手 - 歌名」式组合文案。
     */
    fun read(
        packageName: String,
        notification: Notification,
        targetToken: MediaSession.Token?,
        targetTitle: String?,
        targetArtist: String?,
    ): PlayerLyricValue? =
        runCatching {
            if (!PlayerLyricPolicy.supports(packageName)) return@runCatching null
            val extras = notification.extras
            val token = notificationToken(extras)
            // 通知明确带了会话 token 却不属于当前会话：别的 App 的通知，不是本曲歌词。
            // 拿不到当前会话时（targetToken 为空）同样拒绝——归属无法确认就不猜。
            if (extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true && token != targetToken) {
                return@runCatching null
            }
            val ticker = PlayerLyricPolicy.isLyricTicker(packageName, notification.flags)
            val fullText = explicitLyrics(extras)
            val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val sameTitle =
                !title.isNullOrBlank() &&
                    PlayerLyricPolicy.normalize(title) == PlayerLyricPolicy.normalize(targetTitle.orEmpty())
            // 实时句候选：仅常驻/前台媒体通知（ONGOING/FOREGROUND 标志）的正文与
            // ticker（酷狗/网易云/酷我把逐行歌词放在这里）；普通通知正文永不当歌词，
            // 候选再经 isLyricBody 排除元数据与 UI 噪词。
            val ongoing =
                (notification.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE)) != 0
            val body =
                if (fullText == null && !ticker && ongoing) {
                    listOfNotNull(
                        extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim(),
                        notification.tickerText?.toString()?.trim(),
                    ).firstOrNull { PlayerLyricPolicy.isLyricBody(packageName, it, title, targetTitle, targetArtist) }
                } else {
                    null
                }
            val bodyIsLive = body != null
            if (!ticker && fullText == null && !bodyIsLive) return@runCatching null
            if (!ticker && !bodyIsLive && token == null && !sameTitle) return@runCatching null
            // 专用实时通知的标题可能是应用名称，只有全文使用歌曲标题作为额外校验。
            if (fullText != null && !title.isNullOrBlank() && !sameTitle) return@runCatching null
            // 取词顺序：明确全文 > ticker 实时句 > 通知正文实时句（ticker 空白时补位）。
            val tickerText = notification.tickerText?.toString()
            val text = fullText ?: if (ticker && !tickerText.isNullOrBlank()) tickerText else body.orEmpty()
            val live = fullText == null
            if (text.isNotBlank() && !PlayerLyricPolicy.validText(text, live)) return@runCatching null
            PlayerLyricValue(text, live, if (sameTitle) title else null)
        }.getOrNull()

    /** 用媒体 token 匹配通知归属，拒绝错误类型。 */
    @Suppress("DEPRECATION")
    private fun notificationToken(extras: Bundle?): MediaSession.Token? =
        if (Build.VERSION.SDK_INT >= 33) {
            extras?.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
        } else {
            extras?.getParcelable(Notification.EXTRA_MEDIA_SESSION)
        }

    /** 读取明确的歌词扩展字段。 */
    private fun explicitLyrics(extras: Bundle?): String? =
        extras
            ?.keySet()
            ?.take(128)
            ?.filter(::isLyricsKey)
            ?.sortedBy {
                val name = it.substringAfterLast('.').substringAfterLast(':').lowercase(Locale.ROOT)
                if (name.startsWith("synced") || name == "lrc") 0 else 1
            }?.firstNotNullOfOrNull { key ->
                runCatching { extras.getCharSequence(key) }
                    .getOrNull()
                    ?.toString()
                    ?.takeIf { PlayerLyricPolicy.validText(it, live = false) }
            }

    /** 字段名末段是否就是歌词（`com.kugou.lyric` / `lyric` / `syncedLyrics` 都认）。 */
    fun isLyricsKey(key: String): Boolean =
        key.substringAfterLast('.').substringAfterLast(':').lowercase(Locale.ROOT) in
            setOf("lyrics", "lyric", "lrc", "syncedlyrics", "synced_lyrics", "unsyncedlyrics", "unsynced_lyrics")
}

/** 哪些播放器、什么形状才算歌词。 */
internal object PlayerLyricPolicy {
    /** 魅族系歌词通知标志（依据其开源实现）；酷狗/网易云/酷我在用。 */
    private const val ALWAYS_SHOW_LYRIC_TICKER = 0x01000000
    private const val ONLY_UPDATE_LYRIC_TICKER = 0x02000000

    /**
     * 只对确认会把歌词放进通知的播放器生效。
     *
     * 白名单只限制**歌词**，不影响这些播放器原有的媒体控制/歌名显示——不在名单里的
     * App 照样走 MediaSession，只是不取歌词。
     */
    private val players =
        setOf(
            "com.tencent.qqmusic",
            "com.netease.cloudmusic",
            "com.kugou.android",
            "com.kugou.android.lite",
            "cn.kuwo.player",
            "com.luna.music",
            "com.tencent.qqmusiccar",
            "com.netease.cloudmusic.iot",
            "com.kugou.android.auto",
        )

    fun supports(packageName: String): Boolean = packageName in players

    /** 匹配歌词标志和播放器后才读取 ticker。 */
    fun isLyricTicker(
        packageName: String,
        flags: Int,
    ): Boolean = packageName in players && flags and (ALWAYS_SHOW_LYRIC_TICKER or ONLY_UPDATE_LYRIC_TICKER) != 0

    /** 从媒体通知正文识别歌词，排除与歌手、专辑或标题重复的文字。 */
    fun isLyricBody(
        packageName: String,
        body: String?,
        notificationTitle: String?,
        targetTitle: String?,
        targetArtist: String?,
    ): Boolean {
        if (packageName !in players || body == null) return false
        if (!validText(body, live = true)) return false
        val normalized = normalize(body)
        if (normalized.isBlank()) return false
        // 播放器通知的 UI 状态文案不是歌词。
        if (normalized in uiNoise) return false
        if (normalized == normalize(notificationTitle.orEmpty())) return false
        if (normalized == normalize(targetTitle.orEmpty())) return false
        if (normalized == normalize(targetArtist.orEmpty())) return false
        // 「歌手 - 歌名」式组合简介同时包含两者，不是逐行歌词。
        val containsTitle = targetTitle?.let { normalized.contains(normalize(it)) } == true
        val containsArtist = targetArtist?.let { normalized.contains(normalize(it)) } == true
        return !(containsTitle && containsArtist)
    }

    /** 通知里常见的状态/操作文案，按规范化形态排除。 */
    private val uiNoise =
        setOf(
            "正在播放",
            "已暂停",
            "播放中",
            "暂停中",
            "歌词",
            "歌词加载中",
            "暂无歌词",
            "加载中",
        ).map(::normalize)
            .toSet()

    /** 限制实时句长度，过滤网址和未知结构数据。 */
    fun validText(
        text: String,
        live: Boolean,
    ): Boolean {
        val limit = if (live) LIVE_MAX_BYTES else FULL_MAX_BYTES
        if (text.length > limit || text.toByteArray(Charsets.UTF_8).size > limit) return false
        val trimmed = text.trim()
        return trimmed.isNotEmpty() &&
            !trimmed.startsWith("http://") &&
            !trimmed.startsWith("https://") &&
            !trimmed.startsWith('<') &&
            !trimmed.startsWith('{')
    }

    /** 逐行歌词：一句几十字，4KB 足够，超了必然是别的东西。 */
    private const val LIVE_MAX_BYTES = 4 * 1_024

    /** 整份 LRC：给足余量（最长的一首歌也不到 64KB）。 */
    private const val FULL_MAX_BYTES = 64 * 1_024

    /** 只规范字符宽度、空白和大小写，不抹去现场或翻唱等版本标记。 */
    fun normalize(value: String): String =
        Normalizer
            .normalize(value, Normalizer.Form.NFKC)
            .trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
}
