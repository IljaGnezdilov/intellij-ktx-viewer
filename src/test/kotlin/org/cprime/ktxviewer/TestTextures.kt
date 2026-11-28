package org.cprime.ktxviewer

import io.airlift.compress.zstd.ZstdCompressor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Builds tiny KTX1 files for tests, so no game assets are needed in the repository. */
object TestTextures {

    private val KTX1_ID = byteArrayOf(
        0xAB.toByte(), 0x4B, 0x54, 0x58, 0x20, 0x31, 0x31,
        0xBB.toByte(), 0x0D, 0x0A, 0x1A, 0x0A,
    )

    /** A KTX1 file with 8-bit RGBA texels in the given internal format (UNORM, not sRGB). */
    fun rgba8(width: Int, height: Int, pixels: IntArray, glInternalFormat: Int = 0x8058): ByteArray {
        require(pixels.size == width * height)
        val data = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (argb in pixels) {
            data.put(((argb ushr 16) and 0xFF).toByte())
            data.put(((argb ushr 8) and 0xFF).toByte())
            data.put((argb and 0xFF).toByte())
            data.put(((argb ushr 24) and 0xFF).toByte())
        }
        return ktx1(
            glType = 0x1401,
            glTypeSize = 1,
            glFormat = 0x1908,
            glInternalFormat = glInternalFormat,
            width = width,
            height = height,
            image = data.array(),
        )
    }

    /** A KTX1 ASTC 4x4 texture made of the given 16-byte blocks. */
    fun astc4x4(widthBlocks: Int, heightBlocks: Int, blocks: List<ByteArray>): ByteArray {
        require(blocks.size == widthBlocks * heightBlocks)
        val out = ByteArrayOutputStream()
        for (block in blocks) {
            require(block.size == 16)
            out.write(block)
        }
        return ktx1(
            glType = 0,
            glTypeSize = 1,
            glFormat = 0,
            glInternalFormat = 0x93B0,
            width = widthBlocks * 4,
            height = heightBlocks * 4,
            image = out.toByteArray(),
        )
    }

    /**
     * An ASTC void-extent block filled with one 16-bit LDR colour. Void-extent blocks are the only
     * ones that can be written by hand without an encoder, which makes them a good decoder fixture.
     */
    fun voidExtentBlock(r: Int, g: Int, b: Int, a: Int): ByteArray {
        var low = 0L
        var high = 0L
        low = low or 0x1FCL                    // bits 0..8: void-extent marker
        low = low or (3L shl 10)               // bits 10..11: extents are all ones
        val allOnes = 0x1FFFL
        low = low or (allOnes shl 12)
        low = low or (allOnes shl 25)
        low = low or (allOnes shl 38)
        low = low or (allOnes shl 51)
        high = high or (r.toLong() shl 0)
        high = high or (g.toLong() shl 16)
        high = high or (b.toLong() shl 32)
        high = high or (a.toLong() shl 48)
        val buffer = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putLong(low)
        buffer.putLong(high)
        return buffer.array()
    }

    /**
     * A minimal KTX2 file with 8-bit RGBA texels and Zstandard supercompression. The data format
     * descriptor is omitted (`dfdByteOffset = 0`): the viewer takes the format from `vkFormat`.
     */
    fun zstdKtx2(width: Int, height: Int, pixels: IntArray, vkFormat: Int = 37): ByteArray {
        require(pixels.size == width * height)
        val raw = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (argb in pixels) {
            raw.put(((argb ushr 16) and 0xFF).toByte())
            raw.put(((argb ushr 8) and 0xFF).toByte())
            raw.put((argb and 0xFF).toByte())
            raw.put(((argb ushr 24) and 0xFF).toByte())
        }
        val source = raw.array()
        val compressor = ZstdCompressor()
        val compressed = ByteArray(compressor.maxCompressedLength(source.size))
        val compressedSize = compressor.compress(source, 0, source.size, compressed, 0, compressed.size)

        val payloadOffset = KTX2_HEADER_BYTES + KTX2_LEVEL_ENTRY_BYTES
        val file = ByteBuffer.allocate(payloadOffset + compressedSize).order(ByteOrder.LITTLE_ENDIAN)
        file.put(KTX2_ID)
        file.putInt(vkFormat)          // VK_FORMAT_R8G8B8A8_UNORM
        file.putInt(1)                 // typeSize
        file.putInt(width)
        file.putInt(height)
        file.putInt(0)                 // pixelDepth
        file.putInt(0)                 // layerCount
        file.putInt(1)                 // faceCount
        file.putInt(1)                 // levelCount
        file.putInt(2)                 // supercompressionScheme: Zstandard
        file.putInt(0)                 // dfdByteOffset
        file.putInt(0)                 // dfdByteLength
        file.putInt(0)                 // kvdByteOffset
        file.putInt(0)                 // kvdByteLength
        file.putLong(0)                // sgdByteOffset
        file.putLong(0)                // sgdByteLength
        file.putLong(payloadOffset.toLong())
        file.putLong(compressedSize.toLong())
        file.putLong(source.size.toLong())
        file.put(compressed, 0, compressedSize)
        return file.array()
    }

    private const val KTX2_HEADER_BYTES = 80
    private const val KTX2_LEVEL_ENTRY_BYTES = 24

    private val KTX2_ID = byteArrayOf(
        0xAB.toByte(), 0x4B, 0x54, 0x58, 0x20, 0x32, 0x30,
        0xBB.toByte(), 0x0D, 0x0A, 0x1A, 0x0A,
    )

    private fun ktx1(
        glType: Int,
        glTypeSize: Int,
        glFormat: Int,
        glInternalFormat: Int,
        width: Int,
        height: Int,
        image: ByteArray,
    ): ByteArray {
        val header = ByteBuffer.allocate(64 + 4 + image.size).order(ByteOrder.LITTLE_ENDIAN)
        header.put(KTX1_ID)
        header.putInt(0x04030201)          // little endian marker
        header.putInt(glType)
        header.putInt(glTypeSize)
        header.putInt(glFormat)
        header.putInt(glInternalFormat)
        header.putInt(glFormat)            // glBaseInternalFormat
        header.putInt(width)
        header.putInt(height)
        header.putInt(0)                   // pixelDepth
        header.putInt(0)                   // array elements
        header.putInt(1)                   // faces
        header.putInt(0)                   // mip levels: 0 means 1
        header.putInt(0)                   // key/value bytes
        header.putInt(image.size)
        header.put(image)
        return header.array()
    }
}
