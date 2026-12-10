package work.nekow.particledrawing.api

import net.minecraft.commands.CommandSourceStack
import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import work.nekow.particledrawing.core.runtime.RuntimeDefinitions
import work.nekow.particledrawing.core.runtime.RuntimeEvents
import work.nekow.particledrawing.core.runtime.RuntimeInstances
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.runtime.RuntimeWorlds
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.runtime.BindMode
import work.nekow.particledrawing.runtime.BlockMatcher
import work.nekow.particledrawing.runtime.BudgetScope
import work.nekow.particledrawing.runtime.BudgetStatus
import work.nekow.particledrawing.runtime.CompiledCondition
import work.nekow.particledrawing.runtime.CoverageBoundary
import work.nekow.particledrawing.runtime.CoverageRequest
import work.nekow.particledrawing.runtime.CoverageResult
import work.nekow.particledrawing.runtime.CoverageSampler
import work.nekow.particledrawing.runtime.Definition
import work.nekow.particledrawing.runtime.DefinitionSource
import work.nekow.particledrawing.runtime.DefinitionType
import work.nekow.particledrawing.runtime.EventDispatchReport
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
import work.nekow.particledrawing.runtime.InstanceSnapshot
import work.nekow.particledrawing.runtime.InstantiateSpec
import work.nekow.particledrawing.runtime.LodPolicy
import work.nekow.particledrawing.runtime.LodTier
import work.nekow.particledrawing.runtime.MemberPatch
import work.nekow.particledrawing.runtime.MemberRecord
import work.nekow.particledrawing.runtime.MemberSource
import work.nekow.particledrawing.runtime.MemberUnit
import work.nekow.particledrawing.runtime.MetricSnapshot
import work.nekow.particledrawing.runtime.NameGlob
import work.nekow.particledrawing.runtime.OwnerPolicy
import work.nekow.particledrawing.runtime.OwnerRef
import work.nekow.particledrawing.runtime.ParamValue
import work.nekow.particledrawing.runtime.PointQueryResult
import work.nekow.particledrawing.runtime.Pos3i
import work.nekow.particledrawing.runtime.QueryField
import work.nekow.particledrawing.runtime.ReconcileTrigger
import work.nekow.particledrawing.runtime.RegionQueryResult
import work.nekow.particledrawing.runtime.RegionQuerySpec
import work.nekow.particledrawing.runtime.RuntimeError
import work.nekow.particledrawing.runtime.RuntimeInputs
import work.nekow.particledrawing.runtime.RuntimeJson
import work.nekow.particledrawing.runtime.RuntimeResource
import work.nekow.particledrawing.runtime.RuntimeScope
import work.nekow.particledrawing.runtime.SampleMode
import work.nekow.particledrawing.runtime.SampleSpec
import work.nekow.particledrawing.runtime.SourceElement
import work.nekow.particledrawing.runtime.TransactionResult
import work.nekow.particledrawing.runtime.VisibilityPolicy
import work.nekow.particledrawing.runtime.WorldEvent
import work.nekow.particledrawing.runtime.WorldEventType
import kotlin.io.path.exists
import kotlin.io.path.readText
import java.nio.file.Files
import java.nio.file.Path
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
    private val SNAPSHOT_NAME = Regex("[A-Za-z0-9_.:-]{1,64}")

    // ── 实例 ────────────────────────────────────────────────────────────────

    @JvmStatic
    fun instances(level: ServerLevel, query: InstanceQuery = InstanceQuery()): List<InstanceRecord> =
        RuntimeInstances.query(query.copy(dimension = query.dimension ?: RuntimeWorlds.dimension(level)))

    @JvmStatic
    fun allInstances(): List<InstanceRecord> = RuntimeInstances.records()

    @JvmStatic
    fun dimension(level: ServerLevel): ResourceId = RuntimeWorlds.dimension(level)

    @JvmStatic
    fun instance(level: ServerLevel, name: String): RuntimeInstanceHandle? =
        RuntimeInstances.find(level, name)?.let { RuntimeInstanceHandle(it.id) }

    @JvmStatic
    fun instance(id: UUID): RuntimeInstanceHandle? =
        RuntimeInstances.find(id)?.let { RuntimeInstanceHandle(it.id) }

    @JvmStatic
    @JvmOverloads
    fun instantiate(level: ServerLevel, spec: InstantiateSpec, name: String? = null): RuntimeInstanceHandle {
        val outcome = tryInstantiate(level, spec, name)
        outcome.result.errorOrNull()?.let { throw it.toArgumentException() }
        return requireNotNull(outcome.instance)
    }

    @JvmStatic
    @JvmOverloads
    fun tryInstantiate(
        level: ServerLevel,
        spec: InstantiateSpec,
        name: String? = null,
        dryRun: Boolean = false,
    ): RuntimeInstantiationResult {
        val outcome = RuntimeInstances.instantiate(level, spec, name, dryRun)
        return RuntimeInstantiationResult(
            outcome.id?.let(::RuntimeInstanceHandle), outcome.result, outcome.members, outcome.bound, outcome.samples,
        )
    }

    // ── 定义 ────────────────────────────────────────────────────────────────

    @JvmStatic
    fun definitions(): List<Definition> = RuntimeDefinitions.all()

    @JvmStatic
    fun definition(id: ResourceId): Definition? = RuntimeDefinitions.get(id)

    /** 注册进程内配方。模组应在存档加载前注册重放所需的配方。 */
    @JvmStatic
    fun registerRecipe(id: ResourceId, recipe: ParticleRecipe) {
        RuntimeDefinitions.registerRecipe(id, recipe)?.let { throw it.toArgumentException() }
    }

    /** 保存引用已注册配方的定义。 */
    @JvmStatic
    @JvmOverloads
    fun defineRecipe(id: ResourceId, recipeId: ResourceId, tags: Set<String> = emptySet()): Definition {
        val source = RuntimeDefinitions.registeredRecipeReference(recipeId)
            ?: throw RuntimeError.notFound(recipeId.toString()).copy(field = "recipe").toArgumentException()
        return saveDefinition(Definition(id, DefinitionType.RECIPE, source, tags = tags))
    }

    @JvmStatic
    fun defineEmitterRecipe(id: ResourceId, emitterName: String, tags: Set<String> = emptySet()): Definition {
        val definition = Definition(id, DefinitionType.RECIPE, DefinitionSource.Reference("emitter", emitterName), tags = tags)
        return saveDefinition(definition)
    }

    @JvmStatic
    fun defineCommand(id: ResourceId, command: String): Definition {
        val definition = Definition(id, DefinitionType.COMMAND, DefinitionSource.Command(command))
        return saveDefinition(definition)
    }

    @JvmStatic
    fun saveDefinition(definition: Definition): Definition {
        RuntimeDefinitions.save(definition)?.let { throw it.toArgumentException() }
        return requireNotNull(RuntimeDefinitions.get(definition.id))
    }

    /** 先校验并执行命令，命令成功后才保存定义。 */
    @JvmStatic
    fun executeAndSaveDefinition(source: CommandSourceStack, definition: Definition): Definition? {
        val command = definition.source as? DefinitionSource.Command
            ?: throw IllegalArgumentException("definition must contain a command")
        RuntimeDefinitions.validateSave(definition)?.let { throw it.toArgumentException() }
        if (!RuntimeDefinitions.executeCommand(definition.id, source, command.command)) return null
        return saveDefinition(definition)
    }

    /** 重读定义，重新对账已加载的关卡，返回重放失败数。 */
    @JvmStatic
    fun reloadDefinitions(server: MinecraftServer): Int {
        RuntimeDefinitions.reload(server)?.let { throw it.toArgumentException() }
        for (level in server.allLevels) {
            RuntimeInstances.reconcile(level, ReconcileTrigger.RELOAD)
        }
        return RuntimeDefinitions.replayFailureCount()
    }

    @JvmStatic
    fun removeDefinition(id: ResourceId) {
        RuntimeDefinitions.remove(id)?.let { throw it.toArgumentException() }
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
            condition = condition?.let { CompiledCondition.compile(it) },
        )
        return subscribe(filter, once, priority, label, handler)
    }

    @JvmStatic
    @JvmOverloads
    fun subscribe(
        filter: EventFilter,
        once: Boolean = false,
        priority: Int = 0,
        label: String = "",
        handler: (WorldEvent) -> Unit = {},
    ): RuntimeEventHandle {
        val id = RuntimeEvents.subscribe(filter, once, priority, label, handler)
            ?: throw LocalizedArgumentException(translation("command.runtime.event.limit"))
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
    ): RuntimeEventHandle = subscribe(level, types, condition, label = label, handler = handler)

    @JvmStatic
    @JvmOverloads
    fun emit(level: ServerLevel, key: ResourceId, position: Vec3? = null, payload: Map<String, Double> = emptyMap()): Int =
        emitWithReport(level, key, position, payload).delivered

    @JvmStatic
    @JvmOverloads
    fun emitWithReport(
        level: ServerLevel,
        key: ResourceId,
        position: Vec3? = null,
        payload: Map<String, Double> = emptyMap(),
    ): EventDispatchReport = RuntimeEvents.emitCustom(key, dimension(level), position, payload = payload)

    @JvmStatic
    fun unsubscribe(pattern: String): Int = subscriptions().count { subscription ->
        (NameGlob.matches(pattern, subscription.label) || NameGlob.matches(pattern, subscription.id.toString())) &&
            RuntimeEvents.unsubscribe(subscription.id)
    }

    @JvmStatic
    fun subscriptions(): List<EventSubscription> = RuntimeEvents.subscriptions()

    // ── 指标 / 预算 / 快照 ──────────────────────────────────────────────────

    @JvmStatic
    fun metrics(scope: String): MetricSnapshot = RuntimeServer.metrics.snapshot(scope)

    @JvmStatic
    fun instanceMetrics(id: UUID): MetricSnapshot = RuntimeServer.metrics.snapshot("instance:$id")

    @JvmStatic
    @JvmOverloads
    fun configureBudget(
        scope: BudgetScope,
        id: String,
        resource: RuntimeResource,
        limit: Long,
        priority: Int = 0,
        weight: Double = 1.0,
    ) {
        RuntimeServer.budget.configure(scope, id, resource, limit, priority, weight)
    }

    @JvmStatic
    fun budgetStatus(): List<BudgetStatus> = RuntimeServer.budget.status()

    @JvmStatic
    fun removeBudget(scope: BudgetScope, id: String): Int = RuntimeServer.budget.removeScope(scope, id)

    @JvmStatic
    fun snapshots(): List<InstanceSnapshot> = RuntimeInstances.snapshots()

    @JvmStatic
    fun restoreSnapshots(level: ServerLevel, snapshots: List<InstanceSnapshot>): Int {
        val restored = RuntimeInstances.restoreFromSnapshots(snapshots)
        RuntimeInstances.onLevelLoad(level)
        return restored
    }

    @JvmStatic
    fun save() {
        RuntimeServer.saveSnapshots()
    }

    @JvmStatic
    fun saveSnapshot(server: MinecraftServer, name: String): Path {
        val path = namedSnapshot(name)
            ?: throw LocalizedArgumentException(translation("command.runtime.snapshot.disabled"))
        Files.createDirectories(path.parent)
        Files.writeString(path, RuntimeJson.encodeSnapshots(snapshots()))
        RuntimeDefinitions.saveToDisk(server)?.let { error ->
            throw LocalizedArgumentException(
                translation("command.runtime.snapshot.definitions_failed", path.toString(), error.detail ?: error.code.name),
            )
        }
        return path
    }

    @JvmStatic
    fun snapshotNames(): List<String> = RuntimeServer.listSnapshotFiles()

    @JvmStatic
    fun restoreSnapshot(level: ServerLevel, name: String): Int {
        val path = namedSnapshot(name)?.takeIf { it.exists() }
            ?: throw LocalizedArgumentException(translation("command.runtime.snapshot.missing", name))
        return runCatching { restoreSnapshots(level, RuntimeJson.decodeSnapshots(path.readText())) }.getOrElse { error ->
            throw LocalizedArgumentException(translation("command.runtime.snapshot.failed", error.message ?: ""), error)
        }
    }

    private fun namedSnapshot(name: String): Path? {
        require(SNAPSHOT_NAME.matches(name)) { "invalid snapshot name: $name" }
        return RuntimeServer.snapshotFile(name)
    }

    @JvmStatic
    fun sampleCoverage(request: CoverageRequest): CoverageResult = CoverageSampler.sample(request)

    @JvmStatic
    fun blockSource(level: ServerLevel, position: Vec3): MemberSource {
        val pos = Pos3i.containing(position)
        val blockId = RuntimeWorlds.blockId(level.getBlockState(BlockPos(pos.x, pos.y, pos.z)))
        val tags = blockId?.let { setOf(it.toString()) } ?: emptySet()
        return MemberSource.One(SourceElement(pos.packed(), position, tags = tags, type = blockId, blockId = blockId))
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

}

