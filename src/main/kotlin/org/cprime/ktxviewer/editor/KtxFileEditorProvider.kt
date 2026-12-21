package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.ktxviewer.KtxFileType

/**
 * Opens files associated with [KtxFileType], including custom filename patterns. The `.ktx` and
 * `.ktx2` fallback keeps "Open In" available when another plugin owns those extensions.
 */
class KtxFileEditorProvider : FileEditorProvider, DumbAware {

    override fun accept(project: Project, file: VirtualFile): Boolean =
        file !is KtxDiffVirtualFile && !file.isDirectory && KtxFileType.matches(file)

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = KtxFileEditor(project, file)

    override fun getEditorTypeId(): String = "ktx-viewer"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.PLACE_BEFORE_DEFAULT_EDITOR
}
