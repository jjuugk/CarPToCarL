package net.prototux.aare.aap.host

import org.junit.Assert.assertEquals
import org.junit.Test

/** TouchMapper 单测：action→边沿翻译、多指槽位稳定、补 UP、幽灵防护。 */
class TouchMapperTest {
    private fun p(id: Int, x: Int, y: Int) = TouchMapper.Point(id, x, y)
    private fun TouchMapper.Edge.key() = "$slot:$x:$y:${if (down) "down" else "up"}"

    @Test
    fun `single tap down then up`() {
        val m = TouchMapper()
        assertEquals(listOf("0:10:20:down"), m.onEvent(TouchMapper.ACTION_DOWN, listOf(p(1, 10, 20))).map { it.key() })
        assertEquals(listOf("0:10:20:up"), m.onEvent(TouchMapper.ACTION_UP, emptyList()).map { it.key() })
        assertEquals(0, m.activeCount)
    }

    @Test
    fun `two fingers use distinct stable slots`() {
        val m = TouchMapper()
        m.onEvent(TouchMapper.ACTION_DOWN, listOf(p(7, 1, 1)))
        m.onEvent(TouchMapper.ACTION_POINTER_DOWN, listOf(p(9, 50, 50)))
        // MOVE 携带两点：各自保持自己的槽位。
        val moved = m.onEvent(TouchMapper.ACTION_MOVED, listOf(p(7, 2, 2), p(9, 51, 51)))
        assertEquals(listOf("0:2:2:down", "1:51:51:down"), moved.map { it.key() })
        // 抬起第二指，只发第二槽 up。
        assertEquals(listOf("1:51:51:up"), m.onEvent(TouchMapper.ACTION_POINTER_UP, listOf(p(9, 51, 51))).map { it.key() })
        assertEquals(1, m.activeCount)
        assertEquals(listOf("0:2:2:up"), m.onEvent(TouchMapper.ACTION_UP, emptyList()).map { it.key() })
    }

    @Test
    fun `third finger is ignored when two slots busy`() {
        val m = TouchMapper()
        m.onEvent(TouchMapper.ACTION_DOWN, listOf(p(1, 0, 0)))
        m.onEvent(TouchMapper.ACTION_POINTER_DOWN, listOf(p(2, 1, 1)))
        val third = m.onEvent(TouchMapper.ACTION_POINTER_DOWN, listOf(p(3, 2, 2)))
        assertEquals(0, third.size)
        assertEquals(2, m.activeCount)
    }

    @Test
    fun `trailing pointer up after final up does not resurrect ghost`() {
        val m = TouchMapper()
        m.onEvent(TouchMapper.ACTION_DOWN, listOf(p(1, 0, 0)))
        m.onEvent(TouchMapper.ACTION_UP, emptyList())
        // DHU 在最后 UP 之后还会补一个 POINTER_UP：此时已无活动槽，不应产生任何边沿。
        val ghost = m.onEvent(TouchMapper.ACTION_POINTER_UP, emptyList())
        assertEquals(0, ghost.size)
        assertEquals(0, m.activeCount)
    }

    @Test
    fun `reset clears slots`() {
        val m = TouchMapper()
        m.onEvent(TouchMapper.ACTION_DOWN, listOf(p(1, 0, 0)))
        m.reset()
        assertEquals(0, m.activeCount)
    }
}
