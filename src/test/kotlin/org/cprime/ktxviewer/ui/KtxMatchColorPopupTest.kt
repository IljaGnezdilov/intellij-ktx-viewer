package org.cprime.ktxviewer.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBLabel
import org.cprime.ktxviewer.KtxViewerBundle
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.image.BufferedImage
import javax.swing.JComponent

/**
 * Colour picker popup of the subtraction match colour: the header title and close button, the four
 * channel sliders, their value labels, the live [KtxMatchColorPopup] callback, the preview over
 * the transparency checkerboard and the channel tooltips/accessible names.
 */
class KtxMatchColorPopupTest : BasePlatformTestCase() {

    fun testInitialValuesAndNoCallbackOnConstruction() {
        val initial = Color(0x40FF8030, true)
        var calls = 0
        val popup = KtxMatchColorPopup(initial, { calls++ })

        assertEquals("the red slider must start at the initial red", 255, popup.redSlider.value)
        assertEquals("the green slider must start at the initial green", 128, popup.greenSlider.value)
        assertEquals("the blue slider must start at the initial blue", 48, popup.blueSlider.value)
        assertEquals("the alpha slider must start at the initial alpha", 64, popup.alphaSlider.value)
        assertEquals("argb() must reproduce the initial colour", initial.rgb, popup.argb())
        assertEquals("previewColor() must keep the alpha", initial, popup.previewColor())
        assertEquals("constructing the popup must not call onChange", 0, calls)
    }

    fun testChannelSlidersDriveArgbAndLabels() {
        val initial = Color(0x40FF8030, true)
        val changes = mutableListOf<Int>()
        val popup = KtxMatchColorPopup(initial, { changes += it })

        popup.redSlider.value = 10
        assertEquals(
            "the red change must keep the other channels",
            argb(64, 10, 128, 48),
            changes.last(),
        )
        assertEquals("argb() must follow the red change", argb(64, 10, 128, 48), popup.argb())
        var labels = labelTexts(popup.component)
        assertTrue("the red value label must show 10", labels.contains("10"))
        assertFalse("the old red value must be gone", labels.contains("255"))

        popup.greenSlider.value = 20
        assertEquals(
            "the green change must keep the red change",
            argb(64, 10, 20, 48),
            changes.last(),
        )
        labels = labelTexts(popup.component)
        assertTrue("the green value label must show 20", labels.contains("20"))
        assertFalse("the old green value must be gone", labels.contains("128"))

        popup.blueSlider.value = 30
        assertEquals(
            "the blue change must keep the other changes",
            argb(64, 10, 20, 30),
            changes.last(),
        )

        popup.alphaSlider.value = 40
        val last = argb(40, 10, 20, 30)
        assertEquals(
            "the alpha change must keep the colour and update alpha",
            last,
            changes.last(),
        )
        assertEquals(
            "every slider change must call onChange with the current argb",
            listOf(
                argb(64, 10, 128, 48),
                argb(64, 10, 20, 48),
                argb(64, 10, 20, 30),
                last,
            ),
            changes,
        )
        assertEquals("argb() must return the last colour", last, popup.argb())
        assertEquals("previewColor() must be the last colour with alpha", Color(last, true), popup.previewColor())
        labels = labelTexts(popup.component)
        assertTrue("the alpha value label must show 40", labels.contains("40"))
        assertFalse("the old alpha value must be gone", labels.contains("64"))
    }

