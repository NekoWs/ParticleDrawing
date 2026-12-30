package work.nekow.particledrawing

import kotlin.math.*
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import work.nekow.particledrawing.light.*
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.WorldBounds

class SpotlightOpticsTest {
    private val axis = Vec3(0.0, 0.0, 1.0)

    @Test fun sideAndAxialChordsStopAtTheEyeAndLamp() {
        fun path(eye: Vec3) = SpotlightOptics.pathLength(axis, 0.8, eye, axis, 4.0, 10.0)
        assertEquals(4.0, path(Vec3(5.0, 0.0, 4.0)), 1e-10)
        assertEquals(3.0, path(Vec3(1.0, 0.0, 4.0)), 1e-10)
        assertEquals(10.0, path(Vec3(0.0, 0.0, -5.0)), 1e-10)
        assertEquals(10.0, path(Vec3(0.0, 0.0, 12.0)), 1e-10)
        assertEquals(6.0, path(Vec3(0.0, 0.0, 6.0)), 1e-10)
        assertEquals(0.0, path(axis.scale(4.0)))
        assertTrue(path(Vec3(1.0, 0.0, 6.0)).isFinite())
    }

    @Test fun tangentAndApexHaveDifferentChords() {
        val edge = Vec3(0.6, 0.0, 0.8)
        assertEquals(0.0, SpotlightOptics.pathLength(axis, 0.64, Vec3(3.0, 1.0, 4.0), edge, 5.0, 10.0))
        assertEquals(0.0, SpotlightOptics.pathLength(axis, 0.64, Vec3(2.0, 0.0, 0.0), axis, 0.0, 10.0))
        assertEquals(10.0, SpotlightOptics.pathLength(axis, 0.64, axis.scale(-1.0), axis, 0.0, 10.0))
    }

    @Test fun analyticChordsMatchDenseIntegration() {
        val rng = Random(27004)
        repeat(96) {
            val angle = Math.toRadians(rng.nextDouble(1.0, 60.0))
            val c = cos(angle)
            val limit = rng.nextDouble(1.0, 16.0)
            val d = rng.nextDouble(0.01, limit)
            val dir = Vec3(tan(angle) * rng.nextDouble(-0.99, 0.99), 0.0, 1.0).normalize()
            val p = dir.scale(d)
            val eye = Vec3(rng.nextDouble(-8.0, 8.0), rng.nextDouble(-8.0, 8.0), rng.nextDouble(-4.0, 18.0))
            val view = eye.subtract(p).normalize()
            val dt = 2.0 * limit / 8192
            val stop = min(2.0 * limit, p.distanceTo(eye))
            var sum = 0.0
            var t = -2.0 * limit + dt / 2.0
            while (t < stop) {
                val point = p.add(view.scale(t))
                if (point.lengthSqr() <= limit * limit && point.z >= point.length() * c) sum += dt
                t += dt
            }
            assertEquals(sum, SpotlightOptics.pathLength(axis, c * c, eye, dir, d, limit), 1.1 * dt)
        }
    }

    @Test fun emitterRimFindsTheAdjacentFaceHiddenFromTheCenter() {
        val shadowed = WorldBounds(Vec3(-1.0, -7.0, -1.0), Vec3(0.0, -6.0, 1.0))
        val lit = WorldBounds(Vec3(0.0, -7.0, -1.0), Vec3(1.0, -6.0, 1.0))
        val barrier = WorldBounds(Vec3(-2.0, -1.52, -2.0), Vec3(0.01, -1.5, 2.0))
        val index = LightOcclusion.from(listOf(shadowed, lit, barrier))
        fun seesLeftFace(radius: Double): Boolean {
            val field = SpotlightField(LightShape.spot(12.0, 30.0), 12.0, 12, Vec3(0.01, 0.0, 0.0),
                index, true, radius) { fail() }
            return field.patches.any { patch ->
                patch.positions.all { it.y < -5.9 && it.x < 0.0 } && patch.brightness.any { it > 0.0 }
            }
        }
        assertTrue(!seesLeftFace(0.0))
        assertTrue(seesLeftFace(0.40))
    }

    @Test fun diskSoftensDetachedShadowsButPreservesContact() {
        val receiver = WorldBounds(Vec3(-1.0, -7.0, -1.0), Vec3(1.0, -6.0, 1.0))
        fun intensity(blockerDepth: Double, radius: Double): Double {
            val blocker = WorldBounds(Vec3(-2.0, -blockerDepth - 0.02, -2.0), Vec3(0.0, -blockerDepth, 2.0))
            val field = SpotlightField(LightShape.spot(12.0, 30.0), 12.0, 12, Vec3.ZERO,
                LightOcclusion.from(listOf(receiver, blocker)), true, radius) { fail() }
            val floor = field.patches.single { it.positions.first().y < -5.9 }
            val index = floor.positions.indexOfFirst { abs(it.x - 0.25) < 1e-6 && abs(it.z) < 1e-6 }
            return floor.brightness[index]
        }
        val point = intensity(1.5, 0.0)
        val detached = intensity(1.5, 0.4)
        assertTrue(detached > 0.0 && detached < point)
        assertEquals(point, intensity(5.8, 0.4), 1e-9)
    }
}
