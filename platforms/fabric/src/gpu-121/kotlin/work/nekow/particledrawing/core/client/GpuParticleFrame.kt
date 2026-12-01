package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.opengl.GlTexture
import net.minecraft.client.Minecraft
import work.nekow.particledrawing.mixin.fabric.GpuFogBufferAccessor

internal fun gpuLightmapId(client: Minecraft): Int =
    (client.gameRenderer.lightTexture().textureView.texture() as GlTexture).glId()

internal fun gpuParticleFog(fog: GpuBufferSlice): GlParticleFog =
    GlParticleFog.Buffer((fog.buffer() as GpuFogBufferAccessor).pdrawGlHandle(), fog.offset().toLong(), fog.length().toLong())
