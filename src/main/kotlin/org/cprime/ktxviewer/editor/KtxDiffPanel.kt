package org.cprime.ktxviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBSlider
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.ui.ImageCanvas
import org.cprime.ktxviewer.ui.KtxColorSwatchButton
import org.cprime.ktxviewer.ui.KtxMatchColorPopup
import org.cprime.ktxviewer.ui.KtxRadioButton
import org.cprime.ktxviewer.ui.KtxRadioGroup
import org.cprime.ktxviewer.ui.KtxToggleButton
import org.cprime.ktxviewer.ui.KtxToolbar
import org.cprime.ktxviewer.ui.KtxToolbarLayout
import org.cprime.ktxviewer.ui.UvViewSync
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.util.HashMap
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Side-by-side comparison of two textures: two independent [KtxDiffSidePanel]s and an optional
 * UV-based view synchronization.
 *
 * Two modes share the panel:
 * - the comparison tab ([KtxDiffFileEditor]) with [showBackButton] `true`: the always-present
 *   top toolbar carries the mode controls in its left group and the "Single view" button wired
 *   to [onExit] as its right-pinned action; the panel caches the captured state on
 *   [KtxDiffVirtualFile.lastState] through [onStateChanged] so a new editor opened by split/move
 *   inherits the selection; the provider never serializes the state, and two split copies keep
 *   independent snapshots;
 * - the platform diff tool ([KtxDiffTool]) with [showBackButton] `false`: the top toolbar still
 *   carries the mode controls (so the mode can be switched and left there) but has no back
 *   button; the diff window owns the tab, so closing it is the only way back.
 *
 * [DiffViewMode.NORMAL] is the side-by-side comparison. [DiffViewMode.SUBTRACT] shows one side at
 * a time in three [SubtractStage]s: BEFORE (left texture), COMPARE (the left canvas shows the
 * subtraction overlay: the right texture resampled to the left resolution, with every texel whose
 * max-channel delta is within the threshold (0–10 %) tinted by the match colour) and AFTER (right
 * texture). The hidden side is hidden through [JBSplitter] child visibility: with one visible
 * child the splitter gives it all the space and keeps its proportion, so both canvases stay alive
 * and keep their bounds. Entering SUBTRACT always resets the stage to COMPARE.
 *
 * While in SUBTRACT, [onImageShown][KtxDiffSidePanel.onImageShown] does not run the live UV sync:
 * only one canvas is visible and the other side may decode or switch mip in the background. View
 * continuity across mode changes is a silent fit instead: entering SUBTRACT fits the visible
 * (left) canvas into the full-width viewport, and leaving to NORMAL fits each side into its own
 * half, independently of the sync toggle -- a one-shot carry-over would copy one side's view
 * over the other's fit. Mode-change fits are silent ([ImageCanvas.fitSilently]): an
 * `onViewChanged` notification would feed the live sync and defeat the per-side fit. Stage
 * transitions inside SUBTRACT still carry view continuity by one-shot syncs when sync is enabled:
 * into AFTER the right canvas receives the left view (syncFromLeft), out of AFTER the left canvas
 * receives the right view (syncFromRight); with sync disabled no view transfer happens. The
 * one-shots run after the target canvas has bounds and has applied its pending fit/scale
 * ([applyViewAfterLayout]); the mode-change fits cannot use that ordering -- the splitter's
 * expansion lands on its own layout pass whose order against queued EDT tasks is not
 * guaranteed -- so they apply immediately and are corrected once on the first resize
 * ([fitOnModeChange]).
 *
 * The overlay is computed off the EDT: one background loop drains a single-slot queue (a newer
 * request replaces the queued one, the last request wins). `overlayGeneration` is bumped when the
 * overlay is invalidated (leaving SUBTRACT, a stage change, [dropOverlay] and dispose); a queued
 * or rendered result is applied on the EDT only when its generation is still current, the panel
 * is alive and the panel is still in SUBTRACT/COMPARE. A side image, threshold or match colour
 * change enqueues a request with the current generation; FIFO order of the queue and the identity
 * check of the cached [OverlaySource] (`before === ... && after === ...`) keep the latest request
 * effective. [OverlaySource] is cached by image identity: for a new threshold or match colour only
 * `render` is recomputed. A side showing its error card is not overlay-eligible and drops the
 * overlay until a valid image is shown again. The background code reads only immutable decoded
 * pixels and never touches the sides' decoders, decompressors or LRU caches. The match colour is
 * edited in the plugin's own [KtxMatchColorPopup]: four 0..255 channel sliders (red, green, blue,
 * alpha) and a preview of the current colour over a transparency checkerboard. Every slider change
 * calls [setMatchColor] with the resulting ARGB value (alpha included), so the swatch and the
 * subtraction overlay preview the colour live through the coalescing overlay queue. The popup is
 * created through [openColorChooser] (which in turn creates it through [createColorPopup]) so
 * tests can replace it without a modal dialog; the platform `ColorChooserService` is not used.
 *
 * The subtraction controls live in the panel's always-present top toolbar: [subtractToggle], the
 * stage radio group (Left | Overlay | Right, a [KtxRadioGroup] of [KtxRadioButton]s),
 * [thresholdSlider], [thresholdValueLabel] and [swatchButton] are the toolbar's left group
 * ([KtxToolbarLayout] with `leftCount = 7`), so they stay visible on every stage -- hiding the
 * left side in the AFTER stage cannot hide the controls. The optional back button wired to
 * [onExit] is the toolbar's right-pinned action and exists only when [showBackButton] is `true`;
 * the VCS diff tool ([KtxDiffTool]) gets the same top toolbar with the mode controls and no back
 * button. [syncToggle] leads the right side's toolbar (`toolbarLeading`), ahead of the mip block.
 * The panel owns every control and its state. The stage is selected by clicking a radio; a click
 * on the active radio is a no-op ([setSubtractStage] early-returns on the same stage, so no fit,
 * sync or overlay invalidation runs). Visibility follows the mode: in NORMAL only [syncToggle]
 * and [subtractToggle] are visible; in SUBTRACT [syncToggle] is hidden and the subtract toggle,
 * the stage radios, the threshold slider and label and the swatch are shown. `updatingSubtractUi`
 * suppresses the control listeners while the panel updates them programmatically
 * ([setSubtractStage], [setThresholdPercent], [setMatchColor], [updateToolbarForMode]).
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

    /**
     * Popup seam for the match colour: by default the plugin's [KtxMatchColorPopup] opens anchored
     * at the swatch and reports every slider change through `onChange`; tests replace it to avoid
     * showing a popup. Nulled on dispose.
     */
    internal var openColorChooser: ((anchor: Component, current: Color, onChange: (Int) -> Unit) -> Unit)? =
        { anchor, current, onChange ->
            colorPopup?.cancel()
            colorPopup = createColorPopup?.invoke(anchor, current, onChange)
        }

    /**
     * Factory seam for the popup opened by the default [openColorChooser]: tests replace it to
     * record the popup lifecycle without showing a popup. Nulled on dispose.
     */
    internal var createColorPopup: ((anchor: Component, initial: Color, onChange: (Int) -> Unit) -> JBPopup)? =
        { anchor, initial, onChange -> KtxMatchColorPopup.createPopup(anchor, initial, onChange) }
    private var colorPopup: JBPopup? = null

    // Ephemeral subtraction state: not part of KtxDiffEditorState.
    private var diffMode = DiffViewMode.NORMAL
    private var subtractStage = SubtractStage.COMPARE
    private var thresholdPercent = OverlayMath.DEFAULT_THRESHOLD_PERCENT
    private var matchColorArgb = OverlayMath.DEFAULT_MATCH_COLOR_ARGB
    private var applyingStage = false
    private var updatingSubtractUi = false

    // Toolbar controls: hidden in NORMAL, shown in SUBTRACT (see updateToolbarForMode). The
    // panel owns them and hosts the mode controls in its top toolbar and the sync toggle in the
    // right side toolbar, so they must be constructed before the toolbar and the sides.
    private val subtractToggle = KtxToolbar.toggle(
        AllIcons.Actions.Diff,
        KtxViewerBundle.message("compare.subtract.tooltip"),
        KtxViewerBundle.message("compare.subtract"),
    ) { selected ->
        if (!updatingSubtractUi) {
            setDiffMode(if (selected) DiffViewMode.SUBTRACT else DiffViewMode.NORMAL)
        }
    }
    private val stageLeftRadio = KtxToolbar.radio(
        AllIcons.General.ArrowLeft,
        KtxViewerBundle.message("compare.stage.left.tooltip"),
        KtxViewerBundle.message("compare.stage.left"),
    ) { selected ->
        if (!updatingSubtractUi) {
            if (selected) setSubtractStage(SubtractStage.BEFORE) else updateStageRadio()
        }
    }
    private val stageOverlayRadio = KtxToolbar.radio(
        AllIcons.Actions.Diff,
        KtxViewerBundle.message("compare.stage.overlay.tooltip"),
        KtxViewerBundle.message("compare.stage.overlay"),
    ) { selected ->
        if (!updatingSubtractUi) {
            if (selected) setSubtractStage(SubtractStage.COMPARE) else updateStageRadio()
        }
    }
    private val stageRightRadio = KtxToolbar.radio(
        AllIcons.General.ArrowRight,
        KtxViewerBundle.message("compare.stage.right.tooltip"),
        KtxViewerBundle.message("compare.stage.right"),
    ) { selected ->
        if (!updatingSubtractUi) {
            if (selected) setSubtractStage(SubtractStage.AFTER) else updateStageRadio()
        }
    }
    private val stageRadioGroup = KtxRadioGroup().apply {
        add(stageLeftRadio)
        add(stageOverlayRadio)
        add(stageRightRadio)
    }
    private val thresholdSlider = KtxToolbar.slider(
        0,
        OverlayMath.MAX_THRESHOLD_PERCENT,
        thresholdPercent,
        KtxViewerBundle.message("compare.threshold.tooltip"),
    ).apply {
        preferredSize = Dimension(JBUI.scale(140), preferredSize.height)
        addChangeListener { if (!updatingSubtractUi) setThresholdPercent(value) }
    }
    private val thresholdValueLabel = JBLabel(
        KtxViewerBundle.message("compare.threshold.value", thresholdPercent),
    ).apply {
        preferredSize = Dimension(JBUI.scale(40), preferredSize.height)
    }
    private val swatchButton = KtxToolbar.colorSwatch(
        Color(matchColorArgb, true),
        KtxViewerBundle.message("compare.matchColor.tooltip"),
    ) { chooseMatchColor() }.apply {
        accessibleContext.accessibleName = KtxViewerBundle.message("compare.matchColor")
    }
    private val syncToggle = KtxToolbar.toggle(
        AllIcons.Diff.ArrowLeftRight,
        KtxViewerBundle.message("compare.sync.tooltip"),
        KtxViewerBundle.message("compare.sync"),
    ) { enabled -> if (!updatingSyncUi) setSyncEnabled(enabled) }
    private val sideALabel = KtxViewerBundle.message("compare.sideA")
    private val sideBLabel = KtxViewerBundle.message("compare.sideB")

    // The right side hosts the sync toggle as the leading control of its toolbar; the mode
    // controls live in the panel's top toolbar.
    private val leftSide = KtxDiffSidePanel(
        project,
        leftFile,
        state.left,
    )
    private val rightSide = KtxDiffSidePanel(
        project,
        rightFile,
        state.right,
        toolbarLeading = listOf(syncToggle),
    )
    private val splitter = JBSplitter(false, 0.5f)
    private val sync = UvViewSync(leftSide.canvas, rightSide.canvas)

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

    // One-shot corrective fits armed by the mode-change hooks; see fitOnModeChange. Keyed by
    // canvas so the next mode change replaces the pending correction instead of stacking.
    private val modeFitListeners = HashMap<ImageCanvas, ComponentAdapter>()

    // Overlay result and the background loop that computes it. overlaySource and overlayGeneration
    // are guarded by overlayLock; overlayPixels is touched on the EDT only.
    private val overlayLock = Any()
    private var overlaySource: OverlaySource? = null
    private var overlayPixels: IntArray? = null
    private var overlayGeneration = 0
    private var overlayRunning = false
    private var overlayQueued: OverlayRequest? = null

    private val toolbarPanel: JPanel = createToolbar(showBackButton)

    init {
        add(toolbarPanel, BorderLayout.NORTH)
        updateToolbarForMode()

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

        // Showing a new image fits it silently (no onViewChanged): NORMAL re-syncs the other side
        // here; SUBTRACT feeds the subtraction overlay instead and never syncs live.
        leftSide.onImageShown = { onSideImageShown(fromLeft = true) }
        rightSide.onImageShown = { onSideImageShown(fromLeft = false) }
        leftSide.onErrorShown = { onSideErrorShown() }
        rightSide.onErrorShown = { onSideErrorShown() }

        // Registered before start() so no side can settle in between.
        leftSide.onFirstImageReady { onSideSettled() }
        leftSide.onFailure { onSideSettled() }
        rightSide.onFirstImageReady { onSideSettled() }
        rightSide.onFailure { onSideSettled() }

        leftSide.start()
        rightSide.start()
    }

    val preferredFocus: JComponent
        get() = if (diffMode == DiffViewMode.SUBTRACT && subtractStage == SubtractStage.AFTER) {
            rightSide.canvas
        } else {
            leftSide.canvas
        }

    // ------------------------------------------------------------------ UI construction

    private fun createToolbar(showBackButton: Boolean): JPanel {
        // leftCount = 7: the mode controls are the left group on every stage; the optional back
        // button is the right-pinned action.
        val panel = JPanel(KtxToolbarLayout(leftCount = 7))
        panel.border = JBUI.Borders.empty(4, 6)
        panel.add(subtractToggle)
        panel.add(stageLeftRadio)
        panel.add(stageOverlayRadio)
        panel.add(stageRightRadio)
        panel.add(thresholdSlider)
        panel.add(thresholdValueLabel)
        panel.add(swatchButton)
        if (showBackButton) {
            panel.add(
                KtxToolbar.iconButton(
                    AllIcons.Actions.Back,
                    KtxViewerBundle.message("compare.back"),
                ) { onExit?.invoke() },
            )
        }
        return panel
    }

    private fun updateToolbarForMode() {
        val subtract = diffMode == DiffViewMode.SUBTRACT
        updatingSubtractUi = true
        try {
            subtractToggle.isSelected = subtract
        } finally {
            updatingSubtractUi = false
        }
        syncToggle.isVisible = !subtract
        stageLeftRadio.isVisible = subtract
        stageOverlayRadio.isVisible = subtract
        stageRightRadio.isVisible = subtract
        thresholdSlider.isVisible = subtract
        thresholdValueLabel.isVisible = subtract
        swatchButton.isVisible = subtract
        toolbarPanel.revalidate()
        toolbarPanel.repaint()
        // syncToggle is the leading control of the right side toolbar, not a top toolbar member,
        // so hiding or showing it must also re-lay out that side toolbar.
        rightSide.revalidateLeadingToolbar()
    }

    private fun chooseMatchColor() {
        openColorChooser?.invoke(swatchButton, Color(matchColorArgb, true)) { argb ->
            setMatchColor(argb)
        }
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

    // ------------------------------------------------------------------ subtract comparison

    internal fun diffMode(): DiffViewMode = diffMode

    internal fun setDiffMode(mode: DiffViewMode) {
        if (disposed) return
        when (mode) {
            DiffViewMode.NORMAL -> leaveSubtractMode()
            DiffViewMode.SUBTRACT -> enterSubtractMode()
        }
        updateToolbarForMode()
    }

    internal fun subtractStage(): SubtractStage = subtractStage

    internal fun setSubtractStage(stage: SubtractStage) {
        if (disposed) return
        val previous = subtractStage
        if (stage == previous) return
        subtractStage = stage
        if (diffMode == DiffViewMode.SUBTRACT) applySubtractStage(previous)
        updateStageRadio()
    }

    internal fun setThresholdPercent(percent: Int) {
        if (disposed) return
        val coerced = percent.coerceIn(0, OverlayMath.MAX_THRESHOLD_PERCENT)
        if (coerced == thresholdPercent) return
        thresholdPercent = coerced
        updatingSubtractUi = true
        try {
            thresholdSlider.setValueWithoutEvents(coerced)
        } finally {
            updatingSubtractUi = false
        }
        thresholdValueLabel.text = KtxViewerBundle.message("compare.threshold.value", coerced)
        if (diffMode == DiffViewMode.SUBTRACT && subtractStage == SubtractStage.COMPARE) {
            scheduleOverlayIfAvailable()
        }
    }

    internal fun thresholdPercent(): Int = thresholdPercent

    internal fun setMatchColor(argb: Int) {
        if (disposed) return
        if (argb == matchColorArgb) return
        matchColorArgb = argb
        swatchButton.color = Color(argb, true)
        if (diffMode == DiffViewMode.SUBTRACT && subtractStage == SubtractStage.COMPARE) {
            scheduleOverlayIfAvailable()
        }
    }

    internal fun matchColorArgb(): Int = matchColorArgb

    internal fun syncToggle(): KtxToggleButton = syncToggle

    internal fun subtractToggle(): KtxToggleButton = subtractToggle

    internal fun stageRadioButton(stage: SubtractStage): KtxRadioButton = when (stage) {
        SubtractStage.BEFORE -> stageLeftRadio
        SubtractStage.COMPARE -> stageOverlayRadio
        SubtractStage.AFTER -> stageRightRadio
    }

    internal fun thresholdSlider(): JBSlider = thresholdSlider

    internal fun thresholdValueLabel(): JBLabel = thresholdValueLabel

    internal fun swatchButton(): KtxColorSwatchButton = swatchButton

    internal fun colorPopupOrNull(): JBPopup? = colorPopup

    /** The last overlay applied to the left canvas; null outside SUBTRACT/COMPARE or without both sides. */
    internal fun overlayPixelsOrNull(): IntArray? = overlayPixels

    internal fun leftSidePanel(): KtxDiffSidePanel = leftSide

    internal fun rightSidePanel(): KtxDiffSidePanel = rightSide

    /**
     * Enters SUBTRACT: resets the stage to COMPARE and silently fits the visible (left) canvas
     * into the full-width viewport. The hidden side keeps its view. A side without a decoded
     * image yet is skipped: its initial pending fit applies on the full-width bounds once the
     * image arrives. The fit runs through [fitOnModeChange]: it applies immediately on the
     * current bounds and is corrected once on the splitter's expansion, whose layout pass is
     * not ordered against the event queue (a fit queued beforehand would run on the
     * pre-expansion bounds and never recompute). The stage reset passes COMPARE as the previous
     * stage: the reset must not arm a stage-transition sync, so a remembered AFTER cannot queue
     * a syncFromRight that overwrites the entry fit when the bounds do not change.
     */
    private fun enterSubtractMode() {
        diffMode = DiffViewMode.SUBTRACT
        // Every entry into SUBTRACT restarts from the comparison overlay.
        subtractStage = SubtractStage.COMPARE
        applySubtractStage(SubtractStage.COMPARE)
        updateStageRadio()
        // The hidden side owes no correction: a leftover listener from an earlier exit must
        // not fire when the side later expands on a stage change.
        cancelModeFitListener(rightSide.canvas)
        fitOnModeChange(leftSide.canvas)
    }

    /**
     * Leaves SUBTRACT: restores both sides and silently fits each one into its own half,
     * independently of the sync toggle -- the one-shot carry-over would copy the visible side's
     * SUBTRACT view over the other side's fit. Stage-transition syncs in [applySubtractStage]
     * are untouched. The fits run through [fitOnModeChange], like the SUBTRACT entry fit.
     */
    private fun leaveSubtractMode() {
        if (diffMode == DiffViewMode.NORMAL) return
        diffMode = DiffViewMode.NORMAL
        synchronized(overlayLock) {
            overlayGeneration++
            overlaySource = null
        }
        overlayPixels = null
        applyingStage = true
        try {
            leftSide.clearDisplayOverride()
            leftSide.isVisible = true
            rightSide.isVisible = true
            splitter.revalidate()
            splitter.repaint()
        } finally {
            applyingStage = false
        }
        fitOnModeChange(leftSide.canvas)
        fitOnModeChange(rightSide.canvas)
    }

    private fun updateStageRadio() {
        updatingSubtractUi = true
        try {
            stageRadioButton(subtractStage).isSelected = true
        } finally {
            updatingSubtractUi = false
        }
    }

    private fun applySubtractStage(previousStage: SubtractStage) {
        val stage = subtractStage
        applyingStage = true
        try {
            synchronized(overlayLock) {
                overlayGeneration++
            }
            overlayPixels = null
            when (stage) {
                SubtractStage.BEFORE -> {
                    leftSide.isVisible = true
                    rightSide.isVisible = false
                    leftSide.clearDisplayOverride()
                }

                SubtractStage.COMPARE -> {
                    leftSide.isVisible = true
                    rightSide.isVisible = false
                    leftSide.clearDisplayOverride()
                    scheduleOverlayIfAvailable()
                }

                SubtractStage.AFTER -> {
                    // The left override (if any) stays until BEFORE/COMPARE: the side is hidden.
                    leftSide.isVisible = false
                    rightSide.isVisible = true
                }
            }
            splitter.revalidate()
            splitter.repaint()
        } finally {
            applyingStage = false
        }
        if (sync.enabled && diffMode == DiffViewMode.SUBTRACT) {
            if (stage == SubtractStage.AFTER && previousStage != SubtractStage.AFTER) {
                // The sync reads the left canvas (source) and writes the right one (target); both
                // must have their final layout bounds, because the hidden side is re-laid out by
                // the splitter on mode changes, which shifts its UV view until its fit correction
                // runs.
                applyViewAfterLayout(leftSide.canvas) {
                    if (disposed) return@applyViewAfterLayout
                    applyViewAfterLayout(rightSide.canvas) target@{
                        if (disposed || diffMode != DiffViewMode.SUBTRACT || !sync.enabled) return@target
                        if (subtractStage != SubtractStage.AFTER) return@target
                        sync.syncFromLeft()
                    }
                }
            } else if (previousStage == SubtractStage.AFTER && stage != SubtractStage.AFTER) {
                applyViewAfterLayout(rightSide.canvas) {
                    if (disposed) return@applyViewAfterLayout
                    applyViewAfterLayout(leftSide.canvas) target@{
                        if (disposed || diffMode != DiffViewMode.SUBTRACT || !sync.enabled) return@target
                        if (subtractStage != stage) return@target
                        sync.syncFromRight()
                    }
                }
            }
        }
    }

    /**
     * Runs [run] once [canvas] has real bounds, after its [ImageCanvas.doLayout] has applied a
     * pending fit/scale. The callback is queued on the EDT so the resize/layout pass runs first.
     */
    private fun applyViewAfterLayout(canvas: ImageCanvas, run: () -> Unit) {
        if (canvas.width > 0) {
            SwingUtilities.invokeLater(run)
            return
        }
        val listener = object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                canvas.removeComponentListener(this)
                SwingUtilities.invokeLater(run)
            }
        }
        canvas.addComponentListener(listener)
    }

    /**
     * Silently fits [canvas] as part of a mode change: the fit applies immediately on the
     * current bounds and is recomputed once more if the canvas is resized before the next mode
     * change. The visible side of the splitter only gets its final bounds on the splitter's
     * layout pass, and that pass is not ordered against queued EDT tasks -- a fit queued with
     * [SwingUtilities.invokeLater] can run on the pre-expansion bounds and is never recomputed
     * (the mode-change fit race), so the correction is driven by the resize itself instead of
     * by an event order assumption. The listener removes itself after the first resize; a new
     * mode change replaces it through [cancelModeFitListener] and [dispose] cancels it.
     */
    private fun fitOnModeChange(canvas: ImageCanvas) {
        cancelModeFitListener(canvas)
        if (canvas.width > 0 && canvas.height > 0) canvas.fitSilently()
        val listener = object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                canvas.removeComponentListener(this)
                if (modeFitListeners[canvas] === this) modeFitListeners.remove(canvas)
                if (!disposed && canvas.width > 0 && canvas.height > 0) canvas.fitSilently()
            }
        }
        modeFitListeners[canvas] = listener
        canvas.addComponentListener(listener)
    }

    private fun cancelModeFitListener(canvas: ImageCanvas) {
        modeFitListeners.remove(canvas)?.let { canvas.removeComponentListener(it) }
    }

    private fun onSideImageShown(fromLeft: Boolean) {
        if (applyingStage) return
        if (diffMode == DiffViewMode.NORMAL) {
            if (sync.enabled) {
                if (fromLeft) sync.syncFromLeft() else sync.syncFromRight()
            }
        } else {
            onSideImageChanged()
        }
    }

    private fun onSideErrorShown() {
        if (disposed) return
        if (diffMode != DiffViewMode.SUBTRACT) return
        dropOverlay()
    }

    private fun overlaySidesReady(): Boolean =
        leftSide.overlayEligible() && rightSide.overlayEligible()

    private fun onSideImageChanged() {
        if (disposed) return
        if (diffMode != DiffViewMode.SUBTRACT || subtractStage != SubtractStage.COMPARE) return
        val left = leftSide.currentImageOrNull()
        val right = rightSide.currentImageOrNull()
        if (left == null || right == null || !overlaySidesReady()) {
            dropOverlay()
            return
        }
        // Applying the override re-enters showCurrent -> onImageShown; do not reschedule for it.
        val source = synchronized(overlayLock) { overlaySource }
        if (source != null && source.before === left && source.after === right) return
        scheduleOverlay(left, right)
    }

    private fun scheduleOverlayIfAvailable() {
        if (disposed) return
        if (diffMode != DiffViewMode.SUBTRACT || subtractStage != SubtractStage.COMPARE) return
        val left = leftSide.currentImageOrNull()
        val right = rightSide.currentImageOrNull()
        if (left == null || right == null || !overlaySidesReady()) {
            dropOverlay()
            return
        }
        scheduleOverlay(left, right)
    }

    private fun dropOverlay() {
        synchronized(overlayLock) {
            overlaySource = null
            overlayGeneration++
        }
        overlayPixels = null
        leftSide.clearDisplayOverride()
    }

    private fun scheduleOverlay(left: DecodedImage, right: DecodedImage) {
        synchronized(overlayLock) {
            if (disposed) return
            overlayQueued = OverlayRequest(
                before = left,
                after = right,
                threshold = OverlayMath.thresholdFromPercent(thresholdPercent),
                matchColorArgb = matchColorArgb,
                generation = overlayGeneration,
            )
            if (overlayRunning) return
            overlayRunning = true
        }
        AppExecutorUtil.getAppExecutorService().execute { runOverlayLoop() }
    }

    /**
     * Drains the single-slot overlay queue on the app executor. A newer request replaces the
     * queued one, so the last one wins; stale generations are skipped. The [OverlaySource] is
     * reused while the image pair is identical, only `render` runs for a new threshold/colour.
     */
    private fun runOverlayLoop() {
        while (true) {
            var exit = false
            var request: OverlayRequest? = null
            synchronized(overlayLock) {
                val queued = overlayQueued
                overlayQueued = null
                if (queued == null) {
                    overlayRunning = false
                    exit = true
                } else if (queued.generation == overlayGeneration) {
                    request = queued
                }
            }
            if (exit) return
            val next = request ?: continue
            val cached = synchronized(overlayLock) {
                overlaySource?.takeIf { it.before === next.before && it.after === next.after }
            }
            val source = cached ?: OverlaySource(next.before, next.after)
            if (cached == null) {
                synchronized(overlayLock) {
                    if (next.generation == overlayGeneration) overlaySource = source
                }
            }
            val rendered = source.render(next.threshold, next.matchColorArgb)
            SwingUtilities.invokeLater {
                if (disposed) return@invokeLater
                if (next.generation != overlayGeneration) return@invokeLater
                if (diffMode != DiffViewMode.SUBTRACT || subtractStage != SubtractStage.COMPARE) return@invokeLater
                overlayPixels = rendered
                leftSide.setDisplayOverride(rendered, source.width, source.height)
            }
        }
    }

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
        synchronized(overlayLock) {
            overlayGeneration++
            overlayQueued = null
            overlaySource = null
        }
        overlayPixels = null
        colorPopup?.cancel()
        colorPopup = null
        openColorChooser = null
        createColorPopup = null
        onStatusText = null
        onExit = null
        onStateChanged = null
        leftSide.onStateChanged = null
        rightSide.onStateChanged = null
        leftSide.onImageShown = null
        rightSide.onImageShown = null
        leftSide.onErrorShown = null
        rightSide.onErrorShown = null
        leftCanvas().onViewChanged = null
        rightCanvas().onViewChanged = null
        leftCanvas().onPixelHovered = null
        rightCanvas().onPixelHovered = null
        removeComponentListener(initialSyncListener)
        for ((canvas, listener) in modeFitListeners) canvas.removeComponentListener(listener)
        modeFitListeners.clear()
        leftSide.dispose()
        rightSide.dispose()
    }

    private class OverlayRequest(
        val before: DecodedImage,
        val after: DecodedImage,
        val threshold: Int,
        val matchColorArgb: Int,
        val generation: Int,
    )
}
