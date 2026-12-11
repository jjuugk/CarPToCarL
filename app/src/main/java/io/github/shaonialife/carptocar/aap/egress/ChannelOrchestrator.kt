package io.github.shaonialife.carptocar.aap.egress

import android.content.Context
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.aap.AapAppLog as Log

/**
 * 通道切换的轻量替身（无 root）。
 *
 * 上游 AADisplay 的 ChannelOrchestrator 会 settle 取画后端、开关前台服务、操作共享虚拟屏
 * 与 live-bit —— 全部依赖 root/LSPosed，这里一律不做。USB 入口只调用 switchTo(AAP)，
 * 本替身把它塌缩为两件事：
 *  1. 持久化通道偏好（供 [EgressChannel.useAapEgress] 判定）；
 *  2. 把主仓的 [LinkRouter] 切到 AA 协议，让 CarLife 数据真正改投 AA sink。
 *
 * 这样原样搬入的 USB 入口代码一行不改，且不需要 root 就能把数据出口切过去。
 */
object ChannelOrchestrator {
    private const val TAG = "AAP_ChannelOrch"

    fun switchTo(
        context: Context,
        channel: Int,
        onComplete: (() -> Unit)? = null,
    ) {
        EgressChannel.set(context, channel)
        val target =
            if (channel == EgressChannel.CHANNEL_AAP) LinkProtocol.AA else LinkProtocol.CARPLAY
        val ok = LinkRouter.select(target)
        Log.i(TAG, "switchTo channel=$channel → protocol=$target ok=$ok")
        onComplete?.invoke()
    }

    /** AutoArm / 状态页重入用：本替身只需确保协议与持久化通道一致。 */
    fun ensureArmedCurrent(context: Context) {
        val channel = EgressChannel.get(context)
        val target =
            if (channel == EgressChannel.CHANNEL_AAP) LinkProtocol.AA else LinkProtocol.CARPLAY
        if (LinkRouter.current != target) LinkRouter.select(target)
    }
}
