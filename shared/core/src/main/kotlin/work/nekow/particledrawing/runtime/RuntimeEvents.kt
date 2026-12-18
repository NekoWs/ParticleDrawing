package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import java.util.UUID

/**
 * 类型化世界事件（CP-07）。
 *
 * 事件只描述“发生了什么”，不决定订阅者怎么反应。宿主把游戏侧回调翻译成 [WorldEvent]，
 * 也可以由 API 发出自定义事件；命令只能订阅/过滤，避免任意脚本注入。
 */
enum class WorldEventType {
    BLOCK_BREAK,
    BLOCK_PLACE,
    BLOCK_CHANGE,
    CHUNK_LOAD,
    CHUNK_UNLOAD,
    LEVEL_LOAD,
    LEVEL_UNLOAD,
    ENTITY_DEATH,
    ENTITY_REMOVE,
    ENTITY_SPAWN,
    DIMENSION_CHANGE,
    PLAYER_JOIN,
    PLAYER_LEAVE,
    CUSTOM,
    ;

    val label: String get() = name.lowercase()

    companion object {
        @JvmStatic
        fun parse(value: String): WorldEventType? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }

        val BUILTIN: Set<WorldEventType> = entries.filter { it != CUSTOM }.toSet()
    }
}

/**
 * 一次世界事件。
 *
 * [position]/[normal]/[velocity] 为世界坐标；[oldBlock]/[newBlock] 是方块事件的状态 ID；
 * [entity] 是实体事件的主体；[payload] 承载少量闭包数值字段（类型化，不是任意 NBT）。
 */
data class WorldEvent(
    val type: WorldEventType,
    val dimension: ResourceId,
    val gameTick: Long,
    val position: Vec3? = null,
    val normal: Vec3? = null,
    val velocity: Vec3? = null,
    val oldBlock: ResourceId? = null,
    val newBlock: ResourceId? = null,
    val entity: UUID? = null,
    val owner: OwnerRef? = null,
    val customKey: ResourceId? = null,
    val payload: Map<String, Double> = emptyMap(),
) {
    init {
        if (type == WorldEventType.CUSTOM) requireNotNull(customKey) { "custom event needs a key" }
    }
}

/**
 * 事件过滤：类型集合为空表示全部内置类型；自定义事件必须显式列入 [customKeys]。
 *
 * [condition] 在派发时用事件字段求值；表达式错误按派发报告返回，不影响其它订阅。
 */
data class EventFilter(
    val types: Set<WorldEventType> = emptySet(),
    val dimension: ResourceId? = null,
    val center: Vec3? = null,
    val radius: Double = 0.0,
    val owner: OwnerRef? = null,
    val customKeys: Set<ResourceId> = emptySet(),
    val condition: CompiledCondition? = null,
) {
    init {
        // 事件通道不提供成员上下文，条件里不允许引用 member_*。
        require(condition == null || condition.usedInputs.none { it in RuntimeInputs.MEMBER_INPUTS }) {
            "member inputs are not available in event filters"
        }
    }

    fun matches(event: WorldEvent): Boolean {
        if (types.isNotEmpty() && event.type !in types) return false
        // 自定义事件必须显式给出 key：types 为空只表示全部内置类型。
        if (event.type == WorldEventType.CUSTOM) {
            if (event.customKey == null || event.customKey !in customKeys) return false
        }
        if (dimension != null && dimension != event.dimension) return false
        if (owner != null && owner != event.owner) return false
        if (center != null && radius > 0.0) {
            val position = event.position ?: return false
            if (position.distanceToSqr(center) > radius * radius) return false
        }
        return true
    }
}

/** 事件订阅的快照；派发时按 priority 从高到低、同级按注册顺序执行。 */
class EventSubscription internal constructor(
    val id: UUID,
    val filter: EventFilter,
    val once: Boolean,
    val priority: Int,
    val label: String,
    val sequence: Long,
    internal val handler: (WorldEvent) -> Unit,
) {
    internal var active: Boolean = true
    val ownerLabel: String get() = label
}

data class EventDispatchError(
    val subscription: UUID?,
    val label: String,
    val message: String,
)

data class EventDispatchReport(
    val matched: Int = 0,
    val delivered: Int = 0,
    val removed: Int = 0,
    val errors: List<EventDispatchError> = emptyList(),
    val queued: Int = 0,
)

