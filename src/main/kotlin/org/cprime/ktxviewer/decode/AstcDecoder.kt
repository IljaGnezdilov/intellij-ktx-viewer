package org.cprime.ktxviewer.decode

/**
 * ASTC LDR, every block footprint from 4x4 to 12x12.
 *
 * This is a port of the Apache-2.0 reference decoder that ships with the Android platform
 * (`android_astc_decomp.cpp`), which follows the Khronos ASTC specification. Only the LDR path is
 * implemented: HDR blocks and HDR-only endpoint modes are drawn as the magenta error colour of the
 * reference decoder, because the viewer shows 8-bit images.
 *
 * A block is a 128-bit little-endian word. The weight grid is stored at the end of the block and is
 * read backwards, everything else LSB first, which is why the bit accessors take absolute offsets.
 */
internal class AstcDecoder(
    footprintWidth: Int,
    footprintHeight: Int,
    private val srgb: Boolean,
) : BlockDecoder(footprintWidth, footprintHeight) {

    private var low = 0L
    private var high = 0L

    /** Position inside the sequential bit stream used by the integer sequence decoders. */
    private var streamPosition = 0
    private var streamStart = 0
    private var streamLength = 0
    private var streamForward = true

    private val scratch = IntArray(MAX_TEXELS)
    private val modes = IntArray(4)
    private val endpointLow = Array(4) { IntArray(4) }
    private val endpointHigh = Array(4) { IntArray(4) }
    private val endpoints = IntArray(18)

    private val iseM = IntArray(64)
    private val iseTq = IntArray(64)
    private val iseV = IntArray(64)
    private val unquantizedWeights = IntArray(64)
    private val texelWeights = IntArray(MAX_TEXELS * 2)

    private val mode = BlockMode()

    /** Test hook: when set, [lastBlockDescription] is filled for every decoded block. */
    internal var diagnostics = false
    internal var lastBlockDescription: String = ""

    /** Results of [bitTransferSigned]. */
    private var signedBase = 0
    private var signedDelta = 0

    override fun decodeBlock(
        src: ByteArray,
        srcOffset: Int,
        dst: IntArray,
        dstOffset: Int,
        dstStride: Int,
        blockWidth: Int,
        blockHeight: Int,
    ) {
        low = AstcCommon.readBlockLow(src, srcOffset)
        high = AstcCommon.readBlockHigh(src, srcOffset)
        decode()

        var out = dstOffset
        var source = 0
        for (y in 0 until blockHeight) {
            System.arraycopy(scratch, source, dst, out, blockWidth)
            source += this.blockWidth
            out += dstStride
        }
    }

    // ---------------------------------------------------------------- block mode

    private class BlockMode {
        var isError = true
        var isVoidExtent = false
        var isDualPlane = false
        var gridWidth = 0
        var gridHeight = 0
        var iseMode = MODE_PLAIN
        var iseBits = 0
    }

    private fun decode() {
        parseBlockMode(bits(0, 10))
        if (mode.isError) {
            fillError()
            return
        }
        if (mode.isVoidExtent) {
            decodeVoidExtent()
            return
        }

        val numPartitions = bits(11, 12) + 1
        val numWeights = mode.gridWidth * mode.gridHeight * if (mode.isDualPlane) 2 else 1
        val weightBits = requiredBits(mode.iseMode, mode.iseBits, numWeights)
        if (numWeights > 64 || weightBits > 96 || weightBits < 24 ||
            mode.gridWidth > blockWidth || mode.gridHeight > blockHeight ||
            (numPartitions == 4 && mode.isDualPlane)
        ) {
            fillError()
            return
        }

        val isSingleUniqueCem = numPartitions == 1 || bits(23, 24) == 0
        val configBits = (if (numPartitions == 1) 17 else if (isSingleUniqueCem) 29 else 25 + 3 * numPartitions) +
            (if (mode.isDualPlane) 2 else 0)
        val endpointBits = 128 - weightBits - configBits

        val extraCemBitsStart = 127 - weightBits - when {
            isSingleUniqueCem -> -1
            numPartitions == 4 -> 7
            numPartitions == 3 -> 4
            numPartitions == 2 -> 1
            else -> 0
        }

        decodeEndpointModes(numPartitions, extraCemBitsStart)
        var numEndpointValues = 0
        for (i in 0 until numPartitions) numEndpointValues += (modes[i] / 4 + 1) * 2
        if (numEndpointValues > 18 || endpointBits < (13 * numEndpointValues + 4) / 5) {
            fillError()
            return
        }

        val endpointParams = maximumRangeParams(endpointBits, numEndpointValues)
        decodeIntegerSequence(
            numEndpointValues,
            if (numPartitions == 1) 17 else 29,
            endpointBits,
            forward = true,
            iseMode = endpointParams.mode,
            numBits = endpointParams.numBits,
            endpointOutput = endpoints,
        )
        decodeColorEndpoints(numPartitions)

        decodeIntegerSequence(
            numWeights,
            127,
            weightBits,
            forward = false,
            iseMode = mode.iseMode,
            numBits = mode.iseBits,
            endpointOutput = null,
        )
        unquantizeWeights(numWeights)
        interpolateWeights()

        val ccs = if (mode.isDualPlane) bits(extraCemBitsStart - 2, extraCemBitsStart - 1) else -1
        val seed = if (numPartitions > 1) bits(13, 22) else -1
        setTexelColors(numPartitions, ccs, seed)

        if (diagnostics) {
            lastBlockDescription = buildString {
                append("grid=").append(mode.gridWidth).append('x').append(mode.gridHeight)
                append(" ise=").append(mode.iseBits).append('/').append(mode.iseMode)
                append(" parts=").append(numPartitions)
                append(" cems=").append((0 until numPartitions).joinToString(",") { modes[it].toString() })
                append(" dp=").append(mode.isDualPlane).append(" ccs=").append(ccs)
                append(" seed=").append(seed)
                append(" wbits=").append(weightBits).append(" epbits=").append(endpointBits)
                append(" iseV=").append((0 until minOf(numWeights, 8)).joinToString(",") { iseV[it].toString() })
            }
        }
    }

    private fun parseBlockMode(modeData: Int) {
        val m = mode
        m.isError = true
        m.isVoidExtent = false
        m.isDualPlane = false

        if (bitsOf(modeData, 0, 8) == 0x1FC) {
            m.isVoidExtent = true
            m.isError = false
            return
        }
        if ((bitsOf(modeData, 0, 1) == 0 && bitsOf(modeData, 6, 8) == 7) || bitsOf(modeData, 0, 3) == 0) {
            return
        }

        val r: Int
        if (bitsOf(modeData, 0, 1) == 0) {
            val r0 = (modeData ushr 4) and 1
            val r1 = (modeData ushr 2) and 1
            val r2 = (modeData ushr 3) and 1
            val i78 = bitsOf(modeData, 7, 8)
            r = (r2 shl 2) or (r1 shl 1) or r0

            if (i78 == 3) {
                val i5 = ((modeData ushr 5) and 1) != 0
                m.gridWidth = if (i5) 10 else 6
                m.gridHeight = if (i5) 6 else 10
            } else {
                val a = bitsOf(modeData, 5, 6)
                when (i78) {
                    0 -> {
                        m.gridWidth = 12
                        m.gridHeight = a + 2
                    }

                    1 -> {
                        m.gridWidth = a + 2
                        m.gridHeight = 12
                    }

                    else -> {
                        m.gridWidth = a + 6
                        m.gridHeight = bitsOf(modeData, 9, 10) + 6
                    }
                }
            }
        } else {
            val r0 = (modeData ushr 4) and 1
            val r1 = modeData and 1
            val r2 = (modeData ushr 1) and 1
            val i23 = bitsOf(modeData, 2, 3)
            val a = bitsOf(modeData, 5, 6)
            r = (r2 shl 2) or (r1 shl 1) or r0

            if (i23 == 3) {
                val b = (modeData ushr 7) and 1
                val i8 = ((modeData ushr 8) and 1) != 0
                m.gridWidth = if (i8) b + 2 else a + 2
                m.gridHeight = if (i8) a + 2 else b + 6
            } else {
                val b = bitsOf(modeData, 7, 8)
                when (i23) {
                    0 -> {
                        m.gridWidth = b + 4
                        m.gridHeight = a + 2
                    }

                    1 -> {
                        m.gridWidth = b + 8
                        m.gridHeight = a + 2
                    }

                    else -> {
                        m.gridWidth = a + 2
                        m.gridHeight = b + 8
                    }
                }
            }
        }

        val zeroDH = bitsOf(modeData, 0, 1) == 0 && bitsOf(modeData, 7, 8) == 2
        val h = !zeroDH && ((modeData ushr 9) and 1) != 0
        m.isDualPlane = !zeroDH && ((modeData ushr 10) and 1) != 0

        m.iseMode = MODE_PLAIN
        m.iseBits = 0
        if (h) {
            when (r) {
                2 -> {
                    m.iseMode = MODE_QUINT
                    m.iseBits = 1
                }

                3 -> {
                    m.iseMode = MODE_TRIT
                    m.iseBits = 2
                }

                4 -> m.iseBits = 4
                5 -> {
                    m.iseMode = MODE_QUINT
                    m.iseBits = 2
                }

                6 -> {
                    m.iseMode = MODE_TRIT
                    m.iseBits = 3
                }

                7 -> m.iseBits = 5
            }
        } else {
            when (r) {
                2 -> m.iseBits = 1
                3 -> m.iseMode = MODE_TRIT
                4 -> m.iseBits = 2
                5 -> m.iseMode = MODE_QUINT
                6 -> {
                    m.iseMode = MODE_TRIT
                    m.iseBits = 1
                }

                7 -> m.iseBits = 3
            }
        }

        m.isError = false
    }

    private fun decodeVoidExtent() {
        if (bits(10, 11) != 3 || bits(9, 9) != 0) {
            fillError()
            return
        }
        val minS = bits(12, 24)
        val maxS = bits(25, 37)
        val minT = bits(38, 50)
        val maxT = bits(51, 63)
        val allOnes = minS == 0x1FFF && maxS == 0x1FFF && minT == 0x1FFF && maxT == 0x1FFF
        if (!allOnes && (minS >= maxS || minT >= maxT)) {
            fillError()
            return
        }
        fill(
            DecodedImage.argb(
                (bits(112, 127) ushr 8) and 0xFF,
                (bits(64, 79) ushr 8) and 0xFF,
                (bits(80, 95) ushr 8) and 0xFF,
                (bits(96, 111) ushr 8) and 0xFF,
            ),
        )
    }

    private fun fillError() = fill(0xFFFF00FF.toInt())

    private fun fill(color: Int) {
        val count = blockWidth * blockHeight
        for (i in 0 until count) scratch[i] = color
    }

    // ---------------------------------------------------------------- endpoints

    private fun decodeEndpointModes(partitionCount: Int, extraCemBitsStart: Int) {
        if (partitionCount == 1) {
            modes[0] = bits(13, 16)
            return
        }
        val highLevel = bits(23, 24)
        if (highLevel == 0) {
            val cem = bits(25, 28)
            for (i in 0 until partitionCount) modes[i] = cem
        } else {
            for (p in 0 until partitionCount) {
                val cemClass = highLevel - if (bit(25 + p)) 0 else 1
                val lowBit0Index = partitionCount + 2 * p
                val lowBit1Index = lowBit0Index + 1
                val lowBit0 = bit(
                    if (lowBit0Index < 4) 25 + lowBit0Index else extraCemBitsStart + lowBit0Index - 4,
                )
                val lowBit1 = bit(
                    if (lowBit1Index < 4) 25 + lowBit1Index else extraCemBitsStart + lowBit1Index - 4,
                )
                modes[p] = (cemClass shl 2) or
                    ((if (lowBit1) 1 else 0) shl 1) or
                    (if (lowBit0) 1 else 0)
            }
        }
    }

    private class IseParams(val mode: Int, val numBits: Int)

    private fun requiredBits(iseMode: Int, numBits: Int, numValues: Int): Int = when (iseMode) {
        MODE_TRIT -> (numValues * 8 + 4) / 5 + numValues * numBits
        MODE_QUINT -> (numValues * 7 + 2) / 3 + numValues * numBits
        else -> numValues * numBits
    }

    /** The widest BISE range that still fits the available endpoint bits. */
    private fun maximumRangeParams(availableBits: Int, numValues: Int): IseParams {
        var tritBits = 6
        var quintBits = 5
        var plainBits = 8
        while (true) {
            if (tritBits <= 0 && quintBits <= 0 && plainBits <= 0) {
                return IseParams(MODE_PLAIN, 0)
            }
            val tritRange = if (tritBits > 0) (3 shl tritBits) - 1 else -1
            val quintRange = if (quintBits > 0) (5 shl quintBits) - 1 else -1
            val plainRange = if (plainBits > 0) (1 shl plainBits) - 1 else -1
            val maxRange = maxOf(tritRange, quintRange, plainRange)
            when (maxRange) {
                tritRange -> {
                    if (requiredBits(MODE_TRIT, tritBits, numValues) <= availableBits) {
                        return IseParams(MODE_TRIT, tritBits)
                    }
                    tritBits--
                }

                quintRange -> {
                    if (requiredBits(MODE_QUINT, quintBits, numValues) <= availableBits) {
                        return IseParams(MODE_QUINT, quintBits)
                    }
                    quintBits--
                }

                else -> {
                    if (requiredBits(MODE_PLAIN, plainBits, numValues) <= availableBits) {
                        return IseParams(MODE_PLAIN, plainBits)
                    }
                    plainBits--
                }
            }
        }
    }

    /**
     * Decodes a whole bounded integer sequence into the shared [iseM]/[iseTq]/[iseV] scratch
     * arrays and, for color endpoints, unquantizes it into [endpointOutput].
     */
    private fun decodeIntegerSequence(
        numValues: Int,
        start: Int,
        length: Int,
        forward: Boolean,
        iseMode: Int,
        numBits: Int,
        endpointOutput: IntArray?,
    ) {
        when (iseMode) {
            MODE_TRIT -> {
                resetStream(start, length, forward)
                var offset = 0
                while (offset < numValues) {
                    decodeTritBlock(offset, minOf(5, numValues - offset), numBits)
                    offset += 5
                }
            }

            MODE_QUINT -> {
                resetStream(start, length, forward)
                var offset = 0
                while (offset < numValues) {
                    decodeQuintBlock(offset, minOf(3, numValues - offset), numBits)
                    offset += 3
                }
            }

            else -> {
                resetStream(start, length, forward)
                for (i in 0 until numValues) {
                    val value = nextBits(numBits)
                    iseM[i] = value
                    iseTq[i] = 0
                    iseV[i] = value
                }
            }
        }

        if (endpointOutput != null) unquantizeEndpoints(endpointOutput, numValues, iseMode, numBits)
    }

    private fun resetStream(start: Int, length: Int, forward: Boolean) {
        streamStart = start
        streamLength = length
        streamForward = forward
        streamPosition = 0
    }

    private fun nextBits(count: Int): Int {
        if (count == 0 || streamPosition >= streamLength) return 0
        val end = streamPosition + count
        val available = maxOf(0, minOf(streamLength, end) - streamPosition)
        val from = streamPosition
        streamPosition = end
        if (available <= 0) return 0
        val to = from + available - 1
        return if (streamForward) {
            bits(streamStart + from, streamStart + to)
        } else {
            Integer.reverse(bits(streamStart - to, streamStart - from)) ushr (32 - available)
        }
    }

    private fun decodeTritBlock(
        offset: Int,
        numValues: Int,
        numBits: Int,
    ) {
        val values = IntArray(5)
        values[0] = nextBits(numBits)
        var t01 = nextBits(2)
        values[1] = nextBits(numBits)
        var t23 = nextBits(2)
        values[2] = nextBits(numBits)
        var t4 = nextBits(1)
        values[3] = nextBits(numBits)
        var t56 = nextBits(2)
        values[4] = nextBits(numBits)
        var t7 = nextBits(1)

        when (numValues) {
            1 -> {
                t23 = 0
                t4 = 0
                t56 = 0
                t7 = 0
            }

            2 -> {
                t4 = 0
                t56 = 0
                t7 = 0
            }

            3 -> {
                t56 = 0
                t7 = 0
            }

            4 -> t7 = 0
        }

        val packed = (t7 shl 7) or (t56 shl 5) or (t4 shl 4) or (t23 shl 2) or t01
        for (i in 0 until numValues) {
            val trit = AstcSequenceTables.TRITS[packed * 5 + i]
            iseM[offset + i] = values[i]
            iseTq[offset + i] = trit
            iseV[offset + i] = (trit shl numBits) + values[i]
        }
    }

    private fun decodeQuintBlock(
        offset: Int,
        numValues: Int,
        numBits: Int,
    ) {
        val values = IntArray(3)
        values[0] = nextBits(numBits)
        var q012 = nextBits(3)
        values[1] = nextBits(numBits)
        var q34 = nextBits(2)
        values[2] = nextBits(numBits)
        var q56 = nextBits(2)

        when (numValues) {
            1 -> {
                q34 = 0
                q56 = 0
            }

            2 -> q56 = 0
        }

        val packed = (q56 shl 5) or (q34 shl 3) or q012
        for (i in 0 until numValues) {
            val quint = AstcSequenceTables.QUINTS[packed * 3 + i]
            iseM[offset + i] = values[i]
            iseTq[offset + i] = quint
            iseV[offset + i] = (quint shl numBits) + values[i]
        }
    }

    private fun unquantizeEndpoints(dst: IntArray, numValues: Int, iseMode: Int, numBits: Int) {
        if (iseMode == MODE_TRIT || iseMode == MODE_QUINT) {
            val rangeCase = numBits * 2 - if (iseMode == MODE_TRIT) 2 else 1
            if (rangeCase < 0 || rangeCase > 10) {
                for (i in 0 until numValues) dst[i] = iseV[i]
                return
            }
            val c = ENDPOINT_UNQUANT_C[rangeCase]
            val pattern = ENDPOINT_UNQUANT_PATTERN[rangeCase]
            for (i in 0 until numValues) {
                val packedBits = iseM[i]
                val a = if (packedBits and 1 != 0) 511 else 0
                var b = 0
                for (bit in 0 until 9) {
                    b = b shl 1
                    val ch = pattern[bit]
                    if (ch != '0') b = b or ((packedBits ushr (ch - 'a')) and 1)
                }
                val value = (iseTq[i] * c + b) xor a
                dst[i] = (a and 0x80) or (value ushr 2)
            }
        } else {
            for (i in 0 until numValues) dst[i] = bitReplicationScale(iseM[i], numBits, 8)
        }
    }

    // ---------------------------------------------------------------- weights

    private fun unquantizeWeights(count: Int) {
        if (mode.iseMode == MODE_TRIT || mode.iseMode == MODE_QUINT) {
            val rangeCase = mode.iseBits * 2 + if (mode.iseMode == MODE_QUINT) 1 else 0
            if (rangeCase <= 1) {
                val map = if (rangeCase == 0) WEIGHT_MAP_3 else WEIGHT_MAP_5
                for (i in 0 until count) unquantizedWeights[i] = map[iseV[i]]
            } else {
                val c = WEIGHT_UNQUANT_C[rangeCase - 2]
                for (i in 0 until count) {
                    val packedBits = iseM[i]
                    val a = if (packedBits and 1 != 0) 127 else 0
                    val bit1 = (packedBits ushr 1) and 1
                    val bit2 = (packedBits ushr 2) and 1
                    val b = when (rangeCase) {
                        2, 3 -> 0
                        4 -> (bit1 shl 6) or (bit1 shl 2) or bit1
                        5 -> (bit1 shl 6) or (bit1 shl 1)
                        else -> (bit2 shl 6) or (bit1 shl 5) or (bit2 shl 1) or bit1
                    }
                    unquantizedWeights[i] = ((((iseTq[i] * c + b) xor a) ushr 2) or (a and 0x20))
                }
            }
        } else {
            for (i in 0 until count) unquantizedWeights[i] = bitReplicationScale(iseM[i], mode.iseBits, 6)
        }
        for (i in 0 until count) {
            if (unquantizedWeights[i] > 32) unquantizedWeights[i]++
        }
    }

    private fun interpolateWeights() {
        val planes = if (mode.isDualPlane) 2 else 1
        val scaleX = (1024 + blockWidth / 2) / (blockWidth - 1)
        val scaleY = (1024 + blockHeight / 2) / (blockHeight - 1)
        val gridWidth = mode.gridWidth
        val gridHeight = mode.gridHeight

        for (texelY in 0 until blockHeight) {
            for (texelX in 0 until blockWidth) {
                val gx = (scaleX * texelX * (gridWidth - 1) + 32) shr 6
                val gy = (scaleY * texelY * (gridHeight - 1) + 32) shr 6
                val jx = gx shr 4
                val jy = gy shr 4
                val fx = gx and 0xF
                val fy = gy and 0xF
                val w11 = (fx * fy + 8) shr 4
                val w10 = fy - w11
                val w01 = fx - w11
                val w00 = 16 - fx - fy + w11
                val i00 = jy * gridWidth + jx
                val i01 = i00 + 1
                val i10 = i00 + gridWidth
                val i11 = i10 + 1
                val texel = (texelY * blockWidth + texelX) * 2
                for (plane in 0 until planes) {
                    // Out of range neighbours are only ever addressed with a zero weight.
                    val p00 = unquantizedWeights[(i00 * planes + plane) and 0x3F]
                    val p01 = unquantizedWeights[(i01 * planes + plane) and 0x3F]
                    val p10 = unquantizedWeights[(i10 * planes + plane) and 0x3F]
                    val p11 = unquantizedWeights[(i11 * planes + plane) and 0x3F]
                    texelWeights[texel + plane] =
                        (p00 * w00 + p01 * w01 + p10 * w10 + p11 * w11 + 8) shr 4
                }
            }
        }
    }

    private fun bitReplicationScale(source: Int, sourceBits: Int, dstBits: Int): Int {
        if (sourceBits <= 0) return 0
        var dst = 0
        var shift = dstBits - sourceBits
        while (shift > -sourceBits) {
            dst = dst or if (shift >= 0) source shl shift else source ushr -shift
            shift -= sourceBits
        }
        return dst
    }

    // ---------------------------------------------------------------- endpoints to colours

    private fun decodeColorEndpoints(partitionCount: Int) {
        var index = 0
        for (p in 0 until partitionCount) {
            val cem = modes[p]
            val v = index
            index += (cem / 4 + 1) * 2
            val e0 = endpointLow[p]
            val e1 = endpointHigh[p]
            when (cem) {
                0 -> {
                    e0[0] = endpoints[v]; e0[1] = e0[0]; e0[2] = e0[0]; e0[3] = 0xFF
                    e1[0] = endpoints[v + 1]; e1[1] = e1[0]; e1[2] = e1[0]; e1[3] = 0xFF
                }

                1 -> {
                    val l0 = (endpoints[v] ushr 2) or (bitsOf(endpoints[v + 1], 6, 7) shl 6)
                    val l1 = minOf(0xFF, l0 + bitsOf(endpoints[v + 1], 0, 5))
                    e0[0] = l0; e0[1] = l0; e0[2] = l0; e0[3] = 0xFF
                    e1[0] = l1; e1[1] = l1; e1[2] = l1; e1[3] = 0xFF
                }

                4 -> {
                    e0[0] = endpoints[v]
                    e0[1] = endpoints[v]
                    e0[2] = endpoints[v]
                    e0[3] = endpoints[v + 2]
                    e1[0] = endpoints[v + 1]
                    e1[1] = endpoints[v + 1]
                    e1[2] = endpoints[v + 1]
                    e1[3] = endpoints[v + 3]
                }

                5 -> {
                    transferSigned(endpoints[v], endpoints[v + 1])
                    val l0 = signedBase
                    val l1 = signedDelta
                    transferSigned(endpoints[v + 2], endpoints[v + 3])
                    val a0 = signedBase
                    val a1 = signedDelta
                    e0[0] = clamp8(l0); e0[1] = clamp8(l0); e0[2] = clamp8(l0); e0[3] = clamp8(a0)
                    e1[0] = clamp8(l0 + l1); e1[1] = clamp8(l0 + l1); e1[2] = clamp8(l0 + l1); e1[3] = clamp8(a0 + a1)
                }

                6 -> {
                    e0[0] = (endpoints[v] * endpoints[v + 3]) shr 8
                    e0[1] = (endpoints[v + 1] * endpoints[v + 3]) shr 8
                    e0[2] = (endpoints[v + 2] * endpoints[v + 3]) shr 8
                    e0[3] = 0xFF
                    e1[0] = endpoints[v]; e1[1] = endpoints[v + 1]; e1[2] = endpoints[v + 2]; e1[3] = 0xFF
                }

                8 -> {
                    if (endpoints[v + 1] + endpoints[v + 3] + endpoints[v + 5] >=
                        endpoints[v] + endpoints[v + 2] + endpoints[v + 4]
                    ) {
                        e0[0] = endpoints[v]; e0[1] = endpoints[v + 2]; e0[2] = endpoints[v + 4]; e0[3] = 0xFF
                        e1[0] = endpoints[v + 1]; e1[1] = endpoints[v + 3]; e1[2] = endpoints[v + 5]; e1[3] = 0xFF
                    } else {
                        e0[0] = (endpoints[v + 1] + endpoints[v + 5]) shr 1
                        e0[1] = (endpoints[v + 3] + endpoints[v + 5]) shr 1
                        e0[2] = endpoints[v + 5]
                        e0[3] = 0xFF
                        e1[0] = (endpoints[v] + endpoints[v + 4]) shr 1
                        e1[1] = (endpoints[v + 2] + endpoints[v + 4]) shr 1
                        e1[2] = endpoints[v + 4]
                        e1[3] = 0xFF
                    }
                }

                9 -> {
                    transferSigned(endpoints[v], endpoints[v + 1])
                    val r0 = signedBase
                    val dr = signedDelta
                    transferSigned(endpoints[v + 2], endpoints[v + 3])
                    val g0 = signedBase
                    val dg = signedDelta
                    transferSigned(endpoints[v + 4], endpoints[v + 5])
                    val b0 = signedBase
                    val db = signedDelta

                    if (dr + dg + db >= 0) {
                        e0[0] = clamp8(r0); e0[1] = clamp8(g0); e0[2] = clamp8(b0); e0[3] = 0xFF
                        e1[0] = clamp8(r0 + dr); e1[1] = clamp8(g0 + dg); e1[2] = clamp8(b0 + db); e1[3] = 0xFF
                    } else {
                        e0[0] = clamp8((r0 + dr + b0 + db) shr 1)
                        e0[1] = clamp8((g0 + dg + b0 + db) shr 1)
                        e0[2] = clamp8(b0 + db)
                        e0[3] = 0xFF
                        e1[0] = clamp8((r0 + b0) shr 1)
                        e1[1] = clamp8((g0 + b0) shr 1)
                        e1[2] = clamp8(b0)
                        e1[3] = 0xFF
                    }
                }

                10 -> {
                    e0[0] = (endpoints[v] * endpoints[v + 3]) shr 8
                    e0[1] = (endpoints[v + 1] * endpoints[v + 3]) shr 8
                    e0[2] = (endpoints[v + 2] * endpoints[v + 3]) shr 8
                    e0[3] = endpoints[v + 4]
                    e1[0] = endpoints[v]; e1[1] = endpoints[v + 1]; e1[2] = endpoints[v + 2]; e1[3] = endpoints[v + 5]
                }

                12 -> {
                    if (endpoints[v + 1] + endpoints[v + 3] + endpoints[v + 5] >=
                        endpoints[v] + endpoints[v + 2] + endpoints[v + 4]
                    ) {
                        e0[0] = endpoints[v]; e0[1] = endpoints[v + 2]; e0[2] = endpoints[v + 4]; e0[3] = endpoints[v + 6]
                        e1[0] = endpoints[v + 1]; e1[1] = endpoints[v + 3]; e1[2] = endpoints[v + 5]; e1[3] = endpoints[v + 7]
                    } else {
                        e0[0] = (endpoints[v + 1] + endpoints[v + 5]) shr 1
                        e0[1] = (endpoints[v + 3] + endpoints[v + 5]) shr 1
                        e0[2] = endpoints[v + 5]
                        e0[3] = endpoints[v + 7]
                        e1[0] = (endpoints[v] + endpoints[v + 4]) shr 1
                        e1[1] = (endpoints[v + 2] + endpoints[v + 4]) shr 1
                        e1[2] = endpoints[v + 4]
                        e1[3] = endpoints[v + 6]
                    }
                }

                13 -> {
                    transferSigned(endpoints[v], endpoints[v + 1])
                    val r0 = signedBase
                    val dr = signedDelta
                    transferSigned(endpoints[v + 2], endpoints[v + 3])
                    val g0 = signedBase
                    val dg = signedDelta
                    transferSigned(endpoints[v + 4], endpoints[v + 5])
                    val b0 = signedBase
                    val db = signedDelta
                    transferSigned(endpoints[v + 6], endpoints[v + 7])
                    val a0 = signedBase
                    val da = signedDelta

                    if (dr + dg + db >= 0) {
                        e0[0] = clamp8(r0); e0[1] = clamp8(g0); e0[2] = clamp8(b0); e0[3] = clamp8(a0)
                        e1[0] = clamp8(r0 + dr); e1[1] = clamp8(g0 + dg); e1[2] = clamp8(b0 + db); e1[3] = clamp8(a0 + da)
                    } else {
                        e0[0] = clamp8((r0 + dr + b0 + db) shr 1)
                        e0[1] = clamp8((g0 + dg + b0 + db) shr 1)
                        e0[2] = clamp8(b0 + db)
                        e0[3] = clamp8(a0 + da)
                        e1[0] = clamp8((r0 + b0) shr 1)
                        e1[1] = clamp8((g0 + b0) shr 1)
                        e1[2] = clamp8(b0)
                        e1[3] = clamp8(a0)
                    }
                }

                // Modes 2, 3, 7, 11, 14 and 15 are HDR only; inside an LDR block they are invalid
                // and the reference decoder draws the error colour.
                else -> {
                    e0[0] = 0xFF; e0[1] = 0; e0[2] = 0xFF; e0[3] = 0xFF
                    e1[0] = 0xFF; e1[1] = 0; e1[2] = 0xFF; e1[3] = 0xFF
                }
            }
        }
    }

    /**
     * Decodes the 8-bit base/offset pair used by modes 5, 9 and 13: the base keeps the top 7 bits
     * of [base] with its sign taken from bit 7 of [delta], the offset is a sign extended 6-bit
     * value. This mirrors `bitTransferSigned(a, b)` of the reference decoder, where the base ends
     * up in `b`.
     */
    private fun transferSigned(base: Int, delta: Int) {
        signedBase = (base shr 1) or (delta and 0x80)
        var d = (delta shr 1) and 0x3F
        if (d and 0x20 != 0) d -= 0x40
        signedDelta = d
    }

    private fun clamp8(value: Int): Int = value.coerceIn(0, 0xFF)

    // ---------------------------------------------------------------- texels

    private fun isHdrEndpointMode(cem: Int): Boolean =
        cem == 2 || cem == 3 || cem == 7 || cem == 11 || cem == 14 || cem == 15

    private fun setTexelColors(partitionCount: Int, ccs: Int, seed: Int) {
        val smallBlock = blockWidth * blockHeight < 31
        val partition = if (partitionCount > 1) AstcCommon.Partition(seed, partitionCount) else null

        for (texelY in 0 until blockHeight) {
            for (texelX in 0 until blockWidth) {
                val texelIndex = texelY * blockWidth + texelX
                val subset = if (partition == null) {
                    0
                } else {
                    partition.at(
                        if (smallBlock) texelX * 2 else texelX,
                        if (smallBlock) texelY * 2 else texelY,
                        0,
                    )
                }
                val weightBase = texelIndex * 2
                if (isHdrEndpointMode(modes[subset])) {
                    scratch[texelIndex] = 0xFFFF00FF.toInt()
                    continue
                }
                val e0 = endpointLow[subset]
                val e1 = endpointHigh[subset]
                val r = AstcCommon.interpolate(e0[0], e1[0], texelWeights[weightBase + if (ccs == 0) 1 else 0], srgb)
                val g = AstcCommon.interpolate(e0[1], e1[1], texelWeights[weightBase + if (ccs == 1) 1 else 0], srgb)
                val b = AstcCommon.interpolate(e0[2], e1[2], texelWeights[weightBase + if (ccs == 2) 1 else 0], srgb)
                val a = AstcCommon.interpolate(e0[3], e1[3], texelWeights[weightBase + if (ccs == 3) 1 else 0], srgb)
                scratch[texelIndex] = DecodedImage.argb(a, r, g, b)
            }
        }
    }

    // ---------------------------------------------------------------- bit access

    private fun bits(offsetLow: Int, offsetHigh: Int): Int =
        AstcCommon.readBits(low, high, offsetLow, offsetHigh - offsetLow + 1)

    private fun bit(index: Int): Boolean = AstcCommon.readBits(low, high, index, 1) != 0

    private fun bitsOf(source: Int, lowBit: Int, highBit: Int): Int =
        (source ushr lowBit) and ((1 shl (highBit - lowBit + 1)) - 1)

    private companion object {
        const val MAX_TEXELS = 12 * 12

        const val MODE_TRIT = 0
        const val MODE_QUINT = 1
        const val MODE_PLAIN = 2

        val ENDPOINT_UNQUANT_C = intArrayOf(204, 113, 93, 54, 44, 26, 22, 13, 11, 6, 5)

        val ENDPOINT_UNQUANT_PATTERN = arrayOf(
            "000000000",
            "000000000",
            "b000b0bb0",
            "b0000bb00",
            "cb000cbcb",
            "cb0000cbc",
            "dcb000dcb",
            "dcb0000dc",
            "edcb000ed",
            "edcb0000e",
            "fedcb000f",
        )

        val WEIGHT_MAP_3 = intArrayOf(0, 32, 63)
        val WEIGHT_MAP_5 = intArrayOf(0, 16, 32, 47, 63)
        val WEIGHT_UNQUANT_C = intArrayOf(50, 28, 23, 13, 11)
    }
}
