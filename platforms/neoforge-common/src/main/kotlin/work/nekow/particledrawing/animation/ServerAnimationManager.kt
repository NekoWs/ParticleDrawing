package work.nekow.particledrawing.animation

import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.platform.PlatformCompat
import work.nekow.particledrawing.core.network.CustomPacketPayload
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.platform.LoaderPlatform
import work.nekow.particledrawing.core.network.PlayAnimationDataPayload
import work.nekow.particledrawing.core.network.PlayAnimationPayload
import work.nekow.particledrawing.core.network.StopAnimationPayload
import work.nekow.particledrawing.core.network.VariableUpdatePayload
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import work.nekow.particledrawing.i18n.diagnosticSummary
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

// 服务端动画管理器（权威播放/停止/变量）：只下发动画定义、停止命令与变量更新，播放与渲染全在客户端本地进行。
@Suppress("unused")
object ServerAnimationManager {

    private class Playback(
        val animationId: UUID,
        val dimensionId: UUID,
        val playerIds: Set<UUID>,
        // 重发所需：播放原点与动画定义（维度切换/重生/重连后把播放重新下发给玩家）。
        // 文件播放路径持有 .pdrawc 原始字节；代码生成路径直接持有 ParticleAnimation。
        val origin: Vec3,
        val data: ByteArray?,
        val animation: ParticleAnimation?,
        // 服务端权威进度：起始 gameTime 与时间轴参数（进度 = wrap/clamp(gameTime - startGameTick)）
        val startGameTick: Long,
        val maxMs: Int,
        val loop: Boolean,
        val variableNames: Set<String>,
        val overrides: DeliveredVariables = DeliveredVariables(variableNames),
    )

    private val playbacks = ConcurrentHashMap<UUID, Playback>()
    private val unloading = hashSetOf<UUID>()

    internal fun requireOpen(dimensionId: UUID) {
        checkLocalized(dimensionId !in unloading) { translation("error.animation.unloading") }
    }

    /** 全局播放记录上限；循环动画不会被 removeFinished 回收，必须有硬上限。 */
    private const val MAX_PLAYBACKS = 128

    private fun checkPlaybackRoom() {
        checkLocalized(playbacks.size < MAX_PLAYBACKS) { translation("error.animation.limit", MAX_PLAYBACKS) }
    }

    /** 启动播放：向玩家下发 .pdrawc 字节、原点与服务端进度起点，返回动画 ID。 */
    @JvmStatic
    fun play(dimensionId: UUID, players: Collection<ServerPlayer>, data: ByteArray, origin: Vec3): UUID {
        requireOpen(dimensionId)
        checkPlaybackRoom()
        // 解析失败必须在登记/下发前失败：否则会留下 maxMs=0、永远清不掉的播放记录，
        // 且客户端收到的坏文件只会各自 warn，命令却显示成功。
        val anim = try {
            AnimationLoader.parse(data)
        } catch (error: Exception) {
            throw work.nekow.particledrawing.i18n.LocalizedArgumentException(
                translation("error.animation.parse", error.diagnosticSummary()), error,
            )
        }
        val id = UUID.randomUUID()
        val startGameTick = players.firstOrNull()?.level()?.gameTime ?: 0L
        val payload = PlayAnimationPayload(id, origin.x, origin.y, origin.z, startGameTick, data)
        val ids = HashSet<UUID>()
        for (player in players) {
            LoaderPlatform.sendToPlayer(player, payload)
            ids.add(player.uuid)
        }
        playbacks[id] = Playback(id, dimensionId, ids, origin, data, null, startGameTick, anim.timelineLength(),
            anim.loop, variableNames(anim))
        return id
    }

    /**
     * 播放一个代码生成的 [ParticleAnimation]（结构化载荷直发，不验签）。
     * @return 动画 ID；可随后用 [stop] / [updateVariable] 操作
     */
    @JvmStatic
    fun play(animation: ParticleAnimation, dimensionId: UUID, players: Collection<ServerPlayer>, origin: Vec3): UUID {
        requireOpen(dimensionId)
        checkPlaybackRoom()
        val id = UUID.randomUUID()
        val startGameTick = players.firstOrNull()?.level()?.gameTime ?: 0L
        val payload = PlayAnimationDataPayload(id, origin.x, origin.y, origin.z, startGameTick, animation)
        val ids = HashSet<UUID>()
        for (player in players) {
            LoaderPlatform.sendToPlayer(player, payload)
            ids.add(player.uuid)
        }
        playbacks[id] = Playback(id, dimensionId, ids, origin, null, animation, startGameTick, animation.timelineLength(),
            animation.loop, variableNames(animation))
        return id
    }

    /** [play] 的便捷重载：从首个玩家所在的维度推导 dimensionId。 */
    @JvmStatic
    fun play(animation: ParticleAnimation, players: Collection<ServerPlayer>, origin: Vec3): UUID {
        requireLocalized(players.isNotEmpty()) { translation("error.animation.players") }
        val level: ServerLevel = PlatformCompat.serverLevelOf(players.first())
        return play(animation, ParticleUtils.dimensionUUID(level), players, origin)
    }

