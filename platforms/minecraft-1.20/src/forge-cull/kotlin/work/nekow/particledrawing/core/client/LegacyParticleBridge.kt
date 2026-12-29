package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.Camera
import org.joml.Quaternionf
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.world.phys.AABB

abstract class LegacyParticleBridge(level: ClientLevel, x: Double, y: Double, z: Double) :
    SingleQuadParticle(level, x, y, z) {
    // PD performs its own per-frame frustum check, including trails and custom dimensions.
    override fun shouldCull(): Boolean = false

    abstract fun getRenderBoundingBox(partialTicks: Float): AABB

    protected fun renderSodiumQuad(consumer: VertexConsumer, camera: Camera, rotation: Quaternionf, partialTick: Float): Boolean = false
}
