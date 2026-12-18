package work.nekow.particledrawing.core.server

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.platform.LoaderPlatform
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.EmitMode
import work.nekow.particledrawing.core.network.EmitterParams
import work.nekow.particledrawing.core.network.EmitterLimit
import work.nekow.particledrawing.core.network.EmitterSpawnPayload
import work.nekow.particledrawing.core.network.EmitterStopPayload
import work.nekow.particledrawing.core.network.EmitterUpdatePayload
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 服务端发射器登记表：发射行为全部在客户端发生，这里只在声明时登记、变更时更新，
 * 并记录哪些玩家已收到，供玩家后进服或走进范围时补发。
 *
 * 线程约定：与服务端粒子引擎一致，只在主线程调用。
 */
object ServerEmitterManager {

    /** 可见性扫描间隔（tick）：进入/离开范围的玩家在该周期内收到声明或停止包。 */
    private const val CATCH_UP_INTERVAL = 20

    private class Record(
        val dimensionId: UUID,
        val emitterId: UUID,
        var anchor: Anchor,
        var params: EmitterParams,
        val budget: NamespaceBudget?,
    ) {
        private val limit = budget?.let { EmitterLimit(it.namespace, it.limits.maxEmitterParticles) }
        /** 已收到声明的玩家；未收到的不发更新/停止，也顺带不泄露坐标。 */
        val sent: MutableSet<UUID> = HashSet()

        fun declaration(): EmitterSpawnPayload = EmitterSpawnPayload(emitterId, anchor, params, limit)

        fun anchorUpdate(): EmitterUpdatePayload = EmitterUpdatePayload(emitterId, anchor = anchor)

        fun cadenceUpdate(): EmitterUpdatePayload = EmitterUpdatePayload(
            emitterId,
            cadence = EmitterUpdatePayload.EmitterCadence(params.mode, params.spacing, params.intervalMs),
        )

        fun paramsUpdate(): EmitterUpdatePayload = EmitterUpdatePayload(emitterId, params = params)

        /** 只给范围内玩家下发坐标；出界停发，重新进入后发送最新声明。 */
        fun syncVisibility(
            playerId: UUID, visible: Boolean, send: (CustomPacketPayload) -> Unit, anchorChanged: Boolean = false,
        ) {
            if (visible) {
                if (sent.add(playerId)) send(declaration())
                else if (anchorChanged) send(anchorUpdate())
            } else if (sent.remove(playerId)) {
                send(EmitterStopPayload(emitterId))
            }
        }
    }

    private val records = ConcurrentHashMap<UUID, Record>()
    private var tickCounter = 0

    /** 范围判断使用锚点的世界坐标；实体暂时不存在时无法判定。 */
    internal fun anchorPos(anchor: Anchor, entityPosition: (Int) -> Vec3?): Vec3? = when (anchor) {
        is Anchor.Fixed -> anchor.pos
        is Anchor.Entity -> entityPosition(anchor.entityId)?.add(anchor.offset)
        is Anchor.Movable -> anchor.pos
    }

    /** 登记发射器并向维度内可见玩家下发声明，直到显式停止或关卡卸载。 */
    fun start(dimensionId: UUID, anchor: Anchor, params: EmitterParams,
              players: Collection<ServerPlayer>): UUID = start(dimensionId, anchor, params, players, null)

    internal fun start(dimensionId: UUID, anchor: Anchor, params: EmitterParams,
                       players: Collection<ServerPlayer>, budget: NamespaceBudget?): UUID {
        val emitterId = UUID.randomUUID()
        if (budget != null && !budget.startEmitter()) return emitterId
        val record = Record(dimensionId, emitterId, anchor, params, budget)
        records[emitterId] = record
        for (player in players) {
            record.syncVisibility(player.uuid, isWithinRange(player, anchor), { LoaderPlatform.sendToPlayer(player, it) })
        }
        return emitterId
    }

    /**
     * 锚点变更：仍在范围内的玩家收到锚点更新，进入或离开范围时分别发送声明与停止包。
     */
    fun updateAnchor(emitterId: UUID, anchor: Anchor, players: Collection<ServerPlayer>) {
        val record = records[emitterId] ?: return
        record.anchor = anchor
        for (player in players) {
            record.syncVisibility(player.uuid, isWithinRange(player, anchor), { LoaderPlatform.sendToPlayer(player, it) }, anchorChanged = true)
        }
    }

