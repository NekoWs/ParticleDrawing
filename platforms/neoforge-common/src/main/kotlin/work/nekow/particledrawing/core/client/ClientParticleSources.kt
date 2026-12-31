package work.nekow.particledrawing.core.client

import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.animation.recipe.RecipeChildren
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RegionOwner
import work.nekow.particledrawing.animation.recipe.RegionPulse
import work.nekow.particledrawing.animation.recipe.RegionStore
import work.nekow.particledrawing.animation.recipe.requireSupported
import work.nekow.particledrawing.api.LocalParticleWorld
import work.nekow.particledrawing.api.RegionEndpoint
import work.nekow.particledrawing.api.RegionField
import work.nekow.particledrawing.api.RegionKick
import work.nekow.particledrawing.api.RegionPose
import work.nekow.particledrawing.api.RegionSpace
import work.nekow.particledrawing.api.RegionStats
import work.nekow.particledrawing.api.RegionSupport
import work.nekow.particledrawing.api.RegionTracker
import work.nekow.particledrawing.core.network.ParticleRegionPayload
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.api.ParticleRecipeMode
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.api.SubEmit
import work.nekow.particledrawing.core.network.ParticleRecipeImpulsePayload
import work.nekow.particledrawing.core.network.ParticleRecipePayload
import work.nekow.particledrawing.core.network.RecipeOperation
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.localizedError
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import work.nekow.particledrawing.platform.PlatformCompat
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.perf.ParticlePerf
import work.nekow.particledrawing.render.ParticleOutput
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID

/** 声明式采样器的客户端桥接；所有积分按游戏刻推进，暂停时不推进。 */
internal object ClientParticleSources {
    private enum class Suspension { ACTIVE, RESET, PRESERVED }

    private class Member(
        val particle: RecipeRuntime.Particle,
        val binding: ClientParticleEngine.RecipeBinding, var x: Double, var y: Double, var z: Double,
        var r: Float, var g: Float, var b: Float, var a: Float, var scale: Float,
        var glow: Boolean, var light: Int,
    ) {
        val id: UUID get() = binding.particle.id()
        // 帧内速度、尾迹和寿命曲线仍由原同步路径采样。
        val needsAppearanceSync = binding.visual.renderOptions.active || binding.particle.hasAppearanceCurve()
        var settled = false
    }
    private class Entry(val id: UUID, var runtime: RecipeRuntime, var anchor: RecipeAnchor, val instanced: Boolean,
        val local: Boolean = false, val burst: Boolean = false, val mode: ParticleRecipeMode = ParticleRecipeMode.STANDARD) {
        // 配方稳定移除旧成员、在末尾追加出生粒子，桥接按相同顺序保留存活项。
        val members = arrayListOf<Member>()
        val strandMembers = hashMapOf<Long, BridgeParticle>()
        var strandLayoutDirty = true
        var strandLength = 0
        var pairedStrands = false
        val children = RecipeChildren(ClientParticleWorld.forOrigin(local))
        val childViews = linkedMapOf<RecipeRuntime, Entry>()
        val childOrder = arrayListOf<Entry>()
        var suspension = Suspension.ACTIVE
        var warnedCurveLimit = false
        var replacement: Replacement? = null
        var firstTickImpulses: MutableList<RegionPulse>? = null
        var attemptedFirstTick = false
        var instances: RecipeInstances? = null
        var instancesChecked = false
        var route = if (instanced) RouteCause.DIRECT else RouteCause.STANDARD
        var nextOperation: RouteAction? = null
        var mayHaveOverRibbon = false

        fun particleIds(): List<UUID> = members.map { it.id } + childViews.values.flatMap(Entry::particleIds)
    }
    private class Replacement(val targets: List<UUID>, val predicate: String) {
        var spawnEpoch: Long? = null
    }
    private val sources = linkedMapOf<UUID, Entry>()
    // 本地与共享作用分别计费。即使两端碰巧使用同一个绑定 ID 也不会互相控制。
    private fun store(local: Boolean) = RegionStore(if (local) RegionOwner.LOCAL else RegionOwner.REPLICA,
        { id -> sources[id]?.takeIf { it.local == local }?.runtime?.recipe },
        { id -> sources[id]?.takeIf { it.local == local }?.runtime })
    private val localFields = store(true)
    private val sharedFields = store(false)
    private fun fields(entry: Entry) = if (entry.local) localFields else sharedFields
    private val sourceOrder = arrayListOf<Entry>()
    private var localCount = 0
    private val translucentRibbons = hashSetOf<UUID>()

    fun hasTranslucentRibbon(): Boolean = translucentRibbons.isNotEmpty()

    private fun trackRibbon(entry: Entry) {
        val recipe = entry.runtime.recipe
        if (recipe.strandSamples == 0 || entry.id in translucentRibbons) return
        val visual = recipe.visual
        if (!visual.additive) entry.mayHaveOverRibbon = true
        if (!entry.mayHaveOverRibbon) return
        val seeds = recipe.seeds
        // Known opaque ribbons write depth before instances. Potentially translucent ribbons
        // need to interleave their quads with other transparent particles in camera order.
        // Keep the flag until the source ends, since a recipe update may leave older members alive.
        if (visual.texture != null || visual.softFade > 0.0 || visual.sceneMaterial.depthFade > 0f ||
            visual.sceneMaterial.distortion > 0f || recipe.lifeCurve != null ||
            alphaOutput(recipe.birth) || alphaOutput(recipe.motion) || alphaOutput(recipe.phases?.frame.orEmpty()) ||
            (seeds !is ProceduralSamples || seeds is ProceduralSamples.Curve) && seeds.any { it.color.a < 1f }
        ) translucentRibbons.add(entry.id)
    }

    private fun alphaOutput(outputs: Map<String, String>): Boolean = "color.a" in outputs || "color" in outputs

    private fun trackRibbonEdit(entry: Entry, outputs: Map<String, String>) {
        val recipe = entry.runtime.recipe
        if (entry.mayHaveOverRibbon && recipe.strandSamples != 0 && alphaOutput(outputs)) {
            translucentRibbons.add(entry.id)
        }
    }
    private val logger = org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing")

