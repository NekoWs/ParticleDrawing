package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

class PrismLogoNumericTest {
    @Test
    fun fullCompositionCompilesEveryDrawAndMatchesTheInterpreter() {
        val script = checkNotNull(javaClass.getResourceAsStream("/editor-fixture/pdraw-prism-logo-3d.txt"))
            .bufferedReader().useLines { lines ->
                lines.filterNot { it.trimStart().startsWith("#") }
                    .joinToString(" ") { it.trimEnd().removeSuffix("\\") }
            }
        val plan = ParticleComposition.parse(script.substring(script.indexOf('{')))
        val recipes = plan.batches.map { batch ->
            checkNotNull(batch.toRecipe(plan.lifetime, batch.resolveSeeds { error(it) }))
        }
        val sampleCounts = listOf(48, 528, 1440, 288, 168, 96, 8, 8, 144, 48, 294, 56, 54, 10, 42)
        assertEquals(sampleCounts, recipes.map { it.seeds.size })
        assertEquals(3_232, recipes.sumOf { it.seeds.size })
        assertEquals(208, plan.lifetime)

        val checkpoints = setOf(0, 25, 50, 80, 104, 120, 160, 190, 205, 207)
        for ((index, recipe) in recipes.withIndex()) {
            val draw = "draw ${index + 1}"
            val compiled = assertNotNull(RecipeExpressions(recipe).numeric, "$draw must compile its numeric stages")
            val numeric = RecipeRuntime(recipe, burst = true)
            val interpreted = RecipeRuntime(recipe, burst = true, preferFast = false)
            val scratch = ArrayList<RecipeRuntime.Particle>(sampleCounts[index])
            repeat(plan.lifetime) { tick ->
                numeric.tick()
                interpreted.tick()

                val frame = "$draw at tick $tick"
                val time = tick * 50.0
                assertEquals(sampleCounts[index], numeric.particles.size, frame)
                if (tick == 0) {
                    for (particle in numeric.particles) {
                        scratch += RecipeRuntime.Particle(
                            particle.index, particle.seed, particle.lifetime, particle.regs.copyOf(), particle.slots,
                        )
                    }
                }
                for ((slot, particle) in numeric.particles.withIndex()) {
                    val sample = scratch[slot]
                    check(sample.index == particle.index) { "$frame changed sample order" }
                    particle.regs.copyInto(sample.regs)
                    sample.age = particle.age
                    if (!compiled.write(sample, scratch.size, time)) fail("$frame, sample ${sample.index} must run numerically")
                }
                if (tick !in checkpoints) return@repeat

                assertEquals(interpreted.particles.size, numeric.particles.size, frame)
                for ((expected, actual) in interpreted.particles.zip(numeric.particles)) {
                    val sample = "$frame, sample ${expected.index}"
                    assertEquals(expected.index, actual.index, sample)
                    assertEquals(expected.age, actual.age, sample)
                    assertEquals(expected.lifetime, actual.lifetime, sample)
                    assertClose(expected.x, actual.x, "$sample pos.x")
                    assertClose(expected.y, actual.y, "$sample pos.y")
                    assertClose(expected.z, actual.z, "$sample pos.z")
                    for (field in appearanceFields) {
                        assertClose(expected.value(field), actual.value(field), "$sample $field")
                    }
                }
            }
        }
    }

    private fun assertClose(expected: Double, actual: Double, sample: String) {
        assertTrue(expected.isFinite() && actual.isFinite(), sample)
        assertEquals(expected.toBits(), actual.toBits(), "$sample expected $expected, actual $actual")
    }

    private val appearanceFields = listOf("color.r", "color.g", "color.b", "color.a", "scale")
}
