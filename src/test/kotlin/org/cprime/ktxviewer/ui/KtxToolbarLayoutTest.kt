package org.cprime.ktxviewer.ui

import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Dimension
import java.awt.Rectangle
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Geometry of [KtxToolbarLayout]: one row while the groups fit with the actions pinned to the
 * right edge, and a left-aligned wrap of the left group and the actions below it as the toolbar
 * narrows.
 */
class KtxToolbarLayoutTest {

    private companion object {
        const val HGAP = 4
        const val GROUP_GAP = 12
        const val VGAP = 4
    }

    private fun label(width: Int, height: Int): JLabel = JLabel().apply {
        preferredSize = Dimension(width, height)
    }

    private fun toolbar(leftCount: Int, components: List<Component>, width: Int): JPanel =
        JPanel(KtxToolbarLayout(leftCount, HGAP, GROUP_GAP, VGAP)).apply {
            components.forEach { add(it) }
            setSize(width, 300)
        }

    private fun assertNoOverlaps(components: List<Component>, label: String) {
        for (i in components.indices) {
            for (j in i + 1 until components.size) {
                val a = components[i].bounds
                val b = components[j].bounds
                assertFalse(
                    Rectangle(a).intersects(Rectangle(b)),
                    "$label: components $i ($a) and $j ($b) overlap",
                )
            }
        }
    }

    @Test
    fun `wide toolbar puts both groups on one row with actions at the right edge`() {
        val left1 = label(50, 20)
        val left2 = label(30, 30)
        val action1 = label(40, 20)
        val action2 = label(20, 20)
        val components = listOf(left1, left2, action1, action2)
        val toolbar = toolbar(leftCount = 2, components = components, width = 400)

        toolbar.doLayout()

        // The 30 px component sets the row height; the 20 px ones are vertically centred in it.
        assertEquals(Rectangle(0, 5, 50, 20), left1.bounds)
        assertEquals(Rectangle(54, 0, 30, 30), left2.bounds)
        assertEquals(Rectangle(336, 5, 40, 20), action1.bounds)
        assertEquals(Rectangle(380, 5, 20, 20), action2.bounds)
        assertEquals(
            toolbar.width - toolbar.insets.right,
            action2.x + action2.width,
            "the last action must end at the right edge of the toolbar",
        )
        assertTrue(
            action1.x - (left2.x + left2.width) >= GROUP_GAP,
            "the groups must be separated by at least groupGap: " +
                "left group ends at ${left2.x + left2.width}, actions start at ${action1.x}",
        )
        assertNoOverlaps(components, "wide")
    }

    @Test
    fun `narrow toolbar moves the actions below the left group`() {
        val left1 = label(50, 20)
        val left2 = label(30, 30)
        val action1 = label(40, 20)
        val action2 = label(20, 20)
        val components = listOf(left1, left2, action1, action2)
        // leftWidth 84 + groupGap 12 + rightWidth 64 = 160, so 150 forces the wrap.
        val toolbar = toolbar(leftCount = 2, components = components, width = 150)

        toolbar.doLayout()

        assertEquals(Rectangle(0, 5, 50, 20), left1.bounds)
        assertEquals(Rectangle(54, 0, 30, 30), left2.bounds)
        assertEquals(Rectangle(0, 34, 40, 20), action1.bounds)
        assertEquals(Rectangle(44, 34, 20, 20), action2.bounds)
        val actionsMinY = minOf(action1.y, action2.y)
        val leftMaxY = maxOf(left1.y + left1.height, left2.y + left2.height)
        assertTrue(
            actionsMinY > leftMaxY,
            "wrapped actions must sit below the left group: " +
                "actions start at y=$actionsMinY, left group ends at y=$leftMaxY",
        )
        assertNoOverlaps(components, "narrow")
    }

    @Test
    fun `very narrow toolbar wraps the actions over several rows`() {
        val left = label(50, 20)
        val action1 = label(60, 20)
        val action2 = label(60, 20)
        val action3 = label(60, 20)
        val components = listOf(left, action1, action2, action3)
        val toolbar = toolbar(leftCount = 1, components = components, width = 100)

        toolbar.doLayout()

        assertEquals(Rectangle(0, 0, 50, 20), left.bounds)
        assertTrue(action2.y > action1.y, "the second action must wrap below the first")
        assertTrue(action3.y > action2.y, "the third action must wrap below the second")
        assertEquals(0, action1.x)
        assertEquals(0, action2.x)
        assertEquals(0, action3.x)
        assertNoOverlaps(components, "very narrow")
    }

    @Test
    fun `preferred height does not shrink when the toolbar narrows`() {
        val toolbar = toolbar(
            leftCount = 2,
            components = listOf(label(50, 20), label(50, 20), label(40, 20), label(40, 20), label(40, 20)),
            width = 500,
        )
        fun heightAt(width: Int): Int {
            toolbar.setSize(width, 300)
            return toolbar.layout.preferredLayoutSize(toolbar).height
        }

        // One row while 104 + 12 + 128 = 244 fits, then one, two and three action rows.
        val wide = heightAt(400)
        val wrapped = heightAt(200)
        val deep = heightAt(120)
        assertEquals(20, wide)
        assertTrue(wrapped > wide, "the height must grow at the wrap threshold: $wide -> $wrapped")
        assertTrue(deep > wrapped, "another wrap must add another row: $wrapped -> $deep")

        var previous = 0
        for (width in 500 downTo 100 step 10) {
            val height = heightAt(width)
            assertTrue(
                height >= previous,
                "preferred height must not shrink as the width drops: width=$width height=$height < $previous",
            )
            previous = height
        }
    }

