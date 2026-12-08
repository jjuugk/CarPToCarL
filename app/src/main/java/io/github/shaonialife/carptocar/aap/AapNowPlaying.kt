package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.mediaplayback.message.MediaPlaybackMetadataOuterClass.MediaPlaybackMetadata
import aap_protobuf.service.mediaplayback.message.MediaPlaybackStatusOuterClass.MediaPlaybackStatus
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.protobuf.ByteString
import io.github.shaonialife.carptocar.carlife.CarLifeHijack
import io.github.shaonialife.carptocar.carlife.CarLifeMediaInfo
import io.github.shaonialife.carptocar.media.MediaSessionsState
import net.prototux.aare.aap.channels.MediaPlaybackChannel

/**
 * 把 CarLife 的媒体信息推到 AA 的 Now-Playing 通道（车机自绘的媒体卡片 / 仪表）。
 *
 * ## 数据来源
 *
 * - 曲目信息：CarLife 引擎的 `MD_MEDIA_INFO`（歌名/歌手/专辑/时长/封面），
 *   [CarLifeHijack.addMediaInfoListener] 已经有一份，不必另开解析。
 * - 播放状态：本机媒体会话（[MediaSessionsState]），与 CarPlay 的「是否在播」同一判据。
 *
 * 两者都没有**回调式**的状态通知，所以状态用 2 秒轮询 + 变化才发；元数据靠监听，
 * 同样做去重（同一首歌反复下发时不重复推，免得车机卡片闪烁）。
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
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var channel: MediaPlaybackChannel? = null

    /** 已推送的曲目指纹（songId|song|artist|album|duration），去重用。 */
    @Volatile private var lastKey: String? = null

    /** 已推送的播放状态；null = 还没推过。 */
    @Volatile private var lastState: MediaPlaybackStatus.State? = null

    private val mediaListener: (CarLifeMediaInfo) -> Unit = { info -> pushMetadata(info) }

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
        // 已经有一首在播时立刻补一条，不必等下一首歌。
        CarLifeHijack.latestMediaInfo?.let { pushMetadata(it) }
        pushStatus()
        handler.postDelayed(tick, STATUS_POLL_MS)
        Log.i(TAG, "started on channel ${playback.id}")
        diag("AA nowplaying start channel=${playback.id}")
    }

    fun stop() {
        if (channel == null) return
        CarLifeHijack.removeMediaInfoListener(mediaListener)
        handler.removeCallbacks(tick)
        channel = null
        lastKey = null
        lastState = null
    }

    private fun pushMetadata(info: CarLifeMediaInfo) {
        val ch = channel ?: return
        val key = "${info.songId}|${info.song}|${info.artist}|${info.album}|${info.duration}"
        if (key == lastKey) return
        lastKey = key
        if (info.song.isBlank() && info.artist.isBlank()) return
        val b =
            MediaPlaybackMetadata
                .newBuilder()
                .setSong(info.song)
                .setArtist(info.artist)
                .setAlbum(info.album)
        if (info.duration > 0) b.setDurationSeconds(info.duration)
        info.albumArt?.takeIf { it.isNotEmpty() }?.let { b.setAlbumArt(ByteString.copyFrom(it)) }
        runCatching { ch.metadata(b.build()) }
            .onSuccess {
                Log.i(TAG, "metadata ${info.song} - ${info.artist}")
                diag("AA nowplaying metadata ${info.song} - ${info.artist}")
            }
            .onFailure { Log.w(TAG, "metadata failed", it) }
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
            }
            .onFailure { Log.w(TAG, "status failed", it) }
    }
}