    fun handle(p: ParticleRecipePayload) {
        if (p.id.version() == LOCAL_ID_VERSION) return
        try {
            when (p.operation) {
                RecipeOperation.START, RecipeOperation.START_REPLACING -> {
                    remove(p.id)
                    ClientGpuParticles.remove(p.id)
                    val recipe = requireNotNull(p.recipe)
                    val anchor = requireNotNull(p.anchor)
                    val replacing = p.operation == RecipeOperation.START_REPLACING
                    if (replacing) {
                        requireLocalized(!p.burst && p.mode == ParticleRecipeMode.INSTANCED) {
                            translation("error.command.v2.replace_launch")
                        }
                        ParticleRecipeExecution.validateReplacement(recipe, anchor)
                    }
                    // 调试旧管线时以 CPU 启动 GPU 配方。CPU 实例在渲染阶段按帧选择管线。
                    val legacy = ShaderCompat.legacyPipelines()
                    if (p.mode == ParticleRecipeMode.GPU && !legacy) {
                        recipe.validate()
                        ClientGpuParticles.start(p.id, recipe, anchor)
                    } else {
                        // RecipeRuntime 构造时就会编译并校验所有公式，不再额外创建一套解释器。
                        recipe.validateParameters()
                        val runtime = ParticlePerf.measure(ParticlePerf.RECIPE_INIT) { RecipeRuntime(recipe, p.burst, world = ClientParticleWorld.forOrigin(false)) }
                        runtime.startCurveAt(p.curveElapsed)
                        sources[p.id] = Entry(p.id, runtime, anchor, p.mode == ParticleRecipeMode.INSTANCED, mode = p.mode).also {
                            if (replacing) it.replacement = Replacement(p.replacementTargets, p.predicate)
                            trackRibbon(it)
                            sourceOrder.add(it)
                        }
                    }
                }
                RecipeOperation.UPDATE -> sources[p.id]?.let {
                    val recipe = requireNotNull(p.recipe)
                    sharedFields.validateUpdate(it.id, recipe)
                    it.runtime.update(recipe)
                    checkUpdatedRecipe(it)
                    trackRibbon(it)
                }
                RecipeOperation.ANCHOR -> sources[p.id]?.let { setAnchor(it, requireNotNull(p.anchor)) }
                RecipeOperation.VARIABLE -> sources[p.id]?.runtime?.let {
                    if (!it.rebindVariables(p.variables)) it.update(it.recipe.copy(variables = it.recipe.variables + p.variables))
                }
                RecipeOperation.STOP -> {
                    ClientGpuParticles.stop(p.id)
                    sources[p.id]?.let {
                        if (it.suspension != Suspension.ACTIVE) remove(p.id) else it.runtime.emitting = false
                    }
                }
                RecipeOperation.REMOVE -> {
                    remove(p.id)
                    ClientSyncedRecipes.remove(p.id)
                    ClientGpuParticles.remove(p.id)
                }
                RecipeOperation.EDIT -> sources[p.id]?.let { edit(it, p.predicate, p.changes, p.deleteSelected) }
                RecipeOperation.MOTION -> sources[p.id]?.let { setMotion(it, p.predicate, p.changes) }
                RecipeOperation.RESET_MOTION -> sources[p.id]?.let { setMotion(it, p.predicate, null) }
            }
        } catch (e: RuntimeException) { remove(p.id); error(p.id, e) }
    }

    fun impulse(payload: ParticleRecipeImpulsePayload) {
        deliver(sharedEntries(payload.targets), RegionSpace.LOCAL, null, payload.impulse.asKick())
    }

    private fun sharedEntries(ids: List<UUID>) = ids.distinct().mapNotNull { id ->
        sources[id]?.takeUnless { it.local || it.mode == ParticleRecipeMode.GPU }
    }

    fun region(payload: ParticleRegionPayload) {
        try {
            when (payload) {
                is ParticleRegionPayload.Once -> {
                    val entries = sharedEntries(payload.targets)
                    if (entries.isEmpty()) return
                    sharedFields.support(entries.map { it.id }, null, payload.predicate).requireSupported()
                    deliver(entries, payload.space, payload.predicate, payload.kick)
                }
                is ParticleRegionPayload.Attach -> {
                    val ids = sharedEntries(payload.targets).map { it.id }
                    if (ids.isNotEmpty()) sharedFields.bind(ids, payload.space, payload.predicate, payload.field,
                        payload.pose, id = payload.id, paused = payload.paused, age = payload.age)
                }
                is ParticleRegionPayload.Move -> sharedFields.find(payload.id)?.apply {
                    move(payload.pose)
                    setPaused(payload.paused)
                }
                is ParticleRegionPayload.Update -> sharedFields.find(payload.id)?.update(payload.field)
                is ParticleRegionPayload.Close -> sharedFields.find(payload.id)?.close()
                is ParticleRegionPayload.Detach -> sharedFields.detach(payload.source)
            }
        } catch (error: RuntimeException) {
            logger.error(translation("error.region.packet").resolve(), error)
        }
    }

    private fun deliver(entries: List<Entry>, space: RegionSpace, predicate: String?, kick: RegionKick): RegionStats {
        if (entries.isEmpty()) return RegionStats.EMPTY
        val start = System.nanoTime()
        // 先求出全部已有选区，不能先改变 A 的速度再因 B 的谓词失败而中断。
        val selections = predicate?.let { text ->
            entries.map { if (it.attemptedFirstTick) it.runtime.regionIndices(text) else null }
        }
        val pulse = RegionPulse(space, predicate, kick)
        var candidates = 0L
        var hits = 0L
        for ((i, entry) in entries.withIndex()) {
            if (entry.attemptedFirstTick) {
                val selected = selections?.get(i)
                candidates += selected?.size ?: entry.runtime.particleCount
                hits += pulse.apply(entry.runtime, selected)
            } else {
                (entry.firstTickImpulses ?: arrayListOf<RegionPulse>().also { entry.firstTickImpulses = it }).add(pulse)
            }
        }
        return RegionStats(candidates, hits, 0, System.nanoTime() - start)
    }

    private fun isLocal(id: UUID) = sources[id]?.local == true || ClientGpuParticles.isLocal(id)

    fun activeLocal(id: UUID): Boolean = isLocal(id)

    fun emittingLocal(id: UUID): Boolean = sources[id]?.let { it.local && !it.burst && it.runtime.emitting } == true

