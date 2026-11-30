package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.math.ResourceId
import java.util.UUID
import java.util.TreeMap

/**
 * 每维度 tick 上下文（CP-12）。
 *
 * 调度器只保证：同一维度内按 order 稳定执行、异常隔离、未加载维度不派发。
 * 业务流水线（owner/query/event/guard）由组合层注册回调，不内置在调度器里。
 */
data class TickContext(
    val dimension: ResourceId,
    val gameTime: Long,
    val deltaTicks: Int = 1,
)

data class CallbackFailure(val label: String, val message: String)

data class DispatchReport(
    val invoked: Int = 0,
    val failures: List<CallbackFailure> = emptyList(),
)

/**
 * 维度调度器。
 *
 * 回调按 `order` 升序、同级按注册顺序执行；派发期间新增的回调从下一次派发开始生效。
 */
class DimensionScheduler(private val maxCallbacksPerDimension: Int = 256) {
    private class Callback(
        val id: UUID,
        val order: Int,
        val label: String,
        val sequence: Long,
        val action: (TickContext) -> Unit,
    )

    private val callbacks = HashMap<ResourceId, MutableList<Callback>>()
    private var sequence = 0L

    fun add(dimension: ResourceId, order: Int, label: String, action: (TickContext) -> Unit): UUID? {
        val list = callbacks.getOrPut(dimension) { ArrayList() }
        if (list.size >= maxCallbacksPerDimension) return null
        val id = UUID.randomUUID()
        list += Callback(id, order, label, sequence++, action)
        return id
    }

    fun remove(id: UUID): Boolean {
        for ((dimension, list) in callbacks) {
            if (list.removeIf { it.id == id }) {
                if (list.isEmpty()) callbacks.remove(dimension)
                return true
            }
        }
        return false
    }

    fun removeDimension(dimension: ResourceId): Int {
        val list = callbacks.remove(dimension) ?: return 0
        return list.size
    }

    fun count(dimension: ResourceId): Int = callbacks[dimension]?.size ?: 0

    fun dispatch(context: TickContext): DispatchReport {
        val list = callbacks[context.dimension] ?: return DispatchReport()
        if (list.isEmpty()) return DispatchReport()
        val ordered = list.sortedWith(compareBy<Callback> { it.order }.thenBy { it.sequence })
        val failures = ArrayList<CallbackFailure>()
        var invoked = 0
        for (callback in ordered) {
            invoked++
            try {
                callback.action(context)
            } catch (error: RuntimeException) {
                failures += CallbackFailure(callback.label, error.message ?: error.javaClass.simpleName)
            }
        }
        return DispatchReport(invoked, failures)
    }

    fun clear() = callbacks.clear()
}

// ── 预算（CP-14） ────────────────────────────────────────────────────────────

enum class RuntimeResource {
    PARTICLES,
    BIRTHS_PER_TICK,
    QUERIES_PER_TICK,
    NETWORK_BYTES,
    DRAW_CALLS,
    ;

    val perTick: Boolean get() = this == BIRTHS_PER_TICK || this == QUERIES_PER_TICK

