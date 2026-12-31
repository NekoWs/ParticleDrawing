package work.nekow.particledrawing.core.runtime

import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.storage.LevelResource
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSourceHandle
import work.nekow.particledrawing.api.ParticleSources
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.core.server.ServerParticleSources
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.platform.toMinecraft
import work.nekow.particledrawing.runtime.*
import work.nekow.particledrawing.util.ParticleUtils
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * 运行实例的宿主实现（CP-01/02/04/05/08/10/11/14/15/16/19）。
 *
 * 管实例身份、keyed 成员、成员粒子来源、owner 政策、条件守卫、LOD、指标和快照。
 * 世界查询/锚点/事件分别由 [RuntimeWorlds] / [RuntimeEvents] 提供，定义由 [RuntimeDefinitions] 提供。
 */
internal object RuntimeInstances {
    private val logger = LogManager.getLogger("ParticleDrawing")
    /** 成员退休过渡时写给成员来源的变量名；配方可用它做收缩/淡出。 */
    private const val CLOSING_VARIABLE = "closing"

    internal class ServerInstance(
        val id: UUID,
        var name: String?,
        val definition: ResourceId?,
        var owner: OwnerRef?,
        var anchor: AnchorSpec?,
        val dimension: ResourceId,
        val mode: InstanceMode,
        val bindMode: BindMode,
        val seed: Long,
        var priority: Int,
        var ownerPolicy: OwnerPolicy,
        var tags: Set<String>,
        var params: Map<String, ParamValue>,
        var scope: RuntimeScope,
        var visibility: VisibilityPolicy,
        var lodPolicy: LodPolicy?,
        val sampling: SampleSpec,
        var state: InstanceState,
        var active: Boolean,
        var frozen: Boolean,
        var culled: Boolean,
        var anchorFrame: Frame?,
        val createdTick: Long,
        val createdGameTime: Long,
        var lastError: RuntimeError?,
        var generation: Long,
        /** 采样达到 perMemberLimit 时只告警一次，避免大区域刷屏。 */
        var warnedTruncation: Boolean = false,
        val members: KeyedMemberSet = KeyedMemberSet(),
        val memberSources: LinkedHashMap<String, ParticleSourceHandle> = LinkedHashMap(),
        var mergedSource: ParticleSourceHandle? = null,
        var boundRecipe: ParticleRecipe? = null,
        var lodTracker: LodTracker? = lodPolicy?.let(::LodTracker),
        val guardIds: MutableList<UUID> = ArrayList(),
        var dirty: Boolean = false,
        /** 已通过生命周期对账，等待出生/来源额度恢复后重绑。 */
        var resumePending: Boolean = false,
    ) {
        fun record(): InstanceRecord = InstanceRecord(
            id = id,
            name = name,
            definition = definition,
            owner = owner,
            anchor = anchor ?: AnchorSpec.Fixed(anchorFrame?.origin ?: Vec3.ZERO),
            dimension = dimension,
            state = state,
            mode = mode,
            createdTick = createdTick,
            createdGameTime = createdGameTime,
            members = members.size,
            tags = tags,
            priority = priority,
            policy = ownerPolicy,
            lastError = lastError,
            generation = generation,
        )

        fun bump(): ServerInstance {
            generation++
            dirty = true
            RuntimeInstances.markDirty()
            RuntimeInstances.syncRegistry(this)
            return this
        }

        fun transition(next: InstanceState) {
            state = next
            bump()
        }
    }

    data class InstantiateOutcome(
        val id: UUID? = null,
        val result: TransactionResult,
        val members: Int = 0,
        val bound: Int = 0,
        val samples: Int = 0,
    )

    data class MemberAddResult(val key: String, val error: RuntimeError?)

    private val registry = InstanceRegistry()
    private val instances = LinkedHashMap<UUID, ServerInstance>()
    private val sourceOwners = HashMap<UUID, UUID>()
    private val guards = GuardBook()
    private val pendingRetires = LinkedHashMap<UUID, PendingRetire>()
    private val loggedGuardErrors = HashSet<UUID>()
    private var server: MinecraftServer? = null
    private var gameTime: Long = 0
    private var dirty = false

    fun records(): List<InstanceRecord> = registry.all()

    fun query(query: InstanceQuery): List<InstanceRecord> = registry.query(query)

    fun recordOf(id: UUID): InstanceRecord? = registry.get(id)

    fun find(level: ServerLevel, name: String): ServerInstance? =
        registry.find(RuntimeWorlds.dimension(level), name)?.let { instances[it.id] }

    fun find(id: UUID): ServerInstance? = instances[id]

    fun nameOf(id: UUID): String? = instances[id]?.name

    fun ids(): List<UUID> = instances.keys.toList()

    fun guardCount(): Int = guards.size

    fun sourceCount(): Int = sourceOwners.size

    fun guardSpecs(instance: UUID): List<GuardSpec> = guards.guardsFor(instance)

    // ── 生命周期 ────────────────────────────────────────────────────────────

    fun init(server: MinecraftServer) {
        this.server = server
        gameTime = server.tickCount.toLong()
        loadSnapshots(server)
    }

    /** 单维度推进：实例与周期守卫按维度独立执行（CP-12）。 */
    fun tickDimension(level: ServerLevel, gameTime: Long) {
        this.gameTime = gameTime
        val dimension = RuntimeWorlds.dimension(level)
        for (instance in instances.values.toList()) {
            if (instance.dimension != dimension) continue
            try {
                tickInstance(instance)
            } catch (error: RuntimeException) {
                failInstance(instance, RuntimeError.internal(error.message ?: error.javaClass.simpleName))
                logger.error("{} {}", translation("log.runtime.instance_tick", instance.id).resolve(), error)
            }
        }
        tickGuards(dimension)
    }

    /** 与维度无关的收尾：延迟退休、定义落盘、快照落盘。 */
    fun tickGlobal(server: MinecraftServer) {
        this.server = server
        gameTime = server.tickCount.toLong()
        tickPendingRetires()
        RuntimeDefinitions.tick(server)
        if (dirty && server.tickCount % SAVE_INTERVAL == 0) saveSnapshots(server)
    }

    private fun tickInstance(instance: ServerInstance) {
        if (instance.state.terminal) return
        updateAnchorFrame(instance)
        if (instance.resumePending) {
            resumeInstance(instance)
            if (instance.state.terminal) return
        }
        updateLod(instance)
        RuntimeServer.metrics.gauge("instance:${instance.id}", "members", instance.members.size.toLong())
        RuntimeServer.metrics.gauge("instance:${instance.id}", "bound", instance.memberSources.size.toLong() + if (instance.mergedSource != null) 1 else 0)
        RuntimeServer.metrics.gauge(
            "instance:${instance.id}", "lod",
            when (instance.lodTracker?.tier) {
                LodTier.FULL, null -> 2L
                LodTier.REDUCED -> 1L
                LodTier.FROZEN -> 0L
            },
        )
    }

