package org.cprime.ktxviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.decode.TextureDecoder
import org.cprime.ktxviewer.parse.KtxReader
import org.cprime.ktxviewer.parse.KtxTexture
import org.cprime.ktxviewer.ui.ChannelRender
import org.cprime.ktxviewer.ui.ChannelView
import org.cprime.ktxviewer.ui.ImageCanvas
import org.cprime.ktxviewer.ui.KtxToolbar
import org.cprime.ktxviewer.ui.KtxToolbarLayout
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import javax.swing.DefaultListCellRenderer
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.SwingConstants
import kotlin.math.roundToInt

/**
 * View state of one side of the texture comparison; a [scale] of 0 or less means fit.
 */
internal data class SideSelection(
    val level: Int = 0,
    val layer: Int = 0,
    val face: Int = 0,
    val slice: Int = 0,
    val channel: String = "RGB",
    val scale: Double = 0.0,
)

/**
 * One side of a texture comparison in compare mode: its own toolbar, image canvas, background
 * load/parse/decode and LRU cache (128 MiB) of decoded images. The side reads and parses its own
 * [file]; nothing is shared with the other side. Reading, parsing and decoding run on background
 * tasks, so the EDT is never blocked.
 *
 * The toolbar is one [KtxToolbarLayout] with `leftCount = 15 + toolbarLeading.size`: the base
 * controls (mip, hidden layer/face/slice pairs, channel), the zoom block (ZoomIn, zoom label,
 * ZoomOut, Fit, 1:1) and [toolbarLeading] are the left group, with [toolbarLeading] placed ahead
 * of the mip block; there are no right-pinned actions on a side toolbar. The seam defaults to an
 * empty list.
 */
