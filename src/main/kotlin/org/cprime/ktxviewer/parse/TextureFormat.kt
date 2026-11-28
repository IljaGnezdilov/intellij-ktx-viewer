package org.cprime.ktxviewer.parse

/** Family of the texel data inside a KTX container. */
enum class Codec {
    UNCOMPRESSED,
    ASTC,
    UASTC,
    ETC1,
    ETC2,
    BC1,
    BC2,
    BC3,
    BC4,
    BC5,
    BC6H,
    BC7,
    PVRTC,
    ETC1S,
    UASTC_HDR,
    UNKNOWN,
}

/** Color channel of an uncompressed texel. */
enum class Channel { R, G, B, A }

enum class ComponentKind { UNORM, SNORM, FLOAT }

/** One channel of an uncompressed texel, in memory order. */
data class ComponentSpec(val channel: Channel, val bits: Int, val kind: ComponentKind)

/** Memory layout of an uncompressed texel: components in the order they appear. */
data class UncompressedLayout(val components: List<ComponentSpec>) {

    val bytesPerPixel: Int get() = components.sumOf { it.bits } / 8

    val isSupported: Boolean get() = components.all { it.bits == 8 || it.bits == 16 || it.bits == 32 }
}

/**
 * Everything needed to decode a texture: the codec, its block geometry and, for uncompressed
 * formats, the channel layout.
 */
data class TextureFormat(
    val name: String,
    val codec: Codec,
    val blockWidth: Int = 1,
    val blockHeight: Int = 1,
    val blockDepth: Int = 1,
    val blockBytes: Int = 0,
    val srgb: Boolean = false,
    /** ETC2 RGB with punch-through alpha (only one bit of alpha, no EAC block). */
    val punchThroughAlpha: Boolean = false,
    val layout: UncompressedLayout? = null,
    val vkFormat: Int = 0,
    val glInternalFormat: Int = 0,
) {
    val isCompressed: Boolean get() = codec != Codec.UNCOMPRESSED

    /** Bytes of one fully covered texel block (compressed) or one pixel (uncompressed). */
    val texelBytes: Int get() = if (isCompressed) blockBytes else (layout?.bytesPerPixel ?: 0)

    val isDecodable: Boolean
        get() = when (codec) {
            Codec.ASTC, Codec.UASTC, Codec.ETC1, Codec.ETC2 -> true
            Codec.UNCOMPRESSED -> layout?.isSupported == true
            else -> false
        }
}

/** ASTC footprint per block index, matching the VkFormat ASTC order. */
private val ASTC_BLOCKS = arrayOf(
    4 to 4, 5 to 4, 5 to 5, 6 to 5, 6 to 6, 8 to 5, 8 to 6,
    8 to 8, 10 to 5, 10 to 6, 10 to 8, 10 to 10, 12 to 10, 12 to 12,
)

private fun comp(channel: Channel, bits: Int, kind: ComponentKind = ComponentKind.UNORM) =
    ComponentSpec(channel, bits, kind)

private fun astc(index: Int, srgb: Boolean, vk: Int): TextureFormat {
    val (w, h) = ASTC_BLOCKS[index]
    return TextureFormat(
        name = "ASTC $w×$h",
        codec = Codec.ASTC,
        blockWidth = w,
        blockHeight = h,
        blockBytes = 16,
        srgb = srgb,
        vkFormat = vk,
    )
}

private fun etc2(rgba: Boolean, punchThroughAlpha: Boolean, srgb: Boolean, vk: Int): TextureFormat =
    TextureFormat(
        name = if (rgba) "ETC2 RGBA" else "ETC2 RGB",
        codec = Codec.ETC2,
        blockWidth = 4,
        blockHeight = 4,
        blockBytes = if (rgba) 16 else 8,
        srgb = srgb,
        punchThroughAlpha = punchThroughAlpha,
        vkFormat = vk,
    )

