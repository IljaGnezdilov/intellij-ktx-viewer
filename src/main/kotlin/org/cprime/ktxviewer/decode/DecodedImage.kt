package org.cprime.ktxviewer.decode

import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt

/** A decoded texture level: 32-bit ARGB pixels, row major. */
class DecodedImage(val width: Int, val height: Int, val pixels: IntArray) {

    val isOpaque: Boolean
        get() {
            for (pixel in pixels) {
                if (pixel ushr 24 != 0xFF) return false
            }
            return true
        }

    /**
     * Copies the pixels into a `TYPE_INT_ARGB` image. Building it through a `DataBufferInt` avoids
     * the per-pixel colour model conversion of `BufferedImage.setRGB`.
     */
    fun toBufferedImage(): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val target = (image.raster.dataBuffer as DataBufferInt).data
        System.arraycopy(pixels, 0, target, 0, minOf(pixels.size, target.size))
        return image
    }

    companion object {
        fun argb(a: Int, r: Int, g: Int, b: Int): Int =
            ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }
}

/**
 * Decodes one texel block of a compressed format. Blocks are independent, so the caller may run
 * them from several threads.
 */
internal abstract class BlockDecoder(val blockWidth: Int, val blockHeight: Int) {

    abstract fun decodeBlock(
        src: ByteArray,
        srcOffset: Int,
        dst: IntArray,
        dstOffset: Int,
        dstStride: Int,
        blockWidth: Int,
        blockHeight: Int,
    )

    /** Encodes the decoded block into a 4x4 scratch array (16 ARGB values). */
    protected fun writeBlock(pixels: IntArray, dst: IntArray, dstOffset: Int, stride: Int, w: Int, h: Int) {
        var out = dstOffset
        var src = 0
        for (y in 0 until h) {
            System.arraycopy(pixels, src, dst, out, w)
            src += blockWidth
            out += stride
        }
    }
}
