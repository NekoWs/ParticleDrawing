package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.math.Vec3
import java.io.DataInputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

internal object ComposeTextSampler {
    private const val ROWS = 16
    private const val LINE_ADVANCE = 18
    private const val TILE = 4
    private const val FONT = "/assets/particledrawing/fonts/unifont.bin"
    private val newline = Regex("\r\n|\r|\n")

    internal class Glyph(val width: Int, val rows: CharArray = CharArray(ROWS))
    private val blank = Glyph(8)
    private val tab = Glyph(32)

    // pack-font.gradle 按码点段写入索引，正数表示 8 像素，负数表示 16 像素。
    private val font by lazy {
        val pages = arrayOfNulls<Array<Glyph?>>((Character.MAX_CODE_POINT + 1) / 256)
        val resource = checkNotNull(ComposeTextSampler::class.java.getResourceAsStream(FONT))
        DataInputStream(resource.buffered()).use { input ->
            val narrow = ArrayList<Glyph>()
            val wide = ArrayList<Glyph>()
            while (true) {
                val start = input.readInt()
                if (start == -1) break
                val count = input.readInt()
                val group = if (count > 0) narrow else wide
                repeat(abs(count)) { i ->
                    val code = start + i
                    val page = pages[code ushr 8] ?: arrayOfNulls<Glyph>(256).also { pages[code ushr 8] = it }
                    val glyph = Glyph(if (count > 0) 8 else 16)
                    page[code and 255] = glyph
                    group.add(glyph)
                }
            }
            val bytes = ByteArray(ROWS)
            fun readPlane(glyphs: List<Glyph>) {
                for (glyph in glyphs) {
                    input.readFully(bytes)
                    for (y in 0 until ROWS) {
                        glyph.rows[y] = ((glyph.rows[y].code shl 8) or (bytes[y].toInt() and 255)).toChar()
                    }
                }
            }
            readPlane(narrow)
            readPlane(wide)
            readPlane(wide)
            check(input.read() == -1)
        }
        pages
    }

    internal fun fontGlyph(codepoint: Int): Glyph? = font[codepoint ushr 8]?.get(codepoint and 255)

    fun sample(text: String, count: Int, height: Double): List<Vec3> {
        require(text.length in 1..512) { "text must contain 1 to 512 UTF-16 code units" }
        require(count in 1..ParticleComposition.MAX_SAMPLES) { "invalid text sample count" }
        require(height.isFinite() && height > 0) { "invalid text height" }

        val lines = text.split(newline).map { line -> line.codePoints().toArray().map(::glyph) }
        val widths = lines.map { line -> line.sumOf { it.width } }
        val width = widths.max()
        val rows = (lines.size - 1) * LINE_ADVANCE + ROWS
        require(width <= 4096 && rows <= 4096 && width * rows <= 1_048_576) { "text raster is too large" }

        val mask = BooleanArray(width * rows)
        var minX = width
        var maxX = -1
        var minY = rows
        var maxY = -1
        for ((index, line) in lines.withIndex()) {
            var left = (width - widths[index]) / 2
            val top = index * LINE_ADVANCE
            for (glyph in line) {
                for (row in 0 until ROWS) for (col in 0 until glyph.width) {
                    if (((glyph.rows[row].code ushr (glyph.width - 1 - col)) and 1) == 0) continue
                    val x = left + col
                    val y = top + row
                    mask[y * width + x] = true
                    minX = minOf(minX, x)
                    maxX = maxOf(maxX, x)
                    minY = minOf(minY, y)
                    maxY = maxOf(maxY, y)
                }
                left += glyph.width
            }
        }
        require(maxX >= 0) { "text has no visible glyph pixels" }

        val ink = ArrayList<Int>()
        for (top in minY..maxY step TILE) for (left in minX..maxX step TILE) {
            for (y in top..minOf(top + TILE - 1, maxY)) for (x in left..minOf(left + TILE - 1, maxX)) {
                val pixel = y * width + x
                if (mask[pixel]) ink += pixel
            }
        }
        val sub = maxOf(1, ceil(sqrt(count.toDouble() / ink.size)).toInt())
        val area = sub * sub
        val scale = height / (maxY - minY + 1)
        val centerX = (minX + maxX + 1) / 2.0
        val centerY = (minY + maxY + 1) / 2.0
        return List(count) { i ->
            val cell = ((2L * i + 1) * ink.size * area / (2L * count)).toInt()
            val pixel = ink[cell / area]
            val local = cell % area
            val x = pixel % width + (local % sub + 0.5) / sub
            val y = pixel / width + (local / sub + 0.5) / sub
            Vec3((x - centerX) * scale, (centerY - y) * scale, 0.0)
        }
    }

    private fun glyph(codepoint: Int): Glyph = when (codepoint) {
        '\t'.code -> tab
        in 0..0x1F, in 0x7F..0x9F -> blank
        else -> fontGlyph(codepoint) ?: checkNotNull(fontGlyph(0xFFFD))
    }
}
