package work.nekow.particledrawing.animation

import work.nekow.particledrawing.platform.PlatformCompat
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.core.network.CustomPacketPayload
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.platform.LoaderPlatform
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Authority
import work.nekow.particledrawing.api.EffectCallbacks
import work.nekow.particledrawing.api.EffectOptions
import work.nekow.particledrawing.api.EffectRegistry
import work.nekow.particledrawing.api.EffectVarStore
import work.nekow.particledrawing.api.Orient
import work.nekow.particledrawing.api.playbackClock
import work.nekow.particledrawing.api.snapshot
import work.nekow.particledrawing.core.network.AnchorUpdateBatchPayload
import work.nekow.particledrawing.core.network.BatchChunking
import work.nekow.particledrawing.core.network.ClockSyncPayload
import work.nekow.particledrawing.core.network.EffectDataPayload
import work.nekow.particledrawing.core.network.PlayEffectPayload
import work.nekow.particledrawing.core.network.StopAnimationPayload
import work.nekow.particledrawing.core.network.VariableUpdatePayload
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

// 服务端特效播放管理器（按 key 播放 .pdrawc + 可移动锚点 + 播放时钟）。
// 资源注册表按 key 播放；可移动锚点每 tick 批量下发一次；时钟支持 seek/暂停/变速。
object ServerEffectManager {

    private val LOGGER: Logger = LogManager.getLogger("ParticleDrawing")

    private class Playback(
        val playbackId: UUID,
        val dimensionId: UUID,
        val playerIds: Set<UUID>,
        val key: Identifier,
        var anchor: Anchor,
        val options: EffectOptions,
        val maxMs: Int,
        val loop: Boolean,
        val clock: PlaybackClock,
        val overrides: DeliveredVariables,
        /** 最近一次覆盖的变量值；服务器读不到客户端运行时，getParam 以此为准。 */
        val vars: EffectVarStore = EffectVarStore(),
    )

    private val playbacks = ConcurrentHashMap<UUID, Playback>()
    private val pendingAnchors = ConcurrentHashMap<UUID, AnchorUpdateBatchPayload.AnchorUpdate>()

    private val requests = HashMap<UUID, EffectRequests>()
    private val waiting = HashSet<UUID>()

    /** 该 key 是否曾下发给这名玩家。 */
    @JvmStatic
    fun wasDelivered(playerId: UUID, key: Identifier): Boolean =
        requests[playerId]?.delivered(key) == true

    /** 请求限速：同一玩家 200ms 内只允许一次特效字节请求。 */
    @JvmStatic
    fun allowEffectRequest(playerId: UUID): Boolean =
        requests.getOrPut(playerId, ::EffectRequests).allow(System.nanoTime())

    internal fun requestEffect(playerId: UUID, key: Identifier) {
        val queue = requests[playerId] ?: return
        queue.enqueue(key)
        if (queue.hasPending()) waiting.add(playerId)
    }

    /** 保持每人 200ms 的下发间隔，同一刻请求多个不同的特效时依次回复。 */
    internal fun flushRequests(server: MinecraftServer) {
        if (waiting.isEmpty()) return
        val now = System.nanoTime()
        val it = waiting.iterator()
        while (it.hasNext()) {
            val id = it.next()
            val player = server.playerList.getPlayer(id)
            val queue = requests[id]
            if (player == null || queue == null) {
                requests.remove(id)
                it.remove()
                continue
            }
            val key = queue.poll(now)
            if (!queue.hasPending()) it.remove()
            if (key == null) continue
            val data = EffectRegistry.dataFor(key) ?: continue
            LoaderPlatform.sendToPlayer(player, EffectDataPayload(key, data))
        }
    }

    private fun rememberDelivered(playerId: UUID, key: Identifier, playbackId: UUID) {
        requests.getOrPut(playerId, ::EffectRequests).remember(key, playbackId)
    }

    /** 玩家登出：清掉他的下发记录。 */
    @JvmStatic
    fun forgetPlayer(playerId: UUID) {
        requests.remove(playerId)
        waiting.remove(playerId)
    }

    internal fun clearRequests() {
        requests.clear()
        waiting.clear()
    }

    /**
     * 播放一个已注册特效。
     * @return 播放 ID；未注册/解析失败抛 [IllegalArgumentException]
     */
    @JvmStatic
    fun play(
        dimensionId: UUID,
        players: Collection<ServerPlayer>,
        key: Identifier,
        anchor: Anchor,
        options: EffectOptions,
    ): UUID = play(dimensionId, players.mapTo(HashSet()) { it.uuid }, key, anchor, options,
        players.firstOrNull()?.level()?.gameTime ?: 0L) { payload ->
        for (player in players) LoaderPlatform.sendToPlayer(player, payload)
    }

