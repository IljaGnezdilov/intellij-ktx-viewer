package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileWithoutContent
import com.intellij.testFramework.LightVirtualFile
import org.cprime.ktxviewer.KtxIcons
import org.cprime.ktxviewer.KtxViewerBundle
import javax.swing.Icon

/**
 * Synthetic file backing the comparison tab: it carries no content of its own, only the two
 * textures being compared. The platform uses the file name as the tab title.
 *
 * A light virtual file is ephemeral by design: the tab is not restored after an IDE restart, and
 * [VirtualFileWithoutContent] tells the platform not to index or read the file. The tab is opened
 * by the compare action in the Project view when exactly two textures are selected; nothing on
 * disk refers to it.
 *
 * [lastState] is an in-memory cache of the tab's latest view state: a new [KtxDiffFileEditor] on
 * the same file (split or move to another tab group, which keeps the same virtual file instance)
 * reads it in its constructor. The cache is never serialized; each split copy keeps its own
 * snapshot and later changes in one copy do not propagate to the other.
 */
internal class KtxDiffVirtualFile(
    val left: VirtualFile,
    val right: VirtualFile,
) : LightVirtualFile(
    KtxViewerBundle.message("compare.tabTitle", left.name, right.name),
    KtxDiffFileType,
    "",
), VirtualFileWithoutContent {

    /**
     * Last view state of the comparison tab, refreshed by [KtxDiffFileEditor.getState] and by the
     * panel's state change callbacks; read by the editor constructor to preserve the selection
     * across split/move. In-memory only.
     */
    internal var lastState: KtxDiffEditorState? = null
}

/**
 * The synthetic comparison file is binary so the IDE never opens its empty payload as text.
 * Its type stays read-only because users cannot associate real files with comparison tabs.
 */
internal object KtxDiffFileType : FileType {

    override fun getName(): String = "KTX Comparison"

    override fun getDescription(): String = "Side-by-side comparison of two KTX textures"

    override fun getDefaultExtension(): String = ""

    override fun getIcon(): Icon = KtxIcons.texture

    override fun isBinary(): Boolean = true

    override fun isReadOnly(): Boolean = true
}
