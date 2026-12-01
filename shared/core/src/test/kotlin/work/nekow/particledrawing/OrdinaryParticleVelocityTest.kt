package work.nekow.particledrawing

import work.nekow.particledrawing.animation.*
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.math.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OrdinaryParticleVelocityTest {
    private fun particle(id: String, start: Int = 0, life: Int = -1) = AnimParticle(
        id, Color.WHITE, floatArrayOf(1f, 1f, 1f), false, 0, Vec3(1.0, 0.0, 0.0),
        Vec3(0.003, 0.0, -0.001), st = start, life = life,
    )

    @Test
    fun `仅有基础速度的常驻独立粒子按毫秒移动，跳转可复现`() {
        val player = ClientAnimationPlayer(ParticleAnimation(false, listOf(particle("p0")), emptyList(), emptyMap()), Vec3.ZERO)
        assertFalse(player.isStatic())
        for (ms in listOf(1000, 250, 1000)) {
            assertTrue(player.tickExternal(ms))
            val pos = player.currentStates().single().pos
            assertEquals(1.0 + ms * 0.003, pos.x, 1e-9)
            assertEquals(ms * -0.001, pos.z, 1e-9)
        }
    }

    @Test
    fun `延迟出生也按全局时间积分，叠加位置、个体和组速度，重合的 OP 仅计一次`() {
        val direct = listOf("p0")
        val group = listOf("g:first")
        val tracks = buildList {
            fun track(pr: TrackPr, ids: List<String>, mode: AnimTrack.Mode, vararg keys: Pair<Int, Double>) =
                add(AnimTrack(pr, ids, keys.map { (ms, value) -> AnimKeyframe(ms, value, EasingType.NONE) }, mode))
            track(TrackPr.POS_X, direct, AnimTrack.Mode.SET, 0 to 2.0)
            track(TrackPr.VEL_X, group, AnimTrack.Mode.SET, 0 to 0.004)
            track(TrackPr.VEL_X, listOf("g:second"), AnimTrack.Mode.SET, 0 to 0.009)
            track(TrackPr.VEL_X, direct, AnimTrack.Mode.SET, 100 to 0.002, 300 to 0.006)
            track(TrackPr.VEL_X, direct, AnimTrack.Mode.SET)
            track(TrackPr.VEL_X, listOf("g:first", "p0", "p0"), AnimTrack.Mode.OP, 0 to 0.001)
            track(TrackPr.VEL_X, listOf("g:second"), AnimTrack.Mode.OP, 0 to 0.0005)
            track(TrackPr.VEL_Y, listOf("p0", "p1"), AnimTrack.Mode.SET, 0 to 0.01)
        }
        val particles = listOf(particle("p0", start = 100, life = 1000), particle("p1"))
        val groups = linkedMapOf("first" to listOf("p0", "p1"), "second" to listOf("p0", "p1"))
        val player = ClientAnimationPlayer(ParticleAnimation(true, particles, tracks, groups), Vec3.ZERO)
        for ((ms, x0) in listOf(100 to 2.35, 200 to 2.8, 400 to 4.2, 200 to 2.8)) {
            assertTrue(player.tickExternal(ms))
            val states = player.currentStates().associateBy { it.id }
            assertTrue(states.getValue("p0").visible)
            assertEquals(x0, states.getValue("p0").pos.x, 1e-9)
            assertEquals(1.0 + ms * 0.0055, states.getValue("p1").pos.x, 1e-9)
            for (state in states.values) assertEquals(ms * 0.01, state.pos.y, 1e-9)
        }
    }
}
