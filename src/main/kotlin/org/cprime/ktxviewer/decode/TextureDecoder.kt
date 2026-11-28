package org.cprime.ktxviewer.decode

import org.cprime.ktxviewer.parse.Codec
import org.cprime.ktxviewer.parse.KtxTexture
import org.cprime.ktxviewer.parse.TextureFormat
import org.cprime.ktxviewer.parse.UnsupportedTextureException
import java.util.concurrent.Callable
import java.util.concurrent.ForkJoinPool

/**
 * Turns the payload of one mip level / layer / face / slice into ARGB pixels.
 *
 * Blocks of block-compressed formats are independent, so large images are decoded in horizontal
 * strips on a small shared pool. The pool uses daemon threads and never touches the IDE's own
 * executors, which keeps a slow texture from blocking other work.
 */
object TextureDecoder {

    private val pool: ForkJoinPool by lazy {
        val parallelism = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        ForkJoinPool(parallelism)
    }

    fun decode(
        texture: KtxTexture,
        levelIndex: Int,
        layer: Int = 0,
        face: Int = 0,
        slice: Int = 0,
    ): DecodedImage {
        val info = texture.info
        val level = info.levels.getOrNull(levelIndex)
            ?: throw UnsupportedTextureException("Mip level $levelIndex does not exist")
        val format = info.format
        val width = level.width
        val height = level.height
        if (width <= 0 || height <= 0) throw UnsupportedTextureException("Empty mip level")

        if (info.supercompression == "BASISLZ" && format.codec == Codec.ETC1S) {
            throw UnsupportedTextureException(
                "Basis Universal ETC1S (supercompressed with BasisLZ) is not supported yet. " +
                    "Re-export the texture with UASTC compression.",
            )
        }
        if (format.codec == Codec.UASTC_HDR) {
            throw UnsupportedTextureException("UASTC HDR textures are not supported yet")
        }

        val data = texture.readImage(levelIndex, layer, face, slice)
        val pixels = IntArray(width * height)

        if (format.codec == Codec.UNCOMPRESSED) {
            val layout = format.layout
                ?: throw UnsupportedTextureException("Unsupported uncompressed format ${format.name}")
            val needed = if (level.rowStride > 0) {
                level.rowStride * height
            } else {
                layout.bytesPerPixel * width * height
            }
            if (data.size < needed) {
                throw UnsupportedTextureException(
                    "Truncated ${format.name} image: ${data.size} bytes, expected $needed",
                )
            }
            UncompressedDecoder.decode(data, layout, width, height, level.rowStride, pixels)
            return DecodedImage(width, height, pixels)
        }

        val support = decoderFor(format)
            ?: throw UnsupportedTextureException("Decoding ${format.name} is not supported yet")

        val blockWidth = support.blockWidth
        val blockHeight = support.blockHeight
        val blockBytes = format.blockBytes
        val blocksX = (width + blockWidth - 1) / blockWidth
        val blocksY = (height + blockHeight - 1) / blockHeight
        val needed = blocksX * blocksY * blockBytes
        if (data.size < needed) {
            throw UnsupportedTextureException(
                "Truncated ${format.name} image: ${data.size} bytes, expected $needed",
            )
        }

        val rowBytes = blocksX * blockBytes
        decodeBlocks(
            format,
            data,
            rowBytes,
            blockBytes,
            blocksX,
            blocksY,
            blockWidth,
            blockHeight,
            width,
            height,
            pixels,
        )
        return DecodedImage(width, height, pixels)
    }

    /**
     * Decoding state lives in the decoders themselves, so every strip gets its own instance; the
     * decoders are small and cheap to allocate compared with the block loop.
     */
    private fun decodeBlocks(
        format: TextureFormat,
        data: ByteArray,
        rowBytes: Int,
        blockBytes: Int,
        blocksX: Int,
        blocksY: Int,
        blockWidth: Int,
        blockHeight: Int,
        width: Int,
        height: Int,
        pixels: IntArray,
    ) {
        val decodeStrip = { from: Int, to: Int ->
            val decoder = decoderFor(format)
                ?: throw UnsupportedTextureException("Decoding ${format.name} is not supported yet")
            for (blockY in from until to) {
                val pixelY = blockY * blockHeight
                val copyHeight = minOf(blockHeight, height - pixelY)
                for (blockX in 0 until blocksX) {
                    val pixelX = blockX * blockWidth
                    val copyWidth = minOf(blockWidth, width - pixelX)
                    val srcOffset = blockY * rowBytes + blockX * blockBytes
                    decoder.decodeBlock(
                        data,
                        srcOffset,
                        pixels,
                        pixelY * width + pixelX,
                        width,
                        copyWidth,
                        copyHeight,
                    )
                }
            }
        }

        val strips = if (blocksX.toLong() * blocksY >= 2048) minOf(4, blocksY) else 1
        if (strips <= 1) {
            decodeStrip(0, blocksY)
            return
        }
        val tasks = ArrayList<Callable<Unit>>(strips)
        for (strip in 0 until strips) {
            val from = blocksY * strip / strips
            val to = blocksY * (strip + 1) / strips
            tasks += Callable { decodeStrip(from, to) }
        }
        pool.invokeAll(tasks).forEach { it.get() }
    }

    private fun decoderFor(format: TextureFormat): BlockDecoder? = when (format.codec) {
        Codec.UASTC -> UastcDecoder(format.srgb)
        Codec.ASTC -> AstcDecoder(format.blockWidth, format.blockHeight, format.srgb)
        Codec.ETC1 -> EtcDecoder(format.blockBytes, etc2 = false, punchThroughAlpha = false)
        Codec.ETC2 -> EtcDecoder(format.blockBytes, etc2 = true, punchThroughAlpha = format.punchThroughAlpha)
        else -> null
    }
}
