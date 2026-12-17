package org.cprime.ktxviewer.ui

/**
 * A snapshot of a canvas view in the normalized UV coordinates of the texture (0..1 over the image).
 */
data class UvView(
    val centerU: Double,
    val centerV: Double,
    /** Visible viewport width in U units: uMax - uMin. */
    val spanU: Double,
)

/**
 * Conversions between the canvas view transform (scale plus image origin) and [UvView].
 */
object UvViewMath {

    /** Smallest zoom the view can be scaled down to. */
    const val MIN_SCALE = 0.02

    /** Largest zoom the view can be scaled up to. */
    const val MAX_SCALE = 32.0

    /** Canvas view transform: image pixels multiplied by [scale] and shifted by the origin. */
    data class Transform(
        val scale: Double,
        val originX: Double,
        val originY: Double,
    )

    /**
     * Snapshots the transformed view as a [UvView]: the viewport centre in UV coordinates and the
     * visible viewport width in U units.
     *
     * Requires positive dimensions and a positive finite scale.
     */
    fun toUvView(
        imageWidth: Int,
        imageHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        scale: Double,
        originX: Double,
        originY: Double,
    ): UvView {
        require(imageWidth > 0) { "imageWidth must be positive, was $imageWidth" }
        require(imageHeight > 0) { "imageHeight must be positive, was $imageHeight" }
        require(viewportWidth > 0) { "viewportWidth must be positive, was $viewportWidth" }
        require(viewportHeight > 0) { "viewportHeight must be positive, was $viewportHeight" }
        require(scale > 0.0 && scale.isFinite()) { "scale must be positive and finite, was $scale" }
        val centerU = (viewportWidth / 2.0 - originX) / (imageWidth * scale)
        val centerV = (viewportHeight / 2.0 - originY) / (imageHeight * scale)
        val spanU = viewportWidth / (imageWidth * scale)
        return UvView(centerU, centerV, spanU)
    }

    /**
     * Computes the transform that puts (centerU, centerV) into the centre of the target viewport
     * and shows [UvView.spanU] pixels of the image across its width. The scale is computed from
     * spanU and clamped into [MIN_SCALE..MAX_SCALE]; the origin is derived from the clamped
     * scale, so the centre itself is preserved exactly.
     *
     * Requires positive dimensions and a positive finite spanU.
     */
    fun toTransform(
        imageWidth: Int,
        imageHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        uv: UvView,
    ): Transform {
        require(imageWidth > 0) { "imageWidth must be positive, was $imageWidth" }
        require(imageHeight > 0) { "imageHeight must be positive, was $imageHeight" }
        require(viewportWidth > 0) { "viewportWidth must be positive, was $viewportWidth" }
        require(viewportHeight > 0) { "viewportHeight must be positive, was $viewportHeight" }
        require(uv.spanU > 0.0 && uv.spanU.isFinite()) { "spanU must be positive and finite, was ${uv.spanU}" }
        val scale = (viewportWidth / (imageWidth * uv.spanU)).coerceIn(MIN_SCALE, MAX_SCALE)
        val originX = viewportWidth / 2.0 - uv.centerU * imageWidth * scale
        val originY = viewportHeight / 2.0 - uv.centerV * imageHeight * scale
        return Transform(scale, originX, originY)
    }
}

/**
 * Copies the UV view between two [ImageCanvas]s so both sides stay visually aligned.
 *
 * The sync does not listen for anything by itself: the diff panel wires it up through
 * [ImageCanvas.onViewChanged] and calls [syncFromLeft] / [syncFromRight] from there. The
 * [applying] guard breaks the re-entrancy in case both sides are ever wired back into the sync.
 */
class UvViewSync(
    private val left: ImageCanvas,
    private val right: ImageCanvas,
) {

    /** When false, both sync methods are no-ops. */
    var enabled: Boolean = false

    private var applying = false

    /** Takes the view of the left canvas and applies it to the right one. */
    fun syncFromLeft() = sync(source = left, target = right)

    /** Takes the view of the right canvas and applies it to the left one. */
    fun syncFromRight() = sync(source = right, target = left)

    private fun sync(source: ImageCanvas, target: ImageCanvas) {
        if (!enabled || applying) return
        val view = source.uvView() ?: return
        applying = true
        try {
            target.setUvView(view)
        } finally {
            applying = false
        }
    }
}