    private fun updateAnchorFrame(instance: ServerInstance) {
        val anchor = instance.anchor
        val frame = if (anchor != null) {
            RuntimeWorlds.resolveAnchor(anchor, AnchorContext(dimension = instance.dimension)) ?: return
        } else {
            // 没有显式锚点时跟随 owner：实体 owner 每 tick 取位置/朝向，方块/区域取中心。
            instance.owner?.let { owner ->
                RuntimeWorlds.ownerFrame(owner, instance.anchorFrame?.yawDegrees ?: 0.0, instance.anchorFrame?.pitchDegrees ?: 0.0)
            } ?: return
        }
        val previous = instance.anchorFrame
        instance.anchorFrame = frame
        if (instance.active && !instance.frozen && instance.bindMode == BindMode.MERGED &&
            previous != null && previous.origin.distanceToSqr(frame.origin) > 0.01
        ) {
            instance.mergedSource?.anchor(RecipeAnchor(frame.origin.toMinecraft()))
        }
        if (anchor == null && previous != null && previous.origin.distanceToSqr(frame.origin) > 0.01) {
            instance.bump()
        }
    }

    private fun updateLod(instance: ServerInstance) {
        if (instance.state != InstanceState.RUNNING || !instance.active) return
        val policy = instance.lodPolicy
        if (policy == null) {
            if (instance.frozen) unfreeze(instance)
            return
        }
        val tracker = instance.lodTracker ?: LodTracker(policy).also { instance.lodTracker = it }
        val level = RuntimeWorlds.level(instance.dimension) ?: return
        val origin = instance.anchorFrame?.origin ?: instance.owner?.let(RuntimeWorlds::ownerPosition) ?: return
        val nearest = level.players().minOfOrNull { it.position().toCore().distanceTo(origin) } ?: Double.POSITIVE_INFINITY
        val previous = tracker.tier
        val tier = tracker.update(nearest)
        if (tier != previous) {
            RuntimeServer.metrics.increment("instance:${instance.id}", "lod_switches")
        }
        if (tier == LodTier.FROZEN) freeze(instance) else if (instance.frozen) unfreeze(instance)
    }

    private fun freeze(instance: ServerInstance) {
        if (instance.frozen) return
        instance.frozen = true
        pauseAllSources(instance)
        RuntimeServer.metrics.increment("instance:${instance.id}", "frozen")
    }

    /** 解冻并重绑；失败时保持 frozen，下一 tick 继续重试。 */
    private fun unfreeze(instance: ServerInstance) {
        if (!instance.frozen) return
        if (instance.bindMode == BindMode.NONE) {
            instance.frozen = false
            instance.bump()
            return
        }
        val level = RuntimeWorlds.level(instance.dimension) ?: return
        val recipe = instance.boundRecipe
        if (recipe == null) {
            instance.lastError = RuntimeError.state(instance.id.toString(), "bound recipe missing")
            return
        }
        releaseMemberSources(instance, remove = true)
        releaseMerged(instance, remove = true)
        val bound = runCatching { bindInstance(instance, level, recipe, instance.sampling.bindLimit) }
            .onFailure {
                instance.lastError = RuntimeError.internal(it.message)
                logger.error("{} {}", translation("log.runtime.rebind", instance.id).resolve(), it)
            }
            .getOrNull() ?: return
        if (bound.first == 0 && !instance.members.isEmpty) return
        instance.frozen = false
        instance.lastError = null
        instance.bump()
    }

    private fun releaseMemberSources(instance: ServerInstance, remove: Boolean) {
        for (handle in instance.memberSources.values) {
            sourceOwners.remove(handle.id)
            runCatching { if (remove) handle.remove() else handle.stop() }.onFailure {
                logger.warn("{} {}", translation("log.runtime.source_cleanup", handle.id).resolve(), it)
                RuntimeServer.metrics.increment("instance:${instance.id}", "source_cleanup_errors")
            }
        }
        instance.memberSources.clear()
    }

    // ── 实例创建 ────────────────────────────────────────────────────────────

    fun instantiate(level: ServerLevel, spec: InstantiateSpec, name: String?, dryRun: Boolean = false): InstantiateOutcome {
        val dimension = RuntimeWorlds.dimension(level)
        spec.validate()?.let { return InstantiateOutcome(result = TransactionResult.failure(it)) }
        val errors = ArrayList<RuntimeError>()
        if (registry.capacityFull()) errors += RuntimeError.limit("instances")
        if (name != null && registry.find(dimension, name) != null) errors += RuntimeError.exists(name)
        if (spec.mode == InstanceMode.GPU) errors += RuntimeError.unsupported("gpu mode is burst-only")
        RuntimeDefinitions.validateForBinding(level, spec.definition)?.let { errors += it }
        // CP-20：定义声明了参数 schema 时，实例覆盖值按 schema 校验并补默认值。
        val schemaResolution = RuntimeDefinitions.get(spec.definition)?.params?.takeIf { !it.isEmpty }?.resolve(spec.params)
        if (schemaResolution != null && !schemaResolution.ok) errors += schemaResolution.errors
        val effectiveParams = schemaResolution?.values ?: spec.params
        val recipe = if (spec.bindMode == BindMode.NONE) null else RuntimeDefinitions.recipeFor(level, spec.definition)
        if (spec.bindMode != BindMode.NONE && recipe == null) {
            errors += RuntimeError.notFound(spec.definition.toString()).copy(field = "recipe")
        }
        val elements = if (errors.isEmpty()) {
            try {
                RuntimeSourceSets.resolve(level, spec.source)
            } catch (error: RuntimeException) {
                errors += RuntimeError.invalid("source", error.message ?: error.javaClass.simpleName)
                emptyList()
            }
        } else emptyList()
        if (errors.isEmpty() && elements.isEmpty()) errors += RuntimeError.invalid("source", "empty member set")
        if (errors.isNotEmpty()) return InstantiateOutcome(result = TransactionResult.failure(errors))

        if (spec.bindMode != BindMode.NONE && freeSourceCapacity() <= 0) {
            return InstantiateOutcome(result = TransactionResult.failure(RuntimeError.limit("sources")))
        }
        val unitElements = applyUnit(level, elements, spec)
        val baseParams = effectiveParams.mapValues { it.value.asNumber() }
        val instanceSeed = level.random.nextLong()
        val records = sourceElementsToMembers(unitElements, baseParams, spec.tags, instanceSeed, gameTime)
        if (records.isEmpty()) return InstantiateOutcome(result = TransactionResult.failure(RuntimeError.invalid("members")))
        if (dryRun) {
            return InstantiateOutcome(
                result = TransactionResult(ok = true, dryRun = true, affected = records.size),
                members = records.size,
            )
        }
        val id = UUID.randomUUID()
        val instance = ServerInstance(
            id = id,
            name = name,
            definition = spec.definition,
            owner = spec.owner,
            anchor = spec.anchor,
            dimension = dimension,
            mode = spec.mode,
            bindMode = spec.bindMode,
            seed = instanceSeed,
            priority = spec.priority,
            ownerPolicy = spec.ownerPolicy,
            tags = spec.tags,
            params = effectiveParams,
            scope = spec.scope,
            visibility = spec.visibility,
            lodPolicy = spec.lodPolicy,
            sampling = spec.sampling,
            state = InstanceState.STARTING,
            active = false,
            frozen = false,
            culled = false,
            anchorFrame = spec.anchor?.let { anchor ->
                runCatching { RuntimeWorlds.resolveAnchor(anchor, AnchorContext(dimension = dimension)) }.getOrNull()
            },
            createdTick = gameTime,
            createdGameTime = gameTime,
            lastError = null,
            generation = 1,
        )
        registry.insert(instance.record())?.let { return InstantiateOutcome(result = TransactionResult.failure(it)) }
        instances[id] = instance
        if (spec.anchor == null) instance.anchorFrame = Frame.at(instance.owner?.let(RuntimeWorlds::ownerPosition) ?: Vec3.ZERO)
        var bound = 0
        var samples = 0
        if (recipe != null && spec.bindMode != BindMode.NONE) {
            try {
                records.forEach { instance.members.add(it)?.let { error -> throw RuntimeValidationException(error) } }
                instance.boundRecipe = recipe
                val binding = bindInstance(instance, level, recipe, spec.sampling.bindLimit)
                bound = binding.first
                samples = binding.second
                if (bound == 0) {
                    val failure = instance.lastError ?: RuntimeError.limit("sources")
                    releaseInstance(instance, removeMembers = true)
                    registry.remove(id)
                    instances.remove(id)
                    return InstantiateOutcome(result = TransactionResult.failure(failure))
                }
            } catch (error: RuntimeException) {
                releaseInstance(instance, removeMembers = true)
                registry.remove(id)
                instances.remove(id)
                val failure = (error as? RuntimeValidationException)?.error
                    ?: RuntimeError.internal(error.message ?: error.javaClass.simpleName)
                return InstantiateOutcome(result = TransactionResult.failure(failure))
            }
        } else {
            records.forEach { instance.members.add(it)?.let { error -> throw RuntimeValidationException(error) } }
        }
        instance.active = true
        instance.transition(InstanceState.RUNNING)
        RuntimeServer.metrics.gauge("instance:$id", "members", instance.members.size.toLong())
        RuntimeServer.metrics.gauge("instance:$id", "bound", instance.memberSources.size.toLong() + if (instance.mergedSource != null) 1 else 0)
        RuntimeServer.metrics.increment("global", "instances_created")
        RuntimeServer.metrics.increment("instance:$id", "members_created", records.size.toLong())
        markDirty()
        val result = TransactionResult(ok = true, affected = records.size, createdIds = listOf(id))
        return InstantiateOutcome(id, result, records.size, bound, samples)
    }

