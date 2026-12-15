package org.cprime.ktxviewer.ui

import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Black-box acceptance tests for [UvViewSync] (plan: "Контракт UvViewSync").
 * Two canvases with different textures; sync copies the UV view one way or the other,
 * is disabled by default, and must never loop when both sides are wired back into it.
 */
class UvViewSyncTest {

    private companion object {
        const val EPS = 1e-9
    }

    // ------------------------------------------------------------------ helpers

    private fun solidImage(width: Int, height: Int, argb: Int): BufferedImage {
        val pixels = IntArray(width * height) { argb }
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        System.arraycopy(pixels, 0, (image.raster.dataBuffer as DataBufferInt).data, 0, pixels.size)
        return image
    }

    private fun laidOutCanvas(
        imageWidth: Int,
        imageHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
    ): ImageCanvas {
        val image = solidImage(imageWidth, imageHeight, 0xFF336699.toInt())
        val pixels = IntArray(imageWidth * imageHeight) { 0xFF336699.toInt() }
        val canvas = ImageCanvas()
        canvas.setSize(viewportWidth, viewportHeight)
        canvas.showImage(image, pixels, null)
        canvas.doLayout()
        return canvas
    }

    private fun assertUvClose(expected: UvView, actual: UvView?, tol: Double = EPS, label: String = "") {
        assertNotNull(actual, "$label: uvView() returned null")
        assertEquals(expected.centerU, actual.centerU, tol, "$label centerU")
        assertEquals(expected.centerV, actual.centerV, tol, "$label centerV")
        assertEquals(expected.spanU, actual.spanU, tol, "$label spanU")
    }

    // ------------------------------------------------------------------ disabled

    @Test
    fun `disabled sync leaves the target canvas untouched`() {
        val left = laidOutCanvas(64, 64, 400, 300)
        val right = laidOutCanvas(64, 64, 400, 300)
        val sync = UvViewSync(left, right)
        // enabled defaults to false.
        assertEquals(false, sync.enabled)

        left.setUvView(UvView(0.3, 0.7, 0.25))
        val rightBefore = right.uvView()
        val rightScaleBefore = right.currentScale

        sync.syncFromLeft()
        sync.syncFromRight()

        assertUvClose(rightBefore!!, right.uvView())
        assertEquals(rightScaleBefore, right.currentScale, EPS)
    }

    // ------------------------------------------------------------------ one-way sync

    @Test
    fun `syncFromLeft copies centre and span to the target with the same image size`() {
        val left = laidOutCanvas(128, 128, 400, 300)
        val right = laidOutCanvas(128, 128, 400, 300)
        val sync = UvViewSync(left, right)
        sync.enabled = true

        val view = UvView(0.3, 0.7, 0.25)
        left.setUvView(view)
        sync.syncFromLeft()

        assertUvClose(view, right.uvView(), label = "right")
        // Same image size and viewport -> the same scale.
        assertEquals(left.currentScale, right.currentScale, EPS)
    }

    @Test
    fun `syncFromLeft scales proportionally when the target image is half the size`() {
        val left = laidOutCanvas(1024, 1024, 400, 300)
        val right = laidOutCanvas(512, 512, 400, 300)
        val sync = UvViewSync(left, right)
        sync.enabled = true

        val view = UvView(0.3, 0.7, 0.25)
        left.setUvView(view) // left scale = 400 / (1024 * 0.25) = 1.5625
        sync.syncFromLeft()

        // right: s_raw = 400 / (512 * 0.25) = 3.125, exactly twice the left scale.
        assertUvClose(view, right.uvView(), label = "right")
        assertEquals(2.0 * left.currentScale, right.currentScale, EPS)
    }

    @Test
    fun `syncFromRight copies the view back to the left canvas`() {
        val left = laidOutCanvas(96, 96, 400, 300)
        val right = laidOutCanvas(96, 96, 400, 300)
        val sync = UvViewSync(left, right)
        sync.enabled = true

        val view = UvView(0.62, 0.18, 0.4)
        right.setUvView(view)
        sync.syncFromRight()

        assertUvClose(view, left.uvView(), label = "left")
    }

