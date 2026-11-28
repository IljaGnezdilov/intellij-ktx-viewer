package org.cprime.ktxviewer.parse

import io.airlift.compress.MalformedInputException
import io.airlift.compress.zstd.ZstdDecompressor
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Thrown when a file cannot be interpreted as a KTX1/KTX2 texture. */
class KtxFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Thrown when the file is valid but the payload cannot be decoded by this version. */
class UnsupportedTextureException(message: String) : Exception(message)

enum class ContainerKind(val displayName: String) {
    KTX1("KTX1"),
    KTX2("KTX2"),
}

/** One mip level of the texture, positioned inside the file. */
class KtxLevel(
    val index: Int,
    val width: Int,
    val height: Int,
    val depth: Int,
    /** Number of z slices in one image: 1 for 2D textures. */
    val slices: Int,
    /** Bytes of one z slice of one face of one layer. */
    val sliceBytes: Int,
    /** Bytes of one row of an uncompressed image (may include GL row padding), 0 if compressed. */
    val rowStride: Int,
    /** Distance between the images of two consecutive layers or faces. */
    val imageStride: Int,
    /** Bytes of all layers and faces of this level, after inflation. */
    val totalBytes: Long,
    val dataOffset: Long,
    val dataLength: Long,
    val uncompressedLength: Long,
)

class KtxInfo(
    val container: ContainerKind,
    val format: TextureFormat,
    val width: Int,
    val height: Int,
    val depth: Int,
    val levels: List<KtxLevel>,
    val layers: Int,
    val faces: Int,
    /** NONE, ZLIB, ZSTD, BASISLZ or "unknown (n)". */
    val supercompression: String,
    val metadata: List<KvdEntry>,
    val fileSize: Long,
    val majorVersion: Int,
    val minorVersion: Int,
    val dfd: Dfd?,
    val typeSize: Int,
) {
    val levelCount: Int get() = levels.size
    val isCubemap: Boolean get() = faces == 6
    val baseLevel: KtxLevel get() = levels.first()
    val isSrgb: Boolean get() = format.srgb
}

/**
 * A parsed KTX texture. Holds the file bytes and decodes level payloads on demand, inflating
 * supercompressed levels once and keeping the most recently used ones in memory.
 */