    internal fun play(
        dimensionId: UUID, ids: Set<UUID>, key: Identifier, anchor: Anchor, options: EffectOptions,
        startGameTick: Long, send: (PlayEffectPayload) -> Unit,
    ): UUID {
        ServerAnimationManager.requireOpen(dimensionId)
        val data = EffectRegistry.dataFor(key)
            ?: throw LocalizedArgumentException(translation("error.effect.not_registered", key))
        val anim = try {
            PdrawcReader.parse(data)
        } catch (e: Exception) {
            throw LocalizedArgumentException(translation("error.effect.parse", key), e)
        }
        val id = UUID.randomUUID()
        val settings = options.snapshot()
        val loop = settings.loop() ?: anim.loop
        val maxMs = anim.timelineLength()
        val overrides = DeliveredVariables(anim.functions.flatMapTo(hashSetOf()) { it.vars.keys })
        send(PlayEffectPayload(id, key, anchor, settings, startGameTick))
        for (playerId in ids) rememberDelivered(playerId, key, id)
        playbacks[id] = Playback(id, dimensionId, ids, key, anchor, settings, maxMs, loop, settings.playbackClock(), overrides)
        return id
    }

    /** 便捷重载：从首个玩家所在维度推导 dimensionId。 */
    @JvmStatic
    fun play(players: Collection<ServerPlayer>, key: Identifier, anchor: Anchor, options: EffectOptions): UUID {
        requireLocalized(players.isNotEmpty()) { translation("error.animation.players") }
        val level: ServerLevel = PlatformCompat.serverLevelOf(players.first())
        return play(ParticleUtils.dimensionUUID(level), players, key, anchor, options)
    }

    /**
     * 更新可移动锚点（魔法模组每 tick 调用一次）。调用即覆盖最新值，
     * 由 [flushAnchorUpdates] 在服务端 tick 末批量下发。
     *
     * playbackId 没有对应的播放（已停止或已自然播完）时这次更新直接丢弃，
     * 只记一条 debug 日志：没有播放可下发，补写 pending 也会在下发时被丢掉。
     */
    @JvmStatic
    fun updateAnchor(playbackId: UUID, pos: Vec3, velocity: Vec3) {
        val pb = playbacks[playbackId] ?: run {
            LOGGER.debug(translation("log.effect.anchor_missing").resolve(), playbackId)
            return
        }
        val orient = (pb.anchor as? Anchor.Movable)?.orient ?: Orient.VELOCITY
        pb.anchor = Anchor.Movable(pos, velocity, orient)
        pendingAnchors[playbackId] = AnchorUpdateBatchPayload.AnchorUpdate(
            playbackId, pos.x, pos.y, pos.z, velocity.x, velocity.y, velocity.z
        )
    }

    /** 每服务端 tick 末调用：把本 tick 累积的锚点更新按维度批量下发。 */
    @JvmStatic
    fun flushAnchorUpdates(server: MinecraftServer) {
        if (pendingAnchors.isEmpty()) return
        val batches = drainAnchorUpdates()
        for (level in server.allLevels) {
            val recipients = batches[ParticleUtils.dimensionUUID(level)] ?: continue
            for (player in level.players()) {
                val updates = recipients[player.uuid] ?: continue
                for (chunk in BatchChunking.chunks(updates, AnchorUpdateBatchPayload.MAX_BATCH)) {
                    LoaderPlatform.sendToPlayer(player, AnchorUpdateBatchPayload(chunk))
                }
            }
        }
    }

    internal fun drainAnchorUpdates(): Map<UUID, Map<UUID, List<AnchorUpdateBatchPayload.AnchorUpdate>>> {
        val batches = HashMap<UUID, MutableMap<UUID, MutableList<AnchorUpdateBatchPayload.AnchorUpdate>>>()
        for ((id, update) in pendingAnchors) {
            val pb = playbacks[id] ?: continue
            val recipients = batches.getOrPut(pb.dimensionId) { HashMap() }
            for (player in pb.playerIds) recipients.getOrPut(player) { ArrayList() }.add(update)
        }
        pendingAnchors.clear()
        return batches
    }

    /** 每服务端 tick 推进参考时钟并清理已播完的非循环播放。 */
    @JvmStatic
    fun tickClocks() {
        val toRemove = ArrayList<UUID>()
        for (pb in playbacks.values) {
            pb.clock.advanceLongRunning()
            if (!pb.loop && pb.maxMs > 0 && pb.clock.position >= pb.maxMs) toRemove.add(pb.playbackId)
        }
        for (id in toRemove) {
            removePlayback(id, stopped = false) ?: continue
            EffectCallbacks.fireFinished(id)   // 自然播完：触发 onFinished（回调随后清空）
        }
    }

    // 播放控制：仅在服务端权威时才广播

    @JvmStatic
    fun seek(playbackId: UUID, players: Collection<ServerPlayer>, ms: Double): Boolean {
        val pb = playbacks[playbackId] ?: return false
        if (pb.options.authority() != Authority.SERVER) return false
        pb.clock.position = ms
        sendClock(pb, players, seek = true)
        return true
    }

