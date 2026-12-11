package io.github.shaonialife.carptocar.aap

import aap_protobuf.service.mediaplayback.message.MediaPlaybackMetadataOuterClass.MediaPlaybackMetadata
import com.google.protobuf.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AapArtworkCacheTest {
    @Test
    fun `完整元数据区分封面晚到更新替换与清除`() {
        val textOnly =
            MediaPlaybackMetadata
                .newBuilder()
                .setSong("同一首歌")
                .setArtist("歌手")
                .build()
        val withArt = textOnly.toBuilder().setAlbumArt(ByteString.copyFrom(byteArrayOf(1, 2))).build()
        val replacement = withArt.toBuilder().setAlbumArt(ByteString.copyFrom(byteArrayOf(3))).build()
        assertFalse(textOnly == withArt)
        assertFalse(withArt == replacement)
        assertEquals(withArt, withArt.toBuilder().setAlbumArt(ByteString.copyFrom(byteArrayOf(1, 2))).build())
        assertEquals(textOnly, withArt.toBuilder().clearAlbumArt().build())
    }

    @Test
    fun `CarLife 图片直接返回不经过编码`() {
        val cache = AapArtworkCache<Any> { error("已有图片字节不应重新编码") }
        val bytes = byteArrayOf(1, 2, 3)
        assertSame(bytes, cache.resolve(null, bytes))
        assertNull(cache.resolve(null, byteArrayOf()))
    }

    @Test
    fun `播放器图片优先且相同源图只编码一次`() {
        var encodes = 0
        val cache =
            AapArtworkCache<Any> {
                encodes++
                byteArrayOf(7, 8)
            }
        val bitmap = Any()
        val first = cache.resolve(bitmap, byteArrayOf(1))
        repeat(10) { assertSame(first, cache.resolve(bitmap, byteArrayOf(2))) }
        assertArrayEquals(byteArrayOf(7, 8), first)
        assertEquals(1, encodes)
    }

    @Test
    fun `封面晚到及替换时返回新图片`() {
        var encodes = 0
        val cache = AapArtworkCache<Any> { byteArrayOf((++encodes).toByte()) }
        assertNull(cache.resolve(null, null))
        assertArrayEquals(byteArrayOf(1), cache.resolve(Any(), null))
        assertArrayEquals(byteArrayOf(2), cache.resolve(Any(), null))
    }

    @Test
    fun `没有新封面时不沿用旧歌图片`() {
        val cache = AapArtworkCache<Any> { byteArrayOf(9) }
        cache.resolve(Any(), null)
        assertNull(cache.resolve(null, null))
        val fallback = byteArrayOf(3)
        assertSame(fallback, cache.resolve(null, fallback))
    }

    @Test
    fun `编码失败用CarLife兜底且下次允许重试`() {
        var encodes = 0
        val cache = AapArtworkCache<Any> { if (++encodes == 1) null else byteArrayOf(9) }
        val bitmap = Any()
        val fallback = byteArrayOf(2)
        assertSame(fallback, cache.resolve(bitmap, fallback))
        assertArrayEquals(byteArrayOf(9), cache.resolve(bitmap, fallback))
        assertEquals(2, encodes)
    }

    @Test
    fun `重连清理缓存后重新编码`() {
        var encodes = 0
        val cache =
            AapArtworkCache<Any> {
                encodes++
                byteArrayOf(9)
            }
        val bitmap = Any()
        cache.resolve(bitmap, null)
        cache.clear()
        cache.resolve(bitmap, null)
        assertEquals(2, encodes)
    }

    @Test
    fun `不同曲目或不同歌手不借用播放器封面`() {
        assertFalse(AapArtworkCache.sameTrack("新歌", "歌手", "旧歌", "歌手"))
        assertFalse(AapArtworkCache.sameTrack("同名歌", "甲", "同名歌", "乙"))
        assertFalse(AapArtworkCache.sameTrack(null, null, "歌名", "歌手"))
    }

    @Test
    fun `相同曲目忽略首尾空白和大小写并容忍缺少歌手`() {
        assertTrue(AapArtworkCache.sameTrack(" Song ", "Artist", "song", "artist "))
        assertTrue(AapArtworkCache.sameTrack("歌名", null, "歌名", "歌手"))
    }
}
