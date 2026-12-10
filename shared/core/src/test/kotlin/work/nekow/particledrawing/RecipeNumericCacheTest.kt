package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeNumericCompiler
import work.nekow.particledrawing.animation.recipe.RecipeNumericProgram
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.animation.script.parseExpression
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class RecipeNumericCacheTest {
    @Test
    fun separatelyParsedRecipesShareKernelsAndKeepTheirOwnScratch() {
        fun recipe(count: Int, position: String) = ParticleRecipe(
            ParticleSampling.count(count), lifetime = 100,
            lets = linkedMapOf("timeOffset" to "vec3(t, 2, 3)", "sampleOffset" to "vec3(u, i, i)"),
            birth = mapOf("pos" to position), motion = mapOf("pos" to position),
        )
        val first = recipe(3, "timeOffset + sampleOffset")
        val second = recipe(5, "timeOffset+sampleOffset")
        val a = assertNotNull(RecipeExpressions(first).numeric)
        val b = assertNotNull(RecipeExpressions(second).numeric)
        assertNotSame(a, b)
        assertSame(a.kernel, b.kernel)

        val fastA = RecipeRuntime(first, burst = true)
        val fastB = RecipeRuntime(second, burst = true)
        val slowA = RecipeRuntime(first, burst = true, preferFast = false)
        val slowB = RecipeRuntime(second, burst = true, preferFast = false)
        repeat(5) {
            fastA.tick()
            fastA.tick()
            slowA.tick()
            slowA.tick()
            fastB.tick()
            slowB.tick()
            assertEquals(slowA.particles.map { it.position }, fastA.particles.map { it.position })
            assertEquals(slowB.particles.map { it.position }, fastB.particles.map { it.position })
        }
    }

    @Test
    fun cacheKeyIncludesLetScopeAndOutputLayout() {
        fun compile(scope: RecipeNumericCompiler.Scope, register: Int, firstName: String) =
            assertNotNull(RecipeNumericProgram.compile(
                listOf(RecipeNumericCompiler.NumericLet("v0", parseExpression("vec3(u, 2, 3)"), scope)),
                listOf(RecipeExpressions.OutputGroup(arrayOf(firstName, "y", "z"), intArrayOf(0, 1, 2),
                    ScriptRuntime.ExpressionRunner("v0")).also { it.registers = intArrayOf(register, 1, 2) }),
            )).kernel

        val sample = RecipeNumericCompiler.Scope.SAMPLE
        val original = compile(sample, 0, "x")
        assertSame(original, compile(sample, 0, "x"))
        assertNotSame(original, compile(sample, 3, "x"))
        assertNotSame(original, compile(sample, 0, "color.r"))
        assertNotSame(original, compile(RecipeNumericCompiler.Scope.UPDATE, 0, "x"))
    }

    @Test
    fun curveKernelsAreSharedByParsedStructure() {
        val first = assertNotNull(RecipeNumericProgram.compileCurve(parseExpression("vec3(u, t, 0)")))
        assertSame(first, RecipeNumericProgram.compileCurve(parseExpression(" vec3( u,t,0.0 ) ")))
        assertNotSame(first, assertNotNull(RecipeNumericProgram.compileCurve(parseExpression("vec3(t,u,0)"))))
        assertNull(RecipeNumericProgram.compileCurve(parseExpression("u + t")))
        assertNull(RecipeNumericProgram.compileCurve(parseExpression("u+t")))
    }
}
