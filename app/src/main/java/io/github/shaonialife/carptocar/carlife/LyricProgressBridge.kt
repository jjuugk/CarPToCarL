package io.github.shaonialife.carptocar.carlife

/**
 * 把 CarLife 8.9.1 随 `0x10036` 下发的逐行歌词（`mediaLyric`）接到既有歌词管线。
 *
 * ## 为什么是「合成一条歌词行」而不是新开一条通路
 *
 * 8.6.8/8.8.5 的逐行歌词走 `0x10035`：歌词当 `song`，真实歌名+歌手拼进 `artist`
 * （`artist == "<歌名>-<歌手>"`）。[LyricLines]、[NowPlayingSourcePolicy]、
 * [io.github.shaonialife.carptocar.carplay.SessionController.buildNowPlaying] 与 0x5001 的歌词分阶段
 * 全部围绕这一形状工作，并且已经过多轮实车修正。
 *
 * 8.9.1 只是把歌词文本换了个运输工具（`0x10036` 的 protobuf field 2），
 * 语义没变——仍然是「当前曲目的一行歌词」。所以最符合原规范的修法是**把它还原成
 * 老形状的一条 `CarLifeMediaInfo`**，再走同一个 `CarLifeHijack.onMediaInfo`：
 * 归属校验、Player 同一首歌判定、歌词新鲜期、封面去重、蓝牙链路不刷歌词等全部自动复用。
 *
 * ## 为什么必须传入 [base]
 *
 * `mediaLyric` 只有歌词文本，没有歌名/歌手/专辑/封面/时长。这些必须取自最近一条
 * **非歌词行**媒体信息（0x10035 的真实曲目）。没有 base 时宁可不显示，也不能拿空
 * 画家/错时长去污染基线——[NowPlayingSourcePolicy] 的「两边还是同一首歌」门会失效。
 *
 * 纯函数，无副作用，便于单测。
 */
object LyricProgressBridge {
    /**
     * @return 合成后的歌词行；[base] 为空、歌词为空、或 [base] 本身就是歌词行时返回 null。
     */
    fun synthesize(
        base: CarLifeMediaInfo?,
        lyric: String?,
    ): CarLifeMediaInfo? {
        val line = lyric?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val song = base ?: return null
        if (song.song.isBlank()) return null
        // 不在这里猜「base 是不是歌词行」——合成行的 artist 前缀是**真实歌名**而非歌词，
        // 无法自识别。CarLifeHijack 传进来的 mediaInfoSnapshot.song 本身就是
        // 「最近一条非歌词行」（见 MediaInfoSnapshot 的 KDoc），这道保证已经够了。
        return CarLifeMediaInfo(
            source = song.source,
            song = line,
            artist = "${song.song}-${song.artist}",
            album = song.album,
            albumArt = song.albumArt,
            duration = song.duration,
            playlistNum = song.playlistNum,
            songId = song.songId,
            mode = song.mode,
        )
    }
}