/**
 * Maps container format identifiers to [TextureFormat].
 *
 * KTX2 stores a Vulkan format, KTX1 the OpenGL internal format plus the client format/type pair.
 * KTX2 files produced by Basis Universal use `vkFormat = 0` and describe the payload in the data
 * format descriptor, so the DFD is consulted as a fallback.
 */
object FormatTable {

    fun fromVk(vk: Int, dfd: Dfd?): TextureFormat {
        if (vk == 0) return fromDfdOnly(dfd)

        // ASTC: 157..184, alternating UNORM/SRGB, 14 block sizes.
        if (vk in 157..184) {
            val index = (vk - 157) / 2
            return astc(index, (vk - 157) % 2 == 1, vk)
        }

        when (vk) {
            131 -> return bc("BC1 RGB", 8, Codec.BC1, false, vk)
            132 -> return bc("BC1 RGB", 8, Codec.BC1, true, vk)
            133 -> return bc("BC1 RGBA", 8, Codec.BC1, false, vk)
            134 -> return bc("BC1 RGBA", 8, Codec.BC1, true, vk)
            135 -> return bc("BC2", 16, Codec.BC2, false, vk)
            136 -> return bc("BC2", 16, Codec.BC2, true, vk)
            137 -> return bc("BC3", 16, Codec.BC3, false, vk)
            138 -> return bc("BC3", 16, Codec.BC3, true, vk)
            139 -> return bc("BC4", 8, Codec.BC4, false, vk)
            140 -> return bc("BC4", 8, Codec.BC4, false, vk)
            141 -> return bc("BC5", 16, Codec.BC5, false, vk)
            142 -> return bc("BC5", 16, Codec.BC5, false, vk)
            143 -> return bc("BC6H", 16, Codec.BC6H, false, vk)
            144 -> return bc("BC6H", 16, Codec.BC6H, false, vk)
            145 -> return bc("BC7", 16, Codec.BC7, false, vk)
            146 -> return bc("BC7", 16, Codec.BC7, true, vk)
            147 -> return etc2(false, false, false, vk)
            148 -> return etc2(false, false, true, vk)
            149 -> return etc2(false, true, false, vk)
            150 -> return etc2(false, true, true, vk)
            151 -> return etc2(true, false, false, vk)
            152 -> return etc2(true, false, true, vk)
        }

        return uncompressedVk(vk)
    }

    private fun bc(
        name: String,
        blockBytes: Int,
        codec: Codec,
        srgb: Boolean,
        vk: Int,
    ) = TextureFormat(
        name = name,
        codec = codec,
        blockWidth = 4,
        blockHeight = 4,
        blockBytes = blockBytes,
        srgb = srgb,
        vkFormat = vk,
    )

    private fun fromDfdOnly(dfd: Dfd?): TextureFormat {
        val model = dfd?.colorModel ?: -1
        val bw = (dfd?.blockDimension?.getOrNull(0) ?: 4)
        val bh = (dfd?.blockDimension?.getOrNull(1) ?: 4)
        val srgb = dfd?.transferFunction == Dfd.TRANSFER_SRGB
        return when (model) {
            Dfd.MODEL_UASTC -> TextureFormat(
                name = "UASTC $bw×$bh",
                codec = Codec.UASTC,
                blockWidth = 4,
                blockHeight = 4,
                blockBytes = 16,
                srgb = srgb,
            )

            Dfd.MODEL_ETC1S -> TextureFormat(
                name = "ETC1S (Basis)",
                codec = Codec.ETC1S,
                blockWidth = 4,
                blockHeight = 4,
                blockBytes = 8,
                srgb = srgb,
            )

            Dfd.MODEL_UASTC_HDR_4X4, Dfd.MODEL_UASTC_HDR_6X6 -> TextureFormat(
                name = "UASTC HDR $bw×$bh",
                codec = Codec.UASTC_HDR,
                blockWidth = bw.coerceAtLeast(1),
                blockHeight = bh.coerceAtLeast(1),
                blockBytes = 16,
                srgb = srgb,
            )

            Dfd.MODEL_ASTC -> TextureFormat(
                name = "ASTC $bw×$bh",
                codec = Codec.ASTC,
                blockWidth = bw.coerceAtLeast(1),
                blockHeight = bh.coerceAtLeast(1),
                blockBytes = 16,
                srgb = srgb,
            )

            else -> TextureFormat(
                name = if (model >= 0) "Unknown DFD model $model" else "Unknown format",
                codec = Codec.UNKNOWN,
            )
        }
    }

