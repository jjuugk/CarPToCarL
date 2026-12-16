package io.github.shaonialife.carptocar.carlife

import io.github.shaonialife.carptocar.protocol.ProjectionSource
import io.github.shaonialife.carptocar.protocol.media.VideoSink

/** 本地 CarLife 劫持的适配器；只委托原有实现，保留按键、缓存回放和报文时序。 */
object CarLifeSource : ProjectionSource {
    override val isAttached: Boolean get() = CarLifeHijack.isAttached
    override val isActive: Boolean get() = CarLifeHijack.isActive
    override val canvasWidthPx: Int get() = CarLifeHijack.canvasWidthPx
    override val canvasHeightPx: Int get() = CarLifeHijack.canvasHeightPx

    override fun attachVideo(
        sink: VideoSink,
        log: (String) -> Unit,
    ) = CarLifeHijack.attach(sink, log)

    override fun detachVideo() = CarLifeHijack.detach()

    override fun sendMediaKey(keyCode: Int): Boolean = CarLifeHijack.sendMediaKey(keyCode)

    override fun sendVoiceKey(keyCode: Int): Boolean = CarLifeHijack.sendVoiceKeyOnTouch(keyCode)

    override fun startVoiceControl(): Boolean =
        CarLifeHijack.sendVoiceControl(CarLifeProtocol.VoiceControl.START_COMMAND, CarLifeProtocol.VoiceControl.START_OPT)

    override fun sendHardKey(keyCode: Int): Boolean = CarLifeHijack.sendKnobHardKey(keyCode)

    override fun touch(
        slot: Int,
        x: Int,
        y: Int,
        down: Boolean,
    ): Boolean = CarLifeHijack.handleTouch(slot, x, y, down)

    override fun requestKeyFrame(): Boolean = CarLifeHijack.requestAaKeyFrame()
}
