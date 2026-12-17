package org.cprime.ktxviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.ui.ChannelView
import java.awt.Component
import java.awt.Container
import java.io.File
import java.nio.file.Files
import javax.swing.JComboBox

/**
 * Tests for the comparison tab state ([KtxDiffEditorState]) transfer and caching through
 * [KtxDiffFileEditor] / [KtxDiffVirtualFile.lastState]. The provider has no state serialization.
 *
 * Contract under test:
 * - `canBeMergedWith` accepts only equal [KtxDiffEditorState] instances.
 * - The editor delegates `getState` / `setState` to the panel before and after the sides load,
 *   ignores a foreign state, and keeps the saved scale through the pending scale.
 * - A new editor for the same [KtxDiffVirtualFile] inherits the cached state: through `getState`
 *   or, without an explicit `getState`, through the panel's state change callbacks (the
 *   openInRightSplit / New Window path where the platform does not ask for the state).
 * - Only a fresh pair defaults to sync on; a cached `syncViews=false` stays off.
 */
class KtxDiffEditorStateTest : BasePlatformTestCase() {

    private lateinit var tempDir: File
    private val tracked = mutableListOf<Disposable>()

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-viewer-diff-state-test").toFile()
    }

    override fun tearDown() {
        try {
            tracked.forEach { it.dispose() }
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    // ---------------------------------------------------------------- canBeMergedWith

    fun testCanBeMergedWithRequiresEqualKtxDiffState() {
        val state = KtxDiffEditorState()
        assertTrue("equal states must merge", state.canBeMergedWith(KtxDiffEditorState(), FileEditorStateLevel.FULL))
        assertFalse(
            "a different syncViews must not merge",
            state.canBeMergedWith(KtxDiffEditorState(syncViews = false), FileEditorStateLevel.FULL),
        )
        assertFalse(
            "a different side selection must not merge",
            state.canBeMergedWith(KtxDiffEditorState(right = SideSelection(level = 1)), FileEditorStateLevel.FULL),
        )
        val foreign = object : FileEditorState {
            override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean = true
        }
        assertFalse(
            "a foreign FileEditorState must not merge",
            state.canBeMergedWith(foreign, FileEditorStateLevel.FULL),
        )
    }

    // ---------------------------------------------------------------- editor-level state

    fun testEditorGetStateAndSetStateBeforeTextureLoads() {
        // Sides that never get a texture keep the `applySelection` path that only records the
        // selection in `initial`; the editor still exposes a default state and applies sync now.
        val leftFile = addFile("broken-left.ktx", ByteArray(16))
        val rightFile = addFile("broken-right.ktx", ByteArray(16))
        val editor = createEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!

        assertNull("a broken side must not have an image", panel.leftImageOrNull())
        val before = editor.getState(FileEditorStateLevel.FULL) as KtxDiffEditorState
        assertTrue("a fresh editor must report default sync on", before.syncViews)
        assertEquals("a fresh editor must report default left selection", SideSelection(), before.left)
        assertEquals("a fresh editor must report default right selection", SideSelection(), before.right)

        val target = KtxDiffEditorState(
            left = SideSelection(level = 1, channel = "GREEN", scale = 2.5),
            right = SideSelection(channel = "BLUE", scale = 3.5),
            syncViews = false,
        )
        editor.setState(target)
        assertFalse("setState must apply syncViews at once", panel.isSyncEnabled())

        val after = editor.getState(FileEditorStateLevel.FULL) as KtxDiffEditorState
        assertFalse("syncViews=false must be captured before any texture loads", after.syncViews)
        assertEquals("the unloaded side must keep its default capture", SideSelection(), after.left)
        assertEquals("the unloaded side must keep its default capture", SideSelection(), after.right)
    }

    fun testEditorSetStateKeepsPassedStateAsLastStateWhileSidesHaveNoTexture() {
        // Regression (defect B): setState stores the passed state as the inheritable
        // KtxDiffVirtualFile.lastState, but panel.restoreState then fires the onStateChanged
        // echo storm (setSyncEnabled / applySelection), and every storm callback rewrites
        // lastState with the current capture — for a side without a loaded texture that is the
        // default capture (scale forced to 0.0, channel RGB, level 0), wiping the state that
        // was just handed in. The transient "decode still running" window cannot be produced
        // in this test harness (background decodes complete synchronously here), so this test
        // pins the same echo wipe on the permanently texture-less side: broken files never
        // load, which makes the wiped capture deterministic. Everything below is synchronous —
        // the wipe happens inside the setState call on the same EDT turn.
        val leftFile = addFile("broken-left.ktx", ByteArray(16))
        val rightFile = addFile("broken-right.ktx", ByteArray(16))
        val diffFile = KtxDiffVirtualFile(leftFile, rightFile)
        val editor = KtxDiffFileEditor(project, diffFile)
        tracked += editor
        val panel = editor.panelOrNull()!!
        assertTrue(
            "the broken sides must have no texture, otherwise the preload race window applies",
            panel.leftImageOrNull() == null && panel.rightImageOrNull() == null,
        )

        val target = KtxDiffEditorState(
            left = SideSelection(level = 1, channel = "GREEN", scale = 2.5),
            right = SideSelection(channel = "BLUE", scale = 3.5),
            syncViews = false,
        )
        editor.setState(target)

        assertEquals(
            "setState must keep the passed state as the inheritance cache; the restoreState " +
                "state-change echo must not overwrite it with the texture-less sides' default capture",
            target,
            diffFile.lastState,
        )
    }

    fun testEditorSetStateAfterLoadKeepsPendingScale() {
        val leftFile = addFile("mipped-left.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val rightFile = addFile("right.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val editor = createEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)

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
        val captured = editor.getState(FileEditorStateLevel.FULL) as KtxDiffEditorState
        assertEquals("the restored left level must be captured", 1, captured.left.level)
        assertEquals("the restored left channel must be captured", "GREEN", captured.left.channel)
        assertEquals("the restored left scale must be captured", 2.5, captured.left.scale, 1e-9)
        assertEquals("the restored right channel must be captured", "BLUE", captured.right.channel)
        assertEquals("the restored right scale must be captured", 3.5, captured.right.scale, 1e-9)
        assertFalse("the restored syncViews=false must be captured", captured.syncViews)
    }

    fun testEditorSetStateIgnoresForeignState() {
        val leftFile = addFile("mipped-left.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val rightFile = addFile("right.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val editor = createEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)

        val before = editor.getState(FileEditorStateLevel.FULL)
        editor.setState(foreignState())
        assertTrue("a foreign state must not touch the sync toggle", panel.isSyncEnabled())
        assertEquals("a foreign state must leave the captured state unchanged",
            before, editor.getState(FileEditorStateLevel.FULL))
    }

    // ---------------------------------------------------------------- cached state (split/move)

    fun testNewEditorOnSameDiffFileInheritsCachedState() {
        // Scenario 1: the platform reads getState before opening the copy (split/move path).
        val leftFile = addFile("cached-left.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val rightFile = addFile("cached-right.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val diff = KtxDiffVirtualFile(leftFile, rightFile)
        val editor = KtxDiffFileEditor(project, diff)
        tracked += editor
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)

        val target = KtxDiffEditorState(
            left = SideSelection(level = 1, channel = "GREEN", scale = 2.5),
            right = SideSelection(channel = "BLUE", scale = 3.5),
            syncViews = false,
        )
        editor.setState(target)
        awaitCondition("the restored left level must decode") { panel.leftImageOrNull()?.width == 4 }
        assertEquals("the left scale must be captured", 2.5, panel.leftCanvas().currentScale, 1e-9)
        editor.getState(FileEditorStateLevel.FULL)
        editor.dispose()

        val inherited = KtxDiffFileEditor(project, diff)
        tracked += inherited
        val inheritedPanel = inherited.panelOrNull()!!
        assertFalse("the new editor must start with the cached syncViews=false", inheritedPanel.isSyncEnabled())
        awaitBothSides(inheritedPanel)
        inheritedPanel.setSize(1400, 800)
        layoutRecursively(inheritedPanel)
        assertEquals("the cached left level must be restored", 4, inheritedPanel.leftImageOrNull()!!.width)
        val restored = inheritedPanel.captureState()
        assertEquals("the cached left level must be restored", 1, restored.left.level)
        assertEquals("the cached left channel must be restored", "GREEN", restored.left.channel)
        assertEquals("the cached left scale must be restored", 2.5, restored.left.scale, 1e-9)
        assertEquals("the cached right channel must be restored", "BLUE", restored.right.channel)
        assertEquals("the cached right scale must be restored", 3.5, restored.right.scale, 1e-9)
        assertFalse("the cached syncViews=false must be restored", restored.syncViews)

        // Scenario 2: no getState before dispose (openInRightSplit / New Window); the cache is kept
        // fresh by the panel's state change callbacks from UI actions only.
        val eventLeft = addFile("event-left.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8), levels = 3))
        val eventRight = addFile("event-right.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val eventDiff = KtxDiffVirtualFile(eventLeft, eventRight)
        val source = KtxDiffFileEditor(project, eventDiff)
        tracked += source
        val sourcePanel = source.panelOrNull()!!
        awaitBothSides(sourcePanel)
        sourcePanel.setSize(1400, 800)
        layoutRecursively(sourcePanel)

        sourcePanel.setSyncEnabled(false)
        val sides = sidePanelsOf(sourcePanel)
        val leftSide = sides.first { it.canvas === sourcePanel.leftCanvas() }
        val rightSide = sides.first { it.canvas === sourcePanel.rightCanvas() }
        val leftMip = comboOf(leftSide) {
            it.itemCount > 0 && it.getItemAt(0) !is Int && it.getItemAt(0) !is ChannelView
        }
        leftMip.selectedIndex = 1
        awaitCondition("the left side must finish decoding mip level 1") { sourcePanel.leftImageOrNull()?.width == 4 }
        @Suppress("UNCHECKED_CAST")
        val leftChannel = comboOf(leftSide) {
            it.itemCount > 0 && it.getItemAt(0) is ChannelView
        } as JComboBox<ChannelView>
        leftChannel.selectedItem = ChannelView.GREEN
        @Suppress("UNCHECKED_CAST")
        val rightChannel = comboOf(rightSide) {
            it.itemCount > 0 && it.getItemAt(0) is ChannelView
        } as JComboBox<ChannelView>
        rightChannel.selectedItem = ChannelView.BLUE
        sourcePanel.leftCanvas().zoomIn()
        assertTrue("the left canvas must report a real zoomed scale", sourcePanel.leftCanvas().currentScale > 0.0)

        val expected = sourcePanel.captureState()
        assertEquals("the UI action must set mip level 1", 1, expected.left.level)
        assertEquals("the UI action must set the GREEN channel", "GREEN", expected.left.channel)
        assertEquals("the UI action must set the BLUE channel", "BLUE", expected.right.channel)
        assertFalse("the UI action must disable sync", expected.syncViews)
        val expectedScale = expected.left.scale

        source.dispose()
        val copy = KtxDiffFileEditor(project, eventDiff)
        tracked += copy
        val copyPanel = copy.panelOrNull()!!
        assertFalse("the copy must start with the callback-cached syncViews=false", copyPanel.isSyncEnabled())
        awaitBothSides(copyPanel)
        copyPanel.setSize(1400, 800)
        layoutRecursively(copyPanel)
        assertEquals("the callback-cached left level must be restored", 4, copyPanel.leftImageOrNull()!!.width)
        val restoredCopy = copyPanel.captureState()
        assertEquals("the callback-cached left level must be restored", 1, restoredCopy.left.level)
        assertEquals("the callback-cached left channel must be restored", "GREEN", restoredCopy.left.channel)
        assertEquals("the callback-cached right channel must be restored", "BLUE", restoredCopy.right.channel)
        assertEquals("the callback-cached left scale must be restored", expectedScale, restoredCopy.left.scale, 1e-9)
        assertEquals("the callback-cached right scale must be restored", expected.right.scale, restoredCopy.right.scale, 1e-9)
        assertFalse("the callback-cached syncViews=false must be restored", restoredCopy.syncViews)
    }

    fun testFreshDiffFileDefaultsToSyncOn() {
        val leftFile = addFile("fresh-left.ktx", ByteArray(16))
        val rightFile = addFile("fresh-right.ktx", ByteArray(16))

        val firstDiff = KtxDiffVirtualFile(leftFile, rightFile)
        val firstEditor = KtxDiffFileEditor(project, firstDiff)
        tracked += firstEditor
        val firstPanel = firstEditor.panelOrNull()!!
        assertTrue("a new comparison must default to sync on", firstPanel.isSyncEnabled())
        assertEquals("a fresh comparison must expose the default state",
            KtxDiffEditorState(), firstEditor.getState(FileEditorStateLevel.FULL))

        firstEditor.setState(KtxDiffEditorState(syncViews = false))
        assertFalse("setState must apply syncViews=false at once", firstPanel.isSyncEnabled())

        val secondDiff = KtxDiffVirtualFile(leftFile, rightFile)
        val secondEditor = KtxDiffFileEditor(project, secondDiff)
        tracked += secondEditor
        val secondPanel = secondEditor.panelOrNull()!!
        assertTrue("a fresh file pair must still default to sync on", secondPanel.isSyncEnabled())
        val freshState = secondEditor.getState(FileEditorStateLevel.FULL) as KtxDiffEditorState
        assertTrue("a fresh file pair must report default sync on", freshState.syncViews)
        assertEquals("a fresh file pair must report default selections", SideSelection(), freshState.left)
        assertEquals("a fresh file pair must report default selections", SideSelection(), freshState.right)
    }

    fun testApplySelectionWithZeroScaleFitsOnCacheHit() {
        // Minor 4 regression: applySelection with scale <= 0 means fit, and that must win over
        // the keepZoom path of a same-size cache hit in showCurrent.
        val leftFile = addFile("fit-left.ktx2", TestTextures.zstdKtx2(8, 8, gradient(8, 8)))
        val rightFile = addFile("fit-right.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val editor = createEditor(leftFile, rightFile)
        val panel = editor.panelOrNull()!!
        awaitBothSides(panel)
        panel.setSize(1400, 800)
        layoutRecursively(panel)

        val canvas = panel.leftCanvas()
        val leftSide = sidePanelsOf(panel).first { it.canvas === canvas }
        val fitScale = canvas.currentScale
        assertTrue("the loaded left canvas must have a fitted scale", fitScale > 0.0)
        canvas.zoomIn()
        canvas.zoomIn()
        assertTrue(
            "zooming in must change the scale, otherwise the test cannot observe the fit restore",
            canvas.currentScale != fitScale,
        )

        // The same level/layer/face/slice hits the cache with the same image size -> keepZoom.
        leftSide.applySelection(leftSide.captureSide().copy(scale = 0.0))

        assertEquals(
            "scale <= 0 must fit even on a same-size cache hit",
            fitScale,
            canvas.currentScale,
            1e-6,
        )
    }

    // ---------------------------------------------------------------- helpers

    private fun foreignState(): FileEditorState = object : FileEditorState {
        override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean = false
    }

    private fun gradient(width: Int, height: Int): IntArray =
        IntArray(width * height) { i -> (0xFF shl 24) or ((i % width) * 32 shl 16) or ((i / width) * 32 shl 8) or 64 }

    private fun createEditor(left: VirtualFile, right: VirtualFile): KtxDiffFileEditor {
        val editor = KtxDiffFileEditor(project, KtxDiffVirtualFile(left, right))
        tracked += editor
        return editor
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

    private fun sidePanelsOf(diff: KtxDiffPanel): List<KtxDiffSidePanel> =
        descendants(diff).filterIsInstance<KtxDiffSidePanel>().toList()

    private fun comboOf(side: KtxDiffSidePanel, matches: (JComboBox<*>) -> Boolean): JComboBox<*> =
        descendants(side)
            .filterIsInstance<JComboBox<*>>()
            .single { matches(it) }

    private fun addFile(name: String, bytes: ByteArray): VirtualFile {
        val file = File(tempDir, name)
        file.writeBytes(bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
            ?: error("cannot create $name")
    }
}
