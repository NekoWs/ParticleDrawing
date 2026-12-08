package work.nekow.particledrawing.platform

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.AddressMode
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.client.renderer.RenderType
import net.minecraft.commands.CommandSourceStack
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import java.util.function.Predicate
import work.nekow.particledrawing.core.client.enableLinearGlParticleSampling
import work.nekow.particledrawing.core.client.glTextureIdOrNull

internal fun extractedKeyIdentifier(key: ResourceKey<*>): Identifier = key.location()
internal fun extractedGamemastersOnly(): Predicate<CommandSourceStack> = Predicate { it.hasPermission(2) }
internal fun extractedWithoutPermissions(source: CommandSourceStack): CommandSourceStack = source.withPermission(0)
internal fun extractedLightRenderType() = RenderType.lightning()

internal fun createExtractedTexture(name: String, image: NativeImage, linear: Boolean): DynamicTexture =
    DynamicTexture({ name }, image).also {
        if (linear) {
            it.setFilter(true, false)
            it.texture.setAddressMode(AddressMode.CLAMP_TO_EDGE)
            it.texture.glTextureIdOrNull()?.let(::enableLinearGlParticleSampling)
        }
    }

internal fun writeExtractedParticleTransform() = RenderSystem.getDynamicUniforms().writeTransform(
    RenderSystem.getModelViewMatrix(), Vector4f(1f), Vector3f(), Matrix4f(), 1f,
)
