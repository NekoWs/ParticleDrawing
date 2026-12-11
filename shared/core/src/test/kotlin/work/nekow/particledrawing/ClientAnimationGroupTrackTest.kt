package work.nekow.particledrawing

import kotlin.test.Test
import kotlin.test.assertEquals
import work.nekow.particledrawing.animation.AnimKeyframe
import work.nekow.particledrawing.animation.AnimParticle
import work.nekow.particledrawing.animation.AnimTrack
import work.nekow.particledrawing.animation.ClientAnimationPlayer
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.TrackPr
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.math.Vec3

class ClientAnimationGroupTrackTest {
    @Test
    fun groupTransformsFollowTheCurrentSampleAndIndependentOwnerOrder() {
        val count = 4
        val player = player(count)
        for (time in listOf(0, 500, 900, 250, 1000)) {
            player.tickExternal(time)
            val sample = (time % 1000) / 1000.0
            val states = player.currentStates().associateBy { it.id }
            for (i in 0 until count) {
                val state = states.getValue("p$i")
                val x = i * 3.0 / count
                val scaledX = x + (x - 3.0 * (count - 1) / (2 * count)) * sample
                assertEquals(scaledX * kotlin.math.cos(sample * Math.PI), state.pos.x, 1e-6)
                assertEquals(scaledX * kotlin.math.sin(sample * Math.PI), state.pos.y, 1e-6)
                assertEquals(0.0, state.pos.z, 1e-6)
                assertEquals(sample * 60.0, state.spin[0], 1e-5)
            }
        }
    }

    @Test
    fun benchmarkSharedTracks() {
        if (System.getenv("PD_BENCH_GROUP_TRACKS") != "1") return
        val player = player(20_000)
        repeat(100) { player.tickExternal(1 + it * 9) }
        val nanos = LongArray(100) {
            val start = System.nanoTime()
            player.tickExternal(2 + it * 9)
            System.nanoTime() - start
        }
        println("GROUP TRACKS medianMs=${nanos.sorted()[50] / 1_000_000.0}")
    }

    private fun player(count: Int): ClientAnimationPlayer {
        val particles = List(count) { i ->
            AnimParticle("p$i", Color.WHITE, floatArrayOf(1f, 1f, 1f), false, 0,
                Vec3(i * 3.0 / count, 0.0, 0.0), Vec3.ZERO)
        }
        val ids = particles.map { it.id }
        fun track(property: TrackPr, target: List<String>, start: Double, end: Double) =
            AnimTrack(property, target,
                listOf(AnimKeyframe(0, start, EasingType.LINEAR), AnimKeyframe(1000, end, EasingType.LINEAR)),
                AnimTrack.Mode.SET)
        val tracks = listOf(
            track(TrackPr.SCL_X, listOf("g:scale"), 1.0, 2.0),
            track(TrackPr.ROT_Z, listOf("g:rotate"), 0.0, 180.0),
            track(TrackPr.SPIN_X, ids, 0.0, 60.0),
        )
        return ClientAnimationPlayer(ParticleAnimation(true, particles, tracks,
            linkedMapOf("scale" to ids, "rotate" to ids)), Vec3.ZERO, initialMs = 0)
    }
}
