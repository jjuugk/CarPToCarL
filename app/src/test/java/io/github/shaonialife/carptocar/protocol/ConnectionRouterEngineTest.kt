package io.github.shaonialife.carptocar.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionRouterEngineTest {
    @Test
    fun unregisteredProtocolDoesNotStartAnotherProtocol() {
        val router = ConnectionRouterEngine<String> { LinkProtocol.AA }
        var started = false
        router.register(
            LinkProtocol.CARPLAY,
            ProtocolConnection({ _, _ ->
                started = true
                true
            }, {}),
        )
        assertFalse(router.start("activity", true))
        assertFalse(started)
        router.cancel("activity")
        router.stop("activity")
    }

    @Test
    fun startForwardsContextPermissionAndResultOnlyToCurrentProtocol() {
        var selected = LinkProtocol.CARPLAY
        val calls = mutableListOf<String>()
        val router = ConnectionRouterEngine<String> { selected }
        router.register(
            LinkProtocol.CARPLAY,
            ProtocolConnection({ context, permission ->
                calls += "cp:$context:$permission"
                true
            }, {}),
        )
        router.register(
            LinkProtocol.AA,
            ProtocolConnection({ context, permission ->
                calls += "aa:$context:$permission"
                false
            }, {}),
        )
        assertTrue(calls.isEmpty())
        assertTrue(router.start("foreground"))
        selected = LinkProtocol.AA
        assertFalse(router.start("usb", true))
        assertEquals(listOf("cp:foreground:false", "aa:usb:true"), calls)
    }

    @Test
    fun switchCleanupCanStopPreviousProtocolAfterSelectionChanged() {
        val calls = mutableListOf<String>()
        val router = ConnectionRouterEngine<String> { LinkProtocol.AA }
        router.register(LinkProtocol.CARPLAY, ProtocolConnection({ _, _ -> true }, { calls += "cp:$it" }))
        router.register(LinkProtocol.AA, ProtocolConnection({ _, _ -> true }, { calls += "aa:$it" }))
        router.stop("switch", LinkProtocol.CARPLAY)
        assertEquals(listOf("cp:switch"), calls)
        router.stop("disconnect")
        assertEquals(listOf("cp:switch", "aa:disconnect"), calls)
    }

    @Test
    fun cancelUsesProtocolSpecificCancellationAndDefaultsToStop() {
        var selected = LinkProtocol.CARPLAY
        val calls = mutableListOf<String>()
        val router = ConnectionRouterEngine<String> { selected }
        router.register(LinkProtocol.CARPLAY, ProtocolConnection({ _, _ -> true }, { calls += "stop-cp" }, { calls += "cancel-cp" }))
        router.register(LinkProtocol.AA, ProtocolConnection({ _, _ -> true }, { calls += "stop-aa" }))
        router.cancel("activity")
        selected = LinkProtocol.AA
        router.cancel("activity")
        assertEquals(listOf("cancel-cp", "stop-aa"), calls)
    }

    @Test(expected = IllegalStateException::class)
    fun connectionFailureReachesOriginalCaller() {
        val router = ConnectionRouterEngine<String> { LinkProtocol.AA }
        router.register(LinkProtocol.AA, ProtocolConnection({ _, _ -> error("USB permission failure") }, {}))
        router.start("activity", true)
    }
}
