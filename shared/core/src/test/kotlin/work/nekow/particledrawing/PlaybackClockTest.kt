package work.nekow.particledrawing

import work.nekow.particledrawing.animation.PlaybackClock
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 特效播放时钟的推进规则：每 tick 走「倍速」毫秒，暂停不动，恢复后从暂停位置接着走。
 */
class PlaybackClockTest {

    @Test
    fun advancesBySpeedWhenPlaying() {
        val clock = PlaybackClock(position = 0.0, playing = true, speed = 1.5)
        clock.advance()
        clock.advance()
        assertEquals(3.0, clock.position)
    }

    @Test
    fun pausedClockDoesNotAdvance() {
        val clock = PlaybackClock(position = 10.0, playing = false, speed = 2.0)
        clock.advance()
        assertEquals(10.0, clock.position)
    }

    @Test
    fun resumeContinuesFromPausedPosition() {
        val clock = PlaybackClock(position = 5.0, playing = false, speed = 1.0)
        clock.advance()
        clock.playing = true
        clock.advance()
        assertEquals(6.0, clock.position)
    }

    @Test
    fun interpolationUsesTheSameStepAsLongRunningPlayback() {
        val clock = PlaybackClock(speed = 200_000_000.0)
        val step = clock.effectiveStepMs()
        assertEquals(PlaybackClock.MAX_POSITION, step)
        clock.advanceLongRunning()
        assertEquals(step, clock.position)
        clock.speed = -200_000_000.0
        assertEquals(-step, clock.effectiveStepMs())
        clock.playing = false
        assertEquals(0.0, clock.effectiveStepMs())
        clock.playing = true
        clock.speed = Double.NaN
        assertEquals(0.0, clock.effectiveStepMs())
    }

    @Test
    fun longRunningClockContinuesBeyondPreviousLimit() {
        val clock = PlaybackClock(position = PlaybackClock.MAX_POSITION - 0.5, speed = 50.0)
        clock.advanceLongRunning()
        assertEquals(PlaybackClock.MAX_POSITION + 49.5, clock.position)
        clock.position = Int.MAX_VALUE.toDouble() - 0.5
        clock.advanceLongRunning()
        assertEquals(Int.MAX_VALUE.toDouble() + 49.5, clock.position)
    }
}