    private fun mutableLocal(id: UUID): Entry {
        requireLocalized(!ClientGpuParticles.isLocal(id)) { translation("error.recipe.gpu_immutable") }
        val entry = sources[id]
        requireLocalized(entry?.local == true) { translation("error.recipe.ended") }
        val result = requireNotNull(entry)
        requireLocalized(result.mode != ParticleRecipeMode.GPU) { translation("error.recipe.gpu_immutable") }
        return result
    }

    fun validateLocalBatch(size: Int) {
        requireLocalized(size <= MAX_LOCAL_SOURCES - localCount - ClientGpuParticles.localCount()) {
            translation("error.recipe.active_limit", MAX_LOCAL_SOURCES)
        }
    }

    fun prepareLocal(recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean, mode: ParticleRecipeMode,
                     targets: List<UUID> = emptyList(), predicate: String? = null): () -> UUID {
        recipe.validate()
        return prepareValidatedLocal(recipe, anchor, burst, mode, targets, predicate)
    }

    internal fun prepareValidatedLocal(
        recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean, mode: ParticleRecipeMode,
        targets: List<UUID> = emptyList(), predicate: String? = null,
    ): () -> UUID {
        ParticleRecipeExecution.validateStart(recipe, anchor, burst, mode)
        if (predicate != null) {
            requireLocalized(!burst && mode == ParticleRecipeMode.INSTANCED) { translation("error.command.v2.replace_launch") }
            ParticleRecipeExecution.validateReplacement(recipe, anchor)
            val selector = RecipeExpressions.SelectorCheck(predicate)
            targets.forEach { selector.validateFor(mutableLocal(it).runtime.recipe) }
        }
        val frozen = freezeRecipe(recipe)
        return {
            validateLocalBatch(1)
            val random = UUID.randomUUID()
            val id = UUID((random.mostSignificantBits and -0xf001L) or (LOCAL_ID_VERSION.toLong() shl 12), random.leastSignificantBits)
            if (mode == ParticleRecipeMode.GPU && !ShaderCompat.legacyPipelines()) {
                ClientGpuParticles.start(id, frozen, anchor, local = true)
            } else {
                val runtime = ParticlePerf.measure(ParticlePerf.RECIPE_INIT) {
                    RecipeRuntime(frozen, burst, world = ClientParticleWorld.forOrigin(true))
                }
                sources[id] = Entry(id, runtime, anchor, mode == ParticleRecipeMode.INSTANCED, true, burst, mode).also {
                    if (predicate != null) it.replacement = Replacement(targets, predicate)
                    trackRibbon(it)
                    sourceOrder.add(it)
                    localCount++
                }
            }
            id
        }
    }

    fun updateLocal(id: UUID, recipe: ParticleRecipe) {
        val entry = mutableLocal(id)
        val frozen = freezeRecipe(recipe)
        frozen.validate()
        ParticleRecipeExecution.validate(frozen, entry.anchor, entry.burst, entry.mode)
        if (entry.replacement != null) ParticleRecipeExecution.validateReplacement(frozen, entry.anchor)
        localFields.validateUpdate(id, frozen)
        entry.runtime.update(frozen)
        checkUpdatedRecipe(entry)
        trackRibbon(entry)
    }

    private fun checkUpdatedRecipe(entry: Entry) {
        if (entry.instances == null) return
        RecipeInstances.restriction(entry.runtime, entry.anchor)?.let { bridge(entry, it, RouteAction.UPDATE) }
        if (ParticleRoutes.session != null) entry.nextOperation = RouteAction.UPDATE
    }

    fun anchorLocal(id: UUID, anchor: RecipeAnchor) {
        val entry = mutableLocal(id)
        ParticleRecipeExecution.validate(entry.runtime.recipe, anchor, entry.burst, entry.mode)
        if (entry.replacement != null) ParticleRecipeExecution.validateReplacement(entry.runtime.recipe, anchor)
        setAnchor(entry, anchor)
    }

    private fun setAnchor(entry: Entry, anchor: RecipeAnchor) {
        if (entry.anchor == anchor) return
        bridge(entry, RouteCause.ANCHOR, RouteAction.ANCHOR)
        entry.anchor = anchor
    }

    fun variableLocal(id: UUID, name: String, value: Double) {
        val entry = mutableLocal(id)
        if (!entry.runtime.rebindVariables(mapOf(name to value))) {
            updateLocal(id, entry.runtime.recipe.copy(variables = entry.runtime.recipe.variables + (name to value)))
        }
    }

    fun editLocal(id: UUID, predicate: String, changes: Map<String, String>, delete: Boolean) =
        edit(mutableLocal(id), predicate, changes, delete)

    fun motionLocal(id: UUID, predicate: String, motion: Map<String, String>?) =
        setMotion(mutableLocal(id), predicate, motion)

    /** 逐刻检查实际输出，只为需要透明混合或光照计算的成员建立桥接。 */
    private fun supportsEdit(changes: Map<String, String>) = changes.keys.all {
        when (it.substringBefore('.')) {
            "pos", "velocity", "acceleration", "color" -> true
            else -> it == "scale" || it == "light" || it == "glow"
        }
    }

    private fun edit(entry: Entry, predicate: String, changes: Map<String, String>, delete: Boolean) {
        val apply = entry.runtime.prepareEdit(predicate, changes, delete) {
            if (entry.instances != null && !delete && !supportsEdit(changes)) {
                bridge(entry, RouteCause.APPEARANCE, RouteAction.EDIT)
            }
        }
        // 出生前没有实例批，空编辑也不应进入逐颗同步。
        if (apply() == 0 && entry.runtime.removedParticles.isEmpty()) return
        ParticleInstanceDraws.invalidate()
        trackRibbonEdit(entry, changes)
        if (entry.suspension == Suspension.PRESERVED) {
            ClientParticleEngine.instance()?.let { removeDead(it, entry, keepTrails = false) }
        } else sync(entry, emitChildren = false, action = if (delete) RouteAction.REMOVE else RouteAction.EDIT)
    }

