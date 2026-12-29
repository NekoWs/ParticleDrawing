package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.Camera
import org.joml.Quaternionf
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.world.phys.AABB

abstract class LegacyParticleBridge(level: ClientLevel, x: Double, y: Double, z: Double) :
    SingleQuadParticle(level, x, y, z) {
    abstract override fun getRenderBoundingBox(partialTicks: Float): AABB

    protected fun renderSodiumQuad(consumer: VertexConsumer, camera: Camera, rotation: Quaternionf, partialTick: Float): Boolean {
        super.renderRotatedQuad(consumer, camera, rotation, partialTick)
        return true
    }
}
