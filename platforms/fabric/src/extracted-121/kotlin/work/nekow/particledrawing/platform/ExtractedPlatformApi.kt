package work.nekow.particledrawing.platform

import com.mojang.blaze3d.systems.RenderSystem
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

internal fun extractedKeyIdentifier(key: ResourceKey<*>): Identifier = key.identifier()
internal fun extractedGamemastersOnly(): Predicate<CommandSourceStack> = Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)
internal fun extractedWithoutPermissions(source: CommandSourceStack): CommandSourceStack =
    source.withPermission(PermissionSet.NO_PERMISSIONS)
internal fun extractedLightRenderType() = RenderTypes.lightning()

internal fun writeExtractedParticleTransform() = RenderSystem.getDynamicUniforms().writeTransform(
    RenderSystem.getModelViewMatrix(), Vector4f(1f), Vector3f(), Matrix4f(),
)
