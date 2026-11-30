package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.math.ResourceId
import java.util.UUID

/**
 * 条件守卫（CP-08）：把条件映射为“保留/退休”，按事件或固定周期求值。
 *
 * 守卫只消费 owner 状态与只读输入，不重复定义 owner 失效政策（那是 CP-02），
 * 也不产生条件数据（CP-06/07 提供输入）。
 */
enum class GuardScope { INSTANCE, MEMBER }

/** 退休动作：停止出生保留已有成员，或直接移除。 */
enum class GuardPolicy { STOP, REMOVE }

/** 条件求值失败时的处理方式。 */
enum class GuardErrorPolicy {
    /** 记录一次错误后继续，不刷日志。 */
    IGNORE,

    /** 停止该实例的出生。 */
    STOP,

    /** 移除该实例。 */
    REMOVE,

    /** 把实例标为失败并上报 lastError。 */
    FAIL,
}

/** 退休目标：整个实例，或按 key 模式选中的成员。 */
sealed interface GuardTarget {
    data class Instance(val instance: UUID) : GuardTarget

    data class Member(val instance: UUID, val pattern: String) : GuardTarget

    /** 守卫触发后经实例字段取回，便于宿主索引。 */
    val instanceId: UUID
        get() = when (this) {
            is Instance -> instance
            is Member -> instance
        }
}

/**
 * 守卫声明。
 *
 * - [keepWhile] 不成立或 [retireWhen] 成立 → 退休；
 * - [cadenceTicks] > 0 时按周期巡检；[onEvents] 非空时事件到达立即求值；
 * - [graceTicks] 在决定退休后给一段缓冲，期间条件恢复即取消；
 * - [fadeTicks] 仅对成员级守卫生效：正式移除前把成员来源的 `closing` 变量置 1，
 *   让配方在最后这几刻自行收缩/淡出；条件在消退期内恢复时会把它恢复为 0。
 */
data class GuardSpec(
    val id: UUID,
    val scope: GuardScope,
    val target: GuardTarget,
    val keepWhile: CompiledCondition? = null,
    val retireWhen: CompiledCondition? = null,
    val cadenceTicks: Int = 0,
    val onEvents: Set<WorldEventType> = emptySet(),
    val graceTicks: Int = 0,
    val fadeTicks: Int = 0,
    val policy: GuardPolicy = GuardPolicy.REMOVE,
    val onError: GuardErrorPolicy = GuardErrorPolicy.IGNORE,
    val maxErrors: Int = 8,
    val label: String = "",
    /** 只触发一次：命中后守卫自动退休。 */
    val once: Boolean = false,
    /** 所属维度；周期巡检按维度过滤，避免多维度互相推进到期时刻。 */
    val dimension: ResourceId? = null,
) {
    init {
        require(keepWhile != null || retireWhen != null) { "guard needs at least one condition" }
        require(cadenceTicks >= 0) { "guard cadence must not be negative" }
        require(graceTicks >= 0) { "guard grace must not be negative" }
        require(fadeTicks >= 0) { "guard fade must not be negative" }
        require(fadeTicks == 0 || scope == GuardScope.MEMBER) { "guard fade is member-scoped" }
        require(keepWhile == null || retireWhen == null) { "guard conditions are mutually exclusive" }
        require(cadenceTicks > 0 || onEvents.isNotEmpty()) { "guard needs a cadence or an event trigger" }
        require(WorldEventType.CUSTOM !in onEvents) { "custom events cannot drive guards" }
        require(scope == GuardScope.MEMBER || listOfNotNull(keepWhile, retireWhen).none {
            it.usedInputs.any { name -> name in RuntimeInputs.MEMBER_INPUTS }
        }) { "member inputs require member-scoped guard" }
    }

    val eventDriven: Boolean get() = onEvents.isNotEmpty()
    val periodic: Boolean get() = cadenceTicks > 0
    val instanceId: UUID get() = target.instanceId
}

/** 单次求值结果。 */
data class GuardEvaluation(
    val retire: Boolean,
    val error: RuntimeError? = null,
    val errorPolicy: GuardErrorPolicy = GuardErrorPolicy.IGNORE,
)

/** 一次退休决定的到期记录；grace 期结束时由宿主执行。 */
data class PendingRetire(
    val guardId: UUID,
    val instanceId: UUID,
    val scope: GuardScope,
    val memberPattern: String?,
    /** 非空时退休只作用在这一个成员上，守卫本身保留。 */
    val memberKey: String? = null,
    val policy: GuardPolicy,
    val dueTick: Long,
    /** 成员正式移除前留出的收缩刻数；0 表示立即移除。 */
    val fadeTicks: Int = 0,
    /** 是否已把成员来源的 `closing` 置 1。 */
    val fadeApplied: Boolean = false,
)

