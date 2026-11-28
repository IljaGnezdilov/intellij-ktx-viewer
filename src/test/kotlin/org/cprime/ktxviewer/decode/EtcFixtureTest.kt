package org.cprime.ktxviewer.decode

import org.cprime.ktxviewer.parse.KtxReader
import org.junit.jupiter.api.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.log10
import kotlin.test.assertTrue

/**
 * Regression tests on committed ETC fixtures: real output of the Google `etc2comp` encoder for a
 * small generated gradient. The expected image is the source PNG, so the assertion is the same
 * kind of PSNR check as [SampleOracleTest], but it runs offline.
 */
class EtcFixtureTest {

    @Test
    fun `etc1 fixture decodes`() = checkFixture("etc1", 34.0)

    @Test
    fun `etc2 rgba fixture decodes`() = checkFixture("etc2rgba", 42.0)

    @Test
    fun `etc2 punch through fixture decodes`() = checkFixture("etc2a1", 42.0)

    private fun checkFixture(name: String, minPsnr: Double) {
        val directory = File("src/test/resources/fixtures/etc")
        val texture = KtxReader.parse(File(directory, "$name.ktx").readBytes())
        val image = TextureDecoder.decode(texture, 0)
        val reference = ImageIO.read(File(directory, "expected.png"))
            ?: error("missing expected.png")
        assertTrue(reference.width == image.width && reference.height == image.height, "size mismatch")
        val expected = reference.getRGB(0, 0, reference.width, reference.height, null, 0, reference.width)
        val psnr = psnr(image.pixels, expected)
        println("$name: ${texture.info.format.name}, PSNR %.2f dB".format(psnr))
        assertTrue(psnr >= minPsnr, "$name: PSNR %.2f dB is below %.2f dB".format(psnr, minPsnr))
    }

    private fun psnr(actual: IntArray, expected: IntArray): Double {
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

    private fun premultiplied(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        if (a == 0xFF) return argb
        val r = (((argb ushr 16) and 0xFF) * a + 127) / 255
        val g = (((argb ushr 8) and 0xFF) * a + 127) / 255
        val b = ((argb and 0xFF) * a + 127) / 255
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
