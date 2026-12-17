package org.cprime.ktxviewer.ui

import com.intellij.util.ui.JBUI
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JToggleButton

/**
 * Flat toggle button whose checked state is painted explicitly.
 *
 * The platform button UI does not paint a selected toggle in the flat outline style used by the
 * editor toolbar, so an active toggle would be indistinguishable from an idle one. The state is
 * drawn here, before the text, with the same pressed/hover colours the toolbar buttons use
 * ([JBUI.CurrentTheme.ActionButton]); the technique is the one used by `XlsToggleButton` in
 * xls-plugin.
 */
class KtxToggleButton(text: String) : JToggleButton(text) {

    init {
        isFocusable = false
        isOpaque = false
        isContentAreaFilled = false
        isBorderPainted = false
        isRolloverEnabled = true
        isFocusPainted = false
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
