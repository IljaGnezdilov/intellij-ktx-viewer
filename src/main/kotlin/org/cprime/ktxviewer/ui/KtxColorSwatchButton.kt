package org.cprime.ktxviewer.ui

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import javax.swing.Icon

/**
 * Flat icon-only toolbar button that shows a colour swatch.
 *
 * Used by the comparison toolbar to pick the match colour of the subtraction view. The button
 * shares the flat look, hover/pressed tints and disabled-icon sync of [KtxToolbarButton]; its
 * caption is the tooltip (see [KtxToolbar.colorSwatch]).
 */
class KtxColorSwatchButton(color: Color) : KtxToolbarButton(square = true) {

    /**
     * Colour shown by the swatch. Changing it rebuilds the icon over a transparency checkerboard
     * and repaints the button, so alpha stays visible.
     */
    var color: Color = color
        set(value) {
            field = value
            icon = SwatchIcon(value)
            repaint()
        }

    init {
        icon = SwatchIcon(color)
    }

    private class SwatchIcon(private val color: Color) : Icon {
        private val size = JBUI.scale(16)

        override fun getIconWidth(): Int = size

        override fun getIconHeight(): Int = size

        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                val cell = size / 2
                g2.color = CHECKER_LIGHT
                g2.fillRect(x, y, size, size)
                g2.color = CHECKER_DARK
                g2.fillRect(x, y, cell, cell)
                g2.fillRect(x + cell, y + cell, size - cell, size - cell)
                g2.color = color
                g2.fillRect(x, y, size, size)
                g2.color = BORDER
                g2.drawRect(x, y, size - 1, size - 1)
            } finally {
                g2.dispose()
            }
        }

        private companion object {
            val CHECKER_LIGHT: Color = JBColor(Color(0xFFFFFF), Color(0x3C3F41))
            val CHECKER_DARK: Color = JBColor(Color(0xE0E0E0), Color(0x2B2D2F))
            val BORDER: Color = JBColor(Color(0x9E9E9E), Color(0x6E7072))
        }
    }
}
