package work.nekow.particledrawing

import work.nekow.particledrawing.core.client.ParticleStepClock
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParticleStepClockTest {
    @Test
    fun `time sync does not suppress an actual tick or advance a frozen level`() {
        val clock = ParticleStepClock()
        assertFalse(clock.begin(false))
        clock.advanceLevelTick()
        assertTrue(clock.begin(false))
        // Server rewinds gameTime by one: the next local tick reaches the same world time.
        clock.advanceLevelTick()
        assertTrue(clock.begin(false))
        // Server jumps world time while frozen; tickTime never ran.
        repeat(20) { assertFalse(clock.begin(false)) }
        assertFalse(clock.begin(true))
        clock.advanceLevelTick()
        assertTrue(clock.begin(false))
        assertFalse(clock.begin(false))
        clock.reset()
        assertFalse(clock.begin(false))
        clock.advanceLevelTick()
        assertTrue(clock.begin(false))
    }
}
