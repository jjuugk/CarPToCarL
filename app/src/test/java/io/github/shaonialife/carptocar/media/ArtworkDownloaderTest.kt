package io.github.shaonialife.carptocar.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class ArtworkDownloaderTest {
    @Test
    fun readsBytesAndClosesStream() {
        val source = byteArrayOf(1, 2, 3, 4, 5)
        var closed = false
        val result =
            ArtworkDownloader.read("content://art") { _ ->
                object : ByteArrayInputStream(source) {
                    override fun close() {
                        closed = true
                        super.close()
                    }
                }
            }
        assertEquals(source.toList(), result?.toList())
        assertEquals(true, closed)
    }

    @Test
    fun oversizedArtworkIsRejected() {
        val bytes = ByteArray(ArtworkDownloader.MAX_BYTES + 1)
        assertNull(
            ArtworkDownloader.read("https://example.invalid/art") {
                ByteArrayInputStream(bytes)
            },
        )
    }

    @Test
    fun exactLimitIsAccepted() {
        val bytes = ByteArray(ArtworkDownloader.MAX_BYTES) { (it % 7).toByte() }
        assertEquals(
            bytes.toList(),
            ArtworkDownloader.read("https://example.invalid/art") { ByteArrayInputStream(bytes) }?.toList(),
        )
    }

    @Test
    fun ioFailureReturnsNull() {
        assertNull(
            ArtworkDownloader.read("https://example.invalid/art") {
                throw IOException("no validated network")
            },
        )
    }

    @Test
    fun missingStreamReturnsNull() {
        assertNull(ArtworkDownloader.read("content://missing") { null })
    }
}