    private fun applyUnit(level: ServerLevel, elements: List<SourceElement>, spec: InstantiateSpec): List<SourceElement> =
        when (spec.unit) {
            MemberUnit.ELEMENT -> elements
            MemberUnit.OWNER -> {
                val owner = spec.owner
                val position = owner?.let(RuntimeWorlds::ownerPosition)
                    ?: elements.firstOrNull()?.position
                    ?: Vec3.ZERO
                listOf(
                    SourceElement(
                        "owner", position,
                        params = elements.flatMap { it.params.entries }.associate { it.key to it.value },
                        blockId = elements.mapNotNull { it.blockId }.distinct().singleOrNull(),
                    ),
                )
            }
            MemberUnit.GROUP -> elements.groupBy { element ->
                val hash = element.key.indexOf('#')
                if (hash >= 0) element.key.substring(0, hash) else element.key
            }.map { (key, grouped) ->
                val position = Vec3(
                    grouped.sumOf { it.position.x } / grouped.size,
                    grouped.sumOf { it.position.y } / grouped.size,
                    grouped.sumOf { it.position.z } / grouped.size,
                )
                SourceElement(
                    key, position, params = grouped.first().params, type = grouped.first().type,
                    blockId = grouped.mapNotNull { it.blockId }.distinct().singleOrNull(),
                )
            }
        }

    /** 绑定成员粒子来源；返回（绑定成功数, 总样本数）。 */
    private fun bindInstance(instance: ServerInstance, level: ServerLevel, recipe: ParticleRecipe, bindLimit: Int): Pair<Int, Int> {
        if (instance.members.isEmpty) return 0 to 0
        return when (instance.bindMode) {
            BindMode.NONE -> 0 to 0
            BindMode.PER_MEMBER -> bindPerMember(instance, level, recipe, bindLimit)
            BindMode.MERGED -> bindMerged(instance, level, recipe)
        }
    }

    private fun bindPerMember(instance: ServerInstance, level: ServerLevel, recipe: ParticleRecipe, bindLimit: Int): Pair<Int, Int> {
        var bound = 0
        var samples = 0
        val limit = minOf(bindLimit, freeSourceCapacity())
        val claimed = if (instance.sampling.mode == SampleMode.SURFACE && instance.sampling.faces == SampleFaces.ALL) {
            HashSet<Vec3>()
        } else null
        for ((memberIndex, member) in instance.members.records().withIndex()) {
            if (bound >= limit) {
                instance.members.patch(member.key, MemberPatch(lastError = RuntimeError.limit("sources")))
                continue
            }
            val result = bindMember(instance, level, member, recipe, memberIndex, claimed)
            if (result == null) {
                bound++
                samples += instance.members.get(member.key)?.sampleCount ?: 0
            } else if (result.code == RuntimeErrorCode.LIMIT_REACHED) {
                instance.members.patch(member.key, MemberPatch(lastError = result))
                break
            } else {
                instance.members.patch(member.key, MemberPatch(lastError = result))
            }
        }
        return bound to samples
    }

    private fun bindMember(
        instance: ServerInstance, level: ServerLevel, member: MemberRecord, recipe: ParticleRecipe, memberIndex: Int = 0,
        claimed: MutableSet<Vec3>? = null,
    ): RuntimeError? {
        val seedSet = memberSeeds(instance, level, member, recipe, claimed = claimed)
        if (seedSet.truncated) reportSampleTruncation(instance)
        if (seedSet.seeds.size > ParticleRecipe.MAX_SEEDS) return RuntimeError.limit("member seeds")
        val seeds = seedSet.seeds.map { seed -> seed.copy(member = memberIndex) }
        if (seeds.isEmpty()) return RuntimeError.invalid("samples")
        if (RuntimeServer.requestBirths(seeds.size.toLong()) <= 0) return RuntimeError.limit("births")
        val memberRecipe = recipe.copy(
            seeds = seeds,
            variables = recipe.variables + instance.params.mapValues { it.value.asNumber() } + member.params,
        )
        val validation = runCatching {
            memberRecipe.validate()
            ParticleRecipeExecution.validate(memberRecipe, anchorOf(member), false, recipeMode(instance.mode))
        }
        validation.exceptionOrNull()?.let {
            return RuntimeError.invalid("recipe", it.message ?: it.javaClass.simpleName)
        }
        val anchor = anchorOf(member)
        val handle = try {
            startSource(level, memberRecipe, anchor, instance.mode, instance.id)
        } catch (error: RuntimeException) {
            return (error as? RuntimeValidationException)?.error
                ?: if (error.message?.contains("active_limit") == true) RuntimeError.limit("sources")
                else RuntimeError.internal(error.message ?: error.javaClass.simpleName)
        }
        instance.members.patch(
            member.key,
            MemberPatch(
                state = MemberState.ACTIVE,
                sampleCount = seeds.size,
                sampleCountBound = seeds.size,
                binding = handle?.id?.toString(),
                clearLastError = true,
                updatedAtTick = gameTime,
            ),
        )
        if (handle != null) {
            instance.memberSources[member.key] = handle
            sourceOwners[handle.id] = instance.id
            // 重绑（LOD 解冻/关卡恢复）会丢掉旧来源上的 closing；若该成员仍在消退期，补写一次。
            reapplyPendingFade(instance, member.key)
        }
        return null
    }

