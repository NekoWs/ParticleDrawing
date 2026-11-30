package work.nekow.particledrawing.core.server

import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.event.level.LevelEvent
import net.neoforged.neoforge.event.server.ServerStoppingEvent
import net.neoforged.neoforge.event.tick.ServerTickEvent
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.api.ParticleForceFields
import work.nekow.particledrawing.animation.ServerAnimationManager
import work.nekow.particledrawing.animation.ServerEffectManager
import work.nekow.particledrawing.command.CommandParticleGroups
import work.nekow.particledrawing.util.ParticleUtils
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.runtime.RuntimeWorlds
import work.nekow.particledrawing.math.ResourceId
import java.util.UUID

/**
 * 服务端 tick 事件处理器：驱动粒子引擎与动画播放器每 tick 更新。
 */
@EventBusSubscriber(modid = ParticleDrawing.MODID)
@Suppress("unused")
object ServerParticleHandler {
    /** 玩家最近一次所在维度；用于区分同维度重生（客户端不重建关卡）与跨维度重生。 */
    private val lastDimensions = HashMap<UUID, ResourceId>()

    @SubscribeEvent
    @JvmStatic
    fun onServerTick(event: ServerTickEvent.Post) {
        val server = event.server
        // 原子运行时：每维度调度、实例守卫、LOD、指标（先于普通粒子上限回收推进）
        RuntimeServer.tick(server)
        // 先推进编排式动画调度，任务可能在同一 tick 内生成粒子
        AnimationScheduler.tick()
        // 特效 API：推进参考时钟并批量下发本 tick 累积的可移动锚点更新
        ServerEffectManager.tickClocks()
        ServerEffectManager.flushAnchorUpdates(server)
        // 发射器：定期给刚进范围或后进服的玩家补发声明
        ServerEmitterManager.tick(server)
        ServerParticleSources.tick(server)
        for (level in server.allLevels) {
            val dim = ParticleUtils.dimensionUUID(level)
            // 清掉该维度已播完（非循环）的播放记录，避免迟到玩家收到已结束的播放
            ServerAnimationManager.removeFinished(dim, level.gameTime)
            val engine = ServerParticleEngine.getOrCreate(dim)
            engine.tick(level.players())
            CommandParticleGroups.pruneAnonymous(dim)
        }
    }

    @SubscribeEvent
    @JvmStatic
    fun onLevelUnload(event: LevelEvent.Unload) {
        if (event.level is ServerLevel) {
            val level = event.level as ServerLevel
            RuntimeServer.onLevelUnload(level)
            val dim = ParticleUtils.dimensionUUID(level)
            ServerAnimationManager.stopAll(dim, (event.level as ServerLevel).players())
            ServerEffectManager.stopAll(dim, (event.level as ServerLevel).players())
            ServerEmitterManager.clearDimension(dim, (event.level as ServerLevel).players())
            // 完成信号登记随关卡作废；关卡没了，客户端不会再上报
            ServerProgramCompletion.clearDimension(dim)
            ServerExitCompletion.clearDimension(dim)
            ServerProgramDelivery.clearDimension(dim)
            ServerParticleEngine.clearDimension(dim)
            CommandParticleGroups.discard(dim)
            work.nekow.particledrawing.command.CommandParticleRecipes.discard(dim)
            work.nekow.particledrawing.command.v2.EmitterCommands.discard(dim)
            work.nekow.particledrawing.api.PointSets.discard(dim)
            work.nekow.particledrawing.command.v2.ProgramTemplates.discard(dim)
            ServerEntityParticleEffects.discard(event.level as ServerLevel)
            ServerParticleSources.discard(dim)
            ParticleForceFields.discard(dim)
            // 只清这个维度排的任务：别的维度还有刚排的编排要跑
            AnimationScheduler.clearDimension(dim)
        }
    }

    // 服务器关闭：各维度陆续卸载，剩下的调度任务已无处可用，全清
    @SubscribeEvent
    @JvmStatic
    fun onServerStopping(event: ServerStoppingEvent) {
        // 运行时的停服清理由 RuntimeEventHooks 统一负责，这里不重复调用。
        ServerExitCompletion.clearAll()
        ServerProgramDelivery.clearAll()
        AnimationScheduler.clearAll()
        CommandParticleGroups.discardAll()
        work.nekow.particledrawing.command.CommandParticleRecipes.clear()
        work.nekow.particledrawing.command.v2.EmitterCommands.clear()
        work.nekow.particledrawing.api.PointSets.clear()
        work.nekow.particledrawing.command.v2.ProgramTemplates.clear()
        ServerEntityParticleEffects.clear()
        ServerParticleSources.clear()
        ParticleForceFields.clear()
    }

