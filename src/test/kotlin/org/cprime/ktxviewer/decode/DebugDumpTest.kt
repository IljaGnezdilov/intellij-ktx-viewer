package org.cprime.ktxviewer.decode

import org.cprime.ktxviewer.parse.KtxReader
import org.junit.jupiter.api.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Development helper: dumps a decoded texture as PNG (`-Dktx.dump=<file.ktx>`) and compares it
 * with the raw RGBA output of an independent decoder (`-Dktx.file=<file.ktx>
 * -Dktx.oracle=<prefix>` where the prefix belongs to `<prefix>.rgba`/`<prefix>.json`).
 *
 * Not meant for CI; it has no samples in the repository and does nothing without the properties.
 */
class DebugDumpTest {

    @Test
    fun dump() {
        val path = System.getProperty("ktx.dump") ?: return
        val file = File(path)
        val texture = KtxReader.parse(file.readBytes())
        val image = TextureDecoder.decode(texture, 0)
        val out = File(System.getProperty("java.io.tmpdir"), file.nameWithoutExtension + "-decoded.png")
        ImageIO.write(image.toBufferedImage(), "png", out)
        val alphaOut = File(System.getProperty("java.io.tmpdir"), file.nameWithoutExtension + "-alpha.png")
        ImageIO.write(
            org.cprime.ktxviewer.ui.ChannelRender.render(
                image.pixels,
                image.width,
                image.height,
                org.cprime.ktxviewer.ui.ChannelView.ALPHA,
            ),
            "png",
            alphaOut,
        )
        System.err.println("format=${texture.info.format} size=${image.width}x${image.height} -> $out")
        System.err.println(
            "pixels: " + (0 until minOf(6, image.pixels.size)).joinToString(" ") {
                "%08X".format(image.pixels[it])
            },
        )
    }

