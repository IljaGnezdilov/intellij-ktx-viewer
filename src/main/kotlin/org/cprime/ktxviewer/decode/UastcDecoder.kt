package org.cprime.ktxviewer.decode

/**
 * Basis Universal UASTC, 4x4 blocks of 16 bytes.
 *
 * UASTC is a restricted ASTC subset: the block mode is a Huffman code, endpoints are BISE values of
 * a per-mode range, and the partition pattern comes from one of a few fixed ASTC patterns. The
 * implementation follows the reference transcoder (`basisu_transcoder.cpp`, Apache-2.0) so that the
 * output is bit exact.
 */
internal class UastcDecoder(private val srgb: Boolean) : BlockDecoder(4, 4) {

    private val partitionPattern = IntArray(16)
    private val weights = IntArray(64)
    private val endpoints = IntArray(18)
    private val blockColors = Array(3) { IntArray(32) }

    override fun decodeBlock(
        src: ByteArray,
        srcOffset: Int,
        dst: IntArray,
        dstOffset: Int,
        dstStride: Int,
        blockWidth: Int,
        blockHeight: Int,
    ) {
        val low = AstcCommon.readBlockLow(src, srcOffset)
        val high = AstcCommon.readBlockHigh(src, srcOffset)
        val mode = HUFF_MODES[src[srcOffset].toInt() and 0x7F]

        if (mode >= MODE_COUNT) {
            // Reserved for future expansion: show it as opaque black instead of throwing, so one bad
            // block does not hide the rest of the texture.
            val scratch = IntArray(16) { OPAQUE_BLACK }
            writeBlock(scratch, dst, dstOffset, dstStride, blockWidth, blockHeight)
            return
        }

        var bit = HUFF_CODE_BITS[mode]

        if (mode == SOLID_COLOR_MODE) {
            val r = AstcCommon.readBits(low, high, bit, 8).also { bit += 8 }
            val g = AstcCommon.readBits(low, high, bit, 8).also { bit += 8 }
            val b = AstcCommon.readBits(low, high, bit, 8).also { bit += 8 }
            val a = AstcCommon.readBits(low, high, bit, 8)
            val color = DecodedImage.argb(a, r, g, b)
            val scratch = IntArray(16) { color }
            writeBlock(scratch, dst, dstOffset, dstStride, blockWidth, blockHeight)
            return
        }

        // Pixel data starts after the "hints" that only matter when transcoding to other formats.
        bit += HINT_BITS[mode]

        val subsets = SUBSETS[mode]
        val totalComps = COMPS[mode]
        val totalPlanes = PLANES[mode]
        val weightBits = WEIGHT_BITS[mode]
        val weightLevels = 1 shl weightBits

        var partitionSeed = 0
        when (mode) {
            2, 4, 9, 16, 7 -> {
                val pattern = AstcCommon.readBits(low, high, bit, 5).also { bit += 5 }
                if (pattern >= (if (mode == 7) PARTITIONS_BC7_3_ASTC2.size else PARTITIONS_2.size)) {
                    fillInvalid(dst, dstOffset, dstStride, blockWidth, blockHeight)
                    return
                }
                partitionSeed = if (mode == 7) {
                    PARTITIONS_BC7_3_ASTC2[pattern]
                } else {
                    PARTITIONS_2[pattern]
                }
            }

            3 -> {
                val pattern = AstcCommon.readBits(low, high, bit, 4).also { bit += 4 }
                if (pattern >= PARTITIONS_3.size) {
                    fillInvalid(dst, dstOffset, dstStride, blockWidth, blockHeight)
                    return
                }
                partitionSeed = PARTITIONS_3[pattern]
            }
        }

        var colorComponentSelector = 0
        if (totalPlanes == 2) {
            colorComponentSelector = if (mode == 17) {
                3
            } else {
                AstcCommon.readBits(low, high, bit, 2).also { bit += 2 }
            }
        }

        // Endpoints: BISE values of the mode's endpoint range.
        val range = ENDPOINT_RANGES[mode]
        val epBits = AstcCommon.bits(range)
        val epTrits = AstcCommon.trits(range)
        val epQuints = AstcCommon.quints(range)
        val totalValues = totalComps * 2 * subsets

        var totalTq = 0
        var bundleSize = 0
        var multiplier = 0
        if (epTrits > 0) {
            totalTq = (totalValues + 4) / 5
            bundleSize = 5
            multiplier = 3
        } else if (epQuints > 0) {
            totalTq = (totalValues + 2) / 3
            bundleSize = 3
            multiplier = 5
        }

        val tqValues = IntArray(totalTq)
        for (i in 0 until totalTq) {
            var numBits = if (epTrits > 0) 8 else 7
            if (i == totalTq - 1) {
                val remaining = totalValues - (totalTq - 1) * bundleSize
                if (epTrits > 0) {
                    numBits = when (remaining) {
                        1 -> 2
                        2 -> 4
                        3 -> 5
                        4 -> 7
                        else -> numBits
                    }
                } else if (epQuints > 0) {
                    numBits = when (remaining) {
                        1 -> 3
                        2 -> 5
                        else -> numBits
                    }
                }
            }
            tqValues[i] = AstcCommon.readBits(low, high, bit, numBits)
            bit += numBits
        }

        var accum = 0
        var accumRemaining = 0
        var nextTq = 0
        for (i in 0 until totalValues) {
            var value = AstcCommon.readBits(low, high, bit, epBits)
            bit += epBits
            if (totalTq > 0) {
                if (accumRemaining == 0) {
                    accum = tqValues[nextTq++]
                    accumRemaining = bundleSize
                }
                val digit = accum % multiplier
                accum /= multiplier
                accumRemaining--
                value = value or (digit shl epBits)
            }
            endpoints[i] = value
        }

        // Weights: the first weight of every subset is an anchor and stores one bit less.
        if (totalPlanes == 2) {
            weights[0] = AstcCommon.readBits(low, high, bit, weightBits - 1)
            bit += weightBits - 1
            weights[1] = AstcCommon.readBits(low, high, bit, weightBits - 1)
            bit += weightBits - 1
            for (i in 2 until 32) {
                weights[i] = AstcCommon.readBits(low, high, bit, weightBits)
                bit += weightBits
            }
        } else if (subsets == 1) {
            weights[0] = AstcCommon.readBits(low, high, bit, weightBits - 1)
            bit += weightBits - 1
            for (i in 1 until 16) {
                weights[i] = AstcCommon.readBits(low, high, bit, weightBits)
                bit += weightBits
            }
        } else {
            AstcCommon.partition4x4(partitionSeed, subsets, partitionPattern)
            val anchors = AstcCommon.anchorIndices(partitionPattern, subsets)
            for (i in 0 until 16) {
                val anchor = i == anchors[0] || (anchors.size > 1 && i == anchors[1]) ||
                    (anchors.size > 2 && i == anchors[2])
                val bitsForWeight = if (anchor) weightBits - 1 else weightBits
                weights[i] = AstcCommon.readBits(low, high, bit, bitsForWeight)
                bit += bitsForWeight
            }
        }

        // Unquantize the endpoints and build the color of every weight level of every subset.
        val table = AstcCommon.weightTable(weightBits)
        for (subset in 0 until subsets) {
            val base = subset * totalComps * 2
            if (totalComps == 2) {
                val lowLuma = AstcCommon.unquantizeEndpoint(endpoints[base], range)
                val highLuma = AstcCommon.unquantizeEndpoint(endpoints[base + 1], range)
                val lowAlpha = AstcCommon.unquantizeEndpoint(endpoints[base + 2], range)
                val highAlpha = AstcCommon.unquantizeEndpoint(endpoints[base + 3], range)
                for (level in 0 until weightLevels) {
                    val luma = AstcCommon.interpolate(lowLuma, highLuma, table[level], srgb)
                    val alpha = AstcCommon.interpolate(lowAlpha, highAlpha, table[level], srgb)
                    blockColors[subset][level] = DecodedImage.argb(alpha, luma, luma, luma)
                }
            } else {
                val lowColor = IntArray(4) { 255 }
                val highColor = IntArray(4) { 255 }
                for (c in 0 until totalComps) {
                    lowColor[c] = AstcCommon.unquantizeEndpoint(endpoints[base + c * 2], range)
                    highColor[c] = AstcCommon.unquantizeEndpoint(endpoints[base + c * 2 + 1], range)
                }
                for (level in 0 until weightLevels) {
                    val r = AstcCommon.interpolate(lowColor[0], highColor[0], table[level], srgb)
                    val g = AstcCommon.interpolate(lowColor[1], highColor[1], table[level], srgb)
                    val b = AstcCommon.interpolate(lowColor[2], highColor[2], table[level], srgb)
                    val a = AstcCommon.interpolate(lowColor[3], highColor[3], table[level], srgb)
                    blockColors[subset][level] = DecodedImage.argb(a, r, g, b)
                }
            }
        }

        val scratch = IntArray(16)
        if (totalPlanes == 1) {
            if (subsets == 1) {
                for (i in 0 until 16) {
                    scratch[i] = blockColors[0][weights[i]]
                }
            } else {
                for (i in 0 until 16) {
                    scratch[i] = blockColors[partitionPattern[i]][weights[i]]
                }
            }
        } else {
            for (i in 0 until 16) {
                val plane0 = blockColors[0][weights[i * 2]]
                val plane1 = blockColors[0][weights[i * 2 + 1]]
                var color = plane0
                when (colorComponentSelector) {
                    0 -> color = color and 0xFF00FFFF.toInt() or (plane1 and 0x00FF0000)
                    1 -> color = color and 0xFFFF00FF.toInt() or (plane1 and 0x0000FF00)
                    2 -> color = color and 0xFFFFFF00.toInt() or (plane1 and 0x000000FF)
                    3 -> color = color and 0x00FFFFFF or (plane1 and 0xFF000000.toInt())
                }
                scratch[i] = color
            }
        }

        writeBlock(scratch, dst, dstOffset, dstStride, blockWidth, blockHeight)
    }