    fun testChannelSlidersCarryChannelMessages() {
        val popup = KtxMatchColorPopup(Color(0x40FF8030, true), {})

        for ((slider, key) in listOf(
            popup.redSlider to "compare.matchColor.red",
            popup.greenSlider to "compare.matchColor.green",
            popup.blueSlider to "compare.matchColor.blue",
            popup.alphaSlider to "compare.matchColor.alpha",
        )) {
            val expected = KtxViewerBundle.message(key)
            assertEquals("$key must be the slider tooltip", expected, slider.toolTipText)
            assertEquals(
                "the $key tooltip must double as the accessible name",
                expected,
                slider.accessibleContext.accessibleName,
            )
            assertEquals("the slider range must be 0..255", 0, slider.minimum)
            assertEquals("the slider range must be 0..255", 255, slider.maximum)
        }
        val labels = labelTexts(popup.component)
        assertTrue(labels.contains(KtxViewerBundle.message("compare.matchColor.red")))
        assertTrue(labels.contains(KtxViewerBundle.message("compare.matchColor.green")))
        assertTrue(labels.contains(KtxViewerBundle.message("compare.matchColor.blue")))
        assertTrue(labels.contains(KtxViewerBundle.message("compare.matchColor.alpha")))
    }

    fun testCloseButtonCarriesMessageAndCallsOnClose() {
        var closed = 0
        val popup = KtxMatchColorPopup(Color(0x40FF8030, true), {}, onClose = { closed++ })

        assertEquals("constructing the popup must not call onClose", 0, closed)
        assertNotNull("the close button must carry an icon", popup.closeButton.icon)
        assertEquals(
            "the close button must carry no text",
            "",
            popup.closeButton.text,
        )
        val expected = KtxViewerBundle.message("compare.matchColor.close")
        assertEquals("compare.matchColor.close must be the close tooltip", expected, popup.closeButton.toolTipText)
        assertEquals(
            "the close tooltip must double as the accessible name",
            expected,
            popup.closeButton.accessibleContext.accessibleName,
        )
        assertTrue(
            "the close button must sit in the popup content",
            descendants(popup.component).any { it === popup.closeButton },
        )

        popup.closeButton.doClick()
        assertEquals("clicking the close button must call onClose once", 1, closed)
    }

    fun testTitleLabelCarriesTitleMessage() {
        val popup = KtxMatchColorPopup(Color(0x40FF8030, true), {})

        assertEquals(
            "compare.matchColor.title must be the header title",
            KtxViewerBundle.message("compare.matchColor.title"),
            popup.titleLabel.text,
        )
        assertTrue(
            "the title label must sit in the popup content",
            descendants(popup.component).any { it === popup.titleLabel },
        )
    }

    fun testPreviewCompositesColourOverCheckerboardAndFollowsSliders() {
        val semi = Color(0x40FF8030, true)
        val popup = KtxMatchColorPopup(semi, {})
        val preview = popup.preview

        val semiImage = renderPreview(preview)
        val semiRow = rowColors(semiImage)
        assertEquals("the preview must paint opaque pixels", 1, semiRow.map { it ushr 24 and 0xFF }.toSet().size)
        assertTrue(
            "a semi-transparent colour must show both checkerboard tones: " + semiRow.distinct(),
            semiRow.distinct().size >= 2,
        )

        popup.redSlider.value = 10
        popup.greenSlider.value = 200
        popup.blueSlider.value = 30
        popup.alphaSlider.value = 255
        assertEquals(
            "previewColor() must follow all four sliders",
            Color(10, 200, 30),
            popup.previewColor(),
        )
        val opaqueImage = renderPreview(preview)
        val opaqueRow = rowColors(opaqueImage)
        assertEquals(
            "an opaque colour must cover the checkerboard uniformly",
            setOf(Color(10, 200, 30).rgb),
            opaqueRow.toSet(),
        )
    }

    private fun labelTexts(root: Component): List<String> =
        descendants(root).filterIsInstance<JBLabel>().map { it.text }.toList()

    private fun renderPreview(preview: JComponent): BufferedImage {
        val size = preview.preferredSize
        preview.size = size
        val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            preview.paint(g)
        } finally {
            g.dispose()
        }
        return image
    }

    private fun rowColors(image: BufferedImage): List<Int> {
        val y = image.height / 2
        return (1 until image.width - 1).map { x -> image.getRGB(x, y) }
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun descendants(root: Component): Sequence<Component> = sequence {
        yield(root)
        if (root is Container) {
            for (child in root.components) yieldAll(descendants(child))
        }
    }
}
