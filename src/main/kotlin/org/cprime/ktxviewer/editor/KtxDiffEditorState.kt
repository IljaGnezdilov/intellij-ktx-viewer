package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel

/**
 * View state of the comparison tab: the selection of each side and whether the views are synced.
 * A scale of <= 0.0 means "fit". Sync is on by default for a new comparison; a restored state
 * keeps its own value.
 */
internal data class KtxDiffEditorState(
    val left: SideSelection = SideSelection(),
    val right: SideSelection = SideSelection(),
    val syncViews: Boolean = true,
) : FileEditorState {

    override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean =
        otherState is KtxDiffEditorState && otherState == this
}
