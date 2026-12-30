package work.nekow.particledrawing.core.client

import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.ParticleEngine
import net.minecraft.client.particle.ParticleRenderType
import net.minecraft.client.particle.QuadParticleGroup
import work.nekow.particledrawing.mixin.fabric.ParticleGroupQueueAccessor
import java.util.ArrayDeque

internal fun batchedQuadRenderType() = ParticleRenderType("particledrawing:batched")

abstract class BatchedQuadGroupBase(engine: ParticleEngine, type: ParticleRenderType) : QuadParticleGroup(engine, type) {
    init {
        // 1.21.9–1.21.11 的基类直接用限长队列，即使覆盖 add 也会挤掉旧粒子。
        (this as ParticleGroupQueueAccessor).pdrawSetParticleQueue(ArrayDeque())
    }

    override fun add(particle: Particle) {
        if (particle is BridgeParticle) particles.add(particle)
    }
}
