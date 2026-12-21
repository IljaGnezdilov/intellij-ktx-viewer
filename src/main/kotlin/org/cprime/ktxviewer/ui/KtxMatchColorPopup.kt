package org.cprime.ktxviewer.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBSlider
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.Point
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Colour picker popup for the subtraction match colour: a header row with the title and a close
 * button, four 0..255 channel sliders (red, green, blue, alpha), a value label per channel and a
 * preview of the current colour over a transparency checkerboard. Every slider change calls
 * [onChange] with the resulting ARGB value, so the comparison previews the colour live;
 * constructing the popup does not call it. The header's close button calls [onClose], which
 * [createPopup] wires to [JBPopup.cancel]; Escape and an outside click still close the popup as
 * well. The header lives in the content because the platform title band is not used: the builder
 * is created without `setTitle`, so there is no second title strip above the header row.
 * [createPopup] anchors the popup below the swatch with `show(RelativePoint)`: the top-left corner
 * is placed at the swatch's bottom-left corner, the same anchor the platform's
 * `showUnderneathOf` uses by default, and the platform clamps the X coordinate to the anchor's
 * screen (`AbstractPopup.show(RelativePoint)` calls `fitXToComponentScreen`).
 */
internal class KtxMatchColorPopup(
    initial: Color,
    private val onChange: (argb: Int) -> Unit,
    onClose: () -> Unit = {},
) {
    internal val redSlider = channelSlider("red", initial.red)
    internal val greenSlider = channelSlider("green", initial.green)
    internal val blueSlider = channelSlider("blue", initial.blue)
    internal val alphaSlider = channelSlider("alpha", initial.alpha)

    private val redValue = valueLabel(initial.red)
    private val greenValue = valueLabel(initial.green)
    private val blueValue = valueLabel(initial.blue)
    private val alphaValue = valueLabel(initial.alpha)
    internal val titleLabel: JBLabel = JBLabel(KtxViewerBundle.message("compare.matchColor.title"))
    internal val closeButton: KtxToolbarButton =
        KtxToolbar.iconButton(AllIcons.General.Close, KtxViewerBundle.message("compare.matchColor.close")) {
            onClose()
        }
    internal val preview: JComponent = Preview()

    val component: JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        border = JBUI.Borders.empty(8)
        add(
            JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                add(titleLabel, BorderLayout.WEST)
                add(closeButton, BorderLayout.EAST)
            },
            BorderLayout.NORTH,
        )
        add(
            JPanel(GridLayout(4, 1, 0, JBUI.scale(4))).apply {
                add(channelRow("red", redSlider, redValue))
                add(channelRow("green", greenSlider, greenValue))
                add(channelRow("blue", blueSlider, blueValue))
                add(channelRow("alpha", alphaSlider, alphaValue))
            },
            BorderLayout.CENTER,
        )
        add(preview, BorderLayout.SOUTH)
    }

    init {
        for ((slider, label) in listOf(
            redSlider to redValue,
            greenSlider to greenValue,
            blueSlider to blueValue,
            alphaSlider to alphaValue,
        )) {
            slider.addChangeListener {
                label.text = slider.value.toString()
                preview.repaint()
                onChange(argb())
            }
        }
    }

    internal fun argb(): Int =
        (alphaSlider.value shl 24) or
            (redSlider.value shl 16) or
            (greenSlider.value shl 8) or
            blueSlider.value

    internal fun previewColor(): Color = Color(argb(), true)

    private fun channelSlider(channel: String, value: Int): JBSlider =
        KtxToolbar.slider(
            0,
            255,
            value,
            KtxViewerBundle.message("compare.matchColor.$channel"),
        ).apply {
            preferredSize = Dimension(JBUI.scale(200), preferredSize.height)
        }

    private fun valueLabel(value: Int): JBLabel = JBLabel(value.toString()).apply {
        preferredSize = Dimension(JBUI.scale(32), preferredSize.height)
    }

    private fun channelRow(channel: String, slider: JBSlider, value: JBLabel): JPanel =
        JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
            add(
                JBLabel(KtxViewerBundle.message("compare.matchColor.$channel")).apply {
                    preferredSize = Dimension(JBUI.scale(64), preferredSize.height)
                },
                BorderLayout.WEST,
            )
            add(slider, BorderLayout.CENTER)
            add(value, BorderLayout.EAST)
        }

    private inner class Preview : JComponent() {
        init {
            preferredSize = Dimension(JBUI.scale(200), JBUI.scale(24))
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                val cell = JBUI.scale(8)
                g2.color = CHECKER_LIGHT
                g2.fillRect(0, 0, width, height)
                g2.color = CHECKER_DARK
                var row = 0
                var y = 0
                while (y < height) {
                    var x = if (row % 2 == 0) 0 else cell
                    while (x < width) {
                        g2.fillRect(x, y, cell, cell)
                        x += cell * 2
                    }
                    y += cell
                    row++
                }
                g2.color = previewColor()
                g2.fillRect(0, 0, width, height)
                g2.color = BORDER
                g2.drawRect(0, 0, width - 1, height - 1)
            } finally {
                g2.dispose()
            }
        }
    }

    companion object {
        private val CHECKER_LIGHT: Color = JBColor(Color(0xFFFFFF), Color(0x3C3F41))
        private val CHECKER_DARK: Color = JBColor(Color(0xE0E0E0), Color(0x2B2D2F))
        private val BORDER: Color = JBColor(Color(0x9E9E9E), Color(0x6E7072))

        fun createPopup(anchor: Component, initial: Color, onChange: (argb: Int) -> Unit): JBPopup {
            var popupRef: JBPopup? = null
            val content = KtxMatchColorPopup(
                initial,
                onChange,
                onClose = { popupRef?.cancel() },
            ).component
            val popup = JBPopupFactory.getInstance()
                .createComponentPopupBuilder(content, null)
                .setResizable(false)
                .setMovable(false)
                .setRequestFocus(true)
                .createPopup()
            popupRef = popup
            popup.show(RelativePoint(anchor, Point(0, anchor.height)))
            return popup
        }
    }
}