private fun RuntimeError.toArgumentException(): LocalizedArgumentException =
    LocalizedArgumentException(
        translation("runtime.error.${code.name.lowercase(Locale.ROOT)}", target ?: "-", field ?: "-", detail ?: "-"),
    )

data class RuntimeInstantiationResult(
    val instance: RuntimeInstanceHandle?,
    val result: TransactionResult,
    val members: Int,
    val bound: Int,
    val samples: Int,
)

data class RuntimeInstanceDetails(
    val record: InstanceRecord,
    val bindMode: BindMode,
    val boundSources: Int,
    val visibility: VisibilityPolicy,
    val lodTier: LodTier?,
    val params: Map<String, ParamValue>,
)

/** 实例句柄；所有写操作都在服务端主线程执行。 */
class RuntimeInstanceHandle internal constructor(val id: UUID) {
    private val level: ServerLevel? get() =
        RuntimeInstances.recordOf(id)?.dimension?.let { work.nekow.particledrawing.core.runtime.RuntimeWorlds.level(it) }

    val name: String? get() = RuntimeInstances.nameOf(id)

    fun record(): InstanceRecord? = RuntimeInstances.recordOf(id)

    fun details(): RuntimeInstanceDetails? = RuntimeInstances.find(id)?.let {
        RuntimeInstanceDetails(it.record(), it.bindMode, it.memberSources.size, it.visibility, it.lodTracker?.tier, it.params)
    }

