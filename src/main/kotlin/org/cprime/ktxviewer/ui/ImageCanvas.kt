package org.cprime.ktxviewer.ui

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.TexturePaint
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import javax.swing.JComponent
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Draws a decoded texture with zoom and pan, over the usual checkerboard for transparency.
 *
 * The component owns the view transform (scale plus image origin) instead of using a scroll pane,
 * which keeps panning smooth on 4K textures and lets the wheel zoom towards the cursor.
 */
class ImageCanvas : JComponent() {

    var onPixelHovered: ((x: Int, y: Int, argb: Int) -> Unit)? = null
    var onZoomChanged: ((Double) -> Unit)? = null

    /**
     * Notified after a user or command view change: pan drag, wheel zoom, [zoomIn], [zoomOut],
     * [fit], [actualSize]. Never called from [showImage], [replaceImage], [setScale], [setUvView],
     * [fitSilently] or the pending-scale fit path.
     */
    var onViewChanged: (() -> Unit)? = null

    private var image: BufferedImage? = null
    private var pixels: IntArray = IntArray(0)

    private var scale = 1.0
    private var originX = 0.0
    private var originY = 0.0

    private var dragging = false
    private var dragStart = Point()
    private var dragOriginX = 0.0
    private var dragOriginY = 0.0

    private val checker = createCheckerPaint()
    private val border = JBColor(Color(0x808080), Color(0x606060))

