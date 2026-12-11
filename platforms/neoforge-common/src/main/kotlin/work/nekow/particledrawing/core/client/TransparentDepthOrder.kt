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
    private var keys = IntArray(0)
    private var scratch = IntArray(0)
    private val histogram = Array(Int.SIZE_BYTES) { IntArray(256) }
    var size = 0
        private set

    fun reset(count: Int) {
        if (count > indices.size) {
            val capacity = maxOf(count, indices.size + indices.size / 2, 128)
            indices = IntArray(capacity)
            depths = DoubleArray(capacity)
            keys = IntArray(capacity)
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
        for (counts in histogram) counts.fill(0)
        for (i in 0 until size) {
            // Float conversion is monotonic. Exact double ordering is resolved within colliding keys.
            val bits = java.lang.Float.floatToIntBits(depths[i].toFloat())
            val key = bits xor (bits shr 31).inv().ushr(1)
            keys[i] = key
            histogram[0][key and 255]++
            histogram[1][(key ushr 8) and 255]++
            histogram[2][(key ushr 16) and 255]++
            histogram[3][key ushr 24]++
        }
        var source = indices
        var target = scratch
        for (byte in histogram.indices) {
            val shift = byte * Byte.SIZE_BITS
            val counts = histogram[byte]
            if (counts[(keys[0] ushr shift) and 255] == size) continue
            offsetCounts(counts)
            for (i in 0 until size) {
                val index = source[i]
                target[counts[(keys[index] ushr shift) and 255]++] = index
            }
            val previousSource = source
            source = target
            target = previousSource
        }
        indices = source
        scratch = target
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
}
