package org.cprime.ktxviewer.ui

import com.intellij.ui.components.JBSlider
import com.intellij.util.ui.JBUI
import java.awt.Color
import javax.swing.Icon

/**
 * Shared factory for the plugin toolbars.
 *
 * Every toolbar control is built here, so the icon, tooltip, accessible name, margin and action
 * listener are wired the same way across the editor and comparison toolbars. Icon-only buttons
 * carry no text: their caption is the tooltip (and the accessible name).
 */
object KtxToolbar {

    /** Square icon-only button with a tooltip carrying the caption. */
    fun iconButton(icon: Icon, tooltip: String, action: () -> Unit): KtxToolbarButton =
        KtxToolbarButton(square = true).apply {
            this.icon = icon
            toolTipText = tooltip
            accessibleContext.accessibleName = tooltip
            margin = JBUI.insets(2)
            addActionListener { action() }
        }

    /** Text button with a leading icon, used by the error card. */
    fun labeledButton(text: String, icon: Icon, action: () -> Unit): KtxToolbarButton =
        KtxToolbarButton(text).apply {
            this.icon = icon
            toolTipText = text
            accessibleContext.accessibleName = text
            margin = JBUI.insets(2, 8)
            addActionListener { action() }
        }

    /**
     * Icon toggle. [onToggle] receives the state after the click, so the caller does not have to
     * hold the button to read [KtxToggleButton.isSelected].
     */
    fun toggle(
        icon: Icon,
        tooltip: String,
        accessibleName: String,
        onToggle: (Boolean) -> Unit,
    ): KtxToggleButton =
        KtxToggleButton(icon).apply {
            toolTipText = tooltip
            accessibleContext.accessibleName = accessibleName
            margin = JBUI.insets(2)
            addActionListener { onToggle(isSelected) }
        }

    /**
     * Icon radio button. [onSelect] receives the state after the click, so the caller does not
     * have to hold the button to read [KtxRadioButton.isSelected]. The tooltip and the accessible
     * name are separate strings: radio mode captions do not always read well as a name.
     */
    fun radio(
        icon: Icon,
        tooltip: String,
        accessibleName: String,
        onSelect: (Boolean) -> Unit,
    ): KtxRadioButton =
        KtxRadioButton(icon).apply {
            toolTipText = tooltip
            accessibleContext.accessibleName = accessibleName
            margin = JBUI.insets(2)
            addActionListener { onSelect(isSelected) }
        }

    /** Slider without a text label: the caption is its tooltip (and the accessible name). */
    fun slider(min: Int, max: Int, value: Int, tooltip: String): JBSlider =
        JBSlider(min, max, value).apply {
            toolTipText = tooltip
            accessibleContext.accessibleName = tooltip
        }

    /** Swatch button for the match colour: a flat square button showing [color]. */
    fun colorSwatch(color: Color, tooltip: String, action: () -> Unit): KtxColorSwatchButton =
        KtxColorSwatchButton(color).apply {
            toolTipText = tooltip
            accessibleContext.accessibleName = tooltip
            margin = JBUI.insets(2)
            addActionListener { action() }
        }
}
