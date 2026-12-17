package org.cprime.ktxviewer.editor

import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.projectView.impl.AbstractProjectViewPane
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileSystemItem
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.tree.TreePath

/**
 * Wrapper around the platform "Compare File Paths" action (`CompareTwoFiles`, bound to Ctrl+D in
 * the default keymap). It is installed by [KtxCompareActionInstaller] in place of the original
 * action, so the shortcut and any user remap of that action id reach this class:
 *
 * - [update] always delegates to the original action, so the presentation never drifts from the
 *   platform's own visibility/enabled logic.
 * - [actionPerformed] opens [KtxDiffVirtualFile] only when exactly two KTX textures are selected
 *   in the Project view; in every other context (another selection, another view, directories,
 *   non-textures) it delegates to the original action unchanged.
 *
 * The left side of the comparison is the selection anchor and the right side is the selection
 * lead; if the tree paths cannot be resolved to the selected pair, the order of the platform's
 * `VIRTUAL_FILE_ARRAY` is used.
 */
internal class KtxCompareFilesAction(
    private val original: AnAction,
    private val projectViewTree: (Project) -> JTree? = { project ->
        ProjectView.getInstance(project).currentProjectViewPane?.tree
    },
) : AnAction(), DumbAware {

    init {
        templatePresentation.copyFrom(original.templatePresentation)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        original.update(event)
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project
        if (project != null) {
            val pair = findTexturePair(event, project, projectViewTree)
            if (pair != null) {
                openTextureCompare(project, pair.first, pair.second)
                return
            }
        }
        original.actionPerformed(event)
    }

    /**
     * Returns the two selected textures as `left to right` (`anchor to lead`), or `null` when the
     * event is not exactly two distinct KTX textures selected inside the Project view tree.
     */
    internal fun findTexturePair(
        event: AnActionEvent,
        project: Project,
        projectViewTree: (Project) -> JTree?,
    ): Pair<VirtualFile, VirtualFile>? {
        val context = event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT) ?: return null
        val tree = projectViewTree(project) ?: return null
        if (context !== tree && !SwingUtilities.isDescendingFrom(context, tree)) return null

        val files = event.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY) ?: return null
        if (files.size != 2) return null
        val first = files[0]
        val second = files[1]
        if (first === second || first.path == second.path) return null
        if (!isKtxTextureFile(first) || !isKtxTextureFile(second)) return null

        val anchorFile = tree.anchorSelectionPath?.let { virtualFileFromTreePath(it) }
        val leadFile = tree.leadSelectionPath?.let { virtualFileFromTreePath(it) }
        if (anchorFile != null && leadFile != null &&
            setOf(anchorFile.path, leadFile.path) == setOf(first.path, second.path)
        ) {
            return anchorFile to leadFile
        }
        return first to second
    }

    /**
     * Resolves a Project view tree path to its [VirtualFile]. The platform's
     * [AbstractProjectViewPane.extractValueFromNode] unwraps the node's user object (a
     * [VirtualFile], a PSI item or a tree node descriptor); the result is mapped to a file.
     */
    internal fun virtualFileFromTreePath(path: TreePath): VirtualFile? =
        when (val value = AbstractProjectViewPane.extractValueFromNode(path.lastPathComponent)) {
            is VirtualFile -> value
            is PsiFileSystemItem -> value.virtualFile
            else -> null
        }

    internal fun isKtxTextureFile(file: VirtualFile): Boolean {
        if (!file.isValid || file.isDirectory) return false
        val extension = file.extension ?: return false
        return extension.equals("ktx", ignoreCase = true) || extension.equals("ktx2", ignoreCase = true)
    }

    /**
     * Opens a fresh comparison tab for the pair and returns its synthetic file. Duplicate tabs are
     * not searched for: every Ctrl+D on a KTX pair opens its own comparison.
     */
    internal fun openTextureCompare(
        project: Project,
        left: VirtualFile,
        right: VirtualFile,
    ): KtxDiffVirtualFile {
        val diffFile = KtxDiffVirtualFile(left, right)
        // The headless test editor manager looks the provider up from the file's user data instead
        // of the FileEditorProvider extension point; the platform's own JComponentEditorProvider
        // does the same in unit tests.
        if (ApplicationManager.getApplication().isUnitTestMode) {
            diffFile.putUserData(FileEditorProvider.KEY, KtxDiffFileEditorProvider())
        }
        // FileEditorManager.openFile is deprecated since 263 and its replacement requestOpenFile
        // is not signature-compatible with 252; navigation through OpenFileDescriptor is the
        // stable non-deprecated way to open the file and focus its editor across 252-263.
        OpenFileDescriptor(project, diffFile).navigate(true)
        return diffFile
    }
}
