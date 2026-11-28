package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel

/** View state of the KTX editor, restored when the tab is reopened. */
data class KtxEditorState(
    val level: Int = 0,
    val layer: Int = 0,
    val face: Int = 0,
    val slice: Int = 0,
    val channel: String = "RGB",
    val scale: Double = 0.0,
) : FileEditorState {

    override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean =
        otherState is KtxEditorState && otherState == this
}
