package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Provides the comparison tab for the synthetic [KtxDiffVirtualFile]. Registered in `plugin.xml`
 * without a `fileType` because the provider accepts only that synthetic file; the policy hides
 * every other editor (there is nothing to show the comparison file as but this view).
 *
 * The provider does not serialize the tab state: the platform carries it through
 * [FileEditor.getState]/[FileEditor.setState] and [KtxDiffFileEditor] caches it in
 * [KtxDiffVirtualFile.lastState], so split/move of the tab preserves the selection. The provider
 * has no state callbacks on purpose: `FileEditorProvider.readState(Element, Project, VirtualFile)`
 * is deprecated since 263 and there is no compatible replacement in 251+. The tab is ephemeral: the
 * `mock://` light file is not resolvable after an IDE restart.
 */
class KtxDiffFileEditorProvider : FileEditorProvider, DumbAware {

    override fun accept(project: Project, file: VirtualFile): Boolean = file is KtxDiffVirtualFile

    override fun createEditor(project: Project, file: VirtualFile): FileEditor =
        KtxDiffFileEditor(project, file as KtxDiffVirtualFile)

    override fun getEditorTypeId(): String = "ktx-diff-viewer"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_OTHER_EDITORS
}
