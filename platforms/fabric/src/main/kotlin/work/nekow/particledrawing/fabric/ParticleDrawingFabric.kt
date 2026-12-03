package work.nekow.particledrawing.fabric

import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.minecraft.world.level.storage.LevelResource
import work.nekow.particledrawing.command.ParticleDrawCommands
import work.nekow.particledrawing.config.ConfigPlatform
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.server.ServerEntityParticleEffects
import work.nekow.particledrawing.core.server.ServerParticleHandler
import work.nekow.particledrawing.platform.InstallationMode
import work.nekow.particledrawing.platform.LoaderPlatform
import work.nekow.particledrawing.selftest.RuntimeSelfTest

class ParticleDrawingFabric : ModInitializer {
    override fun onInitialize() {
        FabricNetwork.register()
        val standalone = InstallationMode.isStandalone()
        if (standalone) {
            CommandRegistrationCallback.EVENT.register { dispatcher, _, _ -> ParticleDrawCommands.register(dispatcher) }
        }
        ServerLifecycleEvents.SERVER_STARTING.register { server ->
            LoaderPlatform.currentServer = server
            ConfigPlatform.loadServer(server.getWorldPath(LevelResource.ROOT))
        }
        ServerLifecycleEvents.SERVER_STARTED.register { server ->
            RuntimeServer.onServerStarted(server)
            if (standalone && server.isDedicatedServer && java.lang.Boolean.getBoolean("pd.selftest.exit")) {
                RuntimeSelfTest.onServerStarted(server)
                server.halt(false)
            }
        }
        ServerLifecycleEvents.SERVER_STOPPING.register {
            RuntimeServer.onServerStopping()
            ServerParticleHandler.onServerStopping()
        }
        ServerLifecycleEvents.SERVER_STOPPED.register { LoaderPlatform.currentServer = null }
        ServerTickEvents.END_SERVER_TICK.register(ServerParticleHandler::onServerTick)
        ServerPlayConnectionEvents.JOIN.register { listener, _, _ ->
            ServerParticleHandler.onPlayerLoggedIn(listener.player)
        }
        ServerPlayConnectionEvents.DISCONNECT.register { listener, _ ->
            ServerParticleHandler.onPlayerLoggedOut(listener.player)
        }
        ServerPlayerEvents.AFTER_RESPAWN.register { _, player, _ -> ServerParticleHandler.onPlayerRespawn(player) }
        ServerChunkEvents.CHUNK_UNLOAD.register(FabricRuntimeEvents::chunkUnloaded)
        ServerEntityEvents.ENTITY_UNLOAD.register { entity, _ -> ServerEntityParticleEffects.onEntityLeave(entity) }
        ServerLivingEntityEvents.AFTER_DEATH.register { entity, _ -> FabricRuntimeEvents.entityDied(entity) }
        PlayerBlockBreakEvents.AFTER.register { level, _, pos, state, _ -> FabricRuntimeEvents.blockBroken(level, pos, state) }
        FabricMinecraftHooks.registerServerEvents()
    }
}