/**
 * 事件通道。
 *
 * 派发期间新产生的事件先入队，当前派发结束后再按顺序处理，避免递归修改订阅表；
 * 单个处理器抛异常只记录到报告，不中断其它订阅。
 */
class EventChannel(private val maxSubscriptions: Int = MAX_SUBSCRIPTIONS) {
    private val subscriptions = LinkedHashMap<UUID, EventSubscription>()
    private var orderedSubscriptions: List<EventSubscription>? = null
    private val pending = ArrayDeque<WorldEvent>()
    private var sequence = 0L
    private var dispatching = false

    val size: Int get() = subscriptions.size

    fun subscribe(
        filter: EventFilter,
        once: Boolean = false,
        priority: Int = 0,
        label: String = "",
        handler: (WorldEvent) -> Unit,
    ): UUID? {
        if (subscriptions.size >= maxSubscriptions) return null
        val id = UUID.randomUUID()
        subscriptions[id] = EventSubscription(id, filter, once, priority, label, sequence++, handler)
        orderedSubscriptions = null
        return id
    }

    /** 取消订阅；返回是否真的移除了一个订阅。 */
    fun unsubscribe(id: UUID): Boolean {
        if (subscriptions.remove(id) == null) return false
        orderedSubscriptions = null
        return true
    }

    /** 按标签前缀批量取消（实例/所有者结束时清理由此管理）。 */
    fun unsubscribeLabel(prefix: String): Int {
        val removed = subscriptions.values.filter { it.label.startsWith(prefix) }.map { it.id }
        removed.forEach(::unsubscribe)
        return removed.size
    }

    fun subscriptions(): List<EventSubscription> = ordered().toList()

    private fun ordered(): List<EventSubscription> = orderedSubscriptions ?: subscriptions.values
        .sortedWith(compareByDescending<EventSubscription> { it.priority }.thenBy { it.sequence })
        .also { orderedSubscriptions = it }

    fun clear() {
        subscriptions.clear()
        orderedSubscriptions = null
        pending.clear()
        sequence = 0
    }

    /**
     * 派发事件。派发过程中再次发出的事件排队，等本次结束后继续，报告里 [EventDispatchReport.queued]
     * 是排队数。
     */
    fun emit(event: WorldEvent): EventDispatchReport {
        if (dispatching) {
            pending.addLast(event)
            return EventDispatchReport(queued = 1)
        }
        dispatching = true
        try {
            var matched = 0
            var delivered = 0
            var removed = 0
            val errors = ArrayList<EventDispatchError>()
            var current = event
            var queueDepth = 0
            while (true) {
                val report = dispatchOne(current)
                matched += report.matched
                delivered += report.delivered
                removed += report.removed
                errors.addAll(report.errors)
                if (pending.isEmpty()) break
                current = pending.removeFirst()
                queueDepth++
            }
            return EventDispatchReport(matched, delivered, removed, errors, queueDepth)
        } finally {
            dispatching = false
            pending.clear()
        }
    }

    private fun dispatchOne(event: WorldEvent): EventDispatchReport {
        val ordered = ordered().filter { it.active && it.filter.matches(event) }
        if (ordered.isEmpty()) return EventDispatchReport()
        val errors = ArrayList<EventDispatchError>()
        var delivered = 0
        var removed = 0
        for (subscription in ordered) {
            if (subscriptions[subscription.id] !== subscription) continue
            val condition = subscription.filter.condition
            if (condition != null) {
                val input = LinkedHashMap<String, Any?>(RuntimeInputs.ofEvent(event))
                input.putAll(event.payload)
                val pass = try {
                    condition.test(input)
                } catch (error: RuntimeException) {
                    errors += EventDispatchError(
                        subscription.id, subscription.label, error.message ?: error.javaClass.simpleName,
                    )
                    false
                }
                if (!pass) continue
            }
            if (subscription.once) {
                unsubscribe(subscription.id)
                removed++
            }
            delivered++
            try {
                subscription.handler(event)
            } catch (error: RuntimeException) {
                errors += EventDispatchError(
                    subscription.id, subscription.label, error.message ?: error.javaClass.simpleName,
                )
            }
        }
        return EventDispatchReport(matched = ordered.size, delivered = delivered, removed = removed, errors = errors)
    }

    companion object {
        const val MAX_SUBSCRIPTIONS = 4096
    }
}
