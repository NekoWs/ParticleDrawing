package work.nekow.particledrawing.core.client

import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.ParticleEngine
import net.minecraft.client.particle.ParticleRenderType
import net.minecraft.client.particle.QuadParticleGroup

internal fun batchedQuadRenderType() = ParticleRenderType("PARTICLE_DRAWING_BATCHED", "PD")

abstract class BatchedQuadGroupBase(engine: ParticleEngine, type: ParticleRenderType) : QuadParticleGroup(engine, type) {
    override fun add(particle: Particle): Boolean {
        // 此分组只接收 PD 桥接粒子，容量由粒子引擎统一控制。
        if (particle !is BridgeParticle) return false
        particles.add(particle)
        return true
    }
}
