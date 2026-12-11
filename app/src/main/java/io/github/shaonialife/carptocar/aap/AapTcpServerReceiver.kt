package io.github.shaonialife.carptocar.aap

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.shaonialife.carptocar.aap.egress.ChannelOrchestrator
import io.github.shaonialife.carptocar.aap.egress.EgressChannel
import kotlin.concurrent.thread
import io.github.shaonialife.carptocar.aap.AapAppLog as Log

/**
 * DHU ADB 隧道调试入口。仅用于本地联调：收到广播后把 LinkRouter 切到 AA，
 * 并在指定端口开 TCP server 等车机连入。走标准 Android 广播，adb shell 可直接触发：
 *
 * ```
 * adb shell am broadcast -a io.github.shaonialife.carptocar.aap.TCP_SERVER \
 *     --ei port 5277 -n io.github.shaonialife.carptocar.debug/io.github.shaonialife.carptocar.aap.AapTcpServerReceiver
 * ```
 *
 * action 用应用私有前缀 + exported=false 限制，外部 App 无法触发；adb shell 以系统身份
 * 可送达。默认端口 5277（DHU 官方车机服务器端口）。
 */
class AapTcpServerReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ACTION) return
        val app = context.applicationContext
        val port = intent.getIntExtra(EXTRA_PORT, DEFAULT_PORT)
        Log.i(TAG, "AapTcpServerReceiver: action port=$port")

        // 确保 install 过（AA 协议已注册进 LinkRouter、证书已备）。
        AapLinkManager.install(app)
        // 持久化通道 + 切协议，等价于 USB 入口那套，但不碰 USB。
        ChannelOrchestrator.switchTo(app, EgressChannel.CHANNEL_AAP)

        thread(name = "aap-tcp-receiver", isDaemon = true) {
            val ok = AapLinkManager.connectTcpServer(port)
            Log.i(TAG, "AapTcpServerReceiver: connectTcpServer port=$port ok=$ok")
        }
    }

    companion object {
        const val ACTION = "io.github.shaonialife.carptocar.aap.TCP_SERVER"
        const val EXTRA_PORT = "port"
        const val DEFAULT_PORT = 5277
        private const val TAG = "AapLinkManager"
    }
}
