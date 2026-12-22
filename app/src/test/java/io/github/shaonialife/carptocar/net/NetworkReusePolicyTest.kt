package io.github.shaonialife.carptocar.net

import io.github.shaonialife.carptocar.carplay.net.CarNetworkReadiness
import io.github.shaonialife.carptocar.carplay.net.CarNetworkReadiness.State
import io.github.shaonialife.carptocar.carplay.net.CarNetworkSnapshot
import io.github.shaonialife.carptocar.carplay.net.NetworkReusePolicy
import io.github.shaonialife.carptocar.carplay.net.NetworkReusePolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 状态 → 动作的映射必须与「能不能复用」严格对应。
 *
 * 最容易做错的一条：把「网络在但没就绪」也当成「重新入网」。那会调用
 * `joinCarPlayNetwork`，让系统重新关联一遍——于是「再等两秒就好」变成「白等一轮
 * 15 秒超时」，期间车机的 ctrl 邀请全打空。
 * （1.2.51 起 `joinCarPlayNetwork` 不再无条件 `release()`，手上有可用网络时会留着，
 * 但它仍然会重新发一次 specifier，能省掉这一轮就该省掉。）
 */
class NetworkReusePolicyTest {
    private fun decide(
        expected: String? = "BUICK_3767",
        bound: String? = null,
        associated: String? = null,
        hasBound: Boolean = false,
        hasAddress: Boolean = false,
        associatedReady: Boolean = false,
        expectedGateway: String? = null,
        unnamedWifiIps: List<String> = emptyList(),
    ): Decision =
        NetworkReusePolicy.decide(
            CarNetworkReadiness.inspect(
                CarNetworkSnapshot(
                    expectedSsid = expected,
                    boundSsid = bound,
                    associatedSsid = associated,
                    hasBoundNetwork = hasBound,
                    hasAddress = hasAddress,
                    associatedReady = associatedReady,
                    expectedGateway = expectedGateway,
                    unnamedWifiIps = unnamedWifiIps,
                ),
            ),
        )

    @Test
    fun readyReuses() {
        val subject = decide(bound = "BUICK_3767", hasBound = true, hasAddress = true)
        assertTrue(subject is Decision.Reuse)
        assertFalse(NetworkReusePolicy.shouldLog(subject))
    }

    @Test
    fun associatedOnlyAdoptsWithoutRejoining() {
        val subject = decide(associated = "BUICK_3767", associatedReady = true)
        assertTrue(subject is Decision.AdoptNow)
        assertTrue(NetworkReusePolicy.shouldLog(subject))
    }

    @Test
    fun subnetAdoptNeverRejoins() {
        // 读不到 SSID 但同 /24：必须只补一次绑定，绝不能走重新入网（release 会拆掉已连热点）
        val subject =
            decide(
                expectedGateway = "192.168.137.1",
                unnamedWifiIps = listOf("192.168.137.210"),
            )
        assertTrue(subject is Decision.AdoptNow)
        assertTrue(NetworkReusePolicy.describe(subject).contains("不重新入网"))
    }

    @Test
    fun notReadyWaitsInsteadOfRejoining() {
        val subject = decide(associated = "BUICK_3767", associatedReady = false)
        assertTrue(subject is Decision.WaitForAddress)
        assertEquals(
            NetworkReusePolicy.WAIT_FOR_ADDRESS_MILLIS,
            (subject as Decision.WaitForAddress).waitMillis,
        )
        assertTrue(NetworkReusePolicy.describe(subject).contains("不重新入网"))
    }

    @Test
    fun boundWithoutAddressWaitsToo() {
        assertTrue(decide(bound = "BUICK_3767", hasBound = true) is Decision.WaitForAddress)
    }

    @Test
    fun wrongNetworkRejoins() {
        val subject = decide(bound = "HomeWiFi", hasBound = true, hasAddress = true)
        assertTrue(subject is Decision.Rejoin)
        assertTrue(NetworkReusePolicy.describe(subject).endsWith("重新入网"))
    }

    @Test
    fun absentRejoins() {
        assertTrue(decide() is Decision.Rejoin)
    }

    @Test
    fun describeAlwaysCarriesStateAndAction() {
        val subject = decide(associated = "BUICK_3767", associatedReady = true)
        val line = NetworkReusePolicy.describe(subject)
        assertTrue(line.startsWith("WIFI 复用判定："))
        assertTrue(line.contains("绑定即可用"))
    }

    @Test
    fun everyStateHasADecision() {
        // 枚举扩了而 decide 忘了补分支时，when 是穷尽的 → 编译期就会失败；这里再钉住数量
        assertEquals(6, State.values().size)
    }
}
