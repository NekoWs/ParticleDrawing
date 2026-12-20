package work.nekow.particledrawing.core.server

import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import work.nekow.particledrawing.platform.LoaderPlatform
import work.nekow.particledrawing.core.network.StopAnimationProgramPayload
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 编排动画的「跑完了」登记表。
 *
 * 服务端无法预知客户端何时收尾（网络延迟、时钟锚点、渲染帧插值都会让它晚一点），
 * 凭估算时间去销毁会提前切掉画面，因此等客户端上报（`ProgramCompletePayload`）：
 * - [onComplete]：上报时回调（服务端主线程）；
 * - [retire]：上报后再等若干 tick 销毁组与粒子，销毁时刻因此与「客户端真正到零」对齐。
 *
 * 兜底：注册时按服务端自己的时间轴末端排一个更晚的销毁（+[FALLBACK_MARGIN_TICKS]），
 * 客户端不在场或一直不上报时不至于让组泄漏；该时刻晚于合理的客户端完成时刻，不会切掉还在收尾的画面。
 *
 * 线程约定：与服务端粒子引擎一致，只在主线程调用。
 */
object ServerProgramCompletion {

    internal val completions = ProgramCompletions(AnimationScheduler.tasks, ::destroy)
    fun onComplete(groupId: UUID, dimensionId: UUID, fallbackTicks: Int, action: (UUID) -> Unit) =
        onComplete(groupId, dimensionId, fallbackTicks.toLong(), action)

    internal fun onComplete(groupId: UUID, dimensionId: UUID, fallbackTicks: Long, action: (UUID) -> Unit) =
        completions.onComplete(groupId, dimensionId, fallbackTicks, action)

    fun retire(groupId: UUID, dimensionId: UUID, graceTicks: Int, fallbackTicks: Int) =
        retire(groupId, dimensionId, graceTicks, fallbackTicks.toLong())

    internal fun retire(groupId: UUID, dimensionId: UUID, graceTicks: Int, fallbackTicks: Long) =
        completions.retire(groupId, dimensionId, graceTicks, fallbackTicks)

    fun rescheduleFallback(groupId: UUID, fallbackTicks: Int) = rescheduleFallback(groupId, fallbackTicks.toLong())
    internal fun rescheduleFallback(groupId: UUID, fallbackTicks: Long) =
        completions.rescheduleFallback(groupId, fallbackTicks)

    internal fun completeFromPlayer(groupId: UUID, playerId: UUID, dimensionId: UUID) {
        if (completions.isDue(groupId, dimensionId) && ServerProgramDelivery.isSent(groupId, playerId)) complete(groupId)
    }

    fun complete(groupId: UUID) = completions.complete(groupId)
    fun cancel(groupId: UUID) = completions.cancel(groupId)
    fun clearDimension(dimensionId: UUID) = completions.clearDimension(dimensionId)
    fun clearAll() = completions.clearAll()

    /** 销毁整组粒子，并让客户端停掉这段程序（粒子已经没了，程序继续跑没有意义）。 */
    private fun destroy(groupId: UUID, dimensionId: UUID) {
        if (ServerExitCompletion.isShrinking(groupId)) return
        val level = levelOf(LoaderPlatform.currentServer, dimensionId) ?: return
        val recipients = ServerProgramDelivery.sentPlayersOf(groupId)
        ServerProgramDelivery.clear(groupId)
        ServerParticleEngine.get(dimensionId)?.destroyGroup(groupId, level.players())
        val stop = StopAnimationProgramPayload(groupId, destroyParticles = false)
        for (player in level.players()) {
            if (recipients.isEmpty() || player.uuid in recipients) {
                LoaderPlatform.sendToPlayer(player, stop)
            }
        }
    }

    private fun levelOf(server: MinecraftServer?, dimensionId: UUID): ServerLevel? {
        if (server == null) return null
        for (level in server.allLevels) {
            if (ParticleUtils.dimensionUUID(level) == dimensionId) return level
        }
        return null
    }
}

