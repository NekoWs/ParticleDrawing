package work.nekow.particledrawing.command

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.command.v2.GroupActions
import work.nekow.particledrawing.command.v2.ProgramCommands
import work.nekow.particledrawing.core.server.AnimationScheduler
import java.util.UUID
import work.nekow.particledrawing.i18n.diagnosticSummary
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 命令创建的粒子组；匿名组使用临时名称，随成员到期回收。 */
internal object CommandParticleGroups {
    data class Entry(
        val name: String,
        val group: ParticleGroup,
        val anonymous: Boolean = false,
        val initialPivot: Vec3 = group.pivot,
        var programmed: Boolean = false,
        var activated: Boolean = false,
        var membersReadyTick: Long = 0,
        var flushScheduled: Boolean = false,
        var programState: ProgramCommands.State? = null,
        var morphDraft: GroupActions.MorphConfig? = null,
        val pendingPrograms: MutableList<() -> Unit> = arrayListOf(),
        /** 最近一次延迟/异步动作失败原因；命令返回成功后可通过 advanced group status 查看。 */
        var lastError: String? = null,
        var lastErrorTick: Long = 0L,
        var lastErrorCount: Int = 0,
        var lastErrorLoggedTick: Long = Long.MIN_VALUE,
        /** 最近操作该组的玩家；延迟失败时若仍在线就主动回显一次。 */
        var lastPlayerUuid: java.util.UUID? = null,
    )

    /** 每维度命名组上限，避免命令无限建组把服务端内存吃满。 */
    private const val MAX_GROUPS = 1024

    private val dimensions = HashMap<UUID, LinkedHashMap<String, Entry>>()

    fun checkCapacity(dimension: UUID, name: String) {
        val groups = dimensions[dimension].orEmpty()
        requireLocalized(groups[name]?.anonymous == false || groups.values.count { !it.anonymous } < MAX_GROUPS) {
            translation("error.group.limit", MAX_GROUPS)
        }
    }

    fun install(dimension: UUID, name: String?, group: ParticleGroup): Entry {
        val key = name ?: "anon:${group.id}"
        delete(dimension, key)
        val entry = Entry(key, group, anonymous = name == null)
        dimensions.getOrPut(dimension) { linkedMapOf() }[key] = entry
        return entry
    }

    fun pruneAnonymous(dimension: UUID) {
        val groups = dimensions[dimension] ?: return
        groups.values.removeIf { entry ->
            entry.anonymous && entry.group.manager.getEngine().getGroup(entry.group.id) == null
        }
        if (groups.isEmpty()) dimensions.remove(dimension)
    }

    fun delete(dimension: UUID, name: String): Boolean {
        val groups = dimensions[dimension] ?: return false
        val entry = groups.remove(name) ?: return false
        entry.pendingPrograms.clear()
        // 延迟出生任务与程序 flush 都以组 id 为 owner；删组必须一并撤销，否则到点仍会生成孤儿粒子/程序。
        AnimationScheduler.cancelOwned(entry.group.id)
        entry.group.remove()
        if (groups.isEmpty()) dimensions.remove(dimension)
        return true
    }

    fun clearPrepared(dimension: UUID) {
        names(dimension).forEach { delete(dimension, it) }
    }

    fun get(dimension: UUID, name: String): Entry? = dimensions[dimension]?.get(name)

    fun names(dimension: UUID): List<String> = dimensions[dimension]?.keys?.toList() ?: emptyList()

    fun hasPendingMembers(entry: Entry): Boolean =
        entry.membersReadyTick > AnimationScheduler.currentTick()

    /** 成员仍在错峰生成时合并排队，保持多条命令的录制顺序。 */
    fun runWhenMembersReady(dimension: UUID, entry: Entry, action: () -> Unit): Boolean {
        val remaining = entry.membersReadyTick - AnimationScheduler.currentTick()
        if (remaining <= 0L) {
            action()
            return false
        }
        entry.pendingPrograms += action
        schedulePrograms(dimension, entry)
        return true
    }

    private fun schedulePrograms(dimension: UUID, entry: Entry) {
        if (!entry.flushScheduled) {
            val remaining = entry.membersReadyTick - AnimationScheduler.currentTick()
            entry.flushScheduled = true
            AnimationScheduler.scheduleOwned(dimension, remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), entry.group.id) {
                entry.flushScheduled = false
                if (get(dimension, entry.name) !== entry) {
                    entry.pendingPrograms.clear()
                    return@scheduleOwned
                }
                if (hasPendingMembers(entry)) {
                    schedulePrograms(dimension, entry)
                    return@scheduleOwned
                }
                val queued = entry.pendingPrograms.toList()
                entry.pendingPrograms.clear()
                for (action in queued) {
                    try {
                        action()
                    } catch (error: Throwable) {
                        reportError(entry, error)
                    }
                }
            }
        }
    }

    /** 记录延迟/异步动作失败；已回显成功的命令可以稍后用 advanced group status 查到原因。 */
    fun reportError(entry: Entry, error: Throwable) {
        entry.lastError = error.diagnosticSummary()
        entry.lastErrorTick = AnimationScheduler.currentTick()
        entry.lastErrorCount++
        val logFull = entry.lastErrorCount == 1 || entry.lastErrorTick - entry.lastErrorLoggedTick >= 100L
        if (logFull) {
            entry.lastErrorLoggedTick = entry.lastErrorTick
            org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing").error(
                "[PD-command] 组 {} 的延迟动作失败（第 {} 次）：{}", entry.name, entry.lastErrorCount, entry.lastError, error,
            )
        } else {
            org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing").warn(
                "[PD-command] 组 {} 的延迟动作再次失败（累计 {} 次）：{}", entry.name, entry.lastErrorCount, entry.lastError,
            )
        }
        if (logFull && entry.lastPlayerUuid != null) {
            val player = entry.group.manager.level.server?.playerList?.getPlayer(entry.lastPlayerUuid!!)
            player?.sendSystemMessage(translation("command.v2.group.deferred_failed", entry.name, entry.lastError).component())
        }
    }
    /** 关卡卸载时引擎已经负责销毁，这里只丢弃旧世界引用。 */
    fun discard(dimension: UUID) {
        dimensions.remove(dimension)
    }

    fun discardAll() {
        dimensions.clear()
    }
}
