package org.cprime.ktxviewer.ui

import com.intellij.util.ui.JBUI
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.LayoutManager
import kotlin.math.max

/**
 * Layout for the editor and comparison toolbars.
 *
 * While the left group and the actions fit, they share one row: the left group at the left edge
 * and the actions pinned to the right edge of the toolbar. When the toolbar gets too narrow, the
 * left group wraps over several rows at the left edge and the actions wrap over as many rows as
 * needed below all of them. A plain `FlowLayout` cannot do that: it always reports a single row,
 * so the preferred height goes stale and the wrapped rows get clipped. A `BorderLayout` with
 * WEST/EAST children cannot do it either: it never shrinks or wraps a side, so the two groups
 * overlap as soon as their combined preferred width exceeds the panel width.
 *
 * The first [leftCount] component slots belong to the left group; the rest are actions.
 * Ported from `XlsHeaderLayout` in xls-plugin (without the left-aligned action mode).
 */
class KtxToolbarLayout(
    private val leftCount: Int,
    private val hgap: Int = JBUI.scale(2),
    private val groupGap: Int = JBUI.scale(12),
    private val vgap: Int = JBUI.scale(4),
) : LayoutManager {

    override fun preferredLayoutSize(parent: Container): Dimension = arrange(parent, apply = false)

    override fun minimumLayoutSize(parent: Container): Dimension = arrange(parent, apply = false)

    override fun layoutContainer(parent: Container) {
        arrange(parent, apply = true)
    }

    override fun addLayoutComponent(name: String?, component: Component?) = Unit

    override fun removeLayoutComponent(component: Component?) = Unit

    private fun arrange(parent: Container, apply: Boolean): Dimension {
        val insets = parent.insets
        val width = if (apply) parent.width else estimatedWidth(parent)
        val available = width - insets.left - insets.right
        val left = group(parent, 0, leftCount)
        val right = group(parent, leftCount, parent.componentCount)

        val leftWidth = rowWidth(left)
        val rightWidth = rowWidth(right)
        val leftHeight = rowHeight(left)
        val rightHeight = rowHeight(right)
        val leftRows = wrap(left, available)

        if (leftRows.size <= 1 && (available == Int.MAX_VALUE || leftWidth + groupGap + rightWidth <= available)) {
            val height = max(leftHeight, rightHeight)
            if (apply) {
                val rightX = width - insets.right - rightWidth
                placeRow(left, insets.left, insets.top, height)
                placeRow(right, rightX, insets.top, height)
            }
            return Dimension(
                leftWidth + groupGap + rightWidth + insets.left + insets.right,
                height + insets.top + insets.bottom,
            )
        }

        val rows = leftRows + wrap(right, available)
        var height = 0
        for (row in rows) height += row.height
        if (rows.size > 1) height += vgap * (rows.size - 1)
        if (apply) {
            var y = insets.top
            for (row in rows) {
                placeRow(row.components, insets.left, y, row.height)
                y += row.height + vgap
            }
        }
        val contentWidth = rows.maxOfOrNull { it.width } ?: 0
        return Dimension(
            contentWidth + insets.left + insets.right,
            height + insets.top + insets.bottom,
        )
    }

    private fun group(parent: Container, from: Int, to: Int): List<Component> =
        (from until to.coerceAtMost(parent.componentCount))
            .map { parent.getComponent(it) }
            .filter { it.isVisible }

    private fun rowWidth(components: List<Component>): Int =
        if (components.isEmpty()) 0
        else components.sumOf { it.preferredSize.width } + hgap * (components.size - 1)

    private fun rowHeight(components: List<Component>): Int =
        components.maxOfOrNull { it.preferredSize.height } ?: 0

    private fun placeRow(components: List<Component>, startX: Int, y: Int, height: Int) {
        var x = startX
        for (component in components) {
            val preferred = component.preferredSize
            component.setBounds(x, y + (height - preferred.height) / 2, preferred.width, preferred.height)
            x += preferred.width + hgap
        }
    }

    private fun wrap(components: List<Component>, available: Int): List<Row> {
        val rows = ArrayList<Row>()
        var current = ArrayList<Component>()
        var width = 0
        var height = 0
        fun flush() {
            if (current.isEmpty()) return
            rows += Row(ArrayList(current), width, height)
            current = ArrayList()
            width = 0
            height = 0
        }
        for (component in components) {
            val preferred = component.preferredSize
            if (current.isNotEmpty() && width + hgap + preferred.width > available) flush()
            if (current.isNotEmpty()) width += hgap
            current += component
            width += preferred.width
            height = max(height, preferred.height)
        }
        flush()
        return rows
    }

    /**
     * While a container is resizing, its own width is one layout pass stale when the parent asks
     * for the preferred height. The parent width is already updated (the toolbar spans it in both
     * panels), so prefer it when available.
     */
    private fun estimatedWidth(parent: Container): Int {
        val ancestor = parent.parent as? Container
        if (ancestor != null && ancestor.width > 0) {
            return ancestor.width - ancestor.insets.left - ancestor.insets.right
        }
        var container: Container = parent
        while (container.width <= 0 && container.parent is Container) {
            container = container.parent as Container
        }
        return if (container.width > 0) container.width else Int.MAX_VALUE
    }

    private class Row(val components: List<Component>, val width: Int, val height: Int)
}