    private fun reapplyPendingFade(instance: ServerInstance, memberKey: String) {
        val fading = pendingRetires.values.any {
            it.instanceId == instance.id && it.memberKey == memberKey && it.fadeApplied
        }
        if (fading) startMemberFade(instance, memberKey)
    }

    private fun releaseMerged(instance: ServerInstance, remove: Boolean = true) {
        instance.mergedSource?.let { handle ->
            sourceOwners.remove(handle.id)
            runCatching { if (remove) handle.remove() else handle.stop() }.onFailure {
                logger.warn("{} {}", translation("log.runtime.source_cleanup", handle.id).resolve(), it)
                RuntimeServer.metrics.increment("instance:${instance.id}", "source_cleanup_errors")
            }
        }
        instance.mergedSource = null
    }

    private fun recipeMode(mode: InstanceMode): work.nekow.particledrawing.api.ParticleRecipeMode = when (mode) {
        InstanceMode.STANDARD, InstanceMode.LOGICAL -> work.nekow.particledrawing.api.ParticleRecipeMode.STANDARD
        InstanceMode.INSTANCED -> work.nekow.particledrawing.api.ParticleRecipeMode.INSTANCED
        InstanceMode.SYNCED -> work.nekow.particledrawing.api.ParticleRecipeMode.STANDARD
        InstanceMode.GPU -> work.nekow.particledrawing.api.ParticleRecipeMode.GPU
    }

    private fun bindMerged(instance: ServerInstance, level: ServerLevel, recipe: ParticleRecipe): Pair<Int, Int> {
        releaseMerged(instance)
        val origin = instance.anchorFrame?.origin
            ?: instance.owner?.let(RuntimeWorlds::ownerPosition)
            ?: instance.members.records().firstOrNull()?.position
            ?: return 0 to 0
        val seeds = ArrayList<ParticleSeed>()
        val memberList = instance.members.records()
        val counts = LinkedHashMap<String, Int>()
        val claimed = if (instance.sampling.mode == SampleMode.SURFACE && instance.sampling.faces == SampleFaces.ALL) {
            HashSet<Vec3>()
        } else null
        for ((index, member) in memberList.withIndex()) {
            val seedSet = memberSeeds(instance, level, member, recipe, origin, claimed)
            if (seedSet.truncated) reportSampleTruncation(instance)
            if (seedSet.seeds.size > ParticleRecipe.MAX_SEEDS - seeds.size) {
                instance.lastError = RuntimeError.limit("merged seeds")
                return 0 to 0
            }
            counts[member.key] = seedSet.seeds.size
            seedSet.seeds.forEach { seed -> seeds += seed.copy(member = index) }
        }
        if (seeds.isEmpty()) {
            instance.lastError = RuntimeError.invalid("samples")
            return 0 to 0
        }
        if (RuntimeServer.requestBirths(seeds.size.toLong()) <= 0) {
            instance.lastError = RuntimeError.limit("births")
            return 0 to 0
        }
        val merged = recipe.copy(
            seeds = seeds,
            variables = recipe.variables + instance.params.mapValues { it.value.asNumber() },
        )
        val handle = try {
            startSource(level, merged, RecipeAnchor(origin.toMinecraft()), instance.mode, instance.id)
        } catch (error: RuntimeException) {
            instance.lastError = (error as? RuntimeValidationException)?.error
                ?: RuntimeError.internal(error.message ?: error.javaClass.simpleName)
            return 0 to 0
        } ?: return 0 to 0
        instance.mergedSource = handle
        sourceOwners[handle.id] = instance.id
        for ((key, count) in counts) {
            instance.members.patch(
                key,
                MemberPatch(state = MemberState.ACTIVE, sampleCount = count, sampleCountBound = count, updatedAtTick = gameTime, clearLastError = true),
            )
        }
        instance.lastError = null
        return memberList.size to seeds.size
    }

    private data class MemberSeedSet(val seeds: List<ParticleSeed>, val truncated: Boolean = false)

    private fun memberSeeds(
        instance: ServerInstance,
        level: ServerLevel,
        member: MemberRecord,
        recipe: ParticleRecipe,
        origin: Vec3 = member.position ?: Vec3.ZERO,
        claimed: MutableSet<Vec3>? = null,
    ): MemberSeedSet {
        return when (instance.sampling.mode) {
            SampleMode.RECIPE -> MemberSeedSet(recipe.seeds)
            SampleMode.POINT -> MemberSeedSet(listOf(ParticleSeed(Vec3.ZERO, u = 0.0, localIndex = 0, member = 0)))
            SampleMode.SURFACE -> {
                val position = member.position ?: return MemberSeedSet(emptyList())
                val cell = Pos3i.containing(position)
                val result = RuntimeWorlds.surfaceSamples(
                    level, cell, instance.sampling.footprint, instance.sampling.maxGap,
                    instance.sampling.boundary, instance.sampling.faces == SampleFaces.EXPOSED,
                    instance.sampling.perMemberLimit, claimed,
                )
                val seeds = result.points.mapIndexed { index, point ->
                    val local = point.position.subtract(origin)
                    point.metadata.copy(localIndex = index).toSeed(
                        local, Color.WHITE, u = if (result.points.size == 1) 0.0 else index.toDouble() / (result.points.size - 1),
                    )
                }
                MemberSeedSet(seeds, result.truncated)
            }
        }
    }

    /** 采样截断不是绑定失败，但必须可见：首次告警 + 每次计入指标，用户可从 metrics 发现。 */
    private fun reportSampleTruncation(instance: ServerInstance) {
        RuntimeServer.metrics.increment("instance:${instance.id}", "sample_truncated")
        if (instance.warnedTruncation) return
        instance.warnedTruncation = true
        logger.warn("{}", translation("log.runtime.sample_truncated", instance.id).resolve())
    }

    private fun anchorOf(member: MemberRecord): RecipeAnchor {
        val frame = member.frame ?: Frame.at(member.position ?: Vec3.ZERO)
        return RecipeAnchor(frame.origin.toMinecraft(), offset = Vec3.ZERO.toMinecraft(), local = false)
    }

    private fun startSource(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, mode: InstanceMode, owner: UUID,
    ): ParticleSourceHandle? {
        val id = when (mode) {
            InstanceMode.SYNCED -> ServerParticleSources.start(level, recipe, anchor, burst = false, synced = true, owner = owner)
            InstanceMode.INSTANCED -> ServerParticleSources.start(
                level, recipe, anchor, burst = false,
                mode = work.nekow.particledrawing.api.ParticleRecipeMode.INSTANCED, owner = owner,
            )
            InstanceMode.STANDARD, InstanceMode.LOGICAL -> ServerParticleSources.start(level, recipe, anchor, burst = false, owner = owner)
            InstanceMode.GPU -> return null
        }
        return ParticleSourceHandle(id, level)
    }

    /** 来源在首次同步前就登记 owner，保证首次下发的可见性过滤同样生效。 */
    fun claimSource(sourceId: UUID, instanceId: UUID) {
        sourceOwners[sourceId] = instanceId
    }

    fun unclaimSource(sourceId: UUID, instanceId: UUID) {
        sourceOwners.remove(sourceId, instanceId)
    }

    // ── 成员操作 ────────────────────────────────────────────────────────────

