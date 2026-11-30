package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.math.Vec3

/** 成员生命周期。 */
enum class MemberState { PENDING, ACTIVE, STOPPING, RETIRED, FAILED }

/**
 * 一个成员。
 *
 * 成员是身份/生命周期单位，不是采样点：一个成员可以拥有 0..N 个样本
 * （[sampleCount] 是样本数，实际采样由绑定后端按成员 key 保存）。
 * [generation] 用于异步回调的 fencing：成员被删除再以同名重建后，旧回调的 generation 不再成立。
 */
data class MemberRecord(
    val key: String,
    val params: Map<String, Double> = emptyMap(),
    val tags: Set<String> = emptySet(),
    val seed: Long = 0L,
    val state: MemberState = MemberState.PENDING,
    val createdAtTick: Long = 0L,
    val updatedAtTick: Long = 0L,
    val generation: Long = 1L,
    val position: Vec3? = null,
    val frame: Frame? = null,
    val sampleCount: Int = 0,
    val sampleCountBound: Int = 0,
    val binding: String? = null,
    val lastError: RuntimeError? = null,
    /** 方块来源的方块 id；用于成员存在性判断。 */
    val blockId: work.nekow.particledrawing.math.ResourceId? = null,
)

/** 成员批量更新时的字段集合；空集合/空 map 表示不改，可清空的字段用显式 clear 标记。 */
data class MemberPatch(
    val params: Map<String, Double> = emptyMap(),
    val tags: Set<String>? = null,
    val position: Vec3? = null,
    val frame: Frame? = null,
    val state: MemberState? = null,
    val sampleCount: Int? = null,
    val sampleCountBound: Int? = null,
    val binding: String? = null,
    val lastError: RuntimeError? = null,
    val updatedAtTick: Long? = null,
    /** 显式清空 binding；与“不修改”区分。 */
    val clearBinding: Boolean = false,
    /** 显式清空 lastError；与“不修改”区分。 */
    val clearLastError: Boolean = false,
) {
    val empty: Boolean get() = params.isEmpty() && tags == null && position == null && frame == null &&
        state == null && sampleCount == null && sampleCountBound == null && binding == null &&
        lastError == null && updatedAtTick == null && !clearBinding && !clearLastError
}

/**
 * 按键索引的成员集合（CP-04）。
 *
 * - 身份只由 key 决定，保持插入顺序；
 * - 增删改都是增量的，未变化的成员不重建；
 * - `generation` 随集合变更递增，异步任务带上它即可判断自己是否过期；
 * - 容量由预算/上层策略决定，不在集合里写死“16 槽”这类业务上限。
 */
class KeyedMemberSet(private val maxMembers: Int = MAX_MEMBERS) {
    private val members = linkedMapOf<String, MemberRecord>()
    private var generationCounter: Long = 0L

    val size: Int get() = members.size
    val isEmpty: Boolean get() = members.isEmpty()

    fun capacityFull(): Boolean = members.size >= maxMembers

    /** 读取一个成员的当前 generation 快照；集合为空时返回 null。 */
    fun generation(key: String): Long? = members[key]?.generation

    /** 异步回调 fencing：回调登记时的 key + generation 仍然对应同一个成员才继续。 */
    fun isCurrent(key: String, generation: Long): Boolean = members[key]?.generation == generation

    fun nextGeneration(): Long = ++generationCounter

    fun get(key: String): MemberRecord? = members[key]

    fun contains(key: String): Boolean = key in members

    fun keys(): List<String> = members.keys.toList()

    fun records(): List<MemberRecord> = members.values.toList()

    fun snapshot(): List<MemberRecord> = members.values.toList()

    /** 新增成员；key 必须合法且不重复。 */
    fun add(record: MemberRecord): RuntimeError? {
        validateKey(record.key)?.let { return it }
        if (record.key in members) return RuntimeError.exists(record.key)
        if (capacityFull()) return RuntimeError.limit()
        members[record.key] = record.copy(generation = nextGeneration())
        return null
    }

    /** 批量新增：先整体校验（key 合法、不重复、有容量），任一条不通过整批不生效。 */
    fun addAll(records: List<MemberRecord>): RuntimeError? {
        val seen = HashSet<String>()
        for (record in records) {
            validateKey(record.key)?.let { return it }
            if (!seen.add(record.key)) return RuntimeError.exists(record.key)
            if (record.key in members) return RuntimeError.exists(record.key)
        }
        if (members.size + records.size > maxMembers) return RuntimeError.limit()
        for (record in records) members[record.key] = record.copy(generation = nextGeneration())
        return null
    }

    /**
     * 同 key 更新；不存在则新增。更新保留创建时间、随机种子与未被显式覆盖的字段，
     * 参数/标签/位置/状态按传入记录整体替换（空标签表示清空）。
     */
    fun upsert(record: MemberRecord): MemberRecord {
        validateKey(record.key)?.let { throw RuntimeValidationException(it) }
        val existing = members[record.key]
        if (existing == null) {
            if (capacityFull()) throw RuntimeValidationException(RuntimeError.limit())
            return record.copy(generation = nextGeneration()).also { members[record.key] = it }
        }
        return applyPatch(existing, MemberPatch(
            params = if (record.params.isEmpty()) existing.params else record.params,
            tags = record.tags,
            position = record.position ?: existing.position,
            frame = record.frame ?: existing.frame,
            state = record.state,
            sampleCount = record.sampleCount,
            sampleCountBound = record.sampleCountBound,
            binding = record.binding,
            lastError = record.lastError,
            updatedAtTick = record.updatedAtTick,
            clearBinding = record.binding == null,
            clearLastError = record.lastError == null,
        ), replaceParams = true)
    }

