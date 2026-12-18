package work.nekow.particledrawing.core.client

import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class EmitterFrameClockTest {
    @Test
    fun `discontinuous movable anchors signal trail reset`() {
        val samples = MovableAnchorSamples()
        assertTrue(samples.onSample(Vec3.ZERO, 1_000_000_000L))
        assertFalse(samples.onSample(Vec3(1.0, 0.0, 0.0), 1_050_000_000L))
        assertTrue(samples.onSample(Vec3(100.0, 0.0, 0.0), 1_100_000_000L))
        assertTrue(samples.onSample(Vec3(101.0, 0.0, 0.0), 1_300_000_000L))
        assertFalse(samples.onSample(Vec3(102.0, 0.0, 0.0), 1_350_000_000L))
    }

    @Test
    fun `paused frames reset elapsed time before resuming`() {
        val clock = EmitterFrameClock()
        assertEquals(0.0, clock.advance(1_000_000_000L))
        assertEquals(20.0, clock.advance(1_020_000_000L))
        clock.reset()
        assertEquals(0.0, clock.advance(5_000_000_000L))
        assertEquals(20.0, clock.advance(5_020_000_000L))
        assertEquals(250.0, clock.advance(10_000_000_000L))
    }
}
