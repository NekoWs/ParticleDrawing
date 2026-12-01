package work.nekow.particledrawing.core.client

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.world.phys.AABB

abstract class LegacyParticleBridge(level: ClientLevel, x: Double, y: Double, z: Double) :
    SingleQuadParticle(level, x, y, z) {
    abstract override fun getRenderBoundingBox(partialTicks: Float): AABB
}
