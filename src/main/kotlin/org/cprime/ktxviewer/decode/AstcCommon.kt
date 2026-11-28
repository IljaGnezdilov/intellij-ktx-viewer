package org.cprime.ktxviewer.decode

/**
 * Tables and helpers from the Khronos Data Format specification that are shared by the ASTC and
 * UASTC decoders.
 *
 * ASTC stores endpoints and weights with the "Bounded Integer Sequence Encoding" (BISE): a value
 * is packed as a number of bits plus a base-3 (trit) or base-5 (quint) digit. Endpoints are then
 * unquantized to 8 bits with a mode specific bit pattern.
 */
internal object AstcCommon {

    /** Number of bits of every BISE range. */
    private val BITS = intArrayOf(
        1, 0, 2, 0, 1, 3, 1, 2, 4, 2, 3, 5, 3, 4, 6, 4, 5, 7, 5, 6, 8,
    )

    /** Number of trits of every BISE range. */
    private val TRITS = intArrayOf(
        0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0,
    )

    /** Number of quints of every BISE range. */
    private val QUINTS = intArrayOf(
        0, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0,
    )

    private val BISE_LEVELS = IntArray(21) { range -> (1 + 2 * TRITS[range] + 4 * QUINTS[range]) shl BITS[range] }

    /**
     * The bit pattern that unquantizes the trit/quint part of an endpoint, and the multiplier of the
     * trit/quint digit. Indexed by BISE range; ranges without trits or quints are unused.
     */
    private val UNQUANT_PATTERN = arrayOf(
        "", "", "", "",
        "000000000", "", "000000000", "b000b0bb0", "", "b0000bb00", "cb000cbcb",
        "", "cb0000cbc", "dcb000dcb", "", "dcb0000dc", "edcb000ed", "", "edcb0000e",
        "fedcb000f", "",
    )

    private val UNQUANT_MULT = intArrayOf(
        0, 0, 0, 0, 204, 0, 113, 93, 0, 54, 44, 0, 26, 22, 0, 13, 11, 0, 6, 5, 0,
    )

    fun bits(range: Int): Int = BITS[range]
    fun trits(range: Int): Int = TRITS[range]
    fun quints(range: Int): Int = QUINTS[range]
    fun levels(range: Int): Int = BISE_LEVELS[range]

    /** Unquantizes a packed endpoint (`bits | trit-or-quint << bits`) to a 0..255 value. */
    fun unquantizeEndpoint(packed: Int, range: Int): Int {
        val bits = BITS[range]
        val trits = TRITS[range]
        val quints = QUINTS[range]
        if (trits == 0 && quints == 0) {
            // Plain bit replication, e.g. 4 bits -> 0bxxxxxxxx.
            var value = 0
            var bitsLeft = 8
            while (bitsLeft > 0) {
                var v = packed
                val n = minOf(bitsLeft, bits)
                if (n < bits) v = v ushr (bits - n)
                value = value or (v shl (bitsLeft - n))
                bitsLeft -= n
            }
            return value
        }

        val packedBits = if (bits == 0) 0 else packed and ((1 shl bits) - 1)
        val tq = if (bits == 0) packed else packed ushr bits
        val a = if (packedBits and 1 != 0) 511 else 0
        val multiplier = UNQUANT_MULT[range]
        val pattern = UNQUANT_PATTERN[range]

        var b = 0
        for (i in 0 until 9) {
            b = b shl 1
            val c = pattern[i]
            if (c != '0') {
                b = b or ((packedBits ushr (c - 'a')) and 1)
            }
        }
        val value = tq * multiplier + b
        return (a and 0x80) or ((value xor a) ushr 2)
    }

    /** Weights of every ASTC weight range, scaled to 0..64. */
    private val WEIGHTS = arrayOf(
        intArrayOf(0, 64),
        intArrayOf(0, 21, 43, 64),
        intArrayOf(0, 9, 18, 27, 37, 46, 55, 64),
        intArrayOf(0, 4, 8, 12, 17, 21, 25, 29, 35, 39, 43, 47, 52, 56, 60, 64),
        intArrayOf(
            0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30,
            34, 36, 38, 40, 42, 44, 46, 48, 50, 52, 54, 56, 58, 60, 62, 64,
        ),
    )

    fun weightTable(weightBits: Int): IntArray = WEIGHTS[weightBits - 1]

    /**
     * Blends two endpoint components. ASTC interpolates in 9 or 16 bits and rounds, which differs
     * from a naive 8-bit lerp by one unit on many pixels; the exact formula matters for test
     * comparisons against reference decoders.
     */
    fun interpolate(low: Int, high: Int, weight: Int, srgb: Boolean): Int {
        val l = if (srgb) (low shl 8) or 0x80 else (low shl 8) or low
        val h = if (srgb) (high shl 8) or 0x80 else (high shl 8) or high
        val k = (l * (64 - weight) + h * weight + 32) shr 6
        return k shr 8
    }

