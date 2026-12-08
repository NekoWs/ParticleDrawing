package work.nekow.particledrawing.platform

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.permissions.PermissionSet
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import java.util.function.Predicate
import work.nekow.particledrawing.core.client.enableLinearGlParticleSampling
import work.nekow.particledrawing.core.client.glTextureIdOrNull

internal fun extractedKeyIdentifier(key: ResourceKey<*>): Identifier = key.identifier()
internal fun extractedGamemastersOnly(): Predicate<CommandSourceStack> = Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)
internal fun extractedWithoutPermissions(source: CommandSourceStack): CommandSourceStack =
    source.withPermission(PermissionSet.NO_PERMISSIONS)
internal fun extractedLightRenderType() = RenderTypes.lightning()

internal fun createExtractedTexture(name: String, image: NativeImage, linear: Boolean): DynamicTexture =
    if (linear) LinearExtractedTexture(name, image) else DynamicTexture({ name }, image)

private class LinearExtractedTexture(name: String, image: NativeImage) : DynamicTexture({ name }, image) {
    init {
        sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
        getTexture().glTextureIdOrNull()?.let(::enableLinearGlParticleSampling)
    }
}

internal fun writeExtractedParticleTransform() = RenderSystem.getDynamicUniforms().writeTransform(
    RenderSystem.getModelViewMatrix(), Vector4f(1f), Vector3f(), Matrix4f(),
)