    fun addMember(level: ServerLevel, instanceId: UUID, element: SourceElement): MemberAddResult {
        val instance = instances[instanceId] ?: return MemberAddResult(element.key, RuntimeError.notFound(instanceId.toString()))
        val record = MemberRecord(
            key = element.key,
            params = instance.params.mapValues { it.value.asNumber() } + element.params,
            tags = instance.tags + element.tags,
            seed = memberSeed(element.key, instance.seed),
            state = MemberState.PENDING,
            createdAtTick = gameTime,
            updatedAtTick = gameTime,
            position = element.position,
            frame = element.frame,
        )
        instance.members.add(record)?.let { return MemberAddResult(element.key, it) }
        val recipe = instance.boundRecipe
        if (recipe != null && instance.bindMode == BindMode.PER_MEMBER) {
            if (freeSourceCapacity() <= 0) {
                val limit = RuntimeError.limit("sources")
                instance.members.patch(element.key, MemberPatch(lastError = limit))
                instance.bump()
                markDirty()
                return MemberAddResult(element.key, limit)
            }
            val error = bindMember(instance, level, requireNotNull(instance.members.get(element.key)), recipe)
            if (error != null) {
                instance.members.patch(element.key, MemberPatch(lastError = error))
                instance.bump()
                markDirty()
                return MemberAddResult(element.key, error)
            }
        } else if (recipe != null && instance.bindMode == BindMode.MERGED) {
            val merged = bindMerged(instance, level, recipe)
            if (merged.first == 0) {
                val error = instance.lastError ?: RuntimeError.limit("sources")
                instance.bump()
                markDirty()
                return MemberAddResult(element.key, error)
            }
        }
        instance.bump()
        markDirty()
        return MemberAddResult(element.key, null)
    }

    fun removeMembers(instanceId: UUID, pattern: String): Pair<Int, List<RuntimeError>> {
        val instance = instances[instanceId] ?: return 0 to listOf(RuntimeError.notFound(instanceId.toString()))
        val removed = instance.members.removeMatching(pattern)
        val errors = ArrayList<RuntimeError>()
        for (member in removed) {
            instance.memberSources.remove(member.key)?.let { handle ->
                sourceOwners.remove(handle.id)
                runCatching { handle.remove() }.onFailure { errors += RuntimeError.internal(it.message) }
            }
            pendingRetires.entries.removeIf { it.value.instanceId == instanceId && it.value.memberKey == member.key }
        }
        if (removed.isNotEmpty()) {
            if (instance.bindMode == BindMode.MERGED) {
                val level = RuntimeWorlds.level(instance.dimension)
                instance.boundRecipe?.let { recipe ->
                    if (level != null) bindMerged(instance, level, recipe) else errors += RuntimeError.state(instanceId.toString(), "dimension not loaded")
                }
            }
            instance.bump()
            markDirty()
            RuntimeServer.metrics.increment("instance:$instanceId", "members_removed", removed.size.toLong())
        }
        return removed.size to errors
    }

    fun patchMember(instanceId: UUID, key: String, patch: MemberPatch): MemberRecord? {
        val instance = instances[instanceId] ?: return null
        val member = instance.members.patch(key, patch) ?: return null
        instance.bump()
        return member
    }

    fun memberRecords(instanceId: UUID): List<MemberRecord> = instances[instanceId]?.members?.records() ?: emptyList()

    // ── 停止 / 移除 / 重命名 ───────────────────────────────────────────────

    fun rename(instanceId: UUID, name: String?): RuntimeError? {
        val instance = instances[instanceId] ?: return RuntimeError.notFound(instanceId.toString())
        registry.rename(instanceId, name)?.let { return it }
        instance.name = name
        instance.bump()
        return null
    }

    fun stop(instanceId: UUID, remove: Boolean): RuntimeError? {
        val instance = instances[instanceId] ?: return RuntimeError.notFound(instanceId.toString())
        releaseInstance(instance, removeMembers = remove)
        instance.active = false
        instance.transition(InstanceState.FINISHED)
        registry.remove(instanceId)
        instances.remove(instanceId)
        RuntimeServer.metrics.drop("instance:$instanceId")
        markDirty()
        return null
    }

    /** 终止态实例从注册表/内存中移除，避免继续占用配额或被快照复活。 */
    private fun failInstance(instance: ServerInstance, error: RuntimeError) {
        instance.lastError = error
        instance.transition(InstanceState.FAILED)
        releaseInstance(instance, removeMembers = false)
        registry.remove(instance.id)
        instances.remove(instance.id)
        RuntimeServer.metrics.increment("global", "instances_failed")
        markDirty()
        logger.warn("{}", translation("log.runtime.instance_failed", instance.id, error.code).resolve())
        if (instance.lodPolicy != null) instance.lodTracker = null
    }

    private fun releaseInstance(instance: ServerInstance, removeMembers: Boolean) {
        releaseMemberSources(instance, remove = removeMembers)
        releaseMerged(instance, remove = removeMembers)
        if (removeMembers) instance.members.clear()
        guards.removeForInstance(instance.id)
        loggedGuardErrors.removeAll(instance.guardIds.toSet())
        pendingRetires.entries.removeIf { it.value.instanceId == instance.id }
        RuntimeServer.metrics.drop("instance:${instance.id}")
    }

    private fun syncRegistry(instance: ServerInstance) {
        if (registry.get(instance.id) == null) return
        registry.update(instance.id) { instance.record() }
    }

    private fun pauseAllSources(instance: ServerInstance) {
        instance.memberSources.values.forEach {
            runCatching { it.stop() }.onFailure { error ->
                logger.warn("{} {}", translation("log.runtime.source_cleanup", it.id).resolve(), error)
                RuntimeServer.metrics.increment("instance:${instance.id}", "source_cleanup_errors")
            }
        }
        runCatching { instance.mergedSource?.stop() }.onFailure { error ->
            logger.warn("{} {}", translation("log.runtime.source_cleanup", instance.mergedSource?.id).resolve(), error)
            RuntimeServer.metrics.increment("instance:${instance.id}", "source_cleanup_errors")
        }
    }

    // ── 守卫 ────────────────────────────────────────────────────────────────

    fun addGuard(spec: GuardSpec): RuntimeError? {
        val instance = instances[spec.instanceId] ?: return RuntimeError.notFound(spec.instanceId.toString())
        guards.add(if (spec.dimension == null) spec.copy(dimension = instance.dimension) else spec)?.let { return it }
        instances[spec.instanceId]?.guardIds?.add(spec.id)
        instances[spec.instanceId]?.bump()
        return null
    }

    fun removeGuard(instanceId: UUID, pattern: String): Int {
        val instance = instances[instanceId] ?: return 0
        val removed = instance.guardIds.filter { id ->
            NameGlob.matches(pattern, id.toString()) || id.toString().startsWith(pattern.removeSuffix("*"))
        }
        removed.forEach { id ->
            guards.remove(id)
            loggedGuardErrors.remove(id)
            val pending = pendingRetires.entries.filter { it.value.guardId == id }
            pending.forEach { (key, retire) ->
                if (retire.fadeApplied && retire.memberKey != null) {
                    cancelMemberFade(instance, retire.memberKey)
                }
                pendingRetires.remove(key)
            }
        }
        instance.guardIds.removeAll(removed.toSet())
        instance.bump()
        return removed.size
    }

