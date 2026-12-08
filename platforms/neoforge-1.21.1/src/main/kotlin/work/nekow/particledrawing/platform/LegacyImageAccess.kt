package work.nekow.particledrawing.platform

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.renderer.texture.DynamicTexture
import work.nekow.particledrawing.core.client.enableLinearGlParticleSampling

internal fun readLegacyPixel(image: NativeImage, x: Int, y: Int): Int = swapRedBlue(image.getPixelRGBA(x, y))

internal fun writeLegacyPixel(image: NativeImage, x: Int, y: Int, argb: Int) = image.setPixelRGBA(x, y, swapRedBlue(argb))

internal fun createLegacyTexture(name: String, image: NativeImage, linear: Boolean): DynamicTexture =
    DynamicTexture(image).also {
        if (linear) {
            it.setFilter(true, false)
            enableLinearGlParticleSampling(it.id)
        }
    }

internal fun closeLegacyTexture(texture: DynamicTexture, image: NativeImage) = image.close()

private fun swapRedBlue(color: Int): Int =
    (color and 0xff00ff00.toInt()) or ((color and 255) shl 16) or ((color ushr 16) and 255)
