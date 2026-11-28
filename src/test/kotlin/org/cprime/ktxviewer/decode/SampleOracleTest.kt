package org.cprime.ktxviewer.decode

import org.cprime.ktxviewer.parse.KtxReader
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.fail
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.log10
import kotlin.test.assertTrue

/**
 * Decodes real textures and compares them with a reference PNG that the game pipeline produced.
 *
 * The textures and PNGs are game assets and are not part of the repository, so the test only runs
 * when asked:
 *
 *   gradlew test -Dktx.samples=E:/work/srgame3d/svn-race-client/assets-ext/images/decal
 *
 * `ktx.samples` accepts a comma separated list of directories and is scanned recursively for
 * `.ktx`/`.ktx2` files that have a sibling `.png` with the same base name. `ktx.samples.limit`
 * (default 24) picks an evenly spaced subset of the pairs of each directory, and
 * `ktx.samples.minPsnr` (default 25 dB) sets the pass mark.
 *
 * This is a smoke test: the PNG is not always pixel exact for its texture (alpha masks and some
 * re-exported assets drift), so the threshold is loose. Exactness is checked separately against an
 * independent decoder, see `DebugDumpTest`.
 */
class SampleOracleTest {

    private val defaultThreshold: Double =
        System.getProperty("ktx.samples.minPsnr")?.toDoubleOrNull() ?: 25.0

    @TestFactory
    fun samplesMatchReferencePng(): List<DynamicTest> {
        val roots = System.getProperty("ktx.samples")
            ?.split(',', ';')
            ?.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            ?.map(::File)
            ?.filter(File::isDirectory)
            ?: return emptyList()

        val limit = System.getProperty("ktx.samples.limit")?.toIntOrNull() ?: 24
        val pairs = roots.flatMap { samplePairs(it, limit) }
        return pairs.map { (ktx, png) ->
            DynamicTest.dynamicTest("${ktx.parentFile.name}/${ktx.name}") {
                compareWithReference(ktx, png)
            }
        }
    }

    private fun samplePairs(root: File, limit: Int): List<Pair<File, File>> {
        val all = root.walkTopDown()
            .filter { it.isFile && (it.extension == "ktx" || it.extension == "ktx2") }
            .map { it to File(it.parentFile, it.nameWithoutExtension + ".png") }
            .filter { (_, png) -> png.isFile }
            .sortedBy { it.first.absolutePath }
            .toList()
        if (all.size <= limit) return all
        // Evenly spaced subset so that every folder and file size class is represented.
        val step = all.size.toDouble() / limit
        return (0 until limit).map { all[(it * step).toInt().coerceAtMost(all.lastIndex)] }
    }

    private fun compareWithReference(ktx: File, png: File) {
        val texture = KtxReader.parse(ktx.readBytes())
        val decoded = TextureDecoder.decode(texture, levelIndex = 0)
        val reference = ImageIO.read(png)
            ?: fail("Cannot read reference PNG $png")

        assertTrue(
            decoded.width == reference.width && decoded.height == reference.height,
            "$ktx decoded to ${decoded.width}×${decoded.height}, " +
                "reference PNG is ${reference.width}×${reference.height}",
        )

        val refPixels = reference.getRGB(0, 0, reference.width, reference.height, null, 0, reference.width)
        val psnr = psnr(decoded.pixels, refPixels)
        println(
            "PSNR %.2f dB (%.0f dB required, %s, %dx%d) %s".format(
                psnr,
                defaultThreshold,
                texture.info.format.name,
                decoded.width,
                decoded.height,
                ktx.path,
            ),
        )
        assertTrue(
            psnr >= defaultThreshold,
            "$ktx: PSNR %.2f dB is below %.2f dB for %s".format(
                psnr,
                defaultThreshold,
                texture.info.format.name,
            ),
        )
    }

    private fun psnr(actual: IntArray, expected: IntArray): Double {
        if (actual.size != expected.size || actual.isEmpty()) return 0.0
        var sum = 0.0
        for (i in actual.indices) {
            val a = premultiplied(actual[i])
            val e = premultiplied(expected[i])
            for (shift in intArrayOf(24, 16, 8, 0)) {
                val d = ((a ushr shift) and 0xFF) - ((e ushr shift) and 0xFF)
                sum += d.toDouble() * d
            }
        }
        val mse = sum / (actual.size * 4.0)
        return if (mse == 0.0) 99.0 else 10.0 * log10(255.0 * 255.0 / mse)
    }

    /**
     * Colour channels under transparent texels are not meaningful: encoders often store black
     * there, while the PNG keeps the original colour. Comparing premultiplied values matches what
     * the game's shader shows.
     */
    private fun premultiplied(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        if (a == 0xFF) return argb
        val r = (((argb ushr 16) and 0xFF) * a + 127) / 255
        val g = (((argb ushr 8) and 0xFF) * a + 127) / 255
        val b = ((argb and 0xFF) * a + 127) / 255
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
