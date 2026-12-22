package org.cprime.ktxviewer.editor

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffContext
import com.intellij.diff.DiffManagerEx
import com.intellij.diff.DiffTool
import com.intellij.diff.contents.DiffContent
import com.intellij.diff.contents.DocumentContentImpl
import com.intellij.diff.contents.EmptyContent
import com.intellij.diff.contents.FileContent
import com.intellij.diff.requests.MessageDiffRequest
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.binary.BinaryDiffTool
import com.intellij.diff.tools.simple.SimpleDiffTool
import com.intellij.diff.util.DiffUtil
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBSlider
import org.cprime.ktxviewer.KtxFileType
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.ui.ImageCanvas
import org.cprime.ktxviewer.ui.KtxColorSwatchButton
import org.cprime.ktxviewer.ui.KtxRadioButton
import org.cprime.ktxviewer.ui.KtxToggleButton
import org.cprime.ktxviewer.ui.KtxToolbarLayout
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.JButton
import javax.swing.SwingUtilities

/**
 * Acceptance tests for the KTX Viewer's presence in the platform diffs (the VCS diff tabs):
 * [KtxDiffTool] must claim KTX pairs inside a [com.intellij.diff.requests.ContentDiffRequest]
 * (Git Log revisions, commit vs commit, commit vs working copy, ...), suppress
 * [BinaryDiffTool] and embed a [KtxDiffPanel] with the Single view button hidden (the mode
 * controls stay in its top toolbar) into the diff window.
 *
 * Contract under test (architect plan, section 5):
 * - `canShow` is true only for two-content requests whose both sides are [FileContent] of a KTX
 *   file (a local file or a binary revision from `DiffContentFactory.createBinary`); false for
 *   mixed pairs, [EmptyContent] sides, [com.intellij.diff.contents.DocumentContent] sides (even
 *   tagged with the KTX file type, the Local History case), three-content (merge) requests,
 *   non-content requests and a null-project context. `canShow` must not read bytes or disk.
 * - `getName()` resolves the `diffTool.name` bundle key; `getSuppressedTools()` returns exactly
 *   [BinaryDiffTool]; [DiffUtil.filterSuppressedTools] drops the binary tool whenever the KTX
 *   tool is in the list (any order) and leaves a list without it untouched.
 * - `createComponent` embeds a [KtxDiffPanel] that syncs views by default, creates the top
 *   toolbar with the mode controls and no back button (the sync toggle leads the right side
 *   toolbar), focuses the panel's preferred component, answers
 *   `init()` with toolbar components and feeds a SOUTH status label from the panel's hover text;
 *   both revision sides decode exactly like a local pair.
 * - `dispose` is safe before and after the decode and twice in a row; `panelOrNull()` is null
 *   once disposed and the status callback is detached.
 * - The tool is registered in the `com.intellij.diff.DiffTool` extension point and offered
 *   before [BinaryDiffTool] by [DiffManagerEx.getDiffTools].
 * - The viewer component paints offscreen; the render lands in `build/reports/render/diff-tool.png`.
 */
class KtxDiffToolTest : BasePlatformTestCase() {

