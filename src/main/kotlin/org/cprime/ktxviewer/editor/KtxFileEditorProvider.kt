package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Claims `.ktx` and `.ktx2` files without registering a competing
 * [com.intellij.openapi.fileTypes.FileType], so other texture plugins are not disturbed.
 */
class KtxFileEditorProvider : FileEditorProvider, DumbAware {

    override fun accept(project: Project, file: VirtualFile): Boolean =
        !file.isDirectory && isTextureExtension(file.extension)

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = KtxFileEditor(project, file)

    override fun getEditorTypeId(): String = "ktx-viewer"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.PLACE_BEFORE_DEFAULT_EDITOR

    private fun isTextureExtension(extension: String?): Boolean {
        val value = extension ?: return false
        return value.equals("ktx", ignoreCase = true) || value.equals("ktx2", ignoreCase = true)
    }
}
