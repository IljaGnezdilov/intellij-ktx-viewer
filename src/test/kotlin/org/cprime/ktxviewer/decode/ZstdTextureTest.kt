package org.cprime.ktxviewer.decode

import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.parse.KtxReader
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression test for Zstandard supercompression.
 *
 * `ZstdDecompressor` keeps a single stateful frame decoder, so sharing one instance between
 * threads corrupts the bit stream; the IDE hit that in the diff view, where the two sides of a
 * comparison are decoded in parallel ("Invalid ZSTD payload: Bit stream is not fully consumed").
 */
class ZstdTextureTest {

    @Test
    fun `zstd level decodes to the source pixels`() {
        val pixels = gradient(64, 64)
        val texture = KtxReader.parse(TestTextures.zstdKtx2(64, 64, pixels))

        assertEquals("ZSTD", texture.info.supercompression)
        val image = TextureDecoder.decode(texture, 0)
        assertEquals(64, image.width)
        assertEquals(64, image.height)
        assertTrue(image.pixels.contentEquals(pixels), "decoded pixels differ from the source")
    }

    @Test
    fun `independent textures decode concurrently`() {
        val pixels = gradient(512, 512)
        val bytes = TestTextures.zstdKtx2(512, 512, pixels)

        val threads = 8
        val tasks = 32
        val pool = Executors.newFixedThreadPool(threads)
        val failures = ConcurrentLinkedQueue<Throwable>()
        try {
            val jobs = (0 until tasks).map { task ->
                Callable {
                    try {
                        // A fresh texture per task: each one has to inflate level 0 itself.
                        val image = TextureDecoder.decode(KtxReader.parse(bytes), 0)
                        if (!image.pixels.contentEquals(pixels)) {
                            failures += AssertionError("task $task decoded different pixels")
                        }
                    } catch (t: Throwable) {
                        failures += t
                    }
                }
            }
            pool.invokeAll(jobs).forEach { it.get() }
        } finally {
            pool.shutdown()
        }

        val first = failures.peek()
        assertTrue(
            failures.isEmpty(),
            "concurrent ZSTD decoding failed ${failures.size} time(s), first: ${first?.message}",
        )
    }

    private fun gradient(width: Int, height: Int): IntArray = IntArray(width * height) { i ->
        val x = i % width
        val y = i / width
        DecodedImage.argb(0xFF, x * 255 / (width - 1), y * 255 / (height - 1), (x + y) and 0xFF)
    }
}
