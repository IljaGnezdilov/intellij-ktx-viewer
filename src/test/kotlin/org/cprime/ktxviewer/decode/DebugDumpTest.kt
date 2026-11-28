package org.cprime.ktxviewer.decode

import org.cprime.ktxviewer.parse.KtxReader
import org.junit.jupiter.api.Test
import java.io.File
import javax.imageio.ImageIO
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
        System.err.println("format=${texture.info.format} size=${image.width}x${image.height} -> $out")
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
