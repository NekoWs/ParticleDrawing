package work.nekow.particledrawing.core.client

/** Global quad order, with one index sequence per texture draw and contiguous draw ranges. */
internal class SceneParticleOrder {
    data class Range(val draw: Int, val firstQuad: Int = 0, val quadCount: Int? = null)

    private val order = TransparentDepthOrder { a, b -> a.compareTo(b) }
    private var drawIds = IntArray(0)
    private var quadIds = IntArray(0)
    private var depths = DoubleArray(0)
    private var count = 0
    private var drawCount = 0
    private var directIndices = false
    private var counts = IntArray(0)
    private var cursors = IntArray(0)
    private var reusableIndices = BooleanArray(0)
    private var indexLists = emptyArray<IntArray?>()
    private val ranges = arrayListOf<Range>()
    private var depthX = 0.0
    private var depthY = 0.0
    private var depthZ = 0.0

    fun reset(x: Double, y: Double, z: Double) {
        depthX = x
        depthY = y
        depthZ = z
        count = 0
        counts.fill(0, 0, drawCount)
        cursors.fill(0, 0, drawCount)
        drawCount = 0
        directIndices = false
        ranges.clear()
    }

    fun addDraw(reuseIndices: Boolean = false): Int {
        if (drawCount == counts.size) {
            val capacity = maxOf(16, drawCount * 2)
            counts = counts.copyOf(capacity)
            cursors = cursors.copyOf(capacity)
            reusableIndices = reusableIndices.copyOf(capacity)
            indexLists = indexLists.copyOf(capacity)
        }
        reusableIndices[drawCount] = reuseIndices
        return drawCount++
    }

    fun depth(x: Float, y: Float, z: Float): Double = depthX * x + depthY * y + depthZ * z

    fun addQuad(draw: Int, depth: Double) {
        if (count == drawIds.size) {
            val capacity = maxOf(128, count + count / 2)
            drawIds = drawIds.copyOf(capacity)
            quadIds = quadIds.copyOf(capacity)
            depths = depths.copyOf(capacity)
        }
        drawIds[count] = draw
        quadIds[count] = counts[draw]
        depths[count++] = depth
        counts[draw]++
    }

    fun sort(): List<Range> {
        order.reset(count)
        depths.copyInto(order.depths, endIndex = count)
        val inversion = order.firstInversion()
        if (inversion < count) order.sort(inversion)
        if (drawCount == 1 && reusableIndices[0]) {
            directIndices = true
            if (count > 0) ranges += Range(0, 0, count)
            return ranges
        }
        for (draw in 0 until drawCount) {
            val size = counts[draw]
            val previous = indexLists[draw]
            if (previous == null || previous.size < size ||
                (!reusableIndices[draw] && previous.size != size)) {
                indexLists[draw] = IntArray(if (reusableIndices[draw]) maxOf(size, (previous?.size ?: 0) * 2) else size)
            }
        }
        var start = 0
        while (start < count) {
            val draw = drawIds[order.indices[start]]
            val indices = indices(draw)
            val firstQuad = cursors[draw]
            var end = start
            do {
                indices[cursors[draw]++] = quadIds[order.indices[end++]]
            } while (end < count && drawIds[order.indices[end]] == draw)
            ranges += Range(draw, firstQuad, end - start)
            start = end
        }
        return ranges
    }

    fun indices(draw: Int): IntArray = if (directIndices && draw == 0) order.indices else checkNotNull(indexLists[draw])
    fun quadCount(draw: Int): Int = counts[draw]
}
