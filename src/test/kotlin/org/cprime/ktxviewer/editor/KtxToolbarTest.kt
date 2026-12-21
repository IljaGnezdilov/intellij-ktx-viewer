package org.cprime.ktxviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.ui.KtxToolbarButton
import org.cprime.ktxviewer.ui.KtxToolbarLayout
import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import java.io.File
import java.nio.file.Files
import javax.swing.JButton
import javax.swing.JComboBox

/**
 * The editor toolbar built on [KtxToolbarLayout]: flat square icon buttons with the shared icons and
 * tooltips, labeled error-card buttons, the zoom block in the left group and the wrap of the left
 * group and the actions on a narrow toolbar.
 */
class KtxToolbarTest : BasePlatformTestCase() {

    private lateinit var tempDir: File

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-toolbar-test").toFile()
    }

    override fun tearDown() {
        try {
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun testToolbarAndErrorCardButtonsAreFlatToolbarButtons() {
        val editor = openEditor()
        try {
            val panel = editor.component as KtxEditorPanel
            val toolbar = panel.components.firstOrNull() as? Container
                ?: error("the editor must start with a toolbar container")
            assertTrue(
                "the editor toolbar must use KtxToolbarLayout, found ${toolbar.layout}",
                toolbar.layout is KtxToolbarLayout,
            )

            // Every plain button outside the combo boxes is a flat toolbar button.
            val allButtons = descendants(panel).filterIsInstance<JButton>().filter { !isInsideCombo(it) }.toList()
            assertTrue("the editor must contain toolbar buttons", allButtons.isNotEmpty())
            for (button in allButtons) {
                assertTrue(
                    "every button must be a KtxToolbarButton, found ${button.javaClass.name} '${button.text}'",
                    button is KtxToolbarButton,
                )
            }

            val toolbarButtons = toolbar.components.filterIsInstance<JButton>()
            assertEquals("the editor toolbar must hold six action buttons", 6, toolbarButtons.size)
            for (button in toolbarButtons) {
                assertTrue("the toolbar button must be a KtxToolbarButton", button is KtxToolbarButton)
                assertTrue("the toolbar button must be icon-only: '${button.text}'", button.text.isEmpty())
                assertFalse("the toolbar button must be flat, not filled", button.isContentAreaFilled)
                assertFalse("the toolbar button must be flat, not bordered", button.isBorderPainted)
                val preferred = button.preferredSize
                assertTrue(
                    "the toolbar button must be square: $preferred",
                    preferred.width > 0 && preferred.width == preferred.height,
                )
                assertNotNull("the toolbar button must have a disabled icon", button.disabledIcon)
                assertNotNull("the toolbar button must have a tooltip", button.toolTipText)
                assertEquals(
                    "the tooltip must double as the accessible name",
                    button.toolTipText,
                    button.accessibleContext.accessibleName,
                )
            }

            assertIcon(toolbarButtons, AllIcons.General.ZoomOut, "toolbar.zoomOut")
            assertIcon(toolbarButtons, AllIcons.General.ZoomIn, "toolbar.zoomIn")
            assertIcon(toolbarButtons, AllIcons.General.FitContent, "toolbar.fit")
            assertIcon(toolbarButtons, AllIcons.General.ActualZoom, "toolbar.actual")
            assertIcon(toolbarButtons, AllIcons.General.Export, "toolbar.export")
            assertIcon(toolbarButtons, AllIcons.Actions.Refresh, "toolbar.reload")

            // The error card keeps visible captions with leading icons.
            val errorButtons = allButtons.filter { it !in toolbarButtons }
            assertEquals("the error card must hold two buttons", 2, errorButtons.size)
            val reload = errorButtons.single { it.text == KtxViewerBundle.message("toolbar.reload") }
            assertSame("the reload button must show the refresh icon", AllIcons.Actions.Refresh, reload.icon)
            val openInSystem = errorButtons.single { it.text == KtxViewerBundle.message("toolbar.openInSystem") }
            assertSame(
                "the open-in-system button must show the external link icon",
                AllIcons.Ide.External_link_arrow,
                openInSystem.icon,
            )
        } finally {
            editor.dispose()
        }
    }

    fun testToolbarPlacesZoomBlockInLeftGroupAndPinsActionsRight() {
        val editor = openEditor()
        try {
            val panel = editor.component as KtxEditorPanel
            val toolbar = panel.components.firstOrNull() as? Container
                ?: error("the editor must start with a toolbar container")
            panel.setSize(JBUI.scale(1400), JBUI.scale(600))
            layoutRecursively(panel)

            val buttons = toolbar.components.filterIsInstance<JButton>()
            val zoomIn = buttons.single { it.icon === AllIcons.General.ZoomIn }
            val zoomOut = buttons.single { it.icon === AllIcons.General.ZoomOut }
            val fit = buttons.single { it.icon === AllIcons.General.FitContent }
            val actualSize = buttons.single { it.icon === AllIcons.General.ActualZoom }
            val export = buttons.single { it.icon === AllIcons.General.Export }
            val reload = buttons.single { it.icon === AllIcons.Actions.Refresh }
            val zoomLabel = toolbar.components.filterIsInstance<JBLabel>()
                .single { it.isVisible && it.text.endsWith("%") }

            assertTrue(
                "ZoomIn must sit left of the zoom label: ${zoomIn.bounds} vs ${zoomLabel.bounds}",
                zoomIn.bounds.x + zoomIn.bounds.width <= zoomLabel.bounds.x,
            )
            assertTrue(
                "ZoomOut must sit right of the zoom label: ${zoomLabel.bounds} vs ${zoomOut.bounds}",
                zoomLabel.bounds.x + zoomLabel.bounds.width <= zoomOut.bounds.x,
            )
            assertTrue(
                "Fit must follow ZoomOut: ${zoomOut.bounds} vs ${fit.bounds}",
                zoomOut.bounds.x + zoomOut.bounds.width <= fit.bounds.x,
            )
            assertTrue(
                "1:1 must follow Fit: ${fit.bounds} vs ${actualSize.bounds}",
                fit.bounds.x + fit.bounds.width <= actualSize.bounds.x,
            )
            assertTrue(
                "the whole zoom block must sit left of the Export action: " +
                    "${actualSize.bounds} vs ${export.bounds}",
                actualSize.bounds.x + actualSize.bounds.width < export.bounds.x,
            )
            assertTrue(
                "Export must sit left of Reload: ${export.bounds} vs ${reload.bounds}",
                export.bounds.x + export.bounds.width <= reload.bounds.x,
            )
            assertEquals(
                "the Reload action must end at the right edge of the toolbar",
                toolbar.width - toolbar.insets.right,
                reload.bounds.x + reload.bounds.width,
            )
            assertNoOverlaps(toolbar.components.filter { it.isVisible }.toList(), "wide editor toolbar")
        } finally {
            editor.dispose()
        }
    }

    fun testToolbarUsesCompactDensityAndZoomLabelFitsLongestCaption() {
        val editor = openEditor()
        try {
            val panel = editor.component as KtxEditorPanel
            val toolbar = panel.components.firstOrNull() as? Container
                ?: error("the editor must start with a toolbar container")
            panel.setSize(JBUI.scale(1400), JBUI.scale(600))
            layoutRecursively(panel)

            val buttons = toolbar.components.filterIsInstance<JButton>()
            val zoomIn = buttons.single { it.icon === AllIcons.General.ZoomIn }
            val zoomOut = buttons.single { it.icon === AllIcons.General.ZoomOut }
            val fit = buttons.single { it.icon === AllIcons.General.FitContent }
            val actualSize = buttons.single { it.icon === AllIcons.General.ActualZoom }
            val zoomLabel = toolbar.components.filterIsInstance<JBLabel>()
                .single { it.isVisible && it.text.endsWith("%") }

            // Acceptance feedback: tighter toolbar density, with a hit target that stays usable.
            for (button in listOf(zoomIn, zoomOut, fit, actualSize)) {
                val preferred = button.preferredSize
                assertTrue(
                    "the toolbar button must stay a usable hit target: $preferred",
                    preferred.width >= JBUI.scale(20),
                )
                assertTrue(
                    "the toolbar button must use the compact margin: $preferred",
                    preferred.width <= JBUI.scale(26),
                )
            }
            assertEquals(
                "the zoom label must use the compact fixed width",
                JBUI.scale(44),
                zoomLabel.preferredSize.width,
            )
            val longestText = zoomLabel.getFontMetrics(zoomLabel.font).stringWidth("3200%")
            assertTrue(
                "the zoom label must not clip 3200%: label=${zoomLabel.preferredSize.width}, text=$longestText",
                zoomLabel.preferredSize.width >= longestText + JBUI.scale(2),
            )
            zoomLabel.text = "3200%"
            assertEquals(
                "changing the zoom text must keep the fixed label width",
                JBUI.scale(44),
                zoomLabel.preferredSize.width,
            )
            zoomLabel.text = "100%"

            val gap = JBUI.scale(2)
            assertEquals(
                "ZoomIn and the zoom label must use the compact toolbar gap",
                gap,
                zoomLabel.bounds.x - (zoomIn.bounds.x + zoomIn.bounds.width),
            )
            assertEquals(
                "the zoom label and ZoomOut must use the compact toolbar gap",
                gap,
                zoomOut.bounds.x - (zoomLabel.bounds.x + zoomLabel.bounds.width),
            )
            assertEquals(
                "ZoomOut and Fit must use the compact toolbar gap",
                gap,
                fit.bounds.x - (zoomOut.bounds.x + zoomOut.bounds.width),
            )
            assertEquals(
                "Fit and 1:1 must use the compact toolbar gap",
                gap,
                actualSize.bounds.x - (fit.bounds.x + fit.bounds.width),
            )
        } finally {
            editor.dispose()
        }
    }

    fun testNarrowToolbarWrapsLeftGroupAndActionsBelow() {
        val editor = openEditor()
        try {
            val panel = editor.component as KtxEditorPanel
            val toolbar = panel.components.firstOrNull() as? Container
                ?: error("the editor must start with a toolbar container")
            assertEquals(
                "the editor toolbar must hold 15 left slots and two right-pinned actions",
                17,
                toolbar.componentCount,
            )
            val leftGroup = toolbar.components.take(15).filter { it.isVisible }
            val actions = toolbar.components.drop(15)
            assertEquals("the editor toolbar must keep Export and Reload as actions", 2, actions.size)
            assertSame(actions[0], actions.single { it is JButton && (it as JButton).icon === AllIcons.General.Export })
            assertSame(actions[1], actions.single { it is JButton && (it as JButton).icon === AllIcons.Actions.Refresh })

            panel.setSize(JBUI.scale(420), JBUI.scale(600))
            layoutRecursively(panel)

            val rows = leftGroup.map { it.bounds.y }.distinct()
            assertTrue(
                "the narrow toolbar must wrap the left group over several rows: ${leftGroup.map { it.bounds }}",
                rows.size > 1,
            )
            val leftBottom = leftGroup.maxOf { it.bounds.y + it.bounds.height }
            val actionsTop = actions.minOf { it.bounds.y }
            assertTrue(
                "the actions must sit below every row of the left group: " +
                    "actions start at y=$actionsTop, left group ends at y=$leftBottom",
                actionsTop > leftBottom,
            )
            val visible = toolbar.components.filter { it.isVisible }
            assertNoOverlaps(visible, "narrow editor toolbar")
            for (component in visible) {
                assertTrue(
                    "component must stay inside the toolbar width: ${component.bounds} vs ${toolbar.width}",
                    component.bounds.x >= 0 && component.bounds.x + component.bounds.width <= toolbar.width,
                )
                assertTrue(
                    "component must stay inside the toolbar height: ${component.bounds} vs ${toolbar.height}",
                    component.bounds.y + component.bounds.height <= toolbar.height,
                )
            }
            val narrowPreferredHeight = toolbar.preferredSize.height

            panel.setSize(JBUI.scale(1400), JBUI.scale(600))
            layoutRecursively(panel)
            val widePreferredHeight = toolbar.preferredSize.height
            assertTrue(
                "the wrapped toolbar must be taller than the single-row one: " +
                    "$narrowPreferredHeight vs $widePreferredHeight",
                narrowPreferredHeight > widePreferredHeight,
            )
        } finally {
            editor.dispose()
        }
    }

    private fun assertNoOverlaps(components: List<Component>, label: String) {
        for (i in components.indices) {
            for (j in i + 1 until components.size) {
                val a = components[i].bounds
                val b = components[j].bounds
                assertFalse(
                    "$label: components $i ($a) and $j ($b) overlap",
                    Rectangle(a).intersects(Rectangle(b)),
                )
            }
        }
    }

    private fun openEditor(): KtxFileEditor {
        val file = addFile("toolbar.ktx", TestTextures.rgba8(8, 8, IntArray(8 * 8) { -1 }))
        val editor = KtxFileEditorProvider().createEditor(project, file) as KtxFileEditor
        val panel = editor.component as KtxEditorPanel
        PlatformTestUtil.waitWithEventsDispatching(
            { "background texture decode timed out" },
            { panel.currentImageOrNull() != null },
            20,
        )
        return editor
    }

    private fun assertIcon(buttons: List<JButton>, icon: javax.swing.Icon, messageKey: String) {
        val button = buttons.single { it.icon === icon }
        val label = KtxViewerBundle.message(messageKey)
        assertEquals("the button tooltip must carry $messageKey", label, button.toolTipText)
    }

    private fun isInsideCombo(component: Component): Boolean {
        var parent = component.parent
        while (parent != null) {
            if (parent is JComboBox<*>) return true
            parent = parent.parent
        }
        return false
    }

    private fun layoutRecursively(component: Component) {
        component.doLayout()
        if (component is Container) {
            for (child in component.components) layoutRecursively(child)
        }
    }

    private fun descendants(root: Component): Sequence<Component> = sequence {
        yield(root)
        if (root is Container) {
            for (child in root.components) yieldAll(descendants(child))
        }
    }

    private fun addFile(name: String, bytes: ByteArray): VirtualFile {
        val file = File(tempDir, name)
        file.writeBytes(bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
            ?: error("cannot create $name")
    }
}