    private fun setMotion(entry: Entry, predicate: String, motion: Map<String, String>?) {
        val changed = entry.runtime.motionWhere(predicate, motion)
        if (changed > 0) {
            val action = if (motion == null) RouteAction.RESET else RouteAction.MOTION
            if (entry.instances != null) {
                if (!entry.runtime.independentMotion) bridge(entry, RouteCause.DEPENDENCY, action)
                else if (!supportsEdit(motion.orEmpty())) bridge(entry, RouteCause.APPEARANCE, action)
            }
            if (ParticleRoutes.session != null) {
                entry.nextOperation = action
                observe(entry, action)
            }
        }
        trackRibbonEdit(entry, motion.orEmpty())
    }

    fun endpoint(level: net.minecraft.world.level.Level, targets: List<UUID>) = object : RegionEndpoint {
        override fun support(field: RegionField?, predicate: String?): RegionSupport {
            LocalParticleWorld.requireCurrent(level)
            for (id in targets) {
                val e = sources[id]
                if (ClientGpuParticles.isLocal(id) || e?.mode == ParticleRecipeMode.GPU) return RegionSupport.GPU
                if (e?.local != true) return RegionSupport.ENDED
            }
            return localFields.support(targets, field, predicate)
        }

        override fun once(space: RegionSpace, predicate: String?, kick: RegionKick): RegionStats {
            LocalParticleWorld.requireCurrent(level)
            val entries = targets.map(::mutableLocal)
            if (predicate != null && targets.isNotEmpty()) localFields.support(targets, null, predicate).requireSupported()
            return deliver(entries, space, predicate, kick)
        }

        override fun bind(
            space: RegionSpace, predicate: String?, field: RegionField, pose: RegionPose, tracker: RegionTracker?,
        ): RegionStore.Link {
            LocalParticleWorld.requireCurrent(level)
            targets.forEach(::mutableLocal)
            return localFields.bind(targets, space, predicate, field, pose, tracker)
        }
    }

    fun stopLocal(id: UUID, delete: Boolean) {
        if (id.version() != LOCAL_ID_VERSION) return
        if (delete) {
            remove(id)
            ClientGpuParticles.remove(id)
        } else {
            ClientGpuParticles.stop(id)
            sources[id]?.let {
                if (it.suspension != Suspension.ACTIVE) remove(id) else it.runtime.emitting = false
            }
        }
    }

    internal fun freezeRecipe(recipe: ParticleRecipe): ParticleRecipe = recipe.copy(
        seeds = if (recipe.seeds is ProceduralSamples) recipe.seeds else recipe.seeds.toList(),
        visual = recipe.visual.copy(),
        variables = LinkedHashMap(recipe.variables), state = LinkedHashMap(recipe.state), lets = LinkedHashMap(recipe.lets),
        birth = LinkedHashMap(recipe.birth), motion = LinkedHashMap(recipe.motion), emitterUpdate = LinkedHashMap(recipe.emitterUpdate),
        probes = recipe.probes.toList(), emissions = recipe.emissions.map { it.copy(child = freezeRecipe(it.child)) },
        phases = recipe.phases?.let {
            it.copy(initLets = LinkedHashMap(it.initLets), tickLets = LinkedHashMap(it.tickLets),
                frameLets = LinkedHashMap(it.frameLets), frame = LinkedHashMap(it.frame))
        }
    )

    private fun regionFailure(id: UUID, error: RuntimeException) {
        logger.error(translation("log.region.failure", id).resolve(), error)
    }

    fun tick() {
        localFields.advance(::regionFailure)
        sharedFields.advance(::regionFailure)
        var childBudget = CHILD_ATTEMPTS_PER_TICK
        var camera: CoreVec3? = null
        for ((id, e) in sources.toList()) {
            val impulses = e.firstTickImpulses
            e.firstTickImpulses = null
            e.attemptedFirstTick = true
            try {
                val spawnEpoch = e.replacement?.spawnEpoch
                // ParticleEngine.add queues the bridges until the next vanilla particle tick.
                if (spawnEpoch != null && requireReplacementEngine().bridgeAdmissionEpoch == spawnEpoch) continue
                if (e.runtime.curveExpired) {
                    remove(id)
                    continue
                }
                val anchor = resolveRecipeAnchor(e.anchor)
                val range = e.runtime.recipe.simulationRange
                if (range > 0.0) {
                    val observer = camera ?: PlatformCompat.cameraPosition(Minecraft.getInstance()).toCore().also { camera = it }
                    if (RecipeRuntime.outsideSimulationRange(range, anchor?.origin, observer, e.suspension != Suspension.ACTIVE)) {
                        if (!e.runtime.emitting) remove(id)
                        else if (e.runtime.recipe.preserveSimulation) {
                            if (e.suspension == Suspension.ACTIVE) {
                                setPresentationSuspended(e, true)
                                e.suspension = Suspension.PRESERVED
                            }
                        } else if (e.suspension != Suspension.RESET) resetOutsideRange(e)
                        e.runtime.advanceSuspendedCurve()
                        continue
                    }
                }
                if (e.suspension == Suspension.PRESERVED) {
                    e.runtime.resumeSimulation()
                    setPresentationSuspended(e, false)
                }
                e.suspension = Suspension.ACTIVE
                val fields = fields(e)
                val batch = fields.prepare(id, e.runtime.regions)
                e.runtime.regions = batch
                val start = if (batch != null) System.nanoTime() else 0L
                ParticlePerf.measure(ParticlePerf.CORE_TICK) {
                    val recipe = e.runtime.recipe
                    val solid = recipe.collision == RecipeCollision.SOLID && recipe.collisionHalfSize > 0.0 &&
                        recipe.collisionHalfSize <= 1.0 && e.runtime.particleCount > 1
                    if (solid || (e.runtime.mayReadEntities && recipe.entityQuery.radius >= 1.0)) {
                        ClientParticleWorld.forOrigin(e.local).withWorldQueries { e.runtime.tickInFrame(anchor, orbitOut = orbitOut) }
                    } else e.runtime.tickInFrame(anchor, orbitOut = orbitOut)
                }
                if (batch != null) fields.record(id, batch, System.nanoTime() - start)
                if (e.runtime.curveLimited && !e.warnedCurveLimit) {
                    logger.warn("{}", translation("log.recipe.curve_limited", id).resolve())
                    e.warnedCurveLimit = true
                }
                val replacement = e.replacement
                if (replacement != null && e.runtime.particleCount != e.runtime.recipe.seeds.size) {
                    localizedError(translation("error.command.v2.replace_births"))
                }
                ParticlePerf.measure(ParticlePerf.BRIDGE_SYNC) { sync(e) }
                // 首刻冲击只改速度，先按出生位置建立实例批，再在下一次积分前施加。
                impulses?.forEach { it.apply(e.runtime) }
                if (replacement != null) {
                    val engine = requireReplacementEngine()
                    if (spawnEpoch == null) replacement.spawnEpoch = engine.bridgeAdmissionEpoch
                    else {
                        completeReplacement(engine, e, replacement)
                        e.replacement = null
                    }
                }
                childBudget -= e.children.tick(e.runtime.events, childBudget)
                for (child in e.children.active) sync(e.childViews.getOrPut(child) { Entry(e.id, child, e.anchor, e.instanced, e.local) }, allowCapacityDrop = true)
                e.children.prune()
                e.childViews.keys.retainAll(e.children.active)
                e.childOrder.clear()
                for (child in e.childViews.values) e.childOrder.add(child)
                if (e.runtime.finished && e.children.active.isEmpty()) {
                    fields.detach(id)
                    sources.remove(id)
                    ParticleRoutes.session?.release(id, ClientParticleEngine.tickSequence())
                    if (e.local) localCount--
                    sourceOrder.remove(e)
                    translucentRibbons.remove(id)
                }
            } catch (ex: RuntimeException) { remove(id); error(id, ex) }
        }
        localFields.finishTick()
    }

