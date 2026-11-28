package org.cprime.ktxviewer.ui

import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt

/** Which channels of the decoded texture are shown. */
enum class ChannelView(val label: String) {
    RGB("RGB"),
    RED("R"),
    GREEN("G"),
    BLUE("B"),
    ALPHA("A"),
    ;

    companion object {
        fun fromName(name: String?): ChannelView = entries.firstOrNull { it.name == name } ?: RGB
    }
}

/**
 * Builds the [BufferedImage] for one channel view. Colour channels are shown as greyscale with
 * their alpha kept, so decals still show the checkerboard; the alpha channel is shown opaque.
 */
object ChannelRender {

    fun render(pixels: IntArray, width: Int, height: Int, view: ChannelView): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val target = (image.raster.dataBuffer as DataBufferInt).data
        when (view) {
            ChannelView.RGB -> System.arraycopy(pixels, 0, target, 0, minOf(pixels.size, target.size))

            ChannelView.RED, ChannelView.GREEN, ChannelView.BLUE -> {
                val shift = when (view) {
                    ChannelView.RED -> 16
                    ChannelView.GREEN -> 8
                    else -> 0
                }
                for (i in pixels.indices) {
                    val argb = pixels[i]
                    val value = (argb ushr shift) and 0xFF
                    target[i] = (argb and 0xFF000000.toInt()) or (value shl 16) or (value shl 8) or value
                }
            }

            ChannelView.ALPHA -> {
                for (i in pixels.indices) {
                    val alpha = (pixels[i] ushr 24) and 0xFF
                    target[i] = (0xFF shl 24) or (alpha shl 16) or (alpha shl 8) or alpha
                }
            }
        }
        return image
    }
}