class KtxTexture internal constructor(
    private val data: ByteArray,
    val info: KtxInfo,
) {

    private val cache = object : LinkedHashMap<Int, ByteArray>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>): Boolean {
            if (size > 4) return true
            var total = 0L
            for (value in values) total += value.size
            return total > CACHE_BUDGET
        }
    }

    /** Returns the payload of one mip level with all layers/faces, inflated if necessary. */
    @Synchronized
    fun levelData(levelIndex: Int): ByteArray {
        cache[levelIndex]?.let { return it }
        val level = info.levels.getOrNull(levelIndex)
            ?: throw KtxFormatException("Mip level $levelIndex does not exist")
        val stored = storedBytes(level)
        val raw = when {
            stored.size.toLong() == level.uncompressedLength -> stored
            info.supercompression == "ZLIB" -> inflate(stored, level.uncompressedLength)
            info.supercompression == "ZSTD" -> decompressZstd(stored, level.uncompressedLength)
            info.supercompression == "NONE" -> stored
            else -> throw UnsupportedTextureException(
                "Supercompression ${info.supercompression} is not supported yet",
            )
        }
        cache[levelIndex] = raw
        return raw
    }

    /** Returns the image data of one layer/face/slice of a mip level. */
    fun readImage(levelIndex: Int, layer: Int, face: Int, slice: Int): ByteArray {
        val level = info.levels.getOrNull(levelIndex)
            ?: throw KtxFormatException("Mip level $levelIndex does not exist")
        val safeLayer = layer.coerceIn(0, info.layers - 1)
        val safeFace = face.coerceIn(0, info.faces - 1)
        val safeSlice = slice.coerceIn(0, level.slices - 1)
        val raw = levelData(levelIndex)
        val imageIndex = safeLayer.toLong() * info.faces + safeFace
        val offset = imageIndex * level.imageStride + safeSlice.toLong() * level.sliceBytes
        if (offset + level.sliceBytes > raw.size) {
            throw KtxFormatException(
                "Mip level $levelIndex is truncated: expected ${level.sliceBytes} bytes at $offset, " +
                    "file has ${raw.size}",
            )
        }
        return raw.copyOfRange(offset.toInt(), (offset + level.sliceBytes).toInt())
    }

    private fun storedBytes(level: KtxLevel): ByteArray {
        val start = level.dataOffset
        val end = start + level.dataLength
        if (start < 0 || end > data.size || level.dataLength <= 0) {
            throw KtxFormatException(
                "Mip level ${level.index} points outside the file (offset $start, length ${level.dataLength})",
            )
        }
        return data.copyOfRange(start.toInt(), end.toInt())
    }

    private fun inflate(source: ByteArray, expectedSize: Long): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(source)
            val capacity = if (expectedSize in 1..Int.MAX_VALUE.toLong()) {
                expectedSize.toInt()
            } else {
                source.size * 4
            }
            val out = ByteArray(capacity)
            var written = 0
            while (!inflater.finished() && written < out.size) {
                val n = inflater.inflate(out, written, out.size - written)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                written += n
            }
            if (written == 0) throw KtxFormatException("Empty ZLIB payload")
            return if (written == out.size) out else out.copyOf(written)
        } catch (e: DataFormatException) {
            throw KtxFormatException("Invalid ZLIB payload: ${e.message}", e)
        } finally {
            inflater.end()
        }
    }

    private fun decompressZstd(source: ByteArray, expectedSize: Long): ByteArray {
        val capacity = if (expectedSize in 1..Int.MAX_VALUE.toLong()) {
            expectedSize.toInt()
        } else {
            val declared = ZstdDecompressor.getDecompressedSize(source, 0, source.size)
            if (declared in 1..Int.MAX_VALUE.toLong()) declared.toInt() else source.size * 4
        }
        val out = ByteArray(capacity)
        try {
            // A ZstdDecompressor owns a single stateful frame decoder (working buffers, FSE tables,
            // recent offsets), so it must not be shared between threads: the diff view decodes the
            // two sides of a comparison in parallel and a shared instance fails with
            // "Bit stream is not fully consumed". One instance per level is cheap.
            val zstd = ZstdDecompressor()
            val written = zstd.decompress(source, 0, source.size, out, 0, out.size)
            if (written == 0) throw KtxFormatException("Empty ZSTD payload")
            return if (written == out.size) out else out.copyOf(written)
        } catch (e: MalformedInputException) {
            throw KtxFormatException("Invalid ZSTD payload: ${e.message}", e)
        }
    }

    companion object {
        private const val CACHE_BUDGET = 96L * 1024 * 1024

        private val KTX1_ID = byteArrayOf(
            0xAB.toByte(), 0x4B, 0x54, 0x58, 0x20, 0x31, 0x31,
            0xBB.toByte(), 0x0D, 0x0A, 0x1A, 0x0A,
        )
        private val KTX2_ID = byteArrayOf(
            0xAB.toByte(), 0x4B, 0x54, 0x58, 0x20, 0x32, 0x30,
            0xBB.toByte(), 0x0D, 0x0A, 0x1A, 0x0A,
        )

        fun isKtx(bytes: ByteArray): Boolean = isKtx1(bytes) || isKtx2(bytes)

        fun isKtx1(bytes: ByteArray): Boolean =
            bytes.size >= 12 && KTX1_ID.indices.all { bytes[it] == KTX1_ID[it] }

        fun isKtx2(bytes: ByteArray): Boolean =
            bytes.size >= 12 && KTX2_ID.indices.all { bytes[it] == KTX2_ID[it] }
    }
}

/** Reads KTX1 and KTX2 files into [KtxTexture]. */
object KtxReader {

    fun parse(bytes: ByteArray): KtxTexture = when {
        KtxTexture.isKtx1(bytes) -> Ktx1Reader(bytes).read()
        KtxTexture.isKtx2(bytes) -> Ktx2Reader(bytes).read()
        else -> throw KtxFormatException("Not a KTX file")
    }
}

internal class Bytes(val data: ByteArray, val bigEndian: Boolean = false) {

    fun u32(offset: Int): Int {
        requireRange(offset, 4)
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        val b2 = data[offset + 2].toInt() and 0xFF
        val b3 = data[offset + 3].toInt() and 0xFF
        return if (bigEndian) {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        } else {
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }
    }

    fun u32Long(offset: Int): Long = u32(offset).toLong() and 0xFFFFFFFFL

    fun u64(offset: Int): Long {
        requireRange(offset, 8)
        val low = u32Long(offset)
        val high = u32Long(offset + 4)
        return low or (high shl 32)
    }

    fun requireRange(offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset.toLong() + length > data.size) {
            throw KtxFormatException("Unexpected end of file at offset $offset")
        }
    }
}

