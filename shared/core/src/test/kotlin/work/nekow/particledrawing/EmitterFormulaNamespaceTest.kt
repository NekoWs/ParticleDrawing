package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.api.CurveSampling
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.math.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class EmitterFormulaNamespaceTest {
    @Test
    fun coordinateConstructorsUseTheSameAxesInBothEvaluators() {
        val theta = Math.PI / 2
        val phi = Math.PI / 6
        val expected = listOf(
            "polar(r, theta)" to Vec3(2 * cos(theta), 0.0, 2 * sin(theta)),
            "math.polar(r, theta, phi)" to Vec3(2 * cos(theta), phi, 2 * sin(theta)),
            "math.spherical(r, theta, phi)" to Vec3(2 * cos(phi) * cos(theta), 2 * sin(phi), 2 * cos(phi) * sin(theta)),
        )
        for ((formula, position) in expected) {
            val recipe = ParticleRecipe(
                ParticleSampling.count(1),
                lets = linkedMapOf("r" to "2", "theta" to "PI / 2", "phi" to "PI / 6"),
                birth = mapOf("pos" to formula),
                motion = mapOf("pos" to formula),
            )
            assertNotNull(RecipeExpressions(recipe).numeric, formula)
            for (preferFast in listOf(true, false)) {
                val runtime = RecipeRuntime(recipe, burst = true, preferFast = preferFast)
                runtime.tick()
                assertEquals(position, runtime.particles.single().position, "$formula preferFast=$preferFast")
            }
        }
        for (invalid in listOf("polar(2)", "polar(2, 0, 3, 4)", "spherical(2, 0)", "math.spherical(2, 0, 0, 1)")) {
            assertFailsWith<IllegalArgumentException>(invalid) {
                RecipeExpressions(ParticleRecipe(ParticleSampling.count(1), birth = mapOf("pos" to invalid)))
            }
        }
    }

    @Test
    fun recipeEqualityComparesBooleansWithNumericValues() {
        val samples = ParticleSampling.gridSequence(Vec3(-1.0, 0.0, 0.0), Vec3(1.0, 0.0, 0.0), 1.0)
        val scalar = ParticleRecipe(samples, rate = 3, where = "(1 == true) && (false == 0) && (true != 2)")
        val nested = scalar.copy(where = "((pos.x > 0) && (pos.x < 2)) != 0")
        assertNotNull(RecipeExpressions(scalar).fast)
        for (preferFast in listOf(true, false)) {
            val all = RecipeRuntime(scalar, burst = true, preferFast = preferFast)
            all.tick()
            assertEquals(3, all.particles.size, "preferFast=$preferFast")
            val filtered = RecipeRuntime(nested, burst = true, preferFast = preferFast)
            filtered.tick()
            assertEquals(listOf(Vec3(1.0, 0.0, 0.0)), filtered.particles.map { it.position })
        }

        val script = ScriptRuntime.ExpressionRunner("(false == 0) ? 1 : 0")
        val context = ScriptRuntime.ProcessCtx(0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, emptyMap())
        assertEquals(0.0, script.eval(context))
    }

    @Test
    fun legacyRecipeReadsLocalNamesAndDottedFieldsInBothEvaluators() {
        val recipe = ParticleRecipe(
            seeds = listOf(ParticleSeed(Vec3.ZERO, localIndex = 11), ParticleSeed(Vec3.ZERO, u = 1.0, localIndex = 12)),
            rate = 2,
            lets = linkedMapOf("i" to "1", "age" to "2", "sin" to "3", "scale" to "4"),
            birth = mapOf("pos" to """
                vec3(
                    i + sample.ordinal + sample.index,
                    age + particle.ageTicks + sin + math.sin(math.pi / 2),
                    scale + particle.scale + sample.u + sample.count
                )
            """.trimIndent()),
        )
        assertNotNull(RecipeExpressions(recipe).fast)
        for (preferFast in listOf(true, false)) {
            val runtime = RecipeRuntime(recipe, burst = true, preferFast = preferFast)
            runtime.tick()
            assertEquals(listOf(Vec3(12.0, 6.0, 7.0), Vec3(14.0, 6.0, 8.0)),
                runtime.particles.map { it.position }, "preferFast=$preferFast")
        }
    }

    @Test
    fun persistentVariablesAndStateKeepSeparateSlotsFromTheLegacyClockAndIndex() {
        val recipe = ParticleRecipe(
            ParticleSampling.countSequence(2),
            rate = 2,
            variables = mapOf("t" to 10.0, "pos" to 20.0),
            emitterUpdate = mapOf("t" to "t + time.deltaTicks", "pos" to "pos + 1"),
            state = mapOf("i" to 2.0),
            birth = mapOf("pos" to "vec3(i + sample.ordinal, t + pos, time.ms)"),
            motion = mapOf("i" to "i + 1", "pos" to "vec3(i + sample.ordinal, t + pos, time.ms)"),
        )
        assertNotNull(RecipeExpressions(recipe).fast)
        for (preferFast in listOf(true, false)) {
            val runtime = RecipeRuntime(recipe, burst = true, preferFast = preferFast)
            runtime.tick()
            assertEquals(listOf(Vec3(2.0, 32.0, 0.0), Vec3(3.0, 32.0, 0.0)),
                runtime.particles.map { it.position }, "preferFast=$preferFast")
            runtime.tick()
            runtime.tick()
            assertEquals(listOf(Vec3(3.0, 36.0, 100.0), Vec3(4.0, 36.0, 100.0)),
                runtime.particles.map { it.position }, "preferFast=$preferFast")
        }
    }

    @Test
    fun phasedLocalsCanReuseBareClockAndSampleNamesAndConstantsCannotBeRedefined() {
        val plan = ParticleEmitterBlock.parse("""{
          emit burst count 1; life 20 ticks;
          init {
            let time = 2;
            let sample = 3;
            let sin = 4;
            pos = vec3(time + time.s, sample + sample.index, sin + sin(math.pi / 2));
          }
        }""")
        val runtime = RecipeRuntime(ParticleRecipe(
            ParticleSampling.countSequence(plan.seedCount),
            rate = plan.rate,
            lifetime = plan.life,
            state = plan.state,
            birth = plan.birth,
            motion = plan.motion,
            phases = plan.phases,
        ), burst = true)
        runtime.tick()
        assertEquals(Vec3(2.0, 3.0, 5.0), runtime.particles.single().position)
        assertFailsWith<IllegalArgumentException> {
            ParticleEmitterBlock.parse("{ emit burst count 1; init { let PI = 2; } }")
        }
    }

    @Test
    fun phasedSampleAndClockDoNotReadSameNamedState() {
        val plan = ParticleEmitterBlock.parse("""{
            emit burst count 2;
            state { i = 10; t = 10; }
            frame { pos = vec3(sample.index, time.ms, rand01(0)); }
        }""")
        val runtime = RecipeRuntime(ParticleRecipe(
            ParticleSampling.countSequence(plan.seedCount),
            rate = plan.rate,
            lifetime = plan.life,
            state = plan.state,
            birth = plan.birth,
            motion = plan.motion,
            phases = plan.phases,
        ), burst = true)
        runtime.tick()
        val outputs = runtime.particles.map { runtime.frameValues(it, 0f).toMap() }
        assertEquals(listOf(0.0, 1.0), outputs.map { it["pos.x"] })
        assertEquals(listOf(0.0, 0.0), outputs.map { it["pos.y"] })
        assertEquals(2, outputs.map { it["pos.z"] }.distinct().size)
    }

    @Test
    fun sampleCurveOnlyBindsInputsKnownForAdaptiveProbes() {
        val sampling = CurveSampling("vec3(sample.u, time.s, math.sin(math.pi / 2))",
            CurveSampling.Fixed(2), live = true, duration = 20)
        assertEquals(listOf(Vec3(0.0, 0.5, 1.0), Vec3(1.0, 0.5, 1.0)),
            sampling.cursor().sample(500.0).seeds.map { it.position })
    }
}
