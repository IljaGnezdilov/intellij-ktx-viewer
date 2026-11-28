package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import java.beans.PropertyChangeListener
import java.beans.PropertyChangeSupport
import javax.swing.JComponent

/**
 * Read-only texture viewer for a single `.ktx` or `.ktx2` file.
 */
class KtxFileEditor(
    project: Project,
    private val file: VirtualFile,
) : UserDataHolderBase(), FileEditor, DumbAware {

    private val panel = KtxEditorPanel(project, file)
    private val listeners = PropertyChangeSupport(this)

    override fun getComponent(): JComponent = panel

    override fun getFile(): VirtualFile = file

    override fun getPreferredFocusedComponent(): JComponent = panel.preferredFocus

    override fun getName(): String = "KTX Viewer"

    override fun getState(level: FileEditorStateLevel): FileEditorState = panel.captureState()

    override fun setState(state: FileEditorState) = panel.restoreState(state)

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = file.isValid

    override fun addPropertyChangeListener(listener: PropertyChangeListener) {
        listeners.addPropertyChangeListener(listener)
    }

    override fun removePropertyChangeListener(listener: PropertyChangeListener) {
        listeners.removePropertyChangeListener(listener)
    }

    override fun dispose() {
        panel.dispose()
    }
}
