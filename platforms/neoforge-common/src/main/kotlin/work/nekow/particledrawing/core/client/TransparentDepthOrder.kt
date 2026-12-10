package work.nekow.particledrawing.core.client

/** Orders back to front while keeping the exact depth and UUID ordering within each radix bucket. */
internal class TransparentDepthOrder(private val ties: Ties) {
    fun interface Ties {
        fun compare(a: Int, b: Int): Int
    }

    var indices = IntArray(0)
        private set
    var depths = DoubleArray(0)
        private set
    private var keys = CharArray(0)
    private var scratch = IntArray(0)
    private val low = IntArray(256)
    private val high = IntArray(256)
    var size = 0
        private set

    fun reset(count: Int) {
        if (count > indices.size) {
            val capacity = maxOf(count, indices.size + indices.size / 2, 128)
            indices = IntArray(capacity)
            depths = DoubleArray(capacity)
            keys = CharArray(capacity)
            scratch = IntArray(capacity)
        }
        size = count
        for (i in 0 until count) indices[i] = i
    }

    fun firstInversion(): Int {
        var i = 1
        while (i < size && compare(indices[i - 1], indices[i]) <= 0) i++
        return minOf(i, size)
    }

    fun sort(firstUnsorted: Int) {
        if (size < 24) {
            insertionSort(0, size, firstUnsorted)
            return
        }
        radixSort()

        // Quantization only partitions the sort. Distinct depths in the same bucket still blend in exact order.
        var start = 0
        while (start < size) {
            val key = keys[indices[start]]
            var end = start + 1
            while (end < size && keys[indices[end]] == key) end++
            if (end - start > 1) refine(start, end)
            start = end
        }
    }

    private fun radixSort() {
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        for (i in 0 until size) {
            val depth = depths[i]
            if (depth.isFinite()) {
                min = minOf(min, depth)
                max = maxOf(max, depth)
            }
        }
        val scale = if (max - min == Double.POSITIVE_INFINITY) 0.5 else 1.0
        val lower = min * scale
        val span = max * scale - lower
        val multiplier = if (span == 0.0) 0.0 else FINITE_STEPS / span
        low.fill(0)
        high.fill(0)
        for (i in 0 until size) {
            val depth = depths[i]
            val key = when {
                depth.isNaN() -> 0
                depth == Double.POSITIVE_INFINITY -> 1
                depth == Double.NEGATIVE_INFINITY -> 65535
                else -> {
                    val offset = depth * scale - lower
                    val step = if (multiplier.isFinite()) offset * multiplier else (offset / span) * FINITE_STEPS
                    65534 - step.toInt().coerceIn(0, FINITE_STEPS)
                }
            }
            keys[i] = key.toChar()
            low[key and 255]++
            high[key ushr 8]++
        }
        offsetCounts(low)
        offsetCounts(high)
        for (i in 0 until size) {
            val index = indices[i]
            scratch[low[keys[index].code and 255]++] = index
        }
        for (i in 0 until size) {
            val index = scratch[i]
            indices[high[keys[index].code ushr 8]++] = index
        }
    }

    private fun offsetCounts(counts: IntArray) {
        var offset = 0
        for (i in counts.indices) {
            val count = counts[i]
            counts[i] = offset
            offset += count
        }
    }

    private fun compare(a: Int, b: Int): Int {
        val byDepth = java.lang.Double.compare(depths[b], depths[a])
        return if (byDepth == 0) ties.compare(a, b) else byDepth
    }

    private fun refine(start: Int, end: Int) {
        var i = start + 1
        while (i < end && compare(indices[i - 1], indices[i]) <= 0) i++
        if (i == end) return
        if (end - start < 24) {
            insertionSort(start, end, i)
            return
        }
        val middle = (start + end) ushr 1
        if (i < middle) refine(start, middle)
        refine(middle, end)
        if (compare(indices[middle - 1], indices[middle]) <= 0) return

        // Copy the left run only. The unread right run remains ahead of the write cursor.
        indices.copyInto(scratch, start, start, middle)
        var left = start
        var right = middle
        var dest = start
        while (left < middle && right < end) {
            indices[dest++] = if (compare(scratch[left], indices[right]) <= 0) scratch[left++] else indices[right++]
        }
        if (left < middle) scratch.copyInto(indices, dest, left, middle)
    }

    private fun insertionSort(start: Int, end: Int, firstUnsorted: Int) {
        for (i in firstUnsorted until end) {
            val index = indices[i]
            var dest = i
            while (dest > start && compare(indices[dest - 1], index) > 0) {
                indices[dest] = indices[dest - 1]
                dest--
            }
            indices[dest] = index
        }
    }

    private companion object {
        const val FINITE_STEPS = 65532
    }
}
