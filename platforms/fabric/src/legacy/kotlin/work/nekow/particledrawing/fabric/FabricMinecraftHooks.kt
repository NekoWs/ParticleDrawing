package work.nekow.particledrawing.fabric

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents
import net.fabricmc.fabric.api.networking.v1.FabricServerConfigurationNetworkHandler
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking
import net.fabricmc.fabric.api.resource.ResourceManagerHelper
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.RenderType
import net.minecraft.resources.Identifier
import net.minecraft.server.network.ConfigurationTask
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.ResourceManager
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.client.LegacyShaderRegistrar
import work.nekow.particledrawing.core.client.ParticleInstancePass
import work.nekow.particledrawing.core.client.ParticleOitPass
import work.nekow.particledrawing.core.client.ParticleRenderHandler
import work.nekow.particledrawing.core.client.SceneParticlePass
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.server.ServerParticleHandler
import work.nekow.particledrawing.lighting.LightPools
import work.nekow.particledrawing.lighting.SpotlightBeams

internal object FabricMinecraftHooks {
    val clientboundPlay get() = PayloadTypeRegistry.playS2C()
    val serverboundPlay get() = PayloadTypeRegistry.playC2S()
    val clientboundConfiguration get() = PayloadTypeRegistry.configurationS2C()
    val serverboundConfiguration get() = PayloadTypeRegistry.configurationC2S()

    fun clientListener(context: ClientConfigurationNetworking.Context) = context.networkHandler()
    fun serverListener(context: ServerConfigurationNetworking.Context) = context.networkHandler()
    fun addAnimationTask(listener: ServerConfigurationPacketListenerImpl, key: ConfigurationTask.Type) {
        (listener as FabricServerConfigurationNetworkHandler).addTask(FabricAnimationSyncTask(key))
    }

    fun registerServerEvents() {
        ServerWorldEvents.LOAD.register { _, level -> RuntimeServer.onLevelLoad(level) }
        ServerWorldEvents.UNLOAD.register { _, level -> ServerParticleHandler.onLevelUnload(level) }
        ServerChunkEvents.CHUNK_LOAD.register(FabricRuntimeEvents::chunkLoaded)
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(ServerParticleHandler::onPlayerChangedDimension)
    }

    fun registerClientEvents() {
        ClientWorldEvents.AFTER_CLIENT_WORLD_CHANGE.register { _, _ -> ParticleRenderHandler.onClientLevelUnload() }
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(object : SimpleSynchronousResourceReloadListener {
            override fun getFabricId() = Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "particle_textures")
            override fun onResourceManagerReload(manager: ResourceManager) = FabricTextureReload.invalidate()
        })
        CoreShaderRegistrationCallback.EVENT.register { context ->
            val register = LegacyShaderRegistrar(context::register)
            ParticleInstancePass.registerShaders(register)
            ParticleOitPass.registerShaders(register)
            SceneParticlePass.registerShaders(register)
        }
        WorldRenderEvents.LAST.register { context ->
            val pose = context.matrixStack()?.last() ?: return@register
            val camera = context.camera().position
            val beams = SpotlightBeams.collect(camera)
            val pools = LightPools.build(camera)
            if (beams.isEmpty() && pools == null) return@register
            val buffers = Minecraft.getInstance().renderBuffers().bufferSource()
            val type = RenderType.lightning()
            val vertices = buffers.getBuffer(type)
            if (beams.isNotEmpty()) SpotlightBeams.draw(beams, pose, vertices)
            if (pools != null) LightPools.draw(pools, camera, pose, vertices)
            buffers.endBatch(type)
        }
    }
}
