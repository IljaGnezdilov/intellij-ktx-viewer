package org.cprime.ktxviewer.editor

import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.parse.KtxFormatException
import org.cprime.ktxviewer.parse.UnsupportedTextureException

/** Maps an exception thrown while loading a texture to a (title, text) pair for the error card. */
internal fun describeError(throwable: Throwable): Pair<String, String> = when (throwable) {
    is UnsupportedTextureException -> KtxViewerBundle.message("error.generic") to
        throwable.message.orEmpty()

    is KtxFormatException -> KtxViewerBundle.message("error.notKtx") to
        throwable.message.orEmpty()

    else -> KtxViewerBundle.message("error.generic") to
        (throwable.message ?: throwable.javaClass.simpleName)
}
