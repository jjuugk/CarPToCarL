package io.github.shaonialife.carptocar.carplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IapTunnelCompatTest {
    @Test
    fun channelIdIsStableAndRcsShaped() {
        val first = IapTunnelCompat.channelId("02:11:22:33:44:55")
        val second = IapTunnelCompat.channelId("02:11:22:33:44:55")
        assertEquals(first, second)
        assertTrue(first.startsWith("02:"))
        assertTrue(first.endsWith("-RCS-1"))
        assertEquals(6, first.substring(0, first.length - 6).split(":").size)
        assertNotEquals(first, IapTunnelCompat.channelId("02:AA:BB:CC:DD:EE"))
    }

    @Test
    fun blankIdentifierUsesLocalAdminPlaceholder() {
        val value = IapTunnelCompat.channelId("")
        assertTrue(value.startsWith("02:"))
        assertTrue(value.endsWith("-RCS-1"))
    }

    @Test
    fun iapChannelOnlyRejectsExplicitNegative() {
        assertTrue(IapTunnelCompat.iapChannelAllowed(null, null))
        assertTrue(IapTunnelCompat.iapChannelAllowed(emptyList(), null))
        assertTrue(IapTunnelCompat.iapChannelAllowed(listOf("iAPChannel", "viewAreas"), null))
        assertFalse(IapTunnelCompat.iapChannelAllowed(listOf("viewAreas"), null))
        assertFalse(IapTunnelCompat.iapChannelAllowed(null, listOf("viewAreas")))
    }

    @Test
    fun tunnelKeysAreIndependentByDirection() {
        val sessionKey = ByteArray(32) { (it * 7).toByte() }
        val (readKey, writeKey) = IapTunnelCompat.tunnelKeys(sessionKey, 12345L)
        assertEquals(32, readKey.size)
        assertEquals(32, writeKey.size)
        assertNotEquals(readKey.toList(), writeKey.toList())
        val expectedWrite =
            AirPlayCrypto.hkdfSha512(
                sessionKey,
                "DataStream-Salt12345".toByteArray(Charsets.US_ASCII),
                "DataStream-Output-Encryption-Key".toByteArray(Charsets.US_ASCII),
            )
        assertEquals(expectedWrite.toList(), writeKey.toList())
    }
}
