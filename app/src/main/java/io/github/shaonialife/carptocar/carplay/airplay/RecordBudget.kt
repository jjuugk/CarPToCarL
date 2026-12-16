package io.github.shaonialife.carptocar.carplay.airplay

import java.net.Socket

/** 一个控制连接上的 RECORD 状态。只串行 RECORD，不挡其它 RTSP 请求或断开连接。 */
internal class RecordBudget(val owner: Socket) {
    private val requestLock = Any()

    @Volatile
    var accepted: Boolean = false
        private set

    @Volatile
    private var firstAttemptAtNanos: Long? = null

    fun <T> serialize(action: () -> T): T = synchronized(requestLock, action)

    fun beginAttempt() {
        // 车机可能先发 Restoring LUM，后回 RECORD；宽限期从尝试开始，但不意味着激活成功。
        if (!accepted) firstAttemptAtNanos = System.nanoTime()
    }

    fun finishAttempt(accepted: Boolean) {
        if (accepted) this.accepted = true
        else if (!this.accepted) firstAttemptAtNanos = null
    }

    fun elapsedSinceAttemptMs(): Long? = firstAttemptAtNanos?.let { (System.nanoTime() - it) / 1_000_000L }
}
