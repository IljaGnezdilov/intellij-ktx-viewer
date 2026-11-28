package org.cprime.ktxviewer.decode

/**
 * ETC1 and ETC2, 4x4 blocks of 8 bytes; ETC2 with EAC alpha uses 16 bytes per block.
 *
 * Bit 63 is the most significant bit of the first byte. Pixel indices are stored column major: the
 * two bits of texel (x, y) are at `16 + 4x + y` and `4x + y`, and the value selects a modifier only
 * after the fixed "unscramble" permutation. The formulas follow ETCPACK
 * (`external/etcdec/etcdec.cxx`, Ericsson) so the output matches the reference decoder.
 */
internal class EtcDecoder(
    private val blockBytes: Int,
    private val etc2: Boolean,
    private val punchThroughAlpha: Boolean,
) : BlockDecoder(4, 4) {

    private val block = IntArray(16)

    override fun decodeBlock(
        src: ByteArray,
        srcOffset: Int,
        dst: IntArray,
        dstOffset: Int,
        dstStride: Int,
        blockWidth: Int,
        blockHeight: Int,
    ) {
        if (punchThroughAlpha) {
            decodePunchThrough(be32(src, srcOffset), be32(src, srcOffset + 4))
            writeBlock(block, dst, dstOffset, dstStride, blockWidth, blockHeight)
            return
        }

        // ETC2 with EAC alpha stores the 8-byte alpha block first and the colour block after it.
        val colorOffset = if (blockBytes == 16) srcOffset + 8 else srcOffset
        val colorP1 = be32(src, colorOffset)
        val colorP2 = be32(src, colorOffset + 4)

        val diffBit = bitsHigh(colorP1, 1, 33) != 0
        var mode = MODE_DIFFERENTIAL
        if (etc2 && diffBit) {
            val red = bitsHigh(colorP1, 5, 63) + signExtend3(bitsHigh(colorP1, 3, 58))
            val green = bitsHigh(colorP1, 5, 55) + signExtend3(bitsHigh(colorP1, 3, 50))
            val blue = bitsHigh(colorP1, 5, 47) + signExtend3(bitsHigh(colorP1, 3, 42))
            mode = when {
                red < 0 || red > 31 -> MODE_T
                green < 0 || green > 31 -> MODE_H
                blue < 0 || blue > 31 -> MODE_PLANAR
                else -> MODE_DIFFERENTIAL
            }
        }

        when (mode) {
            MODE_T -> decodeT(colorP1, colorP2)
            MODE_H -> decodeH(colorP1, colorP2)
            MODE_PLANAR -> decodePlanar(colorP1, colorP2)
            else -> decodeEtc1(colorP1, colorP2, diffBit)
        }

        if (blockBytes == 16) {
            decodeEacAlpha(src, srcOffset)
        }

        writeBlock(block, dst, dstOffset, dstStride, blockWidth, blockHeight)
    }

    /**
     * ETC2 RGB with punch-through alpha (`GL_COMPRESSED_RGB8_PUNCHTHROUGH_ALPHA1_ETC2`). The mode
     * is selected exactly like in plain ETC2, but bit 33 is the "opaque" bit instead of the
     * differential bit: it picks modifier table 148 or 149 and, when the block is not opaque, a
     * texel index of (1,0) decodes to fully transparent black.
     */
    private fun decodePunchThrough(part1: Int, part2: Int) {
        val opaque = bitsHigh(part1, 1, 33) != 0
        val red = bitsHigh(part1, 5, 63) + signExtend3(bitsHigh(part1, 3, 58))
        val green = bitsHigh(part1, 5, 55) + signExtend3(bitsHigh(part1, 3, 50))
        val blue = bitsHigh(part1, 5, 47) + signExtend3(bitsHigh(part1, 3, 42))
        when {
            red !in 0..31 -> decodeT(part1, part2)
            green !in 0..31 -> decodeH(part1, part2)
            blue !in 0..31 -> decodePlanar(part1, part2)
            else -> decodeEtc1(part1, part2, differential = true, punchOpaque = opaque)
        }
        if (opaque) return
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val n = x * 4 + y
                val raw = (((part2 ushr (16 + n)) and 1) shl 1) or ((part2 ushr n) and 1)
                if (raw == 2) block[y * 4 + x] = 0
            }
        }
    }

    /** ETC1 individual (diffBit = 0) and differential (diffBit = 1), also the ETC2 base mode. */
    private fun decodeEtc1(
        part1: Int,
        part2: Int,
        differential: Boolean,
        punchOpaque: Boolean? = null,
    ) {
        val flip = bitsHigh(part1, 1, 32) != 0
        val table0 = bitsHigh(part1, 3, 39)
        val table1 = bitsHigh(part1, 3, 36)

        val base0 = IntArray(3)
        val base1 = IntArray(3)
        if (differential) {
            for (c in 0 until 3) {
                val first = bitsHigh(part1, 5, 63 - c * 8)
                val delta = signExtend3(bitsHigh(part1, 3, 58 - c * 8))
                base0[c] = expand5(first)
                base1[c] = expand5((first + delta).coerceIn(0, 31))
            }
        } else {
            for (c in 0 until 3) {
                base0[c] = expand4(bitsHigh(part1, 4, 63 - c * 8))
                base1[c] = expand4(bitsHigh(part1, 4, 59 - c * 8))
            }
        }

        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val n = x * 4 + y
                val raw = (((part2 ushr (16 + n)) and 1) shl 1) or ((part2 ushr n) and 1)
                val index = UNSCRAMBLE[raw]
                val pixel = y * 4 + x
                val table = if (if (flip) y >= 2 else x >= 2) table1 else table0
                // Table 149 (punch-through, not opaque) keeps only the outermost modifiers.
                val modifier = if (punchOpaque == false && index != 0 && index != 3) {
                    0
                } else {
                    MODIFIERS[table][index]
                }
                val base = if (if (flip) y >= 2 else x >= 2) base1 else base0
                block[pixel] = DecodedImage.argb(
                    255,
                    (base[0] + modifier).coerceIn(0, 255),
                    (base[1] + modifier).coerceIn(0, 255),
                    (base[2] + modifier).coerceIn(0, 255),
                )
            }
        }
    }

    private fun decodeT(part1: Int, part2: Int) {
        val word = unstuff59(part1)
        val c0 = intArrayOf(
            expand4(bitsHigh(word, 4, 58)),
            expand4(bitsHigh(word, 4, 54)),
            expand4(bitsHigh(word, 4, 50)),
        )
        val c1 = intArrayOf(
            expand4(bitsHigh(word, 4, 46)),
            expand4(bitsHigh(word, 4, 42)),
            expand4(bitsHigh(word, 4, 38)),
        )
        val distance = TABLE_59T[bitsHigh(word, 3, 34)]
        // Index 0 -> c0, 1 -> c1 + d, 2 -> c1, 3 -> c1 - d.
        val colors = arrayOf(c0, plus(c1, distance), c1, minus(c1, distance))
        decodeMask(part2, colors, unscramble = false)
    }

    private fun decodeH(part1: Int, part2: Int) {
        var word1 = 0
        word1 = putHigh(word1, bitsHigh(part1, 7, 62), 7, 57)
        word1 = putHigh(word1, bitsHigh(part1, 2, 52), 2, 50)
        word1 = putHigh(word1, bitsHigh(part1, 16, 49), 16, 48)
        word1 = putHigh(word1, bitsHigh(part1, 1, 32), 1, 32)

        val c0 = intArrayOf(
            expand4(bitsHigh(word1, 4, 57)),
            expand4(bitsHigh(word1, 4, 53)),
            expand4(bitsHigh(word1, 4, 49)),
        )
        val c1 = intArrayOf(
            expand4(bitsHigh(word1, 4, 45)),
            expand4(bitsHigh(word1, 4, 41)),
            expand4(bitsHigh(word1, 4, 37)),
        )
        val packed0 = bitsHigh(word1, 12, 57)
        val packed1 = bitsHigh(word1, 12, 45)
        var distance = bitsHigh(word1, 2, 33) shl 1
        if (packed0 >= packed1) distance = distance or 1
        val delta = TABLE_58H[distance]
        // Index 0 -> c0 + d, 1 -> c0 - d, 2 -> c1 + d, 3 -> c1 - d.
        val colors = arrayOf(plus(c0, delta), minus(c0, delta), plus(c1, delta), minus(c1, delta))
        decodeMask(part2, colors, unscramble = false)
    }

    private fun decodePlanar(part1: Int, part2: Int) {
        var word1 = 0
        word1 = putHigh(word1, bitsHigh(part1, 6, 62), 6, 63)
        word1 = putHigh(word1, bitsHigh(part1, 1, 56), 1, 57)
        word1 = putHigh(word1, bitsHigh(part1, 6, 54), 6, 56)
        word1 = putHigh(word1, bitsHigh(part1, 1, 48), 1, 50)
        word1 = putHigh(word1, bitsHigh(part1, 2, 44), 2, 49)
        word1 = putHigh(word1, bitsHigh(part1, 3, 41), 3, 47)
        word1 = putHigh(word1, bitsHigh(part1, 5, 38), 5, 44)
        word1 = putHigh(word1, bitsHigh(part1, 1, 32), 1, 39)
        word1 = putHigh(word1, bitsLow(part2, 7, 31), 7, 38)

        val origin = intArrayOf(
            expand6(bitsHigh(word1, 6, 63)),
            expand7(bitsHigh(word1, 7, 57)),
            expand6(bitsHigh(word1, 6, 50)),
        )
        // The low word is used without restuffing, so its fields keep their original positions
        // (31..25, 24..19, 18..13, 12..6, 5..0) instead of the packed 57-bit layout.
        val horizontal = intArrayOf(
            expand6(bitsHigh(word1, 6, 44)),
            expand7(bitsHigh(word1, 7, 38)),
            expand6(bitsLow(part2, 6, 24)),
        )
        val vertical = intArrayOf(
            expand6(bitsLow(part2, 6, 18)),
            expand7(bitsLow(part2, 7, 12)),
            expand6(bitsLow(part2, 6, 5)),
        )

        for (y in 0 until 4) {
            for (x in 0 until 4) {
                block[y * 4 + x] = DecodedImage.argb(
                    255,
                    planarComponent(x, y, origin[0], horizontal[0], vertical[0]),
                    planarComponent(x, y, origin[1], horizontal[1], vertical[1]),
                    planarComponent(x, y, origin[2], horizontal[2], vertical[2]),
                )
            }
        }
    }

    private fun planarComponent(x: Int, y: Int, o: Int, h: Int, v: Int): Int =
        ((x * (h - o) + y * (v - o) + 4 * o + 2) shr 2).coerceIn(0, 255)

    private fun decodeMask(part2: Int, colors: Array<IntArray>, unscramble: Boolean) {
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val n = x * 4 + y
                var index = (((part2 ushr (16 + n)) and 1) shl 1) or ((part2 ushr n) and 1)
                if (unscramble) index = UNSCRAMBLE[index]
                val color = colors[index]
                block[y * 4 + x] = DecodedImage.argb(255, color[0], color[1], color[2])
            }
        }
    }

    /**
     * EAC alpha (R11_EAC): one byte of base, a 4-bit table codeword and 16 three-bit selectors in
     * raster order, most significant bit first. The remaining four bits of the second byte are
     * unused: unlike RG11_EAC there is no multiplier.
     */
    private fun decodeEacAlpha(src: ByteArray, offset: Int) {
        val base = src[offset].toInt() and 0xFF
        val table = src[offset + 1].toInt() and 0xF

        var selectors = 0L
        for (i in 0 until 6) {
            selectors = (selectors shl 8) or (src[offset + 2 + i].toLong() and 0xFF)
        }
        val modifiers = EAC_MODIFIERS[table]
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val selector = ((selectors ushr (45 - (y * 4 + x) * 3)) and 7).toInt()
                val alpha = (base + modifiers[selector]).coerceIn(0, 255)
                val pixel = y * 4 + x
                block[pixel] = block[pixel] and 0x00FFFFFF or (alpha shl 24)
            }
        }
    }

    /**
     * Converts the packed T-mode block into the "simple" layout the decoder reads from: the whole
     * word is shifted, the lowest bit is restored and the top two colour bits are moved in place.
     */
    private fun unstuff59(word1: Int): Int {
        var word = word1 ushr 1
        word = putHigh(word, word1 and 1, 1, 32)
        word = putHigh(word, bitsHigh(word1, 2, 60), 2, 58)
        return putHigh(word, 0, 5, 63)
    }

    private fun plus(color: IntArray, delta: Int): IntArray =
        intArrayOf(
            (color[0] + delta).coerceIn(0, 255),
            (color[1] + delta).coerceIn(0, 255),
            (color[2] + delta).coerceIn(0, 255),
        )

    private fun minus(color: IntArray, delta: Int): IntArray =
        intArrayOf(
            (color[0] - delta).coerceIn(0, 255),
            (color[1] - delta).coerceIn(0, 255),
            (color[2] - delta).coerceIn(0, 255),
        )

    private companion object {
        const val MODE_DIFFERENTIAL = 0
        const val MODE_T = 1
        const val MODE_H = 2
        const val MODE_PLANAR = 3

        val UNSCRAMBLE = intArrayOf(2, 3, 1, 0)

        /** `compressParams` of ETCPACK, rows without the duplicated table index. */
        val MODIFIERS = arrayOf(
            intArrayOf(-8, -2, 2, 8),
            intArrayOf(-17, -5, 5, 17),
            intArrayOf(-29, -9, 9, 29),
            intArrayOf(-42, -13, 13, 42),
            intArrayOf(-60, -18, 18, 60),
            intArrayOf(-80, -24, 24, 80),
            intArrayOf(-106, -33, 33, 106),
            intArrayOf(-183, -47, 47, 183),
        )

        val TABLE_59T = intArrayOf(3, 6, 11, 16, 23, 32, 41, 64)
        val TABLE_58H = intArrayOf(3, 6, 11, 16, 23, 32, 41, 64)

        val EAC_MODIFIERS = arrayOf(
            intArrayOf(-3, -6, -9, -15, 2, 5, 8, 14),
            intArrayOf(-3, -7, -10, -13, 2, 6, 9, 12),
            intArrayOf(-2, -5, -8, -13, 1, 4, 7, 12),
            intArrayOf(-2, -4, -6, -13, 1, 3, 5, 12),
            intArrayOf(-3, -6, -8, -12, 2, 5, 7, 11),
            intArrayOf(-3, -7, -9, -11, 2, 6, 8, 10),
            intArrayOf(-4, -7, -8, -11, 3, 6, 7, 10),
            intArrayOf(-3, -5, -8, -11, 2, 4, 7, 10),
            intArrayOf(-2, -6, -8, -10, 1, 5, 7, 9),
            intArrayOf(-2, -5, -8, -10, 1, 4, 7, 9),
            intArrayOf(-2, -4, -8, -10, 1, 3, 7, 9),
            intArrayOf(-2, -5, -7, -10, 1, 4, 6, 9),
            intArrayOf(-3, -4, -7, -10, 2, 3, 6, 9),
            intArrayOf(-1, -2, -3, -10, 0, 1, 2, 9),
            intArrayOf(-4, -6, -8, -9, 3, 5, 7, 8),
            intArrayOf(-3, -5, -7, -9, 2, 4, 6, 8),
        )

        fun expand4(value: Int): Int = (value shl 4) or value

        fun expand5(value: Int): Int = (value shl 3) or (value ushr 2)

        fun expand6(value: Int): Int = (value shl 2) or (value ushr 4)

        fun expand7(value: Int): Int = (value shl 1) or (value ushr 6)

        fun signExtend3(value: Int): Int = (value shl 29) shr 29

        fun be32(src: ByteArray, offset: Int): Int =
            ((src[offset].toInt() and 0xFF) shl 24) or
                ((src[offset + 1].toInt() and 0xFF) shl 16) or
                ((src[offset + 2].toInt() and 0xFF) shl 8) or
                (src[offset + 3].toInt() and 0xFF)

        fun bitsHigh(source: Int, size: Int, position: Int): Int =
            (source ushr (position - 32 - size + 1)) and ((1 shl size) - 1)

        fun bitsLow(source: Int, size: Int, position: Int): Int =
            (source ushr (position - size + 1)) and ((1 shl size) - 1)

        fun putHigh(dest: Int, value: Int, size: Int, position: Int): Int {
            val shift = position - 32 - size + 1
            val mask = ((1 shl size) - 1) shl shift
            return (dest and mask.inv()) or ((value shl shift) and mask)
        }
    }
}
