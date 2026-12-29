package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.ParticleSceneMaterial
import kotlin.math.floor
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ParticleEmitterBlockTest {
    @Test
    fun frameOutputCanBeInvalidWithoutChangingTheSimulation() {
        val runtime = runtime("""{
          emit burst count 2; life 3 ticks;
          frame {
            let result = pow(sample.index + time.s - 0.01, 2.2);
            pos.x = result; color.a = sqrt(-1); scale = -exp(1000);
          }
        }""")
        runtime.tick()
        val (invalid, valid) = runtime.particles
        val frame = runtime.frameValues(invalid, 0f)
        assertTrue(frame.getValue("pos.x").isNaN())
        assertEquals(0.0, frame["color.a"])
        assertEquals(0.0, frame["scale"])
        assertTrue(runtime.frameValues(valid, 0f).getValue("pos.x").isFinite())
        assertTrue(runtime.frameValues(invalid, 0.5f).getValue("pos.x").isFinite())
        assertEquals(0.0, invalid.x)
        assertEquals(1.0, invalid.value("color.a"))
        assertEquals(0, invalid.age)
    }

    @Test
    fun stableRandomAndTypedInitBindingsAreIndependentOfRenderFrequency() {
        val runtime = runtime("""
            {
              emit burst count 3; life 12 ticks;
              init {
                let start = vec3(time.ms, sample.index, rand01(3));
                let radius = mix(0.65, 1.55, start.z);
                pos.y = 2;
                color = rgb(1,0.5,0.7);
              }
              state { ageCount = radius; second = 1; }
              tick { let step = 0.25; ageCount = second + step; second = ageCount; }
              frame {
                let reveal = min(1, time.s * 10);
                pos = vec3(start.x + time.ms, start.y + ageCount, start.z);
                color.a = reveal;
              }
              look { color = rgb(0.9, 0.1, 0.5); size 0.784; alpha = 0.9; glow additive; }
            }
        """.trimIndent())
        runtime.tick()
        for ((index, p) in runtime.particles.withIndex()) {
            val noise = sin((index + 1) * 12.9898 + 4 * 78.233) * 43758.5453
            val roll = noise - floor(noise)
            val initial = 0.65 + 0.90 * roll
            assertEquals(initial, p.value("ageCount"), 1e-9)
            assertEquals(2.0, p.y)
            assertEquals(1.0, p.value("color.r"))
            val first = runtime.frameValues(p, 0f).toMap()
            assertEquals(0.0, first.getValue("pos.x"))
            assertEquals(0.0, first.getValue("color.a"))
            assertEquals(0.9, first.getValue("color.r"))
            val half = runtime.frameValues(p, 0.5f).toMap()
            assertEquals(25.0, half.getValue("pos.x"))
            assertEquals(index + initial, half.getValue("pos.y"), 1e-9)
            assertEquals(roll, half.getValue("pos.z"), 1e-9)
            assertEquals(0.25, half.getValue("color.a"))
            repeat(10) { assertEquals(half, runtime.frameValues(p, 0.5f)) }
            assertEquals(2.0, p.y)
            assertEquals(initial, p.value("ageCount"), 1e-9)
        }
        runtime.tick()
        val first = runtime.particles.first()
        assertEquals(1.25, first.value("ageCount"))
        assertTrue(first.value("second") in 0.65..1.55)
        assertEquals(75.0, runtime.frameValues(first, 0.5f).getValue("pos.x"))
    }

    @Test
    fun streamBirthsUseGlobalClockAndTheirOwnIndexAndRespectAliveCap() {
        val runtime = runtime("""{
          emit stream rate 2 max 3; life 2 ticks;
          init { let born = time.ms; }
          frame { pos = vec3(time.ms - born, sample.index, sample.u); }
        }""")
        runtime.tick()
        assertEquals(listOf(0L, 1L), runtime.particles.map { it.index })
        runtime.tick()
        assertEquals(listOf(0L, 1L, 2L), runtime.particles.map { it.index })
        assertEquals(listOf(75.0, 75.0, 25.0), runtime.particles.map {
            runtime.frameValues(it, 0.5f).getValue("pos.x")
        })
        assertEquals(2.0, runtime.frameValues(runtime.particles.last(), 0f).getValue("pos.y"))
        runtime.tick()
        assertEquals(listOf(2L, 3L, 4L), runtime.particles.map { it.index })
    }

    @Test
    fun bloomChoicesAreSharedByBothLookBlocks() {
        val look = "{ look { bloom "
        val keys = listOf("auto", "native", "custom")
        for (complete in listOf(ParticleEmitterBlock::completion, ParticleComposition::completion)) {
            assertEquals(look.length to keys, complete(look))
            assertEquals(look.length to listOf("native"), complete(look + "nat"))
        }
        fun emit(paint: String) = ParticleEmitterBlock.parse("{ emit burst count 1; look { $paint; } }")
        val dot = "draw dot render points samples 1"
        for (mode in ParticleBloomMode.entries) {
            val paint = "emission 1.6; bloom ${mode.key}"
            val expected = ParticleSceneMaterial(emission = 1.6f, bloom = mode)
            assertEquals(expected, emit(paint).toRecipe().visual.sceneMaterial)
            val plan = ParticleComposition.parse("{ look { $paint; } $dot; $dot { look { bloom auto; } } }")
            val appearances = plan.batches.map {
                it.toRecipe(40, ParticleSampling.countSequence(1))!!.visual.sceneMaterial
            }
            assertEquals(listOf(expected, ParticleSceneMaterial(emission = 1.6f)), appearances)
        }
        for (invalid in listOf("bloom wrong", "bloom auto; bloom native")) {
            assertFailsWith<IllegalArgumentException> { emit(invalid) }
            assertFailsWith<IllegalArgumentException> { ParticleComposition.parse("{ look { $invalid; } $dot; }") }
        }
    }

    @Test
    fun parsedAppearanceSurvivesRecipeCompilation() {
        val plan = ParticleEmitterBlock.parse("""{
          emit burst count 2;
          look { texture particledrawing:builtin/keyframe_glow;
                 size 0.784; glow additive; depth_fade 2; emission 1.5; }
        } dryrun""")
        val recipe = plan.toRecipe()
        assertTrue(plan.dryRun)
        assertEquals(2, recipe.seeds.size)
        assertEquals("particledrawing:builtin/keyframe_glow", recipe.visual.texture)
        assertEquals(0.784f, recipe.visual.scaleW)
        assertEquals(0.784f, recipe.visual.scaleH)
        assertTrue(recipe.visual.worldUnits)
        assertTrue(recipe.visual.glowing)
        assertTrue(recipe.visual.additive)
        assertEquals(ParticleSceneMaterial(depthFade = 2f, emission = 1.5f), recipe.visual.sceneMaterial)
    }

    @Test
    fun rejectsCrossPhaseWritesAndInvalidStableRandomChannels() {
        for (body in listOf(
            "{ emit burst count 0 }",
            "{ emit stream rate 2 max 3; tick { undeclared = 1; } }",
            "{ emit burst count 1; state { counter = 0; }; frame { counter = 1; } }",
        )) assertFailsWith<IllegalArgumentException>(body) { ParticleEmitterBlock.parse(body) }
        for (body in listOf(
            "{ emit burst count 1; init { let invalid = rand01(-1); } }",
            "{ emit burst count 1; frame { pos.y = rand01(sample.index); } }",
            "{ emit burst count 1; tick { let discarded = 1; }; frame { scale = discarded; } }",
        )) assertFails(body) { runtime(body) }
    }

    private fun runtime(body: String): RecipeRuntime {
        val plan = ParticleEmitterBlock.parse(body)
        return RecipeRuntime(plan.toRecipe(), plan.burst)
    }
}
