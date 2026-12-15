package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel

/**
 * View state of the KTX editor, restored when the tab is reopened.
 *
 * In compare mode the base fields (`level`..`scale`) describe the left side of the comparison
 * and the `compare*` fields the right side. [comparePath] holds the absolute path of the second
 * file; an empty string means single-file mode. A scale of <= 0.0 is treated as "fit".
 */
data class KtxEditorState(
    val level: Int = 0,
    val layer: Int = 0,
    val face: Int = 0,
    val slice: Int = 0,
    val channel: String = "RGB",
    val scale: Double = 0.0,
    val comparePath: String = "",
    val compareLevel: Int = 0,
    val compareLayer: Int = 0,
    val compareFace: Int = 0,
    val compareSlice: Int = 0,
    val compareChannel: String = "RGB",
    val compareScale: Double = 0.0,
    val syncViews: Boolean = false,
) : FileEditorState {

    override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean =
        otherState is KtxEditorState && otherState == this
}