    // 维度切换 / 重生 / 登录后，客户端会重建 ClientLevel 与原版 ParticleEngine，
    // 本地动画播放的粒子桥接随之销毁，需要重新下发该玩家所在维度的活跃播放，粒子回来后恢复显示。
    @SubscribeEvent
    @JvmStatic
    fun onPlayerChangedDimension(event: PlayerEvent.PlayerChangedDimensionEvent) {
        (event.entity as? ServerPlayer)?.let { player ->
            // NeoForge 的 from/to 是 ResourceKey<Level>，必须经服务器解析成真正的关卡。
            val server = (player.level() as? ServerLevel)?.server
            val oldLevel = lastDimensions[player.uuid]?.let { id -> server?.allLevels?.firstOrNull { RuntimeWorlds.dimension(it) == id } }
                ?: server?.getLevel(event.from)
            oldLevel?.let { level -> RuntimeServer.onPlayerLeave(level, player) }
            server?.getLevel(event.to)?.let { level ->
                RuntimeServer.onPlayerJoin(level, player)
                RuntimeServer.onPlayerDimensionChange(level, player)
            }
            (player.level() as? ServerLevel)?.let { level -> lastDimensions[player.uuid] = RuntimeWorlds.dimension(level) }
            ServerParticleSources.forget(player.uuid)
            ServerAnimationManager.syncPlaybacksToPlayer(player)
            ServerEffectManager.syncPlaybacksToPlayer(player)
            ParticleForceFields.sync(player)
            ServerEmitterManager.syncToPlayer(player)
        }
    }

    @SubscribeEvent
    @JvmStatic
    fun onPlayerRespawn(event: PlayerEvent.PlayerRespawnEvent) {
        (event.entity as? ServerPlayer)?.let { player ->
            val level = player.level() as? ServerLevel
            val current = level?.let(RuntimeWorlds::dimension)
            val previous = lastDimensions[player.uuid]
            // 同维度重生不会重建 ClientLevel，已发送的 standard 来源声明仍然有效；
            // 只有跨维度重生才需要重新声明并补发维度事件（PlayerRespawnEvent 不会触发 PlayerChangedDimensionEvent）。
            if (level != null && current != null && previous != null && previous != current) {
                val oldLevel = level.server.allLevels.firstOrNull { RuntimeWorlds.dimension(it) == previous }
                oldLevel?.let { RuntimeServer.onPlayerLeave(it, player) }
                RuntimeServer.onPlayerJoin(level, player)
                RuntimeServer.onPlayerDimensionChange(level, player)
                ServerParticleSources.forget(player.uuid)
            }
            if (current != null) lastDimensions[player.uuid] = current
            ParticleForceFields.sync(player)
            ServerAnimationManager.syncPlaybacksToPlayer(player)
            ServerEffectManager.syncPlaybacksToPlayer(player)
            ServerEmitterManager.syncToPlayer(player)
        }
    }

    @SubscribeEvent
    @JvmStatic
    fun onPlayerLoggedIn(event: PlayerEvent.PlayerLoggedInEvent) {
        (event.entity as? ServerPlayer)?.let {
            ServerParticleSources.forget(it.uuid)
            (it.level() as? ServerLevel)?.let { level ->
                lastDimensions[it.uuid] = RuntimeWorlds.dimension(level)
                RuntimeServer.onPlayerJoin(level, it)
            }
            ParticleForceFields.sync(it)
            ServerAnimationManager.syncPlaybacksToPlayer(it)
            ServerEffectManager.syncPlaybacksToPlayer(it)
            ServerEmitterManager.syncToPlayer(it)
            // 程序化贴图：登记通常发生在任何人进服之前，进服时补发一遍，客户端按名幂等
            TextureSyncService.sendAll(it)
        }
    }

    @SubscribeEvent
    @JvmStatic
    fun onPlayerLoggedOut(event: PlayerEvent.PlayerLoggedOutEvent) {
        lastDimensions.remove(event.entity.uuid)
        (event.entity as? ServerPlayer)?.let { player ->
            (player.level() as? ServerLevel)?.let { level -> RuntimeServer.onPlayerLeave(level, player) }
        }
        ServerEmitterManager.forgetPlayer(event.entity.uuid)
        ServerParticleSources.forget(event.entity.uuid)
        ServerEffectManager.forgetPlayer(event.entity.uuid)
    }
}
