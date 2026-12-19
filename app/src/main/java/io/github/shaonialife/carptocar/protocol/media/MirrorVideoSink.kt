package io.github.shaonialife.carptocar.protocol.media

/**
 * 把源的一路 H.264 **原样**同时送给主屏与仪表屏（Alt Screen）两个发送端：
 * 不重编码、不裁剪、不二次合成——两路拿到的是同一批 Annex-B 帧。
 *
 * 设计约束：
 *  - [isRunning] 与 [submitH264] 的返回值只跟主屏走：源侧（CarLife 劫持）的缓存 /
 *    重放 / 首帧门策略始终以主屏通道为准，仪表屏未启用时等价于单主屏直连；
 *  - 仪表屏发送端可以为 null（车机未声明 altScreen、或仪表屏启动失败），此时每项
 *    调用退化为只走主屏；
 *  - 两个发送端各自持有独立的加密密钥/帧计数器/socket（见 `VideoSender`），所以这里
 *    只是把同一帧分发给两个 sink，不能合并成同一个 sender；
 *  - [stop] 两边一起停：切协议或会话退役时不能把仪表屏通道留在半开状态。
 */
class MirrorVideoSink(
    private val primary: () -> VideoSink?,
    private val mirror: () -> VideoSink?,
) : VideoSink {
    override val isRunning: Boolean
        get() = primary()?.isRunning == true

    override fun seedCsd(annexB: ByteArray) {
        val main = primary()
        val alt = mirror()
        main?.seedCsd(annexB)
        alt?.seedCsd(annexB)
    }

    override fun submitH264(
        data: ByteArray,
        keyFrame: Boolean,
        sourceTimestampMs: Long?,
    ): Boolean {
        val main = primary()
        val alt = mirror()
        val sent = main?.submitH264(data, keyFrame, sourceTimestampMs) ?: false
        alt?.submitH264(data, keyFrame, sourceTimestampMs)
        return sent
    }

    override fun onSourceRestart(reason: String) {
        val main = primary()
        val alt = mirror()
        main?.onSourceRestart(reason)
        alt?.onSourceRestart(reason)
    }

    override fun noteWriteStall() {
        val main = primary()
        val alt = mirror()
        main?.noteWriteStall()
        alt?.noteWriteStall()
    }

    override fun requestKeyFrame(): Boolean {
        val main = primary()
        val alt = mirror()
        val requested = main?.requestKeyFrame() ?: false
        alt?.requestKeyFrame()
        return requested
    }

    override fun pushNotice(lines: List<String>): Boolean {
        val main = primary()
        val alt = mirror()
        val pushed = main?.pushNotice(lines) ?: false
        alt?.pushNotice(lines)
        return pushed
    }

    override fun stop() {
        val main = primary()
        val alt = mirror()
        main?.stop()
        alt?.stop()
    }
}
