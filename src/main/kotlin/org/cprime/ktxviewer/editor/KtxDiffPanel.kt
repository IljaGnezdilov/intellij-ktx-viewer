package org.cprime.ktxviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBSplitter
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.ui.ImageCanvas
import org.cprime.ktxviewer.ui.UvViewSync
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Insets
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.SwingUtilities

/**
 * Side-by-side comparison of two textures: two independent [KtxDiffSidePanel]s and an optional
 * UV-based view synchronization. Lives as a card inside [KtxEditorPanel] (compare mode); the
 * single-view pipeline is untouched.
 */
class KtxDiffPanel(
    project: Project,
    private val rightFile: VirtualFile,
    leftFile: VirtualFile,
    state: KtxEditorState,
    private val silentFallback: Boolean,
) : JPanel(BorderLayout()), Disposable {

    /** Receives the hovered side's status text for the editor's status bar. */
    var onStatusText: ((String) -> Unit)? = null

    /** Invoked by the back-to-single-view button. */
    var onExit: (() -> Unit)? = null

    /**
     * Invoked when a side fails to load, only when [silentFallback] is true, at most once per
     * panel. If a side has already failed synchronously — in headless test mode background tasks
     * run to completion inside the constructor, before any listener can be attached — assigning
     * this property fires the callback immediately; once delivered (from [onSideFailed] or from
     * an earlier assignment) the flag permanently disarms the setter, and [dispose] disarms it
     * too, so no assignment — before or after disposal — can fire it again.
     */
    var onSilentFallback: (() -> Unit)? = null
        set(value) {
            field = value
            if (value != null && fallbackFired && !fallbackCallbackDelivered) {
                fallbackCallbackDelivered = true
                value.invoke()
            }
        }

    private val leftSide = KtxDiffSidePanel(
        project,
        leftFile,
        SideSelection(state.level, state.layer, state.face, state.slice, state.channel, state.scale),
    )
    private val rightSide = KtxDiffSidePanel(
        project,
        rightFile,
        SideSelection(
            state.compareLevel,
            state.compareLayer,
            state.compareFace,
            state.compareSlice,
            state.compareChannel,
            state.compareScale,
        ),
    )
    private val splitter = JBSplitter(false, 0.5f)
    private val sync = UvViewSync(leftSide.canvas, rightSide.canvas)
    private val syncToggle = JToggleButton(KtxViewerBundle.message("compare.sync"))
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
    private var fallbackFired = false
    private var fallbackCallbackDelivered = false
    private var disposed = false

    init {
        add(createToolbar(), BorderLayout.NORTH)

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
        syncToggle.isSelected = sync.enabled
        addComponentListener(initialSyncListener)

        // Registered before start() so no side can settle in between.
        leftSide.onFirstImageReady { onSideSettled() }
        leftSide.onFailure { onSideFailed() }
        rightSide.onFirstImageReady { onSideSettled() }
        rightSide.onFailure { onSideFailed() }

        leftSide.start()
        rightSide.start()
    }

    // ------------------------------------------------------------------ UI construction

    private fun createToolbar(): JComponent {
        val panel = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        panel.border = JBUI.Borders.empty(4, 6)

        syncToggle.toolTipText = KtxViewerBundle.message("compare.sync.tooltip")
        syncToggle.isFocusable = false
        syncToggle.margin = Insets(2, 8, 2, 8)
        syncToggle.addActionListener { if (!updatingSyncUi) setSyncEnabled(syncToggle.isSelected) }
        panel.add(syncToggle)

        val back = JButton(KtxViewerBundle.message("compare.back"))
        back.isFocusable = false
        back.margin = Insets(2, 8, 2, 8)
        back.addActionListener { onExit?.invoke() }
        panel.add(back)

        return panel
    }

    // ------------------------------------------------------------------ sync and side readiness

    internal fun setSyncEnabled(enabled: Boolean) {
        sync.enabled = enabled
        updatingSyncUi = true
        syncToggle.isSelected = enabled
        updatingSyncUi = false
        if (enabled) sync.syncFromLeft()
    }

    internal fun isSyncEnabled(): Boolean = sync.enabled

    private fun onSideSettled() {
        settledSides++
        if (settledSides == 2) tryInitialSync()
    }

    private fun onSideFailed() {
        if (silentFallback && !fallbackFired) {
            fallbackFired = true
            onSilentFallback?.let {
                fallbackCallbackDelivered = true
                it()
            }
        }
        onSideSettled()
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

    fun captureState(): KtxEditorState {
        val left = leftSide.captureSide()
        val right = rightSide.captureSide()
        return KtxEditorState(
            level = left.level,
            layer = left.layer,
            face = left.face,
            slice = left.slice,
            channel = left.channel,
            scale = leftCanvas().currentScale.takeIf { leftImageOrNull() != null } ?: 0.0,
            comparePath = rightFile.path,
            compareLevel = right.level,
            compareLayer = right.layer,
            compareFace = right.face,
            compareSlice = right.slice,
            compareChannel = right.channel,
            compareScale = rightCanvas().currentScale.takeIf { rightImageOrNull() != null } ?: 0.0,
            syncViews = isSyncEnabled(),
        )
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
        // Permanently disarm the fallback setter: a callback assigned to a disposed panel (the
        // side may have failed synchronously in the constructor) must never fire.
        fallbackCallbackDelivered = true
        onSilentFallback = null
        leftCanvas().onViewChanged = null
        rightCanvas().onViewChanged = null
        leftCanvas().onPixelHovered = null
        rightCanvas().onPixelHovered = null
        removeComponentListener(initialSyncListener)
        leftSide.dispose()
        rightSide.dispose()
    }
}