internal const val MAX_DIMENSION = 16384

internal class Ktx1Reader(private val bytes: ByteArray) {

    fun read(): KtxTexture {
        if (bytes.size < 64) throw KtxFormatException("File is too short for a KTX1 header")
        val endianness = Bytes(bytes).u32(12)
        val bigEndian = when (endianness) {
            0x04030201 -> false
            0x01020304 -> true
            else -> throw KtxFormatException("Invalid KTX1 endianness marker 0x%08X".format(endianness))
        }
        val b = Bytes(bytes, bigEndian)

        val glType = b.u32(16)
        val glTypeSize = b.u32(20)
        val glFormat = b.u32(24)
        val glInternalFormat = b.u32(28)
        val width = b.u32(36)
        val height = b.u32(40)
        val depth = b.u32(44)
        val arrayElements = b.u32(48)
        val faces = b.u32(52)
        val mipLevels = b.u32(56)
        val kvdLength = b.u32(60)

        if (width <= 0 || width > MAX_DIMENSION) throw KtxFormatException("Invalid KTX1 width $width")
        val levelCount = if (mipLevels <= 0) 1 else mipLevels
        val layerCount = arrayElements.coerceAtLeast(1)
        val faceCount = faces.coerceAtLeast(1)
        val pixelDepth = depth.coerceAtLeast(1)
        if (height > MAX_DIMENSION || pixelDepth > MAX_DIMENSION || faceCount > 6 || levelCount > 32) {
            throw KtxFormatException("Implausible KTX1 dimensions ($width×$height×$pixelDepth)")
        }

        val format = FormatTable.fromGl(glInternalFormat, glFormat, glType)
        val metadata = Kvd.parse(bytes, 64, kvdLength)
        val texelBytes = format.texelBytes

        val levels = ArrayList<KtxLevel>(levelCount)
        var pos = 64L + kvdLength
        for (index in 0 until levelCount) {
            if (pos + 4 > bytes.size) throw KtxFormatException("Truncated KTX1 mip level $index")
            val imageSize = b.u32(pos.toInt()).toLong() and 0xFFFFFFFFL
            pos += 4
            val levelWidth = (width shr index).coerceAtLeast(1)
            val levelHeight = (height shr index).coerceAtLeast(1)
            val levelDepth = (pixelDepth shr index).coerceAtLeast(1)
            // KTX1 stores uncompressed rows aligned to 4 bytes (the default GL_UNPACK_ALIGNMENT).
            val rowStride = if (format.codec == Codec.UNCOMPRESSED && texelBytes > 0) {
                align4(levelWidth.toLong() * texelBytes).toInt()
            } else {
                0
            }
            val sliceBytes = when {
                texelBytes <= 0 -> 0
                rowStride > 0 -> rowStride * levelHeight
                else -> sliceBytes(format, levelWidth, levelHeight)
            }
            val imageBytes = sliceBytes.toLong() * levelDepth
            val storedImageSize = when {
                imageSize in 1..maxOf(imageBytes, 1L) * 2 -> imageSize
                else -> imageBytes.coerceAtLeast(0)
            }
            val stride = align4(storedImageSize)
            val images = layerCount.toLong() * faceCount
            val total = images * stride
            if (pos + total > bytes.size) {
                throw KtxFormatException("Truncated KTX1 mip level $index")
            }
            levels += KtxLevel(
                index = index,
                width = levelWidth,
                height = levelHeight,
                depth = levelDepth,
                slices = levelDepth,
                sliceBytes = sliceBytes,
                rowStride = rowStride,
                imageStride = stride.toInt(),
                totalBytes = total,
                dataOffset = pos,
                dataLength = total,
                uncompressedLength = total,
            )
            pos += total
        }

        val info = KtxInfo(
            container = ContainerKind.KTX1,
            format = format,
            width = width,
            height = height,
            depth = pixelDepth,
            levels = levels,
            layers = layerCount,
            faces = faceCount,
            supercompression = "NONE",
            metadata = metadata,
            fileSize = bytes.size.toLong(),
            majorVersion = 1,
            minorVersion = 1,
            dfd = null,
            typeSize = glTypeSize,
        )
        return KtxTexture(bytes, info)
    }

    private fun align4(value: Long): Long = (value + 3) and 3L.inv()

    private fun sliceBytes(format: TextureFormat, width: Int, height: Int): Int {
        val bw = format.blockWidth.coerceAtLeast(1)
        val bh = format.blockHeight.coerceAtLeast(1)
        val blocksX = (width + bw - 1) / bw
        val blocksY = (height + bh - 1) / bh
        return blocksX * blocksY * format.texelBytes
    }
}

