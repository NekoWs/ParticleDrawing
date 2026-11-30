package work.nekow.particledrawing.api

import net.minecraft.server.level.ServerLevel
import work.nekow.particledrawing.core.runtime.RuntimeDefinitions
import work.nekow.particledrawing.core.runtime.RuntimeEvents
import work.nekow.particledrawing.core.runtime.RuntimeInstances
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.runtime.RuntimeWorlds
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.runtime.BindMode
import work.nekow.particledrawing.runtime.BlockMatcher
import work.nekow.particledrawing.runtime.CoverageBoundary
import work.nekow.particledrawing.runtime.Definition
import work.nekow.particledrawing.runtime.DefinitionSource
import work.nekow.particledrawing.runtime.DefinitionType
import work.nekow.particledrawing.runtime.EventFilter
import work.nekow.particledrawing.runtime.EventSubscription
import work.nekow.particledrawing.runtime.GuardErrorPolicy
import work.nekow.particledrawing.runtime.GuardPolicy
import work.nekow.particledrawing.runtime.GuardScope
import work.nekow.particledrawing.runtime.GuardSpec
import work.nekow.particledrawing.runtime.GuardTarget
import work.nekow.particledrawing.runtime.InstanceMode
import work.nekow.particledrawing.runtime.InstanceQuery
import work.nekow.particledrawing.runtime.InstanceRecord
import work.nekow.particledrawing.runtime.InstantiateSpec
import work.nekow.particledrawing.runtime.LodPolicy
import work.nekow.particledrawing.runtime.MemberPatch
import work.nekow.particledrawing.runtime.MemberRecord
import work.nekow.particledrawing.runtime.MemberSource
import work.nekow.particledrawing.runtime.MemberUnit
import work.nekow.particledrawing.runtime.MetricSnapshot
import work.nekow.particledrawing.runtime.OwnerPolicy
import work.nekow.particledrawing.runtime.OwnerRef
import work.nekow.particledrawing.runtime.ParamValue
import work.nekow.particledrawing.runtime.PointQueryResult
import work.nekow.particledrawing.runtime.QueryField
import work.nekow.particledrawing.runtime.RegionQueryResult
import work.nekow.particledrawing.runtime.RegionQuerySpec
import work.nekow.particledrawing.runtime.RuntimeError
import work.nekow.particledrawing.runtime.RuntimeScope
import work.nekow.particledrawing.runtime.SampleMode
import work.nekow.particledrawing.runtime.SampleSpec
import work.nekow.particledrawing.runtime.SourceElement
import work.nekow.particledrawing.runtime.VisibilityPolicy
import work.nekow.particledrawing.runtime.WorldEvent
import work.nekow.particledrawing.runtime.WorldEventType
import java.util.Locale
import java.util.UUID

/**
 * 原子运行时的公开 API 门面。
 *
 * 与命令共用同一套语义：实例身份、keyed 成员、owner/锚点、世界查询、事件、守卫、
 * 定义仓库、快照、预算、LOD 与指标。API 抛 [IllegalArgumentException] 表示参数/状态错误，
 * 命令层则拿到结构化 [RuntimeError]。
 */
object ParticleRuntime {

    // ── 实例 ────────────────────────────────────────────────────────────────

    @JvmStatic
    fun instances(level: ServerLevel, query: InstanceQuery = InstanceQuery()): List<InstanceRecord> =
        RuntimeInstances.query(query.copy(dimension = query.dimension ?: RuntimeWorlds.dimension(level)))

    @JvmStatic
    fun instance(level: ServerLevel, name: String): RuntimeInstanceHandle? =
        RuntimeInstances.find(level, name)?.let { RuntimeInstanceHandle(it.id) }

    @JvmStatic
    fun instance(id: UUID): RuntimeInstanceHandle? =
        RuntimeInstances.find(id)?.let { RuntimeInstanceHandle(it.id) }

    @JvmStatic
    @JvmOverloads
    fun instantiate(level: ServerLevel, spec: InstantiateSpec, name: String? = null): RuntimeInstanceHandle {
        val outcome = RuntimeInstances.instantiate(level, spec, name)
        outcome.result.errorOrNull()?.let { throw it.asException() }
        val id = outcome.id ?: throw IllegalArgumentException("instance was not created")
        return RuntimeInstanceHandle(id)
    }

    // ── 定义 ────────────────────────────────────────────────────────────────

