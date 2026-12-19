package work.nekow.particledrawing.core.client

import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.recipe.RecipeChildren
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.api.ParticleRecipeMode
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
    private class Entry(val id: UUID, var runtime: RecipeRuntime, var anchor: RecipeAnchor, val instanced: Boolean) {
        val members = linkedMapOf<RecipeRuntime.Particle, Member>()
        val memberOrder = arrayListOf<Member>()
        val strandMembers = hashMapOf<Long, BridgeParticle>()
        var strandLayoutDirty = true
        var strandLength = 0
        var pairedStrands = false
        val children = RecipeChildren(ClientParticleWorld)
        val childViews = linkedMapOf<RecipeRuntime, Entry>()
        val childOrder = arrayListOf<Entry>()
        var suspension = Suspension.ACTIVE
        var warnedCurveLimit = false
        var replacement: Replacement? = null
        var firstTickImpulses: MutableList<RecipeSegmentImpulse>? = null
        var attemptedFirstTick = false
        var mayHaveOverRibbon = false

        fun particleIds(): List<UUID> = members.values.map { it.id } + childViews.values.flatMap(Entry::particleIds)
    }
    private class Replacement(val targets: List<UUID>, val predicate: String) {
        var spawnEpoch: Long? = null
    }
    private val sources = linkedMapOf<UUID, Entry>()
    private val sourceOrder = arrayListOf<Entry>()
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
        try {
            when (p.operation) {
                RecipeOperation.START, RecipeOperation.START_REPLACING -> {
                    remove(p.id)
                    ClientGpuParticles.remove(p.id)
                    val recipe = requireNotNull(p.recipe)
                    val anchor = requireNotNull(p.anchor)
                    val replacing = p.operation == RecipeOperation.START_REPLACING
                    if (replacing && p.mode != ParticleRecipeMode.INSTANCED) {
                        localizedError(translation("error.command.v2.replace_launch"))
                    }
                    // 调试旧管线时以 CPU 启动 GPU 配方。CPU 实例在渲染阶段按帧选择管线。
                    val legacy = ShaderCompat.legacyPipelines()
                    if (p.mode == ParticleRecipeMode.GPU && !legacy) {
                        recipe.validate()
                        ClientGpuParticles.start(p.id, recipe, anchor)
                    } else {
                        // RecipeRuntime 构造时就会编译并校验所有公式，不再额外创建一套解释器。
                        recipe.validateParameters()
                        val runtime = ParticlePerf.measure(ParticlePerf.RECIPE_INIT) { RecipeRuntime(recipe, p.burst, world = ClientParticleWorld) }
                        runtime.startCurveAt(p.curveElapsed)
                        sources[p.id] = Entry(p.id, runtime, anchor, p.mode == ParticleRecipeMode.INSTANCED).also {
                            if (replacing) it.replacement = Replacement(p.replacementTargets, p.predicate)
                            trackRibbon(it)
                            sourceOrder.add(it)
                        }
                    }
                }
                RecipeOperation.UPDATE -> sources[p.id]?.let {
                    val recipe = requireNotNull(p.recipe)
                    it.runtime.update(recipe)
                    trackRibbon(it)
                }
                RecipeOperation.ANCHOR -> sources[p.id]?.anchor = requireNotNull(p.anchor)
                RecipeOperation.VARIABLE -> sources[p.id]?.runtime?.let { it.update(it.recipe.copy(variables = it.recipe.variables + p.variables)) }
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
                RecipeOperation.EDIT -> sources[p.id]?.let {
                    ParticleInstanceDraws.invalidate()
                    it.runtime.edit(p.predicate, p.changes, p.deleteSelected)
                    trackRibbonEdit(it, p.changes)
                    if (it.suspension == Suspension.PRESERVED) {
                        ClientParticleEngine.instance()?.let { engine -> removeDead(engine, it, keepTrails = false) }
                    } else sync(it, emitChildren = false)
                }
                RecipeOperation.MOTION -> sources[p.id]?.let {
                    it.runtime.motionWhere(p.predicate, p.changes)
                    trackRibbonEdit(it, p.changes)
                }
                RecipeOperation.RESET_MOTION -> sources[p.id]?.runtime?.motionWhere(p.predicate, null)
            }
        } catch (e: RuntimeException) { remove(p.id); error(p.id, e) }
    }

    fun impulse(payload: ParticleRecipeImpulsePayload) {
        for (id in payload.targets) {
            val entry = sources[id] ?: continue
            if (entry.attemptedFirstTick) payload.impulse.apply(entry.runtime.particles)
            else (entry.firstTickImpulses ?: arrayListOf<RecipeSegmentImpulse>().also { entry.firstTickImpulses = it })
                .add(payload.impulse)
        }
    }

    fun tick() {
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
                ParticlePerf.measure(ParticlePerf.CORE_TICK) { e.runtime.tickInFrame(anchor, orbitOut = orbitOut) }
                impulses?.forEach { it.apply(e.runtime.particles) }
                if (e.runtime.curveLimited && !e.warnedCurveLimit) {
                    logger.warn("{}", translation("log.recipe.curve_limited", id).resolve())
                    e.warnedCurveLimit = true
                }
                val replacement = e.replacement
                if (replacement != null && e.runtime.particles.size != e.runtime.recipe.seeds.size) {
                    localizedError(translation("error.command.v2.replace_births"))
                }
                ParticlePerf.measure(ParticlePerf.BRIDGE_SYNC) { sync(e) }
                if (replacement != null) {
                    val engine = requireReplacementEngine()
                    if (spawnEpoch == null) replacement.spawnEpoch = engine.bridgeAdmissionEpoch
                    else {
                        completeReplacement(engine, e, replacement)
                        e.replacement = null
                    }
                }
                childBudget -= e.children.tick(e.runtime.events, childBudget)
                for (child in e.children.active) sync(e.childViews.getOrPut(child) { Entry(e.id, child, e.anchor, e.instanced) }, allowCapacityDrop = true)
                e.children.prune()
                e.childViews.keys.retainAll(e.children.active)
                e.childOrder.clear()
                for (child in e.childViews.values) e.childOrder.add(child)
                if (e.runtime.finished && e.children.active.isEmpty()) {
                    sources.remove(id)
                    sourceOrder.remove(e)
                    translucentRibbons.remove(id)
                }
            } catch (ex: RuntimeException) { remove(id); error(id, ex) }
        }
    }

    private fun requireReplacementEngine() =
        ClientParticleEngine.instance() ?: localizedError(translation("error.command.v2.replace_births"))

    private fun completeReplacement(engine: ClientParticleEngine, entry: Entry, replacement: Replacement) {
        if (entry.members.size != entry.runtime.recipe.seeds.size ||
            entry.members.values.any { it.binding.bridge?.isAlive != true }) {
            localizedError(translation("error.command.v2.replace_births"))
        }
        val removals = replacement.targets.mapNotNull { id ->
            val target = sources[id] ?: return@mapNotNull null
            target to target.runtime.prepareEdit(replacement.predicate, emptyMap(), remove = true)
        }
        if (removals.isNotEmpty()) ParticleInstanceDraws.invalidate()
        for ((target, remove) in removals) {
            remove()
            removeDead(engine, target, keepTrails = false)
            linkStrands(target)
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
        val members = entry.memberOrder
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

    private fun sync(e: Entry, emitChildren: Boolean = true, allowCapacityDrop: Boolean = false) {
        val engine = ClientParticleEngine.instance() ?: return
        val frame = e.runtime.frame
        val hidden = e.runtime.recipe.follow && frame == null
        val subEmit = e.runtime.recipe.subEmit
        val dead = removeDead(engine, e, keepTrails = emitChildren)
        var birthVisual: ResolvedVisual? = null
        var birthColor: Color? = null
        val particles = e.runtime.particles
        val order = e.memberOrder
        val reuseOrder = dead.isEmpty() && order.size == particles.size
        if (!reuseOrder) {
            order.clear()
            order.ensureCapacity(particles.size)
        }

        for (index in particles.indices) {
            val p = particles[index]
            var member = if (reuseOrder) order[index] else e.members[p]
            if (member == null && frame == null) continue
            if (hidden && member != null) {
                posOut[0] = member.x
                posOut[1] = member.y
                posOut[2] = member.z
            } else e.runtime.frameOf(p).positionInto(p.x, p.y, p.z, posOut)
            val validPosition = ParticleOutput.position(posOut[0], posOut[1], posOut[2])
            if (!validPosition && member != null) {
                if (!reuseOrder) order.add(member)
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
                    ParticleModelRenderer.decal(position.toCore(), event.position, event.normal, event.decalRadius, event.wrapDecal)
                } else null
                if (event != null && event.decalRadius > 0.0 && decal == null) {
                    p.alive = false
                    continue
                }
                engine.spawnParticle(id, position, color, scale, p.lifetime, null, glow, light,
                    look, e.runtime.recipe.lifeCurve, decal = decal)
                val binding = engine.bindRecipeParticle(id, look)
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
                member = Member(p, binding, x, y, z, r, g, b, alpha, scale, glow, light)
                e.members[p] = member
                e.strandLayoutDirty = true
                order.add(member)
                if (validPosition) engine.applyRecipeFrame(binding, position, color, scale, glow, light)
                else binding.particle.formulaPositionHidden = true
                continue
            }
            if (!reuseOrder) order.add(member)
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
        for ((particle, member) in entry.members) {
            val bridge = member.binding.bridge ?: continue
            if (length == 0) bridge.recipeStrand = null else byIndex[particle.index] = bridge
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
        entry.memberOrder.clear()
        // 仅死亡触发子发射时才保留父粒子，等主发射器补齐后再按原顺序处理。
        val dead = if (keepTrails && entry.runtime.recipe.subEmit != null) ArrayList<Member>(removed.size) else null
        for (particle in removed) {
            val member = entry.members.remove(particle) ?: continue
            entry.strandLayoutDirty = true
            engine.releaseRecipeParticle(member.binding, keepTrails)
            dead?.add(member)
        }
        return dead.orEmpty()
    }

    private fun setPresentationSuspended(entry: Entry, suspend: Boolean) {
        val engine = ClientParticleEngine.instance() ?: return
        engine.suspendDetachedTrails(entry.id, suspend)
        for (member in entry.members.values) {
            member.settled = false
            engine.setRecipeSuspended(member.binding, suspend)
        }
        for (child in entry.childViews.values) for (member in child.members.values) {
            member.settled = false
            engine.setRecipeSuspended(member.binding, suspend)
        }
    }

    private fun resetOutsideRange(e: Entry) {
        ClientParticleEngine.instance()?.let {
            it.destroyParticles(e.particleIds().toTypedArray())
            it.clearDetachedTrails(e.id)
        }
        e.members.clear()
        e.memberOrder.clear()
        e.strandMembers.clear()
        e.strandLayoutDirty = true
        e.children.clear()
        e.childViews.clear()
        e.childOrder.clear()
        val elapsed = e.runtime.ticks
        e.runtime = RecipeRuntime(e.runtime.recipe, burst = false, world = ClientParticleWorld)
        e.runtime.startCurveAt(elapsed.toInt())
        e.suspension = Suspension.RESET
    }

    internal fun error(id: UUID, e: RuntimeException) {
        logger.error("{} {}", translation("log.recipe.instance").resolve(), id, e)
    }

    private fun remove(id: UUID) {
        val e = sources.remove(id)
        if (e != null) sourceOrder.remove(e)
        translucentRibbons.remove(id)
        ClientParticleEngine.instance()?.let {
            if (e != null) it.destroyParticles(e.particleIds().toTypedArray())
            it.clearDetachedTrails(id)
        }
    }

    fun clear() {
        sources.clear()
        sourceOrder.clear()
        translucentRibbons.clear()
    }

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

