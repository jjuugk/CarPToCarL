package io.github.shaonialife.carptocar.protocol

import io.github.shaonialife.carptocar.protocol.media.AudioSink
import io.github.shaonialife.carptocar.protocol.media.VideoSink

/**
 * 动态委托 sink：每次调用都从 [provider] 取当前的真实 sink。
 *
 * 用途：CARPLAY 协议槽位不能绑定某个固定实例——SessionController 会在会话重建 /
 * 主屏归还 / 换流时反复替换 [SessionController.videoSender] 等字段。若注册固定实例，
 * 切换后 facade 仍指向旧对象。用委托读字段则永远命中当前实例，且与"直接读字段"的
 * 旧行为逐字节一致。
 *
 * provider 返回 null（字段被清空）时全部 no-op，等价于"没有 sink"。
 */
class DelegatingVideoSink(
    private val provider: () -> VideoSink?,
) : VideoSink {
    override val isRunning: Boolean get() = provider()?.isRunning == true
    override fun seedCsd(annexB: ByteArray) = provider()?.seedCsd(annexB) ?: Unit
    override fun submitH264(data: ByteArray, keyFrame: Boolean, sourceTimestampMs: Long?): Boolean =
        provider()?.submitH264(data, keyFrame, sourceTimestampMs) ?: false
    override fun onSourceRestart(reason: String) = provider()?.onSourceRestart(reason) ?: Unit
    override fun noteWriteStall() = provider()?.noteWriteStall() ?: Unit
    override fun requestKeyFrame(): Boolean = provider()?.requestKeyFrame() ?: false
    override fun pushNotice(lines: List<String>): Boolean = provider()?.pushNotice(lines) ?: false
    override fun stop() = provider()?.stop() ?: Unit
}

/** 音频侧的 [DelegatingVideoSink] 对应实现。 */
class DelegatingAudioSink(
    private val provider: () -> AudioSink?,
) : AudioSink {
    override val isRunning: Boolean get() = provider()?.isRunning == true
    override fun feedPcm(srcPcm: ByteArray, size: Int, srcRate: Int, srcChannels: Int) =
        provider()?.feedPcm(srcPcm, size, srcRate, srcChannels) ?: Unit
    override fun onRecorded() = provider()?.onRecorded() ?: Unit
    override fun noteUnderflow(): Boolean = provider()?.noteUnderflow() ?: false
    override fun clearPcm() = provider()?.clearPcm() ?: Unit
    override fun restartPipeline(reason: String): Boolean =
        provider()?.restartPipeline(reason) ?: false
    override fun stop() = provider()?.stop() ?: Unit
}
