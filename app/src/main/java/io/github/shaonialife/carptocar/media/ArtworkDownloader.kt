package io.github.shaonialife.carptocar.media

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 封面 URI 字节读取：统一字节上限与异常收口，网络选择由调用方注入。
 *
 * 拆出 [open] 是为了让 JVM 单测能验证 2MB 上限/异常行为，不需要 Android 网络栈。
 * 生产调用方必须传「具备 INTERNET + VALIDATED 能力」的网络（车机 AP 无公网，
 * 用默认网络直连 http 封面必失败），见 `MediaListenerService.validatedNetwork()`。
 */
object ArtworkDownloader {
    /** 单张封面下载硬上限，防止坏链把内存/链路打爆。 */
    const val MAX_BYTES: Int = 2 * 1024 * 1024

    /** 连接与读取超时（毫秒）。 */
    const val TIMEOUT_MILLIS: Int = 5_000

    /** 失败冷却（毫秒），与「空封面重试」共用同一节拍。 */
    const val FAILURE_COOLDOWN_MILLIS: Long = 2_000L

    /**
     * 读取字节：超过 [MAX_BYTES]、[open] 抛异常或返回 null 时一律返回 null。
     *
     * 不在这里关闭 [open] 之外的资源；调用方只需提供流，本函数负责关闭。
     */
    fun read(
        source: String,
        open: (String) -> InputStream?,
    ): ByteArray? {
        var result: ByteArray? = null
        runCatching {
            val input = open(source) ?: return@runCatching
            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    if (total + read > MAX_BYTES) return@use
                    out.write(buffer, 0, read)
                    total += read
                }
                result = out.toByteArray()
            }
        }
        return result
    }
}
