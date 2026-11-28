package org.cprime.ktxviewer

import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

/**
 * File type of Khronos texture containers.
 *
 * It is deliberately **binary and read-only**: the platform then keeps the files out of indexing
 * and out of the text editor, and it does not try to decode the payload as text. The extension has
 * to be registered at all, otherwise the Project view's "Open" action cannot pick an editor and
 * asks the user to associate the file with a type first.
 *
 * Registration lives in `plugin.xml` (`<fileType … extensions="ktx;ktx2"/>`); the editor itself is
 * still provided by [org.cprime.ktxviewer.editor.KtxFileEditorProvider], so other texture plugins
 * that claim the same extension keep working through "Open In".
 */
class KtxFileType private constructor() : FileType {

    override fun getName(): String = "KTX Texture"

    override fun getDescription(): String = "Khronos KTX or KTX2 texture container"

    override fun getDefaultExtension(): String = "ktx"

    override fun getIcon(): Icon = KtxIcons.texture

    /** Textures are not text: no indexing, no charset detection, no text editor by default. */
    override fun isBinary(): Boolean = true

    override fun isReadOnly(): Boolean = true

    companion object {
        @JvmField
        val INSTANCE: KtxFileType = KtxFileType()
    }
}

/** Icons used by the plugin. */
internal object KtxIcons {

    /** 16×16 "block mosaic" icon for `.ktx`/`.ktx2` files. */
    val texture: Icon = IconLoader.getIcon("/icons/ktx.svg", KtxIcons::class.java)
}