    @JvmStatic
    fun definitions(): List<Definition> = RuntimeDefinitions.all()

    @JvmStatic
    fun definition(id: ResourceId): Definition? = RuntimeDefinitions.get(id)

    @JvmStatic
    fun defineEmitterRecipe(id: ResourceId, emitterName: String, tags: Set<String> = emptySet()): Definition {
        val definition = Definition(id, DefinitionType.RECIPE, DefinitionSource.Reference("emitter", emitterName), tags = tags)
        RuntimeDefinitions.save(definition)?.let { throw it.asException() }
        return requireNotNull(RuntimeDefinitions.get(id))
    }

    @JvmStatic
    fun defineCommand(id: ResourceId, command: String): Definition {
        val definition = Definition(id, DefinitionType.COMMAND, DefinitionSource.Command(command))
        RuntimeDefinitions.save(definition)?.let { throw it.asException() }
        return requireNotNull(RuntimeDefinitions.get(id))
    }

    @JvmStatic
    fun removeDefinition(id: ResourceId) {
        RuntimeDefinitions.remove(id)?.let { throw it.asException() }
    }

    // ── 世界查询 ────────────────────────────────────────────────────────────

    @JvmStatic
    @JvmOverloads
    fun queryPoint(level: ServerLevel, position: Vec3, fields: Set<QueryField> = QueryField.entries.toSet()): PointQueryResult =
        RuntimeWorlds.pointAt(level, position, fields)

    @JvmStatic
    fun queryRegion(level: ServerLevel, spec: RegionQuerySpec): RegionQueryResult = RuntimeWorlds.regionAt(level, spec)

    // ── 事件 ────────────────────────────────────────────────────────────────

    @JvmStatic
    @JvmOverloads
    fun subscribe(
        level: ServerLevel,
        types: Set<WorldEventType>,
        condition: String? = null,
        once: Boolean = false,
        priority: Int = 0,
        label: String = "",
        handler: (WorldEvent) -> Unit = {},
    ): RuntimeEventHandle {
        val filter = EventFilter(
            types = types,
            dimension = RuntimeWorlds.dimension(level),
            condition = condition?.let { work.nekow.particledrawing.runtime.CompiledCondition.compile(it) },
        )
        val id = RuntimeEvents.subscribe(filter, once, priority, label, handler)
            ?: throw IllegalArgumentException(translation("command.runtime.event.limit").resolve())
        return RuntimeEventHandle(id)
    }

    @JvmStatic
    @JvmOverloads
    fun onEvent(
        level: ServerLevel,
        types: Set<WorldEventType>,
        condition: String? = null,
        label: String = "",
        handler: (WorldEvent) -> Unit,
    ): RuntimeEventHandle {
        val filter = EventFilter(
            types = types,
            dimension = RuntimeWorlds.dimension(level),
            condition = condition?.let { work.nekow.particledrawing.runtime.CompiledCondition.compile(it) },
        )
        val id = RuntimeEvents.subscribe(filter, once = false, priority = 0, label = label, handler = handler)
            ?: throw IllegalArgumentException(translation("command.runtime.event.limit").resolve())
        return RuntimeEventHandle(id)
    }

    @JvmStatic
    @JvmOverloads
    fun emit(level: ServerLevel, key: ResourceId, position: Vec3? = null, payload: Map<String, Double> = emptyMap()): Int =
        RuntimeEvents.emitCustom(key, RuntimeWorlds.dimension(level), position, payload = payload).delivered

    @JvmStatic
    fun subscriptions(): List<EventSubscription> = RuntimeEvents.subscriptions()

    // ── 指标 / 预算 / 快照 ──────────────────────────────────────────────────

    @JvmStatic
    fun metrics(scope: String): MetricSnapshot = RuntimeServer.metrics.snapshot(scope)

    @JvmStatic
    fun instanceMetrics(id: UUID): MetricSnapshot = RuntimeServer.metrics.snapshot("instance:$id")

    @JvmStatic
    fun configureBudget(scope: work.nekow.particledrawing.runtime.BudgetScope, id: String, resource: work.nekow.particledrawing.runtime.RuntimeResource, limit: Long, priority: Int = 0, weight: Double = 1.0) {
        RuntimeServer.budget.configure(scope, id, resource, limit, priority, weight)
    }

