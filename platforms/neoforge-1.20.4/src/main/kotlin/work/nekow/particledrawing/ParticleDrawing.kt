package work.nekow.particledrawing

import net.minecraft.network.chat.Component
import net.neoforged.bus.api.IEventBus
import net.neoforged.fml.ModLoadingContext
import net.neoforged.fml.common.Mod
import net.neoforged.fml.config.ModConfig
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.RegisterCommandsEvent
import net.neoforged.neoforge.network.event.OnGameConfigurationEvent
import work.nekow.particledrawing.command.ParticleDrawCommands
import work.nekow.particledrawing.config.ConfigPlatform
import work.nekow.particledrawing.core.network.NeoForgeNetwork
import work.nekow.particledrawing.core.network.NetworkHandler
import work.nekow.particledrawing.core.server.AnimationSyncConfigTask
import work.nekow.particledrawing.platform.InstallationMode

/**
 * ParticleDrawing 模组入口，在构造时注册服务端与客户端配置。
 */
@Mod(ParticleDrawing.MODID)
@Suppress("unused")
class ParticleDrawing(bus: IEventBus) {
    companion object {
        const val MODID = "particledrawing"
    }

    init {
        val container = ModLoadingContext.get()
        container.registerConfig(ModConfig.Type.SERVER, ConfigPlatform.serverSpec, "particledrawing-server.toml")
        container.registerConfig(ModConfig.Type.CLIENT, ConfigPlatform.clientSpec)

        bus.addListener(NeoForgeNetwork::register)
        if (InstallationMode.isStandalone()) {
            NeoForge.EVENT_BUS.addListener(::registerCommands)
        }
        bus.addListener(::onRegisterConfigurationTasks)
    }

    private fun registerCommands(event: RegisterCommandsEvent) {
        ParticleDrawCommands.register(event.dispatcher)
    }

    private fun onRegisterConfigurationTasks(event: OnGameConfigurationEvent) {
        // A ParticleDrawing server, including an embedded library installation, still
        // requires a matching client. NeoForge checks the protocol of the shared channel.
        if (!NeoForgeNetwork.hasRequiredChannels(event.listener.connection)) {
            event.listener.connection.disconnect(Component.literal("ParticleDrawing requires a matching NeoForge build (protocol ${NetworkHandler.PROTOCOL})."))
            return
        }
        if (InstallationMode.isStandalone()) event.register(AnimationSyncConfigTask())
    }
}
