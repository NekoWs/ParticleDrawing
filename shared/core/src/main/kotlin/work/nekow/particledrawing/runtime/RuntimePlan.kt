package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import java.util.UUID

/**
 * 定义绑定（CP-05）：把“定义 + 世界集合/点源”组合成实例与成员。
 *
 * 这一层只做组合与差异计算：源集合如何解析由宿主实现（区域查询、点集、实体选择器），
 * 采样由 CP-17/18 提供，执行由 CP-12 调度。绑定失败必须原子失败，不留部分成员。
 */
enum class MemberUnit {
    /** 源集合每个元素一个成员（方块、实体、点集元素）。 */
    ELEMENT,

    /** 相同 key 前缀的元素合成一个成员。 */
    GROUP,

    /** 整个所有者/区域一个成员。 */
    OWNER,
    ;

    companion object {
        @JvmStatic
        fun parse(value: String): MemberUnit? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

/** 成员样本/粒子的绑定方式。 */
enum class BindMode {
    /** 只维护成员身份与参数，不发行粒子。 */
    NONE,

    /** 每个成员一份独立配方来源，成员各自带锚点。 */
    PER_MEMBER,

    /** 全部成员样本合并进实例级来源，成员身份编码进样本元数据。 */
    MERGED,
    ;

    companion object {
        @JvmStatic
        fun parse(value: String): BindMode? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

/** 源集合解析出的一个元素，位置与朝向由宿主给出。 */
data class SourceElement(
    val key: String,
    val position: Vec3,
    val frame: Frame = Frame.at(position),
    val params: Map<String, Double> = emptyMap(),
    val tags: Set<String> = emptySet(),
    /** 元素引用的方块/实体类型，供 key 派生与谓词映射使用。 */
    val type: ResourceId? = null,
    /** 方块来源的方块 id；用于成员存在性判断，非方块来源为 null。 */
    val blockId: ResourceId? = null,
)

/** 成员来源声明；宿主负责把声明解析成 [SourceElement] 列表。 */
sealed interface MemberSource {
    data class Explicit(val elements: List<SourceElement>) : MemberSource

    data class One(val element: SourceElement) : MemberSource

    data class Region(
        val dimension: ResourceId,
        /** 包含端点在内的方块范围。 */
        val low: Pos3i,
        val high: Pos3i,
        val matcher: BlockMatcher = BlockMatcher.ANY,
        val keyPattern: String = "{x},{y},{z}",
        val limit: Int = 4096,
    ) : MemberSource {
        val box: RuntimeBox get() = RuntimeBox.between(low, high)
    }

    data class NamedSet(val dimension: ResourceId, val name: String, val keyPattern: String = "{index}") : MemberSource

    data class Entities(
        val dimension: ResourceId,
        val center: Vec3? = null,
        val radius: Double = 64.0,
        val type: ResourceId? = null,
        val keyPattern: String = "{uuid}",
        val limit: Int = 256,
    ) : MemberSource
}

/** 成员 key 派生：模式里的占位符按元素字段替换。 */
object MemberKeys {
    fun derive(
        pattern: String,
        position: Vec3? = null,
        index: Int = -1,
        blockId: ResourceId? = null,
        entity: UUID? = null,
        type: ResourceId? = null,
        name: String = "",
    ): String {
        var key = pattern
        if (position != null) {
            key = key.replace("{x}", format(position.x)).replace("{y}", format(position.y)).replace("{z}", format(position.z))
        }
        key = key.replace("{i}", index.toString())
            .replace("{index}", index.toString())
            .replace("{name}", name)
            .replace("{uuid}", entity?.toString() ?: index.toString())
            .replace("{type}", type?.path ?: "")
        if (blockId != null) key = key.replace("{block}", blockId.path)
        return if (key.isEmpty() || key.length > KeyedMemberSet.MAX_KEY || !KeyedMemberSet.validKey(key)) {
            // 派生失败时退回稳定的位置/序号键，避免空 key 让整批绑定失败。
            when {
                position != null -> "${format(position.x)},${format(position.y)},${format(position.z)}"
                index >= 0 -> "m$index"
                else -> "m0"
            }
        } else {
            key
        }
    }

    private fun format(value: Double): String {
        val rounded = Math.round(value * 1000.0) / 1000.0
        return if (rounded == Math.floor(rounded) && kotlin.math.abs(rounded) < 1.0E15) {
            rounded.toLong().toString()
        } else {
            rounded.toString()
        }
    }
}

/** 成员样本的生成方式。 */
enum class SampleMode {
    /** 直接使用定义配方自带的样本；成员之间共用同一套样本。 */
    RECIPE,

    /** 每个成员一个样本（点效果）。 */
    POINT,

    /** 按方块/几何表面采样（每个成员 0..N 个样本，带元数据）。 */
    SURFACE,
    ;

    companion object {
        @JvmStatic
        fun parse(value: String): SampleMode? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

/** 表面采样包含哪些面：默认只采外露面，`ALL` 连被遮挡的内侧面也保留。 */
enum class SampleFaces {
    EXPOSED,
    ALL,
    ;

    companion object {
        @JvmStatic
        fun parse(value: String): SampleFaces? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

/**
 * 成员采样规格。
 *
 * [footprint] 是单颗粒子的世界尺寸，[maxGap] 是允许的最大间隙；
 * [bindLimit] 限制一次绑定实际发行的粒子来源数量，超出部分成员保持未绑定状态（由预算报告）。
 */
data class SampleSpec(
    val mode: SampleMode = SampleMode.RECIPE,
    val footprint: Double = 0.2,
    val maxGap: Double? = null,
    val boundary: CoverageBoundary = CoverageBoundary.NONE,
    val faces: SampleFaces = SampleFaces.EXPOSED,
    val perMemberLimit: Int = 4096,
    val bindLimit: Int = 1024,
) {
    fun validate(): RuntimeError? {
        if (!footprint.isFinite() || footprint <= 0.0) return RuntimeError.invalid("footprint")
        if (maxGap != null && (!maxGap.isFinite() || maxGap <= 0.0)) return RuntimeError.invalid("max_gap")
        if (perMemberLimit !in 1..ParticleRecipe.MAX_SEEDS) return RuntimeError.invalid("sample_limit")
        if (bindLimit !in 1..InstanceRegistry.MAX_INSTANCES) return RuntimeError.invalid("bind_limit")
        return null
    }
}

/** 实例化声明：一条定义 + 一个源集合 + 参数覆盖。 */
data class InstantiateSpec(
    val definition: ResourceId,
    val source: MemberSource,
    val unit: MemberUnit = MemberUnit.ELEMENT,
    val bindMode: BindMode = BindMode.NONE,
    val mode: InstanceMode = InstanceMode.STANDARD,
    val params: Map<String, ParamValue> = emptyMap(),
    val tags: Set<String> = emptySet(),
    val priority: Int = 0,
    val owner: OwnerRef? = null,
    val anchor: AnchorSpec? = null,
    val ownerPolicy: OwnerPolicy = OwnerPolicy.RETAIN,
    val scope: RuntimeScope = RuntimeScope(),
    val sampling: SampleSpec = SampleSpec(),
    val visibility: VisibilityPolicy = VisibilityPolicy.DEFAULT,
    val lodPolicy: LodPolicy? = null,
) {
    fun validate(): RuntimeError? {
        sampling.validate()?.let { return it }
        if (bindMode == BindMode.MERGED && sampling.mode == SampleMode.RECIPE) {
            return RuntimeError.invalid("sampling", "merged binding needs generated samples")
        }
        return null
    }
}

/** 由源元素生成成员记录；key 非法或重复时整体失败，不静默丢弃。 */
data class MemberBuildResult(
    val members: List<MemberRecord>,
    val error: RuntimeError? = null,
) {
    val ok: Boolean get() = error == null
}

fun buildMembers(
    elements: List<SourceElement>,
    baseParams: Map<String, Double> = emptyMap(),
    tags: Set<String> = emptySet(),
    instanceSeed: Long = 0L,
    tick: Long = 0L,
): MemberBuildResult {
    val seen = HashMap<String, Int>()
    val members = ArrayList<MemberRecord>(elements.size)
    for ((index, element) in elements.withIndex()) {
        val key = element.key
        if (!KeyedMemberSet.validKey(key)) {
            return MemberBuildResult(
                emptyList(),
                RuntimeError.invalid("member", detail = "invalid key \"$key\" at index $index"),
            )
        }
        seen[key]?.let { first ->
            return MemberBuildResult(
                emptyList(),
                RuntimeError.invalid("member", detail = "duplicate key \"$key\" (indexes $first and $index)"),
            )
        }
        seen[key] = index
        members += MemberRecord(
            key = key,
            params = baseParams + element.params,
            tags = tags + element.tags,
            seed = memberSeed(key, instanceSeed),
            state = MemberState.PENDING,
            createdAtTick = tick,
            updatedAtTick = tick,
            position = element.position,
            frame = element.frame,
            binding = element.type?.toString(),
            blockId = element.blockId,
        )
    }
    return MemberBuildResult(members)
}

/** 便利入口：成功返回成员列表，失败抛带错误码的校验异常。 */
fun sourceElementsToMembers(
    elements: List<SourceElement>,
    baseParams: Map<String, Double> = emptyMap(),
    tags: Set<String> = emptySet(),
    instanceSeed: Long = 0L,
    tick: Long = 0L,
): List<MemberRecord> = buildMembers(elements, baseParams, tags, instanceSeed, tick).let {
    it.error?.let { error -> throw RuntimeValidationException(error) }
    it.members
}

/** 成员随机种子：只由实例 seed 与 key 决定，重放/重启后采样一致。 */
fun memberSeed(key: String, instanceSeed: Long): Long {
    var hash = instanceSeed xor -0x340d631b7bdddcdbL
    for (char in key) {
        hash = hash xor char.code.toLong()
        hash *= 0x100000001b3L
        hash = hash xor (hash ushr 33)
    }
    return hash
}

// ── 快照与恢复（CP-10） ───────────────────────────────────────────────────────

/** 恢复策略：none 不恢复；replay 按定义/种子/开始时刻重放；exact 恢复运行状态。 */
enum class RestorePolicy {
    NONE,
    REPLAY,
    EXACT,
    ;

    companion object {
        @JvmStatic
        fun parse(value: String): RestorePolicy? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

data class MemberSnapshot(
    val key: String,
    val params: Map<String, Double> = emptyMap(),
    val tags: Set<String> = emptySet(),
    val seed: Long = 0L,
    val state: String = MemberState.PENDING.name,
    val sampleCount: Int = 0,
    val sampleCountBound: Int = 0,
    val position: Vec3? = null,
    val frame: Frame? = null,
    val binding: String? = null,
    val blockId: ResourceId? = null,
)

/**
 * 实例快照。只保存可重建身份/成员状态，不保存指向实体或粒子表的指针。
 *
 * [version] 用于格式迁移；不兼容版本必须显式失败，不能静默删除旧实例。
 */
data class InstanceSnapshot(
    val version: Int = SNAPSHOT_VERSION,
    val id: UUID,
    val name: String?,
    val definition: ResourceId?,
    val owner: OwnerRef?,
    val anchor: AnchorSpec?,
    val dimension: ResourceId,
    val mode: InstanceMode,
    val state: InstanceState,
    val scope: RuntimeScope = RuntimeScope(),
    val seed: Long = 0L,
    val createdTick: Long = 0L,
    val createdGameTime: Long = 0L,
    val startTick: Long = 0L,
    val tags: Set<String> = emptySet(),
    val params: Map<String, ParamValue> = emptyMap(),
    val priority: Int = 0,
    val ownerPolicy: OwnerPolicy = OwnerPolicy.RETAIN,
    val bindMode: BindMode = BindMode.NONE,
    val sampling: SampleSpec = SampleSpec(),
    val visibility: VisibilityPolicy = VisibilityPolicy.DEFAULT,
    val lodPolicy: LodPolicy? = null,
    val members: List<MemberSnapshot> = emptyList(),
    val lastError: RuntimeError? = null,
) {
    fun toMemberRecords(): List<MemberRecord> = members.map { snapshot ->
        MemberRecord(
            key = snapshot.key,
            params = snapshot.params,
            tags = snapshot.tags,
            seed = snapshot.seed,
            state = MemberState.entries.firstOrNull { it.name == snapshot.state } ?: MemberState.PENDING,
            createdAtTick = createdTick,
            updatedAtTick = createdTick,
            position = snapshot.position,
            frame = snapshot.frame,
            blockId = snapshot.blockId,
            sampleCount = snapshot.sampleCount,
            sampleCountBound = snapshot.sampleCountBound,
            binding = snapshot.binding,
        )
    }

    companion object {
        const val SNAPSHOT_VERSION = 1
    }
}

// ── 对账（CP-11） ────────────────────────────────────────────────────────────

enum class ReconcileTrigger { SERVER_START, RELOAD, LEVEL_LOAD, LEVEL_UNLOAD, CHUNK_LOAD, CHUNK_UNLOAD, OWNER_RESTORE, PLAYER_JOIN }

/** 方块区块坐标，只用于对账范围。 */
data class ChunkRef(val x: Int, val z: Int) {
    companion object {
        @JvmStatic
        fun of(pos: Pos3i) = ChunkRef(pos.x shr 4, pos.z shr 4)
    }
}

/** 对账范围：哪个维度/区块/触发原因。 */
data class ReconcileScope(
    val trigger: ReconcileTrigger,
    val dimension: ResourceId? = null,
    val chunk: ChunkRef? = null,
)

/** 对账时实例的最小视图；运行状态由宿主提供，核心只做决策。 */
/** 对账时实例的最小视图；运行状态由宿主提供，核心只做决策。 */
data class ReconcileInstanceView(
    val id: UUID,
    val dimension: ResourceId,
    val owner: OwnerRef?,
    val state: InstanceState,
    val ownerPolicy: OwnerPolicy,
    /** 运行时对象仍在内存中（暂停也只停推进，不销毁）。 */
    val instantiated: Boolean = true,
    /** 当前是否在推进/渲染；false 表示暂停或待恢复。 */
    val active: Boolean = true,
    val replayable: Boolean = true,
)

enum class ReconcileActionKind {
    RESTORE,
    PAUSE,
    RESUME,
    REMOVE,
    REBUILD_MEMBERS,
    ORPHAN,
    SKIP,
}

data class ReconcileAction(
    val kind: ReconcileActionKind,
    val instance: UUID?,
    val reason: String,
)

/**
 * 对账计划器（CP-11）：只回答“在什么生命周期边界、对哪些实例做什么动作”。
 *
 * 幂等：已经处于目标状态的实例返回 SKIP；冲突时优先保留状态、由政策决定删除。
 *
 * @param views 实例最小视图
 * @param scope 生命周期范围
 * @param ownerStatus owner 解析状态；owner 为 null 的实例不经过它
 */
object Reconciler {
    fun plan(
        views: List<ReconcileInstanceView>,
        scope: ReconcileScope,
        ownerStatus: (OwnerRef) -> OwnerStatus = { OwnerStatus.UNKNOWN },
    ): List<ReconcileAction> {
        val actions = ArrayList<ReconcileAction>()
        for (view in views) {
            if (scope.dimension != null && view.dimension != scope.dimension) continue
            if (!ownerInScope(view.owner, scope)) continue
            actions += planOne(view, scope, ownerStatus)
        }
        return actions
    }

    private fun planOne(
        view: ReconcileInstanceView,
        scope: ReconcileScope,
        ownerStatus: (OwnerRef) -> OwnerStatus,
    ): ReconcileAction {
        if (view.state.terminal) return skip(view, "instance already finished")
        return when (scope.trigger) {
            ReconcileTrigger.LEVEL_UNLOAD -> when {
                !view.active && view.instantiated -> skip(view, "already paused")
                view.ownerPolicy == OwnerPolicy.REMOVE -> remove(view, "owner policy remove on level unload")
                else -> action(ReconcileActionKind.PAUSE, view, "level unloaded")
            }
            ReconcileTrigger.CHUNK_UNLOAD -> when {
                !view.active -> skip(view, "already paused")
                view.owner == null -> skip(view, "no owner")
                !view.ownerPolicy.chunkScoped() -> skip(view, "owner policy is not chunk scoped")
                else -> action(ReconcileActionKind.PAUSE, view, "owner chunk unloaded")
            }
            ReconcileTrigger.SERVER_START, ReconcileTrigger.RELOAD, ReconcileTrigger.LEVEL_LOAD,
            ReconcileTrigger.OWNER_RESTORE,
            -> {
                if (!view.replayable) return skip(view, "definition missing or not replayable")
                if (view.active) return skip(view, "instance already active")
                val owner = view.owner
                when {
                    owner == null ->
                        action(
                            if (view.instantiated) ReconcileActionKind.RESUME else ReconcileActionKind.RESTORE,
                            view, "no owner, restore by snapshot",
                        )
                    // 区块尚未加载时 owner 状态未知：保持现状，等 CHUNK_LOAD 再恢复，
                    // 不能把 UNKNOWN 当成“owner 失效”执行 REMOVE/STOP。
                    ownerStatus(owner) == OwnerStatus.UNKNOWN ->
                        skip(view, "owner chunk not loaded; retry on chunk load")
                    ownerStatus(owner) == OwnerStatus.VALID ->
                        action(
                            if (view.instantiated) ReconcileActionKind.RESUME else ReconcileActionKind.RESTORE,
                            view, "owner available",
                        )
                    else -> when (view.ownerPolicy) {
                        OwnerPolicy.REMOVE -> remove(view, "owner unavailable and policy remove")
                        OwnerPolicy.STOP -> action(ReconcileActionKind.PAUSE, view, "owner unavailable and policy stop")
                        OwnerPolicy.RESTART -> action(ReconcileActionKind.PAUSE, view, "waiting for owner restart")
                        OwnerPolicy.RETAIN -> action(
                            if (view.instantiated) ReconcileActionKind.RESUME else ReconcileActionKind.RESTORE,
                            view, "owner unavailable, retained",
                        )
                    }
                }
            }
            ReconcileTrigger.CHUNK_LOAD, ReconcileTrigger.OWNER_RESTORE -> when {
                view.active -> skip(view, "already active")
                view.owner == null -> skip(view, "no owner")
                ownerStatus(view.owner) == OwnerStatus.VALID ->
                    action(
                        if (view.instantiated) ReconcileActionKind.RESUME else ReconcileActionKind.RESTORE,
                        view, "owner chunk loaded",
                    )
                // 区块加载事件本身可能早于 FULL，下一次区块加载/对账再试。
                ownerStatus(view.owner) == OwnerStatus.UNKNOWN ->
                    action(ReconcileActionKind.ORPHAN, view, "owner data not ready; retry")
                else -> when (view.ownerPolicy) {
                    OwnerPolicy.REMOVE -> remove(view, "owner gone on chunk load")
                    OwnerPolicy.STOP, OwnerPolicy.RESTART -> action(ReconcileActionKind.PAUSE, view, "owner gone; pause")
                    OwnerPolicy.RETAIN -> action(
                        if (view.instantiated) ReconcileActionKind.RESUME else ReconcileActionKind.RESTORE,
                        view, "owner gone but retained",
                    )
                }
            }
            ReconcileTrigger.PLAYER_JOIN -> skip(view, "visibility handled by scope")
        }
    }

    /** 区块级触发只处理落在该区块内的 owner；其它触发处理整个范围。 */
    private fun ownerInScope(owner: OwnerRef?, scope: ReconcileScope): Boolean {
        val chunk = scope.chunk ?: return true
        val chunkScoped = scope.trigger == ReconcileTrigger.CHUNK_LOAD || scope.trigger == ReconcileTrigger.CHUNK_UNLOAD
        if (!chunkScoped) return true
        return when (owner) {
            is OwnerRef.Block -> ChunkRef.of(owner.position) == chunk
            is OwnerRef.Region -> {
                val low = ChunkRef.of(
                    Pos3i(minOf(owner.low.x, owner.high.x), minOf(owner.low.y, owner.high.y), minOf(owner.low.z, owner.high.z)),
                )
                val high = ChunkRef.of(
                    Pos3i(maxOf(owner.low.x, owner.high.x), maxOf(owner.low.y, owner.high.y), maxOf(owner.low.z, owner.high.z)),
                )
                chunk.x in low.x..high.x && chunk.z in low.z..high.z
            }
            else -> false
        }
    }

    private fun OwnerPolicy.chunkScoped(): Boolean = this != OwnerPolicy.RETAIN

    private fun action(kind: ReconcileActionKind, view: ReconcileInstanceView, reason: String) =
        ReconcileAction(kind, view.id, reason)

    private fun skip(view: ReconcileInstanceView, reason: String) =
        ReconcileAction(ReconcileActionKind.SKIP, view.id, reason)

    private fun remove(view: ReconcileInstanceView, reason: String) =
        ReconcileAction(ReconcileActionKind.REMOVE, view.id, reason)
}

// ── 作用域与可见性（CP-19） ───────────────────────────────────────────────────

/** 运行时作用域：命名空间/维度/owner 三层隔离，同名对象互不冲突。 */
data class RuntimeScope(
    val namespace: String = "particledrawing",
    val dimension: ResourceId? = null,
    val owner: OwnerRef? = null,
) {
    companion object {
        @JvmField val DEFAULT = RuntimeScope()
    }
}

/** 可见性策略：服务端过滤，standard 源与 synced 源都要遵守。 */
sealed interface VisibilityPolicy {
    object All : VisibilityPolicy

    object Dimension : VisibilityPolicy

    data class Range(val distance: Double) : VisibilityPolicy

    data class Team(val team: String) : VisibilityPolicy

    data class Players(val players: Set<UUID>) : VisibilityPolicy

    /** 无状态份：玩家当前维度、位置、队伍由宿主每次 tick 提供。 */
    data class Viewer(val uuid: UUID, val dimension: ResourceId, val position: Vec3, val team: String? = null)

    companion object {
        @JvmField val DEFAULT: VisibilityPolicy = Dimension

        @JvmStatic
        fun allows(policy: VisibilityPolicy, viewer: Viewer, dimension: ResourceId, position: Vec3?): Boolean =
            when (policy) {
                All -> true
                Dimension -> viewer.dimension == dimension
                is Range -> viewer.dimension == dimension && position != null &&
                    viewer.position.distanceToSqr(position) <= policy.distance * policy.distance
                is Team -> viewer.team != null && viewer.team == policy.team
                is Players -> viewer.uuid in policy.players
            }

        @JvmStatic
        fun parse(value: String, players: Set<UUID> = emptySet()): VisibilityPolicy? = when {
            value.equals("all", ignoreCase = true) -> All
            value.equals("dimension", ignoreCase = true) -> Dimension
            value.startsWith("range(", ignoreCase = true) && value.endsWith(")") ->
                value.substring(6, value.length - 1).toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }?.let(::Range)
            value.startsWith("team(", ignoreCase = true) && value.endsWith(")") ->
                Team(value.substring(5, value.length - 1).takeIf { it.isNotBlank() } ?: return null)
            value.startsWith("players(", ignoreCase = true) && value.endsWith(")") ->
                if (players.isEmpty()) null else Players(players)
            else -> null
        }
    }
}