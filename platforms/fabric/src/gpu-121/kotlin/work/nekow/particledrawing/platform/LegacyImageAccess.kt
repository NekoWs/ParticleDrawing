package work.nekow.particledrawing.platform

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.renderer.texture.DynamicTexture

internal fun readLegacyPixel(image: NativeImage, x: Int, y: Int): Int = image.getPixel(x, y)
internal fun writeLegacyPixel(image: NativeImage, x: Int, y: Int, argb: Int) = image.setPixel(x, y, argb)
internal fun createLegacyTexture(name: String, image: NativeImage) = DynamicTexture({ name }, image)
internal fun closeLegacyTexture(texture: DynamicTexture, image: NativeImage) = texture.close()
