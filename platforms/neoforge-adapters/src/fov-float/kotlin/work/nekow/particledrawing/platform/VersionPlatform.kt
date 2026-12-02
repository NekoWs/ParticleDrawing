package work.nekow.particledrawing.platform

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.neoforged.api.distmarker.Dist
import net.neoforged.fml.ModContainer
import net.neoforged.fml.config.ModConfig
import net.neoforged.fml.loading.FMLEnvironment
import net.neoforged.neoforge.client.event.ViewportEvent
import work.nekow.particledrawing.config.ConfigPlatform

object VersionPlatform {
    val isClientDist: Boolean get() = FMLEnvironment.dist == Dist.CLIENT

    fun sendToServer(payload: CustomPacketPayload) = sendLegacyServerbound(payload)

    fun applyFov(event: ViewportEvent.ComputeFov, fov: Float) = event.setFOV(fov)

    fun registerServerConfig(container: ModContainer) {
        container.registerConfig(ModConfig.Type.SERVER, ConfigPlatform.serverSpec, "particledrawing-server.toml")
    }
}