    private fun fillInvalid(dst: IntArray, dstOffset: Int, stride: Int, w: Int, h: Int) {
        val scratch = IntArray(16) { OPAQUE_BLACK }
        writeBlock(scratch, dst, dstOffset, stride, w, h)
    }

    private companion object {
        const val MODE_COUNT = 19
        const val SOLID_COLOR_MODE = 8
        const val OPAQUE_BLACK = 0xFF000000.toInt()

        /** `g_uastc_huff_modes`: the low 7 bits of the first byte select the mode. */
        val HUFF_MODES = intArrayOf(
            11, 0, 10, 3, 11, 15, 12, 7, 11, 18, 10, 5, 11, 14, 12, 9,
            11, 0, 10, 4, 11, 16, 12, 8, 11, 18, 10, 6, 11, 2, 12, 13,
            11, 0, 10, 3, 11, 17, 12, 7, 11, 18, 10, 5, 11, 14, 12, 9,
            11, 0, 10, 4, 11, 1, 12, 8, 11, 18, 10, 6, 11, 2, 12, 13,
            11, 0, 10, 3, 11, 19, 12, 7, 11, 18, 10, 5, 11, 14, 12, 9,
            11, 0, 10, 4, 11, 16, 12, 8, 11, 18, 10, 6, 11, 2, 12, 13,
            11, 0, 10, 3, 11, 17, 12, 7, 11, 18, 10, 5, 11, 14, 12, 9,
            11, 0, 10, 4, 11, 1, 12, 8, 11, 18, 10, 6, 11, 2, 12, 13,
        )

        val HUFF_CODE_BITS = intArrayOf(
            4, 6, 5, 5, 5, 5, 5, 5, 5, 5, 3, 2, 3, 5, 5, 7, 6, 6, 4, 7,
        )

        val HINT_BITS = intArrayOf(
            15, 15, 15, 15, 15, 15, 15, 15, 0, 23, 17, 17, 17, 23, 23, 23, 23, 23, 15,
        )

        val WEIGHT_BITS = intArrayOf(
            4, 2, 3, 2, 2, 3, 2, 2, 0, 2, 4, 2, 3, 1, 2, 4, 2, 2, 5,
        )

        val ENDPOINT_RANGES = intArrayOf(
            19, 20, 8, 7, 12, 20, 18, 12, 0, 8, 13, 13, 19, 20, 20, 20, 20, 20, 11,
        )

        val SUBSETS = intArrayOf(
            1, 1, 2, 3, 2, 1, 1, 2, 0, 2, 1, 1, 1, 1, 1, 1, 2, 1, 1,
        )

        val PLANES = intArrayOf(
            1, 1, 1, 1, 1, 1, 2, 1, 0, 1, 1, 2, 1, 2, 1, 1, 1, 2, 1,
        )

        val COMPS = intArrayOf(
            3, 3, 3, 3, 3, 3, 3, 3, 4, 4, 4, 4, 4, 4, 4, 2, 2, 2, 3,
        )

        /** `g_astc_bc7_common_partitions2[].m_astc`. */
        val PARTITIONS_2 = intArrayOf(
            28, 20, 16, 29, 91, 9, 107, 72, 149, 204, 50, 114, 496, 17, 78, 39,
            252, 828, 43, 156, 116, 210, 476, 273, 684, 359, 246, 195, 694, 524,
        )

        /** `g_astc_bc7_common_partitions3[].m_astc`. */
        val PARTITIONS_3 = intArrayOf(260, 74, 32, 156, 183, 15, 745, 0, 335, 902, 254)

        /** `g_bc7_3_astc2_common_partitions[].m_astc2`. */
        val PARTITIONS_BC7_3_ASTC2 = intArrayOf(
            36, 48, 61, 137, 161, 183, 226, 281, 302, 307, 479, 495, 593, 594, 605, 799, 812, 988, 993,
        )
    }
}
