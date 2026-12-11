package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeNumericCompiler
import work.nekow.particledrawing.animation.recipe.RecipeNumericProgram
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.animation.script.Vec3
import work.nekow.particledrawing.animation.script.parseExpression
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.math.Vec3 as PositionVec3
import java.lang.reflect.Modifier
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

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
    fun branchHeavyBindingsCompileAcrossNumericStageChunks() {
        fun recipe(steps: Int): ParticleRecipe {
            val source = buildString {
                append("{ let v0 = time.ms + sample.u;")
                for (step in 1..steps) {
                    val previous = "v" + (step - 1)
                    val branch = (0 until 8).fold("$previous + 1") { fallback, sample ->
                        "(sample.index == $sample ? $previous + ${sample + 2} : $fallback)"
                    }
                    append(" let v$step = $branch;")
                }
                append(" draw curve vec3(v$steps, sample.u, 0) render points samples 3; }")
            }
            val plan = ParticleComposition.parse(source)
            val batch = plan.batches.single()
            return checkNotNull(batch.toRecipe(plan.lifetime, batch.resolveSeeds { error(it) }))
        }

        for (steps in listOf(4, 24, 48)) {
            val recipe = recipe(steps)
            assertNotNull(RecipeExpressions(recipe).numeric, "$steps chained bindings must compile")
            val numeric = RecipeRuntime(recipe, burst = true)
            val interpreter = RecipeRuntime(recipe, burst = true, preferFast = false)
            repeat(3) { tick ->
                numeric.tick()
                interpreter.tick()
                val time = 50.0 * tick
                val expectedX = listOf(time + 2 * steps, time + 3 * steps + 0.5, time + 4 * steps + 1)
                assertEquals(expectedX, numeric.particles.map { it.x })
                assertEquals(interpreter.particles.map { it.position }, numeric.particles.map { it.position })
            }
        }
    }

    @Test
    fun aSingleOversizedCurveStillDeclinesNumericCompilation() {
        // There are no binding boundaries at which to split this balanced expression.
        var branches = "(t>u?t:u)"
        repeat(10) { branches = "($branches+$branches)" }
        val node = parseExpression("vec3($branches,u,0)")
        assertNull(RecipeNumericProgram.compileCurve(node))

        val inputs = hashMapOf<String, Any?>("t" to 0.5, "u" to 0.25)
        val context = ScriptRuntime.ProcessCtx(0.5, 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, inputs)
        assertEquals(Vec3(512.0, 0.25, 0.0), ScriptRuntime.ExpressionRunner(node).evalAny(context))
    }

    @Test
    fun splitUpdateKeepsRelationalBranchesLazyAndCommitsOutputsAtomically() {
        val bindings = linkedMapOf("v0" to "t + u", "bad" to "sqrt(-1)")
        for (step in 1..40) bindings["v$step"] = "v${step - 1} + (i < $step ? 1 : 2)"
        val outputs = linkedMapOf(
            "pos" to "vec3(v40, bad < 0 ? 1 / (t - t) : 2, bad > 0 ? 1 / (t - t) : 3)",
            "color.g" to "0.25",
            "color.r" to "t == 100 ? 1 / (t - 100) : 0.75",
        )
        val recipe = ParticleRecipe(ParticleSampling.count(1), lets = bindings, birth = outputs, motion = outputs)
        val compiled = assertNotNull(RecipeExpressions(recipe).numeric)
        val privateStaticBlocks = compiled.kernel.updateStage.javaClass.declaredMethods.count {
            Modifier.isPrivate(it.modifiers) && Modifier.isStatic(it.modifiers)
        }
        assertTrue(privateStaticBlocks > 1, "the update should use more than one private static block")

        val runtime = RecipeRuntime(recipe, burst = true, preferFast = false)
        runtime.tick()
        val particle = runtime.particles.single()
        assertTrue(compiled.write(particle, 1, 50.0))
        assertEquals(listOf(90.0, 2.0, 3.0), listOf(particle.x, particle.y, particle.z))

        val initial = particle.regs.copyOf()
        assertFalse(compiled.write(particle, 1, 100.0))
        assertContentEquals(initial, particle.regs)

        assertTrue(compiled.write(particle, 1, 150.0))
        assertEquals(listOf(190.0, 2.0, 3.0), listOf(particle.x, particle.y, particle.z))
        assertEquals(0.75, particle.value("color.r"))
        assertEquals(0.25, particle.value("color.g"))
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
    fun structuralTemplatesKeepEachRecipeLiteralsAndRepeatStride() {
        fun recipe(stride: Int, gain: Double, offset: Double): ParticleRecipe {
            val output = mapOf("pos" to "vec3(u * $gain + $offset, u * sin(t / 1000), band + 1).rotateZ(t / 1000)")
            return ParticleRecipe(
                ParticleSampling.count(9), lifetime = 12,
                lets = linkedMapOf("band" to "floor(i / $stride)"),
                birth = output, motion = output,
            )
        }
        val first = recipe(3, 1.25, 9.0)
        val second = recipe(3, 7.75, -9.0)
        val differentValues = recipe(3, 7.75, 0.0)
        val differentStride = recipe(2, 1.25, 9.0)
        val a = assertNotNull(RecipeExpressions(first).numeric)
        val b = assertNotNull(RecipeExpressions(differentValues).numeric)
        assertSame(a.kernel, b.kernel)
        assertNotSame(a.kernel, assertNotNull(RecipeExpressions(differentStride).numeric).kernel)
        assertTrue(a.kernel.sharedSize > 0)

        val active = listOf(first, differentValues, second, differentStride).map { recipe ->
            RecipeRuntime(recipe, burst = true) to RecipeRuntime(recipe, burst = true, preferFast = false)
        }
        repeat(4) {
            for ((numeric, interpreted) in active) {
                numeric.tick()
                interpreted.tick()
                assertEquals(interpreted.particles.map { it.position }, numeric.particles.map { it.position })
            }
        }
    }

    @Test
    fun vectorMethodsAndMathBuiltinsPreserveDoublePrecision() {
        val formulas = listOf(
            "vec2(u, 2).len2()",
            "vec3(1, u, 3).normalize().y",
            "vec3(1, u, 3).dot(vec3(2, t, -0.4))",
            "vec3(1, u, 3).cross(vec3(2, t, -0.4)).y",
            "vec4(1, u, 3, 9).dist(vec4(2, t, -0.4, 8))",
            "vec2(u, t).angleTo(vec2(1, -2))",
            "vec3(u, t, 1).project(vec3(1, 2, 3)).z",
            "vec3(u, t, 1).reflect(vec3(1, 2, 3)).z",
            "vec3(u, t, 1).translate(1, 2, 3).z",
            "vec3(u, t, 1).scale(vec3(1, 2, 3)).y",
            "color(u, t, 1, 0.5).a",
            "clamp(vec3(u, t, 1), vec3(0, 2, 2), 3).z",
            "(int(mat3(vec3(1.25,2,3), vec3(2,3,4), vec3(4,5,6))) * vec3(1,u,t)).x",
            "(float(mat4(vec4(1,2,3,4), vec4(2,3,4,5), vec4(4,5,6,7), vec4(1,2,3,4))) * vec3(1,u,t)).z",
            "bool(u) ? norm(1, 4) : 1",
            "map_range(u, 0, 1, 2, 3) + remap(t, 0, 1, 9, 4)",
            "noise(u, t, 1) + noise(u, t, 1, -5)",
            "fbm(t, u, 1) + fbm(u, t, 1, 3) + fbm(u, t, 1, 3, 51)",
            "hash(11, 21) + rand(5)",
            "ease_linear(1, 2, u) + ease_in_out(1, 2, u) + ease_out_back(1, 2, u) + ease_in_elastic(1, 2, u)",
        )
        val input = doubleArrayOf(0.375, 1.75)
        val context = ScriptRuntime.ProcessCtx(input[1], 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, mapOf("u" to input[0], "t" to input[1]))
        for (formula in formulas) {
            val node = parseExpression("vec3($formula, 0, 0)")
            val bytecode = assertNotNull(RecipeNumericProgram.compileCurve(node), formula)
            val output = DoubleArray(3)
            bytecode.run(input, output)
            val expected = ScriptRuntime.ExpressionRunner(node).evalAny(context) as Vec3
            assertEquals(expected.x.toRawBits(), output[0].toRawBits(), formula)
        }
    }

    @Test
    fun curveKernelsAreSharedByParsedStructure() {
        val first = assertNotNull(RecipeNumericProgram.compileCurve(parseExpression("vec3(u, t, 0)")))
        assertSame(first, RecipeNumericProgram.compileCurve(parseExpression(" vec3( u,t,0.0 ) ")))
        assertNotSame(first, assertNotNull(RecipeNumericProgram.compileCurve(parseExpression("vec3(t,u,0)"))))
        assertNull(RecipeNumericProgram.compileCurve(parseExpression("u + t")))
        assertNull(RecipeNumericProgram.compileCurve(parseExpression("u+t")))
    }

    @Test
    fun composeVectorLengthsCompileAndMatchTheInterpreter() {
        val plan = ParticleComposition.parse("""
            {
                let edge = vec2(sample.index + 3, -4)
                let point = sample.index == 0 ? vec3(0,0,0) : vec3(-2, time.s, 4)
                let extra = vec4(-1, 2, -2, 4) * 2
                draw curve vec3(length(edge), math.length(point), extra.len()) render points samples 2
                life 4
            }
        """.trimIndent())
        val batch = plan.batches.single()
        val recipe = checkNotNull(batch.toRecipe(plan.lifetime, batch.resolveSeeds { error(it) }))
        assertNotNull(RecipeExpressions(recipe).numeric)

        val numeric = RecipeRuntime(recipe, burst = true)
        val interpreted = RecipeRuntime(recipe, burst = true, preferFast = false)
        repeat(plan.lifetime) { tick ->
            numeric.tick()
            interpreted.tick()
            val positions = numeric.particles.map { it.position }
            assertEquals(interpreted.particles.map { it.position }, positions)
            assertEquals(PositionVec3(5.0, 0.0, 10.0), positions.first())
            val time = tick / 20.0
            assertEquals(sqrt(4.0 + time * time + 16.0), positions.last().y)
        }
    }

    @Test
    fun numericLengthPreservesNonfiniteResultsAndDeclinesInvalidCalls() {
        val node = parseExpression("vec3(vec2(0,0).len(), vec3(1e308,0,0).len(), vec4(sqrt(-1),0,0,0).len())")
        val curve = assertNotNull(RecipeNumericProgram.compileCurve(node))
        val outputs = DoubleArray(3)
        curve.run(doubleArrayOf(0.0, 0.0), outputs)
        assertEquals(0.0, outputs[0])
        assertEquals(Double.POSITIVE_INFINITY, outputs[1])
        assertTrue(outputs[2].isNaN())
        assertNull(RecipeNumericProgram.compileCurve(parseExpression("vec3((1).len(),0,0)")))
        assertNull(RecipeNumericProgram.compileCurve(parseExpression("vec3(color(0,0,0,0).lerp(color(1,1,1,1),0.5).r,0,0)")))
        assertNull(RecipeNumericProgram.compileCurve(parseExpression("vec3(vec3(1,2,3).len(1),0,0)")))
    }
}
