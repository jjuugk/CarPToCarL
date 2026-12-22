package io.github.shaonialife.carptocar.net

import io.github.shaonialife.carptocar.carplay.net.CarNetworkSubnet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 网关 /24 认领的纯逻辑回归：读不到 SSID 时靠它区分车机热点和家里 WiFi。 */
class CarNetworkSubnetTest {
    @Test
    fun prefixTakesFirstThreeOctets() {
        assertEquals("192.168.137", CarNetworkSubnet.prefix("192.168.137.1"))
        assertEquals("10.128.57", CarNetworkSubnet.prefix("10.128.57.42"))
    }

    @Test
    fun prefixStripsMaskAndScope() {
        assertEquals("192.168.137", CarNetworkSubnet.prefix("192.168.137.210/24"))
        assertEquals("192.168.137", CarNetworkSubnet.prefix("192.168.137.210%wlan0"))
    }

    @Test
    fun placeholderAndMalformedAreRejected() {
        assertNull(CarNetworkSubnet.prefix(null))
        assertNull(CarNetworkSubnet.prefix(""))
        assertNull(CarNetworkSubnet.prefix("<unknown ssid>"))
        assertNull(CarNetworkSubnet.prefix("0.0.0.0"))
        assertNull(CarNetworkSubnet.prefix("127.0.0.1"))
        assertNull(CarNetworkSubnet.prefix("fe80::1"))
        assertNull(CarNetworkSubnet.prefix("192.168.999.1"))
        assertNull(CarNetworkSubnet.prefix("192.168.1"))
    }

    @Test
    fun sameSubnetMatchesCarHotspot() {
        // 0x4301 网关就是车机，手机侧地址与它同段
        assertTrue(CarNetworkSubnet.sameSubnet("192.168.137.210", "192.168.137.1"))
        assertTrue(CarNetworkSubnet.sameSubnet("10.128.57.42", "10.128.57.1"))
    }

    @Test
    fun sameSubnetRejectsHomeWifi() {
        assertFalse(CarNetworkSubnet.sameSubnet("192.168.1.185", "192.168.137.1"))
        assertFalse(CarNetworkSubnet.sameSubnet(null, "192.168.137.1"))
        assertFalse(CarNetworkSubnet.sameSubnet("192.168.137.210", null))
        assertFalse(CarNetworkSubnet.sameSubnet("0.0.0.0", "192.168.137.1"))
    }
}
