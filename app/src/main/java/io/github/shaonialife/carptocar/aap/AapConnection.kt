package io.github.shaonialife.carptocar.aap

import io.github.shaonialife.carptocar.protocol.ConnectionRouter
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.ProtocolConnection

/** Android Auto 的连接适配器；线程、USB 授权和会话仍由原实现负责。 */
object AapConnection {
    fun install() {
        ConnectionRouter.register(
            LinkProtocol.AA,
            ProtocolConnection(
                start = { _, requestUsbPermission ->
                    AapLinkManager.connectDefault(requestUsbPermission)
                },
                stop = { _ -> AapLinkManager.stop() },
            ),
        )
    }
}
