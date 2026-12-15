package org.cprime.ktxviewer.ui

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Black-box acceptance tests for the UV view math (plan: "Математика" section).
 *
 * All expected values are computed by hand from the contract formulas:
 *  - snapshot:  u_c = (VW/2 - ox) / (W * s), v_c = (VH/2 - oy) / (H * s), spanU = VW / (W * s)
 *  - apply:     s_raw = VW_t / (W_t * spanU), s' = clamp(s_raw, 0.02, 32.0),
 *               ox' = VW_t/2 - u_c * W_t * s', oy' = VH_t/2 - v_c * H_t * s'
 */
class UvViewMathTest {

    private companion object {
        const val EPS = 1e-9
    }

    // ------------------------------------------------------------------ toUvView

    @Test
    fun `toUvView of a centred image gives 0_5 centre and viewport span`() {
        // W=100 H=50, viewport 200x100, scale 1, image centred: ox=(200-100)/2=50, oy=(100-50)/2=25.
        val uv = UvViewMath.toUvView(
            imageWidth = 100, imageHeight = 50,
            viewportWidth = 200, viewportHeight = 100,
            scale = 1.0, originX = 50.0, originY = 25.0,
        )
        assertEquals(0.5, uv.centerU, EPS)
        assertEquals(0.5, uv.centerV, EPS)
        // spanU = VW / (W * s) = 200 / (100 * 1) = 2.0
        assertEquals(2.0, uv.spanU, EPS)
    }

    @Test
    fun `toUvView of a shifted origin matches hand-computed centre`() {
        // W=H=100, viewport 200x200, scale 1, origin (30, 40):
        // u_c = (100 - 30) / 100 = 0.7, v_c = (100 - 40) / 100 = 0.6, spanU = 200 / 100 = 2.0
        val uv = UvViewMath.toUvView(
            imageWidth = 100, imageHeight = 100,
            viewportWidth = 200, viewportHeight = 200,
            scale = 1.0, originX = 30.0, originY = 40.0,
        )
        assertEquals(0.7, uv.centerU, EPS)
        assertEquals(0.6, uv.centerV, EPS)
        assertEquals(2.0, uv.spanU, EPS)
    }

    @Test
    fun `toUvView handles non-square image, sub-unit scale and negative origin`() {
        // W=256 H=128, viewport 800x600, scale 0.5, origin (-100, 50):
        // u_c = (400 + 100) / (256 * 0.5) = 500 / 128 = 3.90625
        // v_c = (300 - 50) / (128 * 0.5) = 250 / 64 = 3.90625
        // spanU = 800 / (256 * 0.5) = 800 / 128 = 6.25
        val uv = UvViewMath.toUvView(
            imageWidth = 256, imageHeight = 128,
            viewportWidth = 800, viewportHeight = 600,
            scale = 0.5, originX = -100.0, originY = 50.0,
        )
        assertEquals(3.90625, uv.centerU, EPS)
        assertEquals(3.90625, uv.centerV, EPS)
        assertEquals(6.25, uv.spanU, EPS)
    }

    // ------------------------------------------------------------------ toTransform

    @Test
    fun `toTransform computes origin from clamped scale by hand`() {
        // Target 256x128, viewport 800x600, uv from the previous case:
        // s_raw = 800 / (256 * 6.25) = 0.5 (no clamp)
        // ox' = 400 - 3.90625 * 256 * 0.5 = 400 - 500 = -100
        // oy' = 300 - 3.90625 * 128 * 0.5 = 300 - 250 = 50
        val t = UvViewMath.toTransform(
            imageWidth = 256, imageHeight = 128,
            viewportWidth = 800, viewportHeight = 600,
            uv = UvView(centerU = 3.90625, centerV = 3.90625, spanU = 6.25),
        )
        assertEquals(0.5, t.scale, EPS)
        assertEquals(-100.0, t.originX, EPS)
        assertEquals(50.0, t.originY, EPS)
    }

    // ------------------------------------------------------------------ round trip