    @Test
    fun `no components overlap at any width`() {
        val components = listOf(
            label(50, 20),
            label(30, 30),
            label(45, 22),
            label(60, 24),
            label(25, 18),
            label(70, 26),
            label(35, 20),
        )
        val toolbar = toolbar(leftCount = 2, components = components, width = 400)

        for (width in 200..1000 step 25) {
            toolbar.setSize(width, 300)
            toolbar.doLayout()
            assertNoOverlaps(components, "width=$width")
        }
    }

    @Test
    fun `left group wider than the toolbar wraps at the left edge`() {
        val left1 = label(60, 20)
        val left2 = label(60, 20)
        val left3 = label(60, 20)
        val action = label(40, 20)
        val components = listOf(left1, left2, left3, action)
        // leftWidth 188 > 130: the left group must wrap into [60, 60] and [60].
        val toolbar = toolbar(leftCount = 3, components = components, width = 130)

        toolbar.doLayout()

        assertEquals(Rectangle(0, 0, 60, 20), left1.bounds)
        assertEquals(Rectangle(64, 0, 60, 20), left2.bounds)
        assertEquals(Rectangle(0, 24, 60, 20), left3.bounds)
        assertEquals(toolbar.insets.left, left1.x)
        assertEquals(toolbar.insets.left, left3.x, "the wrapped left row must stay at the left edge")
        assertTrue(left3.y > left1.y, "the second left row must sit below the first")
        assertNoOverlaps(components, "left wrap")
    }

    @Test
    fun `actions sit below every row of the wrapped left group`() {
        val left1 = label(60, 20)
        val left2 = label(60, 20)
        val left3 = label(60, 20)
        val action1 = label(50, 20)
        val action2 = label(50, 20)
        val components = listOf(left1, left2, left3, action1, action2)
        val toolbar = toolbar(leftCount = 3, components = components, width = 130)

        toolbar.doLayout()

        val leftMaxY = maxOf(left1.y + left1.height, left2.y + left2.height, left3.y + left3.height)
        val actionsMinY = minOf(action1.y, action2.y)
        assertTrue(
            actionsMinY > leftMaxY,
            "wrapped actions must sit below all rows of the left group: " +
                "actions start at y=$actionsMinY, left group ends at y=$leftMaxY",
        )
        assertEquals(Rectangle(0, 48, 50, 20), action1.bounds)
        assertEquals(Rectangle(54, 48, 50, 20), action2.bounds)
        assertNoOverlaps(components, "actions below left wrap")
    }

    @Test
    fun `preferred height grows when the left group wraps`() {
        val toolbar = toolbar(
            leftCount = 2,
            components = listOf(label(80, 20), label(80, 20), label(40, 20)),
            width = 250,
        )
        fun heightAt(width: Int): Int {
            toolbar.setSize(width, 300)
            return toolbar.layout.preferredLayoutSize(toolbar).height
        }

        // 164 + 12 + 40 = 216 fits on one row; at 150 the left group takes two rows.
        val wide = heightAt(250)
        val wrapped = heightAt(150)
        assertEquals(20, wide)
        assertEquals(68, wrapped)
        assertTrue(wrapped > wide, "the height must grow when the left group wraps: $wide -> $wrapped")
    }

    @Test
    fun `no components overlap at any width with a wide left group`() {
        val components = listOf(
            label(120, 20),
            label(90, 22),
            label(70, 18),
            label(45, 20),
            label(60, 24),
            label(25, 18),
            label(70, 26),
            label(35, 20),
        )
        val toolbar = toolbar(leftCount = 3, components = components, width = 400)

        for (width in 200..1000 step 25) {
            toolbar.setSize(width, 300)
            toolbar.doLayout()
            assertNoOverlaps(components, "width=$width")
        }
    }

    @Test
    fun `hidden component of the left group is skipped`() {
        val visibleLeft = label(50, 20)
        val hiddenLeft = label(500, 20)
        val action = label(40, 20)
        val toolbar = toolbar(leftCount = 2, components = listOf(visibleLeft, hiddenLeft, action), width = 130)
        hiddenLeft.isVisible = false

        toolbar.doLayout()

        // 50 + 12 + 40 = 102 still fits: the hidden 500 px component must not force a wrap.
        assertEquals(Rectangle(0, 0, 50, 20), visibleLeft.bounds)
        assertEquals(Rectangle(90, 0, 40, 20), action.bounds)
        assertEquals(visibleLeft.y, action.y, "the hidden component must not change the row")
        assertEquals(0, hiddenLeft.width, "the hidden component must not be laid out")
        assertEquals(0, hiddenLeft.height, "the hidden component must not be laid out")
    }
}
