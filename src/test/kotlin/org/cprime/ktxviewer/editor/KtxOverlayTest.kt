package org.cprime.ktxviewer.editor

import org.cprime.ktxviewer.decode.DecodedImage
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pure-logic tests for the subtraction-comparison math ([OverlayMath], [OverlaySource]). All
 * expected values are computed by hand from the contract formulas; no platform is needed.
 */
class KtxOverlayTest {

    private fun image(width: Int, height: Int, pixels: IntArray) = DecodedImage(width, height, pixels)

    private fun argb(a: Int, r: Int, g: Int, b: Int) = DecodedImage.argb(a, r, g, b)

    @Test
    fun maxChannelDeltaTakesMaxOverRgba() {
        assertEquals(0, OverlayMath.maxChannelDelta(argb(255, 10, 20, 30), argb(255, 10, 20, 30)))
        assertEquals(255, OverlayMath.maxChannelDelta(argb(255, 255, 0, 0), argb(255, 0, 0, 0)))
        assertEquals(30, OverlayMath.maxChannelDelta(argb(255, 10, 20, 30), argb(255, 10, 50, 30)))
        assertEquals(25, OverlayMath.maxChannelDelta(argb(255, 10, 20, 30), argb(255, 10, 20, 5)))
        // Difference only in the alpha channel.
        assertEquals(55, OverlayMath.maxChannelDelta(argb(255, 10, 20, 30), argb(200, 10, 20, 30)))
        assertEquals(55, OverlayMath.maxChannelDelta(argb(200, 10, 20, 30), argb(255, 10, 20, 30)))
    }

    @Test
    fun thresholdFromPercentMapsZeroToZeroAndHundredTo255() {
        assertEquals(0, OverlayMath.thresholdFromPercent(0))
        assertEquals(128, OverlayMath.thresholdFromPercent(50))
        assertEquals(255, OverlayMath.thresholdFromPercent(100))
        assertEquals(0, OverlayMath.thresholdFromPercent(-5))
        assertEquals(255, OverlayMath.thresholdFromPercent(150))
        assertEquals(97, OverlayMath.thresholdFromPercent(38)) // (38*255+50)/100 = 9740/100
    }

    @Test
    fun uiThresholdScaleIsCappedAtTenPercent() {
        assertEquals(10, OverlayMath.MAX_THRESHOLD_PERCENT)
        assertEquals(26, OverlayMath.thresholdFromPercent(OverlayMath.MAX_THRESHOLD_PERCENT))
    }

    @Test
    fun compositeSourceOverBlendsOpaqueAndRespectsAlpha() {
        val dst = argb(128, 10, 20, 30)
        // Transparent source: exactly dst.
        assertEquals(dst, OverlayMath.compositeSourceOver(argb(0, 200, 100, 50), dst))
        // Opaque source: exactly src.
        val src = argb(255, 200, 100, 50)
        assertEquals(src, OverlayMath.compositeSourceOver(src, dst))
        // 50 % over an opaque dst: t = (255*127+127)/255 = 127, outA = 128+127 = 255,
        // R = (255*128 + 0*127 + 127)/255 = 128, G = 127/255 = 0, B = (0*128 + 255*127 + 127)/255 = 127.
        assertEquals(
            argb(255, 128, 0, 127),
            OverlayMath.compositeSourceOver(argb(128, 255, 0, 0), argb(255, 0, 0, 255)),
        )
        // Both transparent: outA = 0 and all channels are 0.
        assertEquals(0, OverlayMath.compositeSourceOver(argb(0, 255, 255, 255), argb(0, 10, 20, 30)))
        // Default match colour constant: R=255, G=240, B=190, A=128.
        assertEquals(0x80FFF0BE.toInt(), OverlayMath.DEFAULT_MATCH_COLOR_ARGB)
        assertEquals(0, OverlayMath.DEFAULT_THRESHOLD_PERCENT)
    }

