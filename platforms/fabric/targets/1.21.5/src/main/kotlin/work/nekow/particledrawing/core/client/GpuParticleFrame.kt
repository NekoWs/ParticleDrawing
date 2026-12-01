package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.opengl.GlTexture
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.FogParameters
import org.joml.Vector4f

internal fun gpuLightmapId(client: Minecraft): Int =
    (client.gameRenderer.lightTexture().target as GlTexture).glId()

internal fun gpuParticleFog(fog: FogParameters): GlParticleFog =
    GlParticleFog.Values(fog.start(), fog.end(), Vector4f(fog.red(), fog.green(), fog.blue(), fog.alpha()), fog.shape().index)
