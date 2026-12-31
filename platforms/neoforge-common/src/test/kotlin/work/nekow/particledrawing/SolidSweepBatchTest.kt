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
    @Test
    fun crossedFacesKeepFirstVisitOrderAndExactHits() {
        val rng = Random(621)
        // 上方格子的形状向下越界，可命中刚进入的外层。另含台阶和整块接缝。
        val hanging = Shapes.box(0.0, -1.5, 0.0, 1.0, 1.0, 1.0)
        fun shape(pos: BlockPos) = when ((pos.x * 17 + pos.y * 3 + pos.z) and 7) {
            0 -> hanging
            1 -> slab
            2 -> post
            3 -> Shapes.block()
            else -> Shapes.empty()
        }
        val batch = SolidSweepBatch(::shape)
        fun checkPath(from: Vec3, to: Vec3, half: Double) {
            val expected = ClientParticleWorld.traceExpanded(from, to, half, ::shape)
            val actual = batch.trace(from, to, half, crossCells = true) { error("unexpected fallback") }
            assertEquals(expected, actual, "$from -> $to at $half")
        }
        for (half in listOf(0.035, 0.5, 1.0)) {
            for (end in listOf(0.0, -0.0, Double.MIN_VALUE, -Double.MIN_VALUE, 1e-9, 1.5)) {
                checkPath(Vec3(0.5, 0.5, 0.5), Vec3(end, end, end), half)
            }
            repeat(500) {
                fun pos() = Vec3(rng.nextDouble(-1.0, 1.0), rng.nextDouble(-1.0, 1.0), rng.nextDouble(-1.0, 1.0))
                val a = pos()
                val b = pos()
                checkPath(a, b, half)
                checkPath(b, a, half)
            }
        }
    }

    @Test
    fun neighboringStartsShareGeometryWithoutAliasingOtherTiles() {
        var reads = 0
        val batch = SolidSweepBatch { pos ->
            reads++
            if (pos == BlockPos.ZERO) slab else Shapes.empty()
        }
        fun sweep(x: Double) = batch.trace(Vec3(x, 0.9, 0.5), Vec3(x, 0.45, 0.5), 0.1, crossCells = true) {
            error("unexpected fallback")
        }
        assertNotNull(sweep(0.5))
        assertNull(sweep(1.5))
        assertEquals(150, reads)
        assertNull(sweep(16.5))
        assertNull(sweep(-16.5))
        assertNotNull(sweep(-0.05))
    }

    @Test
    fun onlyNewFacesAreReadAndUnknownFacesFallBack() {
        val start = Vec3(0.5, 0.5, 0.5)
        val end = Vec3(1.5, 1.5, 1.5)
        val reads = mutableListOf<BlockPos>()
        val batch = SolidSweepBatch { reads.add(it); Shapes.empty() }
        repeat(2) {
            assertNull(batch.trace(start, end, 0.1, crossCells = true) { error("unexpected fallback") })
        }
        val expected = mutableListOf<BlockPos>()
        ClientParticleWorld.traceExpanded(start, end, 0.1) { expected.add(it); Shapes.empty() }
        assertEquals(125 + 3 * 25, reads.size)
        assertEquals(expected, reads)
        var fallback = 0
        val dynamic = SolidSweepBatch { if (it.x == 3) null else Shapes.empty() }
        repeat(2) {
            assertNull(dynamic.trace(start, end, 0.1, crossCells = true) { fallback++; null })
        }
        assertNull(batch.trace(start, Vec3(6.5, 0.5, 0.5), 0.1, crossCells = true) { fallback++; null })
        assertEquals(3, fallback)
    }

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
