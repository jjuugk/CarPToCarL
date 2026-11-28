package io.github.shaonialife.carptocar.transport

import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class Iap2LinkChannelTest {
    @Test
    fun firstWriteFailurePreservesCauseAndCounts() {
        val brokenPipe = IOException("Broken pipe")
        val stream = object : DuplexStream {
            override fun read(buffer: ByteArray): Int = -1

            override fun write(bytes: ByteArray) = throw brokenPipe

            override fun close() = Unit
        }

        Iap2LinkChannel(stream).use { channel ->
            val failure = assertThrows(IOException::class.java) { channel.awaitReady(2_000) }
            val message = failure.message.orEmpty()
            assertTrue(message.contains("写入失败：Broken pipe"))
            assertTrue(message.contains("写入 0B / 收到 0B · 对端帧 0"))
            assertSame(brokenPipe, failure.cause?.cause)
        }
    }
}