    /** 发射口径变更（间距/间隔）；已经收到过声明的玩家收一小包更新。 */
    fun updateCadence(emitterId: UUID, mode: EmitMode, spacing: Double, intervalMs: Int,
                      players: Collection<ServerPlayer>) {
        val record = records[emitterId] ?: return
        record.params = record.params.copy(mode = mode, spacing = spacing, intervalMs = intervalMs)
        val payload = record.cadenceUpdate()
        for (player in players) {
            if (player.uuid in record.sent) LoaderPlatform.sendToPlayer(player, payload)
        }
    }

    /**
     * 静态参数整份变更（寿命 / 缩放 / 曲线 / 外观 / 抖动等）：已收到声明的玩家收一份参数包，
     * 客户端整份替换。已生成的粒子不受影响。
     */
    fun updateParams(emitterId: UUID, params: EmitterParams, players: Collection<ServerPlayer>) {
        val record = records[emitterId] ?: return
        record.params = params
        val payload = record.paramsUpdate()
        for (player in players) {
            if (player.uuid in record.sent) LoaderPlatform.sendToPlayer(player, payload)
        }
    }

    /** 停掉发射器：已生成的粒子不受影响，各自走完寿命。 */
    fun stop(emitterId: UUID, players: Collection<ServerPlayer>) {
        val record = records.remove(emitterId) ?: return
        record.budget?.stopEmitter()
        val payload = EmitterStopPayload(record.emitterId)
        for (player in players) {
            if (player.uuid in record.sent) LoaderPlatform.sendToPlayer(player, payload)
        }
    }

    fun isActive(emitterId: UUID): Boolean = records.containsKey(emitterId)

    /** 玩家断线：清掉他的「已收到」记录，重进时按当前维度补发。 */
    fun forgetPlayer(playerUuid: UUID) {
        for (record in records.values) record.sent.remove(playerUuid)
    }

    fun clearDimension(dimensionId: UUID, players: Collection<ServerPlayer>) {
        val it = records.entries.iterator()
        while (it.hasNext()) {
            val (_, record) = it.next()
            if (record.dimensionId != dimensionId) continue
            record.budget?.stopEmitter()
            val payload = EmitterStopPayload(record.emitterId)
            for (player in players) {
                if (player.uuid in record.sent) LoaderPlatform.sendToPlayer(player, payload)
            }
            it.remove()
        }
    }

    /**
     * 玩家到达新维度（登录/切维度/重生）后补发该维度里范围内、他还没收到的声明。
     * 客户端换维度会重建渲染层，旧的发射器随之消失，需要重发。
     */
    fun syncToPlayer(player: ServerPlayer) {
        syncToPlayer(ParticleUtils.dimensionUUID(player.level()), player.uuid,
            { isWithinRange(player, it) }, { LoaderPlatform.sendToPlayer(player, it) })
    }

    internal fun syncToPlayer(dim: UUID, playerId: UUID, visible: (Anchor) -> Boolean, send: (CustomPacketPayload) -> Unit) {
        for (record in records.values) {
            if (record.dimensionId != dim) {
                // 客户端已卸载旧维度。下次回来时需要完整声明，不能只发增量更新。
                record.sent.remove(playerId)
            } else {
                record.syncVisibility(playerId, visible(record.anchor), send)
            }
        }
    }

    /**
     * 每服务端 tick：定期同步玩家的可见范围。
     * 时间口径的固定发射器及实体锚点可能没有显式锚点更新，由此检查范围变化。
     */
    fun tick(server: MinecraftServer) {
        if (records.isEmpty()) return
        if (++tickCounter % CATCH_UP_INTERVAL != 0) return
        for (level in server.allLevels) {
            val dim = ParticleUtils.dimensionUUID(level)
            for (record in records.values) {
                if (record.dimensionId != dim) continue
                for (player in level.players()) {
                    record.syncVisibility(player.uuid, isWithinRange(player, record.anchor), { LoaderPlatform.sendToPlayer(player, it) })
                }
            }
        }
    }

    private fun isWithinRange(player: ServerPlayer, anchor: Anchor): Boolean {
        val position = anchorPos(anchor) { id -> player.level().getEntity(id)?.position() } ?: return false
        return ParticleVisibilityManager.isWithinViewDistance(player, position)
    }
}
