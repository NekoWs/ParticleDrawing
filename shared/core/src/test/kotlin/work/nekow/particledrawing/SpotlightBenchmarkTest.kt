package work.nekow.particledrawing

import kotlin.test.Test
import kotlin.test.assertEquals
import work.nekow.particledrawing.light.*
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.WorldBounds

/** PD_SPATIAL_BENCH=1 时测量一盏扫动射灯的受光面重建，碰撞索引复用。 */
class SpotlightBenchmarkTest {
    @Test fun movingLamp() {
        if (System.getenv("PD_SPATIAL_BENCH") != "1") return
        val room = buildList {
            fun block(x: Int, y: Int, z: Int) {
                val low = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
                add(WorldBounds(low, low.add(1.0, 1.0, 1.0)))
            }
            for (x in -16..15) for (z in -16..15) {
                block(x, -1, z)
                block(x, 16, z)
            }
            for (y in 0..15) for (x in -16..15) block(x, y, -10)
            for (y in 0..5) block(-4, y, -4)
        }
        val index = LightOcclusion.from(room)
        val shape = LightShape.spot(15.8, 25.0, 13.0, 1.3).withDirection(-165.0, -54.0)
        for (radius in listOf(0.0, 0.2, 0.8)) {
            fun sweep(): Long {
                var hash = 0L
                repeat(40) { i ->
                    val origin = Vec3(-5.0 + i * 0.07, 8.5, -0.5)
                    val field = SpotlightField(shape, shape.range, 10, origin, index, true, radius) { error("fallback") }
                    for (face in field.patches) for (v in face.brightness) hash = hash * 31 + v.toBits()
                }
                return hash
            }
            val expected = sweep()
            repeat(6) { assertEquals(expected, sweep()) }
            val times = LongArray(11) {
                val start = System.nanoTime()
                val hash = sweep()
                val elapsed = System.nanoTime() - start
                assertEquals(expected, hash)
                elapsed
            }.sorted()
            println("PD_BENCH sweep-$radius median_us=${times[5] / 40000} hash=$expected")
        }
    }
}
