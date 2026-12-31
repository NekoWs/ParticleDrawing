package work.nekow.particledrawing.core.server

import net.minecraft.server.level.ServerPlayer
import work.nekow.particledrawing.api.ExitChannels
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.ParticleExitWatchPayload
import work.nekow.particledrawing.core.network.ParticleExitChannelsPayload
import work.nekow.particledrawing.core.network.CustomPacketPayload
import work.nekow.particledrawing.platform.LoaderPlatform
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 客户端按实际粒子进度回报退场终点。仅服务端主线程登记、确认和回收。 */
object ServerExitCompletion {

    private const val FALLBACK_MARGIN_TICKS = 40

    private class Entry(
        val dimensionId: UUID,
        val ids: List<UUID>,
        val durationTicks: Int,
        val shrinkAndDim: EasingType?,
        val channels: ExitChannels,
        val removeAction: (() -> Unit)?,
    ) {
        val fallbackOwner = UUID.randomUUID()
        val pending = HashMap<UUID, Int>()
    }

    private val entries = ConcurrentHashMap<UUID, Entry>()
    private var nextVersion = 0

    /** 普通尺寸缓动：维持原有的全成员观察范围。 */
    fun start(
        exitId: UUID,
        dimensionId: UUID,
        ids: List<UUID>,
        durationTicks: Int,
        players: Collection<ServerPlayer>,
        removeAction: (() -> Unit)?,
    ) = start(exitId, dimensionId, ids, durationTicks, players, null, removeAction)

    internal fun start(
        exitId: UUID,
        dimensionId: UUID,
        ids: List<UUID>,
        durationTicks: Int,
        players: Collection<ServerPlayer>,
        shrinkAndDim: EasingType?,
        removeAction: (() -> Unit)?,
    ) = start(exitId, dimensionId, ids, durationTicks, players, shrinkAndDim, ExitChannels.SIZE_AND_LIGHT, removeAction)

    internal fun start(
        exitId: UUID, dimensionId: UUID, ids: List<UUID>, durationTicks: Int,
        players: Collection<ServerPlayer>, shrinkAndDim: EasingType?, channels: ExitChannels,
        removeAction: (() -> Unit)?,
    ) {
        cancel(exitId)
        val entry = Entry(dimensionId, ids.toList(), durationTicks, shrinkAndDim, channels, removeAction)
        entries[exitId] = entry
        if (ids.isEmpty()) {
            finish(exitId, entry)
            return
        }

        val engine = ServerParticleEngine.get(dimensionId)
        if (engine != null) {
            for (player in players) {
                val visible = engine.trackedMembers(player.uuid, ids)
                if (visible.isEmpty() || (shrinkAndDim == null && visible.size != ids.size)) continue
                deliver(exitId, entry, player.uuid, visible, append = false) { LoaderPlatform.sendToPlayer(player, it) }
            }
        }
        scheduleFallback(exitId, entry, durationTicks)
    }

    /** 先发送出生与组程序，再给该玩家追加进入视距的成员。 */
    internal fun onTracked(groupId: UUID, playerId: UUID, ids: List<UUID>, send: (CustomPacketPayload) -> Unit) {
        val entry = entries[groupId] ?: return
        if (entry.shrinkAndDim != null && ids.isNotEmpty()) {
            deliver(groupId, entry, playerId, ids, append = playerId in entry.pending, send)
        }
    }

    private fun deliver(
        exitId: UUID, entry: Entry, playerId: UUID, ids: List<UUID>, append: Boolean,
        send: (CustomPacketPayload) -> Unit,
    ) {
        // 追加时换版本，追加前已在途的回报不能代替新成员的完成信号。
        val version = ++nextVersion
        entry.pending[playerId] = version
        val chunks = ids.chunked(ParticleExitWatchPayload.MAX_BATCH)
        for ((index, chunk) in chunks.withIndex()) {
            val watch = ParticleExitWatchPayload(
                exitId, version, entry.durationTicks, chunk, index == chunks.lastIndex, entry.shrinkAndDim, append,
            )
            send(if (entry.channels == ExitChannels.SIZE_AND_LIGHT) watch else ParticleExitChannelsPayload(watch, entry.channels))
        }
    }

    fun complete(exitId: UUID, version: Int, playerId: UUID) {
        val entry = entries[exitId] ?: return
        if (!entry.pending.remove(playerId, version)) return
        if (entry.pending.isEmpty()) finish(exitId, entry)
    }

    fun isPending(exitId: UUID): Boolean = entries.containsKey(exitId)

    /** 旧世界的观察已经失效。最后一人离开时仍按原定兜底收尾，允许中途重新进入。 */
    internal fun forgetPlayer(playerId: UUID, dimensionId: UUID) {
        for (entry in entries.values) {
            if (entry.dimensionId == dimensionId) entry.pending.remove(playerId)
        }
    }

    internal fun isShrinking(groupId: UUID): Boolean = entries[groupId]?.shrinkAndDim != null

    fun cancel(exitId: UUID) {
        entries.remove(exitId)?.let { AnimationScheduler.cancelOwned(it.fallbackOwner) }
    }

    fun clearDimension(dimensionId: UUID) {
        for ((id, entry) in entries) if (entry.dimensionId == dimensionId) cancel(id)
    }

    fun clearAll() {
        for (id in entries.keys) cancel(id)
    }

    fun size(): Int = entries.size

    private fun scheduleFallback(exitId: UUID, entry: Entry, durationTicks: Int) {
        val delay = durationTicks.coerceIn(0, Int.MAX_VALUE - FALLBACK_MARGIN_TICKS) + FALLBACK_MARGIN_TICKS
        AnimationScheduler.scheduleOwned(entry.dimensionId, delay, entry.fallbackOwner) {
            val engine = ServerParticleEngine.get(entry.dimensionId)
            val tracking = if (entry.shrinkAndDim == null) engine?.playersTrackingAll(entry.ids).orEmpty() else null
            entry.pending.keys.removeIf { playerId ->
                val watching = tracking?.contains(playerId) ?: (engine?.playerTracksGroup(playerId, exitId) == true)
                !watching || !onlineInDimension(playerId, entry.dimensionId)
            }
            if (entry.pending.isEmpty()) finish(exitId, entry) else scheduleFallback(exitId, entry, 0)
        }
    }

    private fun onlineInDimension(playerId: UUID, dimensionId: UUID): Boolean {
        val player = LoaderPlatform.currentServer?.playerList?.getPlayer(playerId) ?: return false
        return ParticleUtils.dimensionUUID(player.level()) == dimensionId
    }

    private fun finish(exitId: UUID, entry: Entry) {
        if (!entries.remove(exitId, entry)) return
        AnimationScheduler.cancelOwned(entry.fallbackOwner)
        entry.removeAction?.invoke()
    }
}
