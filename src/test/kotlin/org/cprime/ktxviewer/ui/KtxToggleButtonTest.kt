package org.cprime.ktxviewer.ui

import com.intellij.icons.AllIcons
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Dimension
import java.awt.image.BufferedImage
import javax.swing.Icon

/**
 * States of the flat icon toggle: the icon slots and their disabled variants, the square
 * preferred size, the pressed background of the selected state and the click-driven toggle
 * through the button model.
 */
class KtxToggleButtonTest : BasePlatformTestCase() {

    fun testFlatFlagsAreSet() {
        val button = KtxToggleButton(normalIcon)

        assertFalse("a flat toggle must not paint a border", button.isBorderPainted)
        assertFalse("a flat toggle must not fill its content area", button.isContentAreaFilled)
        assertFalse("a flat toggle must not take focus", button.isFocusable)
        assertFalse("a flat toggle must not be opaque", button.isOpaque)
        assertFalse("a flat toggle must not paint a focus ring", button.isFocusPainted)
        assertTrue("a flat toggle must track hover", button.isRolloverEnabled)
    }

    fun testIconSlotsCarryBothStatesAndDisabledVariants() {
        val button = KtxToggleButton(normalIcon, selectedIcon)

        assertSame("the normal state must show the normal icon", normalIcon, button.icon)
        assertSame("the selected state must show the selected icon", selectedIcon, button.selectedIcon)
        assertNotNull("a flat toggle must grey its icon when disabled", button.disabledIcon)
        assertNotNull("a flat toggle must grey its selected icon when disabled", button.disabledSelectedIcon)
    }

    fun testDefaultSelectedIconIsTheNormalIcon() {
        val button = KtxToggleButton(normalIcon)

        assertSame("without a selected variant the same icon marks both states", normalIcon, button.selectedIcon)
        assertNotNull("the disabled selected icon must still be derived", button.disabledSelectedIcon)
    }

    fun testPreferredSizeIsSquare() {
        val button = KtxToggleButton(normalIcon)
        button.text = "Sync views"

        val preferred = button.preferredSize
        assertTrue("an icon toggle must have a positive height", preferred.height > 0)
        assertEquals(
            "an icon toggle must be as wide as it is tall",
            preferred.height,
            preferred.width,
        )
    }

    fun testClickTogglesSelectionAndFiresAction() {
        val button = KtxToggleButton(normalIcon)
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

    private fun unselectedButton(): KtxToggleButton = KtxToggleButton(normalIcon).apply {
        size = Dimension(JBUI.scale(28), JBUI.scale(28))
    }

    private fun selectedButton(): KtxToggleButton = KtxToggleButton(normalIcon).apply {
        size = Dimension(JBUI.scale(28), JBUI.scale(28))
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

    /** A pixel at the top edge, away from the icon painted in the middle. */
    private fun BufferedImage.sample(): Int = getRGB(width / 2, 2)

    private companion object {
        val BACKGROUND: Color = Color(0xF2, 0xF2, 0xF2)
        val normalIcon: Icon = AllIcons.General.ZoomIn
        val selectedIcon: Icon = AllIcons.Actions.Refresh
    }
}
