package io.github.shaonialife.carptocar.protocol

import io.github.shaonialife.carptocar.protocol.media.AudioSink
import io.github.shaonialife.carptocar.protocol.media.VideoSink

/**
 * 协议路由核心：把「源」与「协议实现」解耦的中间层。
 *
 * 源侧（CarLifeHijack / CarLifeAudioSink）只持有三个**恒定的 facade 对象**
 * （[video] / [mediaAudio] / [navAudio]），它们把调用转发到当前选中协议的
 * [ProtocolSinks]。切换协议只换转发目标，源侧代码一行不动。
 *
 * 默认协议 [LinkProtocol.CARPLAY]：未注册任何实现时 facade 全部 no-op，
 * 行为等价于「没有 sink」——与既有「未开启则丢弃」语义一致。
 *
 * 本类不依赖 Android Context（存储走 [ProtocolStore] 接口），可纯 JVM 单测。
 */
class LinkRouterEngine(
    private val store: ProtocolStore,
) {
    /** 每个协议注册的 sink 集。缺省为空集（no-op）。 */
    private val registry = mutableMapOf<LinkProtocol, ProtocolSinks>()

    /** 当前协议。读取 preference，脏值回落 CARPLAY。 */
    @Volatile
    var current: LinkProtocol = LinkProtocol.fromPrefKey(store.load())
        private set

    /** 当前协议实际生效的 sink 集（未注册则为空集）。 */
    private val active: ProtocolSinks
        get() = registry[current] ?: ProtocolSinks()

    // ------------------------------------------------------------------
    // 对外暴露的三个恒定 facade —— 源侧只认这三个对象，身份永不改变
    // ------------------------------------------------------------------

    val video: VideoSink = object : VideoSink {
        override val isRunning: Boolean get() = active.video?.isRunning == true
        override fun seedCsd(annexB: ByteArray) = active.video?.seedCsd(annexB) ?: Unit
        override fun submitH264(data: ByteArray, keyFrame: Boolean, sourceTimestampMs: Long?): Boolean =
            active.video?.submitH264(data, keyFrame, sourceTimestampMs) ?: false
        override fun onSourceRestart(reason: String) = active.video?.onSourceRestart(reason) ?: Unit
        override fun noteWriteStall() = active.video?.noteWriteStall() ?: Unit
        override fun requestKeyFrame(): Boolean = active.video?.requestKeyFrame() ?: false
        override fun pushNotice(lines: List<String>): Boolean = active.video?.pushNotice(lines) ?: false
        override fun stop() = active.video?.stop() ?: Unit
    }

    val mediaAudio: AudioSink = object : AudioSink {
        override val isRunning: Boolean get() = active.mediaAudio?.isRunning == true
        override fun feedPcm(srcPcm: ByteArray, size: Int, srcRate: Int, srcChannels: Int) =
            active.mediaAudio?.feedPcm(srcPcm, size, srcRate, srcChannels) ?: Unit
        override fun onRecorded() = active.mediaAudio?.onRecorded() ?: Unit
        override fun noteUnderflow(): Boolean = active.mediaAudio?.noteUnderflow() ?: false
        override fun clearPcm() = active.mediaAudio?.clearPcm() ?: Unit
        override fun restartPipeline(reason: String): Boolean =
            active.mediaAudio?.restartPipeline(reason) ?: false
        override fun stop() = active.mediaAudio?.stop() ?: Unit
    }

    val navAudio: AudioSink = object : AudioSink {
        override val isRunning: Boolean get() = active.navAudio?.isRunning == true
        override fun feedPcm(srcPcm: ByteArray, size: Int, srcRate: Int, srcChannels: Int) =
            active.navAudio?.feedPcm(srcPcm, size, srcRate, srcChannels) ?: Unit
        override fun onRecorded() = active.navAudio?.onRecorded() ?: Unit
        override fun noteUnderflow(): Boolean = active.navAudio?.noteUnderflow() ?: false
        override fun clearPcm() = active.navAudio?.clearPcm() ?: Unit
        override fun restartPipeline(reason: String): Boolean =
            active.navAudio?.restartPipeline(reason) ?: false
        override fun stop() = active.navAudio?.stop() ?: Unit
    }

    // ------------------------------------------------------------------
    // 协议实现注册 & 切换
    // ------------------------------------------------------------------

    /**
     * 注册/更新某协议的 sink 集。会话重建时同一协议会反复注册新实例，旧实例由
     * 协议实现自己负责释放；这里只替换引用。
     */
    fun register(protocol: LinkProtocol, sinks: ProtocolSinks) {
        registry[protocol] = sinks
    }

    /** 注销某协议（如连接失败清理）。注销后该协议 facade 变 no-op。 */
    fun unregister(protocol: LinkProtocol) {
        registry.remove(protocol)
    }

    /**
     * 切换当前协议：先停掉旧协议在用的 sink，再改转发目标并落盘。
     *
     * 注意**不**负责启动新协议——启动是协议实现自己的职责（AirPlay 走 RTSP 会话、
     * AA 走 AAP 会话）。这里只做「停旧 + 换路」，避免把两种会话生命周期耦合进来。
     *
     * @return true = 确实发生了切换；false = 目标就是当前协议，未动作
     */
    fun select(protocol: LinkProtocol): Boolean {
        if (protocol == current) return false
        // 停旧：只停当前协议注册的那套 sink
        registry[current]?.let { old ->
            old.video?.stop()
            old.mediaAudio?.stop()
            old.navAudio?.stop()
        }
        current = protocol
        store.save(protocol.prefKey)
        return true
    }

    /** 重新读取偏好（App 从后台恢复、偏好被外部改动时调用）。 */
    fun reload() {
        current = LinkProtocol.fromPrefKey(store.load())
    }

    /** 供诊断/日志：当前协议各路是否就绪。 */
    fun describe(): String =
        "protocol=${current.prefKey} video=${active.video?.isRunning == true} " +
            "media=${active.mediaAudio?.isRunning == true} nav=${active.navAudio?.isRunning == true}"
}
