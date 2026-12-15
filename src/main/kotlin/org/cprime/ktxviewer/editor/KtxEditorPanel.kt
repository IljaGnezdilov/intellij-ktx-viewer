package org.cprime.ktxviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxFileType
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.decode.TextureDecoder
import org.cprime.ktxviewer.parse.KtxReader
import org.cprime.ktxviewer.parse.KtxTexture
import org.cprime.ktxviewer.ui.ChannelRender
import org.cprime.ktxviewer.ui.ChannelView
import org.cprime.ktxviewer.ui.ImageCanvas
import org.cprime.ktxviewer.ui.KtxInfoPanel
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Insets
import java.io.File
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.UIManager
import kotlin.math.roundToInt

/**
 * The main view: a toolbar with mip/layer/face/slice and channel selection, the image canvas and
 * the metadata panel. Decoding runs on a background thread and decoded levels are cached.
 * Compare mode ([startCompare]) replaces the canvas area with a [KtxDiffPanel] showing a second
 * texture side by side; the single view and its state survive underneath.
 */
class KtxEditorPanel(
    private val project: Project,
    private val file: VirtualFile,
) : JPanel(BorderLayout()), Disposable {

    private val canvas = ImageCanvas()
    private val infoPanel = KtxInfoPanel()
    private val splitter = JBSplitter(false, 0.72f)
    private lateinit var toolbar: JComponent
    private lateinit var compareButton: JButton
    private val cards = JPanel(CardLayout())
    private val mipCombo = JComboBox<LevelItem>()
    private val layerCombo = JComboBox<Int>()
    private val faceCombo = JComboBox<Int>()
    private val sliceCombo = JComboBox<Int>()
    private val channelCombo = JComboBox<ChannelView>()
    private val zoomLabel = JBLabel("100%")
    private val statusLabel = JBLabel("")
    private val errorTitle = JBLabel("")
    private val errorText = JBTextArea()
    private val layerLabel = JBLabel(KtxViewerBundle.message("toolbar.layer"))
    private val faceLabel = JBLabel(KtxViewerBundle.message("toolbar.face"))
    private val sliceLabel = JBLabel(KtxViewerBundle.message("toolbar.slice"))
    private val LOG = Logger.getInstance(KtxEditorPanel::class.java)

    private var texture: KtxTexture? = null
    private var updatingUi = false
    private var disposed = false
    private var pendingState: KtxEditorState? = null
    private var current: DecodedImage? = null
    private var currentScale: Double? = null
    private var diffPanel: KtxDiffPanel? = null
    private var singleDecodeDeferred = false

    private val cache = object : LinkedHashMap<Long, DecodedImage>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, DecodedImage>): Boolean {
            var total = 0L
            for (value in values) total += value.pixels.size * 4L
            return total > CACHE_BUDGET
        }
    }

    init {
        toolbar = createToolbar()
        add(toolbar, BorderLayout.NORTH)
        add(createCards(), BorderLayout.CENTER)
        add(createStatusBar(), BorderLayout.SOUTH)
        load()
    }

    val preferredFocus: JComponent get() = canvas

    // ------------------------------------------------------------------ UI construction

    private fun createToolbar(): JComponent {
        val panel = JPanel(BorderLayout())
        panel.border = JBUI.Borders.empty(4, 6)

        val left = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        left.add(JBLabel(KtxViewerBundle.message("toolbar.mip")))
        mipCombo.isFocusable = false
        mipCombo.preferredSize = Dimension(JBUI.scale(160), mipCombo.preferredSize.height)
        mipCombo.addActionListener { onLevelSelected() }
        left.add(mipCombo)

        layerCombo.isFocusable = false
        layerCombo.addActionListener { if (!updatingUi) requestDecode() }
        faceCombo.isFocusable = false
        faceCombo.addActionListener { if (!updatingUi) requestDecode() }
        sliceCombo.isFocusable = false
        sliceCombo.addActionListener { if (!updatingUi) requestDecode() }
        for (part in listOf(layerLabel, layerCombo, faceLabel, faceCombo, sliceLabel, sliceCombo)) {
            part.isVisible = false
            left.add(part)
        }

        left.add(JBLabel(KtxViewerBundle.message("toolbar.channel")))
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
        channelCombo.addActionListener { if (!updatingUi) showCurrent(keepZoom = true) }
        left.add(channelCombo)

        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0))
        right.add(createButton("\u2212") { canvas.zoomOut() })
        zoomLabel.horizontalAlignment = SwingConstants.CENTER
        zoomLabel.preferredSize = Dimension(JBUI.scale(56), zoomLabel.preferredSize.height)
        right.add(zoomLabel)
        right.add(createButton("+") { canvas.zoomIn() })
        right.add(createButton(KtxViewerBundle.message("toolbar.fit")) { canvas.fit() })
        right.add(createButton(KtxViewerBundle.message("toolbar.actual")) { canvas.actualSize() })
        compareButton = createButton(KtxViewerBundle.message("toolbar.compare")) { chooseCompareFile() }
        compareButton.isEnabled = false
        right.add(compareButton)
        right.add(createButton(KtxViewerBundle.message("toolbar.export")) { exportPng() })
        right.add(createButton(KtxViewerBundle.message("toolbar.reload")) { load() })

        panel.add(left, BorderLayout.WEST)
        panel.add(right, BorderLayout.EAST)
        return panel
    }

    private fun createButton(text: String, action: () -> Unit): JButton {
        val button = JButton(text)
        button.isFocusable = false
        button.margin = Insets(2, 8, 2, 8)
        button.addActionListener { action() }
        return button
    }

    private fun createCards(): JComponent {
        canvas.onPixelHovered = { x, y, argb -> showPixel(x, y, argb) }
        canvas.onZoomChanged = { scale ->
            zoomLabel.text = KtxViewerBundle.message("zoom.percent", (scale * 100).roundToInt())
        }

        splitter.firstComponent = canvas
        splitter.secondComponent = infoPanel
        splitter.setDividerWidth(JBUI.scale(1))

        cards.add(createLoadingCard(), CARD_LOADING)
        cards.add(createErrorCard(), CARD_ERROR)
        cards.add(splitter, CARD_IMAGE)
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

        val body = JPanel(BorderLayout(0, 8))
        body.add(errorTitle, BorderLayout.NORTH)
        body.add(errorText, BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        buttons.add(createButton(KtxViewerBundle.message("toolbar.reload")) { load() })
        buttons.add(createButton(KtxViewerBundle.message("toolbar.openInSystem")) { openInSystem() })

        val panel = JPanel(BorderLayout(0, 12))
        panel.border = JBUI.Borders.empty(28)
        panel.add(body, BorderLayout.CENTER)
        panel.add(buttons, BorderLayout.SOUTH)
        return panel
    }

    private fun createStatusBar(): JComponent {
        val panel = JPanel(BorderLayout())
        val borderColor = UIManager.getColor("Borders.color") ?: java.awt.Color.GRAY
        panel.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, borderColor),
            JBUI.Borders.empty(3, 8),
        )
        statusLabel.text = KtxViewerBundle.message("status.ready")
        panel.add(statusLabel, BorderLayout.WEST)
        return panel
    }

    private fun showCard(name: String) {
        (cards.layout as CardLayout).show(cards, name)
    }

    // ------------------------------------------------------------------ loading and decoding

    private fun load() {
        showCard(CARD_LOADING)
        statusLabel.text = KtxViewerBundle.message("status.decoding")
        // Compare is disabled while the load is in flight so the user cannot start a compare
        // session that a late onTextureLoaded would tear down (see the isComparing guard there).
        compareButton.isEnabled = false
        object : Task.Backgroundable(project, KtxViewerBundle.message("task.decoding"), true) {
            private var parsed: KtxTexture? = null
            private var failure: Throwable? = null
            private var image: DecodedImage? = null
            private var decodedLevel = 0
            private val startedAt = System.nanoTime()

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    val bytes = ApplicationManager.getApplication()
                        .runReadAction(Computable { file.contentsToByteArray() })
                    val texture = KtxReader.parse(bytes)
                    parsed = texture
                    val state = pendingState
                    val level = (state?.level ?: 0).coerceIn(0, texture.info.levelCount - 1)
                    decodedLevel = level
                    indicator.text = KtxViewerBundle.message("task.level", level)
                    image = TextureDecoder.decode(
                        texture,
                        level,
                        state?.layer ?: 0,
                        state?.face ?: 0,
                        state?.slice ?: 0,
                    )
                    val millis = (System.nanoTime() - startedAt) / 1_000_000
                    LOG.info(
                        "KTX editor: ${file.path}, ${bytes.size} B, ${texture.info.format.name}, " +
                            "decoded in $millis ms",
                    )
                } catch (throwable: Throwable) {
                    failure = throwable
                    LOG.warn("KTX editor failed to open ${file.path}", throwable)
                }
            }

            override fun onSuccess() {
                if (disposed) return
                val texture = parsed
                val error = failure
                val decoded = image
                when {
                    texture != null && decoded != null -> onTextureLoaded(texture, decoded, decodedLevel)
                    error != null -> showError(error)
                }
            }
        }.queue()
    }

    private fun onTextureLoaded(texture: KtxTexture, image: DecodedImage, level: Int) {
        this.texture = texture
        infoPanel.update(texture)
        populateCombos(texture)

        val state = pendingState
        if (state != null) {
            updatingUi = true
            mipCombo.selectedIndex = level
            selectValue(layerCombo, state.layer)
            selectValue(faceCombo, state.face)
            selectValue(sliceCombo, state.slice)
            selectValue(channelCombo, ChannelView.fromName(state.channel))
            updatingUi = false
            currentScale = state.scale
        }
        cache[key(level, layer(), face(), slice())] = image
        current = image
        pendingState = null
        // A load that finished while a compare session is active must not disturb the diff card:
        // only the single-view model is refreshed, the compare UI stays exactly as it is.
        if (isComparing()) return
        showCurrent()
        showCard(CARD_IMAGE)
        updateStatusForImage(image)
        if (!isComparing()) compareButton.isEnabled = true
        if (state != null && state.comparePath.isNotEmpty()) reopenCompare(state)
    }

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
        mipCombo.selectedIndex = 0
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
    }

    private fun requestDecode() {
        val texture = texture ?: return
        val level = levelIndex()
        val layer = layer()
        val face = face()
        val slice = slice()
        val cached = cache[key(level, layer, face, slice)]
        if (cached != null) {
            val sameSize = current?.width == cached.width && current?.height == cached.height
            current = cached
            showCurrent(keepZoom = sameSize)
            updateStatusForImage(cached)
            return
        }
        // While comparing the status line belongs to the diff panel (same guard as onSuccess).
        if (!isComparing()) statusLabel.text = KtxViewerBundle.message("status.decoding")
        object : Task.Backgroundable(project, KtxViewerBundle.message("task.level", level), true) {
            private var image: DecodedImage? = null
            private var failure: Throwable? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    image = TextureDecoder.decode(texture, level, layer, face, slice)
                } catch (throwable: Throwable) {
                    failure = throwable
                    LOG.warn("KTX editor failed to decode ${file.path} level $level", throwable)
                }
            }

            override fun onSuccess() {
                if (disposed) return
                val decoded = image
                val error = failure
                if (decoded != null) {
                    cache[key(level, layer, face, slice)] = decoded
                    current = decoded
                    showCurrent()
                    // While a compare session is active the status line belongs to the diff panel.
                    if (!isComparing()) updateStatusForImage(decoded)
                } else if (error != null) {
                    showError(error)
                }
            }
        }.queue()
    }

    private fun showCurrent(keepZoom: Boolean = false) {
        val image = current ?: return
        val view = channelCombo.selectedItem as? ChannelView ?: ChannelView.RGB
        val buffered = ChannelRender.render(image.pixels, image.width, image.height, view)
        if (keepZoom) {
            canvas.replaceImage(buffered, image.pixels)
        } else {
            canvas.showImage(buffered, image.pixels, currentScale)
        }
        currentScale = null
    }

    private fun updateStatusForImage(image: DecodedImage) {
        statusLabel.text = KtxViewerBundle.message("size.format", image.width, image.height) +
            "  " + KtxViewerBundle.message(if (image.isOpaque) "status.opaque" else "status.alpha")
    }

    private fun showPixel(x: Int, y: Int, argb: Int) {
        if (x < 0 || y < 0) {
            val image = current
            if (image != null) updateStatusForImage(image) else statusLabel.text = ""
            return
        }
        statusLabel.text = KtxViewerBundle.message(
            "status.pixel",
            x,
            y,
            (argb ushr 16) and 0xFF,
            (argb ushr 8) and 0xFF,
            argb and 0xFF,
            (argb ushr 24) and 0xFF,
        )
    }

    // ------------------------------------------------------------------ export and errors

    private fun exportPng() {
        val image = current
        if (image == null) {
            Messages.showInfoMessage(
                project,
                KtxViewerBundle.message("export.noImage"),
                KtxViewerBundle.message("export.title"),
            )
            return
        }
        val descriptor = FileSaverDescriptor(
            KtxViewerBundle.message("export.title"),
            KtxViewerBundle.message("export.description"),
            "png",
        )
        val dialog = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
        val target = dialog.save(file.parent, file.nameWithoutExtension + ".png") ?: return
        val targetPath = target.file.path
        try {
            ImageIO.write(image.toBufferedImage(), "png", File(targetPath))
            LOG.info("KTX editor: exported $targetPath")
        } catch (throwable: Exception) {
            Messages.showErrorDialog(
                project,
                KtxViewerBundle.message("export.failed", targetPath, throwable.message ?: ""),
                KtxViewerBundle.message("export.title"),
            )
        }
    }

    private fun showError(throwable: Throwable) {
        // A main-file failure during compare mode (only reachable from a leftover background
        // task) must not leave the dead diff card on screen.
        if (isComparing()) exitCompare()
        val (title, text) = describeError(throwable)
        errorTitle.text = title
        errorText.text = text
        errorText.caretPosition = 0
        compareButton.isEnabled = false
        showCard(CARD_ERROR)
        statusLabel.text = ""
    }

    private fun openInSystem() {
        try {
            java.awt.Desktop.getDesktop().open(File(file.path))
        } catch (throwable: Exception) {
            Messages.showErrorDialog(
                project,
                throwable.message ?: throwable.javaClass.simpleName,
                KtxViewerBundle.message("toolbar.openInSystem"),
            )
        }
    }

    // ------------------------------------------------------------------ compare mode

    /** Offers the KTX file chooser and starts a comparison with the chosen texture. */
    private fun chooseCompareFile() {
        val descriptor = FileChooserDescriptorFactory.singleFile()
            .withTitle(KtxViewerBundle.message("compare.choose.title"))
            .withDescription(KtxViewerBundle.message("compare.choose.description"))
            .withExtensionFilter(KtxFileType.INSTANCE)
        val chosen = FileChooser.chooseFile(descriptor, project, file) ?: return
        if (chosen == file || chosen.path == file.path) {
            Messages.showInfoMessage(
                project,
                KtxViewerBundle.message("compare.sameFile"),
                KtxViewerBundle.message("compare.title"),
            )
            return
        }
        startCompare(chosen)
    }

    /**
     * Replaces the single view with a side-by-side comparison against [other]. Returns false with
     * no side effects when the main texture is not loaded yet, [other] is unusable (the panel's
     * own file, a directory, invalid, or not a ktx/ktx2 file) or compare mode is already active.
     * Decoding of both sides runs asynchronously inside the new [KtxDiffPanel].
     */
    internal fun startCompare(other: VirtualFile): Boolean {
        if (texture == null) return false
        if (isComparing()) return false
        if (other == file || other.path == file.path) return false
        if (other.isDirectory) return false
        if (!other.isValid) return false
        if (!isKtxTexture(other)) return false
        return beginCompare(other, captureSingleState(), silentFallback = false)
    }

    /** Leaves compare mode; the single view and its state are left as they were. Idempotent. */
    internal fun exitCompare() {
        val panel = diffPanel ?: return
        diffPanel = null
        panel.dispose()
        cards.remove(panel)
        showCard(CARD_IMAGE)
        toolbar.isVisible = true
        compareButton.isEnabled = texture != null
        val image = current
        if (image != null) updateStatusForImage(image) else statusLabel.text = KtxViewerBundle.message("status.ready")
        // Re-sync the single view only when applySingleState actually deferred its decode
        // (restore-after-load): the restored selection may sit undecoded and beginCompare
        // cleared the single-view cache. In the interactive path the canvas and current already
        // match the selection, and decoding here would refit the view and lose the zoom/pan.
        if (singleDecodeDeferred) {
            singleDecodeDeferred = false
            requestDecode()
        }
    }

    internal fun isComparing(): Boolean = diffPanel != null

    internal fun diffPanelOrNull(): KtxDiffPanel? = diffPanel

    private fun beginCompare(other: VirtualFile, state: KtxEditorState, silentFallback: Boolean): Boolean {
        if (isComparing()) return false
        // The single-view LRU is redundant while both sides keep their own decoded-level caches.
        cache.clear()
        // A fresh session starts clean: only applySingleState during this session may defer a
        // decode for exitCompare to re-sync.
        singleDecodeDeferred = false
        val panel = KtxDiffPanel(
            project,
            rightFile = other,
            leftFile = file,
            state = state,
            silentFallback = silentFallback,
        )
        panel.onStatusText = { statusLabel.text = it }
        panel.onExit = { exitCompare() }
        diffPanel = panel
        cards.add(panel, CARD_DIFF)
        showCard(CARD_DIFF)
        toolbar.isVisible = false
        compareButton.isEnabled = false
        // Assigned last on purpose: in headless test mode background tasks run synchronously, so
        // a side can fail inside the KtxDiffPanel constructor. If it already did, assigning the
        // listener fires it immediately (see KtxDiffPanel.onSilentFallback) and exitCompare tears
        // down the card that was just attached.
        if (silentFallback) panel.onSilentFallback = { exitCompare() }
        return true
    }

    private fun isKtxTexture(candidate: VirtualFile): Boolean {
        val extension = candidate.extension ?: return false
        return extension.equals("ktx", ignoreCase = true) || extension.equals("ktx2", ignoreCase = true)
    }

    // ------------------------------------------------------------------ state

    fun captureState(): FileEditorState = diffPanel?.captureState() ?: captureSingleState()

    private fun captureSingleState(): KtxEditorState = KtxEditorState(
        level = levelIndex(),
        layer = layer(),
        face = face(),
        slice = slice(),
        channel = (channelCombo.selectedItem as? ChannelView ?: ChannelView.RGB).name,
        scale = canvas.currentScale,
    )

    fun restoreState(state: FileEditorState) {
        if (state !is KtxEditorState) return
        if (texture == null) {
            pendingState = state
            return
        }
        if (state.comparePath.isNotEmpty()) reopenCompare(state)
        // The single-view fields are applied even when the compare session reopened successfully:
        // the saved selection must survive a later exit back to the single view. The decode is
        // deferred while the diff card is up (see applySingleState); exitCompare re-syncs then.
        applySingleState(state)
    }

    /**
     * Reopens compare mode for a restored state. A compare failure on either side falls back to
     * the single view silently. Returns false (staying in the single view) when
     * [KtxEditorState.comparePath] no longer resolves to a valid ktx/ktx2 file.
     */
    private fun reopenCompare(state: KtxEditorState): Boolean {
        val resolved = LocalFileSystem.getInstance().refreshAndFindFileByPath(state.comparePath) ?: return false
        if (resolved.isDirectory || !resolved.isValid || !isKtxTexture(resolved)) return false
        return beginCompare(resolved, state, silentFallback = true)
    }

    private fun applySingleState(state: KtxEditorState) {
        updatingUi = true
        val levelCount = texture?.info?.levelCount ?: 1
        mipCombo.selectedIndex = state.level.coerceIn(0, levelCount - 1)
        selectValue(layerCombo, state.layer)
        selectValue(faceCombo, state.face)
        selectValue(sliceCombo, state.slice)
        selectValue(channelCombo, ChannelView.fromName(state.channel))
        updatingUi = false
        currentScale = state.scale
        // While a compare session is open the single view is hidden and beginCompare cleared its
        // cache: decoding now would run a background task for an invisible level whose failure
        // would tear the session down (showError -> exitCompare). Defer instead and record it:
        // exitCompare re-syncs the view (selected level and currentScale) only in that case;
        // outside compare the canvas already matches the selection, so no flag and no deferral.
        if (isComparing()) {
            singleDecodeDeferred = true
        } else {
            singleDecodeDeferred = false
            requestDecode()
        }
    }

    private fun levelIndex(): Int = (mipCombo.selectedItem as? LevelItem)?.index ?: 0
    private fun layer(): Int = layerCombo.selectedItem as? Int ?: 0
    private fun face(): Int = faceCombo.selectedItem as? Int ?: 0
    private fun slice(): Int = sliceCombo.selectedItem as? Int ?: 0

    private fun key(level: Int, layer: Int, face: Int, slice: Int): Long =
        (level.toLong() shl 30) or (layer.toLong() shl 20) or (face.toLong() shl 10) or slice.toLong()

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
        canvas.onPixelHovered = null
        canvas.onZoomChanged = null
        diffPanel?.dispose()
        diffPanel = null
        cache.clear()
    }

    /** Test hook: the decoded image that is currently shown, `null` while loading or on error. */
    internal fun currentImageOrNull(): DecodedImage? = current

    private data class LevelItem(val index: Int, val text: String) {
        override fun toString(): String = text
    }

    private companion object {
        const val CARD_LOADING = "loading"
        const val CARD_ERROR = "error"
        const val CARD_IMAGE = "image"
        const val CARD_DIFF = "diff"

        const val CACHE_BUDGET = 256L * 1024 * 1024
    }
}