    private fun requireReplacementEngine() =
        ClientParticleEngine.instance() ?: localizedError(translation("error.command.v2.replace_births"))

    private fun completeReplacement(engine: ClientParticleEngine, entry: Entry, replacement: Replacement) {
        if (entry.members.size != entry.runtime.recipe.seeds.size ||
            entry.members.any { it.binding.bridge?.isAlive != true }) {
            localizedError(translation("error.command.v2.replace_births"))
        }
        val removals = replacement.targets.mapNotNull { id ->
            val target = sources[id] ?: return@mapNotNull null
            if (target.local != entry.local) return@mapNotNull null
            target to target.runtime.prepareEdit(replacement.predicate, emptyMap(), remove = true)
        }
        if (removals.isNotEmpty()) ParticleInstanceDraws.invalidate()
        for ((target, remove) in removals) {
            if (remove() == 0) continue
            if (target.instances != null) sync(target, emitChildren = false, action = RouteAction.REPLACE)
            else {
                removeDead(engine, target, keepTrails = false)
                linkStrands(target)
            }
        }
    }

    /** Only block-authored frame outputs run here; simulation and birth state are never advanced by rendering. */
    fun frameTick(engine: ClientParticleEngine, partialTick: Float) {
        var failed: MutableList<UUID>? = null
        for (index in sourceOrder.indices) {
            val entry = sourceOrder[index]
            try {
                present(engine, entry, partialTick)
                val children = entry.childOrder
                for (childIndex in children.indices) present(engine, children[childIndex], partialTick)
            } catch (failure: RuntimeException) {
                (failed ?: arrayListOf<UUID>().also { failed = it }).add(entry.id)
                error(entry.id, failure)
            }
        }
        failed?.forEach(::remove)
    }

    private fun present(engine: ClientParticleEngine, entry: Entry, partialTick: Float) {
        val runtime = entry.runtime
        if (runtime.recipe.phases?.frame.isNullOrEmpty() || entry.suspension != Suspension.ACTIVE ||
            (runtime.recipe.follow && runtime.frame == null)) return
        val members = entry.members
        for (index in members.indices) {
            val member = members[index]
            val particle = member.particle
            if (!particle.alive) continue
            val out = frameOut
            runtime.frameValuesInto(particle, partialTick, out)
            runtime.frameOf(particle).positionInto(out[Reg.X], out[Reg.Y], out[Reg.Z], posOut)
            engine.applyRecipeFrame(member.binding, posOut[0], posOut[1], posOut[2],
                out[Reg.R].toFloat(), out[Reg.G].toFloat(), out[Reg.B].toFloat(), out[Reg.A].toFloat(),
                out[Reg.SC].toFloat(), member.glow, member.light, direct = true)
        }
    }

    private val posOut = DoubleArray(3)
    private val frameOut = DoubleArray(Reg.SC + 1)
    private val birthIds by lazy(LazyThreadSafetyMode.NONE) { RecipeParticleIds() }

    /** Client-side IDs use the same UUID version and variant as UUID.randomUUID(). */
    private class RecipeParticleIds {
        private val random = SecureRandom()
        private val bytes = ByteBuffer.allocate(8192).apply { limit(0) }

        fun next(): UUID {
            if (!bytes.hasRemaining()) {
                random.nextBytes(bytes.array())
                bytes.clear()
            }
            val high = (bytes.long and -0xf001L) or 0x4000L
            val low = (bytes.long and 0x3fffffffffffffffL) or Long.MIN_VALUE
            return UUID(high, low)
        }
    }

    /** 只在首次完整的一批出生时选择直写。失去资格的来源本次播放保持在原桥接路径。 */
    private fun syncInstances(engine: ClientParticleEngine, entry: Entry, tick: Boolean): Boolean {
        val runtime = entry.runtime
        val batch = entry.instances
        if (batch != null) {
            if (runtime.particleCount == 0) {
                releaseInstances(engine, entry)
                return true
            }
            val active = checkNotNull(engine.recipeInstances)
            val valid = batch.size == runtime.particleCount || active.compact(batch, runtime)
            if (valid && batch.advance(runtime, tick, ClientParticleEngine.tickSequence())) {
                if (batch.dirty) active.invalidate()
                return true
            }
            restoreBridges(engine, batch, if (valid) batch.failure else RouteCause.MEMBERS, RouteAction.TICK)
            return false
        }
        if (entry.instancesChecked || runtime.particleCount == 0) return false
        entry.instancesChecked = true
        val fallback = when {
            entry.replacement != null || entry.members.isNotEmpty() -> RouteCause.REPLACEMENT
            ShaderCompat.legacyPipelines() || ParticleDrawingConfig.CLIENT.forceLegacyPipelines.get() -> RouteCause.LEGACY
            runtime.particleCount < RecipeInstances.MIN_SIZE -> RouteCause.SMALL
            runtime.particleCount > engine.availableCapacity() -> RouteCause.CAPACITY
            else -> RecipeInstances.restriction(runtime, entry.anchor)
        }
        entry.route = fallback ?: RouteCause.DIRECT
        val created = if (fallback == null) RecipeInstances.create(entry.id, runtime, engine.bridgeAdmissionEpoch,
            birthIds::next) { entry.route = it } else null
        if (created != null) runtime.enableRanges(created)
        if (ParticlePerf.enabled) logger.info("[PD-perf] instanced={} count={} local={} motion={} lanes={}",
            entry.route.key, runtime.particleCount, entry.local,
            runtime.motionBackend, runtime.motionLanes)
        if (created == null) return false
        entry.instances = created
        engine.attachInstances(created)
        return true
    }