    init {
        isOpaque = true
        minimumSize = Dimension(0, 0)
        preferredSize = JBUI.size(640, 480)
        cursor = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)
        installMouseHandlers()
        installKeys()
    }

    val imageWidth: Int get() = image?.width ?: 0
    val imageHeight: Int get() = image?.height ?: 0
    val currentScale: Double get() = scale

    /**
     * Shows a decoded image. A `null` scale fits it into the viewport, a value restores a saved
     * zoom; both are applied once the component has real bounds.
     */
    fun showImage(image: BufferedImage?, pixels: IntArray, scale: Double?) {
        this.image = image
        this.pixels = pixels
        pendingScale = scale
        fitPending = scale == null
        repaint()
        if (width > 0 && height > 0) applyPending()
    }

    /** Fits the image into the viewport without zooming in beyond 8x. */
    fun fit() = fitInternal(notify = true)

    /**
     * The same fit geometry as [fit] but silent: no [onViewChanged] notification. For fitting the
     * view as part of a state change rather than a user command, where a notification would
     * trigger the reaction wired to it -- the comparison panel fits both sides silently on mode
     * changes so the live sync cannot copy one side's fit over the other's.
     */
    internal fun fitSilently() = fitInternal(notify = false)

    /**
     * The fit body; [notify] selects whether a command-driven call reports the new view. The
     * pending path from [showImage] passes false so a freshly shown image is silent.
     */
    private fun fitInternal(notify: Boolean) {
        val current = image ?: run {
            repaint()
            return
        }
        if (width <= 0 || height <= 0) return
        val margin = 16
        val availableWidth = max(1, width - margin * 2)
        val availableHeight = max(1, height - margin * 2)
        scale = min(availableWidth.toDouble() / current.width, availableHeight.toDouble() / current.height)
            .coerceIn(MIN_SCALE, 8.0)
        center()
        notifyZoom()
        repaint()
        if (notify) onViewChanged?.invoke()
    }

    /** Shows one image pixel as one screen pixel. */
    fun actualSize() {
        val current = image ?: return
        scale = 1.0
        center()
        notifyZoom()
        repaint()
        hoverAt(lastMouse)
        onViewChanged?.invoke()
    }

    fun zoomIn() = zoomBy(1.25, Point(width / 2, height / 2))

    fun zoomOut() = zoomBy(1 / 1.25, Point(width / 2, height / 2))

    private fun center() {
        val current = image ?: return
        originX = (width - current.width * scale) / 2.0
        originY = (height - current.height * scale) / 2.0
    }

    private fun zoomBy(factor: Double, anchor: Point) {
        if (image == null) return
        val target = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        if (target == scale) return
        val ratio = target / scale
        originX = anchor.x - (anchor.x - originX) * ratio
        originY = anchor.y - (anchor.y - originY) * ratio
        scale = target
        notifyZoom()
        repaint()
        hoverAt(anchor)
        onViewChanged?.invoke()
    }

    private fun notifyZoom() {
        onZoomChanged?.invoke(scale)
    }

    // ---------------------------------------------------------------- painting

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        try {
            g.color = UIUtil.getPanelBackground()
            g.fillRect(0, 0, width, height)

            val current = image ?: run {
                g.color = UIUtil.getLabelDisabledForeground()
                g.drawString("—", width / 2, height / 2)
                return
            }
            val drawWidth = (current.width * scale).roundToInt().coerceAtLeast(1)
            val drawHeight = (current.height * scale).roundToInt().coerceAtLeast(1)
            val x = originX.roundToInt()
            val y = originY.roundToInt()

            g.clip = Rectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble())
            g.paint = checker
            g.fillRect(x, y, drawWidth, drawHeight)

            g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                if (scale >= 1.0) RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
                else RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            val composite = g.composite
            g.composite = AlphaComposite.SrcOver
            g.drawImage(current, x, y, drawWidth, drawHeight, null)
            g.composite = composite

            g.color = border
            g.stroke = BasicStroke(1f)
            g.drawRect(x, y, drawWidth - 1, drawHeight - 1)
        } finally {
            g.dispose()
        }
    }

    // ---------------------------------------------------------------- interaction

    private var lastMouse: Point = Point()

    private fun installMouseHandlers() {
        val handler = object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (event.button != MouseEvent.BUTTON1 || image == null) {
                    requestFocusInWindow()
                    return
                }
                requestFocusInWindow()
                dragging = true
                dragStart = event.point
                dragOriginX = originX
                dragOriginY = originY
                cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
            }

            override fun mouseReleased(event: MouseEvent) {
                if (event.button != MouseEvent.BUTTON1) return
                dragging = false
                cursor = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)
            }

            override fun mouseDragged(event: MouseEvent) {
                if (!dragging) {
                    hoverAt(event.point)
                    return
                }
                originX = dragOriginX + event.x - dragStart.x
                originY = dragOriginY + event.y - dragStart.y
                repaint()
                onViewChanged?.invoke()
            }

            override fun mouseMoved(event: MouseEvent) = hoverAt(event.point)

            override fun mouseExited(event: MouseEvent) = clearHover()

            override fun mouseWheelMoved(event: MouseWheelEvent) {
                if (image == null) return
                val rotation = if (event.preciseWheelRotation == 0.0) {
                    event.wheelRotation.toDouble()
                } else {
                    event.preciseWheelRotation
                }
                zoomBy(1.15.pow(-rotation), event.point)
            }
        }
        addMouseListener(handler)
        addMouseMotionListener(handler)
        addMouseWheelListener(handler)
    }

    private fun installKeys() {
        val inputMap = getInputMap(WHEN_FOCUSED)
        val actionMap = actionMap
        inputMap.put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_0, 0), "ktx-fit")
        inputMap.put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_1, 0), "ktx-actual")
        inputMap.put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_PLUS, 0), "ktx-zoom-in")
        inputMap.put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_EQUALS, 0), "ktx-zoom-in")
        inputMap.put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_MINUS, 0), "ktx-zoom-out")
        actionMap.put("ktx-fit", object : javax.swing.AbstractAction() {
            override fun actionPerformed(event: java.awt.event.ActionEvent) = fit()
        })
        actionMap.put("ktx-actual", object : javax.swing.AbstractAction() {
            override fun actionPerformed(event: java.awt.event.ActionEvent) = actualSize()
        })
        actionMap.put("ktx-zoom-in", object : javax.swing.AbstractAction() {
            override fun actionPerformed(event: java.awt.event.ActionEvent) = zoomIn()
        })
        actionMap.put("ktx-zoom-out", object : javax.swing.AbstractAction() {
            override fun actionPerformed(event: java.awt.event.ActionEvent) = zoomOut()
        })
        isFocusable = true
    }

    private fun hoverAt(point: Point) {
        lastMouse = point
        val current = image ?: return
        val imageX = ((point.x - originX) / scale).toInt()
        val imageY = ((point.y - originY) / scale).toInt()
        if (imageX < 0 || imageY < 0 || imageX >= current.width || imageY >= current.height) {
            clearHover()
            return
        }
        val argb = if (imageY * current.width + imageX < pixels.size) {
            pixels[imageY * current.width + imageX]
        } else {
            0
        }
        onPixelHovered?.invoke(imageX, imageY, argb)
    }

    private fun clearHover() {
        onPixelHovered?.invoke(-1, -1, 0)
    }

    /** Restores a previously saved scale, keeping the current centre. */
    fun setScale(value: Double) {
        if (image == null) {
            pendingScale = value
            return
        }
        val centreX = width / 2.0
        val centreY = height / 2.0
        val imageCentreX = (centreX - originX) / scale
        val imageCentreY = (centreY - originY) / scale
        scale = value.coerceIn(MIN_SCALE, MAX_SCALE)
        originX = centreX - imageCentreX * scale
        originY = centreY - imageCentreY * scale
        notifyZoom()
        repaint()
    }

    private var pendingScale: Double? = null
    private var fitPending = false

    /**
     * Replaces the pixels without touching the zoom or the pan, for channel switches and other
     * changes that keep the same level on screen.
     */
    fun replaceImage(image: BufferedImage, pixels: IntArray) {
        if (this.image == null || this.image!!.width != image.width || this.image!!.height != image.height) {
            showImage(image, pixels, null)
            return
        }
        this.image = image
        this.pixels = pixels
        repaint()
    }

    private fun applyPending() {
        if (image == null) return
        if (fitPending) {
            fitPending = false
            pendingScale = null
            // Silent fit path: showing an image must not look like a user view change.
            fitInternal(notify = false)
            return
        }
        pendingScale?.let {
            pendingScale = null
            scale = it.coerceIn(MIN_SCALE, MAX_SCALE)
            center()
            notifyZoom()
            repaint()
        }
    }

    /**
     * The visible part of the image as a UV view, or null when there is no image or the canvas has
     * no real bounds yet.
     */
    fun uvView(): UvView? {
        val current = image ?: return null
        if (width <= 0 || height <= 0) return null
        return UvViewMath.toUvView(current.width, current.height, width, height, scale, originX, originY)
    }

    /**
     * Applies a UV view: (centerU, centerV) goes into the centre of the viewport, the scale is
     * computed from spanU and clamped into [UvViewMath.MIN_SCALE..UvViewMath.MAX_SCALE].
     * Notifies [onZoomChanged] and repaints; does not notify [onViewChanged]. A no-op without an
     * image or without real bounds; leaves any pending scale/fit untouched.
     */
    fun setUvView(view: UvView) {
        val current = image ?: return
        if (width <= 0 || height <= 0) return
        val transform = UvViewMath.toTransform(current.width, current.height, width, height, view)
        scale = transform.scale
        originX = transform.originX
        originY = transform.originY
        notifyZoom()
        repaint()
    }

    override fun doLayout() {
        super.doLayout()
        // The first layout happens after the texture was set, so fit/zoom can use real bounds.
        applyPending()
    }

    private companion object {
        const val MIN_SCALE = UvViewMath.MIN_SCALE
        const val MAX_SCALE = UvViewMath.MAX_SCALE

        fun createCheckerPaint(): TexturePaint {
            val square = 8
            val tile = BufferedImage(square * 2, square * 2, BufferedImage.TYPE_INT_ARGB)
            val g = tile.createGraphics()
            try {
                val light = JBColor(Color(0xFFFFFF), Color(0x3C3F41))
                val dark = JBColor(Color(0xE0E0E0), Color(0x2B2D2F))
                g.color = light
                g.fillRect(0, 0, square * 2, square * 2)
                g.color = dark
                g.fillRect(0, 0, square, square)
                g.fillRect(square, square, square, square)
            } finally {
                g.dispose()
            }
            return TexturePaint(tile, Rectangle2D.Double(0.0, 0.0, square * 2.0, square * 2.0))
        }
    }
}
