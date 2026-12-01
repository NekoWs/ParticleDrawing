package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.GpuFormat
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget

internal fun createSceneTexture(source: RenderTarget, colorFormat: GpuFormat): TextureTarget =
    TextureTarget("Particle scene", source.width, source.height, true, source.useStencil, colorFormat)