    @Test
    fun compareEtcOracle() {
        val prefix = System.getProperty("ktx.etc") ?: return
        val spec = File("$prefix.json").readText()
        val width = Regex("\"width\":(\\d+)").find(spec)?.groupValues?.get(1)?.toInt() ?: return
        val height = Regex("\"height\":(\\d+)").find(spec)?.groupValues?.get(1)?.toInt() ?: return
        val mode = Regex("\"mode\":\"(\\w+)\"").find(spec)?.groupValues?.get(1) ?: return
        val blockBytes = Regex("\"blockBytes\":(\\d+)").find(spec)?.groupValues?.get(1)?.toInt() ?: 8
        val data = File("$prefix.bin").readBytes()
        val raw = File("$prefix.rgba").readBytes()

        val decoder = when (mode) {
            "etc1" -> EtcDecoder(8, etc2 = false, punchThroughAlpha = false)
            "etc2" -> EtcDecoder(8, etc2 = true, punchThroughAlpha = false)
            "etc2a1" -> EtcDecoder(8, etc2 = true, punchThroughAlpha = true)
            else -> EtcDecoder(16, etc2 = true, punchThroughAlpha = false)
        }
        val pixels = IntArray(width * height)
        val blocksX = width / 4
        val blocksY = height / 4
        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                decoder.decodeBlock(data, (by * blocksX + bx) * blockBytes, pixels, by * 4 * width + bx * 4, width, 4, 4)
            }
        }

        var bad = 0
        var worst = 0
        val badBlocks = IntArray(blocksX * blocksY)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val o = i * 4
                val expected = DecodedImage.argb(raw[o + 3].toInt(), raw[o].toInt(), raw[o + 1].toInt(), raw[o + 2].toInt())
                val actual = pixels[i]
                var diff = 0
                for (shift in intArrayOf(24, 16, 8, 0)) {
                    diff = maxOf(diff, kotlin.math.abs(((actual ushr shift) and 0xFF) - ((expected ushr shift) and 0xFF)))
                }
                if (diff > 0) {
                    bad++
                    badBlocks[(y / 4) * blocksX + (x / 4)]++
                }
                worst = maxOf(worst, diff)
            }
        }
        System.err.println("etc $mode: $bad/${width * height} pixels differ, worst=$worst")
        // Random blocks are often invalid (ETC1 differential with out-of-range bases) or use the
        // other decoder's block layout (ETC2 RGBA), so this is a report, not an assertion: look at
        // it while working on the decoder, and rely on EtcFixtureTest for the regression gate.
        val firstBadBlock = badBlocks.indexOfFirst { it > 0 }
        if (firstBadBlock >= 0) {
            val bx = firstBadBlock % blocksX
            val by = firstBadBlock / blocksX
            System.err.println(
                "  first bad block ($bx,$by) bytes=" +
                    (0 until blockBytes).joinToString("") {
                        "%02X".format(data[firstBadBlock * blockBytes + it])
                    },
            )
            for (y in by * 4 until by * 4 + 4) {
                for (x in bx * 4 until bx * 4 + 4) {
                    val i = y * width + x
                    val o = i * 4
                    val expected = DecodedImage.argb(raw[o + 3].toInt(), raw[o].toInt(), raw[o + 1].toInt(), raw[o + 2].toInt())
                    if (pixels[i] != expected) {
                        System.err.println("   ($x,$y) %08X vs %08X".format(pixels[i], expected))
                    }
                }
            }
        }
    }

    @Test
    fun compareWithOracle() {
        val path = System.getProperty("ktx.file") ?: return
        val prefix = System.getProperty("ktx.oracle") ?: return
        val file = File(path)
        val texture = KtxReader.parse(file.readBytes())
        val baseLevel = texture.info.levels[0]
        val width = baseLevel.width
        val height = baseLevel.height
        val raw = File("$prefix.rgba").readBytes()
        assertTrue(raw.size == width * height * 4, "oracle size ${raw.size}")

        val oracle = IntArray(width * height)
        for (i in oracle.indices) {
            val r = raw[i * 4].toInt() and 0xFF
            val g = raw[i * 4 + 1].toInt() and 0xFF
            val b = raw[i * 4 + 2].toInt() and 0xFF
            val a = raw[i * 4 + 3].toInt() and 0xFF
            oracle[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        val decoded = try {
            TextureDecoder.decode(texture, 0)
        } catch (e: Exception) {
            System.err.println("decode threw: $e")
            reportBlocksByMode(texture, IntArray(width * height), oracle, width, height)
            throw e
        }

        val reference = ImageIO.read(File(file.parentFile, file.nameWithoutExtension + ".png"))
        if (reference != null) {
            System.err.println("png ${reference.width}x${reference.height} type=${reference.type}")
            if (reference.width == width && reference.height == height) {
                val ref = reference.getRGB(0, 0, width, height, null, 0, width)
                for (ch in 0 until 4) {
                    val shift = 24 - ch * 8
                    var sumA = 0.0
                    var sumE = 0.0
                    var big = 0
                    var maxDiff = 0
                    for (i in oracle.indices) {
                        val a = (decoded.pixels[i] ushr shift) and 0xFF
                        val e = (ref[i] ushr shift) and 0xFF
                        sumA += a
                        sumE += e
                        val d = kotlin.math.abs(a - e)
                        if (d > 8) big++
                        maxDiff = maxOf(maxDiff, d)
                    }
                    System.err.println(
                        "ch$ch decoded=%.2f png=%.2f big=%d maxDiff=%d".format(
                            sumA / oracle.size,
                            sumE / oracle.size,
                            big,
                            maxDiff,
                        ),
                    )
                }
            }
        }
        val blockWidth = texture.info.format.blockWidth
        val blockHeight = texture.info.format.blockHeight
        var bad = 0
        var worst = 0
        val blockErrors = HashMap<Int, Int>()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val a = decoded.pixels[i]
                val e = oracle[i]
                var diff = 0
                for (shift in intArrayOf(24, 16, 8, 0)) {
                    diff = maxOf(diff, kotlin.math.abs(((a ushr shift) and 0xFF) - ((e ushr shift) and 0xFF)))
                }
                if (diff > 0) bad++
                worst = maxOf(worst, diff)
                if (diff > 1) {
                    val block = (y / blockHeight) * 1000 + (x / blockWidth)
                    blockErrors[block] = (blockErrors[block] ?: 0) + 1
                }
            }
        }
        val blockCount = ((width + blockWidth - 1) / blockWidth) * ((height + blockHeight - 1) / blockHeight)
        System.err.println(
            "pixels=$bad/${width * height} worstDiff=$worst blocksWithErrors=${blockErrors.size}/$blockCount",
        )
        blockErrors.entries.sortedByDescending { it.value }.take(10).forEach { (key, count) ->
            System.err.println("  block col=${key % 1000} row=${key / 1000} badTexels=$count")
        }
        val first = (0 until width * height).firstOrNull { decoded.pixels[it] != oracle[it] }
        if (first != null) {
            System.err.println(
                "first diff at (${first % width},${first / width}): " +
                    "%08X vs %08X".format(decoded.pixels[first], oracle[first]),
            )
        }

        reportBlocksByMode(texture, decoded.pixels, oracle, width, height)
    }

    /** Decodes every block on its own and prints the block mode of the ones that differ. */
    private fun reportBlocksByMode(
        texture: org.cprime.ktxviewer.parse.KtxTexture,
        pixels: IntArray,
        oracle: IntArray,
        width: Int,
        height: Int,
    ) {
        val format = texture.info.format
        val decoder = AstcDecoder(format.blockWidth, format.blockHeight, format.srgb)
        decoder.diagnostics = true
        val data = texture.readImage(0, 0, 0, 0)
        val blocksX = (width + format.blockWidth - 1) / format.blockWidth
        val blocksY = (height + format.blockHeight - 1) / format.blockHeight
        val block = IntArray(format.blockWidth * format.blockHeight)
        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                try {
                    decoder.decodeBlock(
                        data,
                        (by * blocksX + bx) * format.blockBytes,
                        block,
                        0,
                        format.blockWidth,
                        format.blockWidth,
                        format.blockHeight,
                    )
                } catch (e: Exception) {
                    System.err.println("  THROW ($bx,$by) ${e.message}: ${decoder.lastBlockDescription}")
                    System.err.println(
                        "  bytes " + (0 until format.blockBytes).joinToString("") {
                            "%02X".format(data[(by * blocksX + bx) * format.blockBytes + it])
                        },
                    )
                    continue
                }
                var diff = false
                var worst = 0
                for (y in 0 until format.blockHeight) {
                    val py = by * format.blockHeight + y
                    if (py >= height) break
                    for (x in 0 until format.blockWidth) {
                        val px = bx * format.blockWidth + x
                        if (px >= width) break
                        val a = block[y * format.blockWidth + x]
                        val e = oracle[py * width + px]
                        if (a != e) diff = true
                        for (shift in intArrayOf(24, 16, 8, 0)) {
                            worst = maxOf(worst, kotlin.math.abs(((a ushr shift) and 0xFF) - ((e ushr shift) and 0xFF)))
                        }
                    }
                }
                if (worst > 1) {
                    System.err.println("  FAIL ($bx,$by) worst=$worst: ${decoder.lastBlockDescription}")
                } else if (diff) {
                    System.err.println("  rnd  ($bx,$by): ${decoder.lastBlockDescription}")
                }
            }
        }
    }
}
