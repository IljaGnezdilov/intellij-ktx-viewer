package org.cprime.ktxviewer.editor

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.ktxviewer.TestTextures
import java.awt.Component
import java.io.File
import java.nio.file.Files
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

/**
 * Tests for the wrapper around the platform "Compare File Paths" action: it intercepts exactly a
 * pair of KTX textures selected in the Project view and delegates everything else to the original.
 */
class KtxCompareFilesActionTest : BasePlatformTestCase() {

    private lateinit var tempDir: File

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-viewer-compare-action-test").toFile()
    }

    override fun tearDown() {
        try {
            val manager = FileEditorManager.getInstance(project)
            manager.openFiles.filterIsInstance<KtxDiffVirtualFile>().forEach { manager.closeFile(it) }
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    // ---------------------------------------------------------------- fallback cases

    fun testDelegatesWhenNotInProjectViewTree() {
        val original = RecordingAction()
        val left = addTexture("left.ktx")
        val right = addTexture("right.ktx")
        val testTree = treeOf(left, right)
        val action = KtxCompareFilesAction(original) { testTree.tree }

        val nullContext = eventFor(action, null, arrayOf(left, right))
        assertNull(
            "a null context component must not intercept",
            action.findTexturePair(nullContext, project) { testTree.tree },
        )
        action.actionPerformed(nullContext)
        assertEquals("a null context must delegate to the original", 1, original.performedEvents.size)

        val outsideContext = eventFor(action, JPanel(), arrayOf(left, right))
        assertNull(
            "a context outside the Project view tree must not intercept",
            action.findTexturePair(outsideContext, project) { testTree.tree },
        )
        action.actionPerformed(outsideContext)
        assertEquals("an outside context must delegate to the original", 2, original.performedEvents.size)

        val noTreeAction = KtxCompareFilesAction(original) { null }
        val event = eventFor(noTreeAction, testTree.tree, arrayOf(left, right))
        assertNull(
            "a missing Project view tree must not intercept",
            noTreeAction.findTexturePair(event, project) { null },
        )
        noTreeAction.actionPerformed(event)
        assertEquals("a missing tree must delegate to the original", 3, original.performedEvents.size)

        assertTrue(
            "fallback cases must not open a comparison tab",
            FileEditorManager.getInstance(project).openFiles.filterIsInstance<KtxDiffVirtualFile>().isEmpty(),
        )
    }

    fun testDelegatesForEverySelectionOtherThanAKtxPair() {
        val original = RecordingAction()
        val left = addTexture("a.ktx")
        val right = addTexture("b.ktx2")
        val third = addTexture("c.ktx")
        val text = addFile("note.txt", "text".toByteArray())
        val otherText = addFile("other.txt", "text".toByteArray())
        val directory = addDirectory("folder.ktx")
        val invalid = LightVirtualFile("broken.ktx").apply { setValid(false) }
        val testTree = treeOf(left, right, third, text, otherText, directory, invalid)
        val action = KtxCompareFilesAction(original) { testTree.tree }

        val cases: List<Pair<String, Array<VirtualFile>?>> = listOf(
            "no files" to emptyArray(),
            "one file" to arrayOf(left),
            "two non-KTX files" to arrayOf(text, otherText),
            "three KTX files" to arrayOf(left, right, third),
            "a KTX file and a directory" to arrayOf(left, directory),
            "a KTX file and an invalid file" to arrayOf(left, invalid),
            "the same file twice" to arrayOf(left, left),
            "a missing file array" to null,
        )

        var expectedCalls = 0
        for ((label, files) in cases) {
            val event = eventFor(action, testTree.tree, files)
            assertNull("$label: must not intercept", action.findTexturePair(event, project) { testTree.tree })
            action.actionPerformed(event)
            expectedCalls += 1
            assertEquals("$label: must delegate to the original", expectedCalls, original.performedEvents.size)
        }
        assertTrue(
            "none of the non-pair selections may open a comparison tab",
            FileEditorManager.getInstance(project).openFiles.filterIsInstance<KtxDiffVirtualFile>().isEmpty(),
        )
    }

    // ---------------------------------------------------------------- pair branch

    fun testKtxPairOpensCompareTabInProjectView() {
        assertOpensCompareTab(addTexture("anchor.ktx"), addTexture("lead.ktx2"))
    }

    fun testCustomAssociationOpensCompareTabInProjectView() {
        withKtxExtension("myktx") {
            assertOpensCompareTab(addTexture("left.myktx"), addTexture("right.myktx"))
        }
    }

    private fun assertOpensCompareTab(left: VirtualFile, right: VirtualFile) {
        val original = RecordingAction()
        val testTree = treeOf(left, right)
        testTree.tree.select(testTree.pathOf(left), testTree.pathOf(right))
        val action = KtxCompareFilesAction(original) { testTree.tree }

        // A component inside the Project view tree counts as the Project view as well.
        val context = JPanel().also { testTree.tree.add(it) }
        val event = eventFor(action, context, arrayOf(left, right))

        action.actionPerformed(event)

        assertTrue("the original compare action must not run for a KTX pair", original.performedEvents.isEmpty())
        val manager = FileEditorManager.getInstance(project)
        val diffFile = manager.openFiles.filterIsInstance<KtxDiffVirtualFile>().single()
        assertSame("the anchor must be the left side", left, diffFile.left)
        assertSame("the lead must be the right side", right, diffFile.right)
        val editor = manager.getEditors(diffFile).single()
        assertTrue("the diff tab must open KtxDiffFileEditor, got ${editor::class}", editor is KtxDiffFileEditor)
        assertTrue("the left texture must not open as a single-view tab", manager.getEditors(left).isEmpty())
        assertTrue("the right texture must not open as a single-view tab", manager.getEditors(right).isEmpty())
    }

    fun testSelectionOrderFollowsAnchorAndLead() {
        val original = RecordingAction()
        val a = addTexture("a.ktx")
        val b = addTexture("b.ktx2")
        val testTree = treeOf(a, b)
        val action = KtxCompareFilesAction(original) { testTree.tree }
        val manager = FileEditorManager.getInstance(project)

        // Normal selection order; the platform file array arrives in the opposite order.
        testTree.tree.select(testTree.pathOf(a), testTree.pathOf(b))
        val forward = eventFor(action, testTree.tree, arrayOf(b, a))
        val forwardPair = action.findTexturePair(forward, project) { testTree.tree }
        assertEquals("the anchor must be the left side", a, forwardPair?.first)
        assertEquals("the lead must be the right side", b, forwardPair?.second)
        action.actionPerformed(forward)
        val firstDiff = manager.openFiles.filterIsInstance<KtxDiffVirtualFile>().single()
        assertSame("the anchor must be the left side", a, firstDiff.left)
        assertSame("the lead must be the right side", b, firstDiff.right)

        // Reversed selection order; the platform file array stays in the original order.
        testTree.tree.select(testTree.pathOf(b), testTree.pathOf(a))
        val reversed = eventFor(action, testTree.tree, arrayOf(a, b))
        action.actionPerformed(reversed)
        val diffs = manager.openFiles.filterIsInstance<KtxDiffVirtualFile>()
        assertEquals("each comparison must open its own tab", 2, diffs.size)
        val secondDiff = diffs.first { it !== firstDiff }
        assertSame("the reversed anchor must be the left side", b, secondDiff.left)
        assertSame("the reversed lead must be the right side", a, secondDiff.right)
        assertTrue("the original compare action must not run", original.performedEvents.isEmpty())
    }

    fun testOrderFallsBackToVirtualFileArrayWhenTreePathsDoNotResolve() {
        val original = RecordingAction()
        val a = addTexture("a.ktx")
        val b = addTexture("b.ktx2")
        val (customTree, customPaths) = treeOfUserObjects("not a file", "also not a file")
        customTree.select(customPaths[0], customPaths[1])

        val action = KtxCompareFilesAction(original) { customTree }
        val event = eventFor(action, customTree, arrayOf(a, b))
        assertEquals(
            "unresolvable tree paths must keep the VIRTUAL_FILE_ARRAY order",
            a to b,
            action.findTexturePair(event, project) { customTree },
        )

        action.actionPerformed(event)
        val diff = FileEditorManager.getInstance(project).openFiles
            .filterIsInstance<KtxDiffVirtualFile>().single()
        assertSame("the array order must be the left side", a, diff.left)
        assertSame("the array order must be the right side", b, diff.right)
        assertTrue("the original compare action must not run", original.performedEvents.isEmpty())

        // Tree paths that resolve to a different pair must also fall back to the array order.
        val c = addTexture("c.ktx")
        val d = addTexture("d.ktx2")
        val otherTree = treeOf(c, d)
        otherTree.tree.select(otherTree.pathOf(d), otherTree.pathOf(c))
        val mismatched = eventFor(action, otherTree.tree, arrayOf(a, b))
        assertEquals(
            "tree paths of a different pair must keep the VIRTUAL_FILE_ARRAY order",
            a to b,
            action.findTexturePair(mismatched, project) { otherTree.tree },
        )
    }

    // ---------------------------------------------------------------- helpers under test

    fun testIsKtxTextureFile() {
        val action = KtxCompareFilesAction(RecordingAction()) { null }

        assertTrue(".ktx must be accepted", action.isKtxTextureFile(LightVirtualFile("a.ktx")))
        assertTrue(".ktx2 must be accepted", action.isKtxTextureFile(LightVirtualFile("a.ktx2")))
        assertTrue(".KTX2 must be accepted case-insensitively", action.isKtxTextureFile(LightVirtualFile("a.KTX2")))
        assertTrue(".KtX must be accepted case-insensitively", action.isKtxTextureFile(LightVirtualFile("a.KtX")))
        assertFalse(".txt must be rejected", action.isKtxTextureFile(LightVirtualFile("a.txt")))
        assertFalse("a file without extension must be rejected", action.isKtxTextureFile(LightVirtualFile("ktx")))
        assertFalse("a backup suffix must be rejected", action.isKtxTextureFile(LightVirtualFile("a.ktx.bak")))
        assertFalse("a directory must be rejected", action.isKtxTextureFile(addDirectory("dir.ktx")))
        assertFalse(
            "an invalid file must be rejected",
            action.isKtxTextureFile(LightVirtualFile("dead.ktx").apply { setValid(false) }),
        )
    }

    fun testOpenTextureCompareReturnsNewDiffFilePerCall() {
        val action = KtxCompareFilesAction(RecordingAction()) { null }
        val left = addTexture("a.ktx")
        val right = addTexture("b.ktx2")

        val first = action.openTextureCompare(project, left, right)
        val second = action.openTextureCompare(project, left, right)

        assertNotSame("each call must create a new synthetic file", first, second)
        assertSame("the left file must be kept", left, first.left)
        assertSame("the right file must be kept", right, first.right)
        assertSame("the left file must be kept", left, second.left)
        assertSame("the right file must be kept", right, second.right)

        val manager = FileEditorManager.getInstance(project)
        assertTrue("the first comparison tab must open KtxDiffFileEditor",
            manager.getEditors(first).any { it is KtxDiffFileEditor })
        assertTrue("the second comparison tab must open KtxDiffFileEditor",
            manager.getEditors(second).any { it is KtxDiffFileEditor })
    }

    fun testUpdateDelegatesToOriginal() {
        val original = RecordingAction().apply { templatePresentation.text = "Compare File Paths" }
        val action = KtxCompareFilesAction(original) { null }
        assertEquals(
            "the template presentation must be copied from the original action",
            "Compare File Paths",
            action.templatePresentation.text,
        )
        val event = eventFor(action, JPanel(), arrayOf(addTexture("a.ktx"), addTexture("b.ktx")))

        action.update(event)

        assertEquals("update must call the original exactly once", 1, original.updateCalls)
        assertSame("update must forward the same event to the original", event, original.lastUpdateEvent)
    }

    // ---------------------------------------------------------------- installer guard (regression, not red)

    fun testInstallCompareActionRepeatedCallsDoNotThrowNorReWrap() {
        // KtxCompareActionInstaller must replace "CompareTwoFiles" at most once per classloader:
        // repeated installs (for instance a repeated post-startup) must not throw and must never
        // wrap the wrapper. Regression guard — expected green on the current code.
        val firstError = installCompareActionOffEdt()
        assertNull("the first installCompareAction call must not throw", firstError)
        val secondError = installCompareActionOffEdt()
        assertNull("a repeated installCompareAction call must not throw", secondError)

        val manager = ActionManager.getInstance()
        val installed = manager.getAction("CompareTwoFiles")
        if (installed == null) {
            // CompareTwoFiles is not registered in this lightweight test app: only the
            // no-throw guarantee of the repeated calls is pinned here; the re-wrap check is
            // skipped with this explicit note (the lightweight app has no platform actions).
            return
        }
        val thirdError = installCompareActionOffEdt()
        assertNull("an install with the action already registered must not throw", thirdError)
        val after = manager.getAction("CompareTwoFiles")
        assertSame(
            "a repeated install must keep the same action instance and never wrap the wrapper",
            installed,
            after,
        )
    }

    /**
     * Runs [installCompareAction] off the EDT — like the project activity it serves — and pumps
     * the EDT until the worker finishes, so its internal `invokeAndWait` cannot deadlock on the
     * test thread. Returns the throwable it caught, or `null`.
     */
    private fun installCompareActionOffEdt(): Throwable? {
        var error: Throwable? = null
        val worker = Thread {
            try {
                installCompareAction()
            } catch (throwable: Throwable) {
                error = throwable
            }
        }
        worker.start()
        PlatformTestUtil.waitWithEventsDispatching(
            { "installCompareAction timed out" },
            { !worker.isAlive },
            20,
        )
        worker.join()
        return error
    }

    // ---------------------------------------------------------------- fixtures

    private class RecordingAction : AnAction() {
        var updateCalls = 0
        var lastUpdateEvent: AnActionEvent? = null
        val performedEvents = mutableListOf<AnActionEvent>()

        override fun update(event: AnActionEvent) {
            updateCalls += 1
            lastUpdateEvent = event
        }

        override fun actionPerformed(event: AnActionEvent) {
            performedEvents += event
        }
    }

    private class TestTree(
        val tree: JTree,
        private val paths: Map<VirtualFile, TreePath>,
    ) {
        fun pathOf(file: VirtualFile): TreePath = paths[file] ?: error("no tree node for ${file.name}")
    }

    private fun treeOf(vararg files: VirtualFile): TestTree {
        val root = DefaultMutableTreeNode("root")
        val nodes = files.associateWith { file -> DefaultMutableTreeNode(file).also { root.add(it) } }
        val tree = JTree(DefaultTreeModel(root))
        return TestTree(tree, nodes.mapValues { (_, node) -> TreePath(arrayOf<Any>(root, node)) })
    }

    private fun treeOfUserObjects(vararg userObjects: Any): Pair<JTree, List<TreePath>> {
        val root = DefaultMutableTreeNode("root")
        val nodes = userObjects.map { userObject -> DefaultMutableTreeNode(userObject).also { root.add(it) } }
        val tree = JTree(DefaultTreeModel(root))
        return tree to nodes.map { TreePath(arrayOf<Any>(root, it)) }
    }

    private fun JTree.select(anchor: TreePath?, lead: TreePath?) {
        setAnchorSelectionPath(anchor)
        setLeadSelectionPath(lead)
    }

    private fun eventFor(
        action: AnAction,
        context: Component?,
        files: Array<VirtualFile>?,
    ): AnActionEvent {
        val builder = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
        if (context != null) builder.add(PlatformCoreDataKeys.CONTEXT_COMPONENT, context)
        if (files != null) builder.add(CommonDataKeys.VIRTUAL_FILE_ARRAY, files)
        return AnActionEvent.createEvent(
            action,
            builder.build(),
            null,
            "ProjectView",
            ActionUiKind.NONE,
            null,
        )
    }

    private fun addTexture(name: String): VirtualFile =
        addFile(name, TestTextures.rgba8(4, 4, IntArray(16) { -1 }))

    private fun addFile(name: String, bytes: ByteArray): VirtualFile {
        val file = File(tempDir, name)
        file.writeBytes(bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
            ?: error("cannot create $name")
    }

    private fun addDirectory(name: String): VirtualFile {
        val directory = File(tempDir, name).apply { mkdirs() }
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(directory)
            ?: error("cannot create $name")
    }
}
