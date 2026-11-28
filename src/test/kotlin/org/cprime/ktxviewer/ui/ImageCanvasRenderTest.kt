package org.cprime.ktxviewer.ui

import org.cprime.ktxviewer.decode.DecodedImage
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Paints the canvas offscreen: a regression test for the zoom/pan painting code and PNG artifacts
 * for visual inspection in `build/reports/render`.
 */
class ImageCanvasRenderTest {

    @Test
    fun `fit centers the texture and paints it`() {
        val canvas = ImageCanvas()
        val pixels = IntArray(8 * 4) { i ->
            if (i % 8 < 4) 0xFFFF0000.toInt() else 0xFF00FF00.toInt()
        }
        val image = BufferedImage(8, 4, BufferedImage.TYPE_INT_ARGB)
        System.arraycopy(pixels, 0, (image.raster.dataBuffer as java.awt.image.DataBufferInt).data, 0, pixels.size)
        canvas.setSize(200, 120)
        canvas.showImage(image, pixels, null)

        val rendered = render(canvas, 200, 120)
        writeImage("canvas-fit", rendered)
        // 8×4 texels scaled 8x and centred: red on the left half, green on the right.
        assertEquals(0xFFFF0000.toInt(), rendered.getRGB(80, 60))
        assertEquals(0xFF00FF00.toInt(), rendered.getRGB(120, 60))
        // Outside the image the checkerboard shows through.
        assertNotEquals(0xFFFF0000.toInt(), rendered.getRGB(5, 5))
    }

    @Test
    fun `actual size paints one pixel per texel`() {
        val canvas = ImageCanvas()
        val pixels = IntArray(4 * 4) { 0xFF336699.toInt() }
        val image = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB)
        System.arraycopy(pixels, 0, (image.raster.dataBuffer as java.awt.image.DataBufferInt).data, 0, pixels.size)
        canvas.setSize(100, 100)
        canvas.showImage(image, pixels, 1.0)

        val rendered = render(canvas, 100, 100)
        writeImage("canvas-actual", rendered)
        assertEquals(0xFF336699.toInt(), rendered.getRGB(50, 50))
        // Outside the 4x4 image the checkerboard is visible, not the texture colour.
        assertNotEquals(0xFF336699.toInt(), rendered.getRGB(5, 5))
    }

    private fun render(canvas: ImageCanvas, width: Int, height: Int): BufferedImage {
        canvas.setSize(width, height)
        canvas.doLayout()
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            canvas.paint(g)
        } finally {
            g.dispose()
        }
        return image
    }

    private fun writeImage(name: String, image: BufferedImage) {
        val dir = File("build/reports/render")
        dir.mkdirs()
        ImageIO.write(image, "png", File(dir, "$name.png"))
    }
}
