package work.nekow.particledrawing

import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import work.nekow.particledrawing.animation.recipe.RecipeFrame
import work.nekow.particledrawing.animation.script.fbm
import work.nekow.particledrawing.api.ForceFieldKind
import work.nekow.particledrawing.api.ParticleForceField
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.core.ParticleFieldSamples
import work.nekow.particledrawing.core.network.FieldPlacement
import work.nekow.particledrawing.lighting.DynamicLightManager
import work.nekow.particledrawing.lighting.DynamicLightManager.LightSource
import work.nekow.particledrawing.math.Vec3

/** PD_SPATIAL_BENCH=1 时单独运行。每轮含一次重建，固定工作量，输出每轮中位数和校验值。 */
class SpatialSamplingBenchmarkTest {
    private val rng = Random(9348)
    private fun point(scale: Double) = Vec3(rng.nextDouble(-scale, scale), rng.nextDouble(-scale, scale),
        rng.nextDouble(-scale, scale))

    private fun runCase(name: String, sample: () -> Long) {
        val expected = sample()
        repeat(5) { assertEquals(expected, sample()) }
        val times = LongArray(11) {
            val start = System.nanoTime()
            val hash = sample()
            val elapsed = System.nanoTime() - start
            assertEquals(expected, hash)
            elapsed
        }.sorted()
        println("PD_BENCH $name median_us=${times[5] / 1000} hash=$expected")
    }

    @Test fun samples() {
        if (System.getenv("PD_SPATIAL_BENCH") != "1") return
        val points = List(10000) { point(48.0) }
        fun lights(count: Int, radius: Double, mixed: Boolean = false) {
            val lights = List(count) { i ->
                val p = point(48.0)
                LightSource(UUID(0L, i.toLong()), p.x, p.y, p.z, 12.0, if (mixed && i == 0) 64.0 else radius)
            }
            runCase("lights-$count-$radius-mixed$mixed") {
                DynamicLightManager.publishSources(lights)
                var hash = 0L
                for (p in points) hash = hash * 31 + DynamicLightManager.getDynamicLightLevel(p.x, p.y, p.z).toBits()
                hash
            }
        }
        try {
            lights(4, 16.0)
            lights(128, 12.0)
            lights(128, 12.0, true)
            lights(128, 64.0)
            lights(1024, 8.0)
        } finally {
            DynamicLightManager.publishSources(emptyList())
        }
        fun fields(n: Int, turbulent: Boolean, radius: Double) {
            val fields = ParticleFieldSamples()
            val spec = List(n) { i ->
                FieldPlacement(ParticleForceField(if (turbulent) ForceFieldKind.TURBULENCE else ForceFieldKind.ATTRACT,
                    radius, 0.3, seed = i), RecipeAnchor(point(if (turbulent) 1.0 else 48.0)))
            }
            val queries = if (turbulent) points.take(1000) else points
            runCase("fields-$n-$radius-turbulent$turbulent") {
                fields.refresh(spec) { RecipeFrame(it.position) }
                var hash = 0L
                for (p in queries) {
                    val v = fields.accelerationAt(p, 173L)
                    hash = ((hash * 31 + v.x.toBits()) * 31 + v.y.toBits()) * 31 + v.z.toBits()
                }
                hash
            }
        }
        fields(4, false, 8.0)
        fields(128, false, 8.0)
        fields(128, false, 128.0)
        fields(4, true, 96.0)
        fields(25, true, 96.0)
        runCase("fbm-8") {
            var hash = 0L
            for (p in points.take(1000)) hash = hash * 31 + fbm(p.x, p.y, p.z, 8, 19357).toBits()
            hash
        }
    }
}