    @JvmStatic
    fun pause(playbackId: UUID, players: Collection<ServerPlayer>): Boolean {
        val pb = playbacks[playbackId] ?: return false
        if (pb.options.authority() != Authority.SERVER) return false
        pb.clock.playing = false
        sendClock(pb, players)
        return true
    }

    @JvmStatic
    fun resume(playbackId: UUID, players: Collection<ServerPlayer>): Boolean {
        val pb = playbacks[playbackId] ?: return false
        if (pb.options.authority() != Authority.SERVER) return false
        pb.clock.playing = true
        sendClock(pb, players)
        return true
    }

    @JvmStatic
    fun setSpeed(playbackId: UUID, players: Collection<ServerPlayer>, speed: Double): Boolean {
        val pb = playbacks[playbackId] ?: return false
        if (pb.options.authority() != Authority.SERVER) return false
        pb.clock.speed = speed
        sendClock(pb, players)
        return true
    }

    private fun sendClock(pb: Playback, players: Collection<ServerPlayer>, seek: Boolean = false) {
        val payload = ClockSyncPayload(pb.playbackId, pb.clock.position, pb.clock.playing, pb.clock.speed, seek)
        for (p in players) {
            if (p.uuid in pb.playerIds) LoaderPlatform.sendToPlayer(p, payload)
        }
    }

    // 停止 / 变量 / 查询

    private fun removePlayback(playbackId: UUID, stopped: Boolean): Playback? {
        val pb = playbacks.remove(playbackId) ?: return null
        pendingAnchors.remove(playbackId)
        for (id in pb.playerIds) requests[id]?.finished(pb.key, playbackId, stopped)
        return pb
    }

    @JvmStatic
    fun stop(playbackId: UUID, players: Collection<ServerPlayer>): Boolean {
        val pb = removePlayback(playbackId, stopped = true) ?: return false
        for (p in players) {
            if (p.uuid in pb.playerIds) LoaderPlatform.sendToPlayer(p, StopAnimationPayload(playbackId))
        }
        EffectCallbacks.fireFinished(playbackId)   // 手动停止也算「放完」
        return true
    }

    /**
     * 停止指定维度全部播放。
     *
     * 只停这个维度登记的播放，逐个按 ID 通知它覆盖到的玩家；不发「全部停止」，
     * 否则同一名玩家在别的维度正在播的特效会被一起停掉。
     */
    @JvmStatic
    fun stopAll(dimensionId: UUID, players: Collection<ServerPlayer>) {
        val ids = playbacks.values.filter { it.dimensionId == dimensionId }.map { it.playbackId }
        for (id in ids) stop(id, players)
    }

    /** 更新某次播放的变量（复用 VariableUpdatePayload，客户端同一链路处理）。 */
    @JvmStatic
    fun updateVariable(playbackId: UUID, name: String, value: String, players: Collection<ServerPlayer>) {
        val pb = playbacks[playbackId] ?: return
        pb.vars.set(name, value)
        val payload = VariableUpdatePayload(playbackId, name, value)
        for (p in players) {
            if (p.uuid !in pb.playerIds) continue
            pb.overrides.update(p.uuid, name, value)
            LoaderPlatform.sendToPlayer(p, payload)
        }
        EffectCallbacks.fireParamChanged(playbackId, name, value)
    }

    /** 读回最近一次覆盖的变量值（数字）；从未设置过返回 null。 */
    @JvmStatic
    fun getParam(playbackId: UUID, name: String): Double? {
        val pb = playbacks[playbackId] ?: return null
        return pb.vars.getDouble(name)
    }

    @JvmStatic
    fun isActive(playbackId: UUID): Boolean = playbacks.containsKey(playbackId)

    /**
     * 维度切换/重生/登录后重发该玩家的活跃播放（与 [ServerAnimationManager.syncPlaybacksToPlayer] 同理）。
     */
    @JvmStatic
    fun syncPlaybacksToPlayer(player: ServerPlayer) {
        val level = player.level()
        syncPlaybacksToPlayer(ParticleUtils.dimensionUUID(level), player.uuid, level.gameTime) {
            LoaderPlatform.sendToPlayer(player, it)
        }
    }

    internal fun syncPlaybacksToPlayer(dim: UUID, playerId: UUID, now: Long, send: (CustomPacketPayload) -> Unit) {
        for (pb in playbacks.values) {
            if (pb.dimensionId != dim || playerId !in pb.playerIds) continue
            if (!pb.loop && pb.maxMs > 0 && pb.clock.position >= pb.maxMs) continue
            val clock = pb.clock
            val options = pb.options.snapshot().startTick(clock.position / 50.0).speed(clock.speed / 50.0)
            send(PlayEffectPayload(pb.playbackId, pb.key, pb.anchor, options, now))
            rememberDelivered(playerId, pb.key, pb.playbackId)
            if (options.authority() == Authority.SERVER) {
                send(ClockSyncPayload(pb.playbackId, clock.position, clock.playing, clock.speed, seek = true))
            }
            pb.overrides.replay(playerId) { name, value -> send(VariableUpdatePayload(pb.playbackId, name, value)) }
        }
    }
}
