package work.nekow.particledrawing.platform

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.commands.CommandSourceStack
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import java.util.UUID
import java.util.function.Predicate

object PlatformCompat {
    val isClientDist: Boolean get() = LoaderPlatform.isClientDist
    const val supportsCameraOverride = true

    fun sendToServer(payload: CustomPacketPayload) = LoaderPlatform.sendToServer(payload)
    fun clockTime(level: ClientLevel): Long = level.dayTime
    internal fun clientMessage(message: Component) { Minecraft.getInstance().player?.displayClientMessage(message, false) }
    fun cameraPosition(mc: Minecraft): Vec3 = mc.gameRenderer.mainCamera.position()
    fun keyId(key: ResourceKey<Level>): Identifier = extractedKeyIdentifier(key)
    fun lightBlock(packed: Int): Int = LightTexture.block(packed)

    fun lightWithMinimumBlock(packed: Int, minimum: Double): Int {
        val block = (minimum * 16.0).toInt().coerceIn(0, 240)
        val previous = packed and 255
        return if (block > previous) (packed and 255.inv()) or block else packed
    }

    fun serverLevelOf(player: ServerPlayer): ServerLevel = player.level()
    fun clientEntityByUuid(level: ClientLevel, uuid: UUID) = level.entitiesForRendering().firstOrNull { it.uuid == uuid }
    fun markSectionDirty(sectionX: Int, sectionY: Int, sectionZ: Int) =
        Minecraft.getInstance().levelRenderer.setSectionDirty(sectionX, sectionY, sectionZ)
    fun setPixel(image: NativeImage, x: Int, y: Int, argb: Int) = image.setPixel(x, y, argb)
    fun getPixel(image: NativeImage, x: Int, y: Int): Int = image.getPixel(x, y)
    fun registerTexture(id: Identifier, name: String, image: NativeImage, linear: Boolean = false) {
        val texture = try {
            dynamicTexture(name, image, linear)
        } catch (e: Exception) {
            image.close()
            throw e
        }
        try {
            Minecraft.getInstance().textureManager.register(id, texture)
        } catch (e: Exception) {
            closeTexture(texture, image)
            throw e
        }
    }

    fun dynamicTexture(name: String, image: NativeImage, linear: Boolean = false): DynamicTexture =
        createExtractedTexture(name, image, linear)
    fun closeTexture(texture: DynamicTexture, image: NativeImage) = texture.close()
    fun biomeId(level: Level, pos: BlockPos): Identifier? =
        level.getBiome(pos).unwrapKey().map(::extractedKeyIdentifier).orElse(null)

    fun gamemastersOnly(): Predicate<CommandSourceStack> = extractedGamemastersOnly()
    fun withoutPermissions(source: CommandSourceStack): CommandSourceStack = extractedWithoutPermissions(source)
}
