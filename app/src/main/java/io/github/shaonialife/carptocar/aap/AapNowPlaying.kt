package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.mediaplayback.message.MediaPlaybackMetadataOuterClass.MediaPlaybackMetadata
import aap_protobuf.service.mediaplayback.message.MediaPlaybackStatusOuterClass.MediaPlaybackStatus
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.protobuf.ByteString
import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.carlife.CarLifeMediaInfo
import io.github.shaonialife.carptocar.carlife.LyricLines
import io.github.shaonialife.carptocar.media.MediaSessionsState
import net.prototux.aare.aap.channels.MediaPlaybackChannel

/**
 * 把 CarLife 的媒体信息推到 AA 的 Now-Playing 通道（车机自绘的媒体卡片 / 仪表）。
 *
 * ## 数据来源
 *
 * - 曲目信息：CarLife 引擎的 `MD_MEDIA_INFO`（歌名/歌手/专辑/时长/封面）优先；
 *   引擎没参与时回落到本机媒体会话（[MediaSessionsState]）。
 * - 歌词：两条来源，CarLife 歌词行优先，其次播放器通知里的歌词行
 *   （`media/lyric`，通知使用权那条路）。AA 的 metadata **没有歌词字段**，
 *   所以歌词占 `song`、歌名降级到 `artist`——与 CarPlay 侧 `0x5001` 同一套取舍。
 * - 播放状态：本机媒体会话，与 CarPlay 的「是否在播」同一判据。
 *
 * 状态没有**回调式**通知，所以用 2 秒轮询 + 变化才发；元数据靠监听，同样去重
 * （同一首歌反复下发时不重复推，免得车机卡片闪烁）。
 *
 * 车机没声明 mediaPlaybackService 时 channel 为 null，本类整体不启动。
 */
