package work.nekow.particledrawing.core.client

import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.ParticleEngine
import net.minecraft.client.particle.ParticleRenderType
import net.minecraft.client.particle.QuadParticleGroup

internal fun batchedQuadRenderType() = ParticleRenderType("particledrawing:batched")

abstract class BatchedQuadGroupBase(engine: ParticleEngine, type: ParticleRenderType) : QuadParticleGroup(engine, type) {
    override fun add(particle: Particle) {
        if (particle is BridgeParticle) particles.add(particle)
    }
}