    /**
     * 把玩家所在维度内、覆盖到该玩家的活跃播放重新下发。
     * 客户端切换维度/重生/重连时原版 ParticleEngine 会被重建、桥接粒子销毁，
     * 重发后按服务端权威进度（同一 startGameTick + gameTime 时钟）从当前帧继续。已播完的非循环播放不再下发。
     */
    @JvmStatic
    fun syncPlaybacksToPlayer(player: ServerPlayer) {
        val level = player.level()
        val dim = ParticleUtils.dimensionUUID(level)
        val gameTime = level.gameTime
        for (pb in playbacks.values) {
            if (pb.dimensionId != dim || player.uuid !in pb.playerIds) continue
            if (AnimationProgress.isFinished(gameTime - pb.startGameTick, pb.maxMs, pb.loop)) continue
            val anim = pb.animation
            if (anim != null) {
                LoaderPlatform.sendToPlayer(
                    player,
                    PlayAnimationDataPayload(pb.animationId, pb.origin.x, pb.origin.y, pb.origin.z, pb.startGameTick, anim)
                )
            } else if (pb.data != null) {
                LoaderPlatform.sendToPlayer(
                    player,
                    PlayAnimationPayload(pb.animationId, pb.origin.x, pb.origin.y, pb.origin.z, pb.startGameTick, pb.data)
                )
            }
            pb.overrides.replay(player.uuid) { name, value ->
                LoaderPlatform.sendToPlayer(player, VariableUpdatePayload(pb.animationId, name, value))
            }
        }
    }

    /** 清理指定维度已播完（非循环）的播放记录（服务端每 tick 调用）。 */
    @JvmStatic
    fun removeFinished(dimensionId: UUID, gameTime: Long) {
        playbacks.entries.removeIf { (_, pb) ->
            pb.dimensionId == dimensionId && AnimationProgress.isFinished(gameTime - pb.startGameTick, pb.maxMs, pb.loop)
        }
    }

    /**
     * 按名称播放 `<gameDir>/animations/<name>.pdrawc`（读取时做服务端验签）。
     * @param name 动画名（不含 .pdrawc 后缀）
     * @return 动画 ID；找不到文件或验签失败时为 null
     */
    @JvmStatic
    fun playByName(
        dimensionId: UUID, players: Collection<ServerPlayer>,
        name: String, origin: Vec3
    ): UUID? {
        val data = AnimationLoader.load(name) ?: return null
        return play(dimensionId, players, data, origin)
    }

    /**
     * 停止指定维度全部播放。
     *
     * 只停这个维度登记的播放，逐个按 ID 通知它覆盖到的玩家；不发「全部停止」，
     * 否则同一名玩家在别的维度正在播的动画会被一起停掉。
     */
    @JvmStatic
    fun stopAll(dimensionId: UUID, players: Collection<ServerPlayer>) {
        val ids = playbacks.values.filter { it.dimensionId == dimensionId }.map { it.animationId }
        for (id in ids) stop(id, players)
    }

    internal fun unload(dimensionId: UUID, players: Collection<ServerPlayer>) {
        // stop 同步通知 onFinished；只在卸载期间阻止回调向这个维度续播。
        if (!unloading.add(dimensionId)) return
        try {
            stopAll(dimensionId, players)
            ServerEffectManager.stopAll(dimensionId, players)
        } finally {
            unloading.remove(dimensionId)
        }
    }

    /**
     * 停止单次播放：只通知该次播放覆盖到的玩家并清理记录。
     * @return 是否存在该次播放
     */
    @JvmStatic
    fun stop(animationId: UUID, players: Collection<ServerPlayer>): Boolean {
        val pb = playbacks.remove(animationId) ?: return false
        sendToPlaybackPlayers(pb, players, StopAnimationPayload(animationId))
        return true
    }

    /** 更新某次播放的变量。 */
    @JvmStatic
    fun updateVariable(animationId: UUID, name: String, value: String, players: Collection<ServerPlayer>) {
        val pb = playbacks[animationId] ?: return
        val payload = VariableUpdatePayload(animationId, name, value)
        for (player in players) {
            if (player.uuid !in pb.playerIds) continue
            pb.overrides.update(player.uuid, name, value)
            LoaderPlatform.sendToPlayer(player, payload)
        }
    }

    /** 更新某维度全部播放的变量（广播到所有正在播放的实例）。 */
    @JvmStatic
    fun updateVariableForDimension(dimensionId: UUID, name: String, value: String, players: Collection<ServerPlayer>) {
        val ids = playbacks.values.filter { it.dimensionId == dimensionId }.map { it.animationId }
        for (id in ids) updateVariable(id, name, value, players)
    }

    /** 该次播放是否仍在进行。 */
    @JvmStatic
    fun isActive(animationId: UUID): Boolean = playbacks.containsKey(animationId)

    /** 列出指定维度的活跃播放 ID 快照（无序）。 */
    @JvmStatic
    fun activePlaybacks(dimensionId: UUID): List<UUID> =
        playbacks.values.filter { it.dimensionId == dimensionId }.map { it.animationId }

    internal fun variableNames(dimensionId: UUID): Set<String> =
        playbacks.values.filter { it.dimensionId == dimensionId }.flatMapTo(sortedSetOf()) { it.variableNames }

    private fun variableNames(animation: ParticleAnimation?): Set<String> =
        animation?.functions.orEmpty().flatMapTo(hashSetOf()) { it.vars.keys }

    /** 列出全部维度的活跃播放 ID 快照（无序）。 */
    @JvmStatic
    fun activePlaybacksAll(): List<UUID> = playbacks.keys.toList()

    /** 该次播放覆盖的玩家 ID 集合快照；不存在时为空集。 */
    @JvmStatic
    fun playbackPlayers(animationId: UUID): Set<UUID> =
        playbacks[animationId]?.playerIds ?: emptySet()

    private fun sendToPlaybackPlayers(pb: Playback, players: Collection<ServerPlayer>, payload: CustomPacketPayload) {
        for (player in players) {
            if (player.uuid in pb.playerIds) LoaderPlatform.sendToPlayer(player, payload)
        }
    }
}
