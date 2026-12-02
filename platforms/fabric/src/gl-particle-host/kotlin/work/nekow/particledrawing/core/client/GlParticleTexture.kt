package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.opengl.GlTexture
import com.mojang.blaze3d.textures.GpuTexture

internal fun GpuTexture?.glTextureIdOrNull(): Int? = (this as? GlTexture)?.glId()
