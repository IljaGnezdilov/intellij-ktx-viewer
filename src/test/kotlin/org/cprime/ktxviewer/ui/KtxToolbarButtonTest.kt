package org.cprime.ktxviewer.ui

import com.intellij.icons.AllIcons
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Dimension
import java.awt.image.BufferedImage

/**
 * States of the flat toolbar button: the flat flags, the square and text preferred sizes, the
 * disabled icon, the click-driven action and the hover/pressed backgrounds.
 */
class KtxToolbarButtonTest : BasePlatformTestCase() {

    fun testFlatFlagsAreSet() {
        val button = KtxToolbarButton("Sync views")

        assertFalse("a flat button must not paint a border", button.isBorderPainted)
        assertFalse("a flat button must not fill its content area", button.isContentAreaFilled)
        assertFalse("a flat button must not take focus", button.isFocusable)
        assertFalse("a flat button must not be opaque", button.isOpaque)
        assertTrue("a flat button must track hover", button.isRolloverEnabled)
    }

    fun testSquarePreferredSizeIsSquare() {
        val button = KtxToolbarButton(square = true)
        button.icon = AllIcons.General.ZoomIn

        val preferred = button.preferredSize
        assertTrue("a square button must have a positive height", preferred.height > 0)
        assertEquals(
            "an icon button must not be wider than tall",
            preferred.height,
            preferred.width,
        )
    }

    fun testTextButtonIsWiderThanTall() {
        val preferred = KtxToolbarButton("Sync views").preferredSize

        assertTrue("a text button must have a positive height", preferred.height > 0)
        assertTrue(
            "a text button must be wider than tall: $preferred",
            preferred.width > preferred.height,
        )
    }

    fun testIconGetsDisabledIcon() {
        val button = KtxToolbarButton(square = true)
        button.icon = AllIcons.General.ZoomIn

        assertNotNull("setting an icon must derive the disabled icon", button.disabledIcon)

        button.icon = null
        assertNull("clearing the icon must clear the disabled icon", button.disabledIcon)
    }

    fun testClickFiresAction() {
        val button = KtxToolbarButton("Open")
        var actions = 0
        button.addActionListener { actions++ }

        button.doClick()
        assertEquals("the click must fire the action like a real mouse press does", 1, actions)
    }

    fun testHoverPaintsHoverBackground() {
        val button = KtxToolbarButton().apply {
            size = Dimension(JBUI.scale(28), JBUI.scale(28))
            model.isRollover = true
        }
        val image = render(button)

        assertEquals(
            "the rollover state must paint the hover tint",
            JBUI.CurrentTheme.ActionButton.hoverBackground().rgb,
            image.sample(),
        )
    }

    fun testPressedPaintsPressedBackground() {
        val button = KtxToolbarButton().apply {
            size = Dimension(JBUI.scale(28), JBUI.scale(28))
            model.isRollover = true
            model.isArmed = true
            model.isPressed = true
        }
        val image = render(button)

        assertEquals(
            "the pressed state must paint the pressed tint",
            JBUI.CurrentTheme.ActionButton.pressedBackground().rgb,
            image.sample(),
        )
    }

    fun testIdleAndDisabledPaintNoBackground() {
        val idle = KtxToolbarButton().apply { size = Dimension(JBUI.scale(28), JBUI.scale(28)) }
        assertEquals(
            "an idle button must stay transparent",
            BACKGROUND.rgb,
            render(idle).sample(),
        )

        val disabled = KtxToolbarButton().apply {
            size = Dimension(JBUI.scale(28), JBUI.scale(28))
            model.isRollover = true
            isEnabled = false
        }
        assertEquals(
            "a disabled button must not paint the hover tint",
            BACKGROUND.rgb,
            render(disabled).sample(),
        )
    }

    private fun render(button: KtxToolbarButton): BufferedImage {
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
