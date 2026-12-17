package org.cprime.ktxviewer.ui

import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Black-box acceptance tests for the canvas UV-view API (plan: "ImageCanvas changes").
 * Headless, following the ImageCanvasRenderTest pattern: setSize + doLayout + direct dispatch
 * of mouse events, no visible frame.
 *
 * Expected numbers are computed by hand from the contract:
 *  u_c = (VW/2 - ox) / (W * s), spanU = VW / (W * s), pan dx -> u_c' = u_c - dx / (W * s).
 */
class ImageCanvasViewTest {

    private companion object {
        const val EPS = 1e-9
    }

    // ------------------------------------------------------------------ helpers

    private fun solidImage(width: Int, height: Int, argb: Int = 0xFF336699.toInt()): BufferedImage {
        val pixels = IntArray(width * height) { argb }
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        System.arraycopy(pixels, 0, (image.raster.dataBuffer as DataBufferInt).data, 0, pixels.size)
        return image
    }

    /** A canvas with a real size and an image, laid out (same pattern as ImageCanvasRenderTest). */
    private fun laidOutCanvas(
        imageWidth: Int,
        imageHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        scale: Double? = null,
    ): ImageCanvas {
        val image = solidImage(imageWidth, imageHeight)
        val pixels = IntArray(imageWidth * imageHeight) { 0xFF336699.toInt() }
        val canvas = ImageCanvas()
        canvas.setSize(viewportWidth, viewportHeight)
        canvas.showImage(image, pixels, scale)
        canvas.doLayout()
        return canvas
    }

    private fun assertUvClose(expected: UvView, actual: UvView?, tol: Double = EPS) {
        assertNotNull(actual, "uvView() returned null")
        assertEquals(expected.centerU, actual.centerU, tol, "centerU")
        assertEquals(expected.centerV, actual.centerV, tol, "centerV")
        assertEquals(expected.spanU, actual.spanU, tol, "spanU")
    }

    // ------------------------------------------------------------------ uvView presence

    @Test
    fun `uvView is null without an image and before layout`() {
        val empty = ImageCanvas()
        assertNull(empty.uvView(), "no image -> null")

        // Image but zero size: showImage must not fit yet, uvView is still null.
        val unlayouted = ImageCanvas()
        val image = solidImage(16, 16)
        val pixels = IntArray(16 * 16) { 0xFFFFFFFF.toInt() }
        unlayouted.showImage(image, pixels, null)
        assertNull(unlayouted.uvView(), "zero size -> null")

        // Real bounds + layout: the view exists now.
        unlayouted.setSize(200, 100)
        unlayouted.doLayout()
        assertNotNull(unlayouted.uvView(), "after setSize + doLayout the view exists")
    }

    // ------------------------------------------------------------------ setUvView

    @Test
    fun `setUvView applies centre and span, round-trips and fires only onZoomChanged`() {
        val canvas = laidOutCanvas(100, 50, 200, 100)
        var zoomChanges = 0
        var viewChanges = 0
        canvas.onZoomChanged = { zoomChanges++ }
        canvas.onViewChanged = { viewChanges++ }

        // spanU = 0.25 on a 100 px wide image with a 200 px viewport:
        // s = VW / (W * spanU) = 200 / (100 * 0.25) = 8.0 (inside [0.02, 32]).
        canvas.setUvView(UvView(centerU = 0.3, centerV = 0.7, spanU = 0.25))

        assertEquals(8.0, canvas.currentScale, EPS)
        assertUvClose(UvView(0.3, 0.7, 0.25), canvas.uvView())
        // Re-applying the same view is stable and stays silent (the counters below must not move).
        val applied = canvas.uvView()!!
        canvas.setUvView(applied)
        assertUvClose(applied, canvas.uvView())

        assertTrue(zoomChanges >= 1, "setUvView must notify onZoomChanged")
        assertEquals(0, viewChanges, "setUvView is programmatic: it must NOT fire onViewChanged")
    }

    @Test
    fun `setUvView is a no-op without an image or without a size`() {
        // No image at all.
        val empty = ImageCanvas()
        empty.setSize(200, 100)
        empty.setUvView(UvView(0.5, 0.5, 1.0)) // must not throw
        assertNull(empty.uvView())

        // Image but zero size.
        val unlayouted = ImageCanvas()
        val image = solidImage(8, 8)
        val pixels = IntArray(8 * 8) { 0 }
        unlayouted.showImage(image, pixels, 1.0)
        unlayouted.setUvView(UvView(0.2, 0.8, 0.5)) // must not throw
        assertNull(unlayouted.uvView())
        assertEquals(1.0, unlayouted.currentScale, EPS) // untouched, still the default
    }

