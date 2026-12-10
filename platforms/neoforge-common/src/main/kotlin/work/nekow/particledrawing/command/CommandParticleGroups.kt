package work.nekow.particledrawing.command

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.command.v2.GroupActions
import work.nekow.particledrawing.command.v2.ProgramCommands
import java.util.UUID
import work.nekow.particledrawing.i18n.diagnosticSummary
import work.nekow.particledrawing.i18n.component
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
        var programState: ProgramCommands.State? = null,
        var morphDraft: GroupActions.MorphConfig? = null,
        var morphDraftPointCount: Int? = null,
        /** 最近一次延迟或异步动作失败原因，可通过 group <name> status 查看。 */
        var lastError: String? = null,
        var lastErrorTick: Long = 0L,
        var lastErrorCount: Int = 0,
        var lastErrorLoggedTick: Long = Long.MIN_VALUE,
        /** 最近操作该组的玩家；延迟失败时若仍在线就主动回显一次。 */
        var lastPlayerUuid: java.util.UUID? = null,
    ) {
        fun errorAgeTicks(): Long = group.manager.level.server.tickCount.toLong() - lastErrorTick
    }

    private val dimensions = HashMap<UUID, LinkedHashMap<String, Entry>>()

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
            entry.anonymous && entry.group.manager.getGroup(entry.group.id) == null
        }
        if (groups.isEmpty()) dimensions.remove(dimension)
    }

    fun delete(dimension: UUID, name: String): Boolean {
        val groups = dimensions[dimension] ?: return false
        val entry = groups.remove(name) ?: return false
        entry.group.remove()
        if (groups.isEmpty()) dimensions.remove(dimension)
        return true
    }

    fun clearPrepared(dimension: UUID) {
        names(dimension).forEach { delete(dimension, it) }
    }

    fun get(dimension: UUID, name: String): Entry? = dimensions[dimension]?.get(name)

    fun names(dimension: UUID): List<String> = dimensions[dimension]?.keys?.toList() ?: emptyList()

    /** 记录延迟或异步动作失败。 */
    fun reportError(entry: Entry, error: Throwable) {
        entry.lastError = error.diagnosticSummary()
        entry.lastErrorTick = entry.group.manager.level.server.tickCount.toLong()
        entry.lastErrorCount++
        val logFull = entry.lastErrorCount == 1 || entry.lastErrorTick - entry.lastErrorLoggedTick >= 100L
        if (logFull) {
            entry.lastErrorLoggedTick = entry.lastErrorTick
            org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing").error(
                "[PD-command] 组 {} 的延迟动作失败（第 {} 次）：{}", entry.name, entry.lastErrorCount, entry.lastError, error,
            )
        }
        if (logFull && entry.lastPlayerUuid != null) {
            val player = entry.group.manager.level.server.playerList.getPlayer(entry.lastPlayerUuid!!)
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
