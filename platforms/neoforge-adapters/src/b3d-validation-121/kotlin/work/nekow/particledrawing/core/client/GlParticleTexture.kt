package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.opengl.GlTexture
import com.mojang.blaze3d.textures.GpuTexture
import net.neoforged.neoforge.client.blaze3d.validation.ValidationGpuTexture

internal fun GpuTexture?.glTextureIdOrNull(): Int? {
    val texture = if (this is ValidationGpuTexture) getRealTexture() else this
    return (texture as? GlTexture)?.glId()
}
