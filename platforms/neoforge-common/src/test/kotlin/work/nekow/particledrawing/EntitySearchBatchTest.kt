package work.nekow.particledrawing

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.recipe.ParticleEntityQuery
import work.nekow.particledrawing.core.EntitySearchBatch
import work.nekow.particledrawing.core.nearestEntityOffset
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EntitySearchBatchTest {
    private class Target(val id: Int, val point: Vec3, val bounds: AABB = AABB.ofSize(point, 0.6, 1.8, 0.6))

    private fun EntitySearchBatch<Target>.nearest(point: Vec3): Vec3? {
        val d = query.radius * 2.0
        val box = AABB.ofSize(point, d, d, d)
        return nearestEntityOffset(point, query.radius, box,
            candidates(BlockPos.containing(point), box), { it.bounds }, { it.point }, { it.id })
    }

    @Test
    fun particlesSharingOneCellChooseTheirOwnNearestTargetAndBreakTiesById() {
        val left = Target(10, Vec3(-0.25, 0.0, 0.0))
        val right = Target(3, Vec3(1.25, 0.0, 0.0))
        var calls = 0
        val batch = EntitySearchBatch(ParticleEntityQuery(1.0)) { box ->
            calls++
            listOf(left, right).filter { box.intersects(it.bounds) }
        }
        assertEquals(Vec3(-0.25, 0.0, 0.0), batch.nearest(Vec3.ZERO))
        assertEquals(Vec3(0.75, 0.0, 0.0), batch.nearest(Vec3(0.5, 0.0, 0.0)))
        assertEquals(Vec3(0.5, 0.0, 0.0), batch.nearest(Vec3(0.75, 0.0, 0.0)))
        assertEquals(1, calls)
    }

    @Test
    fun originalBoxAndSphereBothApplyToEachParticle() {
        val point = Vec3(-1.0, 0.0, 0.0)
        val corner = Target(1, Vec3(-0.1, 0.9, 0.0))
        val touching = Target(2, Vec3.ZERO, AABB(0.0, 0.0, 0.0, 0.5, 1.0, 0.5))
        val edge = Target(3, Vec3.ZERO)
        val query = ParticleEntityQuery(1.0)
        assertNull(EntitySearchBatch(query) { listOf(corner, touching) }.nearest(point))
        assertEquals(Vec3(1.0, 0.0, 0.0), EntitySearchBatch(query) { listOf(edge) }.nearest(point))
    }

    @Test
    fun sparseQueriesReturnToTheOriginalBox() {
        var last: AABB? = null
        val batch = EntitySearchBatch<Target>(ParticleEntityQuery(1.0)) { last = it; emptyList() }
        for (i in 0..500) batch.nearest(Vec3(i.toDouble(), 0.0, 0.0))
        assertEquals(AABB.ofSize(Vec3(500.0, 0.0, 0.0), 2.0, 2.0, 2.0), last)
    }

    @Test
    fun matchesIndependentQueriesAcrossNegativeCellsAndBatchEviction() {
        val random = Random(546)
        fun point() = Vec3(random.nextDouble(-9.0, 9.0), random.nextDouble(-2.0, 2.0), random.nextDouble(-9.0, 9.0))
        val targets = List(80) { Target(it, point()) }
        val batch = EntitySearchBatch(ParticleEntityQuery(2.0)) { box -> targets.filter { box.intersects(it.bounds) } }
        repeat(1500) {
            val p = point()
            val box = AABB.ofSize(p, 4.0, 4.0, 4.0)
            val expected = targets.filter { box.intersects(it.bounds) && it.point.distanceToSqr(p) <= 4.0 }
                .minWithOrNull(compareBy({ it.point.distanceToSqr(p) }, { it.id }))
            assertEquals(expected?.point?.subtract(p), batch.nearest(p))
        }
    }
}