    @Test
    fun sameSizeImagesCompareTexelToTexel() {
        val before = image(
            2, 2,
            intArrayOf(
                argb(255, 10, 20, 30), argb(255, 40, 50, 60),
                argb(255, 70, 80, 90), argb(255, 100, 110, 120),
            ),
        )
        val after = image(
            2, 2,
            intArrayOf(
                argb(255, 10, 20, 30), argb(255, 45, 50, 60),
                argb(255, 70, 80, 90), argb(255, 100, 110, 135),
            ),
        )
        val overlay = OverlaySource(before, after)
        assertEquals(2, overlay.width)
        assertEquals(2, overlay.height)
        assertEquals(0, overlay.maxDeltaAt(0, 0))
        assertEquals(5, overlay.maxDeltaAt(1, 0))
        assertEquals(0, overlay.maxDeltaAt(0, 1))
        assertEquals(15, overlay.maxDeltaAt(1, 1))
    }

    @Test
    fun nearestResampleUpsamplesAndDownsamples() {
        // Texel centres: dst 4 -> src 2 gives [0,0,1,1]; dst 2 -> src 4 gives [1,3].
        assertEquals(listOf(0, 0, 1, 1), (0 until 4).map { OverlayMath.nearestSourceIndex(it, 4, 2) })
        assertEquals(listOf(1, 3), (0 until 2).map { OverlayMath.nearestSourceIndex(it, 2, 4) })

        val p = argb(255, 10, 10, 10)
        val q = argb(255, 20, 20, 20)
        val r = argb(255, 30, 30, 30)
        val s = argb(255, 40, 40, 40)
        val black = argb(255, 0, 0, 0)
        // Upsample: 4x4 before, 2x2 after.
        val upBefore = image(4, 4, IntArray(16) { black })
        val upAfter = image(2, 2, intArrayOf(p, q, r, s))
        val up = OverlaySource(upBefore, upAfter)
        assertEquals(10, up.maxDeltaAt(0, 0))
        assertEquals(10, up.maxDeltaAt(1, 0))
        assertEquals(20, up.maxDeltaAt(2, 0))
        assertEquals(20, up.maxDeltaAt(3, 1))
        assertEquals(30, up.maxDeltaAt(0, 2))
        assertEquals(30, up.maxDeltaAt(1, 3))
        assertEquals(40, up.maxDeltaAt(2, 2))
        assertEquals(40, up.maxDeltaAt(3, 3))

        // Downsample: 2x2 before, 4x4 after. Texels (0,0) and (1,1) of before sample
        // after(1,1) and after(3,3); the other two before texels stay at delta 0.
        val downBefore = image(2, 2, IntArray(4) { black })
        val downAfterPixels = IntArray(16) { black }
        downAfterPixels[1 * 4 + 1] = argb(255, 77, 0, 0)
        val down = OverlaySource(downBefore, image(4, 4, downAfterPixels))
        assertEquals(77, down.maxDeltaAt(0, 0))
        assertEquals(0, down.maxDeltaAt(1, 0))
        assertEquals(0, down.maxDeltaAt(0, 1))
        assertEquals(0, down.maxDeltaAt(1, 1))
    }

    @Test
    fun resampleUsesNormalizedUvForDifferentAspect() {
        val black = argb(255, 0, 0, 0)
        val before = image(8, 8, IntArray(64) { black })
        // 16x4 after: pixel (x,y) = (x*8+7, y*40+10, 0) so the sampled column/row is recoverable.
        val afterPixels = IntArray(16 * 4) { i ->
            val x = i % 16
            val y = i / 16
            argb(255, x * 8 + 7, y * 40 + 10, 0)
        }
        val overlay = OverlaySource(before, image(16, 4, afterPixels))
        // Width: 8 -> 16 picks odd columns 2x+1. Height: 8 -> 4 picks rows [0,0,1,1,2,2,3,3].
        // (0,0) samples after(1,0) = (15,10,0) -> max delta 15.
        assertEquals(15, overlay.maxDeltaAt(0, 0))
        // (7,0) samples after(15,0) = (127,10,0) -> 127.
        assertEquals(127, overlay.maxDeltaAt(7, 0))
        // (0,7) samples after(1,3) = (15,130,0) -> 130.
        assertEquals(130, overlay.maxDeltaAt(0, 7))
        // (7,7) samples after(15,3) = (127,130,0) -> 130.
        assertEquals(130, overlay.maxDeltaAt(7, 7))
        // (3,4) samples after(7,2) = (63,90,0) -> 90.
        assertEquals(90, overlay.maxDeltaAt(3, 4))
    }

