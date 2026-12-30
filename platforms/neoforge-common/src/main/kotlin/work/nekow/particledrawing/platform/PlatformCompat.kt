package work.nekow.particledrawing.platform

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.texture.DynamicTexture
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import work.nekow.particledrawing.core.client.SceneFilterMode
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.LightCoordsUtil
import net.minecraft.world.level.Level
import java.util.function.Predicate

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

    /** 建动态贴图。26.x 需要带名字的 `Supplier`。 */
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
        if (linear) LinearTexture(name, image) else DynamicTexture({ name }, image)

    private class LinearTexture(name: String, image: NativeImage) : DynamicTexture({ name }, image) {
        init {
            sampler = RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.LINEAR)
        }
    }

    /** 登记失败时释放。26.x 由 `DynamicTexture.close()` 连带释放底图。 */
    fun closeTexture(texture: DynamicTexture, image: NativeImage) = texture.close()

    /** 群系 ID；方块查询用。26.x 的资源键取 `identifier()`。 */
    fun biomeId(level: Level, pos: net.minecraft.core.BlockPos): Identifier? =
        level.getBiome(pos).unwrapKey().map { it.identifier() }.orElse(null)

    /** 命令权限：只允许游戏管理员。 */
    fun gamemastersOnly(): Predicate<CommandSourceStack> = Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)

    fun withoutPermissions(source: CommandSourceStack): CommandSourceStack =
        source.withPermission(net.minecraft.server.permissions.PermissionSet.NO_PERMISSIONS)
}
