package org.cprime.ktxviewer.ui

import com.intellij.util.ui.JBUI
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
            margin = JBUI.insets(4)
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
            margin = JBUI.insets(4)
            addActionListener { onToggle(isSelected) }
        }
}