    private fun releaseInstances(engine: ClientParticleEngine, entry: Entry) {
        val batch = entry.instances ?: return
        entry.runtime.disableRanges()
        entry.instances = null
        engine.detachInstances(batch)
    }

    private fun bridge(entry: Entry, cause: RouteCause, action: RouteAction) {
        val batch = entry.instances ?: return
        restoreBridges(requireReplacementEngine(), batch, cause, action)
    }

    /** 仅分配例外成员的桥接。直写槽仍记录它的运动，供恢复时使用。 */
    private fun bindSlot(
        engine: ClientParticleEngine, batch: RecipeInstances, i: Int, currentOutput: Boolean,
    ): Member {
        val p = batch.members[i]
        val colors = batch.appearance
        val previous = batch.previousAppearanceAt(ClientParticleEngine.tickSequence()) ?: colors
        val k = 4 * i
        val r = colors[k]; val g = colors[k + 1]; val b = colors[k + 2]; val scale = colors[k + 3]
        val a = if (currentOutput) p.regs[Reg.A].toFloat() else 1f
        val glow = !currentOutput || p.regs[Reg.GLOW] != 0.0
        val light = if (currentOutput) p.regs[Reg.LIGHT].toInt() else 0
        val color = Color.of(previous[k], previous[k + 1], previous[k + 2], 1f)
        val position = batch.position(i)
        val binding = engine.restoreRecipeParticle(batch.ids[i], batch.position(i, batch.from), color,
            previous[k + 3], p.lifetime, p.age, batch.visual)
        val admitted = engine.bridgeAdmissionEpoch != batch.epoch
        binding.bridge?.let {
            it.instanced = true
            if (admitted) {
                // 出生占位先写入原插值起点，避免首次同步把两端同时改为目标值。
                priorSize[0] = previous[k + 3]
                priorSize[1] = priorSize[0]
                it.syncRecipeAppearance(color.r, color.g, color.b, 1f, priorSize, true)
                checkNotNull(engine.recipeInstances).pending.add(it)
            }
        }
        engine.applyRecipeFrame(binding, position.x, position.y, position.z, r, g, b, a, scale, glow, light, direct = !admitted)
        return Member(p, binding, position.x, position.y, position.z, r, g, b, a, scale, glow, light)
    }

    private val priorSize = floatArrayOf(1f, 1f, 1f)

    internal fun restoreOne(engine: ClientParticleEngine, batch: RecipeInstances, slot: Int): RenderParticle {
        val entry = checkNotNull(sources[batch.owner])
        val member = bindSlot(engine, batch, slot, currentOutput = false)
        checkNotNull(engine.recipeInstances).separate(batch, slot, temporary = false)
        entry.members.add(member)
        ParticleInstanceDraws.invalidate()
        observe(entry, RouteAction.UUID_WRITE)
        return member.binding.particle
    }

    private fun transfer(engine: ClientParticleEngine, entry: Entry, batch: RecipeInstances) {
        val active = checkNotNull(engine.recipeInstances)
        val sequence = ClientParticleEngine.tickSequence()
        val count = batch.directCount
        entry.members.removeAll { member ->
            val compatible = member.a == 1f && member.glow && member.light == 0 &&
                member.binding.bridge?.isAlive == true
            val i = batch.ready(member.id, compatible, sequence)
            if (i < 0) return@removeAll false
            engine.releaseRecipeParticle(member.binding, keepTrail = false, rejoining = true)
            active.rejoin(batch, i)
            true
        }
        if (batch.transferCount != 0) {
            entry.members.ensureCapacity(entry.members.size + batch.transferCount)
            batch.forEachTransfer { i ->
                val member = bindSlot(engine, batch, i, currentOutput = true)
                active.separate(batch, i, temporary = true)
                entry.members.add(member)
            }
            ParticleInstanceDraws.invalidate()
        } else if (batch.directCount != count) ParticleInstanceDraws.invalidate()
    }

    /** 全局约束变化时才恢复整批。已移交成员保留其原有绑定和外部操作。 */
    internal fun restoreBridges(
        engine: ClientParticleEngine, batch: RecipeInstances, cause: RouteCause, action: RouteAction,
    ) {
        val entry = checkNotNull(sources[batch.owner])
        check(entry.instances === batch)
        val mixed = entry.members.isNotEmpty()
        entry.members.ensureCapacity(batch.size)
        for (i in 0 until batch.size) {
            if (batch.isDirect(i) && batch.members[i].alive) {
                entry.members.add(bindSlot(engine, batch, i, currentOutput = false))
            }
        }
        if (mixed) entry.members.sortBy { it.particle.index }
        releaseInstances(engine, entry)
        entry.route = cause
        observe(entry, action)
        if (ParticlePerf.enabled) logger.info("[PD-perf] restored={} pending={}", batch.directCount,
            engine.bridgeAdmissionEpoch != batch.epoch)
    }

    fun observePin(id: UUID) {
        sources[id]?.let { observe(it, RouteAction.UUID_WRITE) }
    }

    fun observeRoutes() {
        for (entry in sourceOrder) observe(entry, RouteAction.OBSERVE)
    }

