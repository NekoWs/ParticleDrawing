package work.nekow.particledrawing.platform

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.renderer.texture.DynamicTexture
import work.nekow.particledrawing.core.client.enableLinearGlParticleSampling

internal fun readLegacyPixel(image: NativeImage, x: Int, y: Int): Int = image.getPixel(x, y)

internal fun writeLegacyPixel(image: NativeImage, x: Int, y: Int, argb: Int) = image.setPixel(x, y, argb)

internal fun createLegacyTexture(name: String, image: NativeImage, linear: Boolean): DynamicTexture =
    DynamicTexture(image).also {
        if (linear) {
            it.setFilter(true, false)
            enableLinearGlParticleSampling(it.id)
        }
    }

internal fun closeLegacyTexture(texture: DynamicTexture, image: NativeImage) = image.close()
