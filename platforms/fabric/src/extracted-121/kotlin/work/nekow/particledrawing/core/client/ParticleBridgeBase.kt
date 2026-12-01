package work.nekow.particledrawing.core.client

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.client.renderer.texture.TextureAtlasSprite

abstract class ParticleBridgeBase(level: ClientLevel, x: Double, y: Double, z: Double, sprite: TextureAtlasSprite) :
    SingleQuadParticle(level, x, y, z, sprite) {
    final override fun getLightColor(partialTick: Float): Int = getLightCoords(partialTick)

    protected open fun getLightCoords(partialTick: Float): Int = super.getLightColor(partialTick)
}
