package io.github.shaonialife.carptocar.carplay.iap2

import io.github.shaonialife.carptocar.carlife.CarLifeMediaInfo
import io.github.shaonialife.carptocar.carlife.LyricLines

/**
 * 0x5001 NowPlayingUpdate 的**数据源仲裁**：MediaSession 与 CarLife 歌词行谁上位。
 *
 * ## 为什么需要仲裁
 *
 * iAP2 的 NowPlayingUpdate **没有歌词字段**（media item 组 17 个字段里没有，
 * playback 组也没有；车机 `0x5000` 订阅里点名的 0x0010/0x0012 是流派与作曲者）。
 * 歌词唯一能出场的形状是**顶替 title**，逐行替换。
 *
 * 而 [io.github.shaonialife.carptocar.carplay.SessionController.buildNowPlaying] 原本是
 * 「MediaSession 有 title 就直接 return」，CarLife 那条源永远轮不到。所以要让歌词
 * 行生效就必须让它在**特定条件下**插到 MediaSession 前面——这个「特定条件」就是本对象。
 *
 * ## 三条门（缺一不可）
 *
 * 1. **确实是歌词行**——`artist == "<album>-<artist>"`（[LyricLines]）。
 * 2. **CarLife 还在推**——最后一条媒体信息距今不超过 [LYRIC_WINDOW_MILLIS]。
 *    暂停/换到第三方播放器后 CarLife 就不再推，窗口一过立刻让位回 MediaSession，
 *    不会把上一首的歌词挂在新歌上。
 * 3. **两边还是同一首歌**——MediaSession 的 title 与「CarLife 最近一条**非歌词行**」
 *    的歌名一致（允许播放器给歌名追加 `(Live)` / `(TV动画…)` 之类后缀），
 *    artist 两边都有值时要一致。用户用第三方播放器切歌时这条会先失败，
 *    哪怕 CarLife 那边还在推旧歌的歌词。
 *
 * MediaSession 压根没有标题时也放行：那种情况 [io.github.shaonialife.carptocar.carplay.SessionController]
 * 本来就会落到 CarLife 分支，无需仲裁。
 *
 * 纯函数，时间由调用方传入（可测）。
 */
object NowPlayingSourcePolicy {
    /**
     * CarLife 媒体信息的「新鲜期」。
     *
     * 5 秒 = 歌词行正常间隔（1~2 秒一行）的 2.5 倍以上：偶尔卡一两行不会闪回歌名，
     * 而暂停播放后 5 秒内必然让位。**别调大到 10 秒以上**——那会让「切到第三方
     * 播放器」后的头几秒仍显示上一首的歌词。
     */
    const val LYRIC_WINDOW_MILLIS = 5_000L

    /**
     * 该不该用 CarLife 的歌词行顶掉 MediaSession 的歌名。
     *
     * @param nowMillis 当前 `SystemClock.uptimeMillis()`
     * @param lastMediaInfoAtMillis CarLife 最后一条媒体信息的到达时刻（0 / 负数 = 从没有过）
     * @param latest CarLife 最近一条媒体信息（可能就是歌词行）
     * @param base CarLife 最近一条**非**歌词行媒体信息（真实歌名）
     * @param sessionTitle 系统媒体会话当前的歌名
     * @param sessionArtist 系统媒体会话当前的画家名
     */
    fun shouldShowCarLifeLyric(
        nowMillis: Long,
        lastMediaInfoAtMillis: Long,
        latest: CarLifeMediaInfo?,
        base: CarLifeMediaInfo?,
        sessionTitle: String?,
        sessionArtist: String?,
    ): Boolean {
        if (latest == null || !LyricLines.isLyricLine(latest, base)) return false
        if (lastMediaInfoAtMillis <= 0L) return false
        val age = nowMillis - lastMediaInfoAtMillis
        if (age < 0L || age > LYRIC_WINDOW_MILLIS) return false
        // 没有媒体会话标题：buildNowPlaying 本来就走 CarLife 分支，无需仲裁。
        if (sessionTitle.isNullOrBlank()) return true
        // 没见过「真实歌名」的基线，无法证明是同一首歌——保守起见不抢。
        if (base == null) return false
        if (!sameTrackTitle(sessionTitle.trim(), base.song.trim())) return false
        val baseArtist = base.artist.trim()
        val artist = sessionArtist?.trim()
        if (baseArtist.isNotEmpty() && !artist.isNullOrEmpty() && baseArtist != artist) return false
        return true
    }

