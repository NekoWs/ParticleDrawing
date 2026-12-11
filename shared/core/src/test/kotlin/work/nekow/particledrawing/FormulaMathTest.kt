package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeNumericCompiler
import work.nekow.particledrawing.animation.recipe.RecipeNumericProgram
import work.nekow.particledrawing.animation.script.BuiltinRegistry
import work.nekow.particledrawing.animation.script.CommandFormulaNames
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.animation.script.Vec2
import work.nekow.particledrawing.animation.script.Vec3
import work.nekow.particledrawing.animation.script.Vec4
import work.nekow.particledrawing.animation.script.bindFormulaMembers
import work.nekow.particledrawing.animation.script.parseExpression
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FormulaMathTest {
    private val ctx = ScriptRuntime.ProcessCtx(0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, emptyMap())

    @Test
    fun generatedHelpersMatchInterpreterForEachShapeAndAlias() {
        val cases = listOf(
            "hypot(3,4)" to 5.0,
            "math.hypot(2,3,6)" to 7.0,
            "hypot(1e308,1e308)" to Double.POSITIVE_INFINITY,
            "length(vec2(3,4))" to 5.0,
            "math.length(vec3(2,3,6))" to 7.0,
            "length(vec4(1,2,2,4))" to 5.0,
            "distance(vec2(-1,0),vec2(2,4))" to 5.0,
            "math.distance(vec3(1,2,3),vec3(3,5,9))" to 7.0,
            "distance(vec4(1,2,3,4),vec4(2,4,5,8))" to 5.0,
            "math.hsv(-1/3,1,1)" to Vec3(0.0, 0.0, 1.0),
            "hsv(0.5,2,0.5)" to Vec3(0.0, 0.5, 0.5),
            "mix(rgb(0,0.25,1),math.rgb(1,0.75,0),0.25)" to Vec3(0.25, 0.375, 0.75),
            "bezier(0,2,0,0.5)" to 1.0,
            "math.bezier(0,0,0,1,2)" to 8.0,
            "math.bezier(vec2(0,0),vec2(1,2),vec2(2,0),0.5)" to Vec2(1.0, 1.0),
            "bezier(vec4(0,0,0,0),vec4(0,0,0,0),vec4(0,0,0,0),vec4(8,16,24,32),0.5)" to Vec4(1.0, 2.0, 3.0, 4.0),
        )
        for ((source, expected) in cases) {
            assertEquals(expected, ScriptRuntime.ExpressionRunner(source).evalAny(ctx), source)
            val node = parseExpression(source).bindFormulaMembers(
                methodFunction = { CommandFormulaNames.mathFunction(it, BuiltinRegistry.names) },
            ) { _, _ -> null }
            val compiled = assertNotNull(
                RecipeNumericProgram.compileExpression(node, emptyMap(), RecipeNumericCompiler.Result.VALUE), source,
            )
            val values = DoubleArray(compiled.outputWidth)
            compiled.run(DoubleArray(0), values)
            assertEquals(expected, compiled.decode(values), source)
        }
    }

    @Test
    fun invalidHelperCallsAreRejected() {
        for (source in listOf(
            "hypot(1)", "hypot(1,2,3,4)", "hypot(vec2(1,2),3)", "length(2)", "length(vec2(1,2),3)",
            "distance(vec2(1,2),vec3(1,2,3))", "distance(1,2)", "hsv(1,2)", "hsv(1,true,3)", "length(3+4)",
            "bezier(vec2(1,2),vec3(2,3,4),vec2(0,0),0.5)", "bezier(1,2,3,true)", "bezier(1,2,3)",
        )) {
            assertFailsWith<ScriptException>(source) { ScriptRuntime.ExpressionRunner(source).evalAny(ctx) }
            assertFailsWith<ScriptException>(source) {
                parseExpression(source).bindFormulaMembers { _, _ -> null }
            }
            assertEquals(null, RecipeNumericProgram.compileExpression(
                parseExpression(source), emptyMap(), RecipeNumericCompiler.Result.VALUE,
            ), source)
        }
    }

    @Test
    fun adaptiveComposeProbeUsesGeneratedCurveWithTypedDefinitions() {
        val probe = RecipeExpressions.ComposeCurveProbe(
            linkedMapOf("middle" to "vec3(1, length(vec2(0,1)), 0)"),
            "math.bezier(vec3(0,0,0), middle, vec3(2,0,0), ${RecipeExpressions.COMPOSE_PARAMETER})",
        )
        assertTrue(probe.usesNumericProbe)
        assertEquals(work.nekow.particledrawing.math.Vec3(1.0, 0.5, 0.0), probe.point(0.5))
    }

    @Test
    fun phaseFormulaUsesTypedJvmInputsForCapturedLets() {
        val recipe = ParticleEmitterBlock.parse("""{
            emit burst count 1;
            init { let source = vec2(3,4); pos = vec3(length(source),math.hypot(2,3,6),0); }
        }""").toRecipe()
        fun evaluate(expressions: RecipeExpressions): Map<String, Double> {
            expressions.prepare(emptyMap(), 0.0, 1.0, 0.0, 0.0, 1.0, 0.0, 20.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, emptyMap())
            expressions.captureInit()
            return expressions.evaluate(expressions.birth)
        }
        val compiled = RecipeExpressions(recipe, preferFast = true)
        val interpreted = RecipeExpressions(recipe, preferFast = false)
        assertEquals(mapOf("pos.x" to 5.0, "pos.y" to 7.0, "pos.z" to 0.0), evaluate(compiled))
        assertEquals(evaluate(interpreted), evaluate(compiled))
        assertTrue(compiled.birth.single().runner.usesNumeric)
    }
}
