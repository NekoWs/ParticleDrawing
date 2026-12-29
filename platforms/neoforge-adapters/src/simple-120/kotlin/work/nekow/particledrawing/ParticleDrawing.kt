package work.nekow.particledrawing

import net.neoforged.fml.ModLoadingContext
import net.neoforged.fml.common.Mod
import net.neoforged.fml.config.ModConfig
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.RegisterCommandsEvent
import work.nekow.particledrawing.command.ParticleDrawCommands
import work.nekow.particledrawing.config.ConfigPlatform
import work.nekow.particledrawing.core.network.PlayChannel
import work.nekow.particledrawing.platform.InstallationMode

@Mod(ParticleDrawing.MODID)
@Suppress("DEPRECATION", "unused")
class ParticleDrawing {
    companion object {
        const val MODID = "particledrawing"
    }

    init {
        val context = ModLoadingContext.get()
        context.registerConfig(ModConfig.Type.SERVER, ConfigPlatform.serverSpec, "particledrawing-server.toml")
        context.registerConfig(ModConfig.Type.CLIENT, ConfigPlatform.clientSpec)
        PlayChannel.register()
        if (InstallationMode.isStandalone()) NeoForge.EVENT_BUS.addListener(::registerCommands)
    }

    private fun registerCommands(event: RegisterCommandsEvent) {
        ParticleDrawCommands.register(event.dispatcher)
    }
}
