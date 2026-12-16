package io.github.shaonialife.carptocar.protocol

/** 一个协议的连接入口；权限处理和线程选择由界面保留。 */
class ProtocolConnection<C>(
    val start: (context: C, requestUsbPermission: Boolean) -> Boolean,
    val stop: (context: C) -> Unit,
    val cancel: (context: C) -> Unit = stop,
)

/** 只按当前协议分派连接操作，不改变协议选择、握手顺序或异常语义。 */
class ConnectionRouterEngine<C>(
    private val selected: () -> LinkProtocol,
) {
    private val connections = mutableMapOf<LinkProtocol, ProtocolConnection<C>>()

    @Synchronized
    fun register(
        protocol: LinkProtocol,
        connection: ProtocolConnection<C>,
    ) {
        connections[protocol] = connection
    }

    @Synchronized
    private fun endpoint(protocol: LinkProtocol): ProtocolConnection<C>? = connections[protocol]

    fun start(
        context: C,
        requestUsbPermission: Boolean = false,
    ): Boolean = endpoint(selected())?.start?.invoke(context, requestUsbPermission) ?: false

    fun stop(
        context: C,
        protocol: LinkProtocol = selected(),
    ) {
        endpoint(protocol)?.stop?.invoke(context)
    }

    fun cancel(context: C) {
        endpoint(selected())?.cancel?.invoke(context)
    }
}
