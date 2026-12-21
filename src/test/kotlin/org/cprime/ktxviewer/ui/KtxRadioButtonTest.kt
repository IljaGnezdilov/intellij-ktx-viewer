package org.cprime.ktxviewer.ui

import com.intellij.icons.AllIcons
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Dimension
import java.awt.image.BufferedImage
import javax.accessibility.AccessibleRole
import javax.swing.Icon

/**
 * States of the flat icon radio button: the flat flags, the radio accessibility role, the icon
 * slots and their disabled variants, the square preferred size, the pressed background of the
 * selected state, the click-driven selection through the button model and the exclusive
 * [KtxRadioGroup] behaviour (click and programmatic selection). The no-op contract for a click
 * on the active radio is a panel-level contract and is covered by `KtxSubtractCompareTest`.
 */
class KtxRadioButtonTest : BasePlatformTestCase() {

    fun testFlatFlagsAreSet() {
        val button = KtxRadioButton(normalIcon)

        assertFalse("a flat radio must not paint a border", button.isBorderPainted)
        assertFalse("a flat radio must not fill its content area", button.isContentAreaFilled)
        assertFalse("a flat radio must not take focus", button.isFocusable)
        assertFalse("a flat radio must not be opaque", button.isOpaque)
        assertFalse("a flat radio must not paint a focus ring", button.isFocusPainted)
        assertTrue("a flat radio must track hover", button.isRolloverEnabled)
        assertEquals(
            "the toggle base must keep the radio accessibility role",
            AccessibleRole.RADIO_BUTTON,
            button.accessibleContext.accessibleRole,
        )
    }

    fun testIconSlotsCarryBothStatesAndDisabledVariants() {
        val button = KtxRadioButton(normalIcon, selectedIcon)

        assertSame("the normal state must show the normal icon", normalIcon, button.icon)
        assertSame("the selected state must show the selected icon", selectedIcon, button.selectedIcon)
        assertNotNull("a flat radio must grey its icon when disabled", button.disabledIcon)
        assertNotNull("a flat radio must grey its selected icon when disabled", button.disabledSelectedIcon)
    }

    fun testDefaultSelectedIconIsTheNormalIcon() {
        val button = KtxRadioButton(normalIcon)

        assertSame("without a selected variant the same icon marks both states", normalIcon, button.selectedIcon)
        assertNotNull("the disabled selected icon must still be derived", button.disabledSelectedIcon)
    }

    fun testPreferredSizeIsSquare() {
        val button = KtxRadioButton(normalIcon)
        button.text = "Normal compare"

        val preferred = button.preferredSize
        assertTrue("an icon radio must have a positive height", preferred.height > 0)
        assertEquals(
            "an icon radio must be as wide as it is tall",
            preferred.height,
            preferred.width,
        )
    }

    fun testSelectedStatePaintsPressedBackground() {
        val unchecked = render(unselectedButton())
        val checked = render(selectedButton())

        assertEquals(
            "an idle radio must stay transparent",
            BACKGROUND.rgb,
            unchecked.sample(),
        )
        assertEquals(
            "the selected state reads as kept down",
            JBUI.CurrentTheme.ActionButton.pressedBackground().rgb,
            checked.sample(),
        )
    }

    fun testRadioGroupIsExclusive() {
        val group = KtxRadioGroup()
        val first = KtxRadioButton(normalIcon)
        val second = KtxRadioButton(normalIcon)
        group.add(first)
        group.add(second)

        first.doClick()
        assertTrue("a click must select the first radio", first.isSelected)
        assertFalse("the other radio must stay unselected", second.isSelected)

        second.doClick()
        assertTrue("a click must select the second radio", second.isSelected)
        assertFalse("selecting the second radio must clear the first", first.isSelected)
    }

    fun testRadioGroupSyncsProgrammaticSelection() {
        val group = KtxRadioGroup()
        val first = KtxRadioButton(normalIcon)
        val second = KtxRadioButton(normalIcon)
        group.add(first)
        group.add(second)

        first.isSelected = true
        assertTrue("programmatic selection must select the first radio", first.isSelected)
        assertFalse("the other radio must stay unselected", second.isSelected)

        second.isSelected = true
        assertTrue("programmatic selection must select the second radio", second.isSelected)
        assertFalse("programmatic selection must clear the first", first.isSelected)
    }

    fun testClickSelectsAndFiresAction() {
        val button = KtxRadioButton(normalIcon)
        val states = ArrayList<Boolean>()
        button.addActionListener { states += button.isSelected }

        button.doClick()

        assertTrue("a click must select the radio", button.isSelected)
        assertEquals("the click must fire the action once", listOf(true), states)
    }

    fun testToolbarRadioWiresTooltipAccessibleNameAndIcon() {
        val states = ArrayList<Boolean>()
        val button = KtxToolbar.radio(normalIcon, "Normal compare", "Normal compare mode") {
            states += it
        }

        assertEquals("the tooltip must be kept", "Normal compare", button.toolTipText)
        assertEquals(
            "a radio accessible name is not always its tooltip",
            "Normal compare mode",
            button.accessibleContext.accessibleName,
        )
        assertSame("the factory must install the icon", normalIcon, button.icon)
        assertEquals("an icon-only radio must carry no text", "", button.text)

        button.doClick()
        assertTrue("the factory radio must be selected by the click", button.isSelected)
        assertEquals("the factory listener must report the new state", listOf(true), states)
    }

    private fun unselectedButton(): KtxRadioButton = KtxRadioButton(normalIcon).apply {
        size = Dimension(JBUI.scale(28), JBUI.scale(28))
    }

    private fun selectedButton(): KtxRadioButton = KtxRadioButton(normalIcon).apply {
        size = Dimension(JBUI.scale(28), JBUI.scale(28))
        isSelected = true
    }

    private fun render(button: KtxRadioButton): BufferedImage {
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