    private fun tickGuards(dimension: ResourceId) {
        val due = guards.due(gameTime, dimension)
        for (spec in due) {
            val instance = instances[spec.instanceId] ?: run {
                guards.remove(spec.id)
                continue
            }
            if (instance.dimension != dimension) continue
            evaluateGuard(spec, null)
        }
    }

    private fun tickPendingRetires() {
        if (pendingRetires.isEmpty()) return
        // 成员消退期：正式移除前的最后 fadeTicks 内把 closing 置 1，
        // 让配方自己把粒子收小/淡出；条件在消退期内恢复时会取消并复原。
        val fading = pendingRetires.entries.filter { (_, retire) ->
            retire.memberKey != null && retire.fadeTicks > 0 && !retire.fadeApplied &&
                gameTime >= retire.dueTick - retire.fadeTicks
        }
        for ((key, retire) in fading) {
            val instance = instances[retire.instanceId] ?: continue
            startMemberFade(instance, retire.memberKey!!)
            pendingRetires[key] = retire.copy(fadeApplied = true)
        }
        val dueKeys = pendingRetires.entries.filter { it.value.dueTick <= gameTime }.map { it.key }.toList()
        for (key in dueKeys) {
            val retire = pendingRetires.remove(key) ?: continue
            val instance = instances[retire.instanceId] ?: continue
            if (retire.memberKey != null) {
                // 成员级守卫只删命中成员，守卫本身继续覆盖后续新增成员。
                removeMembers(instance.id, retire.memberKey)
            } else if (retire.policy == GuardPolicy.REMOVE) {
                stop(instance.id, remove = true)
                RuntimeServer.metrics.increment("instance:${instance.id}", "guard_removed")
            } else {
                stop(instance.id, remove = false)
                RuntimeServer.metrics.increment("instance:${instance.id}", "guard_stopped")
            }
            if (retire.memberKey == null) guards.markRetired(retire.guardId)
        }
    }

    /** 成员退休过渡：只写来源变量并进入 STOPPING，不提前删粒子。 */
    private fun startMemberFade(instance: ServerInstance, memberKey: String) {
        instance.memberSources[memberKey]?.let { handle ->
            runCatching { handle.variable(CLOSING_VARIABLE, 1.0) }.onFailure {
                logger.debug("{} {}", translation("log.runtime.closing_variable", handle.id).resolve(), it.message)
            }
        }
        instance.members.patch(
            memberKey,
            MemberPatch(state = MemberState.STOPPING, updatedAtTick = gameTime),
        )
    }

    /** 条件恢复时撤销消退，避免已经置 1 的 closing 留在来源上。 */
    private fun cancelMemberFade(instance: ServerInstance, memberKey: String) {
        instance.memberSources[memberKey]?.let { handle ->
            runCatching { handle.variable(CLOSING_VARIABLE, 0.0) }.onFailure {
                logger.debug("{} {}", translation("log.runtime.closing_variable", handle.id).resolve(), it.message)
            }
        }
        val state = if (instance.memberSources.containsKey(memberKey)) MemberState.ACTIVE else MemberState.PENDING
        instance.members.patch(
            memberKey,
            MemberPatch(state = state, updatedAtTick = gameTime),
        )
    }

    fun handleEvent(event: WorldEvent) {
        if (event.type == WorldEventType.CUSTOM) return
        // 内置事件携带存档累计 world gameTime，而调度器使用本次服务器的 tickCount。
        // 用事件发生时的服务器刻推进 grace/fade，避免重进旧存档后把调度器推到遥远的未来。
        gameTime = maxOf(gameTime, RuntimeServer.gameTime())
        for (spec in guards.matchingEvent(event)) evaluateGuard(spec, event)
        tickPendingRetires()
    }

    private fun evaluateGuard(spec: GuardSpec, event: WorldEvent?) {
        val instance = instances[spec.instanceId] ?: run {
            guards.remove(spec.id)
            return
        }
        val members = when (val target = spec.target) {
            is GuardTarget.Member -> instance.members.records().filter { NameGlob.matches(target.pattern, it.key) }
            is GuardTarget.Instance -> emptyList<MemberRecord>()
        }
        if (spec.scope == GuardScope.MEMBER) {
            // 只有条件真正引用 member_present 时才读世界，避免 cadence 1 的大量无效方块读。
            val needsPresent = spec.keepWhile?.usedInputs?.contains(RuntimeInputs.MEMBER_PRESENT) == true ||
                spec.retireWhen?.usedInputs?.contains(RuntimeInputs.MEMBER_PRESENT) == true
            for (member in members) {
                val input = guardInputs(instance, event, member, needsPresent)
                applyGuardDecision(spec, instance, member, GuardEvaluator.evaluate(spec, input))
            }
        } else {
            applyGuardDecision(spec, instance, null, GuardEvaluator.evaluate(spec, guardInputs(instance, event, null)))
        }
    }

    private fun applyGuardDecision(spec: GuardSpec, instance: ServerInstance, member: MemberRecord?, evaluation: GuardEvaluation) {
        evaluation.error?.let { error ->
            RuntimeServer.metrics.increment("instance:${instance.id}", "guard_errors")
            if (loggedGuardErrors.add(spec.id)) {
                logger.warn("{}", translation("log.runtime.guard_error", instance.id, error.detail ?: "").resolve())
            }
            if (guards.recordError(spec.id) > spec.maxErrors) guards.markRetired(spec.id)
            when (evaluation.errorPolicy) {
                GuardErrorPolicy.IGNORE -> return
                GuardErrorPolicy.STOP -> {
                    stop(instance.id, remove = false)
                    return
                }
                GuardErrorPolicy.REMOVE -> {
                    stop(instance.id, remove = true)
                    return
                }
                GuardErrorPolicy.FAIL -> {
                    failInstance(instance, error)
                    return
                }
            }
        }
        val retireKey = if (member != null) {
            UUID.nameUUIDFromBytes("${spec.id}:${member.key}".toByteArray())
        } else spec.id
        if (!evaluation.retire) {
            pendingRetires.remove(retireKey)?.let { pending ->
                if (pending.fadeApplied && pending.memberKey != null) cancelMemberFade(instance, pending.memberKey)
            }
            return
        }
        if (spec.once) guards.markRetired(spec.id)
        if (pendingRetires.containsKey(retireKey)) return
        // merged 绑定只有一份实例级来源，无法按成员单独淡出，因此忽略 fade。
        val fadeTicks = if (member != null && instance.bindMode != BindMode.MERGED) spec.fadeTicks else 0
        pendingRetires[retireKey] = PendingRetire(
            guardId = spec.id,
            instanceId = instance.id,
            scope = spec.scope,
            memberPattern = (spec.target as? GuardTarget.Member)?.pattern,
            memberKey = member?.key,
            policy = spec.policy,
            dueTick = gameTime + spec.graceTicks + fadeTicks,
            fadeTicks = fadeTicks,
        )
        if (spec.graceTicks <= 0) tickPendingRetires()
    }