    fun isActive(): Boolean = RuntimeInstances.find(id)?.active == true

    fun members(): List<MemberRecord> = RuntimeInstances.memberRecords(id)

    fun addMember(key: String, position: Vec3, params: Map<String, Double> = emptyMap()): Boolean {
        return tryAddMember(SourceElement(key, position, params = params)) == null
    }

    /** 返回失败原因；成功时返回 null。 */
    fun tryAddMember(element: SourceElement): RuntimeError? {
        val serverLevel = level ?: return RuntimeError.notFound(id.toString())
        return RuntimeInstances.addMember(serverLevel, id, element).error
    }

    fun patchMember(key: String, patch: MemberPatch): MemberRecord? = RuntimeInstances.patchMember(id, key, patch)

    fun removeMembers(pattern: String): Int = removeMembersWithErrors(pattern).first

    fun removeMembersWithErrors(pattern: String): Pair<Int, List<RuntimeError>> = RuntimeInstances.removeMembers(id, pattern)

    fun rename(name: String?) {
        RuntimeInstances.rename(id, name)?.let { throw it.toArgumentException() }
    }

    @JvmOverloads
    fun stop(remove: Boolean = false) {
        RuntimeInstances.stop(id, remove)?.let { throw it.toArgumentException() }
    }

    fun visibility(policy: VisibilityPolicy) {
        RuntimeInstances.setVisibility(id, policy)?.let { throw it.toArgumentException() }
    }

