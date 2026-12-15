package org.cprime.ktxviewer.editor

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.ui.ChannelView
import org.cprime.ktxviewer.ui.ImageCanvas
import java.io.File
import java.nio.file.Files
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JToggleButton
import javax.swing.SwingUtilities

/**
 * Acceptance tests for the compare mode of [KtxEditorPanel], written black-box against the
 * internal hooks `startCompare` / `exitCompare` / `isComparing` / `diffPanelOrNull` and the
 * existing [KtxDiffPanel] API.
 *
 * Contract under test (from the architect's plan):
 * - `startCompare(other)` returns false without side effects when the main texture is not loaded,
 *   `other` is the panel's own file, a directory, an invalid file or has a non ktx/ktx2 extension
 *   (case insensitive); it returns true and activates the diff card otherwise, the single view
 *   survives, decoding of both sides is asynchronous and a re-entry while comparing is false.
 * - `exitCompare()` is idempotent and returns to a living single view with `comparePath == ""`.
 * - In compare mode `captureState()` is [KtxDiffPanel.captureState] and `restoreState` reopens the
 *   diff for a valid compare path, falling back silently to the single view otherwise.
 * - UV sync: off by default; when on, both canvases share one UV view and scale proportionally to
 *   their image sizes; when off, one side no longer drags the other.
 */
class KtxCompareTest : BasePlatformTestCase() {

    private lateinit var tempDir: File
    private val trackedEditors = mutableListOf<KtxFileEditor>()

    /** The main (left) file of the most recent compare session. */
    private lateinit var mainFile: VirtualFile

