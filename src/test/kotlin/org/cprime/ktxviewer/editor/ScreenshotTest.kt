package org.cprime.ktxviewer.editor

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.ui.ChannelView
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

/**
 * Development helper that renders the editor to PNG for the README and the Marketplace page.
 * Does nothing unless `-Dktx.screenshots=<directory>` is passed.
 */
class ScreenshotTest : BasePlatformTestCase() {

    private lateinit var tempDir: File

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-screenshots").toFile()
    }

    override fun tearDown() {
        try {
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun testScreenshots() {
        val outputDir = System.getProperty("ktx.screenshots")?.let(::File) ?: return
        outputDir.mkdirs()

        render(outputDir, "viewer", spriteAtlas(512, 512))
        render(outputDir, "viewer-decal", decal(512, 512))
        render(outputDir, "viewer-alpha", spriteAtlas(512, 512), channel = ChannelView.ALPHA)
    }

    private fun render(
        outputDir: File,
        name: String,
        pixels: IntArray,
        channel: ChannelView = ChannelView.RGB,
    ) {
        val width = 512
        val height = 512
        val bytes = TestTextures.zstdKtx2(
            width,
            height,
            pixels,
            levels = 9,
            kvd = listOf(
                "KTXwriter" to "KTX Viewer sample",
                "KTXorientation" to "rd",
            ),
        )
        val file = addFile("$name.ktx2", bytes)
        val editor = KtxFileEditorProvider().createEditor(project, file) as KtxFileEditor
        val panel = editor.component as KtxEditorPanel
        PlatformTestUtil.waitWithEventsDispatching(
            { "texture decode timed out for $name" },
            { panel.currentImageOrNull() != null },
            30,
        )
        if (channel != ChannelView.RGB) selectChannel(panel, channel)

        panel.setSize(1600, 800)
        layoutRecursively(panel)
        val image = BufferedImage(1600, 800, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            panel.paint(graphics)
        } finally {
            graphics.dispose()
        }
        ImageIO.write(image, "png", File(outputDir, "$name.png"))
        editor.dispose()
    }

    private fun layoutRecursively(component: java.awt.Component) {
        component.doLayout()
        if (component is java.awt.Container) {
            for (child in component.components) layoutRecursively(child)
        }
    }

    /** Finds the channel combo box in the toolbar and selects the requested view. */
    private fun selectChannel(component: java.awt.Component, view: ChannelView) {
        if (component is javax.swing.JComboBox<*> &&
            (0 until component.itemCount).any { component.getItemAt(it) is ChannelView }
        ) {
            component.selectedItem = view
            return
        }
        if (component is java.awt.Container) {
            for (child in component.components) selectChannel(child, view)
        }
    }

    private fun addFile(name: String, bytes: ByteArray): VirtualFile {
        val file = File(tempDir, name)
        file.writeBytes(bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file) ?: error("cannot create $name")
    }

    /** Colourful "atlas": gradient background, tiles, a circle and a translucent square. */
    private fun spriteAtlas(width: Int, height: Int): IntArray = IntArray(width * height) { i ->
        val x = i % width
        val y = i / width
        var r = 20 + x * 120 / width
        var g = 30 + y * 90 / height
        var b = 90 + (x + y) * 120 / (width + height)
        var a = 255

        // 2x2 blocks with different tints, like a texture atlas.
        val cellX = if (x < width / 2) 0 else 1
        val cellY = if (y < height / 2) 0 else 1
        when (cellX + cellY * 2) {
            0 -> {
                r = (r + 60).coerceAtMost(255)
                g = (g + 20).coerceAtMost(255)
            }

            1 -> {
                r = (r + 10).coerceAtMost(255)
                b = (b + 60).coerceAtMost(255)
            }

            2 -> {
                g = (g + 90).coerceAtMost(255)
                b = (b + 20).coerceAtMost(255)
            }

            else -> {
                r = (r + 100).coerceAtMost(255)
                g = (g + 40).coerceAtMost(255)
            }
        }

        // Grid lines, as in an atlas.
        if (x % 128 == 0 || y % 128 == 0) {
            r = (r * 3 / 4)
            g = (g * 3 / 4)
            b = (b * 3 / 4)
        }

        // Circle with a soft edge.
        val dx = x - width * 3 / 4
        val dy = y - height / 4
        val distance = dx * dx + dy * dy
        val radius = (height / 6) * (height / 6)
        if (distance < radius) {
            r = 250
            g = 245
            b = 235
        }

        // Semi-transparent square to show the checkerboard.
        if (x in width * 3 / 5 until width * 4 / 5 && y in height * 3 / 5 until height * 4 / 5) {
            r = 255
            g = 190
            b = 60
            a = 150
        }

        DecodedImage.argb(a, r, g, b)
    }

    /** Decal-like image: mostly transparent with a bright shape in the middle. */
    private fun decal(width: Int, height: Int): IntArray = IntArray(width * height) { i ->
        val x = i % width
        val y = i / width
        val dx = x - width / 2
        val dy = y - height / 2
        val distance = dx * dx + dy * dy
        val outer = (width / 3) * (width / 3)
        val inner = (width / 7) * (width / 7)
        when {
            distance < inner -> DecodedImage.argb(255, 255, 220, 120)
            distance < outer -> {
                val t = (distance - inner) * 255 / (outer - inner)
                DecodedImage.argb(255 - t, 240, 90 - t / 2, 40)
            }

            else -> DecodedImage.argb(0, 0, 0, 0)
        }
    }
}
