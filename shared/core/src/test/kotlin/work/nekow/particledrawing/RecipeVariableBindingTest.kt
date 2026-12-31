package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import kotlin.test.*

class RecipeVariableBindingTest {
    @Test
    fun signedZeroInitialValueResetsEmitterForLiveParticlesAndNewBirths() {
        for (old in listOf(0.0, -0.0)) for (fast in listOf(true, false)) for (rebind in listOf(true, false)) {
            if (rebind && !fast) continue
            val outputs = mapOf("pos.x" to "atan2(gain,-1)", "pos.y" to "counter")
            val recipe = ParticleRecipe(ParticleSampling.count(4), rate = 1, maxAlive = 4,
                variables = mapOf("gain" to old, "counter" to old),
                emitterUpdate = mapOf("gain" to "gain", "counter" to "counter+1"),
                birth = outputs, motion = outputs)
            val runtime = RecipeRuntime(recipe, false, preferFast = fast)
            fun change(value: Double) {
                val next = mapOf("gain" to value, "counter" to value)
                if (rebind) assertTrue(runtime.rebindVariables(next))
                else runtime.update(recipe.copy(variables = next))
            }
            runtime.tick()
            change(old)
            runtime.tick()
            assertEquals(2.0, runtime.particles.first().y)
            change(-old)
            val expected = if (old.toRawBits() == 0L) -Math.PI else Math.PI
            assertEquals(1, runtime.edit("i==0", outputs, false))
            assertEquals(expected, runtime.particles.first().x)
            assertEquals((-old).toRawBits(), runtime.particles.first().y.toRawBits())
            runtime.tick()
            assertEquals(3, runtime.particles.size)
            for (p in runtime.particles) {
                assertEquals(expected, p.x)
                assertEquals(1.0, p.y)
            }
        }
    }

    private val spec = ParticleRecipe(
        ParticleSampling.count(16), rate = 4, maxAlive = 16, lifetime = 4,
        variables = mapOf("target" to 0.25, "counter" to 2.0),
        emitterUpdate = mapOf("counter" to "counter + 1"),
        lets = mapOf("gain" to "target + 0.25"),
        where = "i % 3 < target * 4", kill = "age > 1 && target < 0.1",
        birth = mapOf("pos.x" to "0.25 + target + gain", "pos.y" to "target * counter"),
        motion = mapOf("pos.x" to "gain * u + target * target", "pos.y" to "counter * 0.25"),
    )

    @Test
    fun repeatedChangesMatchFullUpdateForLiveParticlesAndNewBirths() {
        val control = RecipeRuntime(spec, false)
        val bound = RecipeRuntime(spec, false)
        val slots = bound.slots
        repeat(20) { step ->
            val target = (step % 4) * 0.25
            val updates = mapOf("target" to target, "counter" to if (step >= 8) 7.0 else 2.0)
            assertTrue(bound.rebindVariables(updates))
            assertSame(slots, bound.slots)
            control.update(control.recipe.copy(variables = control.recipe.variables + updates))
            assertEquals(control.recipe, bound.recipe)
            if (step == 5) {
                val selector = "target == 0.25 && i % 2 == 0"
                val outputs = mapOf("pos.z" to "target + 1.5")
                assertEquals(control.edit(selector, outputs, false), bound.edit(selector, outputs, false))
            }
            control.tick()
            bound.tick()
            assertEquals(control.particles.map { it.index }, bound.particles.map { it.index })
            for (i in control.particles.indices) {
                assertContentEquals(control.particles[i].regs, bound.particles[i].regs)
            }
        }
    }

    @Test
    fun changesAreVisibleBeforeTheNextTickAndDoNotAffectCapturedMotion() {
        val base = spec.copy(rate = 16, where = "true", kill = "false", lifetime = -1)
        val runtime = RecipeRuntime(base, true)
        runtime.tick()
        assertEquals(1, runtime.motionWhere("i == 0", mapOf("pos.z" to "target")))
        assertTrue(runtime.rebindVariables(mapOf("target" to 1.5)))
        assertEquals(15, runtime.edit("target == 1.5 && i > 0", mapOf("pos.z" to "target"), false))
        assertEquals(1.5, runtime.particles.last().z)
        assertTrue(runtime.rebindVariables(mapOf("target" to 2.5)))
        runtime.tick()
        assertEquals(0.25, runtime.particles.first().z)
        assertEquals(1.5, runtime.particles.last().z)
    }

    @Test
    fun invalidValuesAreAtomicAndUnknownNamesAndOtherProgramsUseFullUpdate() {
        val runtime = RecipeRuntime(spec, false)
        assertFailsWith<IllegalArgumentException> {
            runtime.rebindVariables(linkedMapOf("target" to 0.75, "counter" to Double.NaN))
        }
        assertFalse(runtime.rebindVariables(mapOf("unused" to 3.0)))
        assertFalse(RecipeRuntime(spec, false, preferFast = false).rebindVariables(mapOf("target" to 1.0)))
        assertSame(spec, runtime.recipe)
        runtime.tick()
        assertEquals(1.0, runtime.particles.first().x)
        assertEquals(0.75, runtime.particles.first().y)
    }
}