    // ------------------------------------------------------------------ onViewChanged triggers

    @Test
    fun `user and command view changes fire onViewChanged`() {
        // 64x64 image in a 300x300 viewport: fit scale = min(268/64, 268/64) = 4.1875, so every
        // step below really changes the scale (zoomIn -> 5.23, fit -> 4.1875, actualSize -> 1.0,
        // zoomOut -> 0.8) and must notify.
        val canvas = laidOutCanvas(64, 64, 300, 300)
        var viewChanges = 0
        canvas.onViewChanged = { viewChanges++ }

        var before = viewChanges
        canvas.zoomIn()
        assertTrue(viewChanges > before, "zoomIn must fire onViewChanged")

        before = viewChanges
        canvas.fit()
        assertTrue(viewChanges > before, "fit must fire onViewChanged")

        before = viewChanges
        canvas.actualSize()
        assertTrue(viewChanges > before, "actualSize must fire onViewChanged")

        before = viewChanges
        canvas.zoomOut()
        assertTrue(viewChanges > before, "zoomOut must fire onViewChanged")
    }

    @Test
    fun `programmatic changes do not fire onViewChanged`() {
        val canvas = laidOutCanvas(32, 32, 200, 200, scale = 1.0)
        var viewChanges = 0
        canvas.onViewChanged = { viewChanges++ }

        canvas.setScale(2.0)
        assertEquals(0, viewChanges, "setScale must not fire onViewChanged")

        // Same-dimension replacement: pixels change, the view does not.
        val replacement = solidImage(32, 32, 0xFFAABBCC.toInt())
        val replacementPixels = IntArray(32 * 32) { 0xFFAABBCC.toInt() }
        canvas.replaceImage(replacement, replacementPixels)
        assertEquals(0, viewChanges, "replaceImage must not fire onViewChanged")

        val other = solidImage(32, 32, 0xFF112233.toInt())
        val otherPixels = IntArray(32 * 32) { 0xFF112233.toInt() }
        canvas.showImage(other, otherPixels, 1.5)
        assertEquals(0, viewChanges, "showImage must not fire onViewChanged")
    }

    // ------------------------------------------------------------------ pan via real mouse events

    @Test
    fun `pan drag shifts the uv centre and fires onViewChanged`() {
        // 100x100 image, 400x400 viewport, scale exactly 1: centred origin is (150, 150).
        val canvas = laidOutCanvas(100, 100, 400, 400, scale = 1.0)
        // Initial view: u_c = (200 - 150) / 100 = 0.5, v_c = 0.5, spanU = 400 / 100 = 4.0.
        assertUvClose(UvView(0.5, 0.5, 4.0), canvas.uvView())

        var viewChanges = 0
        canvas.onViewChanged = { viewChanges++ }

        // Drag by (dx, dy) = (50, 30) from (200, 200) to (250, 230).
        // On JDK 25 the 8-arg MouseEvent ctor is (source, id, when, modifiers, x, y, clickCount,
        // popupTrigger) with no button parameter (the button stays NOBUTTON), so the 9-arg ctor
        // is the only way to simulate a real left-button press/drag/release.
        val time = System.currentTimeMillis()
        val modifiers = InputEvent.BUTTON1_DOWN_MASK
        canvas.dispatchEvent(
            MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, time, modifiers, 200, 200, 1, false, MouseEvent.BUTTON1),
        )
        canvas.dispatchEvent(
            MouseEvent(canvas, MouseEvent.MOUSE_DRAGGED, time, modifiers, 250, 230, 0, false, MouseEvent.NOBUTTON),
        )
        canvas.dispatchEvent(
            MouseEvent(canvas, MouseEvent.MOUSE_RELEASED, time, modifiers, 250, 230, 1, false, MouseEvent.BUTTON1),
        )

        // Contract: u_c' = u_c - dx / (W * s) = 0.5 - 50 / 100 = 0.0
        //           v_c' = v_c - dy / (H * s) = 0.5 - 30 / 100 = 0.2
        // spanU is unchanged by panning.
        assertUvClose(UvView(0.0, 0.2, 4.0), canvas.uvView())
        assertTrue(viewChanges >= 1, "pan must fire onViewChanged")
    }
}
