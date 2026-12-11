package work.nekow.particledrawing

import work.nekow.particledrawing.core.client.SceneParticleOrder
import work.nekow.particledrawing.core.client.SceneParticleOrder.Range
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame

class SceneParticleOrderTest {
    @Test fun `compact draws reuse indices across count and draw changes`() {
        val order = SceneParticleOrder()
        order.reset(0.0, 0.0, 1.0)
        val draw = order.addDraw(reuseIndices = true)
        for (depth in 0 until 64) order.addQuad(draw, depth.toDouble())

        assertEquals(listOf(Range(draw, 0, 64)), order.sort())
        assertContentEquals(IntArray(64) { 63 - it }, order.indices(draw).copyOf(order.quadCount(draw)))

        order.reset(0.0, 0.0, 1.0)
        order.addDraw(reuseIndices = true)
        val staged = order.addDraw()
        order.addQuad(draw, 1.0)
        order.addQuad(staged, 2.0)
        order.addQuad(draw, 3.0)
        assertEquals(listOf(Range(draw, 0, 1), Range(staged, 0, 1), Range(draw, 1, 1)), order.sort())
        val indices = order.indices(draw)
        assertContentEquals(intArrayOf(1, 0), indices.copyOf(order.quadCount(draw)))
        assertContentEquals(intArrayOf(0), order.indices(staged))

        order.reset(0.0, 0.0, 1.0)
        order.addDraw(reuseIndices = true)
        order.addDraw()
        order.addQuad(draw, 2.0)
        assertEquals(listOf(Range(draw, 0, 1)), order.sort())
        assertSame(indices, order.indices(draw))
        assertEquals(0, order.indices(draw)[0])
        assertEquals(1, order.quadCount(draw))
        assertContentEquals(intArrayOf(), order.indices(staged))
    }

    @Test fun `scene material layers interleave in camera order and retain one index sequence per draw`() {
        val order = SceneParticleOrder()
        order.reset(0.0, 0.0, -1.0)
        val shell = order.addDraw()
        val core = order.addDraw()
        val empty = order.addDraw()

        order.addQuad(shell, order.depth(500f, 0f, -2f))
        order.addQuad(shell, order.depth(0f, 0f, -6f))
        order.addQuad(core, order.depth(0f, 0f, -3f))
        order.addQuad(core, order.depth(0f, 1f, -4f))
        order.addQuad(core, order.depth(0f, 2f, -4f))

        assertEquals(listOf(Range(shell, 0, 1), Range(core, 0, 3), Range(shell, 1, 1)), order.sort())
        assertContentEquals(intArrayOf(1, 0), order.indices(shell))
        assertContentEquals(intArrayOf(1, 2, 0), order.indices(core))
        assertContentEquals(intArrayOf(), order.indices(empty))

        order.reset(1.0, 0.0, 0.0)
        order.addQuad(order.addDraw(), order.depth(3f, 0f, 0f))
        assertEquals(listOf(Range(0, 0, 1)), order.sort())
    }
}