    @Test
    fun `round trip toTransform of toUvView restores the transform`() {
        data class Case(
            val imageWidth: Int, val imageHeight: Int,
            val viewportWidth: Int, val viewportHeight: Int,
            val scale: Double, val originX: Double, val originY: Double,
        )
        val cases = listOf(
            Case(512, 256, 640, 480, 0.75, -33.5, 12.25),
            Case(1024, 1024, 800, 600, 2.5, 111.0, -42.0),
            Case(37, 11, 301, 97, 1.3, 5.5, -7.5),
        )
        for (c in cases) {
            val uv = UvViewMath.toUvView(
                imageWidth = c.imageWidth, imageHeight = c.imageHeight,
                viewportWidth = c.viewportWidth, viewportHeight = c.viewportHeight,
                scale = c.scale, originX = c.originX, originY = c.originY,
            )
            val back = UvViewMath.toTransform(
                imageWidth = c.imageWidth, imageHeight = c.imageHeight,
                viewportWidth = c.viewportWidth, viewportHeight = c.viewportHeight,
                uv = uv,
            )
            assertEquals(c.scale, back.scale, EPS)
            assertEquals(c.originX, back.originX, EPS)
            assertEquals(c.originY, back.originY, EPS)
        }
    }

    // ------------------------------------------------------------------ cross-image / cross-viewport

    @Test
    fun `same viewport with different image sizes scales the target scale proportionally`() {
        // Source: 1024x1024 image, viewport 800x600, scale 1, origin (0, 0):
        // u_c = 400 / 1024 = 0.390625, v_c = 300 / 1024 = 0.29296875, spanU = 800 / 1024 = 0.78125
        val uv = UvViewMath.toUvView(
            imageWidth = 1024, imageHeight = 1024,
            viewportWidth = 800, viewportHeight = 600,
            scale = 1.0, originX = 0.0, originY = 0.0,
        )
        assertEquals(0.390625, uv.centerU, EPS)
        assertEquals(0.29296875, uv.centerV, EPS)
        assertEquals(0.78125, uv.spanU, EPS)

        // Target with the same image size: s_raw = 800 / (1024 * 0.78125) = 1.0
        val same = UvViewMath.toTransform(1024, 1024, 800, 600, uv)
        assertEquals(1.0, same.scale, EPS)

        // Target with half the image: s_raw = 800 / (512 * 0.78125) = 2.0 — twice the scale.
        val half = UvViewMath.toTransform(512, 512, 800, 600, uv)
        assertEquals(2.0, half.scale, EPS)
        assertEquals(2.0 * same.scale, half.scale, EPS)
        // Centre passes through unchanged: ox' = 400 - 0.390625 * 512 * 2 = 0,
        // oy' = 300 - 0.29296875 * 512 * 2 = 0.
        assertEquals(0.0, half.originX, EPS)
        assertEquals(0.0, half.originY, EPS)
    }

    @Test
    fun `narrower viewport on the same image halves the scale and keeps span`() {
        // Source: 512x512 image, viewport 600x400, scale 1, origin (10, 10):
        // u_c = (300 - 10) / 512 = 290 / 512 = 0.56640625
        // v_c = (200 - 10) / 512 = 190 / 512 = 0.37109375
        // spanU = 600 / 512 = 1.171875
        val uv = UvViewMath.toUvView(
            imageWidth = 512, imageHeight = 512,
            viewportWidth = 600, viewportHeight = 400,
            scale = 1.0, originX = 10.0, originY = 10.0,
        )
        assertEquals(0.56640625, uv.centerU, EPS)
        assertEquals(0.37109375, uv.centerV, EPS)
        assertEquals(1.171875, uv.spanU, EPS)

        // Target: same image, viewport 300x400: s_raw = 300 / (512 * 1.171875) = 300 / 600 = 0.5
        val t = UvViewMath.toTransform(512, 512, 300, 400, uv)
        assertEquals(0.5, t.scale, EPS)
        assertEquals(0.5 * 1.0, t.scale, EPS) // half of the source scale
    }

    // ------------------------------------------------------------------ clamping

