package work.nekow.particledrawing

import net.minecraftforge.fml.ModLoadingContext
import net.minecraftforge.fml.common.Mod
import net.minecraftforge.fml.config.ModConfig
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.event.RegisterCommandsEvent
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
        if (InstallationMode.isStandalone()) MinecraftForge.EVENT_BUS.addListener(::registerCommands)
    }

    private fun registerCommands(event: RegisterCommandsEvent) {
        ParticleDrawCommands.register(event.dispatcher)
    }
}
