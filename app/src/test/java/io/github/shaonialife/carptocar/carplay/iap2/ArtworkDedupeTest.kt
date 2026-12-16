package io.github.shaonialife.carptocar.carplay.iap2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 封面去重：**一张图一个编号**。
 *
 * 判据的实际来源是 2026-11-15 奥迪 MIB3 实车日志——2 分钟里同一张 25KB 的图被
 * 重新编码、重新声明了 19 次（每行歌词一次），车机 19 次一条 START 都没回。
 */
class ArtworkDedupeTest {
    /** 源图对象换了，但压出来一模一样：不能给重复的图分配编号。 */
    @Test
    fun identicalImageKeepsItsIdEvenWithNewBytesInstance() {
        var id = 0
        val artwork = ArtworkDedupe { ++id }
        val bytes = byteArrayOf(1, 2, 3)
        assertEquals(1, artwork.offer(bytes))
        assertEquals(1, artwork.offer(bytes.copyOf()))
        assertArrayEquals(bytes, artwork.bytesFor(1))
    }

    @Test
    fun aDifferentImageGetsANewIdAndOnlyItCanBeCancelled() {
        var id = 0
        val artwork = ArtworkDedupe { ++id }
        val bytes = byteArrayOf(1, 2, 3)
        assertEquals(1, artwork.offer(bytes))
        val next = byteArrayOf(1, 2, 4)
        assertEquals(2, artwork.offer(next))
        assertEquals(ArtworkDedupe.Cancellation.IGNORED, artwork.cancel(1))
        assertNull(artwork.bytesFor(1))
        assertArrayEquals(next, artwork.bytesFor(2))
    }

    @Test
    fun aNewSessionCanOfferTheSameImageAfterItsBudgetWasExhausted() {
        var id = 0
        val artwork = ArtworkDedupe { ++id }
        val bytes = byteArrayOf(1, 2, 3)
        for (attempt in 1..3) {
            assertEquals(attempt, artwork.offer(bytes))
            artwork.cancel(attempt)
        }
        assertNull(artwork.offer(bytes))
        artwork.reset()
        assertEquals(4, artwork.offer(bytes))
        assertEquals(ArtworkDedupe.Cancellation.RETRY, artwork.cancel(4))
        assertEquals(5, artwork.offer(bytes))
    }
}
