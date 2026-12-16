package io.github.shaonialife.carptocar.carplay.iap2

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 封面 transferId 大编号实验开关的纯逻辑部分：两种模式的循环区间与边界。
 *
 * 不构造 Context —— [ArtworkLargeIdOption.load] / `setEnabled` 才需要它。
 */
class ArtworkLargeIdOptionTest {
    @After
    fun tearDown() {
        ArtworkLargeIdOption.setEnabledForTest(false)
    }

    @Test
    fun `关闭时保持旧行为 1 到 254 循环`() {
        ArtworkLargeIdOption.setEnabledForTest(false)
        assertEquals(1, ArtworkLargeIdOption.nextId(0))
        assertEquals(2, ArtworkLargeIdOption.nextId(1))
        assertEquals(254, ArtworkLargeIdOption.nextId(253))
        assertEquals(1, ArtworkLargeIdOption.nextId(254))
    }

    @Test
    fun `打开时走规范区间 128 到 254 循环`() {
        ArtworkLargeIdOption.setEnabledForTest(true)
        assertEquals(128, ArtworkLargeIdOption.nextId(0)) // 首次分配
        assertEquals(128, ArtworkLargeIdOption.nextId(1)) // 从旧小编号切过来
        assertEquals(129, ArtworkLargeIdOption.nextId(128))
        assertEquals(254, ArtworkLargeIdOption.nextId(253))
        assertEquals(128, ArtworkLargeIdOption.nextId(254)) // 不碰 255 与 0..127
    }

    @Test
    fun `大编号模式完整循环覆盖 127 个 id 且都在规范区间`() {
        ArtworkLargeIdOption.setEnabledForTest(true)
        val seen = mutableSetOf<Int>()
        var id = 0
        repeat(127) {
            id = ArtworkLargeIdOption.nextId(id)
            seen += id
        }
        assertEquals(127, seen.size)
        assertTrue(seen.all { it in ArtworkLargeIdOption.MIN_ID..ArtworkLargeIdOption.MAX_ID })
        assertEquals(ArtworkLargeIdOption.MIN_ID, ArtworkLargeIdOption.nextId(id))
    }
}