    companion object {
        @JvmStatic
        fun parse(value: String): RuntimeResource? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

enum class BudgetScope { GLOBAL, DIMENSION, OWNER, INSTANCE }

/** 预算键：作用域 + 标识 + 资源类型。 */
data class BudgetKey(val scope: BudgetScope, val id: String, val resource: RuntimeResource)

data class BudgetStatus(
    val key: BudgetKey,
    val limit: Long,
    val used: Long,
    val quota: Long,
    val priority: Int,
    val weight: Double,
)

/**
 * 预算账本（CP-14）。
 *
 * 每 tick 开始按优先级分档、档内按权重分配配额；超限请求只拿到剩余配额并标记降级，
 * 预算为 0 时返回 0，调用方据此暂停而不是删除实例。
 * 未登记配额的请求走全局余量，保证旧调用点不受影响。
 */
class BudgetLedger {
    private class Account(
        var limit: Long = UNLIMITED,
        var priority: Int = 0,
        var weight: Double = 1.0,
        var used: Long = 0,
        var quota: Long = UNLIMITED,
    )

    private val accounts = HashMap<BudgetKey, Account>()

    /** 登记/更新一个作用域额度；limit 为负表示不限。 */
    fun configure(key: BudgetKey, limit: Long, priority: Int = 0, weight: Double = 1.0) {
        val account = accounts.getOrPut(key) { Account() }
        account.limit = if (limit < 0) UNLIMITED else limit
        account.priority = priority
        account.weight = weight.coerceAtLeast(0.0001)
        // 配置变更在本 tick 立即生效：重算配额，避免沿用旧配额。
        allocateQuotas()
    }

    fun configure(scope: BudgetScope, id: String, resource: RuntimeResource, limit: Long, priority: Int = 0, weight: Double = 1.0) =
        configure(BudgetKey(scope, id, resource), limit, priority, weight)

    fun removeScope(scope: BudgetScope, id: String): Int {
        val removed = accounts.keys.filter { it.scope == scope && it.id == id }
        removed.forEach(accounts::remove)
        if (removed.isNotEmpty()) allocateQuotas()
        return removed.size
    }

    /** 换刻：清零逐刻资源，按优先级重新分配配额。 */
    fun beginTick() {
        for ((key, account) in accounts) {
            if (key.resource.perTick) account.used = 0
            account.quota = account.limit
        }
        allocateQuotas()
    }

    /**
     * 申请额度；返回实际授予量，[requested] 大于配额时只授予剩余部分（降级而不是失败）。
     */
    fun request(scope: BudgetScope, id: String, resource: RuntimeResource, requested: Long, priority: Int = 0): Long {
        if (requested <= 0) return 0
        val key = BudgetKey(scope, id, resource)
        val isGlobal = scope == BudgetScope.GLOBAL && id == GLOBAL_OWNER
        val global = if (isGlobal) null else accounts[BudgetKey(BudgetScope.GLOBAL, GLOBAL_OWNER, resource)]
        val account = accounts[key]
        var granted = requested
        if (account != null && account.limit != UNLIMITED) {
            val quotaLeft = (account.quota - account.used).coerceAtLeast(0)
            granted = minOf(granted, quotaLeft)
        }
        if (global != null && global.limit != UNLIMITED) {
            val globalLeft = (global.limit - global.used).coerceAtLeast(0)
            granted = minOf(granted, globalLeft)
        }
        if (granted <= 0) return 0
        account?.let { it.used += granted }
        global?.let { it.used += granted }
        return granted
    }

    fun used(scope: BudgetScope, id: String, resource: RuntimeResource): Long =
        accounts[BudgetKey(scope, id, resource)]?.used ?: 0

    fun status(): List<BudgetStatus> = accounts.map { (key, account) ->
        BudgetStatus(key, account.limit, account.used, account.quota, account.priority, account.weight)
    }.sortedWith(compareBy({ it.key.resource.ordinal }, { it.key.scope.ordinal }, { it.key.id }))

    fun clear() = accounts.clear()

    private fun allocateQuotas() {
        val resources = accounts.keys.map { it.resource }.toSet()
        for (resource in resources) {
            val global = accounts[BudgetKey(BudgetScope.GLOBAL, GLOBAL_OWNER, resource)]
            val pool = global?.limit ?: UNLIMITED
            val scoped = accounts.entries
                .filter { it.key.resource == resource && it.key.scope != BudgetScope.GLOBAL }
                .sortedWith(compareByDescending<Map.Entry<BudgetKey, Account>> { it.value.priority })
            if (scoped.isEmpty() || pool == UNLIMITED) {
                scoped.forEach { (_, account) -> account.quota = account.limit }
                continue
            }
            var remaining = pool
            var index = 0
            while (index < scoped.size) {
                val priority = scoped[index].value.priority
                var end = index
                var totalWeight = 0.0
                while (end < scoped.size && scoped[end].value.priority == priority) {
                    totalWeight += scoped[end].value.weight
                    end++
                }
                // 同档按权重分池；档内额度用不完的部分留给下一档。
                for (i in index until end) {
                    val account = scoped[i].value
                    account.quota = if (totalWeight <= 0.0) 0
                    else (remaining * account.weight / totalWeight).toLong().coerceIn(0, account.limit)
                }
                val allocated = (index until end).sumOf { scoped[it].value.quota }
                remaining = (remaining - allocated).coerceAtLeast(0)
                index = end
            }
        }
    }

    companion object {
        const val UNLIMITED = Long.MAX_VALUE
        const val GLOBAL_OWNER = "*"
    }
}

// ── LOD（CP-15） ─────────────────────────────────────────────────────────────

enum class LodTier { FULL, REDUCED, FROZEN }

/**
 * 距离分级策略。切换带滞回，避免在阈值附近来回抖动；
 * [simulation] / [render] / [network] 决定该级别关闭哪些通道，状态保留由快照/宿主负责。
 */
data class LodPolicy(
    val fullDistance: Double = 48.0,
    val reducedDistance: Double = 96.0,
    val frozenDistance: Double = 256.0,
    val simulation: Boolean = true,
    val render: Boolean = true,
    val network: Boolean = true,
    val hysteresis: Double = 4.0,
) {
    init {
        require(fullDistance >= 0.0 && reducedDistance >= fullDistance && frozenDistance >= reducedDistance) {
            "lod distances must be ordered"
        }
    }

    fun tierFor(distance: Double): LodTier = when {
        distance <= fullDistance -> LodTier.FULL
        distance <= reducedDistance -> LodTier.REDUCED
        else -> LodTier.FROZEN
    }

    /** 超过冻结距离后连可见性同步一起停掉，玩家靠近再恢复。 */
    fun isCulled(distance: Double): Boolean = distance > frozenDistance

    fun interpolatedReducedFactor(distance: Double): Double = when (tierFor(distance)) {
        LodTier.FULL -> 1.0
        LodTier.REDUCED -> {
            val span = (reducedDistance - fullDistance).coerceAtLeast(1.0E-6)
            (1.0 - (distance - fullDistance) / span * 0.75).coerceIn(0.25, 1.0)
        }
        LodTier.FROZEN -> 0.0
    }

    companion object {
        @JvmField val DEFAULT = LodPolicy()
        @JvmField val DISABLED = LodPolicy(1_000_000.0, 1_000_001.0, 1_000_002.0)
    }
}

/** 单个实例的 LOD 状态机；只在服务端主线程推进。 */
class LodTracker(private val policy: LodPolicy) {
    var tier: LodTier = LodTier.FULL
        private set
    var lastDistance: Double = 0.0
        private set

    fun update(distance: Double): LodTier {
        lastDistance = distance
        val hysteresis = policy.hysteresis
        tier = when (tier) {
            LodTier.FULL -> if (distance > policy.fullDistance + hysteresis) policy.tierFor(distance) else LodTier.FULL
            LodTier.REDUCED -> when {
                distance <= policy.fullDistance - hysteresis -> LodTier.FULL
                distance > policy.reducedDistance + hysteresis -> LodTier.FROZEN
                else -> LodTier.REDUCED
            }
            LodTier.FROZEN -> if (distance <= policy.reducedDistance - hysteresis) {
                if (distance <= policy.fullDistance - hysteresis) LodTier.FULL else LodTier.REDUCED
            } else LodTier.FROZEN
        }
        return tier
    }

    fun reset() {
        tier = LodTier.FULL
        lastDistance = 0.0
    }
}

// ── 指标（CP-16） ────────────────────────────────────────────────────────────

data class MetricTiming(val count: Long, val totalNanos: Long, val maxNanos: Long) {
    val averageNanos: Long get() = if (count == 0L) 0 else totalNanos / count
}

/** 一个作用域的指标快照；键是开放字符串，实例/维度/全局共用同一套。 */
data class MetricSnapshot(
    val counters: Map<String, Long> = emptyMap(),
    val gauges: Map<String, Long> = emptyMap(),
    val timings: Map<String, MetricTiming> = emptyMap(),
)

/**
 * 指标登记表（CP-16）。
 *
 * 低开销：计数是 map 累加，采样关闭时不产生任何条目；作用域数量有界。
 */
class MetricsRegistry(private val maxScopes: Int = 1024, var enabled: Boolean = true) {
    private class Bucket {
        val counters = HashMap<String, Long>()
        val gauges = HashMap<String, Long>()
        val timings = HashMap<String, LongArray>()
    }

    private val scopes = object : LinkedHashMap<String, Bucket>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bucket>?): Boolean = size > maxScopes
    }

