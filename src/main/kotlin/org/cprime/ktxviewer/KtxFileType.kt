package org.cprime.ktxviewer

import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import javax.swing.Icon

/**
 * File type of Khronos texture containers.
 *
 * Binary classification keeps texture bytes out of the text editor. Users can associate
 * custom filename patterns with this type in the IDE. The viewer itself remains read-only.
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

    // FileType.isReadOnly controls the IDE's file type chooser and association settings.
    override fun isReadOnly(): Boolean = false

    companion object {
        @JvmField
        val INSTANCE: KtxFileType = KtxFileType()

        /** Honour user associations and keep the default extensions even if another plugin claims them. */
        internal fun matches(file: VirtualFile): Boolean {
            if (file.fileType === INSTANCE) return true
            val extension = file.extension ?: return false
            return extension.equals("ktx", ignoreCase = true) || extension.equals("ktx2", ignoreCase = true)
        }
    }
}

/** Icons used by the plugin. */
internal object KtxIcons {

    /** 16×16 "block mosaic" icon for `.ktx`/`.ktx2` files. */
    val texture: Icon = IconLoader.getIcon("/icons/ktx.svg", KtxIcons::class.java)
}
