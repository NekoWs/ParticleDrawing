package work.nekow.particledrawing.fabric

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents
import net.fabricmc.fabric.api.networking.v1.FabricServerConfigurationPacketListenerImpl
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking
import net.fabricmc.fabric.api.resource.v1.ResourceLoader
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.resources.Identifier
import net.minecraft.server.network.ConfigurationTask
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.client.ParticleRenderHandler
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.server.ServerParticleHandler
import work.nekow.particledrawing.lighting.LightPools
import work.nekow.particledrawing.lighting.SpotlightBeams
import work.nekow.particledrawing.mixin.fabric.ClientConnectionAccessor

internal object FabricMinecraftHooks {
    val clientboundPlay get() = PayloadTypeRegistry.clientboundPlay()
    val serverboundPlay get() = PayloadTypeRegistry.serverboundPlay()
    val clientboundConfiguration get() = PayloadTypeRegistry.clientboundConfiguration()
    val serverboundConfiguration get() = PayloadTypeRegistry.serverboundConfiguration()

    fun clientConnection(context: ClientConfigurationNetworking.Context) =
        (context.packetListener() as ClientConnectionAccessor).pdrawGetConnection()
    fun serverListener(context: ServerConfigurationNetworking.Context) = context.packetListener()
    fun addAnimationTask(listener: ServerConfigurationPacketListenerImpl, key: ConfigurationTask.Type) {
        (listener as FabricServerConfigurationPacketListenerImpl).addTask(FabricAnimationSyncTask(key))
    }

    fun registerServerEvents() {
        ServerLevelEvents.LOAD.register { _, level -> RuntimeServer.onLevelLoad(level) }
        ServerLevelEvents.UNLOAD.register { _, level -> ServerParticleHandler.onLevelUnload(level) }
        ServerChunkEvents.CHUNK_LOAD.register { level, chunk, _ -> FabricRuntimeEvents.chunkLoaded(level, chunk) }
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register(ServerParticleHandler::onPlayerChangedDimension)
    }

    fun registerClientEvents() {
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register { _, _ -> ParticleRenderHandler.onClientLevelUnload() }
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(
            Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "particle_textures"),
            ResourceManagerReloadListener { FabricTextureReload.invalidate() },
        )
        LevelRenderEvents.COLLECT_SUBMITS.register { context ->
            val camera = context.levelState().cameraRenderState.pos
            val beams = SpotlightBeams.collect(camera)
            val pools = LightPools.build(camera)
            if (beams.isNotEmpty() || pools != null) {
                context.submitNodeCollector().submitCustomGeometry(context.poseStack(), RenderTypes.lightning()) { pose, vertices ->
                    if (beams.isNotEmpty()) SpotlightBeams.draw(beams, pose, vertices)
                    if (pools != null) LightPools.draw(pools, camera, pose, vertices)
                }
            }
        }
    }
}
