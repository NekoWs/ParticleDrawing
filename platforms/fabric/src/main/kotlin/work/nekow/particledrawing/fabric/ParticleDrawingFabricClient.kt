package work.nekow.particledrawing.fabric

import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import work.nekow.particledrawing.config.ConfigPlatform
import work.nekow.particledrawing.core.client.ClientAnimationProgramManager
import work.nekow.particledrawing.core.client.ClientTextureLifecycle
import work.nekow.particledrawing.core.client.ParticleRenderHandler
import work.nekow.particledrawing.core.client.ParticleRouteCommand
import work.nekow.particledrawing.platform.InstallationMode

class ParticleDrawingFabricClient : ClientModInitializer {
    override fun onInitializeClient() {
        ConfigPlatform.loadClient()
        if (InstallationMode.isStandalone()) {
            ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ -> ParticleRouteCommand.register(dispatcher) }
        }
        FabricNetwork.registerClient()
        val disconnects = ClientPlayDisconnects()
        ClientTickEvents.END_CLIENT_TICK.register {
            disconnects.run()
            ParticleRenderHandler.onClientTick()
        }
        ClientEntityEvents.ENTITY_LOAD.register { entity, _ -> ClientAnimationProgramManager.onEntityJoin(entity) }
        ClientEntityEvents.ENTITY_UNLOAD.register { entity, _ -> ClientAnimationProgramManager.onEntityLeave(entity) }
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> ClientTextureLifecycle.onLoggingIn() }
        ClientPlayConnectionEvents.DISCONNECT.register { listener, client ->
            disconnects.submit(client, listener, { client.connection }) {
                ClientTextureLifecycle.onLoggingOut()
                ParticleRenderHandler.onClientLevelUnload()
            }
        }
        FabricMinecraftHooks.registerClientEvents()
    }
}