    private fun uncompressedVk(vk: Int): TextureFormat {
        data class V(val name: String, val layout: UncompressedLayout?, val codec: Codec = Codec.UNCOMPRESSED)

        fun u8(vararg order: Pair<Channel, Int>) = UncompressedLayout(
            order.map { (ch, bits) -> comp(ch, bits) },
        )

        fun f16(vararg order: Pair<Channel, Int>) = UncompressedLayout(
            order.map { (ch, bits) -> comp(ch, bits, ComponentKind.FLOAT) },
        )

        fun s16(vararg order: Pair<Channel, Int>) = UncompressedLayout(
            order.map { (ch, bits) -> comp(ch, bits, ComponentKind.SNORM) },
        )

        val r = Channel.R
        val g = Channel.G
        val b = Channel.B
        val a = Channel.A
        val format = when (vk) {
            9 -> V("R8 UNORM", u8(r to 8))
            10 -> V("R8 SNORM", UncompressedLayout(listOf(comp(r, 8, ComponentKind.SNORM))))
            13 -> V("R8 SRGB", u8(r to 8), Codec.UNCOMPRESSED)
            16 -> V("R8G8 UNORM", u8(r to 8, g to 8))
            17 -> V("R8G8 SNORM", UncompressedLayout(listOf(comp(r, 8, ComponentKind.SNORM), comp(g, 8, ComponentKind.SNORM))))
            20 -> V("R8G8 SRGB", u8(r to 8, g to 8))
            23 -> V("RGB8 UNORM", u8(r to 8, g to 8, b to 8))
            24 -> V("RGB8 SNORM", UncompressedLayout(listOf(comp(r, 8, ComponentKind.SNORM), comp(g, 8, ComponentKind.SNORM), comp(b, 8, ComponentKind.SNORM))))
            27 -> V("RGB8 SRGB", u8(r to 8, g to 8, b to 8))
            30 -> V("BGR8 UNORM", u8(b to 8, g to 8, r to 8))
            37 -> V("RGBA8 UNORM", u8(r to 8, g to 8, b to 8, a to 8))
            38 -> V("RGBA8 SNORM", UncompressedLayout(listOf(comp(r, 8, ComponentKind.SNORM), comp(g, 8, ComponentKind.SNORM), comp(b, 8, ComponentKind.SNORM), comp(a, 8, ComponentKind.SNORM))))
            43 -> V("RGBA8 SRGB", u8(r to 8, g to 8, b to 8, a to 8))
            44 -> V("BGRA8 UNORM", u8(b to 8, g to 8, r to 8, a to 8))
            50 -> V("BGRA8 SRGB", u8(b to 8, g to 8, r to 8, a to 8))
            51 -> V("ABGR8 UNORM", u8(a to 8, b to 8, g to 8, r to 8))
            52 -> V("ABGR8 SNORM", UncompressedLayout(listOf(comp(a, 8, ComponentKind.SNORM), comp(b, 8, ComponentKind.SNORM), comp(g, 8, ComponentKind.SNORM), comp(r, 8, ComponentKind.SNORM))))
            57 -> V("ABGR8 SRGB", u8(a to 8, b to 8, g to 8, r to 8))
            70 -> V("R16 UNORM", UncompressedLayout(listOf(comp(r, 16))))
            76 -> V("R16 SFLOAT", f16(r to 16))
            77 -> V("R16G16 UNORM", UncompressedLayout(listOf(comp(r, 16), comp(g, 16))))
            78 -> V("R16G16 SNORM", s16(r to 16, g to 16))
            83 -> V("R16G16 SFLOAT", f16(r to 16, g to 16))
            84 -> V("RGB16 UNORM", UncompressedLayout(listOf(comp(r, 16), comp(g, 16), comp(b, 16))))
            85 -> V("RGB16 SNORM", s16(r to 16, g to 16, b to 16))
            90 -> V("RGB16 SFLOAT", f16(r to 16, g to 16, b to 16))
            91 -> V("RGBA16 UNORM", UncompressedLayout(listOf(comp(r, 16), comp(g, 16), comp(b, 16), comp(a, 16))))
            92 -> V("RGBA16 SNORM", s16(r to 16, g to 16, b to 16, a to 16))
            97 -> V("RGBA16 SFLOAT", f16(r to 16, g to 16, b to 16, a to 16))
            98 -> V("R32 UINT", null)
            100 -> V("R32 SFLOAT", UncompressedLayout(listOf(comp(r, 32, ComponentKind.FLOAT))))
            103 -> V("R32G32 SFLOAT", UncompressedLayout(listOf(comp(r, 32, ComponentKind.FLOAT), comp(g, 32, ComponentKind.FLOAT))))
            106 -> V("RGB32 SFLOAT", UncompressedLayout(listOf(comp(r, 32, ComponentKind.FLOAT), comp(g, 32, ComponentKind.FLOAT), comp(b, 32, ComponentKind.FLOAT))))
            109 -> V("RGBA32 SFLOAT", UncompressedLayout(listOf(comp(r, 32, ComponentKind.FLOAT), comp(g, 32, ComponentKind.FLOAT), comp(b, 32, ComponentKind.FLOAT), comp(a, 32, ComponentKind.FLOAT))))
            0 -> V("Undefined", null)
            else -> V(VkFormatNames.name(vk), null)
        }
        return TextureFormat(
            name = format.name,
            codec = format.codec,
            blockBytes = 0,
            srgb = vkFormatIsSrgb(vk),
            layout = format.layout,
            vkFormat = vk,
        )
    }

