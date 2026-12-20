package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RecipeAlphaTest {
    private val alpha = ParticleCurve.alpha(CurveKey.at(0, 0.5), CurveKey.at(4, 0))
    private val size = ParticleCurve.scale(CurveKey.at(0, 2))
    private val initial = ParticleRecipe(ParticleSampling.count(1), birth = mapOf("color.a" to "0.5"),
        lifeCurve = ParticleLifeCurve.of(alpha, size))

    @Test fun absoluteAlphaReplacesOnlyRequestedChannels() {
        val absolute = initial.withAbsoluteAlpha(ParticleLifeCurve.of(alpha))
        assertEquals(listOf(size, alpha), absolute.lifeCurve!!.curves)
        for (fast in listOf(true, false)) {
            assertEquals(0.25, opacity(initial, fast))
            assertEquals(0.5, opacity(absolute, fast))
            assertEquals(0.0, opacity(initial.copy(birth = mapOf("color.a" to "0")), fast))
            for (color in listOf("vec4(0.25,0.5,1,0.2)", "color(0.25,0.5,1,0.2)", "hsv(220/360,0.75,1)")) {
                val recipe = initial.copy(birth = mapOf("color" to color))
                    .withAbsoluteAlpha(ParticleLifeCurve.of(alpha))
                assertEquals(0.5, opacity(recipe, fast))
                val runtime = RecipeRuntime(recipe, burst = true, preferFast = fast)
                runtime.tick()
                val p = runtime.particles.single()
                assertEquals(0.25, p.value("color.r"), 1e-6)
                assertEquals(0.5, p.value("color.g"), 1e-6)
                assertEquals(1.0, p.value("color.b"), 1e-6)
            }
        }
        assertFailsWith<IllegalArgumentException> { initial.withAbsoluteAlpha(ParticleLifeCurve.of(size)) }
    }

    private fun opacity(recipe: ParticleRecipe, fast: Boolean): Double {
        val runtime = RecipeRuntime(recipe, burst = true, preferFast = fast)
        runtime.tick()
        return runtime.particles.single().value("color.a") * recipe.lifeCurve!!.valueAt(CurveChannel.ALPHA, 0f)
    }
}