class AapNowPlaying(
    /** 落盘诊断（部分 ROM 吞 logcat，关键节点必须能事后翻文件）。 */
    private val diag: (String) -> Unit = {},
) {
    private companion object {
        const val TAG = "AapNowPlaying"
        const val STATUS_POLL_MS = 2_000L

        /** CarLife 快照的新鲜期：与 iAP2 侧歌词窗口一致（`NowPlayingSourcePolicy`）。 */
        const val CARLIFE_FRESH_MS = 5_000L

        /** 通知歌词的新鲜期：与 `PlayerLyricState.STALE_AFTER_MS` 一致。 */
        const val NOTIFICATION_LYRIC_WINDOW_MS = 20_000L
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var channel: MediaPlaybackChannel? = null

    /** 已推送的 metadata 指纹（song|artist|album|duration），去重用。 */
    @Volatile private var lastKey: String? = null

    /** 已推送的播放状态；null = 还没推过。 */
    @Volatile private var lastState: MediaPlaybackStatus.State? = null

    /**
     * CarLife 媒体信息到达（真实曲目或歌词行都走这里）。
     *
     * 不直接用入参组装：`CarLifeHijack` 在广播前已经更新了快照，从快照读能同时拿到
     * 「真实曲目 + 当前行」，不必自己再判一遍哪条是歌词。
     */
    private val mediaListener: (CarLifeMediaInfo) -> Unit = { pushFromMediaState() }

    /** 媒体会话 / 通知歌词变化（[MediaSessionsState] 只在内容真正变化时回调）。 */
    private val stateListener: () -> Unit = { pushFromMediaState() }

    private val tick =
        object : Runnable {
            override fun run() {
                if (channel == null) return
                pushStatus()
                handler.postDelayed(this, STATUS_POLL_MS)
            }
        }

    fun start(playback: MediaPlaybackChannel?) {
        if (playback == null) return
        if (channel === playback) return
        stop()
        channel = playback
        lastKey = null
        lastState = null
        CarLifeHijack.addMediaInfoListener(mediaListener)
        MediaSessionsState.addListener(stateListener)
        // 已经有一首在播时立刻补一条，不必等下一首歌。
        pushFromMediaState()
        pushStatus()
        handler.postDelayed(tick, STATUS_POLL_MS)
        Log.i(TAG, "started on channel ${playback.id}")
        diag("AA nowplaying start channel=${playback.id}")
    }

    fun stop() {
        if (channel == null) return
        CarLifeHijack.removeMediaInfoListener(mediaListener)
        MediaSessionsState.removeListener(stateListener)
        handler.removeCallbacks(tick)
        channel = null
        lastKey = null
        lastState = null
    }

    /**
     * 组装并推送当前曲目 / 歌词。
     *
     * ## 曲目信息的优先级
     *
     * 1. **CarLife 快照**（新鲜时）——专辑/时长/封面最全，且与车机画面上放的是同一首；
     * 2. 本机媒体会话（[MediaSessionsState.nowPlaying]）——用户直接在手机上用 QQ 音乐
     *    / 网易云放歌、CarLife 引擎没参与时的唯一来源。
     *
     * ## 歌词的优先级
     *
     * CarLife 歌词行 > 通知歌词。CarLife 那条带进度对齐、与投屏画面严格同源；
     * 通知那条是补充（用户绕过 CarLife 播放器时才有），所以只在前者缺失时顶上。
     */
    private fun pushFromMediaState() {
        if (channel == null) return
        val carlif = CarLifeHijack.latestSongMediaInfo
        val carlifFresh = isFresh(CarLifeHijack.latestMediaInfoAtMillis)
        val np = MediaSessionsState.nowPlaying

        val song = if (carlifFresh) carlif?.song else np?.title
        val artist = if (carlifFresh) carlif?.artist else np?.artist
        val album = if (carlifFresh) carlif?.album else np?.album
        val duration =
            if (carlifFresh) {
                carlif?.duration ?: 0
            } else {
                ((np?.durationMs ?: 0L) / 1000L).toInt()
            }
        // 只有 CarLife 那边有封面字节；MediaSession 的封面是 Bitmap，压成 JPEG 要
        // 几十毫秒且这层跑在主线程，先不发——车机卡片没封面好过卡一下。
        val art = if (carlifFresh) carlif?.albumArt else null

        val lyric = freshCarLifeLyric() ?: freshNotificationLyric()
        if (song.isNullOrBlank() && artist.isNullOrBlank() && lyric == null) return
        emit(
            song = lyric ?: song.orEmpty(),
            // 有歌词时把「歌名-歌手」降到副标题，与 CarPlay 侧 `0x5001` 同一套取舍：
            // AA 的 metadata 只有 song/artist 两个文本位，歌词占位就必须让出歌名。
            artist = if (lyric != null) joined(song.orEmpty(), artist.orEmpty()) else artist.orEmpty(),
            album = album.orEmpty(),
            duration = duration,
            art = art,
        )
    }

    private fun emit(
        song: String,
        artist: String,
        album: String,
        duration: Int,
        art: ByteArray?,
    ) {
        val ch = channel ?: return
        if (song.isBlank() && artist.isBlank()) return
        // 指纹含 song：歌词每换一行都要重推，只按 songId 去重会把整首歌的歌词挡在门外。
        val key = "$song|$artist|$album|$duration"
        if (key == lastKey) return
        lastKey = key
        val b =
            MediaPlaybackMetadata
                .newBuilder()
                .setSong(song)
                .setArtist(artist)
                .setAlbum(album)
        if (duration > 0) b.setDurationSeconds(duration)
        art?.takeIf { it.isNotEmpty() }?.let { b.setAlbumArt(ByteString.copyFrom(it)) }
        runCatching { ch.metadata(b.build()) }
            .onSuccess {
                Log.i(TAG, "metadata $song - $artist")
                diag("AA nowplaying metadata $song - $artist")
            }.onFailure { Log.w(TAG, "metadata failed", it) }
    }

    /**
     * CarLife 当前行是否就是歌词行，且还在推。
     *
     * 窗口与 iAP2 侧一致（[NowPlayingSourcePolicy.LYRIC_WINDOW_MILLIS]）：CarLife
     * 停推超过 5 秒就说明这首歌不是它在放，不能再拿旧歌词压着通知那条。
     */
    private fun freshCarLifeLyric(): String? {
        val latest = CarLifeHijack.latestMediaInfo ?: return null
        if (!isFresh(CarLifeHijack.latestMediaInfoAtMillis)) return null
        if (!LyricLines.isLyricLine(latest, CarLifeHijack.latestSongMediaInfo)) return null
        return latest.song.takeIf { it.isNotBlank() }
    }

    /** 播放器通知里的歌词行（[MediaSessionsState.lyric]），超期即视为无效。 */
    private fun freshNotificationLyric(): String? {
        val lyric = MediaSessionsState.lyric ?: return null
        val age = SystemClock.elapsedRealtime() - lyric.atMs
        if (age < 0 || age > NOTIFICATION_LYRIC_WINDOW_MS) return null
        return lyric.text.takeIf { it.isNotBlank() }
    }

    private fun isFresh(uptimeMs: Long): Boolean {
        if (uptimeMs <= 0L) return false
        val age = SystemClock.uptimeMillis() - uptimeMs
        return age in 0..CARLIFE_FRESH_MS
    }

    /** 歌词占位时副标题的形态：`歌名-歌手`，缺一个就只发有的那个。 */
    private fun joined(
        song: String,
        artist: String,
    ): String =
        when {
            artist.isBlank() -> song
            song.isBlank() -> artist
            else -> "$song-$artist"
        }

    private fun pushStatus() {
        val ch = channel ?: return
        val playing = MediaSessionsState.accessGranted && MediaSessionsState.nowPlaying?.playing == true
        val state =
            if (playing) {
                MediaPlaybackStatus.State.PLAYING
            } else if (lastKey != null) {
                MediaPlaybackStatus.State.PAUSED
            } else {
                MediaPlaybackStatus.State.STOPPED
            }
        if (state == lastState) return
        lastState = state
        val b = MediaPlaybackStatus.newBuilder().setState(state)
        MediaSessionsState.nowPlaying?.let { np ->
            np.pkg?.let { b.setMediaSource(it) }
            np.positionMs.takeIf { it > 0 }?.let { b.setPlaybackSeconds((it / 1000L).toInt()) }
        }
        runCatching { ch.status(b.build()) }
            .onSuccess {
                Log.i(TAG, "status $state")
                diag("AA nowplaying status $state")
            }.onFailure { Log.w(TAG, "status failed", it) }
    }
}
