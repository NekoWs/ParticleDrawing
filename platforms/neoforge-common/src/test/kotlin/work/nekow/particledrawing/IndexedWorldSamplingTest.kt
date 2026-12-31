package work.nekow.particledrawing

import java.util.UUID
import kotlin.math.tan
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import work.nekow.particledrawing.animation.recipe.RecipeFrame
import work.nekow.particledrawing.api.ForceFieldKind
import work.nekow.particledrawing.api.ParticleForceField
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.core.ParticleFieldSamples
import work.nekow.particledrawing.core.network.FieldPlacement
import work.nekow.particledrawing.light.LightFalloff
import work.nekow.particledrawing.light.LightMath
import work.nekow.particledrawing.light.LightOcclusion
import work.nekow.particledrawing.lighting.ClientLightOccluders
import work.nekow.particledrawing.lighting.DynamicLightManager
import work.nekow.particledrawing.lighting.DynamicLightManager.LightSource
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.WorldBounds

class IndexedWorldSamplingTest {
    private val rng = Random(9348)
    private fun point() = Vec3(rng.nextDouble(-50.0, 50.0), rng.nextDouble(-8.0, 8.0), rng.nextDouble(-50.0, 50.0))

    @Test fun changingLightSetsMatchAllSources() {
        try {
            for (count in listOf(16, 17, 256, 4096, 65, 1, 0)) {
                val lights = List(count) { i ->
                    val p = point()
                    LightSource(UUID(0L, i.toLong()), p.x, p.y, p.z, 12.0, if (i == 0) 64.0 else 8.0,
                        dirZ = if (i % 3 == 0) 1.0 else 0.0, outerCos = 0.7, falloff = LightFalloff.SMOOTH)
                }
                DynamicLightManager.publishSources(lights)
                repeat(100) {
                    val p = point()
                    val expected = lights.maxOfOrNull { l ->
                        LightMath.contributionOf(p.x, p.y, p.z, l.x, l.y, l.z, l.luminance, l.range,
                            l.dirX, l.dirY, l.dirZ, l.innerCos, l.outerCos, l.falloff, l.edge)
                    } ?: 0.0
                    assertEquals(expected, DynamicLightManager.getDynamicLightLevel(p.x, p.y, p.z))
                }
            }
        } finally {
            DynamicLightManager.publishSources(emptyList())
        }
    }

    @Test fun blockLightFiltersTheConeEdgeButKeepsExactPointAndOcclusionSamples() {
        val edge = LightMath.cosOfDegrees(20.0)
        val id = UUID(0L, 1L)
        fun sweep(offset: Double, blocked: Boolean = false): Double {
            val x = 0.5 + 3.0 * tan(Math.toRadians(20.0)) + offset
            val spot = LightSource(id, x, 3.5, 0.5, 15.0, 8.0, dirY = -1.0,
                innerCos = edge, outerCos = edge, falloff = LightFalloff.CONSTANT)
            if (blocked) {
                val wall = WorldBounds(Vec3(0.0, 1.9, 0.4), Vec3(2.0, 2.1, 0.6))
                spot.occlusion = ClientLightOccluders.Snapshot(LightOcclusion.from(listOf(wall)), 1L, Vec3(x, 3.5, 0.5))
            }
            DynamicLightManager.publishSources(listOf(spot))
            return DynamicLightManager.blockLightAt(0, 0, 0)
        }
        try {
            val inside = sweep(-0.01)
            assertEquals(15.0, DynamicLightManager.getDynamicLightLevel(0.5, 0.5, 0.5))
            val outside = sweep(0.01)
            assertEquals(0.0, DynamicLightManager.getDynamicLightLevel(0.5, 0.5, 0.5))
            assertTrue(inside > 7.5 && outside < 7.5 && inside - outside < 0.25)
            assertEquals(0.0, sweep(-0.01, blocked = true))
            DynamicLightManager.publishSources(listOf(LightSource(id, 0.5, 3.5, 0.5, 15.0, 8.0)))
            assertEquals(DynamicLightManager.getDynamicLightLevel(0.5, 0.5, 0.5), DynamicLightManager.blockLightAt(0, 0, 0))
        } finally {
            DynamicLightManager.publishSources(emptyList())
        }
    }

    @Test fun movingAndMissingAnchorsPreserveFieldOrder() {
        val fields = ParticleFieldSamples()
        val placements = List(133) { i ->
            FieldPlacement(ParticleForceField(ForceFieldKind.entries[i % 4], if (i % 2 == 0) 12.0 else 44.0,
                0.4, seed = i), RecipeAnchor(point(), entityId = i))
        }
        repeat(3) { frame ->
            fun resolve(a: RecipeAnchor) = if (a.entityId % 7 == frame) null
                else RecipeFrame(a.position.add(frame * 6.0, 0.0, 0.0), 37f, 19f, true)
            fields.refresh(placements, ::resolve)
            repeat(60) {
                val p = point()
                val expected = placements.fold(Vec3.ZERO) { sum, (field, anchor) ->
                    val f = resolve(anchor) ?: return@fold sum
                    sum.add(field.acceleration(p.subtract(f.origin), f.velocity(field.direction), 42L))
                }
                assertEquals(expected, fields.accelerationAt(p, 42L))
            }
        }
        fields.refresh(emptyList()) { null }
        assertEquals(Vec3.ZERO, fields.accelerationAt(point(), 1L))
    }
}