/** 每个执行端独立跟踪截止刻、回调和退场，追加指令时重排旧终点。 */
internal class ProgramCompletions(
    private val tasks: ParticleTasks,
    private val destroy: (UUID, UUID) -> Unit,
) {
    /** 兜底销毁比客户端完成信号晚多少 tick。 */
    private val FALLBACK_MARGIN_TICKS = 20

    private class Entry(val dimensionId: UUID) {
        /** 完成时的回调（`onAnimationComplete`）。 */
        var action: ((UUID) -> Unit)? = null

        /** 完成后等多少 tick 销毁（`retire`）；-1 = 不销毁。 */
        var retireGrace: Int = -1

        // 不与同组的延迟出生、追加指令共用任务归属。
        val fallbackOwner = UUID.randomUUID()
        var endTick = 0L
    }

    private val entries = ConcurrentHashMap<UUID, Entry>()

    /** 登记「客户端跑完后回调」；[fallbackTicks] < 0 表示按「立即到点」排兜底。 */
    internal fun onComplete(groupId: UUID, dimensionId: UUID, fallbackTicks: Long, action: (UUID) -> Unit) {
        val entry = entries.computeIfAbsent(groupId) { Entry(dimensionId) }
        entry.action = action
        scheduleFallback(groupId, entry, fallbackTicks)
    }

    /** 登记「客户端跑完后（+[graceTicks]）销毁整组」。 */
    internal fun retire(groupId: UUID, dimensionId: UUID, graceTicks: Int, fallbackTicks: Long) {
        val entry = entries.computeIfAbsent(groupId) { Entry(dimensionId) }
        entry.retireGrace = graceTicks.coerceAtLeast(0)
        scheduleFallback(groupId, entry, fallbackTicks)
    }

    /**
     * 账本往后挪了（追加有限指令、变量缓动重定向、立即赋值取消缓动）：
     * 兜底时刻跟着重排，移除旧任务。
     *
     * 没登记过的组什么都不做（绝大多数组没有完成信号）。
     */
    internal fun rescheduleFallback(groupId: UUID, fallbackTicks: Long) {
        val entry = entries[groupId] ?: return
        scheduleFallback(groupId, entry, fallbackTicks)
    }

    fun isDue(groupId: UUID, dimensionId: UUID): Boolean {
        val entry = entries[groupId] ?: return false
        return entry.dimensionId == dimensionId && tasks.currentTick() >= entry.endTick
    }

    /** 客户端上报完成：回调 + 按需排定销毁。一次性（触发后注销）。 */
    fun complete(groupId: UUID) {
        val entry = entries.remove(groupId) ?: return
        tasks.cancelOwned(entry.fallbackOwner)
        fire(groupId, entry)
    }

    /** 组已停止/销毁：注销登记。 */
    fun cancel(groupId: UUID) {
        entries.remove(groupId)?.let { tasks.cancelOwned(it.fallbackOwner) }
    }

    fun clearDimension(dimensionId: UUID) {
        for ((id, entry) in entries) if (entry.dimensionId == dimensionId) cancel(id)
    }

    fun clearAll() {
        for (id in entries.keys) cancel(id)
    }

    /**
     * 每组只保留一个有效兜底。长期重定向时，旧计时器不再持有组和回调。
     *
     * [fallbackTicks] < 0（账本空了，例如缓动被立即赋值取消）按 0 处理：
     * 已登记的组不能因为账本变空就不再收尾。
     */
    private fun scheduleFallback(groupId: UUID, entry: Entry, fallbackTicks: Long) {
        tasks.cancelOwned(entry.fallbackOwner)
        val remaining = fallbackTicks.coerceAtLeast(0)
        entry.endTick = tasks.currentTick() + remaining
        val delay = remaining + FALLBACK_MARGIN_TICKS
        tasks.scheduleOwned(entry.dimensionId, delay, entry.fallbackOwner) {
            if (entries.remove(groupId, entry)) fire(groupId, entry)
        }
    }

    private fun fire(groupId: UUID, entry: Entry) {
        try {
            entry.action?.invoke(groupId)
        } finally {
            // 调用方回调失败也要兑现 retire，避免无限寿命成员失去清理路径。
            val grace = entry.retireGrace
            if (grace == 0) {
                destroy(groupId, entry.dimensionId)
            } else if (grace > 0) {
                tasks.scheduleOwned(entry.dimensionId, grace, groupId) { destroy(groupId, entry.dimensionId) }
            }
        }
    }
}
