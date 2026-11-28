package org.cprime.ktxviewer.decode

import org.cprime.ktxviewer.parse.Channel
import org.cprime.ktxviewer.parse.ComponentKind
import org.cprime.ktxviewer.parse.UncompressedLayout

/**
 * Uncompressed texels: 8/16/32-bit unsigned normalized, signed normalized and float components in
 * the order described by [UncompressedLayout].
 *
 * The viewer shows the samples as they are stored. sRGB textures already contain sRGB-encoded
 * values, so they are passed through unchanged; no gamma conversion is applied anywhere.
 */
internal object UncompressedDecoder {

    fun decode(
        data: ByteArray,
        layout: UncompressedLayout,
        width: Int,
        height: Int,
        rowStride: Int,
        out: IntArray,
    ) {
        val components = layout.components
        val texelBytes = layout.bytesPerPixel
        val stride = if (rowStride > 0) rowStride else width * texelBytes
        val values = IntArray(4)

        var offset = 0
        var index = 0
        for (y in 0 until height) {
            offset = y * stride
            for (x in 0 until width) {
                values[0] = 0
                values[1] = 0
                values[2] = 0
                values[3] = 255
                var componentOffset = offset
                for (component in components) {
                    val value = readComponent(data, componentOffset, component.bits, component.kind)
                    values[channelIndex(component.channel)] = value
                    componentOffset += component.bits / 8
                }
                val r = values[0]
                val g = values[1]
                val b = values[2]
                val a = values[3]
                out[index++] = DecodedImage.argb(a, r, g, b)
                offset += texelBytes
            }
        }
    }

    private fun channelIndex(channel: Channel): Int = when (channel) {
        Channel.R -> 0
        Channel.G -> 1
        Channel.B -> 2
        Channel.A -> 3
    }

    private fun readComponent(data: ByteArray, offset: Int, bits: Int, kind: ComponentKind): Int =
        when (bits) {
            8 -> when (kind) {
                ComponentKind.UNORM -> data[offset].toInt() and 0xFF
                ComponentKind.SNORM -> snorm8(data[offset].toInt())
                ComponentKind.FLOAT -> data[offset].toInt() and 0xFF
            }

            16 -> when (kind) {
                ComponentKind.UNORM -> unorm16(u16(data, offset))
                ComponentKind.SNORM -> snorm16(u16(data, offset).toShort().toInt())
                ComponentKind.FLOAT -> floatToByte(halfToFloat(u16(data, offset)))
            }

            else -> when (kind) {
                ComponentKind.FLOAT -> floatToByte(
                    Float.fromBits(
                        (data[offset].toInt() and 0xFF) or
                            ((data[offset + 1].toInt() and 0xFF) shl 8) or
                            ((data[offset + 2].toInt() and 0xFF) shl 16) or
                            ((data[offset + 3].toInt() and 0xFF) shl 24),
                    ),
                )
                ComponentKind.UNORM -> unorm32(
                    ((data[offset].toLong() and 0xFF) or
                        ((data[offset + 1].toLong() and 0xFF) shl 8) or
                        ((data[offset + 2].toLong() and 0xFF) shl 16) or
                        ((data[offset + 3].toLong() and 0xFF) shl 24)),
                )
                ComponentKind.SNORM -> snorm32(
                    ((data[offset].toInt() and 0xFF) or
                        ((data[offset + 1].toInt() and 0xFF) shl 8) or
                        ((data[offset + 2].toInt() and 0xFF) shl 16) or
                        ((data[offset + 3].toInt() and 0xFF) shl 24)),
                )
            }
        }

    private fun u16(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

    private fun unorm16(value: Int): Int = (value * 255 + 32767) / 65535

    private fun unorm32(value: Long): Int = ((value * 255 + 2147483647L) / 4294967295L).toInt()

    private fun snorm8(value: Int): Int {
        val signed = value.toByte().toInt()
        return if (signed <= 0) 0 else (signed * 255 + 63) / 127
    }

    private fun snorm16(value: Int): Int = if (value <= 0) 0 else (value * 255 + 16383) / 32767

    private fun snorm32(value: Int): Int = if (value <= 0) 0 else ((value.toLong() * 255 + 1073741823L) / 2147483647L).toInt()

    private fun floatToByte(value: Float): Int {
        if (value.isNaN()) return 0
        val scaled = value * 255f + 0.5f
        return when {
            scaled <= 0f -> 0
            scaled >= 255f -> 255
            else -> scaled.toInt()
        }
    }

    /** IEEE 754 binary16 to binary32, needed for `R16G16B16A16_SFLOAT` textures. */
    private fun halfToFloat(bits: Int): Float {
        val sign = (bits ushr 15) and 1
        val exponent = (bits ushr 10) and 0x1F
        val mantissa = bits and 0x3FF
        val value = when {
            exponent == 0 -> if (mantissa == 0) 0f else mantissa * 2f.pow(-24)
            exponent == 0x1F -> if (mantissa == 0) Float.POSITIVE_INFINITY else Float.NaN
            else -> (1024 + mantissa) * 2f.pow(exponent - 25)
        }
        return if (sign == 1) -value else value
    }

    private fun Float.pow(exponent: Int): Float = Math.pow(toDouble(), exponent.toDouble()).toFloat()
}
