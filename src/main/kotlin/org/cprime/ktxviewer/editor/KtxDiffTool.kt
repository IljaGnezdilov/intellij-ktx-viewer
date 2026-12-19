package org.cprime.ktxviewer.editor

import com.intellij.diff.DiffContext
import com.intellij.diff.DiffTool
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.SuppressiveDiffTool
import com.intellij.diff.contents.DiffContent
import com.intellij.diff.contents.FileContent
import com.intellij.diff.requests.ContentDiffRequest
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.tools.binary.BinaryDiffTool
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBLabel
import org.cprime.ktxviewer.KtxFileType
import org.cprime.ktxviewer.KtxViewerBundle
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Diff tool for KTX textures in platform diffs (Git Log, Local Changes, commit vs working copy):
 * claims requests whose both sides are binary KTX files (a local [FileContent] or a revision
 * materialized by the platform) and shows the same side-by-side [KtxDiffPanel] as the comparison
 * tab. [BinaryDiffTool] is suppressed for those requests so the user does not have to switch from
 * the native binary view.
 *
 * [canShow] inspects file metadata only (type/extension), never bytes or disk: the payloads are
 * decoded lazily by the side panels once the viewer is shown.
 */
class KtxDiffTool : FrameDiffTool, SuppressiveDiffTool {

    override fun getName(): String = KtxViewerBundle.message("diffTool.name")

    override fun canShow(context: DiffContext, request: DiffRequest): Boolean =
        context.project != null && ktxPair(request) != null

    override fun getSuppressedTools(): List<Class<out DiffTool>> =
        listOf(BinaryDiffTool::class.java)

    override fun createComponent(context: DiffContext, request: DiffRequest): KtxDiffViewer {
        val project = context.project ?: throw IllegalArgumentException("KTX diff needs a project")
        val (left, right) = ktxPair(request) ?: throw IllegalArgumentException(request.toString())
        return KtxDiffViewer(project, left, right)
    }

    internal companion object {
        /** The request's two sides as byte-carrying files; null when the request is not ours. */
        internal fun ktxPair(request: DiffRequest): Pair<VirtualFile, VirtualFile>? {
            if (request !is ContentDiffRequest) return null
            val contents = request.contents
            if (contents.size != 2) return null
            val left = ktxFile(contents[0]) ?: return null
            val right = ktxFile(contents[1]) ?: return null
            return left to right
        }

        /**
         * The VirtualFile of a byte-backed FileContent with a KTX type/extension; otherwise null.
         * The extension is null for a name without a dot, so it is never dereferenced directly.
         */
        internal fun ktxFile(content: DiffContent): VirtualFile? {
            if (content !is FileContent) return null
            val file = content.file
            if (!file.isValid || file.isDirectory) return null
            val ktx = file.fileType === KtxFileType.INSTANCE ||
                file.extension?.equals("ktx", ignoreCase = true) == true ||
                file.extension?.equals("ktx2", ignoreCase = true) == true
            return if (ktx) file else null
        }
    }
}

/**
 * Platform diff viewer around a [KtxDiffPanel] with the "Single view" button hidden: the diff
 * window owns the tab, so closing it is the only way back. The panel starts decoding both sides
 * itself; the viewer only adds the status line and forwards the panel's hover text there.
 */
class KtxDiffViewer(
    project: Project,
    leftFile: VirtualFile,
    rightFile: VirtualFile,
) : FrameDiffTool.DiffViewer {

    private val panel = KtxDiffPanel(project, leftFile, rightFile, KtxDiffEditorState(), showBackButton = false)
    private val statusLabel = JBLabel("")
    private val root = JPanel(BorderLayout())
    private var disposed = false

    init {
        panel.onStatusText = { statusLabel.text = it }
        root.add(panel, BorderLayout.CENTER)
        root.add(statusLabel, BorderLayout.SOUTH)
    }

    override fun getComponent(): JComponent = root

    override fun getPreferredFocusedComponent(): JComponent = panel.preferredFocus

    override fun init(): FrameDiffTool.ToolbarComponents = FrameDiffTool.ToolbarComponents()

    override fun dispose() {
        if (disposed) return
        disposed = true
        panel.onStatusText = null
        panel.dispose()
    }

    /** Test hook: the live diff panel, `null` once the viewer has been disposed. */
    internal fun panelOrNull(): KtxDiffPanel? = if (disposed) null else panel
}
