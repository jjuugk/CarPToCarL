package io.github.shaonialife.carptocar.protocol

import io.github.shaonialife.carptocar.protocol.media.AudioSink
import io.github.shaonialife.carptocar.protocol.media.VideoSink

/**
 * 一个协议实现注册进 [LinkRouter] 的 sink 三元组。
 *
 * - [video]：画面落点（CarPlay = VideoSender，AA = AapVideoSink）；
 * - [mediaAudio]：媒体音频落点（9240 媒体流）；
 * - [navAudio]：导航播报落点（9241 AltAudio）。
 *
 * 允许部分为 null：某协议不支持导航流时给 null，[LinkRouter] 对该路静默丢弃，
 * 与"未开启声音则丢弃"的既有语义一致。
 */
data class ProtocolSinks(
    val video: VideoSink? = null,
    val mediaAudio: AudioSink? = null,
    val navAudio: AudioSink? = null,
)
