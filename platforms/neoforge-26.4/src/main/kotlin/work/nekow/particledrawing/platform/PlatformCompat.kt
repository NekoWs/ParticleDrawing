package work.nekow.particledrawing.platform

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.texture.TextureProvider2d
import net.minecraft.client.renderer.texture.TextureContents
import net.minecraft.client.renderer.texture.MipmapStrategy
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection
import net.minecraft.server.packs.resources.ResourceManager
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.commands.CommandSourceStack
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.LightCoordsUtil
import net.minecraft.world.level.Level

/**
 * 26.x 的少量跨版本差异点。
 *
 * 共享平台代码通过这里调用两边名字不同或签名不同的 API；1.21.1 目标有同名替换实现
 * （`shared_replacements` 里替换本文件）。
 */
object PlatformCompat {

    val isClientDist: Boolean get() = LoaderPlatform.isClientDist

    /** 该版本能否覆盖玩家相机姿态。 */
    val supportsCameraOverride: Boolean get() = true

    fun sendToServer(payload: CustomPacketPayload) = LoaderPlatform.sendToServer(payload)

    /** 关卡时钟（世界时间）。26.x 是 `overworldClockTime`。 */
    fun clockTime(level: ClientLevel): Long = level.overworldClockTime

    internal fun clientMessage(message: Component) { Minecraft.getInstance().player?.sendSystemMessage(message) }

    fun cameraPosition(mc: Minecraft): net.minecraft.world.phys.Vec3 = mc.gameRenderer.mainCamera().position()

    /** 取资源键的标识。26.x 是 `identifier()`，1.21.1 是 `location()`。 */
    fun keyId(key: ResourceKey<Level>): Identifier = key.identifier()

    /** 取光图里的方块光照分量。26.x 是 `LightCoordsUtil`，1.21.1 是 `LightTexture`。 */
    fun lightBlock(packed: Int): Int = LightCoordsUtil.block(packed)

    /** 保留天空光，将方块光抬到指定的亮度。 */
    fun lightWithMinimumBlock(packed: Int, minimum: Double): Int {
        val block = (minimum * 16.0).toInt().coerceIn(0, 240)
        if (block <= LightCoordsUtil.smoothBlock(packed)) return packed
        return LightCoordsUtil.smoothPack(block, LightCoordsUtil.smoothSky(packed))
    }

    /** 玩家所在服务端关卡。1.21.1 的 `Entity.level()` 静态类型是 `Level`，需要下转。 */
    fun serverLevelOf(player: ServerPlayer): ServerLevel = player.level()

    /** 按 UUID 找客户端世界里的实体。26.x 的 `ClientLevel.getEntity(UUID)` 是 O(1) 直查。 */
    fun clientEntityByUuid(level: ClientLevel, uuid: java.util.UUID) = level.getEntity(uuid)

    /** 标记区块 section 需要重建。26.x 走 `Minecraft.levelExtractor`。 */
    fun markSectionDirty(sectionX: Int, sectionY: Int, sectionZ: Int) {
        Minecraft.getInstance().levelExtractor.setSectionDirty(sectionX, sectionY, sectionZ)
    }

    /** 写一个像素。26.x 是 `setPixel`，1.21.1 是 `setPixelRGBA`。 */
    fun setPixel(image: NativeImage, x: Int, y: Int, argb: Int) = image.setPixel(x, y, argb)

    /** 读一个像素。 */
    fun getPixel(image: NativeImage, x: Int, y: Int): Int = image.getPixel(x, y)

    fun registerTexture(id: Identifier, name: String, image: NativeImage, linear: Boolean = false) {
        val width = image.width
        val height = image.height
        val pixels = image.use { it.getPixels() }
        val metadata = TextureMetadataSection(linear, true, MipmapStrategy.AUTO, TextureMetadataSection.DEFAULT_ALPHA_CUTOFF_BIAS)
        val manager = Minecraft.getInstance().textureManager
        manager.registerProvider(id, object : TextureProvider2d() {
            override fun prepareState(manager: ResourceManager, location: Identifier): TextureContents {
                val copy = NativeImage(width, height, false)
                for (y in 0 until height) for (x in 0 until width) copy.setPixel(x, y, pixels[y * width + x])
                return TextureContents(copy, metadata)
            }
        })
        // The first lookup uploads the texture. Particle render passes may already be open by then.
        try {
            manager.getTexture(id)
        } catch (error: Exception) {
            manager.release(id)
            throw error
        }
    }

    /** 群系 ID；方块查询用。26.x 的资源键取 `identifier()`。 */
    fun biomeId(level: Level, pos: net.minecraft.core.BlockPos): Identifier? =
        level.getBiome(pos).unwrapKey().map { it.identifier() }.orElse(null)

    fun withoutPermissions(source: CommandSourceStack): CommandSourceStack =
        source.withPermission(net.minecraft.server.permissions.PermissionSet.NO_PERMISSIONS)
}
