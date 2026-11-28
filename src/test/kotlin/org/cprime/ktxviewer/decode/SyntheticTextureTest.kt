package org.cprime.ktxviewer.decode

import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.parse.Codec
import org.cprime.ktxviewer.parse.KtxReader
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Decoder tests that need no game assets: hand written KTX1 files with uncompressed pixels and
 * ASTC void-extent blocks.
 */
class SyntheticTextureTest {

    @Test
    fun `uncompressed rgba8 round trips through the reader`() {
        val pixels = IntArray(8 * 4) { i ->
            val x = i % 8
            val y = i / 8
            DecodedImage.argb(0xFF, x * 32, y * 64, 128)
        }
        val texture = KtxReader.parse(TestTextures.rgba8(8, 4, pixels))
        assertEquals(8, texture.info.width)
        assertEquals(4, texture.info.height)
        assertEquals(Codec.UNCOMPRESSED, texture.info.format.codec)
        assertEquals(1, texture.info.levelCount)

        val image = TextureDecoder.decode(texture, 0)
        assertEquals(8, image.width)
        assertEquals(4, image.height)
        assertEquals(pixels.toList(), image.pixels.toList())
    }

    @Test
    fun `astc void extent blocks decode to their solid colour`() {
        val red = TestTextures.voidExtentBlock(0xFFFF, 0, 0, 0xFFFF)
        val blue = TestTextures.voidExtentBlock(0, 0, 0x8000, 0xFFFF)
        val texture = KtxReader.parse(TestTextures.astc4x4(2, 1, listOf(red, blue)))
        assertEquals(Codec.ASTC, texture.info.format.codec)
        assertEquals(4, texture.info.format.blockWidth)

        val image = TextureDecoder.decode(texture, 0)
        assertEquals(8, image.width)
        assertEquals(4, image.height)
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                assertEquals(0xFFFF0000.toInt(), image.pixels[y * 8 + x], "red block texel ($x,$y)")
                assertEquals(0xFF000080.toInt(), image.pixels[y * 8 + x + 4], "blue block texel ($x,$y)")
            }
        }
    }

    @Test
    fun `truncated payload reports a readable error`() {
        val bytes = TestTextures.rgba8(4, 4, IntArray(16) { 0xFF00FF00.toInt() })
        val truncated = bytes.copyOf(bytes.size - 10)
        val error = runCatching {
            TextureDecoder.decode(KtxReader.parse(truncated), 0)
        }.exceptionOrNull()
        assertTrue(error != null, "decoding a truncated image must fail")
    }
}