    private fun vkFormatIsSrgb(vk: Int): Boolean =
        vk in 13..15 || vk in 19..21 || vk in 26..28 || vk in 42..43 ||
            vk in 49..50 || vk in 56..57 || (vk in 158..184 step 2)

    /** GL internal formats, see the KTX1 specification and glcorearb.h. */
    fun fromGl(glInternalFormat: Int, glFormat: Int, glType: Int): TextureFormat {
        // ASTC: 0x93B0..0x93BD (UNORM) and 0x93D0..0x93DD (sRGB), 14 footprints in order.
        if (glInternalFormat in 0x93B0..0x93BD) {
            return astc(glInternalFormat - 0x93B0, false, 0)
        }
        if (glInternalFormat in 0x93D0..0x93DD) {
            return astc(glInternalFormat - 0x93D0, true, 0)
        }

        when (glInternalFormat) {
            0x8D64 -> return TextureFormat("ETC1 RGB", Codec.ETC1, 4, 4, 1, 8)
                .copy(glInternalFormat = glInternalFormat)
            0x9274 -> return etc2(false, false, false, 0)
                .copy(glInternalFormat = glInternalFormat, vkFormat = 0)
            0x9275 -> return etc2(false, false, true, 0)
                .copy(glInternalFormat = glInternalFormat, vkFormat = 0)
            0x9276 -> return etc2(false, true, false, 0)
                .copy(glInternalFormat = glInternalFormat, vkFormat = 0)
            0x9277 -> return etc2(false, true, true, 0)
                .copy(glInternalFormat = glInternalFormat, vkFormat = 0)
            0x9278 -> return etc2(true, false, false, 0)
                .copy(glInternalFormat = glInternalFormat, vkFormat = 0)
            0x9279 -> return etc2(true, false, true, 0)
                .copy(glInternalFormat = glInternalFormat, vkFormat = 0)
            0x83F0 -> return bc("BC1 RGB", 8, Codec.BC1, false, 0).copy(glInternalFormat = glInternalFormat)
            0x83F1 -> return bc("BC1 RGB", 8, Codec.BC1, true, 0).copy(glInternalFormat = glInternalFormat)
            0x83F2 -> return bc("BC2", 16, Codec.BC2, false, 0).copy(glInternalFormat = glInternalFormat)
            0x83F3 -> return bc("BC2", 16, Codec.BC2, true, 0).copy(glInternalFormat = glInternalFormat)
            0x83F4 -> return bc("BC3", 16, Codec.BC3, false, 0).copy(glInternalFormat = glInternalFormat)
            0x83F5 -> return bc("BC3", 16, Codec.BC3, true, 0).copy(glInternalFormat = glInternalFormat)
            0x8DBB -> return bc("BC4", 8, Codec.BC4, false, 0).copy(glInternalFormat = glInternalFormat)
            0x8DBD -> return bc("BC5", 16, Codec.BC5, false, 0).copy(glInternalFormat = glInternalFormat)
            0x8E8C -> return bc("BC7", 16, Codec.BC7, false, 0).copy(glInternalFormat = glInternalFormat)
            0x8E8D -> return bc("BC7", 16, Codec.BC7, true, 0).copy(glInternalFormat = glInternalFormat)
        }

        // Uncompressed: layout comes from the client format and type pairs.
        val layout = glLayout(glFormat, glType)
        return TextureFormat(
            name = GlFormatNames.internalFormat(glInternalFormat) ?: GlFormatNames.componentFormat(glFormat),
            codec = Codec.UNCOMPRESSED,
            srgb = GlFormatNames.isSrgb(glInternalFormat),
            layout = layout,
            glInternalFormat = glInternalFormat,
        )
    }

