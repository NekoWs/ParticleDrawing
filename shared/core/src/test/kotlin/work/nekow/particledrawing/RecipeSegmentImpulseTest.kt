@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.math.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals

class RecipeSegmentImpulseTest {
    @Test
    fun appliesOnceAlongHalfOpenSegmentThenResumesOriginalDamping() {
        val points = listOf(Vec3(-1.0, 0.0, 0.0), Vec3.ZERO, Vec3(1.0, 0.5, 0.0),
            Vec3(2.0, 0.5, 0.0), Vec3(3.0, 1.0, 0.0))
        val recipe = ParticleRecipe(ParticleSampling.points(points), rate = points.size, lifetime = 20,
            motion = mapOf("velocity.x" to "velocity.x * 0.5", "velocity.y" to "velocity.y * 0.5"))
        val runtime = RecipeRuntime(recipe, burst = true)
        runtime.tick()
        val force = RecipeSegmentImpulse(Vec3.ZERO, Vec3(3.0, 0.0, 0.0), 1.0, 0.0, 2.0, 0.0, 2.0)
        force.apply(runtime.particles)
        assertEquals(points, runtime.particles.map { it.position })
        runtime.tick()
        assertEquals(listOf(points[0], Vec3(1.0, 0.0, 0.0), Vec3(1.5, 0.75, 0.0),
            Vec3(2.5, 0.75, 0.0), points[4]), runtime.particles.map { it.position })
        runtime.tick()
        assertEquals(Vec3(1.75, 0.875, 0.0), runtime.particles[2].position)
    }
}
