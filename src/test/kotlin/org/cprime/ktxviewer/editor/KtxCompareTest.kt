package org.cprime.ktxviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.ui.ChannelView
import org.cprime.ktxviewer.ui.KtxColorSwatchButton
import org.cprime.ktxviewer.ui.KtxRadioButton
import org.cprime.ktxviewer.ui.KtxToggleButton
import org.cprime.ktxviewer.ui.KtxToolbarButton
import org.cprime.ktxviewer.ui.KtxToolbarLayout
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.Collections
import javax.imageio.ImageIO
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.JToggleButton
import javax.swing.RepaintManager
import javax.swing.SwingUtilities

/**
 * Acceptance tests for texture comparison in its own tab: [KtxDiffFileEditor] / [KtxDiffPanel]
 * over the synthetic [KtxDiffVirtualFile], with the state carried by [KtxDiffEditorState].
 *
 * Contract under test:
 * - A new comparison decodes both sides independently; the status line receives the hover
 *   summaries and pixel values of either side.
 * - Sync views is on by default for a new comparison and a restored `syncViews=false` stays off;
 *   the toolbar toggle drives the real UV sync wiring; the back button invokes the exit callback
 *   and, through the host tab, closes the comparison tab and activates the left texture.
 * - `captureState` / `restoreState` round-trip level, layer, face, slice, channel, scale per side
 *   and `syncViews`; a restore works both before a side has loaded (the `initial` selection) and
 *   after it has loaded (UI + decode, with the saved scale applied when the image is shown).
 * - A broken side shows its own error card while the comparison panel stays alive.
 * - Dispose is safe before/after decode and twice in a row; the panel paints offscreen and the
 *   render is written to `build/reports/render/compare.png`.
 */
class KtxCompareTest : BasePlatformTestCase() {

