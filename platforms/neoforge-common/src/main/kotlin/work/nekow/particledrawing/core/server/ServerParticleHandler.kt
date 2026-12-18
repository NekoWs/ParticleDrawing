package work.nekow.particledrawing.core.server

import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import work.nekow.particledrawing.api.ParticleForceFields
import work.nekow.particledrawing.animation.ServerAnimationManager
import work.nekow.particledrawing.animation.ServerEffectManager
import work.nekow.particledrawing.command.CommandParticleGroups
import work.nekow.particledrawing.util.ParticleUtils
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.runtime.RuntimeWorlds
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.PlatformCompat
import java.util.UUID

/**
 * 服务端 tick 事件处理器：驱动粒子引擎与动画播放器每 tick 更新。
 */
@Suppress("unused")
object ServerParticleHandler {
    /** 玩家最近一次所在维度；用于区分同维度重生（客户端不重建关卡）与跨维度重生。 */
    private val lastDimensions = HashMap<UUID, ResourceId>()
    @JvmStatic
    fun onServerTick(server: MinecraftServer) {
        // 原子运行时：每维度调度、实例守卫、LOD、指标（先于普通粒子上限回收推进）
        RuntimeServer.tick(server)
        // 先推进编排式动画调度，任务可能在同一 tick 内生成粒子
        AnimationScheduler.tick()
        // 特效 API：推进参考时钟并批量下发本 tick 累积的可移动锚点更新
        ServerEffectManager.tickClocks()
        ServerEffectManager.flushRequests(server)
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
    @JvmStatic
    fun onLevelUnload(level: ServerLevel) {
        RuntimeServer.onLevelUnload(level)
        val dim = ParticleUtils.dimensionUUID(level)
        ServerAnimationManager.stopAll(dim, level.players())
        ServerEffectManager.stopAll(dim, level.players())
        ServerEmitterManager.clearDimension(dim, level.players())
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
        ServerEntityParticleEffects.discard(level)
        ServerParticleSources.discard(dim)
        ParticleForceFields.discard(dim)
        // 只清这个维度排的任务：别的维度还有刚排的编排要跑
        AnimationScheduler.clearDimension(dim)
    }

    // 服务器关闭：各维度陆续卸载，剩下的调度任务已无处可用，全清
    @JvmStatic
    fun onServerStopping() {
        lastDimensions.clear()
        ServerEffectManager.clearRequests()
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
    @JvmStatic
    fun onPlayerChangedDimension(player: ServerPlayer, from: ServerLevel?, to: ServerLevel) {
        val oldLevel = lastDimensions[player.uuid]?.let { id ->
            to.server.allLevels.firstOrNull { RuntimeWorlds.dimension(it) == id }
        } ?: from
        oldLevel?.let { RuntimeServer.onPlayerLeave(it, player) }
        RuntimeServer.onPlayerJoin(to, player)
        RuntimeServer.onPlayerDimensionChange(to, player)
        lastDimensions[player.uuid] = RuntimeWorlds.dimension(to)
        ServerParticleSources.forget(player.uuid)
        syncPlaybacks(player)
        ParticleForceFields.sync(player)
        ServerEmitterManager.syncToPlayer(player)
    }

    @JvmStatic
    fun onPlayerRespawn(player: ServerPlayer) {
        val level = PlatformCompat.serverLevelOf(player)
        val current = RuntimeWorlds.dimension(level)
        val previous = lastDimensions.put(player.uuid, current)
        // 同维度重生保留来源声明。跨维度重生补发维度事件并重建来源。
        if (previous != null && previous != current) {
            val oldLevel = level.server.allLevels.firstOrNull { RuntimeWorlds.dimension(it) == previous }
            oldLevel?.let { RuntimeServer.onPlayerLeave(it, player) }
            RuntimeServer.onPlayerJoin(level, player)
            RuntimeServer.onPlayerDimensionChange(level, player)
            ServerParticleSources.forget(player.uuid)
        }
        ParticleForceFields.sync(player)
        syncPlaybacks(player)
        ServerEmitterManager.syncToPlayer(player)
    }

    @JvmStatic
    fun onPlayerLoggedIn(player: ServerPlayer) {
        ServerParticleSources.forget(player.uuid)
        val level = PlatformCompat.serverLevelOf(player)
        lastDimensions[player.uuid] = RuntimeWorlds.dimension(level)
        RuntimeServer.onPlayerJoin(level, player)
        ParticleForceFields.sync(player)
        syncPlaybacks(player)
        ServerEmitterManager.syncToPlayer(player)
        TextureSyncService.sendAll(player)
    }

    @JvmStatic
    fun onPlayerLoggedOut(player: ServerPlayer) {
        lastDimensions.remove(player.uuid)
        val level = PlatformCompat.serverLevelOf(player)
        RuntimeServer.onPlayerLeave(level, player)
        ServerEmitterManager.forgetPlayer(player.uuid)
        ServerParticleSources.forget(player.uuid)
        ServerEffectManager.forgetPlayer(player.uuid)
    }

    private fun syncPlaybacks(player: ServerPlayer) {
        ServerAnimationManager.syncPlaybacksToPlayer(player)
        ServerEffectManager.syncPlaybacksToPlayer(player)
    }
}
