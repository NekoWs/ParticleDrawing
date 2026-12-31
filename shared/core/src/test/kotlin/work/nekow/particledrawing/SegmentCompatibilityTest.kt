@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.*
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.math.Vec3
import kotlin.math.nextDown
import kotlin.math.nextUp
import kotlin.random.Random
import kotlin.test.*

class SegmentCompatibilityTest {
    private val a = Vec3.ZERO
    private val b = Vec3(4.0, 0.0, 0.0)

    @Test fun validationHasTheSameTypeMessageAndBoundary() {
        val ok = listOf(0.0, 4.0, 1.0, 0.5, 0.5, 0.5, 0.5)
        for (index in ok.indices) {
            for (input in listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, -1e6, 1e6,
                -1e6 - 1, 1e6 + 1, -0.1, 0.0, 0.5, 1.0, 16.0, 16.1, 127.5, 128.0, 128.1)) {
                val v = ok.toMutableList().also { it[index] = input }
                val from = Vec3(v[0], 0.0, 0.0)
                val to = Vec3(v[1], 0.0, 0.0)
                val old = runCatching { SegmentReference(from, to, v[2], v[3], v[4], v[5], v[6]) }.exceptionOrNull()
                val now = runCatching { RecipeSegmentImpulse(from, to, v[2], v[3], v[4], v[5], v[6]) }.exceptionOrNull()
                assertEquals(old?.javaClass, now?.javaClass, "index=$index input=$input")
                assertEquals(old?.message, now?.message)
            }
        }
    }

    @Test fun legacyAndWorkerPathsMatchBitForBit() {
        val rand = Random(728911)
        fun point() = Vec3(rand.nextDouble(-5.0,5.0), rand.nextDouble(-3.0,3.0), rand.nextDouble(-3.0,3.0))
        val edge = listOf(a, b, Vec3(-0.0001,0.0,0.0), Vec3(4.0.nextDown(),0.0,0.0),
            Vec3(2.0, 0.0, 0.0), Vec3(2.0, 0.5, 0.0), Vec3(2.0, 1.0.nextDown(), 0.0),
            Vec3(2.0, 1.0, 0.0), Vec3(2.0, 1.0.nextUp(), 0.0))
        val points = edge + List(RecipeMotionWorkers.MIN_SIZE + 17) { point() }
        val spec = ParticleRecipe(ParticleSampling.points(points), rate = points.size, maxAlive = points.size,
            emitUntilTick = 1, lifetime = 12,
            motion = listOf("x","y","z").associate { "velocity.$it" to "velocity.$it * 0.75" })
        val expected = RecipeRuntime(spec, false)
        val actual = RecipeRuntime(spec, false)
        expected.tick()
        actual.tick()
        actual.enableRanges()
        assertEquals(points.size, expected.particles.size)
        expected.particles[18].alive = false
        actual.particles[18].alive = false
        fun compare() {
            assertEquals(expected.particles.size, actual.particles.size)
            for (i in expected.particles.indices) {
                val x = expected.particles[i]
                val y = actual.particles[i]
                assertEquals(x.index, y.index)
                assertEquals(x.alive, y.alive)
                assertTrue(x.regs.contentEquals(y.regs), "register mismatch at $i")
            }
        }
        fun exercise(from: Vec3, to: Vec3, outer: Double, inner: Double, speed: Double, jitter: Double, radial: Double) {
            SegmentReference(from, to, outer, inner, speed, jitter, radial).apply(expected.particles)
            RecipeSegmentImpulse(from, to, outer, inner, speed, jitter, radial).apply(actual.particles)
            compare()
        }
        for ((from,to) in listOf(a to a, a to b, b to a, a to b)) exercise(from,to,1.0,0.5,1.0,0.4,0.7)
        repeat(15) { exercise(point(),point(), 4.0, rand.nextDouble(3.0), rand.nextDouble(), rand.nextDouble(), rand.nextDouble()) }
        exercise(Vec3(-1e6,0.0,0.0), Vec3(1e6,0.0,0.0),128.0,0.0,100.0,28.0,16.0)
        repeat(4) {
            expected.tick()
            actual.tick()
            compare()
        }
    }
}
