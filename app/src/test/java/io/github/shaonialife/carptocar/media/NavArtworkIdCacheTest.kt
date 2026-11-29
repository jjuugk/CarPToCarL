package io.github.shaonialife.carptocar.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavArtworkIdCacheTest {
    private val left = byteArrayOf(1, 2, 3)
    private val right = byteArrayOf(3, 2, 1)

    @Test
    fun `同一张图复用编号，车机 CANCEL 后必须换编号`() {
        val cache = NavArtworkIdCache()
        cache.put("left", 77, left)
        cache.put("right", 78, right)

        assertEquals(77, cache.get("left")?.first)
        assertArrayEquals(left, cache.get("left")?.second)

        // 车机拒收 77：别让「相同箭头图不重复发送」把已作废编号复活。
        cache.removeId(77)
        assertNull(cache.get("left"))
        assertEquals(78, cache.get("right")?.first)

        cache.put("left", 79, left)
        assertEquals(79, cache.get("left")?.first)
    }

    @Test
    fun `removeId 不影响其它图，容量满时整表清空`() {
        val cache = NavArtworkIdCache(maxSize = 2)
        cache.put("a", 1, left)
        cache.put("b", 2, right)
        cache.removeId(1)
        assertNull(cache.get("a"))
        assertEquals(2, cache.get("b")?.first)

        cache.put("a", 3, left)
        cache.put("c", 4, right)
        assertEquals(1, cache.size)
        assertEquals(4, cache.get("c")?.first)
        assertNull(cache.get("b"))
    }
}
