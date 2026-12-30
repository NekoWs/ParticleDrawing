package work.nekow.particledrawing.platform

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import net.minecraftforge.client.event.ClientPlayerNetworkEvent
import net.minecraftforge.client.event.RegisterClientCommandsEvent
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.event.entity.EntityJoinLevelEvent
import net.minecraftforge.event.entity.EntityLeaveLevelEvent
import net.minecraftforge.event.entity.ProjectileImpactEvent
import net.minecraftforge.event.entity.living.LivingDeathEvent
import net.minecraftforge.event.entity.player.PlayerEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.event.server.ServerStoppingEvent
import net.minecraftforge.event.TickEvent
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.client.ClientAnimationProgramManager
import work.nekow.particledrawing.core.client.ClientTextureLifecycle
import work.nekow.particledrawing.core.client.ParticleRenderHandler
import work.nekow.particledrawing.core.client.ParticleRouteCommand
import work.nekow.particledrawing.core.network.AnimationSyncBeginPayload
import work.nekow.particledrawing.core.server.ServerEntityParticleEffects
import work.nekow.particledrawing.core.server.ServerParticleHandler

@EventBusSubscriber(modid = ParticleDrawing.MODID)
@Suppress("unused", "UNUSED_PARAMETER")
internal object ForgeGameplayEvents {
    @SubscribeEvent @JvmStatic
    fun tick(event: TickEvent.ServerTickEvent) {
        if (event.phase == TickEvent.Phase.END) ServerParticleHandler.onServerTick(event.server)
    }

    @SubscribeEvent @JvmStatic
    fun unload(event: LevelEvent.Unload) {
        (event.level as? ServerLevel)?.let(ServerParticleHandler::onLevelUnload)
    }

    @SubscribeEvent @JvmStatic
    fun stop(event: ServerStoppingEvent) = ServerParticleHandler.onServerStopping()

    @SubscribeEvent @JvmStatic
    fun changeDimension(event: PlayerEvent.PlayerChangedDimensionEvent) {
        val player = event.entity as? ServerPlayer ?: return
        val server = PlatformCompat.serverLevelOf(player).server
        val destination = server.getLevel(event.to) ?: return
        ServerParticleHandler.onPlayerChangedDimension(player, server.getLevel(event.from), destination)
    }

    @SubscribeEvent @JvmStatic
    fun respawn(event: PlayerEvent.PlayerRespawnEvent) {
        (event.entity as? ServerPlayer)?.let(ServerParticleHandler::onPlayerRespawn)
    }

    @SubscribeEvent @JvmStatic
    fun join(event: PlayerEvent.PlayerLoggedInEvent) {
        val player = event.entity as? ServerPlayer ?: return
        if (InstallationMode.isStandalone()) LoaderPlatform.sendToPlayer(player, AnimationSyncBeginPayload)
        ServerParticleHandler.onPlayerLoggedIn(player)
    }

    @SubscribeEvent @JvmStatic
    fun leave(event: PlayerEvent.PlayerLoggedOutEvent) {
        (event.entity as? ServerPlayer)?.let(ServerParticleHandler::onPlayerLoggedOut)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) @JvmStatic
    fun impact(event: ProjectileImpactEvent) {
        ServerEntityParticleEffects.onImpact(event.projectile, event.rayTraceResult, event.isCanceled)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) @JvmStatic
    fun death(event: LivingDeathEvent) {
        if (!event.isCanceled) ServerEntityParticleEffects.onDeath(event.entity)
    }

    @SubscribeEvent @JvmStatic
    fun removeEntity(event: EntityLeaveLevelEvent) {
        if (event.level is ServerLevel) ServerEntityParticleEffects.onEntityLeave(event.entity)
    }
}

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
@Suppress("unused", "UNUSED_PARAMETER")
internal object ForgeClientEvents {
    @SubscribeEvent @JvmStatic
    fun commands(event: RegisterClientCommandsEvent) {
        if (InstallationMode.isStandalone()) ParticleRouteCommand.register(event.dispatcher)
    }

    @SubscribeEvent @JvmStatic
    fun tick(event: TickEvent.ClientTickEvent) {
        if (event.phase == TickEvent.Phase.END) ParticleRenderHandler.onClientTick()
    }

    @SubscribeEvent @JvmStatic
    fun render(event: TickEvent.RenderTickEvent) {
        if (event.phase == TickEvent.Phase.START) ParticleRenderHandler.onRenderFrame(event.renderTickTime)
    }

    @SubscribeEvent @JvmStatic
    fun localPlayerTick(event: TickEvent.PlayerTickEvent) {
        if (event.phase == TickEvent.Phase.END && event.player.level().isClientSide && event.player === Minecraft.getInstance().player) {
            ParticleRenderHandler.onPlayerTick()
        }
    }

    @SubscribeEvent @JvmStatic
    fun unload(event: LevelEvent.Unload) {
        if (event.level is ClientLevel) ParticleRenderHandler.onClientLevelUnload()
    }

    @SubscribeEvent @JvmStatic
    @Suppress("REDUNDANT_CALL_OF_CONVERSION_METHOD")
    fun fov(event: ViewportEvent.ComputeFov) {
        ParticleRenderHandler.fovOverride(event.partialTick.toDouble())?.let { event.fov = it.toDouble() }
    }

    @SubscribeEvent @JvmStatic
    fun addEntity(event: EntityJoinLevelEvent) {
        if (event.level.isClientSide) ClientAnimationProgramManager.onEntityJoin(event.entity)
    }

    @SubscribeEvent @JvmStatic
    fun removeEntity(event: EntityLeaveLevelEvent) {
        if (event.level.isClientSide) ClientAnimationProgramManager.onEntityLeave(event.entity)
    }

    @SubscribeEvent @JvmStatic
    fun join(event: ClientPlayerNetworkEvent.LoggingIn) = ClientTextureLifecycle.onLoggingIn()

    @SubscribeEvent @JvmStatic
    fun leave(event: ClientPlayerNetworkEvent.LoggingOut) = ClientTextureLifecycle.onLoggingOut()
}
