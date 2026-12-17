package org.cprime.ktxviewer.editor

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Replaces the platform "Compare File Paths" action ([COMPARE_ACTION_ID]) with
 * [KtxCompareFilesAction] once the project starts.
 *
 * Ctrl+D is bound in the default keymap directly to that platform action. Registering a separate
 * plugin action on the same shortcut would conflict with the keymap and ignore the user's own
 * bindings; replacing the action by id keeps every binding (including remaps) and lets the
 * wrapper delegate to the original for everything except a pair of KTX textures in the Project
 * view.
 *
 * Installation is one-shot per plugin classloader; if the action has already been replaced (for
 * example after a dynamic plugin reload that kept the wrapped action) the installer leaves it
 * alone instead of wrapping the wrapper.
 */
class KtxCompareActionInstaller : ProjectActivity {

    override suspend fun execute(project: Project) {
        installCompareAction()
    }
}

private const val COMPARE_ACTION_ID = "CompareTwoFiles"

private val LOG = Logger.getInstance(KtxCompareActionInstaller::class.java)

private val compareActionInstalled = AtomicBoolean(false)

internal fun installCompareAction() {
    if (!compareActionInstalled.compareAndSet(false, true)) return
    // replaceAction must run on the EDT, while project activities run off it.
    ApplicationManager.getApplication().invokeAndWait {
        val manager = ActionManager.getInstance()
        val original = manager.getAction(COMPARE_ACTION_ID)
        if (original == null) {
            // Let a later start try again instead of leaving Ctrl+D permanently unintercepted.
            compareActionInstalled.set(false)
            LOG.warn("Action $COMPARE_ACTION_ID not found; KTX compare is not installed")
            return@invokeAndWait
        }
        if (original is KtxCompareFilesAction) return@invokeAndWait
        manager.replaceAction(COMPARE_ACTION_ID, KtxCompareFilesAction(original))
    }
}
