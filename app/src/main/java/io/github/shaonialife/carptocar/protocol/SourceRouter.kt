package io.github.shaonialife.carptocar.protocol

/** 各车机协议通过这里回传输入；视频源统一挂在 LinkRouter 的固定 facade 上。 */
object SourceRouter {
    private val engine = SourceRouterEngine()

    fun install(source: ProjectionSource) = engine.install(source)

    val isAttached: Boolean get() = engine.isAttached
    val isActive: Boolean get() = engine.isActive
    val canvasWidthPx: Int get() = engine.canvasWidthPx
    val canvasHeightPx: Int get() = engine.canvasHeightPx

    fun attachVideo(log: (String) -> Unit) = engine.attachVideo(LinkRouter.video, log)

    fun detachVideo() = engine.detachVideo()

    fun sendMediaKey(keyCode: Int): Boolean = engine.sendMediaKey(keyCode)

    fun sendVoiceKeyOnTouch(keyCode: Int): Boolean = engine.sendVoiceKey(keyCode)

    fun startVoiceControl(): Boolean = engine.startVoiceControl()

    fun sendKnobHardKey(keyCode: Int): Boolean = engine.sendHardKey(keyCode)

    fun handleTouch(
        slot: Int,
        x: Int,
        y: Int,
        down: Boolean,
    ): Boolean = engine.touch(slot, x, y, down)

    fun requestKeyFrame(): Boolean = engine.requestKeyFrame()
}