internal class KtxDiffSidePanel(
    private val project: Project,
    private val file: VirtualFile,
    initial: SideSelection = SideSelection(),
    private val toolbarLeading: List<JComponent> = emptyList(),
) : JPanel(BorderLayout()), Disposable {

    @Volatile
    private var initial: SideSelection = initial

    /** The canvas showing this side's decoded texture. */
    val canvas = ImageCanvas()

    /**
     * Invoked whenever the displayed selection or zoom changes: user combo/zoom actions, and the
     * programmatic updates in [onLoaded], [applySelection] and [showCurrent]. Combo listeners
     * stay suppressed while `updatingUi` is true, so programmatic updates report directly from
     * those methods instead of through the listeners.
     */
    var onStateChanged: (() -> Unit)? = null

    /**
     * Invoked after [showCurrent] has shown an image on the canvas (initial load, level/layer/
     * face/slice decode, cache hit or channel switch). The panel re-syncs the other side from it
     * because showing an image is silent for [ImageCanvas.onViewChanged].
     */
    var onImageShown: (() -> Unit)? = null

    /**
     * Invoked when the error card replaces the displayed image, including a per-level decode
     * failure after an earlier successful load. The subtraction overlay listens here to drop
     * itself while a side is in error.
     */
    var onErrorShown: (() -> Unit)? = null

    private val cards = JPanel(CardLayout())
    private val mipCombo = JComboBox<LevelItem>()
    private val layerCombo = JComboBox<Int>()
    private val faceCombo = JComboBox<Int>()
    private val sliceCombo = JComboBox<Int>()
    private val channelCombo = JComboBox<ChannelView>()
    private val zoomLabel = JBLabel(KtxViewerBundle.message("zoom.percent", 100))
    private val errorTitle = JBLabel("")
    private val errorText = JBTextArea()
    private val layerLabel = JBLabel(KtxViewerBundle.message("toolbar.layer"))
    private val faceLabel = JBLabel(KtxViewerBundle.message("toolbar.face"))
    private val sliceLabel = JBLabel(KtxViewerBundle.message("toolbar.slice"))
    private val LOG = Logger.getInstance(KtxDiffSidePanel::class.java)

    private var texture: KtxTexture? = null
    private var updatingUi = false
    private var disposed = false
    private var loadedOnce = false
    private var errorShown = false
    private var lastRequestedKey: DecodeKey? = null
    private var current: DecodedImage? = null
    private var firstReady = false
    private var readyCallback: (() -> Unit)? = null
    private var failureCallback: ((Throwable) -> Unit)? = null
    private var pendingScale: Double? = null
    private var pendingFit = false
    private var overridePixels: IntArray? = null
    private var overrideWidth = 0
    private var overrideHeight = 0

    private val cache = object : LinkedHashMap<DecodeKey, DecodedImage>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DecodeKey, DecodedImage>): Boolean {
            var total = 0L
            for (value in values) total += value.pixels.size * 4L
            return total > CACHE_BUDGET
        }
    }

    private val toolbarPanel = createToolbar()

    init {
        add(toolbarPanel, BorderLayout.NORTH)
        add(createCards(), BorderLayout.CENTER)
    }

    /** Starts the background load and decode of this side's file. Call exactly once. */
    fun start() {
        object : Task.Backgroundable(project, KtxViewerBundle.message("task.decoding"), true) {
            private var parsed: KtxTexture? = null
            private var failure: Throwable? = null
            private var image: DecodedImage? = null
            private var selection: SideSelection? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    val requested = initial
                    val bytes = ApplicationManager.getApplication()
                        .runReadAction(Computable { file.contentsToByteArray() })
                    val texture = KtxReader.parse(bytes)
                    parsed = texture
                    val info = texture.info
                    val level = requested.level.coerceIn(0, info.levelCount - 1)
                    val layer = requested.layer.coerceIn(0, info.layers - 1)
                    val face = requested.face.coerceIn(0, info.faces - 1)
                    val slices = info.levels.getOrNull(level)?.slices ?: 1
                    val slice = requested.slice.coerceIn(0, slices - 1)
                    selection = SideSelection(level, layer, face, slice)
                    indicator.text = KtxViewerBundle.message("task.level", level)
                    image = TextureDecoder.decode(texture, level, layer, face, slice)
                } catch (throwable: Throwable) {
                    failure = throwable
                    LOG.warn("KTX compare failed to open ${file.path}", throwable)
                }
            }

            override fun onSuccess() {
                if (disposed) return
                val texture = parsed
                val selected = selection
                val error = failure
                val decoded = image
                when {
                    texture != null && decoded != null && selected != null -> onLoaded(texture, decoded, selected)
                    error != null -> showError(error)
                }
            }
        }.queue()
    }

    private fun onLoaded(texture: KtxTexture, image: DecodedImage, selection: SideSelection) {
        this.texture = texture
        populateCombos(texture)

        updatingUi = true
        mipCombo.selectedIndex = selection.level
        selectValue(layerCombo, selection.layer)
        selectValue(faceCombo, selection.face)
        selectValue(sliceCombo, selection.slice)
        selectValue(channelCombo, ChannelView.fromName(initial.channel))
        updatingUi = false

        cache[DecodeKey(selection.level, selection.layer, selection.face, selection.slice)] = image
        current = image
        errorShown = false
        showCurrent(initial.scale.takeIf { it > 0.0 })
        showCard(CARD_IMAGE)
        loadedOnce = true
        onStateChanged?.invoke()
        if (!firstReady) {
            firstReady = true
            val callback = readyCallback
            readyCallback = null
            callback?.invoke()
        }
    }

    /**
     * Applies a restored selection. Before the texture has loaded it only records the selection
     * in [initial], which the background load picks up; once loaded it pushes the selection into
     * the combos (rebuilding the slice combo when the mip level changes) and requests the decode,
     * with the saved scale kept in [pendingScale] until the decoded image is shown.
     */
    fun applySelection(selection: SideSelection) {
        if (disposed) return
        val texture = texture
        if (texture == null) {
            initial = selection
            onStateChanged?.invoke()
            return
        }
        val info = texture.info
        val level = selection.level.coerceIn(0, info.levelCount - 1)
        val layer = selection.layer.coerceIn(0, info.layers - 1)
        val face = selection.face.coerceIn(0, info.faces - 1)
        val slices = info.levels.getOrNull(level)?.slices ?: 1
        val slice = selection.slice.coerceIn(0, slices - 1)
        updatingUi = true
        mipCombo.selectedIndex = level
        sliceCombo.removeAllItems()
        for (i in 0 until slices) sliceCombo.addItem(i)
        selectValue(layerCombo, layer)
        selectValue(faceCombo, face)
        selectValue(sliceCombo, slice)
        selectValue(channelCombo, ChannelView.fromName(selection.channel))
        updatingUi = false
        pendingScale = selection.scale.takeIf { it > 0.0 }
        pendingFit = selection.scale <= 0.0
        requestDecode()
        onStateChanged?.invoke()
    }

    /** The decoded image currently shown, `null` while loading or on error. */
    fun currentImageOrNull(): DecodedImage? = current

    /**
     * False while the error card is shown: [current] may still hold an older decoded image that
     * must not feed the subtraction overlay.
     */
    fun overlayEligible(): Boolean = !errorShown

    /** Shows [pixels] ([width]×[height], ARGB) on the canvas instead of this side's decoded image. */
    fun setDisplayOverride(pixels: IntArray, width: Int, height: Int) {
        overridePixels = pixels
        overrideWidth = width
        overrideHeight = height
        showCurrent(null, keepZoom = true)
    }

    /** Removes the display override; the canvas shows this side's own image again (if any). */
    fun clearDisplayOverride() {
        if (overridePixels == null) return
        overridePixels = null
        overrideWidth = 0
        overrideHeight = 0
        showCurrent(null, keepZoom = true)
    }

    /** The current selection of this side; the scale is taken from the canvas. */
    fun captureSide(): SideSelection = SideSelection(
        level = levelIndex(),
        layer = layer(),
        face = face(),
        slice = slice(),
        channel = (channelCombo.selectedItem as? ChannelView ?: ChannelView.RGB).name,
        scale = canvas.currentScale,
    )

    /**
     * Registers a one-time callback that fires when the first image has been shown successfully;
     * fires immediately if that has already happened.
     */
    fun onFirstImageReady(callback: () -> Unit) {
        if (firstReady) {
            callback()
        } else {
            readyCallback = callback
        }
    }

    /** Registers a callback that fires when reading, parsing or decoding a level fails. */
    fun onFailure(callback: (Throwable) -> Unit) {
        failureCallback = callback
    }

    /**
     * Re-lays out the toolbar after a leading control ([toolbarLeading]) changed visibility: the
     * panel calls this from its mode update when it hides or shows the sync toggle, so the rest of
     * the left group closes the gap instead of keeping an empty slot. No other caller changes the
     * visibility of a leading control.
     */
    internal fun revalidateLeadingToolbar() {
        toolbarPanel.revalidate()
        toolbarPanel.repaint()
    }

    // ------------------------------------------------------------------ UI construction

    private fun createToolbar(): JComponent {
        // leftCount = 15 + leading: the ten base slots (mip label/combo, hidden layer/face/slice
        // pairs, channel label/combo), the five zoom slots (ZoomIn, zoom label, ZoomOut, Fit, 1:1)
        // and toolbarLeading form the left group; the leading controls sit ahead of the mip block.
        val panel = JPanel(KtxToolbarLayout(leftCount = 15 + toolbarLeading.size))
        panel.border = JBUI.Borders.empty(4, 6)

        for (leading in toolbarLeading) panel.add(leading)

        panel.add(JBLabel(KtxViewerBundle.message("toolbar.mip")))
        mipCombo.isFocusable = false
        mipCombo.preferredSize = Dimension(JBUI.scale(160), mipCombo.preferredSize.height)
        mipCombo.addActionListener { onLevelSelected() }
        panel.add(mipCombo)

        layerCombo.isFocusable = false
        layerCombo.addActionListener { if (!updatingUi) { requestDecode(); onStateChanged?.invoke() } }
        faceCombo.isFocusable = false
        faceCombo.addActionListener { if (!updatingUi) { requestDecode(); onStateChanged?.invoke() } }
        sliceCombo.isFocusable = false
        sliceCombo.addActionListener { if (!updatingUi) { requestDecode(); onStateChanged?.invoke() } }
        for (part in listOf(layerLabel, layerCombo, faceLabel, faceCombo, sliceLabel, sliceCombo)) {
            part.isVisible = false
            panel.add(part)
        }

        panel.add(JBLabel(KtxViewerBundle.message("toolbar.channel")))
        channelCombo.isFocusable = false
        for (view in ChannelView.entries) channelCombo.addItem(view)
        channelCombo.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                selected: Boolean,
                focus: Boolean,
            ): Component {
                super.getListCellRendererComponent(list, value, index, selected, focus)
                text = (value as? ChannelView)?.label ?: ""
                return this
            }
        }
        channelCombo.addActionListener {
            if (!updatingUi) {
                showCurrent(null, keepZoom = true)
                onStateChanged?.invoke()
            }
        }
        panel.add(channelCombo)

        panel.add(
            KtxToolbar.iconButton(AllIcons.General.ZoomIn, KtxViewerBundle.message("toolbar.zoomIn")) {
                canvas.zoomIn()
            },
        )
        zoomLabel.horizontalAlignment = SwingConstants.CENTER
        zoomLabel.preferredSize = Dimension(JBUI.scale(44), zoomLabel.preferredSize.height)
        panel.add(zoomLabel)
        panel.add(
            KtxToolbar.iconButton(AllIcons.General.ZoomOut, KtxViewerBundle.message("toolbar.zoomOut")) {
                canvas.zoomOut()
            },
        )
        panel.add(
            KtxToolbar.iconButton(AllIcons.General.FitContent, KtxViewerBundle.message("toolbar.fit")) {
                canvas.fit()
            },
        )
        panel.add(
            KtxToolbar.iconButton(AllIcons.General.ActualZoom, KtxViewerBundle.message("toolbar.actual")) {
                canvas.actualSize()
            },
        )
        return panel
    }

    private fun createCards(): JComponent {
        // The side owns only the zoom label; onViewChanged/onPixelHovered belong to KtxDiffPanel.
        canvas.onZoomChanged = { scale ->
            zoomLabel.text = KtxViewerBundle.message("zoom.percent", (scale * 100).roundToInt())
            onStateChanged?.invoke()
        }

        cards.add(createLoadingCard(), CARD_LOADING)
        cards.add(createErrorCard(), CARD_ERROR)
        cards.add(canvas, CARD_IMAGE)
        showCard(CARD_LOADING)
        return cards
    }

    private fun createLoadingCard(): JComponent {
        val panel = JPanel(BorderLayout())
        val label = JBLabel(KtxViewerBundle.message("loading"))
        label.horizontalAlignment = SwingConstants.CENTER
        panel.add(label, BorderLayout.CENTER)
        return panel
    }

    private fun createErrorCard(): JComponent {
        errorTitle.font = errorTitle.font.deriveFont(Font.BOLD, errorTitle.font.size2D + 2f)
        errorText.isEditable = false
        errorText.isOpaque = false
        errorText.lineWrap = true
        errorText.wrapStyleWord = true
        errorText.border = null

        val panel = JPanel(BorderLayout(0, 8))
        panel.border = JBUI.Borders.empty(28)
        panel.add(errorTitle, BorderLayout.NORTH)
        panel.add(errorText, BorderLayout.CENTER)
        return panel
    }

    private fun showCard(name: String) {
        (cards.layout as CardLayout).show(cards, name)
    }

    // ------------------------------------------------------------------ loading and decoding

    private fun populateCombos(texture: KtxTexture) {
        val info = texture.info
        updatingUi = true
        mipCombo.removeAllItems()
        for (level in info.levels) {
            mipCombo.addItem(
                LevelItem(
                    level.index,
                    "${level.index}  " + KtxViewerBundle.message("size.level", level.width, level.height),
                ),
            )
        }
        layerCombo.removeAllItems()
        for (i in 0 until info.layers) layerCombo.addItem(i)
        faceCombo.removeAllItems()
        for (i in 0 until info.faces) faceCombo.addItem(i)
        val slices = info.levels.firstOrNull()?.slices ?: 1
        sliceCombo.removeAllItems()
        for (i in 0 until slices) sliceCombo.addItem(i)
        layerCombo.isVisible = info.layers > 1
        layerLabel.isVisible = info.layers > 1
        faceCombo.isVisible = info.faces > 1
        faceLabel.isVisible = info.faces > 1
        sliceCombo.isVisible = slices > 1
        sliceLabel.isVisible = slices > 1
        updatingUi = false
    }

    private fun onLevelSelected() {
        if (updatingUi) return
        val level = levelIndex()
        val slices = texture?.info?.levels?.getOrNull(level)?.slices ?: 1
        updatingUi = true
        val previous = slice()
        sliceCombo.removeAllItems()
        for (i in 0 until slices) sliceCombo.addItem(i)
        selectValue(sliceCombo, previous.coerceAtMost(slices - 1))
        updatingUi = false
        requestDecode()
        onStateChanged?.invoke()
    }

    private fun requestDecode() {
        val texture = texture ?: return
        val level = levelIndex()
        val layer = layer()
        val face = face()
        val slice = slice()
        val requestedKey = DecodeKey(level, layer, face, slice)
        lastRequestedKey = requestedKey
        val cached = cache[requestedKey]
        if (cached != null) {
            val sameSize = current?.width == cached.width && current?.height == cached.height
            current = cached
            errorShown = false
            showCurrent(null, keepZoom = sameSize)
            showCard(CARD_IMAGE)
            return
        }
        object : Task.Backgroundable(project, KtxViewerBundle.message("task.level", level), true) {
            private var image: DecodedImage? = null
            private var failure: Throwable? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    image = TextureDecoder.decode(texture, level, layer, face, slice)
                } catch (throwable: Throwable) {
                    failure = throwable
                    LOG.warn("KTX compare failed to decode ${file.path} level $level", throwable)
                }
            }

            override fun onSuccess() {
                if (disposed) return
                val decoded = image
                val error = failure
                if (decoded != null) {
                    // The cache is honest by key, so a stale result may still be stored; only the
                    // display and `current` belong to the most recently requested selection.
                    cache[requestedKey] = decoded
                    if (lastRequestedKey != requestedKey) return
                    current = decoded
                    errorShown = false
                    showCurrent()
                    showCard(CARD_IMAGE)
                } else if (error != null) {
                    if (lastRequestedKey == requestedKey) showError(error)
                }
            }
        }.queue()
    }

    /**
     * Renders the displayed image (the display override when set, otherwise [current]) with the
     * selected channel. The size used for the keep-zoom comparison is the displayed image's.
     * With [keepZoom] and an image already on the canvas of the same size the current view is
     * kept; otherwise the image is shown with [scale], `null` fitting it into the viewport.
     */
    private fun showCurrent(scale: Double? = null, keepZoom: Boolean = false) {
        val override = overridePixels
        val image = current
        if (override == null && image == null) return
        val pixels = override ?: image!!.pixels
        val width = if (override != null) overrideWidth else image!!.width
        val height = if (override != null) overrideHeight else image!!.height
        val view = channelCombo.selectedItem as? ChannelView ?: ChannelView.RGB
        val buffered = ChannelRender.render(pixels, width, height, view)
        val effectiveScale = scale ?: pendingScale
        val fitRequested = pendingFit
        pendingScale = null
        pendingFit = false
        if (keepZoom && !fitRequested && effectiveScale == null &&
            canvas.imageWidth == width && canvas.imageHeight == height
        ) {
            canvas.replaceImage(buffered, pixels)
        } else {
            canvas.showImage(buffered, pixels, effectiveScale)
        }
        onStateChanged?.invoke()
        onImageShown?.invoke()
    }

    private fun showError(throwable: Throwable) {
        pendingScale = null
        pendingFit = false
        errorShown = true
        val (title, text) = describeError(throwable)
        errorTitle.text = title
        errorText.text = text
        errorText.caretPosition = 0
        showCard(CARD_ERROR)
        // After the first successful load a failure is a per-level decode error (the user moved
        // to another mip/face/slice); it gets the side's error card only.
        if (!loadedOnce) failureCallback?.invoke(throwable)
        onErrorShown?.invoke()
    }

    // ------------------------------------------------------------------ state

    private fun levelIndex(): Int = (mipCombo.selectedItem as? LevelItem)?.index ?: 0
    private fun layer(): Int = layerCombo.selectedItem as? Int ?: 0
    private fun face(): Int = faceCombo.selectedItem as? Int ?: 0
    private fun slice(): Int = sliceCombo.selectedItem as? Int ?: 0

    private fun selectValue(combo: JComboBox<*>, value: Any) {
        for (i in 0 until combo.itemCount) {
            if (combo.getItemAt(i) == value) {
                combo.selectedIndex = i
                return
            }
        }
    }

    override fun dispose() {
        disposed = true
        onStateChanged = null
        onImageShown = null
        onErrorShown = null
        // canvas.onViewChanged/onPixelHovered are owned by KtxDiffPanel and must stay untouched.
        canvas.onZoomChanged = null
        readyCallback = null
        failureCallback = null
        cache.clear()
    }

    private data class LevelItem(val index: Int, val text: String) {
        override fun toString(): String = text
    }

    private companion object {
        const val CARD_LOADING = "loading"
        const val CARD_ERROR = "error"
        const val CARD_IMAGE = "image"

        const val CACHE_BUDGET = 128L * 1024 * 1024
    }
}