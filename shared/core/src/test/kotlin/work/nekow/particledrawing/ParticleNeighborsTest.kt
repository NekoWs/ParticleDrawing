package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleNeighbors
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.math.Vec3
import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class ParticleNeighborsTest {
    private fun particles(n: Int) = RecipeRuntime(ParticleRecipe(ParticleSampling.count(n), rate = n), true)
        .also { it.tick() }.particles

    @Test
    fun samplesRetainBirthOrderAndAllComponentsNearCellAndStrideBoundaries() {
        val rng = Random(174)
        val positions = buildList {
            for ((x, count) in listOf(-2 to 3, -1 to 24, 0 to 25, 1 to 48, 2 to 49)) {
                repeat(count) {
                    add(if (it == 0) Vec3(x.toDouble(), 0.0, 0.0)
                    else Vec3(x + rng.nextDouble(), rng.nextDouble(-0.2, 0.2), rng.nextDouble(-0.2, 0.2)))
                }
            }
            repeat(49) { add(Vec3(0.0, 0.0, 0.0)) }
        }
        val particles = particles(positions.size)
        val velocities = positions.map { Vec3(rng.nextDouble(), rng.nextDouble(), rng.nextDouble()) }
        val neighbors = ParticleNeighbors(1.0)
        fun cell(p: Vec3) = Triple(floor(p.x).toInt(), floor(p.y).toInt(), floor(p.z).toInt())
        val cells = positions.indices.groupBy { cell(positions[it]) }
        for (i in positions.indices) neighbors.add(particles[i], positions[i], velocities[i])
        for (i in positions.indices.reversed()) {
            val p = positions[i]
            val (cx, cy, cz) = cell(p)
            var count = 0
            var offset = Vec3.ZERO
            var velocity = Vec3.ZERO
            for (y in cy - 1..cy + 1) for (z in cz - 1..cz + 1) for (x in cx - 1..cx + 1) {
                val bucket = cells[Triple(x, y, z)] ?: continue
                for (j in bucket.indices step ((bucket.size + 23) / 24)) {
                    val k = bucket[j]
                    if (k == i || positions[k].distanceToSqr(p) > 1.0) continue
                    count++
                    offset = offset.add(positions[k].subtract(p))
                    velocity = velocity.add(velocities[k])
                }
            }
            val scale = if (count > 0) 1.0 / count else 0.0
            val expected = ParticleNeighbors.Sample(count, offset.scale(scale), velocity.scale(scale))
            assertEquals(expected, neighbors.at(particles[i], p))
            assertEquals(count, neighbors.at(particles[i], p, countOnly = true).count)
        }
    }

    @Test
    fun newBirthOutsideTightBoundsAndSnapshotChangesUseCurrentCandidates() {
        val particles = particles(12)
        val snapshot = ParticleNeighbors(1.0)
        val a = Vec3(0.01, 0.0, 0.0)
        val b = Vec3(1.85, 0.0, 0.0)
        for (i in 0..7) snapshot.add(particles[i], a, Vec3.ZERO)
        snapshot.add(particles[8], b, Vec3.ZERO)
        assertEquals(7, snapshot.at(particles[0], a).count)
        assertEquals(9, snapshot.at(particles[9], Vec3(0.99, 0.0, 0.0)).count)
        snapshot.add(particles[10], Vec3(1.0, 0.0, 0.0), Vec3.ZERO)
        assertEquals(8, snapshot.at(particles[0], a).count)
        snapshot.clear()
        assertEquals(ParticleNeighbors.EMPTY, snapshot.at(particles[0], a))
    }

    @Test
    fun runtimeKeepsTheOriginalSampledCountWithOrWithoutVectorInputs() {
        for (fast in listOf(true, false)) for (vectors in listOf(true, false)) {
            val motion = mutableMapOf("seen" to "neighbor.count")
            if (vectors) motion["velocity.x"] = "neighbor.velocity.y"
            val runtime = RecipeRuntime(ParticleRecipe(
                ParticleSampling.count(25), rate = 25, birth = mapOf("velocity.y" to "1"),
                state = mapOf("seen" to 0.0), motion = motion,
            ), true, preferFast = fast)
            runtime.tick()
            runtime.tick()
            for ((i, particle) in runtime.particles.withIndex()) {
                assertEquals(if (i % 2 == 0) 12.0 else 13.0, particle.value("seen"))
                assertEquals(if (vectors) 1.0 else 0.0, particle.value("velocity.x"))
            }
        }
    }
}
