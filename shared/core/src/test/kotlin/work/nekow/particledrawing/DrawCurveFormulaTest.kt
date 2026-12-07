package work.nekow.particledrawing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import work.nekow.particledrawing.animation.recipe.ParticleBlockReader
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.script.Vec3
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling

class DrawCurveFormulaTest {
    @Test
    fun curveBindsStandaloneAndSampleCoordinates() {
        val expressions = RecipeExpressions(ParticleRecipe(ParticleSampling.count(1)))
        val formula = "vec3(sample.index + i, sample.u + u, sample.count + n)"
        val evaluate = expressions.drawVector(formula, curve = true)
        assertEquals(listOf(Vec3(0.0, 0.0, 6.0), Vec3(2.0, 1.0, 6.0), Vec3(4.0, 2.0, 6.0)),
            List(3) { evaluate(it, 3, it / 2.0) })
        assertFailsWith<IllegalArgumentException> { expressions.drawVector(formula) }
    }

    @Test
    fun drawFormulaEndsBeforeCommandModifiers() {
        val code = "(vec3(sample.u, /* life 5 */ 0, 0)) * 2"
        val source = "$code life 30 then delay 1"
        val end = ParticleBlockReader.drawFormulaEnd(source, 0, setOf("life", "then"))
        assertEquals(code, source.substring(0, end).trimEnd())
    }
}
