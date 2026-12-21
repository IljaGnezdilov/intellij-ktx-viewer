package org.cprime.ktxviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBSplitter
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
import org.cprime.ktxviewer.ui.KtxInfoPanel
import org.cprime.ktxviewer.ui.KtxToolbar
import org.cprime.ktxviewer.ui.KtxToolbarLayout
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.io.File
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.UIManager
import kotlin.math.roundToInt

/**
 * The main view: a toolbar with mip/layer/face/slice and channel selection plus the zoom block,
 * the image canvas and the metadata panel. Decoding runs on a background thread and decoded levels
 * are cached. Comparison of two textures lives in its own tab ([KtxDiffPanel]).
 */
class KtxEditorPanel(
    private val project: Project,
    private val file: VirtualFile,
) : JPanel(BorderLayout()), Disposable {

    private val canvas = ImageCanvas()
    private val infoPanel = KtxInfoPanel()
    private val splitter = JBSplitter(false, 0.72f)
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

    private val cache = object : LinkedHashMap<DecodeKey, DecodedImage>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DecodeKey, DecodedImage>): Boolean {
            var total = 0L
            for (value in values) total += value.pixels.size * 4L
            return total > CACHE_BUDGET
        }
    }

    init {
        add(createToolbar(), BorderLayout.NORTH)
        add(createCards(), BorderLayout.CENTER)
        add(createStatusBar(), BorderLayout.SOUTH)
        load()
    }

    val preferredFocus: JComponent get() = canvas

    // ------------------------------------------------------------------ UI construction

    private fun createToolbar(): JComponent {
        // leftCount = 15: the ten base slots (mip label/combo, hidden layer/face/slice pairs,
        // channel label/combo) followed by the five zoom slots (ZoomIn, zoom label, ZoomOut, Fit,
        // 1:1) in the left group; Export and Reload are right-pinned actions.
        val panel = JPanel(KtxToolbarLayout(leftCount = 15))
        panel.border = JBUI.Borders.empty(4, 6)

        panel.add(JBLabel(KtxViewerBundle.message("toolbar.mip")))
        mipCombo.isFocusable = false
        mipCombo.preferredSize = Dimension(JBUI.scale(160), mipCombo.preferredSize.height)
        mipCombo.addActionListener { onLevelSelected() }
        panel.add(mipCombo)

        layerCombo.isFocusable = false
        layerCombo.addActionListener { if (!updatingUi) requestDecode() }
        faceCombo.isFocusable = false
        faceCombo.addActionListener { if (!updatingUi) requestDecode() }
        sliceCombo.isFocusable = false
        sliceCombo.addActionListener { if (!updatingUi) requestDecode() }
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
        channelCombo.addActionListener { if (!updatingUi) showCurrent(keepZoom = true) }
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
        panel.add(
            KtxToolbar.iconButton(AllIcons.General.Export, KtxViewerBundle.message("toolbar.export")) {
                exportPng()
            },
        )
        panel.add(
            KtxToolbar.iconButton(AllIcons.Actions.Refresh, KtxViewerBundle.message("toolbar.reload")) {
                load()
            },
        )

        return panel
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
        buttons.add(
            KtxToolbar.labeledButton(
                KtxViewerBundle.message("toolbar.reload"),
                AllIcons.Actions.Refresh,
            ) { load() },
        )
        buttons.add(
            KtxToolbar.labeledButton(
                KtxViewerBundle.message("toolbar.openInSystem"),
                AllIcons.Ide.External_link_arrow,
            ) { openInSystem() },
        )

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
        cache[DecodeKey(level, layer(), face(), slice())] = image
        current = image
        pendingState = null
        showCurrent()
        showCard(CARD_IMAGE)
        updateStatusForImage(image)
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
        val cached = cache[DecodeKey(level, layer, face, slice)]
        if (cached != null) {
            val sameSize = current?.width == cached.width && current?.height == cached.height
            current = cached
            showCurrent(keepZoom = sameSize)
            updateStatusForImage(cached)
            return
        }
        statusLabel.text = KtxViewerBundle.message("status.decoding")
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
                    cache[DecodeKey(level, layer, face, slice)] = decoded
                    current = decoded
                    showCurrent()
                    updateStatusForImage(decoded)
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
        val (title, text) = describeError(throwable)
        errorTitle.text = title
        errorText.text = text
        errorText.caretPosition = 0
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

    // ------------------------------------------------------------------ state

    fun captureState(): FileEditorState = KtxEditorState(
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
        applySingleState(state)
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
        requestDecode()
    }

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
        canvas.onPixelHovered = null
        canvas.onZoomChanged = null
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

        const val CACHE_BUDGET = 256L * 1024 * 1024
    }
}
