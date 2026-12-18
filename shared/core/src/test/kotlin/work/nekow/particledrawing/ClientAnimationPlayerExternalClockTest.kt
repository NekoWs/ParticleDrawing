package work.nekow.particledrawing

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.animation.AnimKeyframe
import work.nekow.particledrawing.animation.AnimParticle
import work.nekow.particledrawing.animation.AnimTrack
import work.nekow.particledrawing.animation.ClientAnimationPlayer
import work.nekow.particledrawing.animation.FunctionObject
import work.nekow.particledrawing.animation.ProcessClock
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.TrackPr
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.easing.EasingType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 外部播放时钟（tickExternal）驱动的播放器：任意 seek、循环回卷与非循环结束。
 * 时间轴单位为毫秒。
 */
class ClientAnimationPlayerExternalClockTest {

    private fun animation(loop: Boolean): ParticleAnimation {
        val particle = AnimParticle(
            id = "p0", color = Color.WHITE, scale = floatArrayOf(1f, 1f, 1f),
            glowing = false, lightLevel = 0, pos = Vec3(0.0, 0.0, 0.0), vel = Vec3.ZERO,
        )
        val track = AnimTrack(
            pr = TrackPr.POS_X, ids = listOf("p0"),
            keyframes = listOf(
                AnimKeyframe(0, 0.0, EasingType.LINEAR),
                AnimKeyframe(1000, 10.0, EasingType.LINEAR),
            ),
            mode = AnimTrack.Mode.SET,
        )
        return ParticleAnimation(loop, listOf(particle), listOf(track), emptyMap())
    }

    private fun posOf(player: ClientAnimationPlayer): Double =
        player.currentStates().first { it.id == "p0" }.pos.x

    @Test
    fun startsAtExplicitMs() {
        val player = ClientAnimationPlayer(animation(true), Vec3.ZERO, 0L, 0L, initialMs = 250)
        assertEquals(250, player.currentMsValue)
        assertEquals(2.5, posOf(player), 1e-6)
    }

    @Test
    fun advancesAndSeeksBackward() {
        val player = ClientAnimationPlayer(animation(true), Vec3.ZERO, 0L, 0L, initialMs = 0)
        assertTrue(player.tickExternal(300))
        assertEquals(300, player.currentMsValue)
        assertEquals(3.0, posOf(player), 1e-6)
        // 向后 seek（非循环语义下由外部时钟决定是否回卷；这里 loop 动画按回卷处理）
        assertTrue(player.tickExternal(100))
        assertEquals(100, player.currentMsValue)
        assertEquals(1.0, posOf(player), 1e-6)
    }

    @Test
    fun loopsAtTimelineEnd() {
        val player = ClientAnimationPlayer(animation(true), Vec3.ZERO, 0L, 0L, initialMs = 950)
        assertEquals(950, player.currentMsValue)
        assertFalse(player.consumeJustLooped())
        assertTrue(player.tickExternal(1000)) // 回卷到 0
        assertEquals(0, player.currentMsValue)
        assertTrue(player.consumeJustLooped())
    }

    @Test
    fun nonLoopingFinishesPastEnd() {
        val player = ClientAnimationPlayer(animation(false), Vec3.ZERO, 0L, 0L, initialMs = 950)
        assertEquals(950, player.currentMsValue)
        assertTrue(player.tickExternal(950)) // 同位置：目标不变，仍在播放
        assertFalse(player.tickExternal(1000)) // 越过 maxMs → 结束
    }

    @Test
    fun nonLoopingEndsAtSameFrameAsGameClock() {
        // 外部时钟给到 maxMs-1 也只落在末帧 950：与 gameTime 时钟的末帧一致
        val external = ClientAnimationPlayer(animation(false), Vec3.ZERO, 0L, 0L, initialMs = 0)
        assertTrue(external.tickExternal(999))
        assertEquals(950, external.currentMsValue)
        assertTrue(external.tickExternal(999))
        assertEquals(950, external.currentMsValue)

        // gameTime 时钟：elapsed 950ms 就是最后一帧，elapsed 1000ms 结束
        val game = ClientAnimationPlayer(animation(false), Vec3.ZERO, 1000L, 1019L)
        assertEquals(950, game.currentMsValue)
        assertFalse(game.tick(1020L))
    }

    @Test
    fun `锚定播放可覆盖文件的循环，跨越整圈时相同相位仍重置历史`() {
        val once = ClientAnimationPlayer(animation(true), Vec3.ZERO, initialMs = 1200, loop = false)
        assertEquals(950, once.currentMsValue)
        assertFalse(once.tickExternal(1200))
        val repeat = ClientAnimationPlayer(animation(false), Vec3.ZERO, initialMs = 1200, loop = true)
        assertEquals(200, repeat.currentMsValue)
        assertTrue(repeat.tickExternal(1250))
        assertFalse(repeat.consumeJustLooped())
        assertTrue(repeat.tickExternal(2250))
        assertEquals(250, repeat.currentMsValue)
        assertTrue(repeat.consumeJustLooped())
    }

    @Test
    fun extendedClockStartsAndCrossesWholeCycles() {
        val rawStart = 2_147_483_700L
        val player = ClientAnimationPlayer(animation(true), Vec3.ZERO, 0L, 0L, true, rawStart)
        assertEquals(700, player.currentMsValue)
        assertTrue(player.tickExternal(rawStart + 50))
        assertEquals(750, player.currentMsValue)
        assertFalse(player.consumeJustLooped())
        assertTrue(player.tickExternal(rawStart + 1050))
        assertEquals(750, player.currentMsValue)
        assertTrue(player.consumeJustLooped())
    }

    @Test
    fun unlimitedPlaybackKeepsAdvancingAcrossIntBoundaryAndOnLateJoin() {
        val fx = FunctionObject(
            "fx", "fx", DoubleArray(3),
            "let p = 0\nfunc setup() { p = this.spawn({life: -1}); }\n" +
                "func process() { p.pos.x = this.time; }",
            0, emptyMap(), 0,
        )
        val animation = ParticleAnimation(false, emptyList(), emptyList(), emptyMap(), functions = listOf(fx))
        val age = 30L * 86_400_000
        val game = ClientAnimationPlayer(animation, Vec3.ZERO, currentGameTick = age / 50)
        val external = ClientAnimationPlayer(animation, Vec3.ZERO, 0L, 0L, false, age)
        for (player in listOf(game, external)) {
            assertEquals(age.toDouble(), player.currentStates().single().pos.x)
            assertEquals(Int.MAX_VALUE, player.currentMsValue)
            val process = ProcessClock()
            for (step in 1..3) {
                val now = age + step * 50
                if (player === game) player.tick(now / 50) else player.tickExternal(now)
                player.advanceFrame(process.next(player.timelineMs, 0.5, 50.0, player.maxMsValue))
                assertEquals(now + 25.0, player.currentStates().single().pos.x)
            }
            player.tickExternal(100)
            player.advanceFrame(process.next(player.timelineMs, 0.0, 50.0, player.maxMsValue))
            assertEquals(100.0, player.currentStates().single().pos.x)
        }
    }
}
