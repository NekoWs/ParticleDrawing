package work.nekow.particledrawing.platform

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.neoforged.api.distmarker.Dist
import net.neoforged.fml.ModContainer
import net.neoforged.fml.loading.FMLEnvironment
import net.neoforged.neoforge.client.event.ViewportEvent
import net.neoforged.neoforge.client.network.ClientPacketDistributor
import net.neoforged.fml.config.ModConfig
import work.nekow.particledrawing.config.ConfigPlatform

object VersionPlatform {
    val isClientDist: Boolean get() = FMLEnvironment.getDist() == Dist.CLIENT

    fun sendToServer(payload: CustomPacketPayload) = ClientPacketDistributor.sendToServer(payload)

    fun applyFov(event: ViewportEvent.ComputeFov, fov: Float) {
        event.fov = fov
    }

    fun registerServerConfig(container: ModContainer) {
        container.registerConfig(ModConfig.Type.SYNCED, ConfigPlatform.serverSpec, "particledrawing-server.toml")
    }
}
