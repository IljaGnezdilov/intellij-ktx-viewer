package org.cprime.ktxviewer.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBLabel
import java.awt.BorderLayout
import java.beans.PropertyChangeListener
import java.beans.PropertyChangeSupport
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Editor of the comparison tab. The tab is backed by the synthetic [KtxDiffVirtualFile] (a light
 * virtual file without content): it is ephemeral by design and never restored after an IDE
 * restart. The editor shows a [KtxDiffPanel] over the pair's two files plus a status line, and
 * its provider uses [com.intellij.openapi.fileEditor.FileEditorPolicy.HIDE_OTHER_EDITORS] because
 * the synthetic file has no other meaningful view.
 *
 * State transfer (split, move to another tab group) goes through [getState]/[setState]: the state
 * is cached in [KtxDiffVirtualFile.lastState] and a new editor for the same file inherits it in
 * its constructor. The provider does not serialize the state; the cache is in-memory only, and
 * two copies of a split are independent snapshots (later changes in one do not propagate to the
 * other); while several copies of the tab are alive, they all write the same [lastState]
 * (last-writer-wins), so a future editor inherits the state of whichever copy wrote last, and
 * the cache is read only in the constructor, so the behavior stays coherent and nothing is lost.
 */
internal class KtxDiffFileEditor(
    val project: Project,
    val diffFile: KtxDiffVirtualFile,
) : UserDataHolderBase(), FileEditor, DumbAware {

    private val panel = KtxDiffPanel(
        project,
        diffFile.left,
        diffFile.right,
        diffFile.lastState ?: KtxDiffEditorState(),
    )
    private val statusLabel = JBLabel("")
    private val root = JPanel(BorderLayout())
    private val listeners = PropertyChangeSupport(this)
    private var disposed = false

    init {
        panel.onStatusText = { statusLabel.text = it }
        panel.onStateChanged = { if (!disposed) diffFile.lastState = panel.captureState() }
        panel.onExit = {
            ApplicationManager.getApplication().invokeLater {
                if (disposed) return@invokeLater
                val manager = FileEditorManager.getInstance(project)
                manager.closeFile(diffFile)
                // Same non-deprecated navigation path as KtxCompareFilesAction.openTextureCompare:
                // FileEditorManager.openFile is deprecated since 263, its replacement has an
                // incompatible signature in 251+, so OpenFileDescriptor is the stable API.
                OpenFileDescriptor(project, diffFile.left).navigate(true)
            }
        }
        root.add(panel, BorderLayout.CENTER)
        root.add(statusLabel, BorderLayout.SOUTH)
    }

    override fun getComponent(): JComponent = root

    override fun getFile(): VirtualFile = diffFile

    override fun getPreferredFocusedComponent(): JComponent = panel.preferredFocus

    override fun getName(): String = "KTX Compare"

    override fun getState(level: FileEditorStateLevel): FileEditorState {
        val state = panel.captureState()
        diffFile.lastState = state
        return state
    }

    override fun setState(state: FileEditorState) {
        if (state !is KtxDiffEditorState) return
        diffFile.lastState = state
        panel.restoreState(state)
    }

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = diffFile.isValid

    override fun addPropertyChangeListener(listener: PropertyChangeListener) {
        listeners.addPropertyChangeListener(listener)
    }

    override fun removePropertyChangeListener(listener: PropertyChangeListener) {
        listeners.removePropertyChangeListener(listener)
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        panel.onStateChanged = null
        panel.dispose()
        // diffFile.lastState stays: the new editor of split/move reads it from the still-live file.
    }

    /** Test hook: the live comparison panel, `null` once the editor has been disposed. */
    internal fun panelOrNull(): KtxDiffPanel? = if (disposed) null else panel
}
