package org.cprime.ktxviewer.ui

import com.intellij.openapi.util.IconLoader
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.Icon
import javax.swing.JToggleButton

/**
 * Flat icon radio button for the editor and comparison toolbars.
 *
 * The base is [JToggleButton], not `JRadioButton`: the platform radio UI paints its own round
 * indicator and hides the icon slot, while the toggle UI picks the icon from the button model
 * the same way [KtxToggleButton] does. Exclusivity is provided by [KtxRadioGroup] instead of
 * `ButtonGroup` (the platform radio model is what rejects a second click on the active radio;
 * the callers that need that contract restore the selection themselves).
 *
 * The platform button UI does not paint a selected radio in the flat outline style used by the
 * toolbars, so an active radio would be indistinguishable from an idle one. The state is drawn
 * here, before the icon: the selected state gets the pressed background of the toolbar buttons
 * ([JBUI.CurrentTheme.ActionButton]). The button carries no text — the caption is its tooltip
 * (see [KtxToolbar.radio]).
 *
 * [selectedIcon] defaults to [normalIcon]: the pressed background is what marks the active state
 * when the icon set has no selected variant. The technique and the disabled-icon sync are the
 * ones used by [KtxToggleButton] and `XlsToggleButton` in xls-plugin.
 */
class KtxRadioButton(
    private val normalIcon: Icon,
    private val selectedIcon: Icon = normalIcon,
) : JToggleButton() {

    init {
        isFocusable = false
        isOpaque = false
        isContentAreaFilled = false
        isBorderPainted = false
        isFocusPainted = false
        isRolloverEnabled = true
        // A click changes the button model, never a selected flag on this class, so the states
        // live in the standard icon slots; the disabled variants keep the flat look honest, like
        // in KtxToolbarButton.
        setIcon(normalIcon)
        setSelectedIcon(selectedIcon)
        setDisabledSelectedIcon(IconLoader.getDisabledIcon(selectedIcon))
    }

    override fun getPreferredSize(): Dimension {
        val size = super.getPreferredSize()
        return Dimension(size.height, size.height)
    }

    /**
     * Keeps the radio semantics for screen readers despite the toggle base: the toggle
     * accessible context hard-codes [AccessibleRole.TOGGLE_BUTTON]. The role is reported by the
     * accessible context, not by a component method ([JToggleButton] has no `getAccessibleRole`).
     */
    override fun getAccessibleContext(): AccessibleContext {
        if (accessibleContext == null) {
            accessibleContext = object : AccessibleJToggleButton() {
                override fun getAccessibleRole(): AccessibleRole = AccessibleRole.RADIO_BUTTON
            }
        }
        return accessibleContext
    }

    /** Same disabled-icon sync as [KtxToolbarButton]: a flat button greys nothing by itself. */
    override fun setIcon(icon: Icon?) {
        super.setIcon(icon)
        disabledIcon = icon?.let { IconLoader.getDisabledIcon(it) }
    }

    override fun paintComponent(g: Graphics) {
        paintState(g)
        super.paintComponent(g)
    }

    private fun paintState(g: Graphics) {
        val model = model
        if (!model.isEnabled) return
        val color = when {
            model.isArmed && model.isPressed -> JBUI.CurrentTheme.ActionButton.pressedBackground()
            isSelected -> JBUI.CurrentTheme.ActionButton.pressedBackground()
            model.isRollover -> JBUI.CurrentTheme.ActionButton.hoverBackground()
            else -> return
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = color
            val arc = JBUI.scale(JBUI.getInt("Button.arc", 6))
            g2.fillRoundRect(0, 0, width, height, arc, arc)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * Exclusive group of [KtxRadioButton]s without `ButtonGroup`: a click on a radio selects it and
 * clears the other members, for clicks and programmatic selection alike. A click on an already
 * selected radio deselects it (the toggle behaviour); a caller that needs the radio-style no-op
 * restores the selection itself. Resetting a neighbour fires its model change listener with
 * `isSelected == false`, which the listener ignores, so the reset cannot recurse.
 */
class KtxRadioGroup {

    private val members = mutableListOf<KtxRadioButton>()

    /** Adds [button] to the group; a button can belong to one group only. */
    fun add(button: KtxRadioButton) {
        require(button !in members) { "The radio button is already in this group" }
        members += button
        button.model.addChangeListener { if (button.isSelected) deselectOthers(button) }
    }

    private fun deselectOthers(selected: KtxRadioButton) {
        for (member in members) {
            if (member !== selected && member.isSelected) member.isSelected = false
        }
    }
}
