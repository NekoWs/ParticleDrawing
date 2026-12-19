package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.ParticleTickList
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

    @Test fun `运动表不重复积分，移除中间槽不漏掉末项，同号重生不继承旧速度`() {
        val engine = ClientParticleEngine()
        val particles = field<MutableMap<UUID, RenderParticle>>(engine, "particles")
        val ticks = field<ParticleTickList>(engine, "tickParticles")
        val motion = field<List<RenderParticle>>(engine, "motionParticles")
        val advance = ClientParticleEngine::class.java.getDeclaredMethod("syncMotionParticles").apply { isAccessible = true }
        fun spawn(n: Long) = RenderParticle(UUID(0, n), Vec3.ZERO, Color.WHITE, 1f, false, 0, 20).also {
            particles[it.id()] = it
            ticks.add(it)
        }
        val a = spawn(1)
        val b = spawn(2)
        val c = spawn(3)
        repeat(2) { engine.setVelocity(a.id(), 1.0, 0.0, 0.0) }
        engine.setAcceleration(b.id(), 0.0, 0.0, 0.0, 1)
        engine.setVelocity(c.id(), 0.0, 0.0, 3.0)
        assertEquals(listOf(a, b, c), motion)
        advance.invoke(engine)
        advance.invoke(engine)
        assertEquals(2.0, a.x())
        assertEquals(6.0, c.z())
        assertEquals(-1, b.motionSlot)
        assertEquals(listOf(a, c), motion)
        engine.destroyParticles(arrayOf(a.id()))
        assertEquals(-1, a.motionSlot)
        val next = spawn(1)
        advance.invoke(engine)
        assertEquals(2.0, a.x())
        assertEquals(0.0, next.x())
        assertEquals(9.0, c.z())
        engine.attachParticle(c.id(), 1, null, 0.0, 0.0, 0.0, false)
        assertTrue(motion.isEmpty())
        engine.setVelocity(c.id(), 0.0, 0.0, 1.0)
        advance.invoke(engine)
        assertEquals(10.0, c.z())
        engine.trackParticle(c.id(), 0.0, 0.0, 20.0)
        ClientParticleEngine::class.java.getDeclaredMethod("advanceTrackedParticles")
            .apply { isAccessible = true }.invoke(engine)
        assertTrue(motion.isEmpty())
        advance.invoke(engine)
        assertEquals(20.0, c.z())
    }

    @Test
    fun missingParticlesDoNotAccumulateBuffersOrTakeoverIds() {
        val engine = ClientParticleEngine()
        val buffers = field<MutableMap<UUID, TrackBuffer>>(engine, "trackBuffers")
        val particles = field<MutableMap<UUID, RenderParticle>>(engine, "particles")
        val advance = ClientParticleEngine::class.java.getDeclaredMethod("advanceTrackedParticles")
            .apply { isAccessible = true }
        val id = UUID.randomUUID()
        val particle = RenderParticle(id, Vec3.ZERO, Color.WHITE, 1f, false, 0, 20)
        particles[id] = particle
        engine.trackParticle(id, 1.0, 2.0, 3.0)
        advance.invoke(engine)
        assertEquals(Vec3(1.0, 2.0, 3.0), particle.currentPosition())
        assertTrue(particle.takeover.hasPosition)
        assertEquals(1, buffers.size)

        // 收到的 track 包可以对应未装载、因容量拒绝生成或已经移除的粒子。
        particles.remove(id)
        repeat(10000) { engine.trackParticle(UUID.randomUUID(), 0.0, 0.0, 0.0) }
        advance.invoke(engine)
        assertTrue(buffers.isEmpty())
        engine.trackParticle(id, 2.0, 3.0, 4.0)
        assertTrue(buffers.isEmpty())
        val replacement = RenderParticle(id, Vec3.ZERO, Color.WHITE, 1f, false, 0, 20)
        particles[id] = replacement
        advance.invoke(engine)
        assertFalse(replacement.takeover.hasPosition)
    }
}
