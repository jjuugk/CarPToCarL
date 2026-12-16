package io.github.shaonialife.carptocar.protocol

import io.github.shaonialife.carptocar.protocol.media.VideoSink

/** 画面源的输出挂载与反向控制契约；引擎私有报文由适配器编码。 */
interface ProjectionSource {
    val isAttached: Boolean
    val isActive: Boolean
    val canvasWidthPx: Int
    val canvasHeightPx: Int

    fun attachVideo(
        sink: VideoSink,
        log: (String) -> Unit,
    )

    fun detachVideo()

    fun sendMediaKey(keyCode: Int): Boolean

    fun sendVoiceKey(keyCode: Int): Boolean

    fun startVoiceControl(): Boolean

    fun sendHardKey(keyCode: Int): Boolean

    fun touch(
        slot: Int,
        x: Int,
        y: Int,
        down: Boolean,
    ): Boolean

    fun requestKeyFrame(): Boolean
}

/** 一次只激活一个画面源，未装配时保持无源语义。替换适配器不会拉起或停止引擎。 */
class SourceRouterEngine {
    @Volatile
    private var source: ProjectionSource? = null

    fun install(source: ProjectionSource) {
        this.source = source
    }

    val isAttached: Boolean get() = source?.isAttached == true
    val isActive: Boolean get() = source?.isActive == true
    val canvasWidthPx: Int get() = source?.canvasWidthPx ?: 0
    val canvasHeightPx: Int get() = source?.canvasHeightPx ?: 0

    fun attachVideo(
        sink: VideoSink,
        log: (String) -> Unit,
    ) {
        source?.attachVideo(sink, log)
    }

    fun detachVideo() {
        source?.detachVideo()
    }

    fun sendMediaKey(keyCode: Int): Boolean = source?.sendMediaKey(keyCode) ?: false

    fun sendVoiceKey(keyCode: Int): Boolean = source?.sendVoiceKey(keyCode) ?: false

    fun startVoiceControl(): Boolean = source?.startVoiceControl() ?: false

    fun sendHardKey(keyCode: Int): Boolean = source?.sendHardKey(keyCode) ?: false

    fun touch(
        slot: Int,
        x: Int,
        y: Int,
        down: Boolean,
    ): Boolean = source?.touch(slot, x, y, down) ?: false

    fun requestKeyFrame(): Boolean = source?.requestKeyFrame() ?: false
}
