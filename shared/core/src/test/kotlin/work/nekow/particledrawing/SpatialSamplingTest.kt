package work.nekow.particledrawing

import kotlin.math.pow
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import work.nekow.particledrawing.animation.script.fbm
import work.nekow.particledrawing.animation.script.noise3D
import work.nekow.particledrawing.api.ForceFieldKind
import work.nekow.particledrawing.api.ParticleForceField
import work.nekow.particledrawing.light.LightOcclusion
import work.nekow.particledrawing.math.SphereIndex
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.WorldBounds

class SpatialSamplingTest {
    @Test fun masksMatchOrderedScanAcrossWordAndCellBoundaries() {
        val rng = Random(441)
        val index = SphereIndex()
        for (size in listOf(4, 17, 63, 64, 65, 256, 4096, 128, 16, 0, 17)) {
            val centers = List(size) { i ->
                if (i % 7 == 0) Vec3(-8.0, 0.0, 512.0)
                else Vec3(rng.nextDouble(-750.0, 750.0), rng.nextDouble(-50.0, 50.0), rng.nextDouble(-750.0, 750.0))
            }
            val radii = List(size) { if (it % 5 == 0) 128.0 else rng.nextDouble(0.05, 64.0) }
            index.reset(size)
            centers.forEachIndexed { i, p -> index.add(i, p.x, p.y, p.z, radii[i]) }
            for (p in centers.take(80) + listOf(Vec3(-8.0, 0.0, 0.0), Vec3(-136.0, 0.0, 512.0))) {
                fun inside(i: Int) = centers[i].distanceToSqr(p) < radii[i] * radii[i]
                val result = mutableListOf<Int>()
                index.visit(size, p.x, p.y, p.z) { if (inside(it)) result.add(it) }
                assertEquals(centers.indices.filter(::inside), result)
            }
        }
    }

    @Test fun hullCullingPreservesRaysBetweenLampAndFace() {
        val rng = Random(956)
        fun random(s: Double) = Vec3(rng.nextDouble(-s, s), rng.nextDouble(-s, s), rng.nextDouble(-s, s))
        val receiver = WorldBounds(Vec3(-1.0, -1.0, -1.0), Vec3(1.0, 1.0, 1.0))
        var shadows = 0
        var clear = 0
        repeat(96) { i ->
            val mask = when (i % 3) {
                0 -> Vec3(1.0, 0.0, 0.0)
                1 -> Vec3(0.0, 1.0, 0.0)
                else -> Vec3(0.0, 0.0, 1.0)
            }
            val normal = mask.scale(if (i % 2 == 0) 1.0 else -1.0)
            val origin = normal.scale(6.0).add(random(2.0))
            val boxes = List(48) {
                val center = origin.scale(0.5).add(random(3.0))
                WorldBounds(center, center.add(0.55, 0.55, 0.55))
            }
            val index = LightOcclusion.from(boxes + receiver)
            val radius = if (i % 5 == 0) 0.0 else rng.nextDouble(1.0)
            val subset = index.forFace(origin, radius, receiver, normal)
            repeat(64) {
                val from = origin.add(random(1.0).scale(radius))
                val q = random(1.0)
                val to = q.subtract(q.multiply(mask)).add(normal)
                val expected = index.blocks(from, to.x, to.y, to.z)
                if (expected) shadows++ else clear++
                assertEquals(expected, subset?.blocks(from, to.x, to.y, to.z) == true)
            }
        }
        assertTrue(shadows > 0 && clear > 0)
    }

    @Test fun componentAccumulationMatchesTheVectorFormula() {
        val rng = Random(737)
        val direction = Vec3(-0.2, 1.4, 0.5)
        val points = listOf(Vec3.ZERO, Vec3(1e-10, 0.0, 0.0), Vec3(5.0, 0.0, 0.0)) +
            List(100) { Vec3(rng.nextDouble(-5.0, 5.0), rng.nextDouble(-2.0, 2.0), rng.nextDouble(-3.0, 3.0)) }
        for (kind in ForceFieldKind.entries) for (falloff in listOf(0.0, 1.0, 2.7)) {
            val field = ParticleForceField(kind, 5.0, -0.75, direction, falloff, 867)
            for (p in points) {
                val d = p.length()
                val unit = if (d > 1e-8) p.scale(1.0 / d) else Vec3.ZERO
                val vector = when (kind) {
                    ForceFieldKind.WIND -> direction.normalize()
                    ForceFieldKind.ATTRACT -> unit.scale(-1.0)
                    ForceFieldKind.VORTEX -> direction.cross(unit).normalize()
                    ForceFieldKind.TURBULENCE -> {
                        val q = p.scale(0.45)
                        val t = 37 * 0.035
                        Vec3(noise3D(q.x + t, q.y, q.z, 867), noise3D(q.x, q.y + t, q.z, 867 xor 0x631a2),
                            noise3D(q.x, q.y, q.z + t, 867 xor 0x362ce))
                    }
                }
                val expected = if (d >= 5.0) Vec3.ZERO else vector.scale((1.0 - d / 5.0).pow(falloff) * -0.75)
                assertEquals(expected, field.acceleration(p, tick = 37))
            }
        }
    }

    @Test fun overflowingAndCollidingNoiseSeedsRetainTheirValues() {
        val p = Vec3(0.881, 0.73, -2.985)
        val fields = List(100) { ParticleForceField(ForceFieldKind.TURBULENCE, 10.0, 1.0, seed = it * 64) }
        val expected = fields.map { it.acceleration(p, tick = 72L) }
        for (i in 0..300) noise3D(p.x, p.y, p.z, -i * 64)
        fields.forEachIndexed { i, field ->
            assertEquals(expected[i], field.copy().acceleration(p, tick = 72L))
            val seed = field.seed
            val v = noise3D(p.x, p.y, p.z, seed) + 0.5 * noise3D(2 * p.x, 2 * p.y, 2 * p.z, seed)
            assertEquals(v / 1.5, fbm(p.x, p.y, p.z, 2, seed))
        }
    }
}