    // ------------------------------------------------------------------ loop safety

    @Test
    fun `wired canvases propagate user changes without looping or echoing`() {
        val left = laidOutCanvas(128, 128, 400, 300)
        val right = laidOutCanvas(128, 128, 400, 300)
        val sync = UvViewSync(left, right)
        sync.enabled = true

        var rightViewChanges = 0
        left.onViewChanged = { sync.syncFromLeft() }
        right.onViewChanged = {
            rightViewChanges++
            sync.syncFromRight()
        }

        // User zoom on the left must reach the right; the programmatic apply on the right
        // must NOT fire its onViewChanged (contract), so nothing echoes back and the stack
        // stays finite — the test simply finishes.
        val rightScaleBefore = right.currentScale
        left.zoomIn()
        assertTrue(right.currentScale != rightScaleBefore, "left zoomIn must reach the right canvas")
        assertUvClose(left.uvView()!!, right.uvView(), label = "after zoomIn")
        assertEquals(0, rightViewChanges, "programmatic apply must not fire right.onViewChanged")

        val rightScaleAfterZoom = right.currentScale
        left.fit()
        assertTrue(right.currentScale != rightScaleAfterZoom, "left fit must reach the right canvas")
        assertUvClose(left.uvView()!!, right.uvView(), label = "after fit")
        assertEquals(0, rightViewChanges, "programmatic apply must not fire right.onViewChanged")
    }

    // ------------------------------------------------------------------ degenerate targets

    @Test
    fun `sync is a no-op when the target has no image`() {
        val left = laidOutCanvas(64, 64, 400, 300)
        val right = ImageCanvas() // no image, but a real size
        right.setSize(400, 300)
        val sync = UvViewSync(left, right)
        sync.enabled = true

        left.setUvView(UvView(0.3, 0.7, 0.25))
        sync.syncFromLeft() // must not throw

        assertNull(right.uvView(), "target without an image stays empty")
    }

    @Test
    fun `sync is a no-op when the source has no view`() {
        val left = ImageCanvas() // no image
        val right = laidOutCanvas(64, 64, 400, 300)
        val sync = UvViewSync(left, right)
        sync.enabled = true

        val rightBefore = right.uvView()
        val rightScaleBefore = right.currentScale
        sync.syncFromLeft() // uvView() on the source is null -> no-op

        assertUvClose(rightBefore!!, right.uvView())
        assertEquals(rightScaleBefore, right.currentScale, EPS)
    }

    // ------------------------------------------------------------------ clamping on the target

    @Test
    fun `clamp on the target keeps its centre and ends up with a larger actual span`() {
        // Left 1024x1024, right 128x128, both viewports 600x400.
        val left = laidOutCanvas(1024, 1024, 600, 400)
        val right = laidOutCanvas(128, 128, 600, 400)
        val sync = UvViewSync(left, right)
        sync.enabled = true

        // Left scale for spanU = 0.05: 600 / (1024 * 0.05) = 11.71875 (no clamp on the left).
        val view = UvView(0.4, 0.6, 0.05)
        left.setUvView(view)
        sync.syncFromLeft()

        // Right: s_raw = 600 / (128 * 0.05) = 93.75 > MAX_SCALE -> clamped to 32.0.
        assertEquals(UvViewMath.MAX_SCALE, right.currentScale, EPS)
        // Centre is preserved exactly; the actual span is larger than requested
        // (600 / (128 * 32) = 0.146484375 > 0.05) because the scale was clamped.
        val rightView = right.uvView()
        assertNotNull(rightView)
        assertEquals(0.4, rightView.centerU, EPS)
        assertEquals(0.6, rightView.centerV, EPS)
        assertEquals(600.0 / (128.0 * 32.0), rightView.spanU, EPS)
        assertTrue(rightView.spanU > view.spanU, "clamped target shows a wider span than requested")
    }
}
