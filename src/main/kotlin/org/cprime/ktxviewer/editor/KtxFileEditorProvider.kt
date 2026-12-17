package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.ktxviewer.KtxFileType

/**
 * Claims `.ktx` and `.ktx2` files for the texture viewer. The extension itself is registered by
 * [org.cprime.ktxviewer.KtxFileType]; the editor stays extension based so that, if another plugin
 * wins the file type association, the viewer is still reachable through "Open In".
 */
class KtxFileEditorProvider : FileEditorProvider, DumbAware {

    override fun accept(project: Project, file: VirtualFile): Boolean =
        file !is KtxDiffVirtualFile &&
            !file.isDirectory &&
            (file.fileType === KtxFileType.INSTANCE || isTextureExtension(file.extension))

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = KtxFileEditor(project, file)

    override fun getEditorTypeId(): String = "ktx-viewer"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.PLACE_BEFORE_DEFAULT_EDITOR

    private fun isTextureExtension(extension: String?): Boolean {
        val value = extension ?: return false
        return value.equals("ktx", ignoreCase = true) || value.equals("ktx2", ignoreCase = true)
    }
}