    @JvmStatic
    fun snapshots(): List<work.nekow.particledrawing.runtime.InstanceSnapshot> = RuntimeInstances.snapshots()

    @JvmStatic
    fun restoreSnapshots(level: ServerLevel, snapshots: List<work.nekow.particledrawing.runtime.InstanceSnapshot>): Int {
        val restored = RuntimeInstances.restoreFromSnapshots(snapshots)
        RuntimeInstances.onLevelLoad(level)
        return restored
    }

    @JvmStatic
    fun save() {
        RuntimeServer.saveSnapshots()
    }

    /** 便捷构造：区域成员来源。 */
    @JvmStatic
    @JvmOverloads
    fun regionSource(
        dimension: ResourceId,
        low: work.nekow.particledrawing.runtime.Pos3i,
        high: work.nekow.particledrawing.runtime.Pos3i,
        matcher: BlockMatcher = BlockMatcher.ANY,
        limit: Int = 4096,
        keyPattern: String = "{x},{y},{z}",
    ): MemberSource = MemberSource.Region(dimension, low, high, matcher, keyPattern, limit)

    /** 便捷构造：显式成员来源。 */
    @JvmStatic
    fun explicitSource(elements: List<SourceElement>): MemberSource = MemberSource.Explicit(elements)

    private fun RuntimeError.asException(): IllegalArgumentException {
        val text = translation("runtime.error.${code.name.lowercase(Locale.ROOT)}", target ?: "-", field ?: "-", detail ?: "-")
        return IllegalArgumentException(text.resolve())
    }
}

/** 实例句柄；所有写操作都在服务端主线程执行。 */
class RuntimeInstanceHandle internal constructor(val id: UUID) {
    private val level: ServerLevel? get() =
        RuntimeInstances.recordOf(id)?.dimension?.let { work.nekow.particledrawing.core.runtime.RuntimeWorlds.level(it) }

    val name: String? get() = RuntimeInstances.nameOf(id)

    fun record(): InstanceRecord? = RuntimeInstances.recordOf(id)

    fun isActive(): Boolean = RuntimeInstances.find(id)?.active == true

    fun members(): List<MemberRecord> = RuntimeInstances.memberRecords(id)

    fun addMember(key: String, position: Vec3, params: Map<String, Double> = emptyMap()): Boolean {
        val serverLevel = level ?: return false
        val result = RuntimeInstances.addMember(serverLevel, id, SourceElement(key, position, params = params))
        return result.error == null
    }

    fun patchMember(key: String, patch: MemberPatch): MemberRecord? = RuntimeInstances.patchMember(id, key, patch)

    fun removeMembers(pattern: String): Int = RuntimeInstances.removeMembers(id, pattern).first

    fun rename(name: String?) {
        RuntimeInstances.rename(id, name)?.let { throw IllegalArgumentException(it.code.name) }
    }

    @JvmOverloads
    fun stop(remove: Boolean = false) {
        RuntimeInstances.stop(id, remove)?.let { throw IllegalArgumentException(it.code.name) }
    }

    fun visibility(policy: VisibilityPolicy) {
        RuntimeInstances.setVisibility(id, policy)?.let { throw IllegalArgumentException(it.code.name) }
    }

    fun lod(policy: LodPolicy?) {
        RuntimeInstances.setLodPolicy(id, policy)?.let { throw IllegalArgumentException(it.code.name) }
    }

    fun priority(priority: Int) {
        RuntimeInstances.setPriority(id, priority)?.let { throw IllegalArgumentException(it.code.name) }
    }

    fun owner(owner: OwnerRef?, policy: OwnerPolicy = OwnerPolicy.RETAIN) {
        RuntimeInstances.setOwner(id, owner, policy)?.let { throw IllegalArgumentException(it.code.name) }
    }

    fun guard(spec: GuardSpec): UUID {
        RuntimeInstances.addGuard(spec)?.let { throw IllegalArgumentException(it.code.name) }
        return spec.id
    }

    fun removeGuards(pattern: String): Int = RuntimeInstances.removeGuard(id, pattern)

    fun metrics(): MetricSnapshot = RuntimeServer.metrics.snapshot("instance:$id")

    fun snapshot(): work.nekow.particledrawing.runtime.InstanceSnapshot? =
        RuntimeInstances.snapshots().firstOrNull { it.id == id }
}