    private lateinit var tempDir: File
    private val tracked = mutableListOf<Disposable>()

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-viewer-compare-test").toFile()
    }

    override fun tearDown() {
        try {
            // Disposing twice must be safe; tests that dispose explicitly rely on this too.
            tracked.forEach { it.dispose() }
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    // ---------------------------------------------------------------- decoding and status

    fun testDecodesBothSidesInDiffTab() {
        val leftPixels = gradient(8, 8)
        val rightPixels = gradient(16, 4)
        val fixture = openReadyDiff()

        val left = fixture.panel.leftImageOrNull()!!
        assertEquals("the left side must show base.ktx", 8, left.width)
        assertEquals("the left side must show base.ktx", 8, left.height)
        assertTrue("the left pixels must match base.ktx", left.pixels.contentEquals(leftPixels))

        val right = fixture.panel.rightImageOrNull()!!
        assertEquals("the right side must show two.KTX2", 16, right.width)
        assertEquals("the right side must show two.KTX2", 4, right.height)
        assertTrue("the right pixels must match two.KTX2", right.pixels.contentEquals(rightPixels))

        assertEquals("the editor must expose the diff editor state",
            KtxDiffEditorState::class, fixture.editor.getState(FileEditorStateLevel.FULL)::class)

        val statusLabel = (fixture.editor.component.layout as BorderLayout)
            .getLayoutComponent(BorderLayout.SOUTH) as JBLabel

        fixture.panel.leftCanvas().onPixelHovered?.invoke(-1, -1, 0)
        val summary = KtxViewerBundle.message("size.format", left.width, left.height) + "  " +
            KtxViewerBundle.message(if (left.isOpaque) "status.opaque" else "status.alpha")
        assertEquals(
            "leaving the left canvas must show the left side summary in the status line",
            KtxViewerBundle.message(
                "status.sideSummary",
                KtxViewerBundle.message("compare.sideA"),
                summary,
            ),
            statusLabel.text,
        )

        val argb = rightPixels[2 * 16 + 1]
        fixture.panel.rightCanvas().onPixelHovered?.invoke(1, 2, argb)
        assertEquals(
            "hovering a right-side texel must show its pixel values in the status line",
            KtxViewerBundle.message(
                "status.pixelSide",
                KtxViewerBundle.message("compare.sideB"),
                1,
                2,
                (argb ushr 16) and 0xFF,
                (argb ushr 8) and 0xFF,
                argb and 0xFF,
                (argb ushr 24) and 0xFF,
            ),
            statusLabel.text,
        )
    }

    // ---------------------------------------------------------------- sync defaults

    fun testSyncDefaultsOnForNewComparison() {
        val state = KtxDiffEditorState()
        assertTrue("a new comparison state must default to sync on", state.syncViews)

        val fixture = openReadyDiff()
        assertTrue("a new comparison must have sync enabled", fixture.panel.isSyncEnabled())
        val (toggle, _) = diffToolbarControls(fixture.panel)
        assertTrue("the sync toggle must start selected", toggle.isSelected)
    }

    fun testRestoredSyncOffStaysOff() {
        val fixture = openReadyDiff()
        fixture.editor.setState(KtxDiffEditorState(syncViews = false))
        assertFalse("a restored syncViews=false must keep sync off", fixture.panel.isSyncEnabled())
        val (toggle, _) = diffToolbarControls(fixture.panel)
        assertFalse("the sync toggle must reflect the restored off state", toggle.isSelected)
    }

    fun testDiffToolbarToggleDrivesSyncAndBackInvokesExit() {
        val fixture = openReadyDiff()
        val panel = fixture.panel
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(5)

        var exited = false
        panel.onExit = { exited = true }

        val (toggle, back) = diffToolbarControls(panel)
        assertTrue("sync must start enabled", panel.isSyncEnabled())
        assertTrue("the sync toggle must start selected", toggle.isSelected)

        toggle.doClick()
        assertFalse("clicking the sync toggle must disable sync", panel.isSyncEnabled())
        assertFalse("the toggle must reflect the disabled state", toggle.isSelected)

        val rightBefore = panel.rightCanvas().uvView()!!
        panel.leftCanvas().zoomIn()
        val rightAfterOff = panel.rightCanvas().uvView()!!
        assertEquals("the right view must not move while sync is off", rightBefore.centerU, rightAfterOff.centerU, 1e-6)
        assertEquals("the right view must not move while sync is off", rightBefore.centerV, rightAfterOff.centerV, 1e-6)
        assertEquals("the right view must not move while sync is off", rightBefore.spanU, rightAfterOff.spanU, 1e-6)

        toggle.doClick()
        assertTrue("a second click must re-enable sync", panel.isSyncEnabled())
        assertTrue("the toggle must reflect the enabled state", toggle.isSelected)

        // The control must drive the real sync wiring, not just flip a flag.
        panel.leftCanvas().zoomIn()
        val leftView = panel.leftCanvas().uvView()!!
        val rightView = panel.rightCanvas().uvView()!!
        assertEquals("with sync on, zooming the left side must move the right one",
            leftView.centerU, rightView.centerU, 1e-6)
        assertEquals("with sync on, zooming the left side must move the right one",
            leftView.centerV, rightView.centerV, 1e-6)
        assertEquals("with sync on, zooming the left side must move the right one",
            leftView.spanU, rightView.spanU, 1e-6)

        back.doClick()
        assertTrue("the back button must invoke the exit callback", exited)
    }

    fun testPanelWithoutBackButtonKeepsSyncAndHidesExitButton() {
        // The VCS diff tool embeds the panel with showBackButton = false: the Single view button
        // (compare.back) must not exist in the diff context, while the sync icon toggle keeps
        // driving the real UV wiring.
        val left = addFile("no-back-left.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = addFile("no-back-right.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val panel = KtxDiffPanel(project, left, right, KtxDiffEditorState(), showBackButton = false)
        tracked += panel
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(5)

        val topToolbar = topToolbarOf(panel)
            ?: error("the no-back panel must still create a top toolbar for the mode controls")
        assertTrue(
            "the no-back panel must start with its top toolbar",
            panel.components.firstOrNull() === topToolbar,
        )
        assertTrue(
            "the no-back panel must not create the Single view button",
            descendants(panel).none { it is JButton && it.icon === AllIcons.Actions.Back },
        )
        assertEquals(
            "the no-back top toolbar must hold only the seven mode controls",
            7,
            topToolbar.componentCount,
        )
        val rightToolbar = sideToolbarOf(sidePanelsOf(panel).first { it.canvas === panel.rightCanvas() })
        val toggles = rightToolbar.components.filterIsInstance<KtxToggleButton>()
        assertEquals("the right side toolbar must hold the sync toggle", 1, toggles.size)
        val swatch = topToolbar.components.filterIsInstance<KtxColorSwatchButton>().single()
        assertEquals(
            "the match colour swatch must be a flat KtxColorSwatchButton",
            KtxColorSwatchButton::class.java,
            swatch.javaClass,
        )
        assertTrue("the swatch must be icon-only", swatch.text.isEmpty())
        assertFalse("the swatch must start hidden in NORMAL mode", swatch.isVisible)
        assertEquals(
            "the swatch tooltip must carry the compare.matchColor.tooltip label",
            KtxViewerBundle.message("compare.matchColor.tooltip"),
            swatch.toolTipText,
        )
        assertEquals(
            "the swatch accessible name must carry the compare.matchColor label",
            KtxViewerBundle.message("compare.matchColor"),
            swatch.accessibleContext.accessibleName,
        )
        val subtractControls = topToolbar.components.filterIsInstance<KtxToggleButton>()
        assertEquals("the top toolbar must hold the subtract toggle", 1, subtractControls.size)
        assertSame(
            "the subtract toggle must show the Diff icon",
            AllIcons.Actions.Diff,
            subtractControls.single().icon,
        )
        assertTrue("the subtract toggle must be visible in NORMAL", subtractControls.single().isVisible)
        val radios = topToolbar.components.filterIsInstance<KtxRadioButton>()
        assertEquals("the top toolbar must hold the three stage radios", 3, radios.size)
        assertTrue("the stage radios must start hidden in NORMAL mode", radios.none { it.isVisible })
        val toggle = toggles.single { it.icon === AllIcons.Diff.ArrowLeftRight }
        assertEquals(
            "the toggle tooltip must carry the compare.sync.tooltip label",
            KtxViewerBundle.message("compare.sync.tooltip"),
            toggle.toolTipText,
        )
        assertEquals(
            "the toggle accessible name must carry the compare.sync label",
            KtxViewerBundle.message("compare.sync"),
            toggle.accessibleContext.accessibleName,
        )
        assertTrue("the toggle must be icon-only", toggle.text.isEmpty())
        assertSame(
            "the toggle must show the sync icon",
            AllIcons.Diff.ArrowLeftRight,
            toggle.icon,
        )
        assertTrue("sync must start enabled", panel.isSyncEnabled())
        assertTrue("the sync toggle must start selected", toggle.isSelected)

        // Real clicks drive the sync wiring, not a property set.
        assertNotNull("the left canvas must have a UV view after layout", panel.leftCanvas().uvView())
        panel.leftCanvas().zoomIn()
        val leftView = panel.leftCanvas().uvView()!!
        val rightView = panel.rightCanvas().uvView()!!
        assertEquals("with sync on, zooming the left side must move the right one",
            leftView.centerU, rightView.centerU, 1e-6)
        assertEquals("with sync on, zooming the left side must move the right one",
            leftView.centerV, rightView.centerV, 1e-6)
        assertEquals("with sync on, zooming the left side must move the right one",
            leftView.spanU, rightView.spanU, 1e-6)

        toggle.doClick()
        assertFalse("clicking the sync toggle must disable sync", panel.isSyncEnabled())
        assertFalse("the toggle must reflect the disabled state", toggle.isSelected)

        val rightBefore = panel.rightCanvas().uvView()!!
        panel.leftCanvas().zoomIn()
        val rightAfter = panel.rightCanvas().uvView()!!
        assertEquals("the right view must not move while sync is off", rightBefore.centerU, rightAfter.centerU, 1e-6)
        assertEquals("the right view must not move while sync is off", rightBefore.centerV, rightAfter.centerV, 1e-6)
        assertEquals("the right view must not move while sync is off", rightBefore.spanU, rightAfter.spanU, 1e-6)

        toggle.doClick()
        assertTrue("a second click must re-enable sync", panel.isSyncEnabled())
        assertTrue("the toggle must reflect the enabled state", toggle.isSelected)
    }

    fun testBackButtonClosesDiffTabAndOpensLeftTexture() {
        val left = addFile("anchor.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = addFile("other.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val diffFile = KtxDiffVirtualFile(left, right)
        val manager = FileEditorManager.getInstance(project)
        // The test editor manager looks the provider up from the file's user data instead of the
        // FileEditorProvider extension point.
        diffFile.putUserData(FileEditorProvider.KEY, KtxDiffFileEditorProvider())
        left.putUserData(FileEditorProvider.KEY, KtxFileEditorProvider())

        OpenFileDescriptor(project, diffFile).navigate(true)
        val editors = manager.getEditors(diffFile)
        assertEquals("the diff file must open exactly one editor", 1, editors.size)
        val editor = editors.single() as KtxDiffFileEditor
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)

        val (_, back) = diffToolbarControls(panel)
        back.doClick()

        PlatformTestUtil.waitWithEventsDispatching(
            { "the back button must close the comparison tab and open the left texture" },
            { manager.getEditors(diffFile).isEmpty() && manager.getEditors(left).isNotEmpty() },
            20,
        )
        assertEquals("the comparison tab must be closed", 0, manager.getEditors(diffFile).size)
        assertTrue("the left texture tab must be open", manager.getEditors(left).isNotEmpty())
        manager.closeFile(left)
    }

    // ---------------------------------------------------------------- UV sync in the new panel

    fun testUvSyncKeepsBothSidesInView() {
        val fixture = openReadyDiff()
        val panel = fixture.panel
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(10)

        assertTrue("sync must be enabled by default", panel.isSyncEnabled())
        assertNotNull("the left canvas must have a UV view after layout", panel.leftCanvas().uvView())
        assertNotNull("the right canvas must have a UV view after layout", panel.rightCanvas().uvView())

        panel.leftCanvas().zoomIn()
        val leftView = panel.leftCanvas().uvView()!!
        val rightView = panel.rightCanvas().uvView()!!
        assertEquals("centerU must stay in sync", leftView.centerU, rightView.centerU, 1e-6)
        assertEquals("centerV must stay in sync", leftView.centerV, rightView.centerV, 1e-6)
        assertEquals("spanU must stay in sync", leftView.spanU, rightView.spanU, 1e-6)

        // One UV span over two different image widths: both sides must show the same number of
        // pixels across the viewport, i.e. the canvas scale ratio mirrors the image width ratio.
        val leftImage = panel.leftImageOrNull()!!
        val rightImage = panel.rightImageOrNull()!!
        val expectedRatio =
            (panel.leftCanvas().width.toDouble() * rightImage.width) /
                (panel.rightCanvas().width.toDouble() * leftImage.width)
        val actualRatio = panel.leftCanvas().currentScale / panel.rightCanvas().currentScale
        assertEquals(
            "with sync on, the canvas scales must mirror the image sizes",
            expectedRatio,
            actualRatio,
            1e-6,
        )

        panel.setSyncEnabled(false)
        assertFalse("sync must be disabled", panel.isSyncEnabled())
        val rightBefore = panel.rightCanvas().uvView()!!
        panel.leftCanvas().zoomIn()
        val rightAfter = panel.rightCanvas().uvView()!!
        assertEquals("the right view must not move after sync is off", rightBefore.centerU, rightAfter.centerU, 1e-6)
        assertEquals("the right view must not move after sync is off", rightBefore.centerV, rightAfter.centerV, 1e-6)
        assertEquals("the right view must not move after sync is off", rightBefore.spanU, rightAfter.spanU, 1e-6)
    }

    fun testMipChangeOnOneSideKeepsBothSidesInView() {
        // Regression (defect A): changing the mip level on one side replaces its image silently
        // (showImage/replaceImage never fire onViewChanged), so the panel's one-shot initial sync
        // never re-runs and the two uvViews drift apart. With sync views on (the default), a mip
        // change on one side must keep both sides' UV views aligned.
        val leftFile = addFile("mip-left.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val rightFile = addFile("two.KTX2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val editor = createDiffEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(10)

        assertTrue("sync must be enabled by default", panel.isSyncEnabled())
        assertNotNull("the left canvas must have a UV view after layout", panel.leftCanvas().uvView())
        assertNotNull("the right canvas must have a UV view after layout", panel.rightCanvas().uvView())
        val leftBefore = panel.leftCanvas().uvView()!!
        val rightBefore = panel.rightCanvas().uvView()!!
        assertEquals("centerU must be in sync before the mip change", leftBefore.centerU, rightBefore.centerU, 1e-6)
        assertEquals("centerV must be in sync before the mip change", leftBefore.centerV, rightBefore.centerV, 1e-6)
        assertEquals("spanU must be in sync before the mip change", leftBefore.spanU, rightBefore.spanU, 1e-6)

        // The real user path: the left side's mip combo, then the deferred decode of the new level.
        val sides = sidePanelsOf(panel)
        assertEquals("the diff panel must contain exactly two sides", 2, sides.size)
        val leftSide = sides.first { it.canvas === panel.leftCanvas() }
        val mip = comboOf(leftSide) { it.itemCount > 0 && it.getItemAt(0) !is Int && it.getItemAt(0) !is ChannelView }
        assertTrue("the fixture must expose at least two mip levels", mip.itemCount >= 2)
        mip.selectedIndex = 1
        awaitCondition("the left side must finish decoding mip level 1") { panel.leftImageOrNull()?.width == 4 }

        val left = panel.leftCanvas().uvView()
        val right = panel.rightCanvas().uvView()
        assertNotNull("the left canvas must keep a UV view after the mip change", left)
        assertNotNull("the right canvas must keep a UV view after the mip change", right)
        assertEquals(
            "centerU must stay in sync after the left mip change",
            left!!.centerU,
            right!!.centerU,
            1e-6,
        )
        assertEquals(
            "centerV must stay in sync after the left mip change",
            left.centerV,
            right.centerV,
            1e-6,
        )
        assertEquals(
            "spanU must stay in sync after the left mip change",
            left.spanU,
            right.spanU,
            1e-6,
        )
    }

    fun testMipChangeOnOneSideDoesNotSyncWhenSyncOff() {
        // Guard: with sync views off, a mip change on one side must leave the other side's view
        // untouched; the sides are free to drift apart. (Regression guard, not red.)
        val leftFile = addFile("mip-left.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val rightFile = addFile("two.KTX2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val editor = createDiffEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(10)

        panel.setSyncEnabled(false)
        assertFalse("sync must be disabled", panel.isSyncEnabled())
        assertNotNull("the left canvas must have a UV view after layout", panel.leftCanvas().uvView())
        assertNotNull("the right canvas must have a UV view after layout", panel.rightCanvas().uvView())

        val sides = sidePanelsOf(panel)
        val leftSide = sides.first { it.canvas === panel.leftCanvas() }
        val mip = comboOf(leftSide) { it.itemCount > 0 && it.getItemAt(0) !is Int && it.getItemAt(0) !is ChannelView }
        assertTrue("the fixture must expose at least two mip levels", mip.itemCount >= 2)
        val rightBefore = panel.rightCanvas().uvView()!!
        mip.selectedIndex = 1
        awaitCondition("the left side must finish decoding mip level 1") { panel.leftImageOrNull()?.width == 4 }

        val rightAfter = panel.rightCanvas().uvView()!!
        assertEquals("the right view must not move while sync is off", rightBefore.centerU, rightAfter.centerU, 1e-6)
        assertEquals("the right view must not move while sync is off", rightBefore.centerV, rightAfter.centerV, 1e-6)
        assertEquals("the right view must not move while sync is off", rightBefore.spanU, rightAfter.spanU, 1e-6)
    }

    // ---------------------------------------------------------------- state round-trip

    fun testStateRoundTripPerSideWithSyncOff() {
        val leftFile = addFile("mipped.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val rightFile = addFile("two.KTX2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val editor = createDiffEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        panel.setSyncEnabled(false)

        val sides = sidePanelsOf(panel)
        assertEquals("the diff panel must contain exactly two sides", 2, sides.size)
        val leftSide = sides.first { it.canvas === panel.leftCanvas() }
        val rightSide = sides.first { it.canvas === panel.rightCanvas() }

        val mip = comboOf(leftSide) { it.itemCount > 0 && it.getItemAt(0) !is Int && it.getItemAt(0) !is ChannelView }
        assertTrue("the fixture must expose at least two mip levels", mip.itemCount >= 2)
        mip.selectedIndex = 1
        awaitCondition("the left side must finish decoding mip level 1") { panel.leftImageOrNull()?.width == 4 }

        @Suppress("UNCHECKED_CAST")
        val leftChannel = comboOf(leftSide) { it.itemCount > 0 && it.getItemAt(0) is ChannelView } as JComboBox<ChannelView>
        leftChannel.selectedItem = ChannelView.GREEN

        @Suppress("UNCHECKED_CAST")
        val rightChannel = comboOf(rightSide) { it.itemCount > 0 && it.getItemAt(0) is ChannelView } as JComboBox<ChannelView>
        rightChannel.selectedItem = ChannelView.BLUE

        // The right-side zoom only sticks after the canvas has real bounds.
        panel.rightCanvas().zoomIn()
        assertTrue("the right canvas must report a real scale after the zoom", panel.rightCanvas().currentScale > 1.0)

        val captured = panel.captureState()
        assertEquals("the left side must sit on mip level 1", 1, captured.left.level)
        assertEquals("the left side must use the GREEN channel", "GREEN", captured.left.channel)
        assertEquals("the right side must use the BLUE channel", "BLUE", captured.right.channel)
        assertTrue("the two sides must have been captured with different scales",
            captured.left.scale != captured.right.scale)
        assertFalse("the captured state must record syncViews=false", captured.syncViews)

        // A fresh editor: wait for both sides to load, then restore the state.
        val editor2 = createDiffEditor(leftFile, rightFile)
        val panel2 = editor2.panelOrNull()!!
        awaitBothSides(panel2)
        panel2.setSize(1400, 800)
        layoutRecursively(panel2)
        editor2.setState(captured)
        awaitCondition("the restored left side must decode mip level 1") {
            panel2.leftImageOrNull()?.width == 4
        }

        assertEquals("the restored left side must show mip level 1", 4, panel2.leftImageOrNull()!!.height)
        assertEquals("the restored right side must show the single-level texture", 16, panel2.rightImageOrNull()!!.width)
        assertFalse("the restored syncViews=false must keep sync off", panel2.isSyncEnabled())
        val (toggle, _) = diffToolbarControls(panel2)
        assertFalse("the restored toggle must stay unselected", toggle.isSelected)

        layoutRecursively(panel2)
        val recaptured = panel2.captureState()
        assertEquals("left level must round-trip", captured.left.level, recaptured.left.level)
        assertEquals("left layer must round-trip", captured.left.layer, recaptured.left.layer)
        assertEquals("left face must round-trip", captured.left.face, recaptured.left.face)
        assertEquals("left slice must round-trip", captured.left.slice, recaptured.left.slice)
        assertEquals("left channel must round-trip", captured.left.channel, recaptured.left.channel)
        assertEquals("left scale must round-trip", captured.left.scale, recaptured.left.scale, 1e-6)
        assertEquals("right level must round-trip", captured.right.level, recaptured.right.level)
        assertEquals("right channel must round-trip", captured.right.channel, recaptured.right.channel)
        assertEquals("right scale must round-trip", captured.right.scale, recaptured.right.scale, 1e-6)
        assertEquals("syncViews must round-trip", captured.syncViews, recaptured.syncViews)
    }

    fun testStateRoundTripLayerFaceSlice() {
        // Two layers x six faces x two slices of 4x4 solid-colour tiles, every image a unique
        // colour, so a selection present in KtxDiffEditorState can be verified down to the texels.
        val leftFile = addFile(
            "multi-left.ktx2",
            TestTextures.zstdKtx2Multi(4, 4, multiImages(24, 0), layers = 2, faces = 6, slices = 2),
        )
        val rightFile = addFile(
            "multi-right.ktx2",
            TestTextures.zstdKtx2Multi(4, 4, multiImages(24, 24), layers = 2, faces = 6, slices = 2),
        )
        val editor = createDiffEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)

        val sides = sidePanelsOf(panel)
        assertEquals("the diff panel must contain exactly two sides", 2, sides.size)
        val leftSide = sides.first { it.canvas === panel.leftCanvas() }
        val rightSide = sides.first { it.canvas === panel.rightCanvas() }

        val intCombos = intCombosOf(leftSide)
        assertEquals("the side must expose layer, face and slice combos", 3, intCombos.size)
        val (layerCombo, faceCombo, sliceCombo) = intCombos
        assertTrue("layers>1 must reveal the layer combo", layerCombo.isVisible)
        assertTrue("faces>1 must reveal the face combo", faceCombo.isVisible)
        assertTrue("slices>1 must reveal the slice combo", sliceCombo.isVisible)
        assertEquals("the layer combo must list every layer", 2, layerCombo.itemCount)
        assertEquals("the face combo must list every face", 6, faceCombo.itemCount)
        assertEquals("the slice combo must list every slice", 2, sliceCombo.itemCount)

        // Left side: layer 1, face 5, slice 1 (image index (1*6+5)*2+1 = 23).
        layerCombo.selectedIndex = 1
        faceCombo.selectedIndex = 5
        sliceCombo.selectedIndex = 1
        awaitCondition("the left side must decode layer1/face5/slice1") {
            leftSide.currentImageOrNull()?.pixels?.all { p -> p == tileColor(23) } == true
        }

        // Right side: layer 1, face 3, slice 0 (image index (1*6+3)*2+0 = 18, colour offset 24).
        val rightCombos = intCombosOf(rightSide)
        assertEquals("the right side must expose layer, face and slice combos", 3, rightCombos.size)
        rightCombos[0].selectedIndex = 1
        rightCombos[1].selectedIndex = 3
        rightCombos[2].selectedIndex = 0
        awaitCondition("the right side must decode layer1/face3/slice0") {
            rightSide.currentImageOrNull()?.pixels?.all { p -> p == tileColor(42) } == true
        }

        val captured = panel.captureState()
        assertEquals("the state must carry a non-zero left layer", 1, captured.left.layer)
        assertEquals("the state must carry a non-zero left face", 5, captured.left.face)
        assertEquals("the state must carry a non-zero left slice", 1, captured.left.slice)
        assertEquals("the state must carry a non-zero right layer", 1, captured.right.layer)
        assertEquals("the state must carry a non-zero right face", 3, captured.right.face)
        assertEquals("the state must carry a zero right slice", 0, captured.right.slice)

        val editor2 = createDiffEditor(leftFile, rightFile)
        val panel2 = editor2.panelOrNull()!!
        awaitBothSides(panel2)
        editor2.setState(captured)
        awaitCondition("the restored sides must decode the saved tiles") {
            panel2.leftImageOrNull()?.pixels?.all { p -> p == tileColor(23) } == true &&
                panel2.rightImageOrNull()?.pixels?.all { p -> p == tileColor(42) } == true
        }

        val sides2 = sidePanelsOf(panel2)
        assertEquals("the restored diff panel must contain exactly two sides", 2, sides2.size)
        val left2 = sides2.first { it.canvas === panel2.leftCanvas() }
        val right2 = sides2.first { it.canvas === panel2.rightCanvas() }
        assertEquals("the restored left layer must round-trip", 1, left2.captureSide().layer)
        assertEquals("the restored left face must round-trip", 5, left2.captureSide().face)
        assertEquals("the restored left slice must round-trip", 1, left2.captureSide().slice)
        assertEquals("the restored right layer must round-trip", 1, right2.captureSide().layer)
        assertEquals("the restored right face must round-trip", 3, right2.captureSide().face)
        assertEquals("the restored right slice must round-trip", 0, right2.captureSide().slice)

        val recaptured = panel2.captureState()
        assertEquals("left layer must round-trip", captured.left.layer, recaptured.left.layer)
        assertEquals("left face must round-trip", captured.left.face, recaptured.left.face)
        assertEquals("left slice must round-trip", captured.left.slice, recaptured.left.slice)
        assertEquals("right layer must round-trip", captured.right.layer, recaptured.right.layer)
        assertEquals("right face must round-trip", captured.right.face, recaptured.right.face)
        assertEquals("right slice must round-trip", captured.right.slice, recaptured.right.slice)
    }

    fun testRestoreBeforeLoadAppliesSelectionAndScale() {
        val leftFile = addFile("mipped.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val rightFile = addFile("two.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val state = KtxDiffEditorState(
            left = SideSelection(level = 1, channel = "GREEN", scale = 2.0),
            right = SideSelection(channel = "BLUE", scale = 3.0),
            syncViews = false,
        )
        // Constructing the panel with a state passes it to the sides as their initial selection,
        // i.e. before either side has loaded its texture.
        val panel = KtxDiffPanel(project, leftFile, rightFile, state)
        tracked += panel
        awaitBothSides(panel)

        assertEquals("level 1 of the left fixture must be decoded", 4, panel.leftImageOrNull()!!.width)
        assertEquals("level 1 of the left fixture must be 4x4", 4, panel.leftImageOrNull()!!.height)
        assertEquals("the right side must show the single-level texture", 16, panel.rightImageOrNull()!!.width)
        val sides = sidePanelsOf(panel)
        val leftSide = sides.first { it.canvas === panel.leftCanvas() }
        val rightSide = sides.first { it.canvas === panel.rightCanvas() }
        assertEquals("the pre-load left channel must be applied", "GREEN", leftSide.captureSide().channel)
        assertEquals("the pre-load right channel must be applied", "BLUE", rightSide.captureSide().channel)
        assertFalse("the constructed panel must start with sync off", panel.isSyncEnabled())

        panel.setSize(1400, 800)
        layoutRecursively(panel)
        assertEquals("the pre-load left scale must be applied", 2.0, panel.leftCanvas().currentScale, 1e-9)
        assertEquals("the pre-load right scale must be applied", 3.0, panel.rightCanvas().currentScale, 1e-9)
    }

    fun testApplySelectionBeforeStartIsAppliedOnLoad() {
        val file = addFile("mipped.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val side = KtxDiffSidePanel(project, file)
        tracked += side
        // Before start() the texture is not loaded yet: applySelection must record `initial`.
        side.applySelection(SideSelection(level = 1, channel = "GREEN", scale = 2.0))
        side.start()
        awaitCondition("the side must load its texture") { side.currentImageOrNull() != null }

        assertEquals("the recorded level must be decoded", 4, side.currentImageOrNull()!!.width)
        assertEquals("the recorded channel must be applied", "GREEN", side.captureSide().channel)
        side.setSize(400, 300)
        layoutRecursively(side)
        assertEquals("the recorded scale must be applied", 2.0, side.canvas.currentScale, 1e-9)
    }

    fun testRestoreAfterLoadUpdatesUiAndPendingScale() {
        val leftFile = addFile("mipped.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val rightFile = addFile("two.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val editor = createDiffEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)

        // Restoring after both sides have loaded pushes the selection into the combos and decodes;
        // the saved scales wait in `pendingScale` until the decoded image is shown.
        val target = KtxDiffEditorState(
            left = SideSelection(level = 1, channel = "GREEN", scale = 2.5),
            right = SideSelection(channel = "BLUE", scale = 3.5),
            syncViews = false,
        )
        editor.setState(target)
        awaitCondition("the restored left level must decode") { panel.leftImageOrNull()?.width == 4 }

        assertEquals("the pending left scale must be applied after the decode",
            2.5, panel.leftCanvas().currentScale, 1e-9)
        assertEquals("the pending right scale must be applied after the decode",
            3.5, panel.rightCanvas().currentScale, 1e-9)
        val captured = panel.captureState()
        assertEquals("the restored left level must be captured", 1, captured.left.level)
        assertEquals("the restored left channel must be captured", "GREEN", captured.left.channel)
        assertEquals("the restored left scale must be captured", 2.5, captured.left.scale, 1e-9)
        assertEquals("the restored right channel must be captured", "BLUE", captured.right.channel)
        assertEquals("the restored right scale must be captured", 3.5, captured.right.scale, 1e-9)
        assertFalse("the restored syncViews=false must be captured", captured.syncViews)
    }

    fun testRestoreWithSyncEnabledStartsViewsAligned() {
        val fixture = openReadyDiff()
        val panel = fixture.panel
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(10)
        panel.leftCanvas().zoomIn()
        val captured = panel.captureState()
        assertTrue("the capture must record syncViews=true", captured.syncViews)

        val editor2 = createDiffEditor(fixture.leftFile, fixture.rightFile)
        val panel2 = editor2.panelOrNull()!!
        awaitBothSides(panel2)
        panel2.setSize(1400, 800)
        layoutRecursively(panel2)
        editor2.setState(captured)
        assertTrue("the restored compare must keep sync enabled", panel2.isSyncEnabled())
        val (toggle, _) = diffToolbarControls(panel2)
        assertTrue("the restored toggle must stay selected", toggle.isSelected)
        spinEventQueue(10)

        val leftView = panel2.leftCanvas().uvView()
        val rightView = panel2.rightCanvas().uvView()
        assertNotNull("the left canvas must have real bounds after layout", leftView)
        assertNotNull("the right canvas must have real bounds after layout", rightView)
        assertEquals("centerU must match after a sync-enabled restore", leftView!!.centerU, rightView!!.centerU, 1e-6)
        assertEquals("centerV must match after a sync-enabled restore", leftView.centerV, rightView.centerV, 1e-6)
        assertEquals("spanU must match after a sync-enabled restore", leftView.spanU, rightView.spanU, 1e-6)
    }

    // ---------------------------------------------------------------- side toolbar

    fun testSideToolbarButtonsAreIdeaStyled() {
        val fixture = openReadyDiff()
        val panel = fixture.panel
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(5)

        val leftSide = sidePanelsOf(panel).first { it.canvas === panel.leftCanvas() }
        val sideToolbar = leftSide.components.firstOrNull() as? Container
            ?: error("the side panel must start with a toolbar container")
        assertTrue(
            "the side toolbar must use KtxToolbarLayout, found ${sideToolbar.layout}",
            sideToolbar.layout is KtxToolbarLayout,
        )

        // Every plain button of the side is a flat toolbar button; combos are JComboBox. The side
        // toolbar no longer hosts the mode controls (they live in the panel's top toolbar), so
        // the four zoom buttons are its only buttons.
        val buttons = sideToolbarButtons(leftSide)
        assertTrue("the side must contain toolbar buttons", buttons.isNotEmpty())
        for (button in buttons) {
            assertTrue(
                "every side button must be a KtxToolbarButton, found ${button.javaClass.name} '${button.text}'",
                button is KtxToolbarButton,
            )
        }
        val visibleButtons = buttons.filter { it.isVisible }
        assertEquals("the side toolbar must show the four zoom buttons in NORMAL", 4, visibleButtons.size)
        assertTrue(
            "the side toolbar must not host the mode controls",
            descendants(leftSide).none { it is KtxRadioButton || it is KtxColorSwatchButton },
        )

        for (button in visibleButtons) {
            assertTrue("the side button must be icon-only: '${button.text}'", button.text.isEmpty())
            assertFalse("the side button must be flat, not filled", button.isContentAreaFilled)
            assertFalse("the side button must be flat, not bordered", button.isBorderPainted)
            val preferred = button.preferredSize
            assertTrue(
                "the side button must be square: $preferred",
                preferred.width > 0 && preferred.width == preferred.height,
            )
            assertTrue(
                "the side button must stay a usable hit target: $preferred",
                preferred.width >= JBUI.scale(20),
            )
            assertTrue(
                "the side button must use the compact margin: $preferred",
                preferred.width <= JBUI.scale(26),
            )
            assertNotNull("the side button must have a tooltip", button.toolTipText)
            assertEquals(
                "the tooltip must double as the accessible name",
                button.toolTipText,
                button.accessibleContext.accessibleName,
            )
        }

        assertSideIcon(visibleButtons, AllIcons.General.ZoomOut, "toolbar.zoomOut")
        assertSideIcon(visibleButtons, AllIcons.General.ZoomIn, "toolbar.zoomIn")
        assertSideIcon(visibleButtons, AllIcons.General.FitContent, "toolbar.fit")
        assertSideIcon(visibleButtons, AllIcons.General.ActualZoom, "toolbar.actual")

        // The zoom block sits in the left group after the channel combo, in the order
        // ZoomIn, zoom label, ZoomOut, Fit, 1:1.
        val zoomIn = visibleButtons.single { it.icon === AllIcons.General.ZoomIn }
        val zoomOut = visibleButtons.single { it.icon === AllIcons.General.ZoomOut }
        val fit = visibleButtons.single { it.icon === AllIcons.General.FitContent }
        val actualSize = visibleButtons.single { it.icon === AllIcons.General.ActualZoom }
        val channelCombo = sideToolbar.components.filterIsInstance<JComboBox<*>>().last { it.isVisible }
        val zoomLabel = sideToolbar.components.filterIsInstance<JBLabel>()
            .single { it.isVisible && it.text.endsWith("%") }
        assertEquals(
            "the side zoom label must use the compact fixed width",
            JBUI.scale(44),
            zoomLabel.preferredSize.width,
        )
        val longestZoomText = zoomLabel.getFontMetrics(zoomLabel.font).stringWidth("3200%")
        assertTrue(
            "the side zoom label must not clip 3200%: " +
                "label=${zoomLabel.preferredSize.width}, text=$longestZoomText",
            zoomLabel.preferredSize.width >= longestZoomText + JBUI.scale(2),
        )
        assertTrue(
            "the zoom block must follow the channel combo: ${channelCombo.bounds} vs ${zoomIn.bounds}",
            channelCombo.bounds.x + channelCombo.bounds.width <= zoomIn.bounds.x,
        )
        assertTrue(
            "ZoomIn must sit left of the zoom label: ${zoomIn.bounds} vs ${zoomLabel.bounds}",
            zoomIn.bounds.x + zoomIn.bounds.width <= zoomLabel.bounds.x,
        )
        assertEquals(
            "ZoomIn and the zoom label must use the compact toolbar gap",
            JBUI.scale(2),
            zoomLabel.bounds.x - (zoomIn.bounds.x + zoomIn.bounds.width),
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

        // Clicking zoom-in must drive the real canvas zoom, not just flip a flag.
        assertTrue("the zoom-in button must be enabled", zoomIn.isEnabled)
        val before = leftSide.canvas.currentScale
        zoomIn.doClick()
        val after = leftSide.canvas.currentScale
        assertTrue("clicking zoom-in must increase the canvas scale: $before -> $after", after > before)
    }

    fun testSideToolbarWrapsLeftGroupWhenNarrow() {
        val fixture = openReadyDiff()
        val panel = fixture.panel
        panel.setSize(1400, 800)
        layoutRecursively(panel)

        val leftSide = sidePanelsOf(panel).first { it.canvas === panel.leftCanvas() }
        val sideToolbar = leftSide.components.firstOrNull() as? Container
            ?: error("the side panel must start with a toolbar container")
        assertEquals(
            "the compare left side toolbar must hold its 15 base slots",
            15,
            sideToolbar.componentCount,
        )
        val visible = sideToolbar.components.filter { it.isVisible }
        val mipCombo = visible.filterIsInstance<JComboBox<*>>().first()

        // Wide: every control of the left group shares one row.
        for (component in visible) {
            assertTrue(
                "the wide side toolbar must keep every control on one row: " +
                    "${component.bounds} vs ${mipCombo.bounds}",
                component.bounds.y < mipCombo.bounds.y + mipCombo.bounds.height &&
                    mipCombo.bounds.y < component.bounds.y + component.bounds.height,
            )
        }
        val widePreferredHeight = sideToolbar.preferredSize.height

        leftSide.setSize(JBUI.scale(420), JBUI.scale(600))
        layoutRecursively(leftSide)
        val rows = visible.map { it.bounds.y }.distinct()
        assertTrue(
            "the narrow side toolbar must wrap the left group over several rows: ${visible.map { it.bounds }}",
            rows.size > 1,
        )
        val narrowPreferredHeight = sideToolbar.preferredSize.height
        assertTrue(
            "the wrapped side toolbar must be taller than the single-row one: " +
                "$narrowPreferredHeight vs $widePreferredHeight",
            narrowPreferredHeight > widePreferredHeight,
        )
        assertNoSideOverlaps(visible, "narrow side toolbar")
        for (component in visible) {
            assertTrue(
                "component must stay inside the side toolbar width: ${component.bounds} vs ${sideToolbar.width}",
                component.bounds.x >= 0 && component.bounds.x + component.bounds.width <= sideToolbar.width,
            )
            assertTrue(
                "component must stay inside the side toolbar height: ${component.bounds} vs ${sideToolbar.height}",
                component.bounds.y + component.bounds.height <= sideToolbar.height,
            )
        }
    }

    fun testSideToolbarSeamPutsLeadingBeforeMip() {
        val file = addFile("seam.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val leading = JButton("leading")
        val side = KtxDiffSidePanel(
            project,
            file,
            toolbarLeading = listOf(leading),
        )
        tracked += side
        val sideToolbar = side.components.firstOrNull() as? Container
            ?: error("the side panel must start with a toolbar container")
        assertTrue(
            "the side toolbar must use KtxToolbarLayout, found ${sideToolbar.layout}",
            sideToolbar.layout is KtxToolbarLayout,
        )
        assertEquals(
            "15 base slots plus the leading component must be added",
            16,
            sideToolbar.componentCount,
        )
        assertSame(
            "the leading component must be the first toolbar component",
            leading,
            sideToolbar.components.first(),
        )

        side.setSize(JBUI.scale(1400), JBUI.scale(600))
        layoutRecursively(side)
        val mipLabel = sideToolbar.components.filterIsInstance<JBLabel>()
            .first { it.isVisible && it.text == KtxViewerBundle.message("toolbar.mip") }
        assertTrue(
            "the leading component must sit before the mip label: ${leading.bounds} vs ${mipLabel.bounds}",
            leading.bounds.x + leading.bounds.width <= mipLabel.bounds.x,
        )
        assertEquals(
            "the leading component must start at the left inset of the side toolbar",
            sideToolbar.insets.left,
            leading.bounds.x,
        )
        val zoomLabel = sideToolbar.components.filterIsInstance<JBLabel>()
            .single { it.isVisible && it.text.endsWith("%") }
        assertTrue(
            "the leading component must precede the zoom block: ${leading.bounds} vs ${zoomLabel.bounds}",
            leading.bounds.x + leading.bounds.width <= zoomLabel.bounds.x,
        )
        assertTrue(
            "the leading component and the zoom block must share the single row: " +
                "${leading.bounds} vs ${zoomLabel.bounds}",
            leading.bounds.y < zoomLabel.bounds.y + zoomLabel.bounds.height &&
                zoomLabel.bounds.y < leading.bounds.y + leading.bounds.height,
        )
        assertNoSideOverlaps(sideToolbar.components.filter { it.isVisible }.toList(), "seam side toolbar")
    }

    fun testDiffToolbarControlsLiveInTopToolbarAndPinEdges() {
        val fixture = openReadyDiff()
        val panel = fixture.panel
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(5)

        val topToolbar = topToolbarOf(panel)
            ?: error("the compare panel must have a top toolbar holding the mode controls")
        val rightToolbar = sideToolbarOf(rightSideOf(panel))
        val sync = panel.syncToggle()
        val subtract = panel.subtractToggle()
        val swatch = panel.swatchButton()
        val thresholdSlider = panel.thresholdSlider()
        val thresholdLabel = panel.thresholdValueLabel()
        val radios = SubtractStage.entries.map { panel.stageRadioButton(it) }
        val modeControls = listOf<Component>(
            subtract,
            radios[0],
            radios[1],
            radios[2],
            thresholdSlider,
            thresholdLabel,
            swatch,
        )

        assertTrue(
            "the sync toggle must live in the right side toolbar",
            descendants(rightToolbar).any { it === sync },
        )
        assertTrue("the sync toggle must be visible in NORMAL", sync.isVisible)
        assertEquals(
            "the sync toggle must be the first component of the right side toolbar's left group",
            sync,
            rightToolbar.components.first(),
        )
        assertEquals(
            "the sync toggle must start at the left edge of the right side toolbar",
            rightToolbar.insets.left,
            sync.bounds.x,
        )
        assertTrue(
            "the sync toggle must not be pinned to the right edge in NORMAL",
            sync.bounds.x + sync.bounds.width < rightToolbar.width - rightToolbar.insets.right,
        )
        assertTrue(
            "the subtract controls must live in the top toolbar",
            modeControls.all { control -> descendants(topToolbar).any { it === control } },
        )
        assertEquals(
            "the top toolbar's left group must list the seven mode controls in reading order",
            modeControls,
            topToolbar.components.take(7).toList(),
        )
        val topComponents = topToolbar.components.toList()
        for (control in modeControls) {
            val index = topComponents.indexOf(control)
            assertTrue(
                "the subtract control ${control.javaClass.simpleName} must sit in the left group (index $index)",
                index in 0 until 7,
            )
        }
        val firstVisible = topComponents.first { it.isVisible }
        assertEquals(
            "the left group must start at the left inset of the top toolbar",
            topToolbar.insets.left,
            firstVisible.bounds.x,
        )
        assertTrue(
            "the subtract toggle must not be pinned to the right edge in NORMAL",
            subtract.bounds.x + subtract.bounds.width < topToolbar.width - topToolbar.insets.right,
        )
        assertFalse("the swatch must be hidden in NORMAL", swatch.isVisible)
        assertFalse("the threshold slider must be hidden in NORMAL", thresholdSlider.isVisible)
        assertFalse("the threshold label must be hidden in NORMAL", thresholdLabel.isVisible)
        assertTrue("the stage radios must be hidden in NORMAL", radios.none { it.isVisible })

        // The side toolbar hosts the sync toggle: without revalidating it on the visibility change
        // the layout stays stale (an empty leading slot) until an unrelated revalidate. The spy
        // pins that revalidate call; the explicit layout below only checks the resulting geometry.
        val subtractRevalidated = captureRevalidations(panel) {
            panel.setDiffMode(DiffViewMode.SUBTRACT)
        }
        assertTrue(
            "entering SUBTRACT must revalidate the right side toolbar that hosts the sync toggle",
            subtractRevalidated.any { it === rightToolbar },
        )
        layoutRecursively(panel)
        spinEventQueue(5)
        assertFalse("SUBTRACT must hide the sync toggle", sync.isVisible)
        assertTrue(
            "SUBTRACT must show the mode controls in the top toolbar",
            modeControls.all { it.isVisible },
        )
        assertEquals(
            "the top toolbar must keep only the back button as its right-pinned action in SUBTRACT",
            1,
            topToolbar.components.count { it is JButton && it.icon === AllIcons.Actions.Back },
        )
        val mipLabel = rightToolbar.components.filterIsInstance<JBLabel>()
            .first { it.text == KtxViewerBundle.message("toolbar.mip") }
        assertEquals(
            "the hidden sync toggle must leave no empty slot: the mip label starts the left group",
            rightToolbar.insets.left,
            mipLabel.bounds.x,
        )

        val normalRevalidated = captureRevalidations(panel) {
            panel.setDiffMode(DiffViewMode.NORMAL)
        }
        assertTrue(
            "returning to NORMAL must revalidate the right side toolbar that hosts the sync toggle",
            normalRevalidated.any { it === rightToolbar },
        )
        layoutRecursively(panel)
        spinEventQueue(5)
        assertTrue("returning to NORMAL must show the sync toggle", sync.isVisible)
        assertEquals(
            "the sync toggle must start at the left edge of the right side toolbar again",
            rightToolbar.insets.left,
            sync.bounds.x,
        )
        assertTrue(
            "the mip label must follow the visible sync toggle: ${sync.bounds} vs ${mipLabel.bounds}",
            sync.bounds.x + sync.bounds.width <= mipLabel.bounds.x,
        )
    }

    // ---------------------------------------------------------------- side errors

    fun testBrokenSideShowsErrorCardAndPanelStaysAlive() {
        val leftFile = addFile("base.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val broken = addFile("broken.ktx", ByteArray(16))
        val editor = createDiffEditor(leftFile, broken)
        val panel = editor.panelOrNull()!!
        awaitCondition("the working side must decode") { panel.leftImageOrNull() != null }
        val rightSide = sidePanelsOf(panel).first { it.canvas === panel.rightCanvas() }
        awaitCondition("the broken side must show its error card") { isErrorCardShown(rightSide) }

        assertNull("the broken side must have no image", panel.rightImageOrNull())
        assertNotNull("the left side must still show its image", panel.leftImageOrNull())
        assertNotNull("the comparison panel must stay alive", editor.panelOrNull())
        assertTrue("the comparison editor must stay valid", editor.isValid)
    }

    // ---------------------------------------------------------------- painting

    fun testCompareOffscreenRender() {
        val fixture = openReadyDiff()
        val component = fixture.editor.component
        component.setSize(1400, 800)
        layoutRecursively(component)
        spinEventQueue(5)

        val snapshot = BufferedImage(1400, 800, BufferedImage.TYPE_INT_RGB)
        val graphics = snapshot.createGraphics()
        try {
            component.paint(graphics)
        } finally {
            graphics.dispose()
        }
        val renderDir = File("build/reports/render").apply { mkdirs() }
        ImageIO.write(snapshot, "png", File(renderDir, "compare.png"))
        val colors = HashSet<Int>()
        for (y in 0 until 800 step 7) {
            for (x in 0 until 1400 step 7) colors.add(snapshot.getRGB(x, y))
        }
        assertTrue("the compare render is unexpectedly flat: ${colors.size} colours", colors.size > 8)

        // Both canvases must be painted with their own texture, not a background or each other's.
        val panel = fixture.panel
        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()
        val leftSample = SwingUtilities.convertPoint(leftCanvas, leftCanvas.width / 2, leftCanvas.height / 2, component)
        val rightSample = SwingUtilities.convertPoint(rightCanvas, rightCanvas.width / 2, rightCanvas.height / 2, component)
        val leftColor = snapshot.getRGB(leftSample.x, leftSample.y)
        val rightColor = snapshot.getRGB(rightSample.x, rightSample.y)
        val nearLeft = neighborhoodColors(gradient(8, 8), 8, 8, 4, 4)
        val nearRight = neighborhoodColors(gradient(16, 4), 16, 4, 8, 2)
        assertTrue("the left sample must show a colour of the 8x8 left texture, got $leftColor", leftColor in nearLeft)
        assertTrue("the right sample must show a colour of the 16x4 right texture, got $rightColor", rightColor in nearRight)
        assertTrue("the two sides must render different textures", leftColor != rightColor)
    }

    // ---------------------------------------------------------------- dispose safety

    fun testDisposeWithReadyDiffIsSafe() {
        val fixture = openReadyDiff()
        fixture.editor.dispose()
        assertNull("a disposed editor must expose no panel", fixture.editor.panelOrNull())
        // Let any callbacks already posted for the disposed editor run while the test can still
        // report a crash; a second dispose (as tearDown repeats) must also be safe.
        spinEventQueue(50)
        fixture.editor.dispose()
    }

    fun testDisposeWhileDiffDecodesIsSafe() {
        // Bigger textures make it likely a side is still decoding when dispose lands.
        val left = addFile("big-left.ktx", TestTextures.rgba8(128, 128, gradient(128, 128)))
        val right = addFile("big-right.ktx2", TestTextures.zstdKtx2(128, 128, gradient(128, 128)))
        val editor = createDiffEditor(left, right)
        editor.dispose()
        spinEventQueue(50)
        editor.dispose()
    }

    // ---------------------------------------------------------------- helpers

    private class DiffFixture(
        val editor: KtxDiffFileEditor,
        val panel: KtxDiffPanel,
        val leftFile: VirtualFile,
        val rightFile: VirtualFile,
    )

    /** Same gradient as the provider test; [DecodedImage.argb] masks the channels. */
    private fun gradient(width: Int, height: Int): IntArray =
        IntArray(width * height) { i -> DecodedImage.argb(0xFF, (i % width) * 32, (i / width) * 32, 64) }

    private fun createDiffEditor(left: VirtualFile, right: VirtualFile): KtxDiffFileEditor {
        val editor = KtxDiffFileEditor(project, KtxDiffVirtualFile(left, right))
        tracked += editor
        return editor
    }

    /** Opens base.ktx (8x8) against two.KTX2 (16x4) in a diff editor and waits for both sides. */
    private fun openReadyDiff(): DiffFixture {
        val left = addFile("base.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = addFile("two.KTX2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val editor = createDiffEditor(left, right)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        return DiffFixture(editor, panel, left, right)
    }

    private fun awaitBothSides(panel: KtxDiffPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "compare decode timed out" },
            { panel.leftImageOrNull() != null && panel.rightImageOrNull() != null },
            20,
        )
    }

    private fun awaitCondition(message: String, condition: () -> Boolean) {
        PlatformTestUtil.waitWithEventsDispatching({ message }, { condition() }, 20)
    }

    /** Spins the EDT event queue so posted callbacks get a chance to run inside the test. */
    private fun spinEventQueue(rounds: Int) {
        var seen = 0
        PlatformTestUtil.waitWithEventsDispatching(
            { "event queue spin timed out" },
            {
                seen += 1
                seen >= rounds
            },
            20,
        )
    }

    private fun addFile(name: String, bytes: ByteArray): VirtualFile {
        val file = File(tempDir, name)
        file.writeBytes(bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
            ?: error("cannot create $name")
    }

    private fun layoutRecursively(component: Component) {
        component.doLayout()
        if (component is Container) {
            for (child in component.components) layoutRecursively(child)
        }
    }

    /**
     * Runs [action] and returns the components passed to [RepaintManager.addInvalidComponent],
     * i.e. those explicitly revalidated through [JComponent.revalidate]. Headless components have
     * no peer, so `isValid` never flips and the revalidate call leaves no other trace; the spy
     * delegates to the original manager.
     */
    private fun captureRevalidations(panel: KtxDiffPanel, action: () -> Unit): List<JComponent> {
        val revalidated = Collections.synchronizedList(mutableListOf<JComponent>())
        val original = RepaintManager.currentManager(panel)
        val spy = object : RepaintManager() {
            override fun addInvalidComponent(invalidComponent: JComponent) {
                revalidated.add(invalidComponent)
                original.addInvalidComponent(invalidComponent)
            }
        }
        RepaintManager.setCurrentManager(spy)
        try {
            action()
            spinEventQueue(5)
        } finally {
            RepaintManager.setCurrentManager(original)
        }
        return synchronized(revalidated) { revalidated.toList() }
    }

    /** The component itself plus every descendant, depth first. */
    private fun descendants(root: Component): Sequence<Component> = sequence {
        yield(root)
        if (root is Container) {
            for (child in root.components) yieldAll(descendants(child))
        }
    }

    private fun sidePanelsOf(diff: KtxDiffPanel): List<KtxDiffSidePanel> =
        descendants(diff).filter { it is KtxDiffSidePanel }.map { it as KtxDiffSidePanel }.toList()

    /** True when the side's card container currently shows its error card with error text. */
    private fun isErrorCardShown(side: KtxDiffSidePanel): Boolean {
        val canvas = side.canvas
        val cards = descendants(side)
            .filterIsInstance<JPanel>()
            .firstOrNull { it.layout is CardLayout && canvas.parent === it }
            ?: return false
        val visible = cards.components.firstOrNull { it.isVisible } ?: return false
        if (visible === canvas) return false
        return descendants(visible).filterIsInstance<JTextArea>().any { it.text.isNotEmpty() }
    }

    /** Every plain button of a side: combo internals (e.g. the arrow button) are not toolbar buttons. */
    private fun sideToolbarButtons(side: KtxDiffSidePanel): List<JButton> =
        descendants(side)
            .filterIsInstance<JButton>()
            .filter { !isInsideCombo(it) }
            .toList()

    private fun assertSideIcon(buttons: List<JButton>, icon: Icon, messageKey: String) {
        val button = buttons.single { it.icon === icon }
        assertSame("the button must show the $messageKey icon", icon, button.icon)
        assertEquals(
            "the button tooltip must carry $messageKey",
            KtxViewerBundle.message(messageKey),
            button.toolTipText,
        )
    }

    private fun isInsideCombo(component: Component): Boolean {
        var parent = component.parent
        while (parent != null) {
            if (parent is JComboBox<*>) return true
            parent = parent.parent
        }
        return false
    }

    private fun assertNoSideOverlaps(components: List<Component>, label: String) {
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

    /** The unique combo box of a side matching [matches] (mip / channel are told apart by item type). */
    private fun comboOf(side: KtxDiffSidePanel, matches: (JComboBox<*>) -> Boolean): JComboBox<*> =
        descendants(side)
            .filter { it is JComboBox<*> }
            .map { it as JComboBox<*> }
            .single { matches(it) }

    /**
     * The diff toolbar controls, found structurally: the sync toggle leads the right side's
     * toolbar and the Single view button is the right-pinned action of the diff panel's top
     * toolbar; both are picked by their icon. Both are icon-only: the caption lives in the
     * tooltip and accessible name.
     */
    private fun diffToolbarControls(diff: KtxDiffPanel): Pair<JToggleButton, JButton> {
        val rightToolbar = sideToolbarOf(rightSideOf(diff))
        val toggles = rightToolbar.components.filterIsInstance<KtxToggleButton>()
        assertEquals("the right side toolbar must hold the sync toggle", 1, toggles.size)
        val toggle = toggles.single()
        assertEquals(
            "the toggle tooltip must carry the compare.sync.tooltip label",
            KtxViewerBundle.message("compare.sync.tooltip"),
            toggle.toolTipText,
        )
        assertEquals(
            "the toggle accessible name must carry the compare.sync label",
            KtxViewerBundle.message("compare.sync"),
            toggle.accessibleContext.accessibleName,
        )
        assertTrue("the toggle must be icon-only", toggle.text.isEmpty())
        assertSame(
            "the toggle must show the sync icon",
            AllIcons.Diff.ArrowLeftRight,
            toggle.icon,
        )
        val top = topToolbarOf(diff)
            ?: error("the diff panel must have a top toolbar holding the Single view button")
        val buttons = top.components.filterIsInstance<KtxToolbarButton>()
            .filter { it.icon === AllIcons.Actions.Back }
        assertEquals("the top toolbar must hold only the Single view button", 1, buttons.size)
        val back = buttons.single()
        assertEquals(
            "the Single view button tooltip must carry the compare.back label",
            KtxViewerBundle.message("compare.back"),
            back.toolTipText,
        )
        assertEquals(
            "the Single view button accessible name must carry the compare.back label",
            KtxViewerBundle.message("compare.back"),
            back.accessibleContext.accessibleName,
        )
        assertTrue("the Single view button must be icon-only", back.text.isEmpty())
        assertSame(
            "the Single view button must show the back icon",
            AllIcons.Actions.Back,
            back.icon,
        )
        return toggle to back
    }

    private fun sideToolbarOf(side: KtxDiffSidePanel): Container =
        side.components.firstOrNull() as? Container
            ?: error("the side panel must start with a toolbar container")

    private fun topToolbarOf(diff: KtxDiffPanel): Container? =
        (diff.components.firstOrNull() as? Container)?.takeIf { it.layout is KtxToolbarLayout }

    private fun rightSideOf(diff: KtxDiffPanel): KtxDiffSidePanel =
        sidePanelsOf(diff).first { it.canvas === diff.rightCanvas() }

    /** The colours of the texel neighbourhood around (cx, cy), bounds-clamped. */
    private fun neighborhoodColors(pixels: IntArray, width: Int, height: Int, cx: Int, cy: Int): Set<Int> {
        val colors = HashSet<Int>()
        for (dy in -1..1) {
            for (dx in -1..1) {
                val x = cx + dx
                val y = cy + dy
                if (x in 0 until width && y in 0 until height) colors += pixels[y * width + x]
            }
        }
        return colors
    }

    /**
     * The layer/face/slice combos of a side in tree order: every combo whose first item is an
     * [Int] is one of layer, face, slice — and they were added in that order.
     */
    private fun intCombosOf(side: KtxDiffSidePanel): List<JComboBox<*>> =
        descendants(side)
            .filterIsInstance<JComboBox<*>>()
            .filter { it.itemCount > 0 && it.getItemAt(0) is Int }
            .toList()

    /**
     * The tile colours of the [zstdKtx2Multi] fixtures: image [m] is one unique solid colour per
     * index, m < 48 keeps the pairs injective, and [offset] seeds the second fixture's images.
     */
    private fun tileColor(m: Int): Int =
        DecodedImage.argb(0xFF, (m * 27 + 8) and 0xFF, (m * 61 + 17) and 0xFF, 200)

    /** [count] solid 4x4 tile images starting at image index [offset]. */
    private fun multiImages(count: Int, offset: Int): List<IntArray> =
        List(count) { m -> IntArray(4 * 4) { tileColor(m + offset) } }
}
