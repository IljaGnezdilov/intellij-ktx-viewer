package org.cprime.ktxviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBSplitter
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.ui.ImageCanvas
import org.cprime.ktxviewer.ui.KtxToggleButton
import org.cprime.ktxviewer.ui.UvViewSync
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Insets
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Side-by-side comparison of two textures: two independent [KtxDiffSidePanel]s and an optional
 * UV-based view synchronization.
 *
 * Two modes share the panel:
 * - the comparison tab ([KtxDiffFileEditor]) with [showBackButton] `true`: it offers the
 *   "Single view" button wired to [onExit] and caches the captured state on
 *   [KtxDiffVirtualFile.lastState] through [onStateChanged] so a new editor opened by split/move
 *   inherits the selection; the provider never serializes the state, and two split copies keep
 *   independent snapshots;
 * - the platform diff tool ([KtxDiffTool]) with [showBackButton] `false`: the diff window owns the
 *   tab, so the button is hidden and closing the tab is the only way back.
 */
internal class KtxDiffPanel(
    project: Project,
    private val leftFile: VirtualFile,
    private val rightFile: VirtualFile,
    state: KtxDiffEditorState = KtxDiffEditorState(),
    showBackButton: Boolean = true,
) : JPanel(BorderLayout()), Disposable {

    /** Receives the hovered side's status text for the editor's status bar. */
    var onStatusText: ((String) -> Unit)? = null

    /** Invoked by the back-to-single-view button. */
    var onExit: (() -> Unit)? = null

    /** Invoked whenever the view state visible in the UI changes (sync, selection, zoom). */
    var onStateChanged: (() -> Unit)? = null

    private val leftSide = KtxDiffSidePanel(project, leftFile, state.left)
    private val rightSide = KtxDiffSidePanel(project, rightFile, state.right)
    private val splitter = JBSplitter(false, 0.5f)
    private val sync = UvViewSync(leftSide.canvas, rightSide.canvas)
    private val syncToggle = KtxToggleButton(KtxViewerBundle.message("compare.sync"))
    private val sideALabel = KtxViewerBundle.message("compare.sideA")
    private val sideBLabel = KtxViewerBundle.message("compare.sideB")

    /** Retries the initial sync after the panel gets real bounds, then removes itself. */
    private val initialSyncListener = object : ComponentAdapter() {
        override fun componentResized(event: ComponentEvent) {
            if (width <= 0 || height <= 0) return
            removeComponentListener(this)
            if (sync.enabled) {
                sync.syncFromLeft()
                if (sidesSyncable()) initialSyncDone = true
            }
        }
    }

    private var updatingSyncUi = false
    private var settledSides = 0
    private var initialSyncDone = false
    private var restoring = false
    private var disposed = false

    init {
        add(createToolbar(showBackButton), BorderLayout.NORTH)

        splitter.firstComponent = leftSide
        splitter.secondComponent = rightSide
        splitter.setDividerWidth(JBUI.scale(1))
        add(splitter, BorderLayout.CENTER)

        // The side owns only onZoomChanged; the sync and hover callbacks belong here.
        leftSide.canvas.onViewChanged = { sync.syncFromLeft() }
        rightSide.canvas.onViewChanged = { sync.syncFromRight() }
        leftSide.canvas.onPixelHovered = { x, y, argb -> reportHover(sideALabel, x, y, argb, leftSide) }
        rightSide.canvas.onPixelHovered = { x, y, argb -> reportHover(sideBLabel, x, y, argb, rightSide) }

        sync.enabled = state.syncViews
        syncToggle.isSelected = state.syncViews
        addComponentListener(initialSyncListener)

        leftSide.onStateChanged = { if (!restoring) onStateChanged?.invoke() }
        rightSide.onStateChanged = { if (!restoring) onStateChanged?.invoke() }

        // Showing a new image fits it silently (no onViewChanged), so re-sync the other side here.
        leftSide.onImageShown = { if (sync.enabled) sync.syncFromLeft() }
        rightSide.onImageShown = { if (sync.enabled) sync.syncFromRight() }

        // Registered before start() so no side can settle in between.
        leftSide.onFirstImageReady { onSideSettled() }
        leftSide.onFailure { onSideSettled() }
        rightSide.onFirstImageReady { onSideSettled() }
        rightSide.onFailure { onSideSettled() }

        leftSide.start()
        rightSide.start()
    }

    val preferredFocus: JComponent get() = leftSide.canvas

    // ------------------------------------------------------------------ UI construction

    private fun createToolbar(showBackButton: Boolean): JComponent {
        val panel = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        panel.border = JBUI.Borders.empty(4, 6)

        syncToggle.toolTipText = KtxViewerBundle.message("compare.sync.tooltip")
        syncToggle.isFocusable = false
        syncToggle.margin = Insets(2, 8, 2, 8)
        syncToggle.addActionListener { if (!updatingSyncUi) setSyncEnabled(syncToggle.isSelected) }
        panel.add(syncToggle)

        if (showBackButton) {
            val back = JButton(KtxViewerBundle.message("compare.back"))
            back.isFocusable = false
            back.margin = Insets(2, 8, 2, 8)
            back.addActionListener { onExit?.invoke() }
            panel.add(back)
        }

        return panel
    }

    // ------------------------------------------------------------------ sync and side readiness

    internal fun setSyncEnabled(enabled: Boolean) {
        sync.enabled = enabled
        updatingSyncUi = true
        syncToggle.isSelected = enabled
        updatingSyncUi = false
        if (enabled) sync.syncFromLeft()
        if (!restoring) onStateChanged?.invoke()
    }

    internal fun isSyncEnabled(): Boolean = sync.enabled

    private fun onSideSettled() {
        settledSides++
        if (settledSides == 2) tryInitialSync()
    }

    /**
     * Runs the initial sync once both sides have settled: the canvases may still lack bounds
     * (setUvView is a no-op then), so [initialSyncListener] retries while the panel has no size
     * yet. syncFromLeft is idempotent, so repeated attempts are safe.
     */
    private fun tryInitialSync() {
        if (initialSyncDone || !sync.enabled) return
        SwingUtilities.invokeLater {
            if (!disposed && sync.enabled && !initialSyncDone) {
                sync.syncFromLeft()
                if (sidesSyncable()) initialSyncDone = true
            }
        }
    }

    private fun sidesSyncable(): Boolean =
        leftSide.canvas.uvView() != null && rightSide.canvas.uvView() != null

    // ------------------------------------------------------------------ status

    private fun reportHover(label: String, x: Int, y: Int, argb: Int, side: KtxDiffSidePanel) {
        if (x < 0) {
            val image = side.currentImageOrNull()
            val summary = if (image == null) {
                ""
            } else {
                KtxViewerBundle.message("size.format", image.width, image.height) + "  " +
                    KtxViewerBundle.message(if (image.isOpaque) "status.opaque" else "status.alpha")
            }
            onStatusText?.invoke(KtxViewerBundle.message("status.sideSummary", label, summary))
            return
        }
        onStatusText?.invoke(
            KtxViewerBundle.message(
                "status.pixelSide",
                label,
                x,
                y,
                (argb ushr 16) and 0xFF,
                (argb ushr 8) and 0xFF,
                argb and 0xFF,
                (argb ushr 24) and 0xFF,
            ),
        )
    }

    // ------------------------------------------------------------------ state and disposal

    fun captureState(): KtxDiffEditorState = KtxDiffEditorState(
        left = captureSide(leftSide),
        right = captureSide(rightSide),
        syncViews = isSyncEnabled(),
    )

    /**
     * Restores the comparison state: the sync toggle and both sides' selections. A side selection
     * applied before that side has loaded its texture becomes its initial selection; after loading
     * it updates the side's controls, requests the decode and applies the saved scale through the
     * side's pending scale once the decoded image is shown.
     */
    fun restoreState(state: KtxDiffEditorState) {
        // Suppress the state-change echo: it would rewrite lastState with the capture of sides
        // that have not loaded their texture yet, wiping the state being restored.
        restoring = true
        try {
            setSyncEnabled(state.syncViews)
            leftSide.applySelection(state.left)
            rightSide.applySelection(state.right)
        } finally {
            restoring = false
        }
    }

    private fun captureSide(side: KtxDiffSidePanel): SideSelection {
        val selection = side.captureSide()
        return if (side.currentImageOrNull() != null) selection else selection.copy(scale = 0.0)
    }

    internal fun leftImageOrNull(): DecodedImage? = leftSide.currentImageOrNull()

    internal fun rightImageOrNull(): DecodedImage? = rightSide.currentImageOrNull()

    internal fun leftCanvas(): ImageCanvas = leftSide.canvas

    internal fun rightCanvas(): ImageCanvas = rightSide.canvas

    override fun dispose() {
        if (disposed) return
        disposed = true
        onStatusText = null
        onExit = null
        onStateChanged = null
        leftSide.onStateChanged = null
        rightSide.onStateChanged = null
        leftSide.onImageShown = null
        rightSide.onImageShown = null
        leftCanvas().onViewChanged = null
        rightCanvas().onViewChanged = null
        leftCanvas().onPixelHovered = null
        rightCanvas().onPixelHovered = null
        removeComponentListener(initialSyncListener)
        leftSide.dispose()
        rightSide.dispose()
    }
}
