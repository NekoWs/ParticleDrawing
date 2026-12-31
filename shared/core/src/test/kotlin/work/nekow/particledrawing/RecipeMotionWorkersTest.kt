@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeMotionWorkers
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.math.Vec3
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlin.test.*

class RecipeMotionWorkersTest {
    @Test
    fun segmentationKeepsOriginalIndicesInputStateAndStableRemovalOrder() {
        val n = RecipeMotionWorkers.MIN_SIZE + 173
        val spec = ParticleRecipe(
            seeds = ParticleSampling.count(n), rate = n, lifetime = 12, maxAlive = n, emitUntilTick = 1,
            state = mapOf("energy" to 0.75),
            variables = mapOf("offset" to 0.25, "stepSize" to 0.01),
            emitterUpdate = mapOf("offset" to "offset + stepSize"),
            birth = mapOf("pos.x" to "u", "scale" to "0.1 + rand(i)", "color.b" to "u"),
            motion = linkedMapOf(
                "velocity.y" to "sin(i + t * 0.001) * 0.3 + energy * sample.u + n * 0.00001",
                "pos.x" to "initial.pos.x + rand(i + age) + offset",
                "pos.z" to "0.25 + pos.x + velocity.y",
                "energy" to "energy * 0.9",
            ),
            kill = "age > 5 && i % 200 == 0",
        )
        val fast = assertNotNull(RecipeExpressions(spec).fast)
        assertTrue(fast.tick.program.supportsRanges())
        val serial = RecipeRuntime(spec, false)
        val split = RecipeRuntime(spec, false)
        val shock = RecipeSegmentImpulse(Vec3(0.0, -16.0, 0.0), Vec3(0.0, 16.0, 0.0), 10.0, 4.0, 1.7, 3.6, 0.93)
        repeat(14) { step ->
            if (step == 1) split.enableRanges()
            if (step == 3) {
                shock.apply(serial.particles)
                shock.apply(split.particles)
            }
            if (step == 4) {
                val changed = spec.copy(variables = spec.variables + ("stepSize" to 0.05))
                serial.update(changed)
                split.update(changed)
            }
            serial.tick()
            split.tick()
            assertEquals(serial.removedParticles.map { it.index }, split.removedParticles.map { it.index })
            assertEquals(serial.particles.size, split.particles.size)
            for (i in serial.particles.indices) {
                val expected = serial.particles[i]
                val actual = split.particles[i]
                assertEquals(expected.index, actual.index)
                assertEquals(expected.age, actual.age)
                assertEquals(expected.initialPosition, actual.initialPosition)
                assertTrue(expected.regs.contentEquals(actual.regs), "tick=$step particle=$i")
            }
        }
        assertTrue(split.finished)
    }

    @Test
    fun dispatchFailureRunsOnlyTheRejectedRangeLocallyAndRestoresInterrupt() {
        val seen = IntArray(103)
        var dispatched = 0
        val executor = Executor {
            if (++dispatched % 2 == 0) throw RejectedExecutionException()
            it.run()
        }
        val ranges = RecipeMotionWorkers(4, executor) { _, from, end ->
            for (i in from until end) seen[i]++
            70 in from until end
        }
        try {
            Thread.currentThread().interrupt()
            assertTrue(ranges.run(seen.size))
            assertTrue(Thread.interrupted())
        } finally {
            Thread.interrupted()
        }
        assertTrue(seen.all { it == 1 })
        assertTrue(ranges.run(seen.size))
        assertTrue(seen.all { it == 2 })
    }

    @Test
    fun formulaFailureIsRethrownOnlyAfterJoiningAllRangesAndNeverReplayed() {
        var fail = true
        val completed = IntArray(4)
        val ranges = RecipeMotionWorkers(4, RecipeMotionWorkers.pool) { lane, _, _ ->
            completed[lane]++
            if (fail && lane == 2) throw IllegalArgumentException("bad input")
            false
        }
        assertEquals("bad input", assertFailsWith<IllegalArgumentException> { ranges.run(97) }.message)
        assertTrue(completed.all { it == 1 })
        fail = false
        assertFalse(ranges.run(97))
        assertTrue(completed.all { it == 2 })
    }

    @Test
    fun unseededRandomCallsAndSmallProgramsStaySerial() {
        val simple = ParticleRecipe(ParticleSampling.count(2), motion = mapOf("pos.x" to "pos.x + 1"))
        assertFalse(assertNotNull(RecipeExpressions(simple).fast).tick.program.supportsRanges())
        val random = simple.copy(motion = mapOf("pos.x" to List(14) { "random()" }.joinToString(" + ")))
        assertFalse(assertNotNull(RecipeExpressions(random).fast).tick.program.supportsRanges())
    }
}
