package io.github.shaonialife.carptocar.carplay

import io.github.shaonialife.carptocar.protocol.ConnectionRouter
import io.github.shaonialife.carptocar.protocol.DelegatingAudioSink
import io.github.shaonialife.carptocar.protocol.DelegatingVideoSink
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.protocol.ProtocolConnection
import io.github.shaonialife.carptocar.protocol.ProtocolSinks

/** CarPlay 的总入口和媒体输出装配；构造委托时不启动任何链路。 */
object CarPlayConnection {
    fun install() {
        LinkRouter.register(
            LinkProtocol.CARPLAY,
            ProtocolSinks(
                video = DelegatingVideoSink { SessionController.videoSender },
                mediaAudio = DelegatingAudioSink { SessionController.audioSender },
                navAudio = DelegatingAudioSink { SessionController.navAudioSender },
            ),
        )
        ConnectionRouter.register(
            LinkProtocol.CARPLAY,
            ProtocolConnection(
                start = { context, _ ->
                    SessionController.startConnection(context)
                    true
                },
                stop = { context -> SessionController.disconnect(context) },
                cancel = { context -> SessionController.cancelConnecting(context) },
            ),
        )
    }
}