    fun increment(scope: String, key: String, delta: Long = 1) {
        if (!enabled) return
        val bucket = scopes.getOrPut(scope) { Bucket() }
        bucket.counters.merge(key, delta, Long::plus)
    }

    fun gauge(scope: String, key: String, value: Long) {
        if (!enabled) return
        scopes.getOrPut(scope) { Bucket() }.gauges[key] = value
    }

    fun timing(scope: String, key: String, nanos: Long) {
        if (!enabled) return
        val bucket = scopes.getOrPut(scope) { Bucket() }
        val value = bucket.timings.getOrPut(key) { LongArray(3) }
        value[0]++
        value[1] += nanos
        value[2] = maxOf(value[2], nanos)
    }

    fun snapshot(scope: String): MetricSnapshot {
        val bucket = scopes[scope] ?: return MetricSnapshot()
        return MetricSnapshot(
            counters = TreeMap(bucket.counters),
            gauges = TreeMap(bucket.gauges),
            timings = TreeMap(bucket.timings.mapValues { (_, value) -> MetricTiming(value[0], value[1], value[2]) }),
        )
    }

    fun scopes(): List<String> = scopes.keys.toList()

    fun drop(scope: String) {
        scopes.remove(scope)
    }

    fun clear() = scopes.clear()
}
