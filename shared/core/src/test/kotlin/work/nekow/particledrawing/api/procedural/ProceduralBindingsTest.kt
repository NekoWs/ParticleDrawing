package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.math.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProceduralBindingsTest {
    @Test
    fun releaseUsesLogicalTickVelocityAndOnlyRemovesSuccessfulSpawns() {
        val binding = ProceduralBinding.surface(4, 42L) { tick, u, v -> Vec3(u + tick * 0.5, v, 0.0) }
        val original = mutableListOf<BindingSample>()
        binding.forEach(4.5) { sample, _ -> original += sample }
        val offered = mutableListOf<ReleasedSample>()
        assertEquals(1, binding.release("tip", 8.0, 0.8, 24, Vec3(0.0, 0.06, 0.0), 2, { true }) {
            offered += it
            it.sample.id == 1L
        })
        assertEquals(original.take(2), offered.map { it.sample })
        offered.forEach {
            assertEquals(0.4, it.velocity.x, 1e-12)
            assertEquals(0.06, it.velocity.y)
            assertEquals(24, it.lifetime)
        }
        assertEquals(3, binding.attachedCount)
        val remaining = mutableListOf<Long>()
        binding.forEach(8.5) { sample, _ -> remaining += sample.id }
        assertEquals(listOf(0L, 2L, 3L), remaining)
        assertEquals(0, binding.release("tip", 8.0, 0.8, 24, Vec3.ZERO, 2, { true }) { error("Repeated release") })

        binding.reset()
        assertEquals(binding.size, binding.attachedCount)
        assertEquals(0, binding.release("tip", 8.0, 0.8, 24, Vec3.ZERO, 2, { true }) { error("Repeated release after seek") })
    }

    @Test
    fun meshWeightsStayFixedAndMissingHistoryDropsInheritance() {
        val pose = MeshPose { tick, id ->
            when (id) {
                11 -> Vec3(tick, 0.0, 0.0)
                12 -> if (tick == 1.0) null else Vec3(tick + 1.0, 0.0, 0.0)
                13 -> Vec3(tick, 1.0 + tick, 0.0)
                else -> null
            }
        }
        val face = BoundTriangle(7, 11, 12, 13)
        val binding = ProceduralBinding.mesh(listOf(face), 8, 42L, pose)
        val stable = mutableListOf<BindingSample>()
        binding.forEach(0.0) { sample, p ->
            stable += sample
            assertEquals(face, sample.triangle)
            assertEquals(sample.u, p.x, 1e-12)
            assertEquals(sample.v, p.y, 1e-12)
            assertTrue(sample.u + sample.v <= 1.0)
        }
        assertEquals(setOf(7), binding.invalidFaces(1.0))
        binding.forEach(2.0) { sample, p ->
            assertEquals(stable[sample.id.toInt()], sample)
            assertEquals(2.0 + sample.u, p.x, 1e-12)
            assertEquals(3.0 * sample.v, p.y, 1e-12)
        }
        val impulse = Vec3(0.0, 0.06, 0.0)
        assertEquals(1, binding.release("missing-history", 2.0, 0.8, 24, impulse, 1, { true }) {
            assertEquals(impulse, it.velocity)
            true
        })
    }
}
