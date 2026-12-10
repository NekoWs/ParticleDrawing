package work.nekow.particledrawing

import work.nekow.particledrawing.core.client.TransparentDepthOrder
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransparentDepthOrderTest {
    private fun TransparentDepthOrder.sortIfNeeded(): Boolean {
        val first = firstInversion()
        if (first == size) return false
        sort(first)
        return true
    }

    @Test
    fun preservesExactDepthAndStableUuidOrderAcrossFrames() {
        val random = Random(613)
        val ids = Array(2048) { UUID(random.nextLong(), random.nextLong()) }
        ids[9] = ids[3]
        val depths = DoubleArray(ids.size) { random.nextDouble(-100.0, 100.0) }
        val order = TransparentDepthOrder { a, b -> ids[a].compareTo(ids[b]) }
        order.reset(depths.size)
        var expected = depths.indices.toList()

        // Include equal UUIDs, equal depths, huge ranges and close depths that collide in a radix bucket.
        val edgeDepths = doubleArrayOf(
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.0, 0.0,
            -Double.MAX_VALUE, Double.MAX_VALUE, Math.nextUp(1.0), Math.nextDown(1.0),
        )
        depths[3] = 1.0
        depths[9] = 1.0
        for (frame in 0..3) {
            when (frame) {
                1 -> for (i in depths.indices) depths[i] = edgeDepths[i % edgeDepths.size]
                2 -> depths.fill(1.0)
                3 -> for (i in depths.indices) depths[i] = Double.MIN_VALUE * random.nextInt(-5, 5)
            }
            expected = expected.sortedWith { a, b ->
                val depth = java.lang.Double.compare(depths[b], depths[a])
                if (depth == 0) ids[a].compareTo(ids[b]) else depth
            }
            depths.copyInto(order.depths)
            assertTrue(order.sortIfNeeded())
            assertContentEquals(expected.toIntArray(), order.indices.copyOf(order.size))
            assertFalse(order.sortIfNeeded())
        }
    }

    @Test
    fun resetsToSourceOrderAndOnlyUsesActiveEntries() {
        val order = TransparentDepthOrder { a, b -> a.compareTo(b) }
        order.reset(128)
        for (i in 0 until order.size) order.depths[i] = i.toDouble()
        assertTrue(order.sortIfNeeded())
        order.reset(2)
        order.depths[0] = 0.0
        order.depths[1] = 0.0
        assertFalse(order.sortIfNeeded())
        assertContentEquals(intArrayOf(0, 1), order.indices.copyOf(order.size))
        order.depths[1] = 1.0
        assertTrue(order.sortIfNeeded())
        assertContentEquals(intArrayOf(1, 0), order.indices.copyOf(order.size))
        order.reset(0)
        assertFalse(order.sortIfNeeded())
    }

    @Test
    fun keepsFullInstanceIndicesWhenTheVisibleCountExceedsTheKeyRange() {
        val count = 70_000
        val order = TransparentDepthOrder { a, b -> a.compareTo(b) }
        order.reset(count)
        for (i in 0 until count) order.depths[i] = (i % 2).toDouble()
        assertTrue(order.sortIfNeeded())
        for (i in 0 until count / 2) {
            assertEquals(i * 2 + 1, order.indices[i])
            assertEquals(i * 2, order.indices[count / 2 + i])
        }
    }
}
