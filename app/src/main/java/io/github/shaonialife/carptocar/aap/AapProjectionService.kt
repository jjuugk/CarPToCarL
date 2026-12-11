package io.github.shaonialife.carptocar.aap

import android.content.Context
import io.github.shaonialife.carptocar.service.CarPlayService
import net.prototux.aare.aap.Transport
import java.util.concurrent.atomic.AtomicReference
import io.github.shaonialife.carptocar.aap.AapAppLog as Log

/**
 * 会话宿主的轻量替身（无 root）。
 *
 * 上游 AADisplay 的 AapProjectionService 是前台服务，内部持有 AapSourceSession（C 类，
 * 依赖 LSPosed 取画）。按「C 类一个不碰」的边界，这里不搬那份源码，而是保留它被
 * USB 入口 / probe 调用的静态契约，把会话实际委托给 [AapLinkManager]——后者用纯 JVM 的
 * AapSessionHost 编排 AAP 协议，画面/声音经 LinkRouter 来自 CarLife 劫持。
 *
 * 于是原样搬入的 AapUsbAccessoryActivity / AapUsbProbe 一行不改即可工作，且全程无 root。
 */
object AapProjectionService {
    private const val TAG = "AAP_ProjectionSvc"

    private val pending = AtomicReference<Transport?>(null)

    /** 当前会话持有的 transport：识别同一 fd 重复 attach，避免误关正在用的 AOA 管道。 */
    @Volatile private var boundTransport: Transport? = null

    @Volatile private var status: String = "idle"

    @Volatile private var usbReplugRequired: Boolean = false

    @Volatile private var usbKillCooldownUntilMs: Long = 0L

    fun start(context: Context) {
        // AA 也需要和 CarPlay 共用前台服务：通知栏状态、断开按钮和后台保活都由它提供。
        CarPlayService.start(context)
        AapLinkManager.install(context)
        status = "started"
        Log.i(TAG, "start: manager installed")
        pending.getAndSet(null)?.let { attachTransport(it, "usb:pending", trustOnFirstUse = true) }
    }

    fun stop(context: Context) {
        AapLinkManager.stop()
        CarPlayService.stop(context)
        boundTransport = null
        pending.set(null)
        status = "stopped"
    }

    fun isSessionArmed(): Boolean = AapLinkManager.isSessionLive()

    fun isProtocolLive(): Boolean = AapLinkManager.isSessionLive()

    fun hasActiveTransport(): Boolean = AapLinkManager.hasActiveTransport() || pending.get() != null

    fun lastStatus(): String = status

    fun isUsbReplugRequired(): Boolean = usbReplugRequired

    fun isUsbKillCooling(): Boolean = System.currentTimeMillis() < usbKillCooldownUntilMs

    fun clearUsbReplugRequired() {
        usbReplugRequired = false
    }

    fun onUsbAccessoryAttached() {
        usbReplugRequired = false
    }

    /**
     * 把已打开的 AOA fd 交给会话。上游语义：会话已存在则立即绑定并返回 true；
     * 否则排队并返回 false，等服务起来后由 start() 排空。这里保持同样契约。
     */
    fun attachTransport(
        transport: Transport,
        peerKey: String,
        trustOnFirstUse: Boolean = true,
        fromAccessoryAttached: Boolean = false,
    ): Boolean {
        if (fromAccessoryAttached) usbReplugRequired = false
        // 同一个 fd 被入口重复 attach（先轮询 armed、再正式 attach）：直接认领，绝不 close。
        if (boundTransport === transport) return true
        if (AapLinkManager.isSessionLive()) {
            // 另一个 fd 想抢占已有会话：关闭它，避免 AOA fd 泄漏（对齐上游 isBoundTo 语义）。
            runCatching { transport.close() }
            return true
        }
        pending.set(transport)
        val ok = AapLinkManager.connect(transportFactory = { transport })
        status = if (ok) "live:$peerKey" else "connect-failed:$peerKey"
        if (ok) {
            boundTransport = transport
            pending.set(null)
            usbKillCooldownUntilMs = 0L
        } else {
            usbReplugRequired = true
            usbKillCooldownUntilMs = System.currentTimeMillis() + 2_000L
        }
        Log.i(TAG, "attachTransport peer=$peerKey accepted=$ok status=$status")
        return ok
    }
}