    /** The compare (right) file of the most recent [openReadyCompare] session. */
    private lateinit var compareFile: VirtualFile

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-viewer-compare-test").toFile()
    }

    override fun tearDown() {
        try {
            // Disposing twice must be safe; tests that dispose explicitly rely on this too.
            trackedEditors.forEach { it.dispose() }
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    // ---------------------------------------------------------------- startCompare guards

    fun testStartCompareRejectsInvalidTargets() {
        mainFile = addFile("base.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val panel = panelOf(createEditor(mainFile))
        awaitSingle(panel)

        assertFalse("the panel's own file must be rejected", panel.startCompare(mainFile))
        assertNoCompare(panel)

        assertFalse("a non texture extension must be rejected", panel.startCompare(addFile("note.txt", ByteArray(8))))
        assertNoCompare(panel)

        assertFalse("a directory must be rejected", panel.startCompare(addDirectory("adir")))
        assertNoCompare(panel)

        val goneIo = File(tempDir, "gone.ktx2")
        goneIo.writeBytes(TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val gone = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(goneIo)
            ?: error("cannot create gone.ktx2")
        assertTrue("the invalid-file fixture must be invalidatable", invalidate(gone, goneIo))
        assertFalse("an invalid file must be rejected", panel.startCompare(gone))
        assertNoCompare(panel)
    }

    fun testStartCompareBeforeMainTextureLoadsIsRejected() {
        // Garbage bytes can never parse, so `texture` stays null for the whole test and the
        // rejection is deterministic regardless of background task scheduling.
        val brokenMain = addFile("broken-main.ktx", ByteArray(16))
        val panel = panelOf(createEditor(brokenMain))
        val right = addFile("two.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))

        assertFalse("compare must not start without a loaded main texture", panel.startCompare(right))
        assertFalse("compare mode must stay inactive", panel.isComparing())
        assertNull("no diff panel must exist", panel.diffPanelOrNull())
    }

    fun testStartCompareAcceptsUppercaseExtensionAndRejectsReentry() {
        mainFile = addFile("base.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = addFile("two.KTX2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val panel = panelOf(createEditor(mainFile))
        awaitSingle(panel)

        assertTrue("an uppercase .KTX2 target must be accepted", panel.startCompare(right))
        assertTrue("compare mode must report active", panel.isComparing())
        assertNotNull("the diff panel must exist", panel.diffPanelOrNull())

        assertFalse("a repeated startCompare while comparing must be rejected", panel.startCompare(right))
        assertTrue("compare mode must stay active after the rejected re-entry", panel.isComparing())
        assertNotNull("the diff panel must stay", panel.diffPanelOrNull())
        assertNotNull("the single view must survive compare mode", panel.currentImageOrNull())
    }

    // ---------------------------------------------------------------- decoding

    fun testCompareDecodesBothSides() {
        val mainPixels = gradient(8, 8)
        mainFile = addFile("base.ktx", TestTextures.rgba8(8, 8, mainPixels))
        val rightPixels = gradient(16, 4)
        val right = addFile("two.KTX2", TestTextures.zstdKtx2(16, 4, rightPixels))
        val panel = panelOf(createEditor(mainFile))
        awaitSingle(panel)

        assertTrue("startCompare must accept a valid target", panel.startCompare(right))
        val diff = awaitBothSides(panel)

        val leftImage = diff.leftImageOrNull()!!
        assertEquals("the left side must show base.ktx", 8, leftImage.width)
        assertEquals("the left side must show base.ktx", 8, leftImage.height)
        assertTrue("the left pixels must match base.ktx", leftImage.pixels.contentEquals(mainPixels))

        val rightImage = diff.rightImageOrNull()!!
        assertEquals("the right side must show two.KTX2", 16, rightImage.width)
        assertEquals("the right side must show two.KTX2", 4, rightImage.height)
        assertTrue("the right pixels must match two.KTX2", rightImage.pixels.contentEquals(rightPixels))

        val single = panel.currentImageOrNull()
        assertNotNull("the single view must survive compare mode", single)
        assertEquals("the single view must still show base.ktx", 8, single!!.width)
        assertEquals("the single view must still show base.ktx", 8, single.height)
    }

    // ---------------------------------------------------------------- sync

    fun testSyncKeepsBothSidesInView() {
        val (unusedEditor, panel) = openReadyCompare()
        val diff = panel.diffPanelOrNull()!!
        assertFalse("sync must default to off", diff.isSyncEnabled())

        panel.setSize(1400, 800)
        layoutRecursively(panel)
        assertNotNull("the left canvas must have a UV view after layout", diff.leftCanvas().uvView())
        assertNotNull("the right canvas must have a UV view after layout", diff.rightCanvas().uvView())

        diff.setSyncEnabled(true)
        assertTrue("sync must be enabled", diff.isSyncEnabled())

        diff.leftCanvas().zoomIn()
        val leftView = diff.leftCanvas().uvView()!!
        val rightView = diff.rightCanvas().uvView()!!
        assertEquals("centerU must stay in sync", leftView.centerU, rightView.centerU, 1e-6)
        assertEquals("centerV must stay in sync", leftView.centerV, rightView.centerV, 1e-6)
        assertEquals("spanU must stay in sync", leftView.spanU, rightView.spanU, 1e-6)

        // One UV span over two different image widths: both sides must show the same number of
        // pixels across the viewport, i.e. scaleLeft/scaleRight == (viewportLeft/widthLeft) /
        // (viewportRight/widthRight). With equal viewport widths this is exactly the image width
        // ratio (smaller image drawn proportionally larger).
        val leftImage = diff.leftImageOrNull()!!
        val rightImage = diff.rightImageOrNull()!!
        val expectedRatio =
            (diff.leftCanvas().width.toDouble() * rightImage.width) /
                (diff.rightCanvas().width.toDouble() * leftImage.width)
        val actualRatio = diff.leftCanvas().currentScale / diff.rightCanvas().currentScale
        assertEquals(
            "with sync on, the canvas scales must mirror the image sizes",
            expectedRatio,
            actualRatio,
            1e-6,
        )

        diff.setSyncEnabled(false)
        assertFalse("sync must be disabled", diff.isSyncEnabled())
        val rightBefore = diff.rightCanvas().uvView()!!
        diff.leftCanvas().zoomIn()
        val rightAfter = diff.rightCanvas().uvView()!!
        assertEquals("the right view must not move after sync is off", rightBefore.centerU, rightAfter.centerU, 1e-6)
        assertEquals("the right view must not move after sync is off", rightBefore.centerV, rightAfter.centerV, 1e-6)
        assertEquals("the right view must not move after sync is off", rightBefore.spanU, rightAfter.spanU, 1e-6)
    }

    fun testDiffToolbarControlsDriveSyncAndExit() {
        val (unusedEditor, panel) = openReadyCompare()
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        val diff = panel.diffPanelOrNull()!!

        val (syncToggle, backButton) = diffToolbarControls(diff)
        assertFalse("sync must start disabled", diff.isSyncEnabled())
        assertFalse("the sync toggle must start unselected", syncToggle.isSelected)

        syncToggle.doClick()
        assertTrue("clicking the sync toggle must enable sync", diff.isSyncEnabled())
        assertTrue("the toggle must reflect the enabled state", syncToggle.isSelected)

        // The control must drive the real sync wiring, not just flip a flag.
        diff.leftCanvas().zoomIn()
        val leftView = diff.leftCanvas().uvView()!!
        val rightView = diff.rightCanvas().uvView()!!
        assertEquals("with sync on via the toggle, zooming the left side must move the right one",
            leftView.centerU, rightView.centerU, 1e-6)
        assertEquals("with sync on via the toggle, zooming the left side must move the right one",
            leftView.centerV, rightView.centerV, 1e-6)
        assertEquals("with sync on via the toggle, zooming the left side must move the right one",
            leftView.spanU, rightView.spanU, 1e-6)

        syncToggle.doClick()
        assertFalse("a second click must disable sync", diff.isSyncEnabled())
        assertFalse("the toggle must reflect the disabled state", syncToggle.isSelected)

        backButton.doClick()
        assertFalse("the back button must leave compare mode", panel.isComparing())
        assertNull("the diff panel must be gone", panel.diffPanelOrNull())
        assertNotNull("the single view must survive the back button", panel.currentImageOrNull())
    }

    // ---------------------------------------------------------------- exitCompare

    fun testExitCompareRestoresSingleView() {
        val (unusedEditor, panel) = openReadyCompare()

        panel.exitCompare()
        assertFalse("compare mode must end", panel.isComparing())
        assertNull("the diff panel must be gone", panel.diffPanelOrNull())
        val single = panel.currentImageOrNull()
        assertNotNull("the single view must survive", single)
        assertEquals("the single view must still show base.ktx", 8, single!!.width)

        // Idempotence: a second exitCompare must be safe and change nothing.
        panel.exitCompare()
        assertFalse("compare must stay ended", panel.isComparing())
        assertNull("the diff panel must stay gone", panel.diffPanelOrNull())

        val state = panel.captureState() as KtxEditorState
        assertEquals("the captured state must describe a single view", "", state.comparePath)
    }

    fun testExitCompareResyncsSingleViewWithRestoredLevel() {
        // The main texture carries a mip chain so level 1 is a real, selectable state; the
        // compare texture stays single-level.
        mainFile = addFile("mipped.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val right = addFile("two.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        compareFile = right
        val panel = panelOf(createEditor(mainFile))
        awaitSingle(panel)
        assertTrue("startCompare must accept the target", panel.startCompare(right))
        awaitBothSides(panel)
        val captured = panel.captureState() as KtxEditorState
        assertEquals("the captured state must start at mip level 0", 0, captured.level)

        val panel2 = panelOf(createEditor(mainFile))
        awaitSingle(panel2)
        // Restoring a compare state saved on mip level 1 applies the selection to the hidden
        // single view without a decode (beginCompare cleared its cache); leaving compare mode
        // must re-sync it — a cache hit after the fix shows level 1 immediately, a miss decodes
        // it outside compare mode.
        panel2.restoreState(captured.copy(level = 1))
        PlatformTestUtil.waitWithEventsDispatching(
            { "restoring a compare state must reopen compare mode" },
            { panel2.isComparing() },
            20,
        )
        assertTrue("compare must be active before exiting", panel2.isComparing())

        panel2.exitCompare()
        assertFalse("compare mode must end", panel2.isComparing())
        awaitCondition("the single view must resync to the restored mip level 1") {
            val image = panel2.currentImageOrNull()
            image != null && image.width == 4
        }
        val single = panel2.currentImageOrNull()!!
        assertEquals("the single view must show the 4x4 mip level 1", 4, single.height)
        assertTrue(
            "the single view must show the mip level 1 pixels, not the stale level 0 image",
            single.pixels.contentEquals(level1Pixels()),
        )
    }

    fun testExitComparePreservesSingleViewTransform() {
        // An interactive exit must not touch the single view's transform: the canvas and the
        // current image already match the selection, so re-decoding on exit would refit the
        // view and silently lose the user's zoom.
        mainFile = addFile("base.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = addFile("two.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        compareFile = right
        val panel = panelOf(createEditor(mainFile))
        awaitSingle(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(5)

        val canvas = panel.preferredFocus as ImageCanvas
        val fitScale = canvas.currentScale
        assertTrue("the fitted baseline must be a real scale", fitScale > 0.0)
        canvas.zoomIn()
        val zoomedScale = canvas.currentScale
        assertTrue("zoomIn must move away from the fitted scale", zoomedScale > fitScale)
        val viewAtZoom = canvas.uvView()
        assertNotNull("the canvas must have a UV view after layout", viewAtZoom)

        assertTrue("startCompare must accept the target", panel.startCompare(right))
        val diff = awaitBothSides(panel)
        assertTrue("compare mode must be active", panel.isComparing())
        assertNotNull("the diff panel must exist", diff)

        panel.exitCompare()
        assertFalse("compare mode must end", panel.isComparing())
        assertNull("the diff panel must be gone", panel.diffPanelOrNull())
        // Let any fit a regression might trigger land before asserting the transform.
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(5)

        val single = panel.currentImageOrNull()
        assertNotNull("the single view must survive", single)
        assertTrue(
            "the single view must still show base.ktx pixels",
            single!!.pixels.contentEquals(gradient(8, 8)),
        )
        assertEquals("the canvas scale must survive an interactive exit", zoomedScale, canvas.currentScale, 1e-9)

        val state = panel.captureState() as KtxEditorState
        assertEquals("the captured scale must be the zoomed one, not a refit", zoomedScale, state.scale, 1e-9)
        assertTrue("the captured scale must differ from the fitted baseline", state.scale != fitScale)
        assertEquals("the single selection must stay at level 0", 0, state.level)
        assertEquals("the single channel must stay RGB", "RGB", state.channel)

        // The zoomed view (centre and span) must come back exactly as it was left.
        val viewAfter = canvas.uvView()
        assertNotNull("the canvas must keep its UV view after the exit", viewAfter)
        assertEquals("the view centre must survive the exit", viewAtZoom!!.centerU, viewAfter!!.centerU, 1e-9)
        assertEquals("the view centre must survive the exit", viewAtZoom.centerV, viewAfter.centerV, 1e-9)
        assertEquals("the view span must survive the exit", viewAtZoom.spanU, viewAfter.spanU, 1e-9)

        // A second exitCompare must be safe and change nothing.
        panel.exitCompare()
        assertFalse("compare must stay ended", panel.isComparing())
        assertEquals("a repeated exit must not change the scale", zoomedScale, canvas.currentScale, 1e-9)
    }

    // ---------------------------------------------------------------- state round-trip

    fun testCompareStateRoundTrip() {
        val (unusedEditor, panel) = openReadyCompare()
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        panel.diffPanelOrNull()!!.setSyncEnabled(true)

        val captured = panel.captureState() as KtxEditorState
        assertEquals("the captured state must reference the compare file", compareFile.path, captured.comparePath)
        assertTrue("the captured state must record the sync flag", captured.syncViews)

        // A fresh editor for the same main file: wait for the single load, then restore.
        val panel2 = panelOf(createEditor(mainFile))
        awaitSingle(panel2)
        panel2.restoreState(captured)
        PlatformTestUtil.waitWithEventsDispatching(
            { "restoring a compare state must reopen compare mode" },
            { panel2.isComparing() },
            20,
        )
        assertTrue("restore must reopen compare mode", panel2.isComparing())
        val diff2 = awaitBothSides(panel2)
        assertNotNull("the restored left side must decode", diff2.leftImageOrNull())
        assertNotNull("the restored right side must decode", diff2.rightImageOrNull())

        val recaptured = panel2.captureState() as KtxEditorState
        assertEquals("comparePath must round-trip", captured.comparePath, recaptured.comparePath)
        assertEquals("syncViews must round-trip", captured.syncViews, recaptured.syncViews)
    }

    fun testComparePerSideStateRoundTrips() {
        // The main texture carries a mip chain so level 1 is a real, selectable state; the
        // compare texture stays single-level, so compareLevel is distinct from level.
        mainFile = addFile("mipped.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val right = addFile("two.KTX2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        compareFile = right
        val panel = panelOf(createEditor(mainFile))
        awaitSingle(panel)
        assertTrue("startCompare must accept the target", panel.startCompare(right))
        val diff = awaitBothSides(panel)

        val sides = sidePanelsOf(diff)
        assertEquals("the diff panel must contain exactly two sides", 2, sides.size)
        val leftSide = sides.first { it.canvas === diff.leftCanvas() }
        val rightSide = sides.first { it.canvas === diff.rightCanvas() }

        // Left side: mip level 1 (4x4) through the real combo, then the channel through its combo.
        val mip = comboOf(leftSide) { it.itemCount > 0 && it.getItemAt(0) !is Int && it.getItemAt(0) !is ChannelView }
        assertTrue("the fixture must expose at least two mip levels", mip.itemCount >= 2)
        mip.selectedIndex = 1
        awaitCondition("the left side must finish decoding mip level 1") { diff.leftImageOrNull()?.width == 4 }

        panel.setSize(1400, 800)
        layoutRecursively(panel)

        @Suppress("UNCHECKED_CAST")
        val leftChannel = comboOf(leftSide) { it.itemCount > 0 && it.getItemAt(0) is ChannelView } as JComboBox<ChannelView>
        leftChannel.selectedItem = ChannelView.GREEN

        @Suppress("UNCHECKED_CAST")
        val rightChannel = comboOf(rightSide) { it.itemCount > 0 && it.getItemAt(0) is ChannelView } as JComboBox<ChannelView>
        rightChannel.selectedItem = ChannelView.BLUE

        // The right-side zoom only sticks after the canvas has real bounds; a pending fit
        // would otherwise overwrite it during layout.
        diff.rightCanvas().zoomIn()
        assertTrue("the right canvas must report a real scale after the zoom", diff.rightCanvas().currentScale > 1.0)

        val captured = panel.captureState() as KtxEditorState
        // The setup must have produced a state that differs from the defaults, otherwise the
        // round-trip below would prove nothing.
        assertEquals("the left side must sit on mip level 1", 1, captured.level)
        assertEquals("the left side must use the GREEN channel", "GREEN", captured.channel)
        assertEquals("the right side must use the BLUE channel", "BLUE", captured.compareChannel)
        assertTrue("the two sides must have been captured with different scales",
            captured.scale != captured.compareScale)

        // A fresh editor of the same main file: single load first, then restore the state.
        val panel2 = panelOf(createEditor(mainFile))
        awaitSingle(panel2)
        panel2.restoreState(captured)
        PlatformTestUtil.waitWithEventsDispatching(
            { "restoring a per-side state must reopen compare mode" },
            { panel2.isComparing() },
            20,
        )
        assertTrue("restore must reopen compare mode", panel2.isComparing())
        val diff2 = awaitBothSides(panel2)

        // The restored sides must actually display the restored selections, not just report them.
        assertEquals("the restored left side must show mip level 1", 4, diff2.leftImageOrNull()!!.width)
        assertEquals("the restored left side mip level 1 must be 4x4", 4, diff2.leftImageOrNull()!!.height)
        assertEquals("the restored right side must show the single-level texture", 16, diff2.rightImageOrNull()!!.width)

        panel2.setSize(1400, 800)
        layoutRecursively(panel2)

        val recaptured = panel2.captureState() as KtxEditorState
        assertEquals("level must round-trip", captured.level, recaptured.level)
        assertEquals("layer must round-trip", captured.layer, recaptured.layer)
        assertEquals("face must round-trip", captured.face, recaptured.face)
        assertEquals("slice must round-trip", captured.slice, recaptured.slice)
        assertEquals("channel must round-trip", captured.channel, recaptured.channel)
        assertEquals("scale must round-trip", captured.scale, recaptured.scale, 1e-6)
        assertEquals("comparePath must round-trip", captured.comparePath, recaptured.comparePath)
        assertEquals("compareLevel must round-trip", captured.compareLevel, recaptured.compareLevel)
        assertEquals("compareLayer must round-trip", captured.compareLayer, recaptured.compareLayer)
        assertEquals("compareFace must round-trip", captured.compareFace, recaptured.compareFace)
        assertEquals("compareSlice must round-trip", captured.compareSlice, recaptured.compareSlice)
        assertEquals("compareChannel must round-trip", captured.compareChannel, recaptured.compareChannel)
        assertEquals("compareScale must round-trip", captured.compareScale, recaptured.compareScale, 1e-6)
        assertEquals("syncViews must round-trip", captured.syncViews, recaptured.syncViews)
    }

    fun testComparePerSideLayerFaceSliceRoundTrips() {
        // The 2D fixtures everywhere else keep layer/face/slice at 0, which left those state
        // fields round-tripped but unproven. Each side shows solid-colour tiles instead: two
        // layers x six faces x two slices of 4x4 tiles, every image a unique colour, so a
        // selection actually present in KtxEditorState can be verified down to the decoded
        // texels of the right image after a restore.
        mainFile = addFile(
            "multi-main.ktx2",
            TestTextures.zstdKtx2Multi(4, 4, multiImages(24, 0), layers = 2, faces = 6, slices = 2),
        )
        val right = addFile(
            "multi-two.ktx2",
            TestTextures.zstdKtx2Multi(4, 4, multiImages(24, 24), layers = 2, faces = 6, slices = 2),
        )
        compareFile = right
        val panel = panelOf(createEditor(mainFile))
        awaitSingle(panel)
        assertTrue("startCompare must accept the target", panel.startCompare(right))
        val diff = awaitBothSides(panel)

        val sides = sidePanelsOf(diff)
        assertEquals("the diff panel must contain exactly two sides", 2, sides.size)
        val leftSide = sides.first { it.canvas === diff.leftCanvas() }
        val rightSide = sides.first { it.canvas === diff.rightCanvas() }

        val intCombos = intCombosOf(leftSide)
        assertEquals("the side must expose layer, face and slice combos", 3, intCombos.size)
        val (layerCombo, faceCombo, sliceCombo) = intCombos
        // The fixture's geometry must have driven the UI: a 2D texture hides all three.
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

        val captured = panel.captureState() as KtxEditorState
        // The captured state must actually carry the non-zero dimensions, otherwise the
        // round-trip below would prove nothing.
        assertEquals("the state must carry a non-zero layer", 1, captured.layer)
        assertEquals("the state must carry a non-zero face", 5, captured.face)
        assertEquals("the state must carry a non-zero slice", 1, captured.slice)
        assertEquals("the state must carry a non-zero compareLayer", 1, captured.compareLayer)
        assertEquals("the state must carry a non-zero compareFace", 3, captured.compareFace)

        // A fresh editor of the same main file: single load first, then restore the state.
        val panel2 = panelOf(createEditor(mainFile))
        awaitSingle(panel2)
        panel2.restoreState(captured)
        PlatformTestUtil.waitWithEventsDispatching(
            { "restoring a layer/face/slice state must reopen compare mode" },
            { panel2.isComparing() },
            20,
        )
        assertTrue("restore must reopen compare mode", panel2.isComparing())
        val diff2 = awaitBothSides(panel2)

        // The restored sides must actually display the restored selections, down to the decoded
        // texels: the same tile colour proves KtxTexture.readImage addressed the same image.
        val sides2 = sidePanelsOf(diff2)
        assertEquals("the restored diff panel must contain exactly two sides", 2, sides2.size)
        val left2 = sides2.first { it.canvas === diff2.leftCanvas() }
        val right2 = sides2.first { it.canvas === diff2.rightCanvas() }
        assertEquals("the restored left layer must round-trip", 1, left2.captureSide().layer)
        assertEquals("the restored left face must round-trip", 5, left2.captureSide().face)
        assertEquals("the restored left slice must round-trip", 1, left2.captureSide().slice)
        assertEquals("the restored right layer must round-trip", 1, right2.captureSide().layer)
        assertEquals("the restored right face must round-trip", 3, right2.captureSide().face)
        assertEquals("the restored right slice must round-trip", 0, right2.captureSide().slice)
        assertTrue(
            "the restored left side must show the tile of layer1/face5/slice1",
            left2.currentImageOrNull()?.pixels?.all { p -> p == tileColor(23) } == true,
        )
        assertTrue(
            "the restored right side must show the tile of layer1/face3/slice0",
            right2.currentImageOrNull()?.pixels?.all { p -> p == tileColor(42) } == true,
        )

        val recaptured = panel2.captureState() as KtxEditorState
        assertEquals("layer must round-trip", captured.layer, recaptured.layer)
        assertEquals("face must round-trip", captured.face, recaptured.face)
        assertEquals("slice must round-trip", captured.slice, recaptured.slice)
        assertEquals("compareLayer must round-trip", captured.compareLayer, recaptured.compareLayer)
        assertEquals("compareFace must round-trip", captured.compareFace, recaptured.compareFace)
    }

    fun testRestoreWithSyncEnabledStartsViewsAligned() {
        val (unusedEditor, panel) = openReadyCompare()
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        panel.diffPanelOrNull()!!.setSyncEnabled(true)

        val captured = panel.captureState() as KtxEditorState
        assertTrue("the capture must record syncViews", captured.syncViews)

        val panel2 = panelOf(createEditor(mainFile))
        awaitSingle(panel2)
        panel2.restoreState(captured)
        PlatformTestUtil.waitWithEventsDispatching(
            { "restoring a sync state must reopen compare mode" },
            { panel2.isComparing() },
            20,
        )
        val diff2 = awaitBothSides(panel2)
        assertTrue("the restored compare must keep sync enabled", diff2.isSyncEnabled())

        panel2.setSize(1400, 800)
        layoutRecursively(panel2)
        // Give the initial-sync invokeLater / resize-listener retries a chance to run.
        spinEventQueue(10)

        val leftView = diff2.leftCanvas().uvView()
        val rightView = diff2.rightCanvas().uvView()
        assertNotNull("the left canvas must have real bounds after layout", leftView)
        assertNotNull("the right canvas must have real bounds after layout", rightView)
        assertEquals("centerU must match after a sync-enabled restore", leftView!!.centerU, rightView!!.centerU, 1e-6)
        assertEquals("centerV must match after a sync-enabled restore", leftView.centerV, rightView.centerV, 1e-6)
        assertEquals("spanU must match after a sync-enabled restore", leftView.spanU, rightView.spanU, 1e-6)
    }

    fun testRestoreRealignsDivergedSidesWhenSyncEnabled() {
        val (unusedEditor, panel) = openReadyCompare()
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        panel.diffPanelOrNull()!!.setSyncEnabled(true)
        val captured = panel.captureState() as KtxEditorState

        // A sync-on state whose sides drifted apart (reachable in production: one side hitting a
        // zoom clamp while synced keeps the centre but diverges the visible span) must be
        // realigned by the initial-sync mechanism on restore, not come back diverged. The plain
        // round-trip test above cannot see this: its captured compareScale already re-encodes the
        // aligned view, so alignment there could come from the scale alone.
        val diverged = captured.copy(compareScale = 2.0)
        assertTrue("the probe state must actually diverge from the captured view",
            diverged.compareScale != captured.compareScale)

        val panel2 = panelOf(createEditor(mainFile))
        awaitSingle(panel2)
        panel2.restoreState(diverged)
        PlatformTestUtil.waitWithEventsDispatching(
            { "restoring a diverged sync state must reopen compare mode" },
            { panel2.isComparing() },
            20,
        )
        val diff2 = awaitBothSides(panel2)
        assertTrue("the restored compare must keep sync enabled", diff2.isSyncEnabled())

        panel2.setSize(1400, 800)
        layoutRecursively(panel2)
        // Give the initial-sync invokeLater / resize-listener retries a chance to run.
        spinEventQueue(10)

        val leftView = diff2.leftCanvas().uvView()
        val rightView = diff2.rightCanvas().uvView()
        assertNotNull("the left canvas must have real bounds after layout", leftView)
        assertNotNull("the right canvas must have real bounds after layout", rightView)
        assertEquals("centerU must be realigned after a sync-enabled restore", leftView!!.centerU, rightView!!.centerU, 1e-6)
        assertEquals("centerV must be realigned after a sync-enabled restore", leftView.centerV, rightView.centerV, 1e-6)
        assertEquals("spanU must be realigned after a sync-enabled restore", leftView.spanU, rightView.spanU, 1e-6)
    }

    // ---------------------------------------------------------------- silent fallbacks

    fun testRestoreMissingComparePathFallsBackToSingleView() {
        val (unusedEditor, panel) = openReadyCompare()
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        panel.diffPanelOrNull()!!.setSyncEnabled(true)
        val captured = panel.captureState() as KtxEditorState

        val missing = File(tempDir, "no-such-file.ktx2")
        assertFalse("the fixture path must not exist", missing.exists())
        val state = captured.copy(comparePath = missing.path)

        val panel2 = panelOf(createEditor(mainFile))
        awaitSingle(panel2)
        panel2.restoreState(state)
        assertSilentSingleView(panel2)
    }

    fun testRestoreBrokenComparePathFallsBackToSingleView() {
        val (unusedEditor, panel) = openReadyCompare()
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        panel.diffPanelOrNull()!!.setSyncEnabled(true)
        val captured = panel.captureState() as KtxEditorState

        val broken = addFile("broken.ktx", ByteArray(16))
        val state = captured.copy(comparePath = broken.path)

        val panel2 = panelOf(createEditor(mainFile))
        awaitSingle(panel2)
        // The broken file has a valid extension, so the right side can only fail during its
        // background load; the fallback must happen without the test method throwing.
        panel2.restoreState(state)
        assertSilentSingleView(panel2)
        val single = panel2.currentImageOrNull()
        assertNotNull("the single view must survive the fallback", single)
        assertTrue(
            "the fallen back single view must still show base.ktx",
            single!!.pixels.contentEquals(gradient(8, 8)),
        )
    }

    // ---------------------------------------------------------------- painting

    fun testCompareOffscreenRender() {
        val (unusedEditor, panel) = openReadyCompare()
        panel.setSize(1400, 800)
        layoutRecursively(panel)

        val snapshot = java.awt.image.BufferedImage(1400, 800, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val graphics = snapshot.createGraphics()
        try {
            panel.paint(graphics)
        } finally {
            graphics.dispose()
        }
        val renderDir = File("build/reports/render").apply { mkdirs() }
        javax.imageio.ImageIO.write(snapshot, "png", File(renderDir, "compare.png"))
        val colors = HashSet<Int>()
        for (y in 0 until 800 step 7) {
            for (x in 0 until 1400 step 7) colors.add(snapshot.getRGB(x, y))
        }
        assertTrue("the compare render is unexpectedly flat: ${colors.size} colours", colors.size > 8)
    }

    fun testCompareRenderDrawsBothSidesDistinctly() {
        val (unusedEditor, panel) = openReadyCompare()
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        val diff = panel.diffPanelOrNull()!!

        val snapshot = java.awt.image.BufferedImage(1400, 800, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val graphics = snapshot.createGraphics()
        try {
            panel.paint(graphics)
        } finally {
            graphics.dispose()
        }

        val leftCanvas = diff.leftCanvas()
        val rightCanvas = diff.rightCanvas()
        // A freshly fitted image is centred, so each canvas centre maps onto its texture's
        // centre texel; sampling there only has to land within a one-texel radius of it.
        val leftSample = SwingUtilities.convertPoint(leftCanvas, leftCanvas.width / 2, leftCanvas.height / 2, panel)
        val rightSample = SwingUtilities.convertPoint(rightCanvas, rightCanvas.width / 2, rightCanvas.height / 2, panel)
        val leftColor = snapshot.getRGB(leftSample.x, leftSample.y)
        val rightColor = snapshot.getRGB(rightSample.x, rightSample.y)

        // A corner of the left canvas is guaranteed panel background: the fit leaves a 16px margin.
        val backgroundPoint = SwingUtilities.convertPoint(leftCanvas, 2, 2, panel)
        val background = snapshot.getRGB(backgroundPoint.x, backgroundPoint.y)

        val leftPixels = gradient(8, 8)
        val rightPixels = gradient(16, 4)
        val nearLeft = neighborhoodColors(leftPixels, 8, 8, 4, 4)
        val nearRight = neighborhoodColors(rightPixels, 16, 4, 8, 2)

        assertTrue("the left sample must show a colour of the 8x8 left texture, got $leftColor",
            leftColor in nearLeft)
        assertTrue("the right sample must show a colour of the 16x4 right texture, got $rightColor",
            rightColor in nearRight)
        assertTrue("the two sides must render different textures", leftColor != rightColor)
        assertTrue("the left sample must not be the panel background", leftColor != background)
        assertTrue("the right sample must not be the panel background", rightColor != background)
    }

    // ---------------------------------------------------------------- dispose safety

    fun testDisposeWithReadyCompareIsSafe() {
        val (editor, panel) = openReadyCompare()
        assertTrue("compare must be active before dispose", panel.isComparing())
        // Reaching the end of this method without an exception is the rest of the assertion: a
        // disposed editor with a fully decoded diff (and a second dispose, as tearDown repeats)
        // must not blow up in the diff panel, its sides or their background tasks.
        editor.dispose()
        // Let any callbacks already posted for the disposed editor run while the test can still
        // report a crash.
        spinEventQueue(50)
        editor.dispose()
    }

    fun testDisposeWhileCompareDecodesIsSafe() {
        // Bigger textures make it likely the right side is still decoding when dispose lands.
        mainFile = addFile("big-main.ktx", TestTextures.rgba8(128, 128, gradient(128, 128)))
        val right = addFile("big-right.ktx2", TestTextures.zstdKtx2(128, 128, gradient(128, 128)))
        val editor = createEditor(mainFile)
        val panel = panelOf(editor)
        awaitSingle(panel)

        assertTrue("startCompare must accept the target", panel.startCompare(right))
        editor.dispose()
        spinEventQueue(50)
        editor.dispose()
    }

    // ---------------------------------------------------------------- helpers

    /** Same gradient as KtxEditorProviderTest for 8x8; [DecodedImage.argb] masks the channels. */
    private fun gradient(width: Int, height: Int): IntArray =
        IntArray(width * height) { i -> DecodedImage.argb(0xFF, (i % width) * 32, (i / width) * 32, 64) }

    private fun createEditor(file: VirtualFile): KtxFileEditor {
        val editor = KtxFileEditorProvider().createEditor(project, file) as KtxFileEditor
        trackedEditors += editor
        return editor
    }

    private fun panelOf(editor: KtxFileEditor): KtxEditorPanel = editor.component as KtxEditorPanel

    /** Opens base.ktx (8x8) with two.KTX2 (16x4) as the compare target and waits for both sides. */
    private fun openReadyCompare(): Pair<KtxFileEditor, KtxEditorPanel> {
        mainFile = addFile("base.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = addFile("two.KTX2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        compareFile = right
        val editor = createEditor(mainFile)
        val panel = panelOf(editor)
        awaitSingle(panel)
        assertTrue("startCompare must accept two.KTX2", panel.startCompare(right))
        awaitBothSides(panel)
        return editor to panel
    }

    private fun awaitSingle(panel: KtxEditorPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "single texture decode timed out" },
            { panel.currentImageOrNull() != null },
            20,
        )
    }

    private fun awaitBothSides(panel: KtxEditorPanel): KtxDiffPanel {
        val diff = panel.diffPanelOrNull()
        assertNotNull("compare mode must be active", diff)
        PlatformTestUtil.waitWithEventsDispatching(
            { "compare decode timed out" },
            { diff!!.leftImageOrNull() != null && diff.rightImageOrNull() != null },
            20,
        )
        return diff!!
    }

    private fun assertNoCompare(panel: KtxEditorPanel) {
        assertFalse("compare mode must stay inactive", panel.isComparing())
        assertNull("no diff panel must exist", panel.diffPanelOrNull())
        assertNotNull("the single view must survive the rejection", panel.currentImageOrNull())
    }

    /** Waits until a restoreState with an unusable comparePath has settled into the single view. */
    private fun assertSilentSingleView(panel: KtxEditorPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "a restore with an unusable comparePath must fall back to the single view" },
            { !panel.isComparing() },
            20,
        )
        assertFalse("compare mode must have fallen back", panel.isComparing())
        assertNull("the diff panel must be gone", panel.diffPanelOrNull())
        assertNotNull("the single view must survive the fallback", panel.currentImageOrNull())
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

    private fun addDirectory(name: String): VirtualFile {
        val dir = File(tempDir, name)
        check(dir.mkdirs() || dir.isDirectory) { "cannot create directory $name" }
        val vfs = LocalFileSystem.getInstance()
        // The temp dir root may not be in the VFS tree yet when no file was added to it directly.
        vfs.refreshAndFindFileByIoFile(tempDir)
        return vfs.refreshAndFindFileByPath(dir.path)
            ?: vfs.findFileByPath(dir.path)
            ?: error("cannot create directory $name")
    }

    /** Deletes the file on disk and refreshes the VFS handle until it reports invalid. */
    private fun invalidate(file: VirtualFile, ioFile: File): Boolean {
        if (!ioFile.delete()) return false
        for (attempt in 0 until 100) {
            if (!file.isValid) return true
            file.refresh(false, false)
            Thread.sleep(20)
        }
        return !file.isValid
    }

    private fun layoutRecursively(component: java.awt.Component) {
        component.doLayout()
        if (component is java.awt.Container) {
            for (child in component.components) layoutRecursively(child)
        }
    }

    /** The component itself plus every descendant, depth first. */
    private fun descendants(root: java.awt.Component): Sequence<java.awt.Component> = sequence {
        yield(root)
        if (root is java.awt.Container) {
            for (child in root.components) yieldAll(descendants(child))
        }
    }

    private fun sidePanelsOf(diff: KtxDiffPanel): List<KtxDiffSidePanel> =
        descendants(diff).filter { it is KtxDiffSidePanel }.map { it as KtxDiffSidePanel }.toList()

    /** The unique combo box of a side matching [matches] (mip / channel are told apart by item type). */
    private fun comboOf(side: KtxDiffSidePanel, matches: (JComboBox<*>) -> Boolean): JComboBox<*> =
        descendants(side)
            .filter { it is JComboBox<*> }
            .map { it as JComboBox<*> }
            .single { matches(it) }

    /**
     * The diff toolbar controls, found structurally: the diff panel's first child is its NORTH
     * toolbar holding exactly one [JToggleButton] (sync) and one [JButton] (back). The label
     * cross-check uses the same runtime bundle resolution the production code applied when it
     * built the buttons, so it holds under any locale.
     */
    private fun diffToolbarControls(diff: KtxDiffPanel): Pair<JToggleButton, JButton> {
        val toolbar = diff.components.firstOrNull() as? java.awt.Container
            ?: error("the diff panel must start with a toolbar container")
        val toggles = toolbar.components.filterIsInstance<JToggleButton>()
        val buttons = toolbar.components.filterIsInstance<JButton>()
        assertEquals("the diff toolbar must hold exactly one sync toggle", 1, toggles.size)
        assertEquals("the diff toolbar must hold exactly one back button", 1, buttons.size)
        val toggle = toggles.single()
        val back = buttons.single()
        assertEquals(
            "the toggle must carry the compare.sync label",
            KtxViewerBundle.message("compare.sync"),
            toggle.text,
        )
        assertEquals(
            "the back button must carry the compare.back label",
            KtxViewerBundle.message("compare.back"),
            back.text,
        )
        return toggle to back
    }

    private fun awaitCondition(message: String, condition: () -> Boolean) {
        PlatformTestUtil.waitWithEventsDispatching({ message }, { condition() }, 20)
    }

    /** The colours of the [radius=1] texel neighbourhood around (cx, cy), bounds-clamped. */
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
     * The layer/face/slice combos of a side in tree order. The mip combo holds [LevelItem]-like
     * custom entries and the channel combo holds [ChannelView]s, so every combo whose first item
     * is an [Int] is one of layer, face, slice — and they were added in that order.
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

    /** [count] solid [4]×[4] tile images starting at image index [offset]. */
    private fun multiImages(count: Int, offset: Int): List<IntArray> =
        List(count) { m -> IntArray(4 * 4) { tileColor(m + offset) } }

    /** The 4x4 mip level 1 downsample of [gradient], with the same subsampling as the fixture factory. */
    private fun level1Pixels(): IntArray =
        IntArray(16) { i ->
            val x = i % 4
            val y = i / 4
            // gradient(8, 8) samples pixel (2x, 2y): r = 2x*32, b = 2y*32, alpha 64.
            DecodedImage.argb(0xFF, (x * 2) * 32, (y * 2) * 32, 64)
        }
}