    private lateinit var tempDir: File
    private val tracked = mutableListOf<Disposable>()

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-viewer-diff-tool-test").toFile()
    }

    override fun tearDown() {
        try {
            // Viewers dispose twice on purpose in some tests; tearDown repeats it like any other caller.
            tracked.forEach { it.dispose() }
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    // ---------------------------------------------------------------- canShow: accepted pairs

    fun testCanShowAcceptsLocalKtxFilePair() {
        val left = addFile("left.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = addFile("right.KTX2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val leftContent = DiffContentFactory.getInstance().create(project, left)
        val rightContent = DiffContentFactory.getInstance().create(project, right)
        assertTrue(
            "a binary KTX file must materialize as FileContent for the tool to read it",
            leftContent is FileContent,
        )
        assertTrue(
            "a binary KTX2 file must materialize as FileContent for the tool to read it",
            rightContent is FileContent,
        )
        val request = SimpleDiffRequest("local pair", leftContent, rightContent, "left.ktx", "right.KTX2")
        assertTrue(
            "a local KTX/KTX2 pair must be claimed by the KTX diff tool",
            KtxDiffTool().canShow(contextFor(project), request),
        )
    }

    fun testCanShowAcceptsBinaryRevisionPair() {
        // Git-style revisions: the platform materializes the revision bytes into a binary light
        // file (DiffContentFactoryImpl.createBinary), so both sides are FileContent too.
        val left = revisionContent("HEAD~1.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = revisionContent("HEAD.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        assertTrue(
            "a binary revision must materialize as FileContent",
            left is FileContent && right is FileContent,
        )
        val request = SimpleDiffRequest("revision pair", left, right, "HEAD~1", "HEAD")
        assertTrue(
            "a revision KTX pair (Git log, commit vs commit, ...) must be claimed",
            KtxDiffTool().canShow(contextFor(project), request),
        )
    }

    // ---------------------------------------------------------------- canShow: rejected requests

    fun testCanShowRejectsMixedPairs() {
        val tool = KtxDiffTool()
        val context = contextFor(project)
        val ktx = DiffContentFactory.getInstance()
            .create(project, addFile("texture.ktx", TestTextures.rgba8(4, 4, gradient(4, 4))))
        val json = DiffContentFactory.getInstance().create(project, "{\"atlas\": 1}")
        val otherBinary = DiffContentFactory.getInstance().createBinary(
            project,
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            UnknownFileType.INSTANCE,
            "photo.png",
        )

        assertFalse(
            "KTX vs a text/JSON DocumentContent must not be claimed",
            tool.canShow(context, SimpleDiffRequest("mixed", ktx, json, "texture.ktx", "data.json")),
        )
        assertFalse(
            "KTX vs a non-KTX binary FileContent must not be claimed",
            tool.canShow(context, SimpleDiffRequest("mixed", ktx, otherBinary, "texture.ktx", "photo.png")),
        )
        assertFalse(
            "a pair without any KTX side must not be claimed",
            tool.canShow(context, SimpleDiffRequest("mixed", json, otherBinary, "data.json", "photo.png")),
        )
    }

    fun testCanShowRejectsNonKtxFileWithoutExtension() {
        // A FileContent whose name has no dot has a null extension (platform type, not @Nullable in
        // 251+): the extension check must not throw and must reject the non-KTX side.
        val tool = KtxDiffTool()
        val context = contextFor(project)
        val ktx = DiffContentFactory.getInstance()
            .create(project, addFile("texture.ktx", TestTextures.rgba8(4, 4, gradient(4, 4))))
        val blob = DiffContentFactory.getInstance().createBinary(
            project,
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
            UnknownFileType.INSTANCE,
            "blob",
        )
        assertTrue(
            "an extensionless binary must materialize as FileContent",
            blob is FileContent,
        )
        assertFalse(
            "KTX vs an extensionless non-KTX binary must not be claimed",
            tool.canShow(context, SimpleDiffRequest("no ext", ktx, blob, "texture.ktx", "blob")),
        )
        assertFalse(
            "an extensionless non-KTX binary vs KTX must not be claimed",
            tool.canShow(context, SimpleDiffRequest("no ext", blob, ktx, "blob", "texture.ktx")),
        )
    }

    fun testCanShowRejectsSingleContentRequest() {
        val ktx = revisionContent("single.ktx", TestTextures.rgba8(4, 4, gradient(4, 4)))
        assertFalse(
            "a one-content request must not be claimed",
            KtxDiffTool().canShow(
                contextFor(project),
                SimpleDiffRequest("single", listOf(ktx), listOf("single.ktx")),
            ),
        )
    }

    fun testCanShowRejectsEmptyContentSides() {
        val tool = KtxDiffTool()
        val context = contextFor(project)
        val empty: EmptyContent = DiffContentFactory.getInstance().createEmpty()
        val ktx = DiffContentFactory.getInstance()
            .create(project, addFile("texture.ktx", TestTextures.rgba8(4, 4, gradient(4, 4))))

        assertFalse(
            "KTX vs EmptyContent (file addition) must not be claimed",
            tool.canShow(context, SimpleDiffRequest("add", ktx, empty, "texture.ktx", "")),
        )
        assertFalse(
            "EmptyContent vs KTX (file deletion) must not be claimed",
            tool.canShow(context, SimpleDiffRequest("delete", empty, ktx, "", "texture.ktx")),
        )
        assertFalse(
            "two empty sides must not be claimed",
            tool.canShow(context, SimpleDiffRequest("none", empty, empty, "", "")),
        )
    }

    fun testCanShowRejectsDocumentContentsWithKtxName() {
        // Local History style: a revision carried as DocumentContent, even tagged with the KTX
        // file type, must not be claimed - the tool reads FileContent files only.
        val tool = KtxDiffTool()
        val context = contextFor(project)
        val ktxTaggedDoc = DocumentContentImpl(
            project,
            EditorFactory.getInstance().createDocument("bytes of a text revision"),
            KtxFileType.INSTANCE,
        )
        val ktx = DiffContentFactory.getInstance()
            .create(project, addFile("texture.ktx", TestTextures.rgba8(4, 4, gradient(4, 4))))
        val otherDoc = DiffContentFactory.getInstance().create(project, "unrelated text")

        assertFalse(
            "KTX FileContent vs a KTX-tagged DocumentContent must not be claimed",
            tool.canShow(context, SimpleDiffRequest("history", ktx, ktxTaggedDoc, "texture.ktx", "Local History")),
        )
        assertFalse(
            "two DocumentContents must not be claimed",
            tool.canShow(context, SimpleDiffRequest("history", ktxTaggedDoc, otherDoc, "rev A", "rev B")),
        )
    }

    fun testCanShowRejectsThreeContentRequest() {
        val tool = KtxDiffTool()
        val context = contextFor(project)
        val a = revisionContent("base.ktx", TestTextures.rgba8(4, 4, gradient(4, 4)))
        val b = revisionContent("mid.ktx", TestTextures.rgba8(4, 4, gradient(4, 4)))
        val c = revisionContent("head.ktx2", TestTextures.rgba8(6, 6, gradient(6, 6)))
        assertFalse(
            "a three-content (merge) request must not be claimed",
            tool.canShow(context, SimpleDiffRequest("merge", a, b, c, "base", "mid", "head")),
        )
    }

    fun testCanShowRejectsNonContentRequest() {
        assertFalse(
            "a MessageDiffRequest must not be claimed",
            KtxDiffTool().canShow(contextFor(project), MessageDiffRequest("nothing to compare")),
        )
    }

    fun testCanShowRejectsNullProjectContext() {
        val left = revisionContent("a.ktx", TestTextures.rgba8(4, 4, gradient(4, 4)))
        val right = revisionContent("b.ktx", TestTextures.rgba8(4, 4, gradient(4, 4)))
        assertFalse(
            "a diff context without a project must not be claimed",
            KtxDiffTool().canShow(contextFor(null), SimpleDiffRequest("no project", left, right, "a", "b")),
        )
    }

    // ---------------------------------------------------------------- name and suppression

    fun testToolNameComesFromBundle() {
        val name = KtxDiffTool().getName()
        assertTrue("the tool name must not be blank", name.isNotBlank())
        assertEquals(
            "the tool name must resolve the diffTool.name bundle key",
            KtxViewerBundle.message("diffTool.name"),
            name,
        )
    }

    fun testSuppressesBinaryDiffTool() {
        val tool = KtxDiffTool()
        assertEquals(
            "the tool must suppress exactly the platform binary diff tool",
            listOf(BinaryDiffTool::class.java),
            tool.getSuppressedTools(),
        )

        // The platform applies the suppression after the tool-order pass (DiffUtil.filterSuppressedTools
        // matches the concrete tool classes), so any order must drop the binary tool.
        val ktxFirst: List<DiffTool> = listOf(tool, BinaryDiffTool.INSTANCE)
        val filteredKtxFirst = DiffUtil.filterSuppressedTools(ktxFirst)
        assertEquals("the binary tool must be suppressed behind the KTX tool", 1, filteredKtxFirst.size)
        assertSame("the surviving tool must be the KTX tool", tool, filteredKtxFirst.single())

        val binaryFirst: List<DiffTool> = listOf(BinaryDiffTool.INSTANCE, tool)
        val filteredBinaryFirst = DiffUtil.filterSuppressedTools(binaryFirst)
        assertEquals("the binary tool must be suppressed even when it comes first", 1, filteredBinaryFirst.size)
        assertSame("the surviving tool must be the KTX tool", tool, filteredBinaryFirst.single())

        val withoutKtx: List<DiffTool> = listOf(SimpleDiffTool.INSTANCE, BinaryDiffTool.INSTANCE)
        val unchanged = DiffUtil.filterSuppressedTools(withoutKtx)
        assertEquals("a list without the KTX tool must pass through unchanged", withoutKtx, unchanged)
    }

    // ---------------------------------------------------------------- createComponent

    fun testCreateComponentEmbedsDiffPanelWithoutBackButton() {
        val leftBytes = TestTextures.rgba8(8, 8, gradient(8, 8))
        val rightBytes = TestTextures.zstdKtx2(16, 4, gradient(16, 4))
        val request = SimpleDiffRequest(
            "KTX revisions",
            revisionContent("old.ktx", leftBytes),
            revisionContent("new.ktx2", rightBytes),
            "old",
            "new",
        )

        val viewer = KtxDiffTool().createComponent(contextFor(project), request)
        tracked += viewer
        val component = viewer.getComponent()
        assertNotNull("the viewer must expose a component", component)

        val diffPanel = descendants(component).filterIsInstance<KtxDiffPanel>().singleOrNull()
        assertNotNull("the diff viewer must embed a KtxDiffPanel", diffPanel)
        diffPanel!!
        assertSame("the live viewer must expose its panel", diffPanel, viewer.panelOrNull())

        assertTrue("the embedded panel must sync views by default", diffPanel.isSyncEnabled())

        val topToolbar = diffPanel.components.firstOrNull() as? Container
        assertTrue(
            "the no-back panel must still create a top toolbar for the mode controls",
            topToolbar?.layout is KtxToolbarLayout,
        )
        assertEquals(
            "the embedded no-back top toolbar must hold only the seven mode controls",
            7,
            topToolbar?.componentCount,
        )
        assertTrue(
            "the Single view button must not exist in the diff context",
            descendants(diffPanel).none { it is JButton && it.icon === AllIcons.Actions.Back },
        )
        val sides = descendants(diffPanel).filterIsInstance<KtxDiffSidePanel>().toList()
        assertEquals("the diff panel must embed exactly two sides", 2, sides.size)
        val rightSide = sides.first { it.canvas === diffPanel.rightCanvas() }
        val rightToolbar = rightSide.components.firstOrNull() as? Container
            ?: error("the right side must start with a toolbar container")
        val top = topToolbar ?: error("the embedded panel must have a top toolbar")

        val rightToggles = rightToolbar.components.filterIsInstance<KtxToggleButton>()
        assertEquals("the right side toolbar must hold the sync toggle", 1, rightToggles.size)
        val toggle = rightToggles.single { it.icon === AllIcons.Diff.ArrowLeftRight }
        assertSame(
            "the toggle must show the sync icon",
            AllIcons.Diff.ArrowLeftRight,
            toggle.icon,
        )
        assertTrue("the toggle must be icon-only", toggle.text.isEmpty())
        assertTrue("the sync toggle must be visible in NORMAL mode", toggle.isVisible)
        assertSame(
            "the sync toggle must be the first component of the right side toolbar",
            toggle,
            rightToolbar.components.first(),
        )

        val topToggles = top.components.filterIsInstance<KtxToggleButton>()
        assertEquals("the top toolbar must hold the subtract toggle", 1, topToggles.size)
        assertSame(
            "the subtract toggle must show the Diff icon",
            AllIcons.Actions.Diff,
            topToggles.single().icon,
        )
        assertTrue("the subtract toggle must be visible in NORMAL mode", topToggles.single().isVisible)
        val swatch = top.components.filterIsInstance<KtxColorSwatchButton>().single()
        assertFalse(
            "the swatch must start hidden in NORMAL mode",
            swatch.isVisible,
        )
        val radios = top.components.filterIsInstance<KtxRadioButton>()
        assertEquals("the top toolbar must hold the three stage radios", 3, radios.size)
        assertTrue("the stage radios must start hidden in NORMAL mode", radios.none { it.isVisible })
        val thresholdSlider = top.components.filterIsInstance<JBSlider>().single()
        assertFalse("the threshold slider must start hidden in NORMAL mode", thresholdSlider.isVisible)

        assertSame(
            "the viewer must focus the panel's preferred component",
            diffPanel.preferredFocus,
            viewer.getPreferredFocusedComponent(),
        )

        val toolbarComponents = viewer.init()
        assertNotNull("init() must return toolbar components", toolbarComponents)

        // Both revision sides decode exactly like a local pair.
        awaitBothSides(diffPanel)
        val leftImage = diffPanel.leftImageOrNull()!!
        assertEquals("the left revision side must decode 8x8", 8, leftImage.width)
        assertEquals("the left revision side must decode 8x8", 8, leftImage.height)
        assertTrue(
            "the left revision pixels must match the source texture",
            leftImage.pixels.contentEquals(gradient(8, 8)),
        )
        val rightImage = diffPanel.rightImageOrNull()!!
        assertEquals("the right revision side must decode 16x4", 16, rightImage.width)
        assertEquals("the right revision side must decode 16x4", 4, rightImage.height)
        assertTrue(
            "the right revision pixels must match the source texture",
            rightImage.pixels.contentEquals(gradient(16, 4)),
        )

        viewer.dispose()
        assertNull("a disposed viewer must expose no panel", viewer.panelOrNull())
        spinEventQueue(5)
        viewer.dispose()
    }

    fun testCreateComponentWiresStatusLine() {
        val request = SimpleDiffRequest(
            "KTX revisions",
            revisionContent("old.ktx", TestTextures.rgba8(8, 8, gradient(8, 8))),
            revisionContent("new.ktx", TestTextures.zstdKtx2(16, 4, gradient(16, 4))),
            "old",
            "new",
        )
        val viewer = KtxDiffTool().createComponent(contextFor(project), request)
        tracked += viewer
        val component = viewer.getComponent()
        val statusLabel = (component.layout as? BorderLayout)
            ?.getLayoutComponent(BorderLayout.SOUTH) as? JBLabel
        assertNotNull("the viewer root must carry a SOUTH status label", statusLabel)

        val diffPanel = panelOf(component)
        awaitBothSides(diffPanel)

        val image = diffPanel.leftImageOrNull()!!
        diffPanel.leftCanvas().onPixelHovered?.invoke(-1, -1, 0)
        val summary = KtxViewerBundle.message("size.format", image.width, image.height) + "  " +
            KtxViewerBundle.message(if (image.isOpaque) "status.opaque" else "status.alpha")
        assertEquals(
            "leaving the left canvas must show the left side summary in the status line",
            KtxViewerBundle.message(
                "status.sideSummary",
                KtxViewerBundle.message("compare.sideA"),
                summary,
            ),
            statusLabel!!.text,
        )
    }

    // ---------------------------------------------------------------- dispose safety

    fun testDisposeWhileLoadingIsSafe() {
        // Bigger textures make it likely a side is still decoding when dispose lands.
        val left = revisionContent("big-left.ktx", TestTextures.rgba8(128, 128, gradient(128, 128)))
        val right = revisionContent("big-right.ktx2", TestTextures.zstdKtx2(128, 128, gradient(128, 128)))
        val viewer = KtxDiffTool().createComponent(
            contextFor(project),
            SimpleDiffRequest("big", left, right, "left", "right"),
        )
        tracked += viewer

        val diffPanel = panelOf(viewer.getComponent())
        assertNotNull("a live viewer must expose its panel", viewer.panelOrNull())
        assertSame("the live viewer must expose the embedded panel", diffPanel, viewer.panelOrNull())

        viewer.dispose()
        assertNull("a disposed viewer must expose no panel", viewer.panelOrNull())
        // Let any callbacks already posted for the disposed viewer run while the test can still
        // report a crash; a second dispose (as tearDown repeats) must also be safe.
        spinEventQueue(50)
        viewer.dispose()
    }

    fun testDisposeAfterReadyIsSafe() {
        val left = revisionContent("a.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = revisionContent("b.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val viewer = KtxDiffTool().createComponent(
            contextFor(project),
            SimpleDiffRequest("ready", left, right, "a", "b"),
        )
        tracked += viewer
        val diffPanel = panelOf(viewer.getComponent())
        awaitBothSides(diffPanel)

        viewer.dispose()
        assertNull("a disposed viewer must expose no panel", viewer.panelOrNull())
        assertNull("the status callback must be detached after dispose", diffPanel.onStatusText)
        spinEventQueue(50)
        viewer.dispose()
    }

    // ---------------------------------------------------------------- registration and order

    fun testDiffToolIsRegisteredInExtensionPoint() {
        val registered = DiffTool.EP_NAME.extensionList.any { it is KtxDiffTool }
        assertTrue(
            "plugin.xml must register KtxDiffTool in the com.intellij.diff.DiffTool extension point, " +
                "found: ${DiffTool.EP_NAME.extensionList}",
            registered,
        )
    }

    fun testDiffToolPrecedesBinaryTool() {
        val tools = DiffManagerEx.getInstance().getDiffTools()
        val binaryIndex = tools.indexOf(BinaryDiffTool.INSTANCE)
        assertTrue("the manager must offer the platform binary tool", binaryIndex >= 0)
        val ktxIndex = tools.indexOfFirst { it is KtxDiffTool }
        assertTrue("KtxDiffTool must be registered, found: $tools", ktxIndex >= 0)
        assertTrue(
            "the KTX diff tool must be offered before the binary tool, got order: $tools",
            ktxIndex in 0 until binaryIndex,
        )
    }

    // ---------------------------------------------------------------- painting

    fun testDiffToolOffscreenRender() {
        val left = revisionContent("old.ktx", TestTextures.rgba8(8, 8, gradient(8, 8)))
        val right = revisionContent("new.ktx2", TestTextures.zstdKtx2(16, 4, gradient(16, 4)))
        val viewer = KtxDiffTool().createComponent(
            contextFor(project),
            SimpleDiffRequest("render", left, right, "old", "new"),
        )
        tracked += viewer
        val component = viewer.getComponent()
        val diffPanel = panelOf(component)
        awaitBothSides(diffPanel)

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
        ImageIO.write(snapshot, "png", File(renderDir, "diff-tool.png"))
        val colors = HashSet<Int>()
        for (y in 0 until 800 step 7) {
            for (x in 0 until 1400 step 7) colors.add(snapshot.getRGB(x, y))
        }
        assertTrue("the diff tool render is unexpectedly flat: ${colors.size} colours", colors.size > 8)

        // Both canvases must be painted with their own revision texture, not a background or
        // each other's.
        val leftColor = sampleCanvasCenter(diffPanel.leftCanvas(), component, snapshot)
        val rightColor = sampleCanvasCenter(diffPanel.rightCanvas(), component, snapshot)
        val nearLeft = neighborhoodColors(gradient(8, 8), 8, 8, 4, 4)
        val nearRight = neighborhoodColors(gradient(16, 4), 16, 4, 8, 2)
        assertTrue("the left sample must show a colour of the 8x8 left texture, got $leftColor", leftColor in nearLeft)
        assertTrue("the right sample must show a colour of the 16x4 right texture, got $rightColor", rightColor in nearRight)
        assertTrue("the two revision sides must render different textures", leftColor != rightColor)

        viewer.dispose()
    }

    // ---------------------------------------------------------------- helpers

    /** A DiffContext for tests: canShow and createComponent read no platform context beyond it. */
    private fun contextFor(contextProject: Project?): DiffContext = object : DiffContext() {
        override fun getProject(): Project? = contextProject
        override fun isWindowFocused(): Boolean = true
        override fun isFocusedInWindow(): Boolean = true
        override fun requestFocusInWindow() {}
    }

    /** A Git-style revision: bytes materialized by the platform into a binary light file. */
    private fun revisionContent(name: String, bytes: ByteArray): DiffContent =
        DiffContentFactory.getInstance().createBinary(project, bytes, KtxFileType.INSTANCE, name)

    private fun panelOf(component: Component): KtxDiffPanel =
        descendants(component).filterIsInstance<KtxDiffPanel>().singleOrNull()
            ?: error("the diff viewer component must embed a KtxDiffPanel")

    /** Same gradient as the compare tests; [DecodedImage.argb] masks the channels. */
    private fun gradient(width: Int, height: Int): IntArray =
        IntArray(width * height) { i -> DecodedImage.argb(0xFF, (i % width) * 32, (i / width) * 32, 64) }

    private fun addFile(name: String, bytes: ByteArray): VirtualFile {
        val file = File(tempDir, name)
        file.writeBytes(bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
            ?: error("cannot create $name")
    }

    private fun awaitBothSides(panel: KtxDiffPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "diff tool decode timed out" },
            { panel.leftImageOrNull() != null && panel.rightImageOrNull() != null },
            20,
        )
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

    private fun layoutRecursively(component: Component) {
        component.doLayout()
        if (component is Container) {
            for (child in component.components) layoutRecursively(child)
        }
    }

    /** The component itself plus every descendant, depth first. */
    private fun descendants(root: Component): Sequence<Component> = sequence {
        yield(root)
        if (root is Container) {
            for (child in root.components) yieldAll(descendants(child))
        }
    }

    private fun sampleCanvasCenter(canvas: ImageCanvas, root: Component, snapshot: BufferedImage): Int {
        val point = SwingUtilities.convertPoint(canvas, canvas.width / 2, canvas.height / 2, root)
        return snapshot.getRGB(point.x, point.y)
    }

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
}