    private fun guardInputs(
        instance: ServerInstance,
        event: WorldEvent?,
        member: MemberRecord?,
        needsMemberPresent: Boolean = false,
    ): Map<String, Any?> {
        val input = LinkedHashMap<String, Any?>()
        input[RuntimeInputs.OWNER_VALID] = if (instance.owner == null) 1.0 else if (RuntimeWorlds.ownerState(instance.owner!!).valid) 1.0 else 0.0
        input[RuntimeInputs.OWNER_PRESENT] = if (instance.owner != null) 1.0 else 0.0
        input[RuntimeInputs.MEMBERS] = instance.members.size.toDouble()
        input[RuntimeInputs.AGE_TICKS] = (gameTime - instance.createdGameTime).toDouble()
        input[RuntimeInputs.CREATED_TICKS] = instance.createdGameTime.toDouble()
        input[RuntimeInputs.GAME_TIME] = gameTime.toDouble()
        for ((name, value) in instance.params) input[name] = value.asNumber()
        if (member != null) {
            input[RuntimeInputs.MEMBER_X] = member.position?.x ?: 0.0
            input[RuntimeInputs.MEMBER_Y] = member.position?.y ?: 0.0
            input[RuntimeInputs.MEMBER_Z] = member.position?.z ?: 0.0
            input[RuntimeInputs.MEMBER_SAMPLES] = member.sampleCount.toDouble()
            input[RuntimeInputs.MEMBER_BOUND] = member.sampleCountBound.toDouble()
            if (needsMemberPresent) input[RuntimeInputs.MEMBER_PRESENT] = memberPresent(instance, member)
            for ((name, value) in member.params) input[name] = value
        }
        if (event != null) {
            RuntimeInputs.ofEvent(event).forEach { (name, value) -> input[name] = value }
            event.payload.forEach { (name, value) -> input[name] = value }
        }
        return input
    }

    /**
     * 方块成员的原位方块是否还存在。
     *
     * 成员位置不在已加载区块时返回 1（未知不当作消失），非方块成员返回 1；
     * 区域来源会为成员写入方块 ID 标签，用标签非空区分方块成员。
     */
    private fun memberPresent(instance: ServerInstance, member: MemberRecord): Double {
        if (member.blockId == null) return 1.0
        val position = member.position ?: return 1.0
        // 与普通世界查询共用 queries_per_tick 预算；预算耗尽时按“未知”处理。
        if (!RuntimeWorlds.consumeQuery()) return 1.0
        val level = RuntimeWorlds.level(instance.dimension) ?: return 1.0
        val blockPos = BlockPos.containing(position.x, position.y, position.z)
        if (!level.isLoaded(blockPos)) return 1.0
        return if (level.getBlockState(blockPos).isAir) 0.0 else 1.0
    }

    // ── 对账 ────────────────────────────────────────────────────────────────

    fun onLevelLoad(level: ServerLevel) {
        reconcile(level, ReconcileTrigger.LEVEL_LOAD)
    }

    fun onLevelUnload(level: ServerLevel) {
        reconcile(level, ReconcileTrigger.LEVEL_UNLOAD)
        // 后续 ServerParticleSources.discard 会销毁该维度的来源。句柄持有 ServerLevel，
        // 暂停实例若继续保存句柄，会一直保留已卸载的世界及过期的来源归属。
        val dimension = RuntimeWorlds.dimension(level)
        for (instance in instances.values) {
            if (instance.dimension != dimension) continue
            releaseMemberSources(instance, remove = true)
            releaseMerged(instance, remove = true)
        }
    }

    fun onChunkLoad(level: ServerLevel, chunk: ChunkRef) {
        reconcile(level, ReconcileTrigger.CHUNK_LOAD, chunk)
    }

    fun onChunkUnload(level: ServerLevel, chunk: ChunkRef) {
        reconcile(level, ReconcileTrigger.CHUNK_UNLOAD, chunk)
    }

    fun onServerStart(server: MinecraftServer) {
        reconcile(null, ReconcileTrigger.SERVER_START)
    }

    fun reconcile(level: ServerLevel?, trigger: ReconcileTrigger, chunk: ChunkRef? = null) {
        if (instances.isEmpty()) return
        val dimension = level?.let(RuntimeWorlds::dimension)
        val scope = ReconcileScope(trigger, dimension, chunk)
        val views = instances.values.map { instance ->
            ReconcileInstanceView(
                id = instance.id,
                dimension = instance.dimension,
                owner = instance.owner,
                state = instance.state,
                ownerPolicy = instance.ownerPolicy,
                instantiated = true,
                active = instance.active || instance.resumePending,
                replayable = RuntimeDefinitions.get(instance.definition ?: ResourceId.parse("particledrawing:missing")) != null,
            )
        }
        val actions = Reconciler.plan(views, scope, ownerStatus = { RuntimeWorlds.ownerState(it).status })
        for (action in actions) {
            val instance = action.instance?.let(instances::get) ?: continue
            when (action.kind) {
                ReconcileActionKind.PAUSE -> pauseInstance(instance)
                ReconcileActionKind.RESUME, ReconcileActionKind.RESTORE -> resumeInstance(instance)
                ReconcileActionKind.REMOVE -> stop(instance.id, remove = true)
                ReconcileActionKind.ORPHAN -> instance.lastError = RuntimeError(RuntimeErrorCode.OWNER_INVALID, instance.id.toString(), detail = action.reason)
                ReconcileActionKind.REBUILD_MEMBERS, ReconcileActionKind.SKIP -> Unit
            }
        }
    }

    private fun pauseInstance(instance: ServerInstance) {
        if (!instance.active && !instance.resumePending) return
        pauseAllSources(instance)
        instance.active = false
        instance.resumePending = false
        instance.frozen = false
        instance.lodTracker?.reset()
        instance.bump()
        RuntimeServer.metrics.increment("instance:${instance.id}", "pauses")
    }

    private fun resumeInstance(instance: ServerInstance) {
        if (instance.active) return
        val level = RuntimeWorlds.level(instance.dimension) ?: return
        if (instance.bindMode == BindMode.NONE) {
            instance.active = true
            instance.resumePending = false
            instance.bump()
            RuntimeServer.metrics.increment("instance:${instance.id}", "resumes")
            return
        }
        val recipe = instance.boundRecipe ?: instance.definition?.let { RuntimeDefinitions.recipeFor(level, it) }
        if (recipe == null) {
            failInstance(instance, RuntimeError(RuntimeErrorCode.DEPENDENCY_MISSING, instance.definition?.toString(), detail = "recipe"))
            return
        }
        if (instance.frozen) return
        instance.boundRecipe = recipe
        releaseMemberSources(instance, remove = true)
        releaseMerged(instance, remove = true)
        val bound = runCatching { bindInstance(instance, level, recipe, instance.sampling.bindLimit) }
            .onFailure {
                failInstance(instance, RuntimeError.internal(it.message ?: it.javaClass.simpleName))
                return
            }.getOrThrow()
        if (bound.first == 0 && !instance.members.isEmpty) {
            instance.resumePending = true
            return
        }
        instance.resumePending = false
        instance.active = true
        instance.lastError = null
        instance.bump()
        RuntimeServer.metrics.increment("instance:${instance.id}", "resumes")
    }

    // ── 可见性（CP-19） ─────────────────────────────────────────────────────

