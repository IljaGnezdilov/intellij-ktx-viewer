package org.cprime.ktxviewer.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.Color
import java.awt.image.BufferedImage

/**
 * Swatch button of the comparison toolbar and the slider/swatch factories: the flat icon-only
 * look, the tooltip as the accessible name, the icon rebuild on a colour change and the
 * click-driven action.
 */
class KtxColorSwatchButtonTest : BasePlatformTestCase() {

    fun testSwatchButtonIsFlatSquareAndIconOnly() {
        val button = KtxColorSwatchButton(Color.RED)

        assertFalse("a flat button must not paint a border", button.isBorderPainted)
        assertFalse("a flat button must not fill its content area", button.isContentAreaFilled)
        assertFalse("a flat button must not take focus", button.isFocusable)
        assertFalse("a flat button must not be opaque", button.isOpaque)
        assertTrue("a flat button must track hover", button.isRolloverEnabled)
        assertEquals("an icon-only button must carry no text", "", button.text)
        assertNotNull("the constructor must install the swatch icon", button.icon)

        val preferred = button.preferredSize
        assertTrue("a swatch button must have a positive height", preferred.height > 0)
        assertEquals(
            "a swatch button must be as wide as it is tall",
            preferred.height,
            preferred.width,
        )
    }

    fun testTooltipDoublesAsAccessibleName() {
        val button = KtxToolbar.colorSwatch(Color.RED, "Match color") {}

        assertEquals("the tooltip must be the caption", "Match color", button.toolTipText)
        assertEquals(
            "the tooltip must double as the accessible name",
            button.toolTipText,
            button.accessibleContext.accessibleName,
        )
    }

    fun testChangingColourUpdatesIconAndRepaints() {
        val button = KtxToolbar.colorSwatch(Color.RED, "Match color") {}
        val before = button.icon
        assertNotNull("the factory must install the swatch icon", before)

        button.color = Color.BLUE

        val after = button.icon
        assertNotNull("the new colour must install its own icon", after)
        assertNotSame("changing the colour must rebuild the icon", before, after)
        assertEquals("the colour must be kept", Color.BLUE, button.color)

        val image = render(button)
        assertEquals(
            "the repainted swatch must show the new colour",
            Color.BLUE.rgb,
            image.getRGB(image.width / 2, image.height / 2),
        )
    }

    fun testSemiTransparentColourShowsCheckerboardTones() {
        val semi = Color(255, 240, 190, 128)
        val button = KtxToolbar.colorSwatch(semi, "Match color") {}
        val image = render(button)

        var minX = image.width
        var minY = image.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                if (((image.getRGB(x, y) ushr 24) and 0xFF) != 0) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        assertTrue("the rendered swatch must paint its icon", maxX >= minX && maxY >= minY)

        val iconSize = maxX - minX + 1
        val darkCell = image.getRGB(minX + iconSize / 4, minY + iconSize / 4)
        val lightCell = image.getRGB(minX + iconSize * 3 / 4, minY + iconSize / 4)
        assertTrue(
            "a semi-transparent swatch must composite over both checker tones: " +
                "${Integer.toHexString(darkCell)} vs ${Integer.toHexString(lightCell)}",
            darkCell != lightCell,
        )
    }

    fun testClickFiresAction() {
        var actions = 0
        val button = KtxToolbar.colorSwatch(Color.RED, "Match color") { actions++ }

        button.doClick()

        assertEquals("the click must fire the action like a real mouse press does", 1, actions)
    }

    fun testSliderFactorySetsTooltipAsAccessibleName() {
        val slider = KtxToolbar.slider(0, 255, 16, "Threshold")

        assertEquals("Threshold", slider.toolTipText)
        assertEquals(
            "the tooltip must double as the accessible name",
            slider.toolTipText,
            slider.accessibleContext.accessibleName,
        )
        assertEquals("the minimum must be kept", 0, slider.minimum)
        assertEquals("the maximum must be kept", 255, slider.maximum)
        assertEquals("the value must be kept", 16, slider.value)
    }

    private fun render(button: KtxColorSwatchButton): BufferedImage {
        val preferred = button.preferredSize
        button.size = preferred
        val image = BufferedImage(preferred.width, preferred.height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            button.paint(g)
        } finally {
            g.dispose()
        }
        return image
    }
}
