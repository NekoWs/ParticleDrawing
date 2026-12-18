package work.nekow.particledrawing

import work.nekow.particledrawing.core.server.ClientSourceClock
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.CurveSampling
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ProceduralSamples
import kotlin.test.assertFalse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClientSourceClockTest {
    @Test
    fun `server retirement clock follows vanilla client target rate`() {
        for (rate in listOf(10, 20, 40, 100)) {
            val clock = ClientSourceClock()
            val mspt = 1000f / rate
            val client = VanillaFrameTimer(40.0, mspt.toDouble())
            var clientTicks = 0
            repeat(rate * 5) { clock.advance(mspt) }
            repeat(200) { clientTicks += client.nextFrame() }
            assertEquals(clientTicks.toLong(), clock.ticks, "rate=$rate")
        }
    }

    @Test
    fun `live curve is still active when old server deadline would remove it`() {
        val duration = 100
        val sampling = CurveSampling("vec3(u,t/50,0)", CurveSampling.Fixed(2), live = true, duration = duration)
        val runtime = RecipeRuntime(ParticleRecipe(ProceduralSamples.Curve(sampling)), burst = false)
        val clock = ClientSourceClock()
        val client = VanillaFrameTimer(40.0, 25.0)
        repeat(duration) {
            clock.advance(25f)
            repeat(client.nextFrame()) { runtime.tick() }
        }
        assertEquals(50L, runtime.ticks)
        assertFalse(runtime.finished)
        assertTrue(clock.ticks < duration)
        repeat(duration) {
            clock.advance(25f)
            repeat(client.nextFrame()) { runtime.tick() }
        }
        assertEquals(duration.toLong(), clock.ticks)
        assertEquals(duration.toLong(), runtime.ticks)
        runtime.tick()
        assertTrue(runtime.finished)
    }

    @Test
    fun `finite burst has time to emit every scheduled sample at fast server rate`() {
        val recipe = ParticleRecipe(ParticleSampling.count(100), rate = 1, lifetime = 2)
        val budget = RecipeRuntime.retirementBudget(recipe).toInt()
        val runtime = RecipeRuntime(recipe, burst = true)
        val clock = ClientSourceClock()
        val client = VanillaFrameTimer(40.0, 25.0)
        repeat(budget) {
            clock.advance(25f)
            repeat(client.nextFrame()) { runtime.tick() }
        }
        assertTrue(runtime.emitting)
        assertTrue(runtime.cursor < 100L)
        assertTrue(clock.ticks < budget)
        repeat(budget) {
            clock.advance(25f)
            repeat(client.nextFrame()) { runtime.tick() }
        }
        assertEquals(budget.toLong(), clock.ticks)
        assertEquals(100L, runtime.cursor)
        assertTrue(runtime.finished)
    }

    @Test
    fun `rate changes preserve partial client ticks and pause preserves elapsed time`() {
        val clock = ClientSourceClock()
        clock.advance(25f)
        assertEquals(0L, clock.ticks)
        clock.advance(100f)
        assertEquals(1L, clock.ticks)
        clock.advance(25f)
        assertEquals(2L, clock.ticks)
        // No advancement while the server world is frozen.
        repeat(80) { clock.advance(0f) }
        assertEquals(2L, clock.ticks)
        repeat(384) { clock.advance(1000f / 38.4f) }
        assertTrue(clock.ticks in 201L..202L)
    }
}
