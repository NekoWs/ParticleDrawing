package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.CurveSampling
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CurveSamplingTest {
    @Test
    fun liveWaveKeepsEveryOldParameterAndExpiresAfterTheLastVisibleTick() {
        val samples = CurveSampling(
            "vec3((u-0.5)*16,2*sin(u*2*PI*(2+0.0005*t)),0)",
            CurveSampling.Adaptive(0.08, 2048), live = true, duration = 200,
        )
        val runtime = runtime(samples)
        runtime.tick()
        val original = runtime.particles.toList()
        var previousCount = original.size
        var refinements = 0
        for (tick in 1 until samples.duration) {
            runtime.tick()
            assertTrue(runtime.particles.size >= previousCount)
            if (runtime.particles.size > previousCount) refinements++
            previousCount = runtime.particles.size
            assertFalse(runtime.curveLimited, "max_gap sampled estimate exceeds target at tick $tick")
        }
        assertTrue(refinements > 1)
        assertFalse(runtime.finished)
        assertEquals(200L, runtime.ticks)
        assertEquals(runtime.particles.size, runtime.particles.map { it.seed.u }.distinct().size)
        for ((index, particle) in original.withIndex()) {
            assertSame(particle, runtime.particles[index])
            assertEquals((particle.seed.u - 0.5) * 16, particle.x, 1e-9)
            assertEquals(2 * kotlin.math.sin(particle.seed.u * 2 * Math.PI * (2 + 0.0005 * 9950)), particle.y, 1e-9)
        }
        assertTrue(runtime.particles.any { it.age < 199 })
        assertTrue(runtime.particles.all { it.lifetime - it.age == 1 })
        println("Curve wave, tick 199: ${runtime.particles.size} samples, target within sampled estimate")
        runtime.tick()
        assertTrue(runtime.finished)
        assertTrue(runtime.particles.isEmpty())
    }

    @Test
    fun interiorProbesDetectOscillationAndEnforceTheLimitDeterministically() {
        val samples = CurveSampling(
            "vec3(0,sin(u*2*PI*32),0)", CurveSampling.Adaptive(0.01, 64), live = true, duration = 10,
        )
        val initial = samples.initial
        assertTrue(initial.limited)
        assertEquals(64, initial.seeds.size)
        assertEquals(initial, CurveSampling.Cursor(samples, emptyList()).sample(0.0))
        val later = samples.cursor().sample(50.0)
        assertTrue(later.limited)
        assertEquals(initial.seeds.map { it.u }, later.seeds.map { it.u })
    }

    @Test
    fun fixedCountCanBeStaticOrLiveAndComposeWithSpawnAndMove() {
        for (live in listOf(false, true)) {
            val runtime = runtime(CurveSampling("vec3(u,t/50,0)", CurveSampling.Fixed(3), live, duration = 5)) {
                copy(birth = mapOf("pos.z" to "3"), motion = mapOf("velocity.x" to "1"))
            }
            runtime.tick()
            val original = runtime.particles.toList()
            runtime.tick()
            assertEquals(original, runtime.particles)
            assertEquals(listOf(0.0, 0.5, 1.0), original.map { it.seed.u })
            assertEquals(listOf(1.0, 1.5, 2.0), original.map { it.x })
            assertTrue(original.all { it.z == 3.0 && it.y == (if (live) 1.0 else 0.0) })
        }
    }

    @Test
    fun newlyVisibleLiveCurveBeginsAtTheElapsedEmitterTime() {
        val runtime = runtime(CurveSampling("vec3(u,t,0)", CurveSampling.Fixed(2), live = true, duration = 200))
        runtime.startCurveAt(199)
        runtime.tick()
        assertTrue(runtime.particles.all { it.y == 9950.0 && it.lifetime == 1 })
        runtime.tick()
        assertTrue(runtime.finished)
    }

    @Test
    fun compiledCurveReportsTheOriginalFormulaError() {
        val curve = CurveSampling("vec3(u, t / (u - 1), 0)", CurveSampling.Fixed(3), live = true, duration = 5)
        val failure = assertFailsWith<LocalizedArgumentException> { curve.initial }
        assertEquals("particledrawing.error.expression.formula_field", failure.text.key)
        assertEquals("sample curve", failure.text.arguments[0])
        assertContains(failure.text.arguments[1].toString(), "division by zero")
    }

    private fun runtime(samples: CurveSampling, configure: ParticleRecipe.() -> ParticleRecipe = { this }): RecipeRuntime {
        val recipe = ParticleRecipe(ProceduralSamples.Curve(samples)).configure()
        recipe.validate()
        return RecipeRuntime(recipe, burst = false)
    }
}