    private fun observe(e: Entry, action: RouteAction) {
        val session = ParticleRoutes.session ?: return
        val batch = e.instances
        if (batch == null && e.members.isEmpty() && !session.sources.containsKey(e.id)) return
        val state = session.sources.getOrPut(e.id) { SourceRoute(e.id, e.local, e.instanced) }
        if (action == RouteAction.OBSERVE) e.nextOperation = null
        var count = 0
        for (i in e.members.indices) {
            val member = e.members[i]
            val bridge = member.binding.bridge ?: continue
            if (!bridge.isAlive) continue
            if (e.instanced) session.bridges[bridge] = state
            count++
            if (batch != null) {
                state.add(when {
                    !batch.temporary(member.id) -> RouteCause.PINNED
                    member.a != 1f -> RouteCause.ALPHA
                    !member.glow -> RouteCause.SHADING
                    member.light != 0 -> RouteCause.LIGHT
                    else -> RouteCause.INTERPOLATION
                })
            }
        }
        val operation = when {
            action != RouteAction.TICK -> action
            state.latest == null -> RouteAction.START
            e.nextOperation != null -> checkNotNull(e.nextOperation)
            else -> action
        }
        if (action == RouteAction.TICK) e.nextOperation = null
        session.observe(state, ClientParticleEngine.tickSequence(), operation, e.route,
            batch?.directCount ?: 0, count, e.runtime.motionLanes, e.runtime.motionOverrides > 0)
    }

    private fun sync(
        e: Entry, emitChildren: Boolean = true, allowCapacityDrop: Boolean = false, action: RouteAction = RouteAction.TICK,
    ) {
        syncMembers(e, emitChildren, allowCapacityDrop)
        if (!allowCapacityDrop && ParticleRoutes.session != null) observe(e, action)
    }

    private fun syncMembers(e: Entry, emitChildren: Boolean, allowCapacityDrop: Boolean) {
        val engine = ClientParticleEngine.instance() ?: return
        val direct = e.instanced && !allowCapacityDrop && syncInstances(engine, e, tick = emitChildren)
        if (direct && e.members.isEmpty()) {
            val batch = e.instances
            if (batch != null && batch.transferCount != 0) transfer(engine, e, batch)
            return
        }
        val frame = e.runtime.frame
        val hidden = e.runtime.recipe.follow && frame == null
        val subEmit = e.runtime.recipe.subEmit
        val dead = removeDead(engine, e, keepTrails = emitChildren)
        var birthVisual: ResolvedVisual? = null
        var birthColor: Color? = null
        val particles = e.runtime.particles
        val order = e.members
        if (!direct && particles.size > order.size) order.ensureCapacity(particles.size)
        var slot = 0

        val corrected = if (emitChildren && !hidden) e.runtime.regions?.takeIf { it.hasCorrections } else null
        val length = if (direct) order.size else particles.size
        for (index in 0 until length) {
            val p = if (direct) order[index].particle else particles[index]
            // 贴花未命中或子发射达到容量时，未入场的粒子不占用桥接槽。
            val member = order.getOrNull(slot)?.takeIf { it.particle === p }
            if (member != null) slot++
            if (member == null && frame == null) continue
            if (hidden && member != null) {
                posOut[0] = member.x
                posOut[1] = member.y
                posOut[2] = member.z
            } else e.runtime.frameOf(p).positionInto(p.x, p.y, p.z, posOut)
            val validPosition = ParticleOutput.position(posOut[0], posOut[1], posOut[2])
            if (!validPosition && member != null) {
                member.binding.particle.formulaPositionHidden = true
                member.settled = false
                continue
            }
            // Keep the bridge's age and order even when its first formula result is invalid.
            val x = if (validPosition) posOut[0] else 0.0
            val y = if (validPosition) posOut[1] else 0.0
            val z = if (validPosition) posOut[2] else 0.0
            val regs = p.regs
            val r = tintChannel(regs[Reg.R])
            val g = tintChannel(regs[Reg.G])
            val b = tintChannel(regs[Reg.B])
            val alpha = if (hidden) 0f else tintChannel(regs[Reg.A])
            val scale = regs[Reg.SC].toFloat()
            val glow = regs[Reg.GLOW] != 0.0
            val light = regs[Reg.LIGHT].toInt()
            if (member == null) {
                val id = birthIds.next()
                val cachedBirth = birthColor
                val color = if (cachedBirth != null && cachedBirth.r.toRawBits() == r.toRawBits() &&
                    cachedBirth.g.toRawBits() == g.toRawBits() && cachedBirth.b.toRawBits() == b.toRawBits() &&
                    cachedBirth.a.toRawBits() == alpha.toRawBits()) cachedBirth else Color.of(r, g, b, alpha)
                birthColor = color
                val look = birthVisual ?: ResolvedVisual.of(e.runtime.recipe.visual, 1f).also { birthVisual = it }
                val event = p.event
                val position = Vec3(x, y, z)
                val decal = if (event != null && event.decalRadius > 0.0) {
                    ParticleModelRenderer.decal(position.toCore(), event.position, event.normal,
                        event.decalRadius, event.wrapDecal, event.liquid)
                } else null
                if (event != null && event.decalRadius > 0.0 && decal == null) {
                    p.alive = false
                    continue
                }
                val binding = engine.spawnRecipeParticle(id, position, color, scale, p.lifetime, glow, light,
                    look, e.runtime.recipe.lifeCurve, decal, e.instanced || e.runtime.recipe.strandSamples != 0)
                if (binding == null) {
                    if (allowCapacityDrop) {
                        p.alive = false
                        continue
                    }
                    localizedError(translation("error.recipe.client_limit"))
                }
                binding.bridge?.let {
                    it.instanced = e.instanced
                    e.runtime.recipe.visual.uvGrid?.let { grid ->
                        val index = p.seed.localIndex.takeIf { localIndex -> localIndex >= 0 }
                            ?: (p.index % e.runtime.recipe.seeds.size).toInt()
                        it.uvGridCell = grid.cell(index)
                    }
                    if (look.trailStyle.lingerTicks > 0) it.trailOwner = e.id
                }
                order.add(slot++, Member(p, binding, x, y, z, r, g, b, alpha, scale, glow, light))
                e.strandLayoutDirty = true
                if (validPosition) engine.applyRecipeFrame(binding, position, color, scale, glow, light)
                else binding.particle.formulaPositionHidden = true
                continue
            }
            // 桥接表可能混有从实例绘制移交的成员，按原始序号查本刻的稀疏修正。
            corrected?.correctStart(p.index) { sx, sy, sz ->
                if (ParticleOutput.position(sx, sy, sz)) {
                    member.binding.particle.setRecipePositionDirect(sx, sy, sz, snap = true)
                    member.binding.bridge?.syncPosition(sx, sy, sz, snap = true, resetEffects = false)
                    member.settled = false
                }
            }
            val samePosition = member.x == x && member.y == y && member.z == z
            val sameColor = member.r == r && member.g == g && member.b == b && member.a == alpha
            val same = !member.binding.particle.formulaPositionHidden && samePosition && sameColor &&
                member.scale.toRawBits() == scale.toRawBits() && member.glow == glow && member.light == light
            if (same) {
                if (member.settled && emitChildren && !member.needsAppearanceSync && member.binding.particle.exitFade == null) continue
            } else {
                if (!samePosition) {
                    member.x = x
                    member.y = y
                    member.z = z
                }
                if (!sameColor) {
                    member.r = r; member.g = g; member.b = b; member.a = alpha
                }
                member.scale = scale
                member.glow = glow
                member.light = light
            }
            // 同值仍同步一次，合拢上一刻和这一刻的插值端点。帧内编辑由下一个游戏刻合拢。
            member.settled = same && emitChildren
            engine.applyRecipeFrame(member.binding, member.x, member.y, member.z, member.r, member.g, member.b, member.a, scale, glow, light)
        }

        if (direct) {
            e.instances?.let { transfer(engine, e, it) }
            return
        }
        linkStrands(e)

        // 优先补主发射器的成员，余下的容量再给子粒子。
        if (emitChildren && subEmit != null) for (member in dead) {
            if (!member.binding.particle.formulaPositionHidden) burst(engine, e, member.particle, member, subEmit)
        }
    }

