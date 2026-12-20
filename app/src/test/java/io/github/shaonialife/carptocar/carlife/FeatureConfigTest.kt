package io.github.shaonialife.carptocar.carlife

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 98386 特征配置的开关清单。
 *
 * 这几项是「引擎读不改、但会改变编码行为」的声明：漏一项不等于报错，只是行为悄悄
 * 回落到引擎默认（例如漏 `DISABLE_RESOLUTION_OPTION` 就把 1412×654 压成 1280×720）。
 * 所以清单本身要钉死，靠单测而不是靠日志里数逗号。
 */
class FeatureConfigTest {
    private fun asText(payload: ByteArray) = String(payload, Charsets.ISO_8859_1)

    @Test
    fun featureConfigCarriesContentEncryption() {
        // 参考 OcarPlay 的同一份清单：CONTENT_ENCRYPTION 与 DISABLE_RESOLUTION_OPTION 必须同批下发。
        val payload = CarLifeProtocol.featureConfig(connectType = CarLifeProtocol.CONNECT_TYPE_WIFI)
        val text = asText(payload)
        assertTrue("必须带 CONTENT_ENCRYPTION：$text", text.contains("CONTENT_ENCRYPTION"))
        assertTrue("必须带 DISABLE_RESOLUTION_OPTION：$text", text.contains("DISABLE_RESOLUTION_OPTION"))
        assertTrue("必须带 MEDIA_LYRIC_SUPPORT：$text", text.contains("MEDIA_LYRIC_SUPPORT"))
    }

    @Test
    fun itemCountMatchesPayload() {
        // 首字段是条数（field1 varint）。加了一项却忘了条数，引擎会只读到前 N 项——
        // 表现是「日志说发了 5 项，实际只有前 4 项生效」，最难查。
        val payload = CarLifeProtocol.featureConfig()
        assertEquals("field1 tag", 0x08, payload[0].toInt())
        assertEquals("条数必须与清单长度一致", 5, payload[1].toInt())
    }

    @Test
    fun contentEncryptionCanBeSwitchedOff() {
        val payload = CarLifeProtocol.featureConfig(contentEncryption = false)
        val text = asText(payload)
        assertTrue("关掉时仍要有这一项（值为 0）而不是消失", text.contains("CONTENT_ENCRYPTION"))
    }

    @Test
    fun contentEncryptionIsOffByDefault() {
        // 2026-11-11 撤回：带上 1 之后引擎立刻发 65642 要 RSA/AES 密钥，我们不应答，
        // 约 20 秒后整条会话被拆（CarLife+ 重启）且媒体音频再也不推 PCM。
        // 默认必须是 0；要再打开只能显式传 true 并先实现密钥协商。
        val payload = CarLifeProtocol.featureConfig()
        val text = asText(payload)
        val at = text.indexOf("CONTENT_ENCRYPTION")
        assertTrue("清单里必须有这一项：$text", at >= 0)
        val valueIndex = at + "CONTENT_ENCRYPTION".length + 1 // +1 跳过 field2 的 tag(0x10)
        assertEquals("默认必须发 0（不加密）", 0, payload[valueIndex].toInt())
    }

    @Test
    fun mediaSampleRateAbsentByDefault() {
        // 自动档：不下发 MEDIA_SAMPLE_RATE（保持旧行为，条数仍 5）。
        val payload = CarLifeProtocol.featureConfig()
        assertEquals("默认条数 5", 5, payload[1].toInt())
        assertTrue("默认不能出现 MEDIA_SAMPLE_RATE", !asText(payload).contains("MEDIA_SAMPLE_RATE"))
    }

    @Test
    fun oppoModeKeepsOfficialPathUntouched() {
        // 非 OPPO 设备必须保持官方清单逐字节不变（5 项 + CarPToCarL 标识 + field3=0）
        val payload = CarLifeProtocol.featureConfig()
        val text = asText(payload)
        assertEquals(5, payload[1].toInt())
        assertTrue(text.contains("CarPToCarL"))
        assertTrue(!text.contains("USB_MTU"))
    }

    @Test
    fun oppoModeAddsUsbMtuAndUsesOfficialHuName() {
        // OPPO carlife.oppo 引擎：USB_MTU 必须在前、歌词显式 0、标识 CarLife_PC 且不发 field3
        val payload = CarLifeProtocol.featureConfig(oppoMode = true)
        val text = asText(payload)
        assertEquals("OPPO 模式 6 项", 6, payload[1].toInt())
        assertTrue("必须带 USB_MTU：$text", text.contains("USB_MTU"))
        assertTrue("OPPO 标识 CarLife_PC：$text", text.contains("CarLife_PC"))
        assertTrue("OPPO 不得再发 CarPToCarL：$text", !text.contains("CarPToCarL"))
        val lyricAt = text.indexOf("MEDIA_LYRIC_SUPPORT")
        assertTrue(lyricAt >= 0)
        val lyricValueIndex = lyricAt + "MEDIA_LYRIC_SUPPORT".length + 1
        assertEquals("OPPO 模式歌词固定 0", 0, payload[lyricValueIndex].toInt())
    }

    @Test
    fun protocolLadderStartsWith40OnlyForOppo() {
        assertEquals(3 to 2, CarLifeProtocol.protocolVersionLadder(oppoMode = false).first())
        assertEquals(4 to 0, CarLifeProtocol.protocolVersionLadder(oppoMode = true).first())
        // 阶梯后面的降级档保持一致
        assertEquals(
            CarLifeProtocol.PROTOCOL_VERSION_LADDER.toList(),
            CarLifeProtocol.protocolVersionLadder(oppoMode = true).drop(1),
        )
    }

    @Test
    fun mediaSampleRateCarriedWhenSet() {
        // 指定率：新增一项，条数变 6；值 1=48k、0=44.1k（引擎的判定是 ==1）。
        for ((value, label) in listOf(1 to "48k", 0 to "44.1k")) {
            val payload = CarLifeProtocol.featureConfig(mediaSampleRate = value)
            val text = asText(payload)
            assertEquals("带 MEDIA_SAMPLE_RATE 时条数 6（$label）", 6, payload[1].toInt())
            val at = text.indexOf("MEDIA_SAMPLE_RATE")
            assertTrue("必须带 MEDIA_SAMPLE_RATE（$label）：$text", at >= 0)
            val valueIndex = at + "MEDIA_SAMPLE_RATE".length + 1 // +1 跳过 field2 tag(0x10)
            assertEquals("$label 的值应写进 field2", value, payload[valueIndex].toInt())
        }
    }
}
