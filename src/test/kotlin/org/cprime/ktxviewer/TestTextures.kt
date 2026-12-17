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
     *
     * [levels] adds a mip chain downsampled from [pixels], [kvd] writes key/value metadata.
     */
    fun zstdKtx2(
        width: Int,
        height: Int,
        pixels: IntArray,
        vkFormat: Int = 37,
        levels: Int = 1,
        kvd: List<Pair<String, String>> = emptyList(),
    ): ByteArray {
        require(pixels.size == width * height)
        val compressor = ZstdCompressor()
        val levelCount = levels.coerceIn(1, 32)

        data class Level(val offset: Int, val width: Int, val height: Int, val data: ByteArray, val uncompressed: Int)

        val encoded = ArrayList<Level>(levelCount)
        for (level in 0 until levelCount) {
            val w = (width shr level).coerceAtLeast(1)
            val h = (height shr level).coerceAtLeast(1)
            val source = ByteBuffer.allocate(w * h * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val argb = pixels[(y shl level) * width + (x shl level)]
                    source.put(((argb ushr 16) and 0xFF).toByte())
                    source.put(((argb ushr 8) and 0xFF).toByte())
                    source.put((argb and 0xFF).toByte())
                    source.put(((argb ushr 24) and 0xFF).toByte())
                }
            }
            val raw = source.array()
            val compressed = ByteArray(compressor.maxCompressedLength(raw.size))
            val size = compressor.compress(raw, 0, raw.size, compressed, 0, compressed.size)
            encoded += Level(0, w, h, compressed.copyOf(size), raw.size)
        }

        val kvdBytes = encodeKvd(kvd)
        val indexEnd = KTX2_HEADER_BYTES + KTX2_LEVEL_ENTRY_BYTES * levelCount
        val kvdOffset = indexEnd
        var offset = indexEnd + align4(kvdBytes.size)
        val placed = ArrayList<Level>(levelCount)
        for (level in encoded) {
            placed += level.copy(offset = offset)
            offset += align4(level.data.size)
        }

        val file = ByteBuffer.allocate(offset).order(ByteOrder.LITTLE_ENDIAN)
        file.put(KTX2_ID)
        file.putInt(vkFormat)          // VK_FORMAT_R8G8B8A8_UNORM
        file.putInt(1)                 // typeSize
        file.putInt(width)
        file.putInt(height)
        file.putInt(0)                 // pixelDepth
        file.putInt(0)                 // layerCount
        file.putInt(1)                 // faceCount
        file.putInt(levelCount)
        file.putInt(2)                 // supercompressionScheme: Zstandard
        file.putInt(0)                 // dfdByteOffset
        file.putInt(0)                 // dfdByteLength
        file.putInt(if (kvdBytes.isEmpty()) 0 else kvdOffset)
        file.putInt(kvdBytes.size)
        file.putLong(0)                // sgdByteOffset
        file.putLong(0)                // sgdByteLength
        for (level in placed) {
            file.putLong(level.offset.toLong())
            file.putLong(level.data.size.toLong())
            file.putLong(level.uncompressed.toLong())
        }
        file.put(kvdBytes)
        while (file.position() < kvdOffset + align4(kvdBytes.size)) file.put(0)
        for (level in placed) {
            check(file.position() == level.offset) { "level offset mismatch" }
            file.put(level.data)
            while (file.position() % 4 != 0) file.put(0)
        }
        return file.array()
    }

    /**
     * A minimal KTX2 file for a multidimensional 8-bit RGBA texture: [layers]×[faces]×[slices]
     * images of [width]×[height] texels, each downsampled across [levels] mip levels.
     *
     * The level payloads hold the images layer-major, then face, then z slice — the order
     * [KtxTexture.readImage] addresses with `imageIndex = layer * faces + face` and
     * `offset = imageIndex * imageStride + slice * sliceBytes`. [images] must hold exactly
     * `layers * faces * slices` arrays of `width * height` texels, in that order.
     *
     * [levels] must stay 1 when [slices] is greater than 1: the reader derives the per-level z
     * extent as `pixelDepth shr level`, while each level generated here keeps all [slices] per
     * image, so the two would disagree from the second level on.
     */
    fun zstdKtx2Multi(
        width: Int,
        height: Int,
        images: List<IntArray>,
        layers: Int = 1,
        faces: Int = 1,
        slices: Int = 1,
        vkFormat: Int = 37,
        levels: Int = 1,
    ): ByteArray {
        require(layers >= 1 && faces in 1..6 && slices >= 1) { "need layers>=1, faces in 1..6, slices>=1" }
        require(width > 0 && height > 0)
        require(levels == 1 || slices == 1) { "levels>1 needs slices==1: see the KDoc of this factory" }
        require(images.size == layers * faces * slices) {
            "expected ${layers * faces * slices} images, got ${images.size}"
        }
        images.forEach {
            require(it.size == width * height) { "each image must hold ${width * height} texels" }
        }

        val compressor = ZstdCompressor()
        val levelCount = levels.coerceIn(1, 32)

        data class Level(val offset: Int, val data: ByteArray, val uncompressed: Int)

        val encoded = ArrayList<Level>(levelCount)
        for (level in 0 until levelCount) {
            val w = (width shr level).coerceAtLeast(1)
            val h = (height shr level).coerceAtLeast(1)
            val source = ByteBuffer.allocate(w * h * 4 * images.size)
            for (image in images) {
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val argb = image[(y shl level) * width + (x shl level)]
                        source.put(((argb ushr 16) and 0xFF).toByte())
                        source.put(((argb ushr 8) and 0xFF).toByte())
                        source.put((argb and 0xFF).toByte())
                        source.put(((argb ushr 24) and 0xFF).toByte())
                    }
                }
            }
            val raw = source.array()
            val compressed = ByteArray(compressor.maxCompressedLength(raw.size))
            val size = compressor.compress(raw, 0, raw.size, compressed, 0, compressed.size)
            encoded += Level(0, compressed.copyOf(size), raw.size)
        }

        val indexEnd = KTX2_HEADER_BYTES + KTX2_LEVEL_ENTRY_BYTES * levelCount
        var offset = indexEnd
        val placed = ArrayList<Level>(levelCount)
        for (level in encoded) {
            placed += level.copy(offset = offset)
            offset += align4(level.data.size)
        }

        val file = ByteBuffer.allocate(offset).order(ByteOrder.LITTLE_ENDIAN)
        file.put(KTX2_ID)
        file.putInt(vkFormat)          // VK_FORMAT_R8G8B8A8_UNORM
        file.putInt(1)                 // typeSize
        file.putInt(width)
        file.putInt(height)
        file.putInt(slices)            // pixelDepth: the z extent of one image
        file.putInt(layers)            // layerCount
        file.putInt(faces)             // faceCount
        file.putInt(levelCount)
        file.putInt(2)                 // supercompressionScheme: Zstandard
        file.putInt(0)                 // dfdByteOffset
        file.putInt(0)                 // dfdByteLength
        file.putInt(0)                 // kvdByteOffset
        file.putInt(0)                 // kvdByteLength
        file.putLong(0)                // sgdByteOffset
        file.putLong(0)                // sgdByteLength
        for (level in placed) {
            file.putLong(level.offset.toLong())
            file.putLong(level.data.size.toLong())
            file.putLong(level.uncompressed.toLong())
        }
        for (level in placed) {
            check(file.position() == level.offset) { "level offset mismatch" }
            file.put(level.data)
            while (file.position() % 4 != 0) file.put(0)
        }
        return file.array()
    }

    private fun encodeKvd(entries: List<Pair<String, String>>): ByteArray {
        if (entries.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        for ((key, value) in entries) {
            val payload = (key + "\u0000" + value + "\u0000").toByteArray(Charsets.UTF_8)
            val size = align4(payload.size)
            val buffer = ByteBuffer.allocate(4 + size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(payload.size)
            buffer.put(payload)
            out.write(buffer.array())
        }
        return out.toByteArray()
    }

    private fun align4(value: Int): Int = (value + 3) and 3.inv()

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
