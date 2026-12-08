package work.nekow.particledrawing.platform

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.textures.AddressMode
import net.minecraft.client.renderer.texture.DynamicTexture
import work.nekow.particledrawing.core.client.enableLinearGlParticleSampling
import work.nekow.particledrawing.core.client.glTextureIdOrNull

internal fun readLegacyPixel(image: NativeImage, x: Int, y: Int): Int = image.getPixel(x, y)
internal fun writeLegacyPixel(image: NativeImage, x: Int, y: Int, argb: Int) = image.setPixel(x, y, argb)
internal fun createLegacyTexture(name: String, image: NativeImage, linear: Boolean): DynamicTexture =
    DynamicTexture({ name }, image).also {
        if (linear) {
            it.setFilter(true, false)
            it.texture.setAddressMode(AddressMode.CLAMP_TO_EDGE)
            it.texture.glTextureIdOrNull()?.let(::enableLinearGlParticleSampling)
        }
    }
internal fun closeLegacyTexture(texture: DynamicTexture, image: NativeImage) = texture.close()