/** 事件订阅句柄。 */
class RuntimeEventHandle internal constructor(val id: UUID) {
    fun unsubscribe(): Boolean = RuntimeEvents.unsubscribe(id)
}

/** 守卫规格的便捷构造；与 [RuntimeInstanceHandle.guard] 配合使用。 */
object RuntimeGuards {
    @JvmStatic
    @JvmOverloads
    fun keepWhile(
        instance: UUID,
        condition: String,
        /** 默认每 20 tick 巡检；传 0 时必须同时给 [events]。 */
        cadenceTicks: Int = 20,
        events: Set<WorldEventType> = emptySet(),
        graceTicks: Int = 0,
        fadeTicks: Int = 0,
        policy: GuardPolicy = GuardPolicy.REMOVE,
        onError: GuardErrorPolicy = GuardErrorPolicy.IGNORE,
        memberPattern: String? = null,
    ): GuardSpec {
        val compiled = work.nekow.particledrawing.runtime.CompiledCondition.compile(condition)
        return GuardSpec(
            id = UUID.randomUUID(),
            scope = if (memberPattern == null) GuardScope.INSTANCE else GuardScope.MEMBER,
            target = memberPattern?.let { GuardTarget.Member(instance, it) } ?: GuardTarget.Instance(instance),
            keepWhile = compiled,
            cadenceTicks = cadenceTicks,
            onEvents = events,
            graceTicks = graceTicks,
            fadeTicks = fadeTicks,
            policy = policy,
            onError = onError,
        )
    }

    @JvmStatic
    @JvmOverloads
    fun retireWhen(
        instance: UUID,
        condition: String,
        /** 默认每 20 tick 巡检；传 0 时必须同时给 [events]。 */
        cadenceTicks: Int = 20,
        events: Set<WorldEventType> = emptySet(),
        graceTicks: Int = 0,
        fadeTicks: Int = 0,
        policy: GuardPolicy = GuardPolicy.REMOVE,
        onError: GuardErrorPolicy = GuardErrorPolicy.IGNORE,
        memberPattern: String? = null,
    ): GuardSpec {
        val compiled = work.nekow.particledrawing.runtime.CompiledCondition.compile(condition)
        return GuardSpec(
            id = UUID.randomUUID(),
            scope = if (memberPattern == null) GuardScope.INSTANCE else GuardScope.MEMBER,
            target = memberPattern?.let { GuardTarget.Member(instance, it) } ?: GuardTarget.Instance(instance),
            retireWhen = compiled,
            cadenceTicks = cadenceTicks,
            onEvents = events,
            graceTicks = graceTicks,
            fadeTicks = fadeTicks,
            policy = policy,
            onError = onError,
        )
    }
}

/** 便捷构造：区域成员来源 + 每成员表面样本的实例规格。 */
@JvmOverloads
fun runtimeInstantiateSpec(
    definition: ResourceId,
    source: MemberSource,
    bindMode: BindMode = BindMode.PER_MEMBER,
    sampleMode: SampleMode = SampleMode.SURFACE,
    footprint: Double = 0.2,
    mode: InstanceMode = InstanceMode.STANDARD,
    owner: OwnerRef? = null,
    anchor: work.nekow.particledrawing.runtime.AnchorSpec? = null,
    params: Map<String, ParamValue> = emptyMap(),
    tags: Set<String> = emptySet(),
    priority: Int = 0,
    policy: OwnerPolicy = OwnerPolicy.RETAIN,
    visibility: VisibilityPolicy = VisibilityPolicy.DEFAULT,
    lodPolicy: LodPolicy? = null,
    boundary: CoverageBoundary = CoverageBoundary.NONE,
    faces: work.nekow.particledrawing.runtime.SampleFaces = work.nekow.particledrawing.runtime.SampleFaces.EXPOSED,
    bindLimit: Int = 1024,
): InstantiateSpec = InstantiateSpec(
    definition = definition,
    source = source,
    unit = MemberUnit.ELEMENT,
    bindMode = bindMode,
    mode = mode,
    params = params,
    tags = tags,
    priority = priority,
    owner = owner,
    anchor = anchor,
    ownerPolicy = policy,
    scope = RuntimeScope(),
    sampling = SampleSpec(mode = sampleMode, footprint = footprint, boundary = boundary, faces = faces, bindLimit = bindLimit),
    visibility = visibility,
    lodPolicy = lodPolicy,
)
