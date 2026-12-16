package io.github.shaonialife.carptocar.protocol

/**
 * 通用样本投递契约。实际投屏链路使用 [ProjectionSource]、[SourceRouter] 与 [LinkRouter]，
 * 视频/音频落点由 protocol.media 下的 VideoSink / AudioSink 定义。
 */
interface SinkSession<in T> {
    /** 投递一帧/一块样本。返回 true = 已接收；false = 当前不可接收（如发送端未启动）。 */
    fun accept(sample: T): Boolean
}

/** 画面码流源。典型实现是 CarLife 劫持的 H.264 帧泵。 */
interface MediaSource<T> {
    fun attachSink(sink: SinkSession<T>)

    fun detachSink(sink: SinkSession<T>)
}

/**
 * 一个空实现，供阶段 1 的单测与后续门面占位使用。
 * 真链路接入后由 CarLifeModule / CarPlayModule 提供各自实现。
 */
class NoopMediaSource<T> : MediaSource<T> {
    override fun attachSink(sink: SinkSession<T>) = Unit

    override fun detachSink(sink: SinkSession<T>) = Unit
}
