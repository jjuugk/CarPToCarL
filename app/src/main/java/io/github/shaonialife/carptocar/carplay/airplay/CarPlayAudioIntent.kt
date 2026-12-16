package io.github.shaonialife.carptocar.carplay.airplay

/**
 * 源端播放意图（跨会话保留）：决定何时向车机申请主音频，以及车机接管/静音后是否暂停、恢复本机媒体。
 *
 * 车机接管或静音借走主音频后，这次媒体播放即作废：只有新的播放指令才会再去申请主音频，
 * 源端状态重放不会被当成新的播放而反抢车机音源。
 */
internal class CarPlayAudioIntent {
    enum class MediaCommand {
        NONE,
        PAUSE,
        RESUME,
    }

    @get:Synchronized
    var media = false
        private set

    @get:Synchronized
    var navigation = false
        private set

    private var pausedByCarAudioBorrow = false

    /**
     * 「暂停是本机音乐被车机**永久接管**（切原车音源 / 通话把主音频整个拿走）打断的」。
     *
     * 与 [pausedByCarAudioBorrow] 分开记：借用结束要还回音源，永久接管原本是「真让出、
     * 不自动恢复」（避免与车机 FM 双声）。但车机**把主音频还给手机之后**（`transferType=2`），
     * 双声的前提已经不存在，继续不恢复就变成「打完电话再也没声音」——
     * 2026-12-01 用户反馈即此。因此归还时两条记忆都要能触发恢复。
     */
    private var pausedByCarTake = false

    /** [newMediaIntent] = 显式播放指令：布尔值没翻转也算一次新的播放。 */
    @Synchronized
    fun setPlayback(
        media: Boolean,
        navigation: Boolean,
        newMediaIntent: Boolean = false,
    ) {
        if (media != this.media || newMediaIntent) {
            this.media = media
            if (media) {
                pausedByCarAudioBorrow = false
                pausedByCarTake = false
            }
        }
        this.navigation = navigation
    }

    /** 新一轮会话：上一轮的静音记忆不能带过来（否则新会话里一次归还就误启动音乐）。 */
    @Synchronized
    fun reset(mediaPlaying: Boolean) {
        pausedByCarAudioBorrow = false
        pausedByCarTake = false
        media = mediaPlaying
        navigation = false
    }

    /**
     * - 永久接管（切到原车 FM / 通话）：暂停媒体，记住「是被接管打断的」；只有车机把
     *   主音频还回来时才恢复（没还回来就一直是它的，不抢）。
     * - 受限借用（静音键/原车通话）：记住借用前在播，暂停媒体；重复的借用通知不抹掉这条记忆；
     * - 归还手机：借用前或接管前确由本机在播就恢复。
     */
    /**
     * @param inCall 当前正在通话。通话中车机把主音频还回来（`transferType=2` 常见于通话转接、
     *   或车机在通话中途归还音频）时**不**恢复媒体播放：既不该在通话里放音乐，也不该在中途
     *   重开一条媒体流把接收端的通话通路顶掉。这次归还的记忆保留着，挂断后由通话看门狗
     *   （`releaseCarPauseGate`）统一解门禁并恢复。
     */
    @Synchronized
    fun onCarAudioTransfer(
        transfer: AirPlayResourceState.CarAudioTransfer,
        currentlyPlaying: Boolean = false,
        inCall: Boolean = false,
    ): MediaCommand {
        val wasPlaying = media || currentlyPlaying
        return when (transfer) {
            AirPlayResourceState.CarAudioTransfer.TAKEN_PERMANENTLY,
            AirPlayResourceState.CarAudioTransfer.BORROWED_CONSTRAINED,
            -> {
                if (transfer == AirPlayResourceState.CarAudioTransfer.BORROWED_CONSTRAINED) {
                    pausedByCarAudioBorrow = wasPlaying || pausedByCarAudioBorrow
                } else {
                    pausedByCarTake = wasPlaying || pausedByCarTake
                }
                if (!wasPlaying) return MediaCommand.NONE
                media = false
                MediaCommand.PAUSE
            }

            AirPlayResourceState.CarAudioTransfer.UNBORROWED_TO_PHONE -> {
                if (!pausedByCarAudioBorrow && !pausedByCarTake) return MediaCommand.NONE
                if (inCall) return MediaCommand.NONE
                pausedByCarAudioBorrow = false
                pausedByCarTake = false
                media = true
                MediaCommand.RESUME
            }
        }
    }
}