    private fun glLayout(glFormat: Int, glType: Int): UncompressedLayout? {
        val bits = when (glType) {
            0x1401, 0x1400 -> 8   // UNSIGNED_BYTE, BYTE
            0x1403, 0x1402 -> 16  // UNSIGNED_SHORT, SHORT
            0x1405, 0x1404 -> 32  // UNSIGNED_INT, INT
            0x140B -> 16          // HALF_FLOAT
            0x1406 -> 32          // FLOAT
            else -> return null
        }
        val kind = when (glType) {
            0x1400, 0x1402, 0x1404 -> ComponentKind.SNORM
            0x140B, 0x1406 -> ComponentKind.FLOAT
            else -> ComponentKind.UNORM
        }
        fun spec(channel: Channel) = ComponentSpec(channel, bits, kind)
        return when (glFormat) {
            0x1903 -> UncompressedLayout(listOf(spec(Channel.R)))                  // GL_RED
            0x8227 -> UncompressedLayout(listOf(spec(Channel.R), spec(Channel.G))) // GL_RG
            0x1907 -> UncompressedLayout(listOf(spec(Channel.R), spec(Channel.G), spec(Channel.B)))
            0x80E0 -> UncompressedLayout(listOf(spec(Channel.B), spec(Channel.G), spec(Channel.R)))
            0x1908 -> UncompressedLayout(listOf(spec(Channel.R), spec(Channel.G), spec(Channel.B), spec(Channel.A)))
            0x80E1 -> UncompressedLayout(listOf(spec(Channel.B), spec(Channel.G), spec(Channel.R), spec(Channel.A)))
            0x1909 -> UncompressedLayout(listOf(spec(Channel.R), spec(Channel.G), spec(Channel.B))) // GL_LUMINANCE
            0x190A -> UncompressedLayout(listOf(spec(Channel.R), spec(Channel.G), spec(Channel.B), spec(Channel.A))) // LUMINANCE_ALPHA
            0x1906 -> UncompressedLayout(listOf(spec(Channel.A)))
            else -> null
        }
    }
}