    /**
     * 歌名相同，或 MediaSession 在 CarLife 歌名后面追加了带边界的后缀。
     *
     * 现场形状：`HYDRA` → `HYDRA (TV动画《OVERLORD》第二季片尾曲:…)`。
     * 必须要求下一个字符是空白/括号/破折号这类边界，`齐藤` 不能因为前缀是 `齐` 就放行。
     */
    private fun sameTrackTitle(
        sessionTitle: String,
        baseTitle: String,
    ): Boolean {
        if (baseTitle.isEmpty()) return false
        if (sessionTitle == baseTitle) return true
        if (!sessionTitle.startsWith(baseTitle)) return false
        val next = sessionTitle[baseTitle.length]
        return next.isWhitespace() ||
            next == '(' ||
            next == ')' ||
            next == '[' ||
            next == ']' ||
            next == '【' ||
            next == '】' ||
            next == '（' ||
            next == '）' ||
            next == '-' ||
            next == '—' ||
            next == ':' ||
            next == '：'
    }

    /**
     * 联唱（`歌手A/歌手B`）场景下，取一条**能确认属于当前曲目**的歌词行。
     *
     * 为什么单开一条：CarLife 推的 `0x10035` 里歌手常常只给联唱名单的**第一位**，
     * 而系统 MediaSession 给的是完整名单（`A/B`），于是 [shouldShowCarLifeLyric] 的
     * 「两边歌手一致」门永远过不去，歌词一直上不了车机。
     *
     * 这条路径**不放松**原有三条门，只是在它前面补三件事：
     * 1. 会话歌手确实是联唱名单（含 `/`），且首位与 CarLife 的歌手一致；
     * 2. 歌名允许一边是另一边的前缀（现场常见 `(Live)` / `(女版)` 后缀差异）；
     * 3. 两边时长都有值时必须相差 < 1 秒——同名不同版本靠它挡住。
     *
     * 通过后再用 [LyricLines.matchesSong] 做归属校验，并复用原有的三条门。
     *
     * @return 可用的歌词行；不满足任一条件返回 null（调用方按普通歌名处理）。
     */
    fun lyricForMultipleArtists(
        nowMillis: Long,
        lastMediaInfoAtMillis: Long,
        latest: CarLifeMediaInfo,
        base: CarLifeMediaInfo?,
        sessionTitle: String?,
        sessionArtist: String?,
        sessionDurationMs: Long,
    ): String? {
        if (sessionTitle.isNullOrBlank() || base == null) return null
        val session = sessionTitle.trim()
        val baseSong = base.song.trim()
        if (baseSong.isEmpty()) return null
        val artist = sessionArtist?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if ('/' !in artist) return null
        val lead = artist.substringBefore('/').trim()
        if (lead.isEmpty() || lead != base.artist.trim()) return null
        val titleMatches =
            session == baseSong || session.startsWith(baseSong) || baseSong.startsWith(session)
        if (!titleMatches) return null
        if (base.duration <= 0 || sessionDurationMs <= 0L) return null
        if (kotlin.math.abs(sessionDurationMs - base.duration) >= SAME_TRACK_DURATION_TOLERANCE_MILLIS) return null
        // 复用原有三条门：确实是歌词行 / CarLife 还在推 / 与真实曲目同一首
        if (!shouldShowCarLifeLyric(nowMillis, lastMediaInfoAtMillis, latest, base, baseSong, lead)) return null
        if (!LyricLines.matchesSong(latest, base)) return null
        return latest.song.takeIf { it.isNotBlank() }
    }

    /** 「同一首歌」的时长容差：超过它一律当成另一版（Live / remix / 翻唱）。 */
    private const val SAME_TRACK_DURATION_TOLERANCE_MILLIS = 1_000L
}
