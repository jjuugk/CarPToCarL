package io.github.shaonialife.carptocar.carplay.media.audio

import io.github.shaonialife.carptocar.carplay.airplay.AirPlayCrypto
import io.github.shaonialife.carptocar.carplay.media.audio.AudioSender
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 音频 RTP 封包回环测试：加密后的线格式必须能被「接收端解密路径」逐字节还原
 * （对照 DiPlay `AudioStream.kt`：AAD=头 4..12、密文=12..n-8、nonce=尾 8B 小端）。
 */
class AudioSenderTest {
    private val key = ByteArray(32) { (it * 7 + 1).toByte() }

    private fun sender() =
        AudioSender(
            host = "127.0.0.1",
            dataPort = 5000,
            streamKey = key,
            log = {},
        )

    @Test
    fun headerFieldsMatchCarPlayRtpConvention() {
        val pcm = ByteArray(AudioSender.PACKET_BYTES) { it.toByte() }
        val wire = sender().sealPacket(pcm, sequence = 0x1234, timestamp = 512, nonceCounter = 0)

        // version=2；PT=100（catplay 直接以 stream type 作 PT）
        assertEquals(0x80, wire[0].toInt() and 0xFF)
        assertEquals(100, wire[1].toInt() and 0x7F)
        // sequence BE
        assertEquals(0x12, wire[2].toInt() and 0xFF)
        assertEquals(0x34, wire[3].toInt() and 0xFF)
        // timestamp BE = 512
        assertEquals(0, wire[4].toInt() and 0xFF)
        assertEquals(0, wire[5].toInt() and 0xFF)
        assertEquals(2, wire[6].toInt() and 0xFF)
        assertEquals(0, wire[7].toInt() and 0xFF)
        // 总长 = 12 头 + 明文 + 16 tag + 8 nonce
        assertEquals(12 + pcm.size + 16 + 8, wire.size)
    }

    @Test
    fun receiverDecryptPathRestoresPcm() {
        val pcm = ByteArray(AudioSender.PACKET_BYTES) { ((it * 13) and 0xFF).toByte() }
        val wire = sender().sealPacket(pcm, sequence = 7, timestamp = 1024, nonceCounter = 42)

        // —— 复刻接收端解密（DiPlay AudioStream.runData + AndroidMediaSink LPCM 路径）——
        val aad = wire.copyOfRange(4, 12)
        val sealedEnd = wire.size - 8
        val sealed = wire.copyOfRange(12, sealedEnd)
        val shortNonce = wire.copyOfRange(sealedEnd, wire.size)
        val nonce = ByteArray(12).also { shortNonce.copyInto(it, 4) }

        val decrypted = AirPlayCrypto.chachaOpen(key, nonce, sealed, aad)
        // 线格式为**大端 s16**（接收端会 byteSwapS16 转回小端喂 AudioTrack）：
        // 解密结果应等于原 PCM 换序，换回后与原 PCM 一致。
        val receiverPcm = AudioSender.bigEndianS16(decrypted) // 接收端 byteSwapS16（换序是对合运算）
        assertArrayEquals(pcm, receiverPcm)
    }

    @Test
    fun wirePayloadIsByteSwappedRelativeToCapture() {
        val pcm = byteArrayOf(0x34, 0x12, 0x78, 0x56) // 小端样本 0x1234, 0x5678
        val wire = sender().sealPacket(pcm, sequence = 0, timestamp = 0, nonceCounter = 0)
        val decrypted =
            AirPlayCrypto.chachaOpen(
                key,
                ByteArray(12).also { wire.copyOfRange(wire.size - 8, wire.size).copyInto(it, 4) },
                wire.copyOfRange(12, wire.size - 8),
                wire.copyOfRange(4, 12),
            )
        // 线上应为大端：0x12 0x34 0x56 0x78
        assertArrayEquals(byteArrayOf(0x12, 0x34, 0x56, 0x78), decrypted)
    }

    @Test
    fun distinctNoncesProduceDistinctCiphertext() {
        val pcm = ByteArray(AudioSender.PACKET_BYTES)
        val first = sender().sealPacket(pcm, 0, 0, nonceCounter = 0)
        val second = sender().sealPacket(pcm, 0, 0, nonceCounter = 1)
        val cipherA = first.copyOfRange(12, first.size - 8)
        val cipherB = second.copyOfRange(12, second.size - 8)
        // 明文相同但 nonce 递增：密文必须不同（防 nonce 复用）
        org.junit.Assert.assertFalse(cipherA.contentEquals(cipherB))
    }

    @Test
    fun nonBlockingDataChannelWriteContract() {
        // 修复①（2026-11-17）依赖的机制：非阻塞 DatagramChannel 连到对端后，
        // write() 立即返回写入字节数，绝不像阻塞式 DatagramSocket.send() 那样
        // 在缓冲满时卡住整个泵线程。这里验证「连接 → 非阻塞 → write 成功 → close」的契约。
        val receiver = java.net.DatagramSocket(0)
        val channel =
            java.nio.channels.DatagramChannel.open().apply {
                configureBlocking(false)
                connect(java.net.InetSocketAddress("127.0.0.1", receiver.localPort))
            }
        try {
            org.junit.Assert.assertFalse(channel.isBlocking)
            val payload = ByteArray(64) { it.toByte() }
            val written = channel.write(java.nio.ByteBuffer.wrap(payload))
            assertEquals(payload.size, written)

            val got = java.net.DatagramPacket(ByteArray(128), 128)
            receiver.receive(got)
            assertArrayEquals(payload, got.data.copyOfRange(got.offset, got.offset + got.length))
        } finally {
            channel.close()
            receiver.close()
        }
    }

    @Test
    fun restartPipelineReportsFalseWhenSenderIsNotRunning() {
        // 2026-11-21 现场：发包失败 stop() 之后用户按「重启一次」，旧实现只打一行
        // 「重启音频被忽略」就返回，上层以为已经处理过——按钮点了等于没点。
        // 现在必须**明确报 false**，让调用方（SessionController）升级成整条流重建。
        org.junit.Assert.assertFalse(sender().restartPipeline("单测：发送端没在运行"))
    }
}
