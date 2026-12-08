package work.nekow.particledrawing.render

import java.util.BitSet
import kotlin.math.ceil
import kotlin.math.floor

/** Index of texels with alpha below 255. Mixed textures use at most one bit per texel. */
internal class TextureAlpha private constructor(
    private val width: Int,
    private val height: Int,
    private val linear: Boolean,
    val translucent: Boolean,
    private val pixels: BitSet?,
    private val minX: Int,
    private val minY: Int,
    private val maxX: Int,
    private val maxY: Int,
) {
    fun samplesAlpha(u0: Float, v0: Float, u1: Float, v1: Float): Boolean {
        if (pixels == null) return translucent
        if (!u0.isFinite() || !v0.isFinite() || !u1.isFinite() || !v1.isFinite()) return true
        val left = maxOf(minX, first(minOf(u0, u1), width))
        val right = minOf(maxX, last(minOf(u0, u1), maxOf(u0, u1), width))
        val bottom = minOf(maxY, last(minOf(v0, v1), maxOf(v0, v1), height))
        var y = maxOf(minY, first(minOf(v0, v1), height))
        if (left > right) return false
        while (y <= bottom) {
            val next = pixels.nextSetBit(y * width + left)
            if (next < 0) return false
            val row = next / width
            if (row == y && next - row * width <= right) return true
            // If the search skipped rows, start from the next occupied row's left edge.
            y = maxOf(y + 1, row)
        }
        return false
    }

    private fun first(uv: Float, size: Int): Int {
        val pixel = uv.coerceIn(0f, 1f) * size
        return floor(if (linear) pixel - 0.5f else pixel).toInt().coerceIn(0, size - 1)
    }

    private fun last(low: Float, high: Float, size: Int): Int {
        val pixel = high.coerceIn(0f, 1f) * size
        val edge = when {
            linear -> ceil(pixel - 0.5f).toInt()
            low.coerceIn(0f, 1f) == high.coerceIn(0f, 1f) -> floor(pixel).toInt()
            // Geometric interiors exclude the upper edge; neighboring atlas tiles share that edge.
            else -> ceil(pixel).toInt() - 1
        }
        return edge.coerceIn(0, size - 1)
    }

    companion object {
        fun read(width: Int, height: Int, linear: Boolean, alpha: (x: Int, y: Int) -> Int): TextureAlpha {
            var pixels: BitSet? = null
            var count = 0
            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            for (y in 0 until height) for (x in 0 until width) {
                if (alpha(x, y) == 255) continue
                val mask = pixels ?: BitSet(width * height).also { pixels = it }
                mask.set(y * width + x)
                count++
                minX = minOf(minX, x)
                minY = minOf(minY, y)
                maxX = maxOf(maxX, x)
                maxY = maxOf(maxY, y)
            }
            if (count == width * height) pixels = null
            return TextureAlpha(width, height, linear, count > 0, pixels, minX, minY, maxX, maxY)
        }
    }
}