internal class Ktx2Reader(private val bytes: ByteArray) {

    fun read(): KtxTexture {
        if (bytes.size < 80) throw KtxFormatException("File is too short for a KTX2 header")
        val b = Bytes(bytes)

        val vkFormat = b.u32(12)
        val typeSize = b.u32(16)
        val width = b.u32(20)
        val height = b.u32(24)
        val depth = b.u32(28)
        val layerCount = b.u32(32)
        val faceCount = b.u32(36)
        val storedLevelCount = b.u32(40)
        val supercompressionScheme = b.u32(44)
        val dfdOffset = b.u32(48)
        val dfdLength = b.u32(52)
        val kvdOffset = b.u32(56)
        val kvdLength = b.u32(60)

        if (width <= 0 || width > MAX_DIMENSION) throw KtxFormatException("Invalid KTX2 width $width")

        val levelCount = if (storedLevelCount <= 0) 1 else storedLevelCount
        val layers = layerCount.coerceAtLeast(1)
        val faces = if (faceCount <= 0) 1 else faceCount
        val pixelDepth = depth.coerceAtLeast(1)
        if (height > MAX_DIMENSION || pixelDepth > MAX_DIMENSION || faces > 6 || levelCount > 32) {
            throw KtxFormatException("Implausible KTX2 dimensions ($width×$height×$pixelDepth)")
        }

        val dfd = Dfd.parse(bytes, dfdOffset, dfdLength)
        val format = FormatTable.fromVk(vkFormat, dfd)
        val metadata = Kvd.parse(bytes, kvdOffset, kvdLength)
        val supercompression = when (supercompressionScheme) {
            0 -> "NONE"
            1 -> "BASISLZ"
            2 -> "ZSTD"
            3 -> "ZLIB"
            else -> "unknown ($supercompressionScheme)"
        }

        val indexOffset = 80L
        if (indexOffset + levelCount * 24L > bytes.size) {
            throw KtxFormatException("Truncated KTX2 level index")
        }

        val texelBytes = format.texelBytes
        val levels = ArrayList<KtxLevel>(levelCount)
        for (index in 0 until levelCount) {
            val entry = indexOffset + index * 24L
            val byteOffset = b.u64(entry.toInt())
            val byteLength = b.u64(entry.toInt() + 8)
            val uncompressedLength = b.u64(entry.toInt() + 16)
            val levelWidth = (width shr index).coerceAtLeast(1)
            val levelHeight = (height shr index).coerceAtLeast(1)
            val levelDepth = (pixelDepth shr index).coerceAtLeast(1)
            val bw = format.blockWidth.coerceAtLeast(1)
            val bh = format.blockHeight.coerceAtLeast(1)
            val bd = format.blockDepth.coerceAtLeast(1)
            val blocksZ = (levelDepth + bd - 1) / bd
            // KTX2 packs the rows of uncompressed images tightly (GL_UNPACK_ALIGNMENT = 1).
            val rowStride = if (format.codec == Codec.UNCOMPRESSED && texelBytes > 0) {
                levelWidth * texelBytes
            } else {
                0
            }
            val sliceBytes = if (texelBytes > 0) {
                val blocksX = (levelWidth + bw - 1) / bw
                val blocksY = (levelHeight + bh - 1) / bh
                blocksX * blocksY * texelBytes
            } else {
                0
            }
            val imageStride = sliceBytes * blocksZ
            val total = imageStride.toLong() * faces * layers
            levels += KtxLevel(
                index = index,
                width = levelWidth,
                height = levelHeight,
                depth = levelDepth,
                slices = blocksZ,
                sliceBytes = sliceBytes,
                rowStride = rowStride,
                imageStride = imageStride,
                totalBytes = if (uncompressedLength > 0) uncompressedLength else total,
                dataOffset = byteOffset,
                dataLength = byteLength,
                uncompressedLength = if (uncompressedLength > 0) uncompressedLength else total,
            )
        }

        val info = KtxInfo(
            container = ContainerKind.KTX2,
            format = format,
            width = width,
            height = height,
            depth = pixelDepth,
            levels = levels,
            layers = layers,
            faces = faces,
            supercompression = supercompression,
            metadata = metadata,
            fileSize = bytes.size.toLong(),
            majorVersion = 2,
            minorVersion = 0,
            dfd = dfd,
            typeSize = typeSize,
        )
        return KtxTexture(bytes, info)
    }
}