    @Test
    fun matchingTexelsGetMatchColourAndOthersKeepAfter() {
        val p = argb(255, 10, 20, 30)
        val q = argb(255, 200, 100, 50)
        val before = image(2, 1, intArrayOf(p, p))
        val after = image(2, 1, intArrayOf(p, q))
        val overlay = OverlaySource(before, after)
        val match = OverlayMath.DEFAULT_MATCH_COLOR_ARGB
        val rendered = overlay.render(0, match)
        assertEquals(OverlayMath.compositeSourceOver(match, p), rendered[0])
        assertTrue(rendered[0] != p, "matched texel must be tinted")
        assertEquals(q, rendered[1])
    }

    @Test
    fun thresholdBoundaryIsInclusive() {
        val before = image(1, 1, intArrayOf(argb(255, 0, 0, 0)))
        val afterPixel = argb(245, 0, 0, 0) // alpha delta 10
        val after = image(1, 1, intArrayOf(afterPixel))
        val overlay = OverlaySource(before, after)
        assertEquals(10, overlay.maxDeltaAt(0, 0))
        val match = argb(128, 255, 240, 190)
        // delta == threshold matches.
        assertEquals(OverlayMath.compositeSourceOver(match, afterPixel), overlay.render(10, match)[0])
        // delta == threshold + 1 does not.
        assertEquals(afterPixel, overlay.render(9, match)[0])
    }

    @Test
    fun hundredPercentCoversEverythingAndZeroIsStrictEquality() {
        val p = argb(255, 10, 20, 30)
        val q = argb(255, 10, 20, 31)
        val before = image(2, 1, intArrayOf(p, p))
        val after = image(2, 1, intArrayOf(p, q))
        val overlay = OverlaySource(before, after)
        val match = argb(128, 255, 240, 190)

        val full = overlay.render(OverlayMath.thresholdFromPercent(100), match)
        assertEquals(OverlayMath.compositeSourceOver(match, p), full[0])
        assertEquals(OverlayMath.compositeSourceOver(match, q), full[1])

        // Threshold 0 is strict equality: only delta 0 is covered.
        val zero = overlay.render(OverlayMath.thresholdFromPercent(0), match)
        assertEquals(OverlayMath.compositeSourceOver(match, p), zero[0])
        assertEquals(q, zero[1])
    }

    @Test
    fun renderIsDeterministicAndDoesNotMutateInputs() {
        val beforePixels = intArrayOf(
            argb(255, 10, 20, 30), argb(255, 40, 50, 60),
            argb(255, 70, 80, 90), argb(255, 100, 110, 120),
        )
        val afterPixels = intArrayOf(
            argb(255, 10, 20, 30), argb(245, 50, 60, 70),
            argb(255, 80, 90, 100), argb(255, 110, 120, 130),
        )
        val beforeCopy = beforePixels.copyOf()
        val afterCopy = afterPixels.copyOf()
        val before = image(2, 2, beforePixels)
        val after = image(2, 2, afterPixels)
        val overlay = OverlaySource(before, after)
        val first = overlay.render(10, OverlayMath.DEFAULT_MATCH_COLOR_ARGB)
        val second = overlay.render(10, OverlayMath.DEFAULT_MATCH_COLOR_ARGB)
        assertTrue(first.contentEquals(second), "render must be deterministic")
        assertTrue(before.pixels.contentEquals(beforeCopy), "before pixels were mutated")
        assertTrue(after.pixels.contentEquals(afterCopy), "after pixels were mutated")
        assertEquals(0, overlay.maxDeltaAt(0, 0))
        assertEquals(10, overlay.maxDeltaAt(1, 1))
    }
}