    /** The ASTC 52-bit hash used to derive partition patterns. */
    private fun hash52(value: Int): Int {
        var p = value
        p = p xor (p ushr 15)
        p -= p shl 17
        p += p shl 7
        p += p shl 4
        p = p xor (p ushr 5)
        p += p shl 16
        p = p xor (p ushr 7)
        p = p xor (p ushr 3)
        p = p xor (p shl 6)
        p = p xor (p ushr 17)
        return p
    }

    /**
     * Precomputed coefficients of one partition pattern seed, as described in the ASTC
     * specification ("Partition pattern generation"). Every texel of the block is assigned to the
     * subset whose hash value is the largest.
     */
    class Partition(private val seed: Int, private val partitionCount: Int) {

        private val rnum = hash52(seed + (partitionCount - 1) * 1024)
        private val s1: Int
        private val s2: Int
        private val s3: Int
        private val s4: Int
        private val s5: Int
        private val s6: Int
        private val s7: Int
        private val s8: Int
        private val s9: Int
        private val s10: Int
        private val s11: Int
        private val s12: Int

        init {
            var v1 = rnum and 0xF
            var v2 = (rnum ushr 4) and 0xF
            var v3 = (rnum ushr 8) and 0xF
            var v4 = (rnum ushr 12) and 0xF
            var v5 = (rnum ushr 16) and 0xF
            var v6 = (rnum ushr 20) and 0xF
            var v7 = (rnum ushr 24) and 0xF
            var v8 = (rnum ushr 28) and 0xF
            var v9 = (rnum ushr 18) and 0xF
            var v10 = (rnum ushr 22) and 0xF
            var v11 = (rnum ushr 26) and 0xF
            var v12 = ((rnum ushr 30) or (rnum shl 2)) and 0xF

            v1 *= v1
            v2 *= v2
            v3 *= v3
            v4 *= v4
            v5 *= v5
            v6 *= v6
            v7 *= v7
            v8 *= v8
            v9 *= v9
            v10 *= v10
            v11 *= v11
            v12 *= v12

            val sh1: Int
            val sh2: Int
            if (seed and 1 != 0) {
                sh1 = if (seed and 2 != 0) 4 else 5
                sh2 = if (partitionCount == 3) 6 else 5
            } else {
                sh1 = if (partitionCount == 3) 6 else 5
                sh2 = if (seed and 2 != 0) 4 else 5
            }
            val sh3 = if (seed and 0x10 != 0) sh1 else sh2

            s1 = v1 shr sh1
            s2 = v2 shr sh2
            s3 = v3 shr sh1
            s4 = v4 shr sh2
            s5 = v5 shr sh1
            s6 = v6 shr sh2
            s7 = v7 shr sh1
            s8 = v8 shr sh2
            s9 = v9 shr sh3
            s10 = v10 shr sh3
            s11 = v11 shr sh3
            s12 = v12 shr sh3
        }

        /** Subset index of texel (x, y, z) inside the block. */
        fun at(x: Int, y: Int, z: Int): Int {
            val a = (s1 * x + s2 * y + s11 * z + (rnum ushr 14)) and 0x3F
            val b = (s3 * x + s4 * y + s12 * z + (rnum ushr 10)) and 0x3F
            val c = if (partitionCount >= 3) (s5 * x + s6 * y + s9 * z + (rnum ushr 6)) and 0x3F else 0
            val d = if (partitionCount >= 4) (s7 * x + s8 * y + s10 * z + (rnum ushr 2)) and 0x3F else 0
            return when {
                a >= b && a >= c && a >= d -> 0
                b >= c && b >= d -> 1
                c >= d -> 2
                else -> 3
            }
        }
    }

    /** Fills `out` (16 entries, raster order) with the partition pattern of a 4x4 block. */
    fun partition4x4(seed: Int, partitionCount: Int, out: IntArray) {
        val partition = Partition(seed, partitionCount)
        var index = 0
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                out[index++] = partition.at(x * 2, y * 2, 0)
            }
        }
    }

    /** First texel (raster order) of every subset; ASTC stores one less bit for these anchors. */
    fun anchorIndices(pattern: IntArray, subsets: Int): IntArray {
        val anchors = IntArray(subsets) { -1 }
        var found = 0
        for (i in 0 until 16) {
            val subset = pattern[i]
            if (subset < subsets && anchors[subset] < 0) {
                anchors[subset] = i
                found++
            }
        }
        return anchors
    }

    /**
     * Reads `count` bits from a 128-bit block stored in two little-endian longs, LSB first, which is
     * the bit order of an ASTC/UASTC block.
     */
    fun readBits(low: Long, high: Long, bitOffset: Int, count: Int): Int {
        if (count == 0) return 0
        val shift = bitOffset and 63
        val value = if (bitOffset < 64) {
            var v = low ushr shift
            if (shift + count > 64) v = v or (high shl (64 - shift))
            v
        } else {
            high ushr shift
        }
        return (value and ((1L shl count) - 1)).toInt()
    }

    fun readBlockLow(src: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (src[offset + i].toLong() and 0xFF)
        return v
    }

    fun readBlockHigh(src: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 15 downTo 8) v = (v shl 8) or (src[offset + i].toLong() and 0xFF)
        return v
    }
}