    /** 局部更新；成员不存在返回 null。 */
    fun patch(key: String, patch: MemberPatch): MemberRecord? {
        val existing = members[key] ?: return null
        if (patch.empty) return existing
        return applyPatch(existing, patch)
    }

    fun setState(key: String, state: MemberState): MemberRecord? =
        patch(key, MemberPatch(state = state))

    fun setSamples(key: String, total: Int, bound: Int): MemberRecord? =
        patch(key, MemberPatch(sampleCount = total, sampleCountBound = bound))

    fun setBinding(key: String, binding: String?): MemberRecord? =
        patch(key, MemberPatch(binding = binding))

    /** 逐成员扫描删除；返回被删除的成员，调用方负责原子清理其样本/粒子。 */
    fun removeWhere(predicate: (MemberRecord) -> Boolean): List<MemberRecord> {
        val removed = ArrayList<MemberRecord>()
        val iterator = members.values.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next()
            if (predicate(record)) {
                iterator.remove()
                removed += record
                nextGeneration()
            }
        }
        return removed
    }

    fun remove(key: String): MemberRecord? =
        members.remove(key)?.also { nextGeneration() }

    fun clear(): List<MemberRecord> {
        if (members.isEmpty()) return emptyList()
        val previous = members.values.toList()
        members.clear()
        nextGeneration()
        return previous
    }

    /** 按键模式（通配）删除。 */
    fun removeMatching(pattern: String): List<MemberRecord> = removeWhere { NameGlob.matches(pattern, it.key) }

    /** 按成员 key 排序的稳定索引，用于把成员映射到采样区间（不依赖列表下标）。 */
    fun indexOf(key: String): Int = members.keys.indexOf(key)

    private fun applyPatch(existing: MemberRecord, patch: MemberPatch, replaceParams: Boolean = false): MemberRecord {
        val next = existing.copy(
            params = when {
                replaceParams -> patch.params
                patch.params.isEmpty() -> existing.params
                else -> existing.params + patch.params
            },
            tags = patch.tags ?: existing.tags,
            state = patch.state ?: existing.state,
            position = patch.position ?: existing.position,
            frame = patch.frame ?: existing.frame,
            sampleCount = patch.sampleCount ?: existing.sampleCount,
            sampleCountBound = patch.sampleCountBound ?: existing.sampleCountBound,
            binding = when {
                patch.clearBinding -> null
                patch.binding != null -> patch.binding
                else -> existing.binding
            },
            lastError = when {
                patch.clearLastError -> null
                patch.lastError != null -> patch.lastError
                else -> existing.lastError
            },
            updatedAtTick = patch.updatedAtTick ?: existing.updatedAtTick,
            generation = nextGeneration(),
        )
        members[existing.key] = next
        return next
    }

    private fun validateKey(key: String): RuntimeError? {
        if (key.isEmpty() || key.length > MAX_KEY || !KEY.matches(key)) return RuntimeError.invalid("member key")
        return null
    }

    companion object {
        const val MAX_MEMBERS = 100_000
        const val MAX_KEY = 64
        private val KEY = Regex("[A-Za-z0-9_.:/,-]+")

        @JvmStatic
        fun validKey(key: String): Boolean = key.isNotEmpty() && key.length <= MAX_KEY && KEY.matches(key)
    }
}

/**
 * 成员集合的差异（CP-05 用）：只增删/更新变化项，未变化的成员保持原状态与粒子。
 */
data class MemberDiff(
    val added: List<MemberRecord>,
    val removed: List<String>,
    val updated: List<MemberRecord>,
    val unchanged: Int,
) {
    val empty: Boolean get() = added.isEmpty() && removed.isEmpty() && updated.isEmpty()
    val changed: Int get() = added.size + removed.size + updated.size
}

/** 把目标成员表与现有集合做差异；[equals] 决定“变化”的粒度。 */
fun diffMembers(
    current: KeyedMemberSet,
    target: List<MemberRecord>,
    equals: (existing: MemberRecord, next: MemberRecord) -> Boolean = { a, b ->
        a.params == b.params && a.tags == b.tags && a.position == b.position && a.frame == b.frame
    },
): MemberDiff {
    val targetKeys = LinkedHashSet<String>(target.size)
    val added = ArrayList<MemberRecord>()
    val updated = ArrayList<MemberRecord>()
    var unchanged = 0
    for (record in target) {
        targetKeys += record.key
        val existing = current.get(record.key)
        when {
            existing == null -> added += record
            !equals(existing, record) -> updated += record
            else -> unchanged++
        }
    }
    val removed = current.keys().filter { it !in targetKeys }
    return MemberDiff(added, removed, updated, unchanged)
}