    /** 供 ServerParticleSources 在向玩家同步来源前调用；未知来源默认可发。 */
    fun allowSourceSync(sourceId: UUID, player: ServerPlayer): Boolean {
        val instanceId = sourceOwners[sourceId] ?: return true
        val instance = instances[instanceId] ?: return true
        val level = player.level() as? ServerLevel ?: return true
        val viewer = VisibilityPolicy.Viewer(
            player.uuid,
            RuntimeWorlds.dimension(level),
            player.position().toCore(),
            player.team?.name,
        )
        val position = instance.anchorFrame?.origin ?: instance.owner?.let(RuntimeWorlds::ownerPosition)
        return VisibilityPolicy.allows(instance.visibility, viewer, instance.dimension, position)
    }

    fun setVisibility(instanceId: UUID, policy: VisibilityPolicy): RuntimeError? {
        val instance = instances[instanceId] ?: return RuntimeError.notFound(instanceId.toString())
        instance.visibility = policy
        instance.bump()
        return null
    }

    fun setScope(instanceId: UUID, scope: RuntimeScope): RuntimeError? {
        val instance = instances[instanceId] ?: return RuntimeError.notFound(instanceId.toString())
        instance.scope = scope
        instance.bump()
        return null
    }

    fun setLodPolicy(instanceId: UUID, policy: LodPolicy?): RuntimeError? {
        val instance = instances[instanceId] ?: return RuntimeError.notFound(instanceId.toString())
        instance.lodPolicy = policy
        instance.lodTracker = policy?.let(::LodTracker)
        instance.culled = false
        if (instance.frozen) unfreeze(instance)
        instance.bump()
        return null
    }

    fun setPriority(instanceId: UUID, priority: Int): RuntimeError? {
        val instance = instances[instanceId] ?: return RuntimeError.notFound(instanceId.toString())
        instance.priority = priority
        instance.bump()
        return null
    }

    fun setOwner(instanceId: UUID, owner: OwnerRef?, policy: OwnerPolicy): RuntimeError? {
        val instance = instances[instanceId] ?: return RuntimeError.notFound(instanceId.toString())
        instance.owner = owner
        instance.ownerPolicy = policy
        instance.bump()
        return null
    }

    // ── 持久化（CP-10） ─────────────────────────────────────────────────────

    fun snapshots(): List<InstanceSnapshot> = instances.values.filter { !it.state.terminal }.map(::snapshotOf)

    fun snapshotOf(instance: ServerInstance): InstanceSnapshot = InstanceSnapshot(
        id = instance.id,
        name = instance.name,
        definition = instance.definition,
        owner = instance.owner,
        anchor = instance.anchor,
        dimension = instance.dimension,
        scope = instance.scope,
        mode = instance.mode,
        state = instance.state,
        seed = instance.seed,
        createdTick = instance.createdTick,
        createdGameTime = instance.createdGameTime,
        startTick = instance.createdGameTime,
        tags = instance.tags,
        params = instance.params,
        priority = instance.priority,
        ownerPolicy = instance.ownerPolicy,
        bindMode = instance.bindMode,
        sampling = instance.sampling,
        visibility = instance.visibility,
        lodPolicy = instance.lodPolicy,
        members = instance.members.records().map { member ->
            MemberSnapshot(
                key = member.key,
                params = member.params,
                tags = member.tags,
                seed = member.seed,
                state = member.state.name,
                sampleCount = member.sampleCount,
                sampleCountBound = member.sampleCountBound,
                position = member.position,
                frame = member.frame,
                blockId = member.blockId,
                binding = null,
            )
        },
        lastError = instance.lastError,
    )

    fun saveNow(server: MinecraftServer) = saveSnapshots(server)

    fun loadSnapshots(server: MinecraftServer): RuntimeError? {
        val path = snapshotFile(server)
        if (!path.exists()) return null
        val snapshots = try {
            RuntimeJson.decodeSnapshots(path.readText())
        } catch (error: Exception) {
            logger.error("{} {}", translation("log.runtime.snapshot_read", path).resolve(), error)
            return RuntimeError.invalid(path.toString(), error.message)
        }
        var added = 0
        var skipped = 0
        for (snapshot in snapshots) {
            if (addSnapshot(snapshot)) added++ else skipped++
        }
        if (skipped > 0) {
            logger.warn("{}", translation("log.runtime.snapshot_skipped", skipped).resolve())
        }
        if (added > 0) {
            markDirty()
            for (level in server?.allLevels ?: emptyList()) onLevelLoad(level)
        }
        return null
    }

    /** 从显式快照恢复（命令 `snapshot restore` 用）；返回新增实例数。 */
    fun restoreFromSnapshots(snapshots: List<InstanceSnapshot>): Int {
        var added = 0
        for (snapshot in snapshots) {
            if (addSnapshot(snapshot)) added++
        }
        if (added > 0) {
            markDirty()
            // 显式恢复后立刻对已加载维度做一次恢复对账，不必等下一次区块事件。
            for (level in server?.allLevels ?: emptyList()) onLevelLoad(level)
        }
        return added
    }

    private fun addSnapshot(snapshot: InstanceSnapshot): Boolean {
        if (instances.containsKey(snapshot.id)) return false
        if (snapshot.state.terminal) return false
        if (registry.capacityFull()) return false
        val instance = ServerInstance(
            id = snapshot.id,
            name = snapshot.name,
            definition = snapshot.definition,
            owner = snapshot.owner,
            anchor = snapshot.anchor,
            dimension = snapshot.dimension,
            mode = snapshot.mode,
            bindMode = snapshot.bindMode,
            seed = snapshot.seed,
            priority = snapshot.priority,
            ownerPolicy = snapshot.ownerPolicy,
            tags = snapshot.tags,
            params = snapshot.params,
            scope = snapshot.scope,
            visibility = snapshot.visibility,
            lodPolicy = snapshot.lodPolicy,
            sampling = snapshot.sampling,
            state = snapshot.state,
            active = false,
            frozen = false,
            culled = false,
            anchorFrame = null,
            createdTick = snapshot.createdTick,
            createdGameTime = snapshot.createdGameTime,
            lastError = snapshot.lastError,
            generation = 1,
        )
        for (member in snapshot.toMemberRecords()) {
            instance.members.add(member.copy(state = MemberState.PENDING, binding = null))
        }
        registry.insert(instance.record())?.let { return false }
        instances[snapshot.id] = instance
        return true
    }

    private fun saveSnapshots(server: MinecraftServer): Boolean {
        if (!dirty) return true
        val path = snapshotFile(server)
        try {
            Files.createDirectories(path.parent)
            val temporary = path.resolveSibling(path.fileName.toString() + ".tmp")
            Files.writeString(temporary, RuntimeJson.encodeSnapshots(snapshots()))
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
            dirty = false
            return true
        } catch (error: Exception) {
            logger.error("{} {}", translation("log.runtime.snapshot_write", path).resolve(), error)
            return false
        }
    }

    private fun snapshotFile(server: MinecraftServer): Path =
        server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("particledrawing").resolve("instances.json")

    fun markDirty() {
        dirty = true
    }

    fun clear() {
        server = null
        for (instance in instances.values) pauseAllSources(instance)
        instances.clear()
        registry.clear()
        sourceOwners.clear()
        guards.clear()
        pendingRetires.clear()
        loggedGuardErrors.clear()
        dirty = false
    }

    fun shutdown(server: MinecraftServer) {
        saveSnapshots(server)
    }

    private fun freeSourceCapacity(): Int = ServerParticleSources.availableSlots()

    private const val SAVE_INTERVAL = 600
}
