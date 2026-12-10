package work.nekow.particledrawing

import work.nekow.particledrawing.core.client.SceneParticleOrder
import work.nekow.particledrawing.core.client.SceneParticleOrder.Range
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class SceneParticleOrderTest {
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