/**
 * 守卫评估的纯逻辑。
 *
 * 输入由宿主拼好（实例年龄、owner 状态、成员字段、事件字段、参数），
 * 这里只跑表达式并把异常翻译成 [GuardEvaluation]。
 */
object GuardEvaluator {
    fun evaluate(spec: GuardSpec, input: Map<String, Any?>): GuardEvaluation {
        val keep = spec.keepWhile
        if (keep != null) {
            return try {
                GuardEvaluation(retire = !keep.test(input))
            } catch (error: RuntimeException) {
                GuardEvaluation(
                    retire = false,
                    error = RuntimeError(RuntimeErrorCode.INVALID_ARGUMENT, spec.label, "condition", error.message),
                    errorPolicy = spec.onError,
                )
            }
        }
        val retireWhen = spec.retireWhen
        return try {
            GuardEvaluation(retire = retireWhen != null && retireWhen.test(input))
        } catch (error: RuntimeException) {
            GuardEvaluation(
                retire = false,
                error = RuntimeError(RuntimeErrorCode.INVALID_ARGUMENT, spec.label, "condition", error.message),
                errorPolicy = spec.onError,
            )
        }
    }
}

/**
 * 守卫簿：登记、按事件/周期取到期项、错误预算与 grace 管理。
 *
 * 不持有世界与实例数据，全部由宿主驱动，便于单测和跨维度复用。
 */
class GuardBook(private val maxGuards: Int = MAX_GUARDS) {
    private class Entry(val spec: GuardSpec, var nextDueTick: Long = Long.MIN_VALUE, var errors: Int = 0) {
        var retired: Boolean = false
    }

    private val entries = LinkedHashMap<UUID, Entry>()

    val size: Int get() = entries.size

    fun add(spec: GuardSpec): RuntimeError? {
        if (entries.size >= maxGuards) return RuntimeError.limit()
        if (entries.containsKey(spec.id)) return RuntimeError.exists(spec.id.toString())
        val due = if (spec.cadenceTicks > 0) 0 else Long.MIN_VALUE
        entries[spec.id] = Entry(spec, due)
        return null
    }

    fun remove(id: UUID): Boolean = entries.remove(id) != null

    fun removeForInstance(instance: UUID): Int {
        val removed = entries.values.filter { it.spec.instanceId == instance }.map { it.spec.id }
        removed.forEach(entries::remove)
        return removed.size
    }

    fun guardsFor(instance: UUID): List<GuardSpec> =
        entries.values.filter { it.spec.instanceId == instance }.map { it.spec }

    fun all(): List<GuardSpec> = entries.values.map { it.spec }

    /** 事件驱动的守卫：只返回声明订阅了该事件的项。 */
    fun matchingEvent(event: WorldEvent): List<GuardSpec> {
        if (event.type == WorldEventType.CUSTOM) return emptyList()
        return entries.values.asSequence()
            .filter {
                !it.retired && event.type in it.spec.onEvents &&
                    (it.spec.dimension == null || it.spec.dimension == event.dimension)
            }
            .map { it.spec }
            .toList()
    }

    /**
     * 周期巡检：返回本刻到期且未退休的守卫，并推进下一次到期时刻。
     * 传 [dimension] 时只推进该维度的守卫，避免别的维度把它提前消费。
     */
    fun due(nowTick: Long, dimension: ResourceId? = null): List<GuardSpec> {
        val due = ArrayList<GuardSpec>()
        for (entry in entries.values) {
            val spec = entry.spec
            if (entry.retired || !spec.periodic) continue
            if (dimension != null && spec.dimension != null && spec.dimension != dimension) continue
            if (nowTick >= entry.nextDueTick) {
                due += spec
                entry.nextDueTick = nowTick + spec.cadenceTicks
            }
        }
        return due
    }

    fun recordError(id: UUID): Int {
        val entry = entries[id] ?: return Int.MAX_VALUE
        entry.errors++
        return entry.errors
    }

    fun markRetired(id: UUID) {
        entries[id]?.retired = true
    }

    fun removeRetired(): Int {
        val removed = entries.values.filter { it.retired }.map { it.spec.id }
        removed.forEach(entries::remove)
        return removed.size
    }

    fun clear() = entries.clear()

    private fun instancesWithGuards(): Set<UUID> = entries.values.map { it.spec.instanceId }.toHashSet()

    companion object {
        const val MAX_GUARDS = 4096
    }
}
