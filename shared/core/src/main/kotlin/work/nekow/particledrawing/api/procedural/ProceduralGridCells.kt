package work.nekow.particledrawing.api.procedural

import java.util.Arrays

internal class ProceduralGridCells {
    // Slots store row indices plus one, so every Long is available as a cell key.
    private var slots = IntArray(0)
    private var rowSlots = IntArray(0)
    private var keys = LongArray(0)
    private var xs = DoubleArray(0)
    private var ys = DoubleArray(0)
    private var zs = DoubleArray(0)
    private var depths = DoubleArray(0)
    private var colors = IntArray(0)
    private var sortedKeys = LongArray(0)
    private var limit = 0

    var size = 0
        private set

    val allocatedBytes: Long
        get() = keys.size * 48L + slots.size * 4L + sortedKeys.size * 8L

    fun begin(limit: Int) {
        this.limit = limit
        val bytesWithSortBuffer = keys.size * 56L + slots.size * 4L
        if (bytesWithSortBuffer > limit * 160L) {
            slots = IntArray(0)
            rowSlots = IntArray(0)
            keys = LongArray(0)
            xs = DoubleArray(0)
            ys = DoubleArray(0)
            zs = DoubleArray(0)
            depths = DoubleArray(0)
            colors = IntArray(0)
            sortedKeys = LongArray(0)
        } else {
            for (row in 0 until size) slots[rowSlots[row]] = 0
        }
        size = 0
    }

    fun offer(key: Long, x: Double, y: Double, z: Double, depth: Double, argb: Int): Boolean {
        var slot = if (slots.isEmpty()) 0 else findSlot(key)
        var row = if (slots.isEmpty()) -1 else slots[slot] - 1
        if (row < 0) {
            if (size >= limit) return false
            if (size == keys.size) {
                grow()
                slot = findSlot(key)
            }
            row = size++
            slots[slot] = row + 1
            rowSlots[row] = slot
            keys[row] = key
        } else if (!(depth < depths[row] || depth == depths[row] && winsTie(row, x, y, z, argb))) {
            return true
        }
        xs[row] = x
        ys[row] = y
        zs[row] = z
        depths[row] = depth
        colors[row] = argb
        return true
    }

    fun prepareEmission() {
        if (sortedKeys.size < size) sortedKeys = LongArray(keys.size)
    }

    inline fun forEachSorted(emit: (Long, Double, Double, Double, Int) -> Unit) {
        if (size == 0) return
        prepareEmission()
        keys.copyInto(sortedKeys, endIndex = size)
        Arrays.sort(sortedKeys, 0, size)
        for (i in 0 until size) {
            val key = sortedKeys[i]
            val row = slots[findSlot(key)] - 1
            emit(key, xs[row], ys[row], zs[row], colors[row])
        }
    }

    private fun grow() {
        val capacity = minOf(limit, maxOf(16, keys.size * 2))
        keys = keys.copyOf(capacity)
        xs = xs.copyOf(capacity)
        ys = ys.copyOf(capacity)
        zs = zs.copyOf(capacity)
        depths = depths.copyOf(capacity)
        colors = colors.copyOf(capacity)
        rowSlots = rowSlots.copyOf(capacity)
        val slotCount = Integer.highestOneBit(2 * capacity - 1) shl 1
        if (slotCount != slots.size) {
            slots = IntArray(slotCount)
            for (row in 0 until size) {
                val slot = findSlot(keys[row])
                slots[slot] = row + 1
                rowSlots[row] = slot
            }
        }
    }

    private fun findSlot(key: Long): Int {
        var hash = (key xor (key ushr 30)) * -4658895280553007687L
        hash = (hash xor (hash ushr 27)) * -7723592293110705685L
        val mask = slots.size - 1
        var slot = (hash xor (hash ushr 31)).toInt() and mask
        while (slots[slot] != 0 && keys[slots[slot] - 1] != key) {
            slot = (slot + 1) and mask
        }
        return slot
    }

    private fun winsTie(row: Int, x: Double, y: Double, z: Double, argb: Int): Boolean {
        if (x != xs[row]) return x < xs[row]
        if (y != ys[row]) return y < ys[row]
        if (z != zs[row]) return z < zs[row]
        return Integer.compareUnsigned(argb, colors[row]) < 0
    }
}
