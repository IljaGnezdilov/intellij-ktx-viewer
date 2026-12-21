package org.cprime.ktxviewer.editor

import org.cprime.ktxviewer.decode.DecodedImage
import kotlin.math.abs

/** How the comparison tab presents its two sides. */
internal enum class DiffViewMode { NORMAL, SUBTRACT }

/** Stage of a subtraction comparison: the left texture, the overlay, or the right texture. */
internal enum class SubtractStage { BEFORE, COMPARE, AFTER }

/**
 * Pure integer math behind subtraction comparison: threshold scaling, per-channel deltas, SrcOver
 * compositing and nearest-neighbour UV resampling. No floating point anywhere.
 */
internal object OverlayMath {

    const val DEFAULT_THRESHOLD_PERCENT: Int = 0

    /** Upper bound of the UI threshold scale, in percent. */
    const val MAX_THRESHOLD_PERCENT: Int = 10

    /** ARGB: R=255, G=240, B=190, A=128. */
    const val DEFAULT_MATCH_COLOR_ARGB: Int = (0x80 shl 24) or (0xFF shl 16) or (0xF0 shl 8) or 0xBE

    /**
     * Maps a 0..100 % threshold to 0..255: `(percent.coerceIn(0, 100) * 255 + 50) / 100`. The UI
     * scale is capped at [MAX_THRESHOLD_PERCENT]; this function stays general for callers/tests.
     */
    fun thresholdFromPercent(percent: Int): Int = (percent.coerceIn(0, 100) * 255 + 50) / 100

    private val channelShifts = intArrayOf(0, 8, 16, 24)

    /** Max of `|dR|, |dG|, |dB|, |dA|` between two ARGB pixels, in 0..255. */
    fun maxChannelDelta(a: Int, b: Int): Int {
        var max = 0
        for (shift in channelShifts) {
            val delta = abs(((a ushr shift) and 0xFF) - ((b ushr shift) and 0xFF))
            if (delta > max) max = delta
        }
        return max
    }

    /**
     * SrcOver composite of [src] over [dst] (non-premultiplied ARGB), integer arithmetic:
     * `t = (da * (255 - sa) + 127) / 255`, `outA = sa + t`,
     * `outC = (C(src) * sa + C(dst) * t + outA / 2) / outA` (0 when `outA == 0`).
     */
    fun compositeSourceOver(src: Int, dst: Int): Int {
        val sa = (src ushr 24) and 0xFF
        val da = (dst ushr 24) and 0xFF
        val t = (da * (255 - sa) + 127) / 255
        val outA = sa + t
        if (outA == 0) return 0
        val r = (((src ushr 16) and 0xFF) * sa + ((dst ushr 16) and 0xFF) * t + outA / 2) / outA
        val g = (((src ushr 8) and 0xFF) * sa + ((dst ushr 8) and 0xFF) * t + outA / 2) / outA
        val b = ((src and 0xFF) * sa + (dst and 0xFF) * t + outA / 2) / outA
        return (outA shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Nearest-neighbour source index for [dstIndex] of [dstSize] sampled at texel centres:
     * `((2L * dstIndex + 1) * srcSize) / (2L * dstSize)`, clamped to `[0, srcSize - 1]`.
     */
    fun nearestSourceIndex(dstIndex: Int, dstSize: Int, srcSize: Int): Int {
        val index = ((2L * dstIndex + 1) * srcSize) / (2L * dstSize)
        return index.coerceIn(0L, (srcSize - 1).toLong()).toInt()
    }
}

/**
 * Immutable comparison of [before] and [after] in UV [0, 1]: the result has the size of [before]
 * and [after] is resampled to it with nearest-neighbour sampling at UV centres. [maxDeltaAt] holds
 * the max-channel R,G,B,A delta per texel. The O(W*H) pass runs in the constructor and does not
 * read anything mutable afterwards, so instances can be read from background threads. Do not
 * construct it on the EDT.
 */
internal class OverlaySource(val before: DecodedImage, val after: DecodedImage) {

    val width: Int = before.width
    val height: Int = before.height

    private val maxDelta = ByteArray(width * height)
    private val columnSources = IntArray(width) {
        OverlayMath.nearestSourceIndex(it, width, after.width)
    }

    init {
        val aw = after.width
        val ah = after.height
        var dst = 0
        for (y in 0 until height) {
            val sy = OverlayMath.nearestSourceIndex(y, height, ah)
            val srcRow = sy * aw
            val dstRow = y * width
            for (x in 0 until width) {
                val delta = OverlayMath.maxChannelDelta(
                    before.pixels[dstRow + x],
                    after.pixels[srcRow + columnSources[x]],
                )
                maxDelta[dst++] = delta.toByte()
            }
        }
    }

    /** Max-channel R,G,B,A delta of the nearest-resampled pair at `(x, y)`, in 0..255. */
    fun maxDeltaAt(x: Int, y: Int): Int = maxDelta[y * width + x].toInt() and 0xFF

    /**
     * Renders the overlay as an ARGB `width`×`height` array (row major): where the texel delta is
     * at most [threshold], [matchColorArgb] is composited SrcOver the after pixel; otherwise the
     * after pixel is kept as is. The inputs are never mutated.
     */
    fun render(threshold: Int, matchColorArgb: Int): IntArray {
        val result = IntArray(width * height)
        val aw = after.width
        val ah = after.height
        var dst = 0
        for (y in 0 until height) {
            val sy = OverlayMath.nearestSourceIndex(y, height, ah)
            val srcRow = sy * aw
            for (x in 0 until width) {
                val afterPixel = after.pixels[srcRow + columnSources[x]]
                val delta = maxDeltaAt(x, y)
                result[dst++] = if (delta <= threshold) {
                    OverlayMath.compositeSourceOver(matchColorArgb, afterPixel)
                } else {
                    afterPixel
                }
            }
        }
        return result
    }
}