    private fun tintChannel(value: Double): Float = if (value.isNaN()) 0f else value.toFloat().coerceIn(0f, 1f)

    private fun linkStrands(entry: Entry) {
        val length = entry.runtime.recipe.strandSamples
        val paired = entry.runtime.recipe.strandEdgePairs
        if (!entry.strandLayoutDirty && entry.strandLength == length && entry.pairedStrands == paired) return
        entry.strandLayoutDirty = false
        entry.strandLength = length
        entry.pairedStrands = paired
        val byIndex = entry.strandMembers
        if (length == 0 && byIndex.isEmpty()) return
        byIndex.clear()
        for (member in entry.members) {
            val bridge = member.binding.bridge ?: continue
            if (length == 0) bridge.recipeStrand = null else byIndex[member.particle.index] = bridge
        }
        if (length == 0) return
        for ((index, bridge) in byIndex) {
            val link = bridge.recipeStrand ?: RecipeStrand().also { bridge.recipeStrand = it }
            link.connect(byIndex, index, length, paired)
        }
    }

    private val orbitOut = DoubleArray(3)

    private fun removeDead(engine: ClientParticleEngine, entry: Entry,
                           keepTrails: Boolean): List<Member> {
        val removed = entry.runtime.removedParticles
        if (removed.isEmpty()) return emptyList()
        // 仅死亡触发子发射时才保留父粒子，等主发射器补齐后再按原顺序处理。
        val dead = if (keepTrails && entry.runtime.recipe.subEmit != null) ArrayList<Member>(removed.size) else null
        entry.members.removeAll { member ->
            if (member.particle.alive) return@removeAll false
            entry.strandLayoutDirty = true
            engine.releaseRecipeParticle(member.binding, keepTrails)
            dead?.add(member)
            true
        }
        return dead.orEmpty()
    }

    private fun setPresentationSuspended(entry: Entry, suspend: Boolean) {
        val engine = ClientParticleEngine.instance() ?: return
        engine.suspendDetachedTrails(entry.id, suspend)
        for (member in entry.members) {
            member.settled = false
            engine.setRecipeSuspended(member.binding, suspend)
        }
        for (child in entry.childViews.values) for (member in child.members) {
            member.settled = false
            engine.setRecipeSuspended(member.binding, suspend)
        }
    }

    private fun resetOutsideRange(e: Entry) {
        fields(e).resetSelection(e.id)
        ClientParticleEngine.instance()?.let {
            releaseInstances(it, e)
            it.destroyParticles(e.particleIds().toTypedArray())
            it.clearDetachedTrails(e.id)
        }
        e.members.clear()
        e.strandMembers.clear()
        e.strandLayoutDirty = true
        e.children.clear()
        e.childViews.clear()
        e.childOrder.clear()
        val elapsed = e.runtime.ticks
        e.runtime = RecipeRuntime(e.runtime.recipe, burst = false, world = ClientParticleWorld.forOrigin(e.local))
        e.runtime.startCurveAt(elapsed.toInt())
        e.suspension = Suspension.RESET
    }

    internal fun error(id: UUID, e: RuntimeException) {
        logger.error("{} {}", translation("log.recipe.instance").resolve(), id, e)
    }

    private fun remove(id: UUID) {
        val e = sources.remove(id)
        if (e != null) {
            fields(e).detach(id)
            ParticleRoutes.session?.release(id, ClientParticleEngine.tickSequence())
            sourceOrder.remove(e)
            if (e.local) localCount--
        }
        translucentRibbons.remove(id)
        ClientParticleEngine.instance()?.let {
            if (e != null) {
                releaseInstances(it, e)
                it.destroyParticles(e.particleIds().toTypedArray())
            }
            it.clearDetachedTrails(id)
        }
    }

    fun clear() {
        ParticleRoutes.setEnabled(false)
        localFields.clear()
        sharedFields.clear()
        sources.clear()
        localCount = 0
        sourceOrder.clear()
        translucentRibbons.clear()
    }

    // Server recipe IDs are UUID v4; v8 reserves an independent client-only namespace.
    private const val LOCAL_ID_VERSION = 8
    private const val MAX_LOCAL_SOURCES = 1_000_000
    private const val CHILD_ATTEMPTS_PER_TICK = 65_536

    private fun burst(engine: ClientParticleEngine, e: Entry, p: RecipeRuntime.Particle, member: Member, sub: SubEmit) {
        val pos = CoreVec3(member.x, member.y, member.z)
        val scale = (member.scale * sub.scale).toFloat()
        sub.forEachVelocity(p.index, e.runtime.ticks) { velocity ->
            engine.spawnLocalEmitterParticle(
                pos, velocity, member.r, member.g, member.b, 1f,
                scale, sub.lifetime, false, 0, member.binding.visual,
            )
        }
    }
}

