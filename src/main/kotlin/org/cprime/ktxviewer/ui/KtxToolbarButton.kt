package org.cprime.ktxviewer.ui

import com.intellij.openapi.util.IconLoader
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon
import javax.swing.JButton

/**
 * Flat button for the editor and comparison toolbars.
 *
 * A plain [JButton] cannot be used here: the platform's button UI paints a static gradient and
 * never looks at `model.isPressed`/`model.isRollover`, so a click gives no visual feedback and
 * `JButton.buttonType = "toolbar"` is silently ignored (the LAF knows only `square` and `help`).
 * This button draws the hover and pressed tints itself, using the same theme colors as toolbar
 * action buttons, and it greys the icon when disabled: a flat button would otherwise look
 * identical in both states. The technique is the one used by `XlsToolbarButton` in xls-plugin.
 *
 * [square] makes the button square (preferred size = height × height); used for icon-only toolbar
 * buttons, where the LAF minimum width would be a long rectangle (about 86 px for a 16 px icon).
 */
open class KtxToolbarButton(text: String = "", private val square: Boolean = false) : JButton(text) {

    init {
        isFocusable = false
        isOpaque = false
        isContentAreaFilled = false
        isBorderPainted = false
        isRolloverEnabled = true
    }

    override fun getPreferredSize(): Dimension {
        val size = super.getPreferredSize()
        return if (square) Dimension(size.height, size.height) else size
    }

    override fun setIcon(icon: Icon?) {
        super.setIcon(icon)
        // BasicButtonUI renders AbstractButton.getDisabledIcon(); without this the icon keeps
        // its normal colors while the button is disabled.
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
