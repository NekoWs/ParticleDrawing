@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.api.ParticleEmitterPhases
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.math.Vec3
import kotlin.test.*

class RecipeEmptyTickTest {
    private val initial = ParticleRecipe(
        seeds = ParticleSampling.count(127), rate = 127, maxAlive = 127, lifetime = 15,
        phases = ParticleEmitterPhases(initLets = mapOf("lift" to "u + 0.1")),
        birth = mapOf("pos.x" to "u", "velocity.y" to "lift", "acceleration.y" to "-0.05"),
    )

    @Test
    fun initOnlyStillIntegratesImpulsesSelectionAndExpiry() {
        val expected = RecipeRuntime(initial, true, preferFast = false)
        val actual = RecipeRuntime(initial, true)
        val counts = RecipeRuntime.FormulaExecutionCounts()
        actual.formulaExecutionCounts = counts
        assertEquals("integrate", actual.motionBackend)
        val hit = RecipeSegmentImpulse(Vec3(0.0, 0.0, -1.0), Vec3(0.0, 0.0, 1.0), 8.0, 3.0, 1.0, .9, .5)
        repeat(18) { tick ->
            for (runtime in listOf(expected, actual)) {
                when (tick) {
                    2 -> hit.apply(runtime.particles)
                    3 -> runtime.motionWhere("i == 11", mapOf("pos.x" to "age + 1"))
                    5 -> runtime.motionWhere("i == 11", null)
                    6 -> runtime.edit("i == 14", mapOf("velocity.y" to "1.0"), false)
                    7 -> runtime.edit("i == 19", emptyMap(), true)
                }
                runtime.tick()
            }
            assertEquals(expected.removedParticles.map { it.index }, actual.removedParticles.map { it.index })
            assertEquals(expected.particles.size, actual.particles.size)
            for ((p, q) in expected.particles.zip(actual.particles)) {
                assertEquals(p.age, q.age)
                assertEquals(p.initialPosition, q.initialPosition)
                assertTrue(p.regs.contentEquals(q.regs), "tick=$tick index=${p.index}")
            }
        }
        assertTrue(actual.finished)
        assertEquals(0, counts.interpretedUpdates)
    }

    @Test
    fun changingBehaviorDisablesIntegrationOnlyAndPreservesInitBindings() {
        val runtime = RecipeRuntime(initial, true)
        runtime.tick()
        val first = runtime.particles.first()
        runtime.update(initial.copy(motion = mapOf("pos.z" to "lift")))
        assertEquals("expressions", runtime.motionBackend)
        runtime.tick()
        assertEquals(0.1, first.z, 1e-9)
        runtime.update(initial.copy(phases = checkNotNull(initial.phases).copy(tickLets = mapOf("checkValue" to "1 + i"))))
        assertEquals("expressions", runtime.motionBackend)
        runtime.update(initial.copy(kill = "age >= 4"))
        assertEquals("expressions", runtime.motionBackend)
        runtime.tick()
        runtime.update(initial)
        assertEquals("integrate", runtime.motionBackend)
        runtime.tick()
        assertSame(first, runtime.particles.first())
    }
}
