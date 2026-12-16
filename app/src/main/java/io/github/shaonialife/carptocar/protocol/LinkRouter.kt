package io.github.shaonialife.carptocar.protocol

import io.github.shaonialife.carptocar.protocol.media.AudioSink
import io.github.shaonialife.carptocar.protocol.media.VideoSink

/**
 * 全局协议路由单例。
 *
 * [video] / [mediaAudio] / [navAudio] 是身份恒定的 facade——CarLife 源只 attach
 * 一次，之后切换协议只换路由目标，源侧不感知。底层实现可注入（便于单测）。
 */
object LinkRouter {
    private val store = SwitchableProtocolStore()
    private val engine = LinkRouterEngine(store)

    val video: VideoSink get() = engine.video
    val mediaAudio: AudioSink get() = engine.mediaAudio
    val navAudio: AudioSink get() = engine.navAudio

    val current: LinkProtocol get() = engine.current

    /**
     * App 启动时用真实 SharedPreferences 后端替换内存后端，并立即重新读取偏好。
     * 必须在任何 [register]/[select] 之前调用：否则偏好还没落地，内存值会先被写坏。
     */
    fun installStore(prefStore: ProtocolStore) {
        store.setBacking(prefStore)
        engine.reload()
    }

    fun register(protocol: LinkProtocol, sinks: ProtocolSinks) = engine.register(protocol, sinks)
    fun unregister(protocol: LinkProtocol) = engine.unregister(protocol)
    fun select(protocol: LinkProtocol): Boolean = engine.select(protocol)
    fun reload() = engine.reload()
    fun describe(): String = engine.describe()

    /** 供单测直接驱动引擎（隔离于全局单例的偏好）。 */
    internal fun engineForTest(): LinkRouterEngine = engine
}
