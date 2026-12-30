package work.nekow.particledrawing

import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import net.minecraft.core.SectionPos
import work.nekow.particledrawing.light.LightMath
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.lighting.DynamicLightManager
import work.nekow.particledrawing.math.Vec3

class LightSectionCoverageTest {
    private fun cell(x: Double) = floor(x / 16.0).toInt()

    @Test fun everyLitSampleAndItsAoNeighborsAreKept() {
        val rng = Random(98471)
        val angles = listOf(0.0, 0.001, 4.0, 25.0, 60.0, 89.99, 90.0, 125.0, 179.0)
        var tested = 0
        repeat(180) { i ->
            val angle = angles[i % angles.size]
            val origin = Vec3(if (i % 3 == 0) -16.0 else rng.nextDouble(-2.9e7, 2.9e7),
                rng.nextDouble(-55.0, 240.0), rng.nextDouble(-150.0, 150.0))
            val r = if (i % 2 == 0) 64.0 else 15.8
            val shape = LightShape.spot(r, angle, if (i % 4 < 2) angle else 0.0)
                .withDirection(rng.nextDouble(-360.0, 360.0), rng.nextDouble(-90.0, 90.0))
            val (ax, ay, az) = shape.direction()
            val sections = hashSetOf<Long>()
            DynamicLightManager.markSectionsAround(sections, origin.x, origin.y, origin.z, r, shape)
            repeat(1024) { j ->
                val offset = if (j % 4 == 0) Vec3(ax, ay, az).scale(rng.nextDouble(0.0, r))
                    .add(rng.nextDouble(-1.6, 1.6), 0.0, 0.0)
                else Vec3(rng.nextDouble(-r, r), rng.nextDouble(-r, r), rng.nextDouble(-r, r))
                val p = origin.add(offset)
                val value = LightMath.contributionOf(p.x, p.y, p.z, origin.x, origin.y, origin.z,
                    15.0, r, ax, ay, az, shape.innerCos(), shape.outerCos(), shape.falloff, shape.edge, 1.6)
                if (value > 0) {
                    tested++
                    for (x in cell(p.x - 1.0)..cell(p.x + 1.0))
                        for (y in cell(p.y - 1.0)..cell(p.y + 1.0))
                            for (z in cell(p.z - 1.0)..cell(p.z + 1.0)) {
                                if (SectionPos.asLong(x, y, z) !in sections) fail("$shape $origin -> $p at $x $y $z")
                            }
                }
            }
        }
        println("PD_SECTIONS lit=$tested")
        assertTrue(tested > 30000)
    }

    @Test fun rotatingAndMovingLightsIncludeBothFootprints() {
        val sections = hashSetOf<Long>()
        val old = LightShape.spot(64.0, 8.0).withDirection(0.0, 0.0)
        DynamicLightManager.markSectionsAround(sections, 8.0, 8.0, 8.0, 64.0, old)
        assertTrue(SectionPos.asLong(0, 0, 3) in sections)
        assertTrue(SectionPos.asLong(0, 0, -3) !in sections)
        DynamicLightManager.markSectionsAround(sections, 24.0, 8.0, 8.0, 64.0, old.withDirection(180.0, 0.0))
        assertTrue(SectionPos.asLong(0, 0, 3) in sections)
        assertTrue(SectionPos.asLong(1, 0, -3) in sections)
    }

    @Test fun countDualLampSweepCandidates() {
        for (r in listOf(15.8, 64.0)) {
            var old = 0
            var current = 0
            repeat(40) { step ->
                val all = hashSetOf<Long>()
                val kept = hashSetOf<Long>()
                fun add(x: Double, shape: LightShape) {
                    val d = r + 1.0
                    for (sx in cell(x - d)..cell(x + d)) for (sy in cell(218.5 - d)..cell(218.5 + d))
                        for (sz in cell(-0.5 - d)..cell(-0.5 + d)) all.add(SectionPos.asLong(sx, sy, sz))
                    DynamicLightManager.markSectionsAround(kept, x, 218.5, -0.5, r, shape)
                }
                // 每次移动同时清除旧位置、照亮新位置，两盏灯的请求合并去重。
                for (i in step..step + 1) {
                    add(-5.0 + 7.0 * i / 40, LightShape.spot(r, 25.0, 13.0).withDirection(-165.0, -54.0))
                    add(5.5 - 3.2 * i / 40, LightShape.spot(r, 23.0, 12.0).withDirection(170.0, -43.0))
                }
                assertTrue(all.containsAll(kept))
                old += all.size
                current += kept.size
            }
            println("PD_SECTIONS radius=$r steps=40 old=$old current=$current")
            assertTrue(current in 1 until old / 2)
        }
    }
}