    @Test
    fun `tiny span clamps the target scale to MAX_SCALE and keeps the centre`() {
        // Target 1024x1024, viewport 800x600, spanU = 0.01:
        // s_raw = 800 / (1024 * 0.01) = 78.125 > 32 -> s' = 32.0
        // ox' = 400 - 0.4 * 1024 * 32 = 400 - 13107.2 = -12707.2
        // oy' = 300 - 0.6 * 1024 * 32 = 300 - 19660.8 = -19360.8
        val uv = UvView(centerU = 0.4, centerV = 0.6, spanU = 0.01)
        val t = UvViewMath.toTransform(1024, 1024, 800, 600, uv)
        assertEquals(UvViewMath.MAX_SCALE, t.scale, EPS)
        assertEquals(-12707.2, t.originX, 1e-6)
        assertEquals(-19360.8, t.originY, 1e-6)
        // The clamped transform still encodes the original centre: inverting toTransform's origin
        // with the same image size and viewport, (viewport/2 - origin) / (image * scale), must
        // give back centerU/centerV exactly (contract: "centerU/centerV сохраняются точно").
        assertEquals(0.4, (800.0 / 2 - t.originX) / (1024.0 * t.scale), 1e-6)
        assertEquals(0.6, (600.0 / 2 - t.originY) / (1024.0 * t.scale), 1e-6)
    }

    @Test
    fun `huge span clamps the target scale to MIN_SCALE and keeps the centre`() {
        // Target 512x512, viewport 600x400, spanU = 1000:
        // s_raw = 600 / (512 * 1000) = 0.001171875 < 0.02 -> s' = 0.02
        // ox' = 300 - 0.25 * 512 * 0.02 = 300 - 2.56 = 297.44
        // oy' = 200 - 0.75 * 512 * 0.02 = 200 - 7.68 = 192.32
        val uv = UvView(centerU = 0.25, centerV = 0.75, spanU = 1000.0)
        val t = UvViewMath.toTransform(512, 512, 600, 400, uv)
        assertEquals(UvViewMath.MIN_SCALE, t.scale, EPS)
        assertEquals(297.44, t.originX, 1e-6)
        assertEquals(192.32, t.originY, 1e-6)
    }

    // ------------------------------------------------------------------ input validation

    @Test
    fun `toUvView rejects non-positive dimensions and bad scale`() {
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toUvView(0, 10, 100, 100, 1.0, 0.0, 0.0) // imageWidth <= 0
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toUvView(10, 0, 100, 100, 1.0, 0.0, 0.0) // imageHeight <= 0
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toUvView(10, 10, 0, 100, 1.0, 0.0, 0.0) // viewportWidth <= 0
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toUvView(10, 10, 100, 0, 1.0, 0.0, 0.0) // viewportHeight <= 0
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toUvView(10, 10, 100, 100, 0.0, 0.0, 0.0) // scale <= 0
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toUvView(10, 10, 100, 100, -1.0, 0.0, 0.0) // negative scale
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toUvView(10, 10, 100, 100, Double.NaN, 0.0, 0.0)
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toUvView(10, 10, 100, 100, Double.POSITIVE_INFINITY, 0.0, 0.0)
        }
    }

    @Test
    fun `toTransform rejects non-positive dimensions and bad span`() {
        val ok = UvView(0.5, 0.5, 1.0)
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toTransform(0, 10, 100, 100, ok)
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toTransform(10, 0, 100, 100, ok)
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toTransform(10, 10, 0, 100, ok)
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toTransform(10, 10, 100, 0, ok)
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toTransform(10, 10, 100, 100, UvView(0.5, 0.5, 0.0)) // spanU <= 0
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toTransform(10, 10, 100, 100, UvView(0.5, 0.5, -1.0))
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toTransform(10, 10, 100, 100, UvView(0.5, 0.5, Double.NaN))
        }
        assertFailsWith<IllegalArgumentException> {
            UvViewMath.toTransform(10, 10, 100, 100, UvView(0.5, 0.5, Double.POSITIVE_INFINITY))
        }
    }
}
