package org.cprime.ktxviewer.ui

import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.parse.ContainerKind
import org.cprime.ktxviewer.parse.Dfd
import org.cprime.ktxviewer.parse.KtxInfo
import org.cprime.ktxviewer.parse.KtxTexture
import java.awt.Dimension
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/**
 * Read-only panel with the container metadata of the opened texture: format, block layout,
 * dimensions, mip levels and the key/value data.
 */
class KtxInfoPanel : JPanel() {

    private val content = JPanel()
    private val scroll = JBScrollPane(content)

    init {
        layout = java.awt.BorderLayout()
        content.layout = BoxLayout(content, BoxLayout.Y_AXIS)
        content.border = JBUI.Borders.empty(10, 12, 12, 12)
        scroll.border = BorderFactory.createEmptyBorder()
        scroll.horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        add(scroll, java.awt.BorderLayout.CENTER)
        preferredSize = Dimension(JBUI.scale(320), JBUI.scale(200))
        minimumSize = Dimension(JBUI.scale(220), 0)
    }

    fun update(texture: KtxTexture) {
        val info = texture.info
        content.removeAll()
        content.add(section(KtxViewerBundle.message("info.title")))
        addRow(KtxViewerBundle.message("info.container"), "${info.container.displayName}  ${info.majorVersion}.${info.minorVersion}")
        addRow(KtxViewerBundle.message("info.format"), info.format.name)
        if (info.format.vkFormat != 0) addRow("VkFormat", hex(info.format.vkFormat))
        if (info.format.glInternalFormat != 0) addRow("glInternalFormat", hex(info.format.glInternalFormat))
        if (info.format.isCompressed) {
            val block = "${info.format.blockWidth}×${info.format.blockHeight}  " +
                KtxViewerBundle.message("info.block") + " ${info.format.blockBytes} B"
            addRow(KtxViewerBundle.message("info.block"), block)
        }
        val level = info.levels.firstOrNull()
        if (level != null) {
            val size = if (info.depth > 1) {
                KtxViewerBundle.message("size.format3", level.width, level.height, info.depth)
            } else {
                KtxViewerBundle.message("size.format", level.width, level.height)
            }
            addRow(KtxViewerBundle.message("info.size"), size)
        }
        addRow(KtxViewerBundle.message("info.levels"), info.levelCount.toString())
        if (info.layers > 1) addRow(KtxViewerBundle.message("info.layers"), info.layers.toString())
        if (info.faces > 1) addRow(KtxViewerBundle.message("info.faces"), info.faces.toString())
        addRow(
            KtxViewerBundle.message("info.colorSpace"),
            KtxViewerBundle.message(if (info.format.srgb) "info.srgb" else "info.linear"),
        )
        addRow(
            KtxViewerBundle.message("info.supercompression"),
            if (info.supercompression == "NONE") KtxViewerBundle.message("info.none") else info.supercompression,
        )
        addRow(KtxViewerBundle.message("info.fileSize"), bytes(info.fileSize))

        val dfd = info.dfd
        if (dfd != null) {
            addRow(
                KtxViewerBundle.message("info.dataFormat"),
                "${colorModelName(dfd.colorModel)}  ${dfd.blockDimension[0]}×${dfd.blockDimension[1]}" +
                    "  ${dfd.bytesPlane[0]} B",
            )
            addRow("Primaries", primariesName(dfd.colorPrimaries))
            addRow("Transfer", transferName(dfd.transferFunction))
        }

        addRow(
            KtxViewerBundle.message("info.api"),
            if (info.container == ContainerKind.KTX1) "OpenGL" else "Vulkan",
        )

        content.add(section(KtxViewerBundle.message("info.metadata")))
        if (info.metadata.isEmpty()) {
            content.add(label(KtxViewerBundle.message("info.metadataEmpty"), secondary = true))
        } else {
            for (entry in info.metadata) {
                addRow(entry.key, entry.value)
            }
        }
        content.add(javax.swing.Box.Filler(
            Dimension(0, 0),
            Dimension(0, 0),
            Dimension(0, Int.MAX_VALUE),
        ))
        content.revalidate()
        content.repaint()
    }

    private fun section(title: String): JBLabel {
        val label = JBLabel(title)
        label.font = label.font.deriveFont(Font.BOLD, label.font.size2D + 1f)
        label.border = JBUI.Borders.empty(10, 0, 4, 0)
        label.alignmentX = 0f
        return label
    }

    private fun addRow(key: String, value: String) {
        val row = JPanel(GridBagLayout())
        row.isOpaque = false
        val constraints = GridBagConstraints()
        constraints.gridy = 0
        constraints.anchor = GridBagConstraints.NORTHWEST
        constraints.insets = Insets(1, 0, 1, JBUI.scale(8))
        val keyLabel = label(key, secondary = true)
        keyLabel.preferredSize = Dimension(JBUI.scale(118), keyLabel.preferredSize.height)
        keyLabel.minimumSize = keyLabel.preferredSize
        row.add(keyLabel, constraints)
        constraints.gridx = 1
        constraints.weightx = 1.0
        constraints.fill = GridBagConstraints.HORIZONTAL
        constraints.insets = Insets(1, 0, 1, 0)
        row.add(label(value.ifEmpty { "—" }), constraints)
        row.alignmentX = 0f
        row.maximumSize = Dimension(Int.MAX_VALUE, row.preferredSize.height)
        content.add(row)
    }

    private fun label(text: String, secondary: Boolean = false): JBLabel {
        val label = JBLabel(text)
        if (secondary) {
            label.foreground = JBColor.GRAY
        }
        return label
    }

    private fun hex(value: Int): String = "0x%08X".format(value)

    private fun bytes(size: Long): String = when {
        size >= 1024L * 1024 * 1024 -> "%.2f GiB".format(size / (1024.0 * 1024 * 1024))
        size >= 1024L * 1024 -> "%.2f MiB".format(size / (1024.0 * 1024))
        size >= 1024 -> "%.1f KiB".format(size / 1024.0)
        else -> "$size B"
    }

    private fun colorModelName(model: Int): String = when (model) {
        Dfd.MODEL_ASTC -> "ASTC"
        Dfd.MODEL_ETC1S -> "ETC1S"
        Dfd.MODEL_UASTC -> "UASTC"
        Dfd.MODEL_UASTC_HDR_4X4 -> "UASTC HDR 4×4"
        Dfd.MODEL_UASTC_HDR_6X6 -> "UASTC HDR 6×6"
        Dfd.MODEL_UNSPECIFIED -> "unspecified"
        else -> "0x%02X".format(model)
    }

    private fun primariesName(primaries: Int): String = when (primaries) {
        1 -> "BT.709"
        2 -> "BT.601 EBU"
        3 -> "BT.601 SMPTE"
        4 -> "BT.2020"
        0 -> "unspecified"
        else -> primaries.toString()
    }

    private fun transferName(transfer: Int): String = when (transfer) {
        1 -> "linear"
        2 -> "sRGB"
        3 -> "ITU BT.709"
        4 -> "gamma 2.2"
        5 -> "gamma 2.8"
        0 -> "unspecified"
        else -> transfer.toString()
    }
}
