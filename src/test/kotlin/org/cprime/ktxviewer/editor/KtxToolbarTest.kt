package org.cprime.ktxviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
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
 * tooltips, labeled error-card buttons, and the wrap of the actions below the left group.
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

    fun testNarrowToolbarWrapsActionsBelowLeftGroup() {
        val editor = openEditor()
        try {
            val panel = editor.component as KtxEditorPanel
            val toolbar = panel.components.firstOrNull() as? Container
                ?: error("the editor must start with a toolbar container")
            val mipCombo = toolbar.components.filterIsInstance<JComboBox<*>>().first()
            val zoomOut = toolbar.components.filterIsInstance<JButton>()
                .single { it.icon === AllIcons.General.ZoomOut }

            panel.setSize(JBUI.scale(420), JBUI.scale(600))
            layoutRecursively(panel)
            assertTrue(
                "the narrow toolbar must place the actions below the left group",
                zoomOut.bounds.y >= mipCombo.bounds.y + mipCombo.bounds.height,
            )
            assertFalse(
                "the wrapped action must not overlap the left group: ${zoomOut.bounds} vs ${mipCombo.bounds}",
                Rectangle(zoomOut.bounds).intersects(Rectangle(mipCombo.bounds)),
            )
            // The wrapped row must stay inside the height allocated to the toolbar. The preferred
            // height itself is deterministic here: KtxToolbarLayout estimates the width from the
            // parent panel, which has already been resized.
            val narrowPreferredHeight = toolbar.preferredSize.height
            assertTrue(
                "wrapped zoom-out row must fit inside the toolbar height: ${zoomOut.bounds} vs ${toolbar.height}",
                zoomOut.bounds.y + zoomOut.bounds.height <= toolbar.height,
            )

            panel.setSize(JBUI.scale(1400), JBUI.scale(600))
            layoutRecursively(panel)
            val widePreferredHeight = toolbar.preferredSize.height
            assertTrue(
                "the wrapped toolbar must be taller than the single-row one: $narrowPreferredHeight vs $widePreferredHeight",
                narrowPreferredHeight > widePreferredHeight,
            )
            assertTrue(
                "the wide toolbar must put the actions on the same row as the left group: " +
                    "${zoomOut.bounds} vs ${mipCombo.bounds}",
                zoomOut.bounds.y < mipCombo.bounds.y + mipCombo.bounds.height &&
                    mipCombo.bounds.y < zoomOut.bounds.y + zoomOut.bounds.height,
            )
            assertTrue(
                "the wide toolbar must place the actions to the right of the left group",
                zoomOut.bounds.x >= mipCombo.bounds.x + mipCombo.bounds.width,
            )
        } finally {
            editor.dispose()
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
