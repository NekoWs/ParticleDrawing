package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.ParticleTakeover
import work.nekow.particledrawing.core.client.RenderParticle
import work.nekow.particledrawing.core.client.TrackBuffer
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackBufferLifetimeTest {
    @Suppress("UNCHECKED_CAST")
    private fun <T> field(engine: ClientParticleEngine, name: String): T =
        ClientParticleEngine::class.java.getDeclaredField(name).apply { isAccessible = true }.get(engine) as T

    @Test
    fun missingParticlesDoNotAccumulateBuffersOrTakeoverIds() {
        val engine = ClientParticleEngine()
        val buffers = field<MutableMap<UUID, TrackBuffer>>(engine, "trackBuffers")
        val particles = field<MutableMap<UUID, RenderParticle>>(engine, "particles")
        val takeover = field<ParticleTakeover>(engine, "takeover")
        val advance = ClientParticleEngine::class.java.getDeclaredMethod("advanceTrackedParticles")
            .apply { isAccessible = true }
        val id = UUID.randomUUID()
        val particle = RenderParticle(id, Vec3.ZERO, Color.WHITE, 1f, false, 0, 20)
        particles[id] = particle
        engine.trackParticle(id, 1.0, 2.0, 3.0)
        advance.invoke(engine)
        assertEquals(Vec3(1.0, 2.0, 3.0), particle.currentPosition())
        assertTrue(takeover.hasPosition(id))
        assertEquals(1, buffers.size)

        // 收到的 track 包可以对应未装载、因容量拒绝生成或已经移除的粒子。
        particles.remove(id)
        repeat(10000) { engine.trackParticle(UUID.randomUUID(), 0.0, 0.0, 0.0) }
        advance.invoke(engine)
        assertTrue(buffers.isEmpty())
        assertFalse(takeover.hasPosition(id))
        engine.trackParticle(id, 2.0, 3.0, 4.0)
        assertTrue(buffers.isEmpty())
    }
}