    fun lod(policy: LodPolicy?) {
        RuntimeInstances.setLodPolicy(id, policy)?.let { throw it.toArgumentException() }
    }

    fun priority(priority: Int) {
        RuntimeInstances.setPriority(id, priority)?.let { throw it.toArgumentException() }
    }

    fun owner(owner: OwnerRef?, policy: OwnerPolicy = OwnerPolicy.RETAIN) {
        RuntimeInstances.setOwner(id, owner, policy)?.let { throw it.toArgumentException() }
    }

    fun compileGuardCondition(condition: String, scope: GuardScope): CompiledCondition =
        compileGuardCondition(condition, scope, details()?.params?.keys ?: emptySet())

    fun guard(spec: GuardSpec): UUID {
        require(spec.instanceId == id) { "guard target differs from instance handle" }
        RuntimeInstances.addGuard(spec)?.let { throw it.toArgumentException() }
        return spec.id
    }

    fun guards(): List<GuardSpec> = RuntimeInstances.guardSpecs(id)

    fun removeGuards(pattern: String): Int = RuntimeInstances.removeGuard(id, pattern)

    fun metrics(): MetricSnapshot = RuntimeServer.metrics.snapshot("instance:$id")

    fun snapshot(): InstanceSnapshot? =
        RuntimeInstances.snapshots().firstOrNull { it.id == id }
}

/** 事件订阅句柄。 */
class RuntimeEventHandle internal constructor(val id: UUID) {
    fun unsubscribe(): Boolean = RuntimeEvents.unsubscribe(id)
}

private fun compileGuardCondition(condition: String, scope: GuardScope, params: Set<String>): CompiledCondition {
    val compiled = runCatching { CompiledCondition.compile(condition, params) }.getOrElse { error ->
        throw LocalizedArgumentException(translation("command.runtime.guard.condition", error.message ?: ""), error)
    }
    if (scope == GuardScope.INSTANCE && compiled.usedInputs.any { it in RuntimeInputs.MEMBER_INPUTS }) {
        throw LocalizedArgumentException(translation("command.runtime.guard.member_scope"))
    }
    return compiled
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
        val scope = if (memberPattern == null) GuardScope.INSTANCE else GuardScope.MEMBER
        val compiled = ParticleRuntime.instance(instance)?.compileGuardCondition(condition, scope)
            ?: compileGuardCondition(condition, scope, emptySet())
        return GuardSpec(
            id = UUID.randomUUID(),
            scope = scope,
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
        val scope = if (memberPattern == null) GuardScope.INSTANCE else GuardScope.MEMBER
        val compiled = ParticleRuntime.instance(instance)?.compileGuardCondition(condition, scope)
            ?: compileGuardCondition(condition, scope, emptySet())
        return GuardSpec(
            id = UUID.randomUUID(),
            scope = scope,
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
