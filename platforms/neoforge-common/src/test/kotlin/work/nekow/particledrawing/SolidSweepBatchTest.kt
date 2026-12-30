package work.nekow.particledrawing

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import work.nekow.particledrawing.core.SolidSweepBatch
import work.nekow.particledrawing.core.client.ClientParticleWorld
import work.nekow.particledrawing.math.Vec3
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SolidSweepBatchTest {
    private val slab = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0)
    private val post = Shapes.box(0.4, 0.0, 0.4, 0.6, 1.5, 0.6)

    @Test
    fun denseSweepsMatchIndividualHitsIncludingOverhangsAndNegativeCells() {
        val rng = Random(87)
        fun shape(pos: BlockPos): VoxelShape = when {
            pos.y != 0 -> Shapes.empty()
            pos.x == 0 -> post
            else -> slab
        }
        var queries = 0
        val batch = SolidSweepBatch { queries++; shape(it) }
        for (x in -2..1) repeat(128) {
            fun point() = Vec3(x + rng.nextDouble(0.01, 0.99), rng.nextDouble(1.01, 1.99), rng.nextDouble(0.01, 0.99))
            val from = point()
            val to = point()
            val half = if (it % 2 == 0) 1.0 else 0.1
            val expected = ClientParticleWorld.traceExpanded(from, to, half, ::shape)
            assertEquals(expected, batch.trace(from, to, half) { error("unexpected fallback") })
        }
        val overhang = batch.trace(Vec3(0.1, 1.2, 0.5), Vec3(0.9, 1.2, 0.5), 0.1) { error("missed post") }
        assertEquals(BlockPos.ZERO, assertNotNull(overhang).first)
        assertEquals(4 * 125, queries)
    }

    @Test
    fun seamKeepsFirstBlockAndSurfaceBeatsInside() {
        val from = Vec3(0.95, 0.8, 0.5)
        val to = Vec3(0.95, 0.2, 0.5)
        val other = BlockPos(1, 0, 0)
        for (inside in listOf(false, true)) {
            fun shape(pos: BlockPos) = when (pos) {
                BlockPos.ZERO -> if (inside) Shapes.block() else slab
                other -> slab
                else -> Shapes.empty()
            }
            val batch = SolidSweepBatch(::shape)
            repeat(2) {
                val hit = assertNotNull(batch.trace(from, to, 0.1) { error("unexpected fallback") })
                assertEquals(ClientParticleWorld.traceExpanded(from, to, 0.1, ::shape), hit)
                assertFalse(hit.second.inside)
                assertEquals(if (inside) other else BlockPos.ZERO, hit.first)
            }
        }
    }

    @Test
    fun movingBlocksAndCellBoundariesKeepLiveQueries() {
        val from = Vec3(0.5, 0.8, 0.5)
        val to = Vec3(0.5, 0.2, 0.5)
        var shape = slab
        val batch = SolidSweepBatch { if (it == BlockPos.ZERO) null else Shapes.empty() }
        fun trace() = batch.trace(from, to, 0.1) {
            ClientParticleWorld.traceExpanded(from, to, 0.1) { if (it == BlockPos.ZERO) shape else Shapes.empty() }
        }
        assertNotNull(trace())
        shape = Shapes.empty()
        assertNull(trace())
        val uncached = SolidSweepBatch { error("unexpected shape lookup") }
        for (end in listOf(0.0, 0.000000001, -1.0)) {
            assertNull(uncached.trace(from, Vec3(0.5, end, 0.5), 0.1) { null })
        }
        assertNull(uncached.trace(from, to, 1.01) { null })
        assertNull(uncached.trace(from, to, 0.0) { null })
    }
}
