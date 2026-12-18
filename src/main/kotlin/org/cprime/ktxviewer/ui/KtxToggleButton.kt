package org.cprime.ktxviewer.ui

import com.intellij.openapi.util.IconLoader
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon
import javax.swing.JToggleButton

/**
 * Flat icon toggle for the editor and comparison toolbars.
 *
 * The platform button UI does not paint a selected toggle in the flat outline style used by the
 * toolbars, so an active toggle would be indistinguishable from an idle one. The state is drawn
 * here, before the icon: the selected state gets the pressed background of the toolbar buttons
 * ([JBUI.CurrentTheme.ActionButton]). The button carries no text — the caption is its tooltip
 * (see [KtxToolbar.toggle]).
 *
 * [selectedIcon] defaults to [normalIcon]: the icon set has no selected variant of the sync
 * arrows, so the pressed background is what marks the active state. The technique and the
 * disabled-icon sync are the ones used by `XlsToggleButton` in xls-plugin.
 */
class KtxToggleButton(
    private val normalIcon: Icon,
    private val selectedIcon: Icon = normalIcon,
) : JToggleButton() {

    init {
        isFocusable = false
        isOpaque = false
        isContentAreaFilled = false
        isBorderPainted = false
        isRolloverEnabled = true
        isFocusPainted = false
        // A click changes the button model, never a selected flag on this class, so the states
        // live in the standard icon slots: the button UI picks the icon from the model
        // (BasicToggleButtonUI), which keeps the swap working for real clicks as well. The
        // disabled variants keep the flat look honest, like in KtxToolbarButton.
        setIcon(normalIcon)
        setSelectedIcon(selectedIcon)
        setDisabledSelectedIcon(IconLoader.getDisabledIcon(selectedIcon))
    }

    override fun getPreferredSize(): Dimension {
        val size = super.getPreferredSize()
        return Dimension(size.height, size.height)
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
