package org.cprime.ktxviewer.parse

/**
 * Names for the OpenGL enums stored in KTX1 files. Covers everything the viewer can meet in
 * practice; unknown values are printed in hex.
 */
object GlFormatNames {

    private val INTERNAL = mapOf(
        0x8051 to "RGB8",
        0x8058 to "RGBA8",
        0x8F97 to "RGB8 UI",
        0x8F9B to "RGBA8 UI",
        0x8229 to "R8",
        0x822B to "RG8",
        0x822F to "RG16",
        0x8230 to "RG16F",
        0x8814 to "RGBA32F",
        0x8815 to "RGB32F",
        0x881A to "RGBA16F",
        0x881B to "RGB16F",
        0x8C41 to "SRGB8",
        0x8C43 to "SRGB8_ALPHA8",
        0x8D64 to "ETC1_RGB8",
        0x8D48 to "RGBA8 (PVRTC?)",
        0x9274 to "ETC2_RGB8",
        0x9275 to "SRGB8_ETC2",
        0x9276 to "ETC2_RGB8_PUNCHTHROUGH_ALPHA1",
        0x9277 to "SRGB8_PUNCHTHROUGH_ALPHA1_ETC2",
        0x9278 to "ETC2_RGBA8",
        0x9279 to "SRGB8_ALPHA8_ETC2_EAC",
        0x9270 to "R11_EAC",
        0x9271 to "SIGNED_R11_EAC",
        0x9272 to "RG11_EAC",
        0x9273 to "SIGNED_RG11_EAC",
        0x83F0 to "BC1_RGB",
        0x83F1 to "BC1_RGB (sRGB)",
        0x83F2 to "BC2",
        0x83F3 to "BC2 (sRGB)",
        0x83F4 to "BC3",
        0x83F5 to "BC3 (sRGB)",
        0x8DBB to "BC4",
        0x8DBC to "BC4 (signed)",
        0x8DBD to "BC5",
        0x8DBE to "BC5 (signed)",
        0x8E8C to "BC7",
        0x8E8D to "BC7 (sRGB)",
        0x8E8E to "BC6H (unsigned)",
        0x8E8F to "BC6H (signed)",
        0x8C92 to "ATC_RGB_AMD",
        0x8C93 to "ATC_RGBA_EXPLICIT_ALPHA_AMD",
        0x87EE to "ATC_RGBA_INTERPOLATED_ALPHA_AMD",
        0x8C00 to "PVRTC1_2_RGB",
        0x8C01 to "PVRTC1_2_RGBA",
        0x8C02 to "PVRTC1_4_RGB",
        0x8C03 to "PVRTC1_4_RGBA",
        0x9137 to "PVRTC1_2_RGB (sRGB)",
        0x9138 to "PVRTC1_2_RGBA (sRGB)",
    )

    private val COMPONENT = mapOf(
        0x1903 to "R",
        0x8227 to "RG",
        0x1906 to "A",
        0x1907 to "RGB",
        0x80E0 to "BGR",
        0x1908 to "RGBA",
        0x80E1 to "BGRA",
        0x1909 to "LUMINANCE",
        0x190A to "LUMINANCE_ALPHA",
        0x8D94 to "RED_INTEGER",
        0x8D99 to "RGBA_INTEGER",
    )

    private val TYPES = mapOf(
        0x1400 to "BYTE",
        0x1401 to "UNSIGNED_BYTE",
        0x1402 to "SHORT",
        0x1403 to "UNSIGNED_SHORT",
        0x1404 to "INT",
        0x1405 to "UNSIGNED_INT",
        0x1406 to "FLOAT",
        0x140B to "HALF_FLOAT",
    )

    private val ASTC_NAMES = arrayOf(
        "ASTC 4x4", "ASTC 5x4", "ASTC 5x5", "ASTC 6x5", "ASTC 6x6", "ASTC 8x5", "ASTC 8x6",
        "ASTC 8x8", "ASTC 10x5", "ASTC 10x6", "ASTC 10x8", "ASTC 10x10", "ASTC 12x10", "ASTC 12x12",
    )

    fun internalFormat(value: Int): String? {
        if (value in 0x93B0..0x93BD) return ASTC_NAMES[value - 0x93B0]
        if (value in 0x93D0..0x93DD) return ASTC_NAMES[value - 0x93D0] + " sRGB"
        return INTERNAL[value] ?: when {
            value == 0x1903 || value == 0x1907 || value == 0x1908 -> null
            else -> null
        }
    }

    fun componentFormat(value: Int): String = COMPONENT[value] ?: "0x%04X".format(value)

    fun typeName(value: Int): String = TYPES[value] ?: "0x%04X".format(value)

    fun isSrgb(internalFormat: Int): Boolean {
        if (internalFormat in 0x93D0..0x93DD) return true
        return internalFormat in setOf(
            0x8C41, 0x8C43, 0x8C42, 0x8C44, 0x8C45, 0x8C46, 0x8C47,
            0x9275, 0x9277, 0x9279, 0x83F1, 0x83F3, 0x83F5, 0x8E8D,
            0x9137, 0x9138, 0x9139, 0x913A,
        )
    }
}
