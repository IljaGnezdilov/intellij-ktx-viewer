package org.cprime.ktxviewer.parse

/**
 * The Khronos Data Format Descriptor of a KTX2 file.
 *
 * The descriptor is a sequence of 32-bit words; the fields used by the viewer are the color model
 * (which tells UASTC/ETC1S/ASTC apart when `vkFormat` is 0), the transfer function (sRGB or
 * linear) and the texel block dimensions.
 */
class Dfd(
    val colorModel: Int,
    val colorPrimaries: Int,
    val transferFunction: Int,
    val flags: Int,
    val blockDimension: IntArray,
    val bytesPlane: IntArray,
) {
    val isSrgb: Boolean get() = transferFunction == TRANSFER_SRGB

    fun blockDimension(index: Int): Int =
        if (index in blockDimension.indices) blockDimension[index] else 1

    companion object {
        const val MODEL_UNSPECIFIED = 0
        const val MODEL_ASTC = 162
        const val MODEL_ETC1S = 163
        const val MODEL_UASTC = 166
        const val MODEL_UASTC_HDR_4X4 = 167
        const val MODEL_UASTC_HDR_6X6 = 168

        const val TRANSFER_SRGB = 2

        fun parse(bytes: ByteArray, offset: Int, length: Int): Dfd? {
            if (offset <= 0 || length < 16 || offset + 16 > bytes.size) return null
            val modelPrimariesTransferFlags = readU32(bytes, offset + 12)
            val dimWord = readU32(bytes, offset + 16)
            val planeWord0 = if (length >= 24) readU32(bytes, offset + 20) else 0
            val planeWord1 = if (length >= 28) readU32(bytes, offset + 24) else 0
            val dims = IntArray(4) { i ->
                (((dimWord ushr (i * 8)) and 0xFF) + 1).coerceAtLeast(1)
            }
            val planes = IntArray(8) { i ->
                val word = if (i < 4) planeWord0 else planeWord1
                (word ushr ((i % 4) * 8)) and 0xFF
            }
            return Dfd(
                colorModel = modelPrimariesTransferFlags and 0xFF,
                colorPrimaries = (modelPrimariesTransferFlags ushr 8) and 0xFF,
                transferFunction = (modelPrimariesTransferFlags ushr 16) and 0xFF,
                flags = (modelPrimariesTransferFlags ushr 24) and 0xFF,
                blockDimension = dims,
                bytesPlane = planes,
            )
        }

        private fun readU32(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }
}

/** One key/value pair from the KTX key/value data block. */
data class KvdEntry(val key: String, val value: String) {

    override fun toString(): String = if (value.isEmpty()) key else "$key = $value"
}

/** Parses the key/value data block shared by KTX1 and KTX2. */
object Kvd {

    fun parse(bytes: ByteArray, offset: Int, length: Int, bigEndian: Boolean = false): List<KvdEntry> {
        if (offset <= 0 || length <= 0 || offset + length > bytes.size) return emptyList()
        val entries = mutableListOf<KvdEntry>()
        var pos = offset
        val end = offset + length
        while (pos + 4 <= end) {
            val size = readU32(bytes, pos, bigEndian)
            pos += 4
            if (size <= 0 || pos + size > end) break
            val keyEnd = findZero(bytes, pos, pos + size)
            val key = String(bytes, pos, keyEnd - pos, Charsets.UTF_8)
            val valueStart = (keyEnd + 1).coerceAtMost(pos + size)
            val valueEnd = findZero(bytes, valueStart, pos + size)
            val value = String(bytes, valueStart, valueEnd - valueStart, Charsets.UTF_8)
            if (key.isNotEmpty()) entries += KvdEntry(key, value)
            pos += align4(size)
        }
        return entries
    }

    private fun findZero(bytes: ByteArray, from: Int, to: Int): Int {
        var i = from
        while (i < to && bytes[i].toInt() != 0) i++
        return i
    }

    private fun align4(value: Int): Int = (value + 3) and 3.inv()

    private fun readU32(bytes: ByteArray, offset: Int, bigEndian: Boolean): Int {
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        return if (bigEndian) {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        } else {
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }
    }
}
