package org.cprime.ktxviewer

import com.intellij.DynamicBundle

/**
 * Localized UI strings. Defaults live in `messages/KtxViewerBundle.properties`,
 * Russian translations in `messages/KtxViewerBundle_ru.properties`.
 */
object KtxViewerBundle {
    private val bundle = DynamicBundle(KtxViewerBundle::class.java, "messages.KtxViewerBundle")

    fun message(key: String): String = bundle.getMessage(key)

    fun message(key: String, vararg params: Any): String = bundle.getMessage(key, *params)
}
