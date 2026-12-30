package work.nekow.particledrawing.math

import kotlin.math.floor

/**
 * 将球的包围盒分解成三个一维区间。每轴每格记录覆盖它的球的位集，
 * 点查询只需取三个位集的交。每 512 格复用槽位，只会多选，调用方仍做球面精检。
 * 位序就是输入顺序，保留颜色和力的浮点累加顺序。构建期间调用方应独占。
 */
internal class SphereIndex {
    private var words = 0
    private var masks = LongArray(0)

    fun reset(count: Int) {
        words = if (count <= DIRECT_LIMIT) 0 else (count + 63) ushr 6
        val size = 3 * BINS * words
        if (masks.size < size) masks = LongArray(size) else masks.fill(0L, 0, size)
    }

    fun add(index: Int, x: Double, y: Double, z: Double, radius: Double) {
        if (words == 0) return
        val bit = 1L shl (index and 63)
        val word = index ushr 6
        mark(word, x, radius, bit)
        mark(word + words * BINS, y, radius, bit)
        mark(word + words * BINS * 2, z, radius, bit)
    }

    private fun mark(offset: Int, center: Double, radius: Double, bit: Long) {
        val first = cell(center - radius)
        val last = cell(center + radius)
        for (c in first..last) {
            val slot = offset + (c and (BINS - 1)) * words
            masks[slot] = masks[slot] or bit
        }
    }

    inline fun visit(count: Int, x: Double, y: Double, z: Double, accept: (Int) -> Unit) {
        if (words == 0) {
            for (i in 0 until count) accept(i)
            return
        }
        val a = (cell(x) and (BINS - 1)) * words
        val b = ((cell(y) and (BINS - 1)) + BINS) * words
        val c = ((cell(z) and (BINS - 1)) + 2 * BINS) * words
        for (word in 0 until words) {
            var bits = masks[a + word] and masks[b + word] and masks[c + word]
            while (bits != 0L) {
                val index = word * 64 + bits.countTrailingZeroBits()
                accept(index)
                bits = bits and (bits - 1)
            }
        }
    }

    private fun cell(value: Double) = floor(value * 0.125).toInt()

    companion object {
        const val BINS = 64
        const val DIRECT_LIMIT = 16
    }
}
