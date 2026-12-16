package io.github.shaonialife.carptocar.protocol

import android.content.Context

/** 首页连接、取消、断开统一经过这里；各协议在各自目录注册实现。 */
object ConnectionRouter {
    private val engine = ConnectionRouterEngine<Context> { LinkRouter.current }

    fun register(
        protocol: LinkProtocol,
        connection: ProtocolConnection<Context>,
    ) = engine.register(protocol, connection)

    fun start(
        context: Context,
        requestUsbPermission: Boolean = false,
    ): Boolean = engine.start(context, requestUsbPermission)

    fun stop(
        context: Context,
        protocol: LinkProtocol = LinkRouter.current,
    ) = engine.stop(context, protocol)

    fun cancel(context: Context) = engine.cancel(context)
}
