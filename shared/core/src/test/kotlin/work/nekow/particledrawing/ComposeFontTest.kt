package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ComposeTextSampler
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class ComposeFontTest {
    @Test
    fun packagedFontPreservesEveryWidthAndBitmap() {
        val source = checkNotNull(javaClass.getResourceAsStream("/assets/particledrawing/fonts/unifont_all-17.0.04.hex.gz"))
        var count = 0
        GZIPInputStream(source).bufferedReader(Charsets.US_ASCII).forEachLine { line ->
            val code = line.substringBefore(':')
            val hex = line.substringAfter(':')
            val glyph = assertNotNull(ComposeTextSampler.fontGlyph(code.toInt(16)), code)
            val digits = hex.length / 16
            assertEquals(digits * 4, glyph.width, code)
            for (row in 0 until 16) {
                val expected = Integer.parseInt(hex, row * digits, (row + 1) * digits, 16)
                assertEquals(expected, glyph.rows[row].code, code)
            }
            count++
        }
        assertEquals(count, (0..Character.MAX_CODE_POINT).count { ComposeTextSampler.fontGlyph(it) != null })
    }

    @Test
    fun missingSupplementaryCodePointUsesReplacementGlyph() {
        fun sample(text: String) = ComposeTextSampler.sample(text, 32, 2.0)
        assertEquals(sample("A\t\uFFFD猫"), sample("A\t\uDBFF\uDFFF猫"))
    }
}
