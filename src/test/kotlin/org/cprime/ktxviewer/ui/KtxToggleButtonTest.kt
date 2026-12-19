package org.cprime.ktxviewer.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Dimension
import java.awt.image.BufferedImage

/**
 * States of the flat toolbar toggle: the pressed background of the selected state, the flat
 * flags and the click-driven toggle through the button model.
 */
class KtxToggleButtonTest : BasePlatformTestCase() {

    fun testFlatFlagsAreSet() {
        val button = KtxToggleButton("Sync")

        assertFalse("a flat toggle must not paint a border", button.isBorderPainted)
        assertFalse("a flat toggle must not fill its content area", button.isContentAreaFilled)
        assertFalse("a flat toggle must not take focus", button.isFocusable)
        assertFalse("a flat toggle must not be opaque", button.isOpaque)
    }

    fun testClickTogglesSelectionAndFiresAction() {
        val button = KtxToggleButton("Sync")
        var actions = 0
        button.addActionListener { actions++ }

        button.doClick()
        assertTrue("a click must select the toggle", button.isSelected)
        assertEquals("the click must fire the action like a real mouse press does", 1, actions)

        button.doClick()
        assertFalse("a second click must clear the selection", button.isSelected)
        assertEquals(2, actions)
    }

    fun testSelectedStatePaintsPressedBackground() {
        val unchecked = render(unselectedButton())
        val checked = render(selectedButton())

        assertEquals(
            "an idle toggle must stay transparent",
            BACKGROUND.rgb,
            unchecked.sample(),
        )
        assertEquals(
            "the selected state reads as kept down",
            JBUI.CurrentTheme.ActionButton.pressedBackground().rgb,
            checked.sample(),
        )
    }

    private fun unselectedButton(): KtxToggleButton = KtxToggleButton("Sync").apply {
        size = Dimension(JBUI.scale(80), JBUI.scale(28))
    }

    private fun selectedButton(): KtxToggleButton = KtxToggleButton("Sync").apply {
        size = Dimension(JBUI.scale(80), JBUI.scale(28))
        isSelected = true
    }

    private fun render(button: KtxToggleButton): BufferedImage {
        val image = BufferedImage(button.width, button.height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.color = BACKGROUND
            g.fillRect(0, 0, image.width, image.height)
            button.paint(g)
        } finally {
            g.dispose()
        }
        return image
    }

    /** A pixel at the top edge, away from the label painted in the middle. */
    private fun BufferedImage.sample(): Int = getRGB(width / 2, 2)

    private companion object {
        val BACKGROUND: Color = Color(0xF2, 0xF2, 0xF2)
    }
}
