package work.nekow.particledrawing.platform

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.neoforged.api.distmarker.Dist
import net.neoforged.fml.ModContainer
import net.neoforged.fml.loading.FMLEnvironment
import net.neoforged.neoforge.client.event.ViewportEvent
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.fml.config.ModConfig
import work.nekow.particledrawing.config.ConfigPlatform

/**
 * 1.21.1 / NeoForge 21.1.x 的版本差异点。
 *
 * 21.1 没有 `ModConfig.Type.SYNCED`，服务端配置用 `SERVER`：配置由服务端下发前由模组自行同步，
 * 行为与 26.x 的 SYNCED 一致（两端都跑同一份 `SERVER_SPEC`）。
 */
object VersionPlatform {
    val isClientDist: Boolean get() = FMLEnvironment.dist == Dist.CLIENT

    fun sendToServer(payload: CustomPacketPayload) = PacketDistributor.sendToServer(payload)

    fun applyFov(event: ViewportEvent.ComputeFov, fov: Float) {
        event.fov = fov.toDouble()
    }

    fun registerServerConfig(container: ModContainer) {
        container.registerConfig(ModConfig.Type.SERVER, ConfigPlatform.serverSpec, "particledrawing-server.toml")
    }
}
