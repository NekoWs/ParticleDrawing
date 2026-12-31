package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.emitter.DistanceAdvance
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleEvent
import work.nekow.particledrawing.api.RecipeEmission
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.perf.ParticlePerf
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.render.ParticleOutput

/**
 * 可在纯 JVM 验证的出生调度和逐粒子积分；渲染与网络只消费它的状态。
 *
 * 粒子状态存成一条定长寄存器：[Reg.X]..[Reg.LIGHT] 是属性，之后是 state 与本刻输入，
 * 再往后是编译出来的临时槽。配方能编译时走寄存器直算，编不过才回退解释器。
 */
class RecipeRuntime(
    var recipe: ParticleRecipe,
    val burst: Boolean,
    private val preferFast: Boolean = true,
    /** 碰撞查询；为 null 时即使配了碰撞也按自由运动处理（例如无世界的测试环境）。 */
    private val world: ParticleWorld? = null,
) {
    /**
     * 一颗粒子。热路径下推进一颗粒子只做几次数组读写，不再按名字查表、不再逐粒子分配。
     */
    class Particle(
        val index: Long,
        val seed: ParticleSeed,
        val lifetime: Int,
        var regs: DoubleArray,
        slots: RecipeSlots,
    ) {
        var slots = slots
            internal set
        var age = 0
        var alive = true
        var initialPosition: Vec3 = seed.position
        internal var birthFrame = RecipeFrame.IDENTITY
        internal var event: EventInput? = null
        internal var initBindings: Map<String, Any?> = emptyMap()
        internal var letCache: RecipeExpressions.SampleLetCache? = null
        internal var numericSample: RecipeNumericProgram.Sample? = null
        internal var triggered = 0L
        internal var previousWorldPosition: Vec3? = null
        internal var motionOverride: MotionOverride? = null

        /** 按字段名取当前值；命令、测试与慢路径用，热路径直接读 [regs]。 */
        fun value(name: String): Double = regs[slots.slot(name)]

        val x: Double get() = regs[Reg.X]
        val y: Double get() = regs[Reg.Y]
        val z: Double get() = regs[Reg.Z]
        val position: Vec3 get() = Vec3(regs[Reg.X], regs[Reg.Y], regs[Reg.Z])
    }

    internal data class Trigger(val rule: RecipeEmission, val input: EventInput)

    internal class MotionOverride(
        val expressions: RecipeExpressions,
        val inputs: RecipeInputReader,
        val variables: Map<String, Double>,
    ) {
        val readsWorld = expressions.externalInputs.any { it.needsWorld }
    }

    internal class FormulaExecutionCounts {
        var interpretedBirths = 0L
        var interpretedUpdates = 0L
        var generatedReplays = 0L
    }

    internal var formulaExecutionCounts: FormulaExecutionCounts? = null
    private var expressions = RecipeExpressions(recipe, preferFast)
    private var registerCount = regSize()
    private var variables = recipe.variables.toMutableMap()
    private val emitterOutput = linkedMapOf<String, Double>()
    private var variableSlots = variableSlots()
    private var inputs = RecipeInputReader(expressions, world, recipe.entityQuery, recipe.probes)
    private var candidateRegs: DoubleArray? = null
    private var ranges: RecipeMotionWorkers? = null
    private var motion: RecipeRegisterMotion? = null
    internal var regions: RegionBatch? = null
    private var motionOutput: RecipeMotionWorkers.Output? = null
    internal var gridMotion: RecipeGridMotion? = null
        private set
    private var gridEligible = true
    private var checksKill = recipe.kill.trim() != "false"
    private var integrationOnly = integrationOnly(recipe)
    private var neighbors = if (inputs.readsNeighbors) ParticleNeighbors(recipe.neighborRadius) else null
    private var neighborOverrides = 0
    internal var motionOverrides = 0
        private set
    private var worldOverrides = 0
    internal val mayReadEntities get() = inputs.readsEntities || worldOverrides > 0
    private val triggers = arrayListOf<Trigger>()
    internal val events: List<Trigger> get() = triggers
    private val listens = BooleanArray(ParticleEvent.entries.size)
    private val curve = (recipe.seeds as? ProceduralSamples.Curve)?.sampling
    private val liveCurve = curve?.takeIf { it.live }?.cursor()
    private var curveFrame = curve?.initial
    internal val curveLimited get() = curveFrame?.limited == true
    internal val curveExpired get() = curve != null && ticks >= curve.duration
    private val sampleCount get() = curveFrame?.seeds?.size ?: recipe.seeds.size
    private var distance = distanceAdvance(recipe)
    private var previousOrigin: Vec3? = null
    private val spawnPositions = arrayListOf<Vec3>()
    var ticks = 0L
        private set
    var cursor = 0L
        private set
    var emitting = true
    private val live = arrayListOf<Particle>()
    internal val particleCount get() = live.size

    /** 外部可能长期持有列表、粒子或寄存器引用。交出前恢复独立状态，此后保持逐颗推进。 */
    val particles: ArrayList<Particle> get() {
        requireIndividualMotion()
        return live
    }

    internal fun requireIndividualMotion() {
        gridEligible = false
        expandGrid()
    }

    /** 仅供实例批内部保存槽位和核对身份。对外移交成员仍须经过 [particles]。 */
    internal val instanceParticles: List<Particle> get() {
        expandGrid()
        return live
    }

    private fun expandGrid() {
        val grid = gridMotion ?: return
        grid.expand()
        if (grid.independentCount != 0) gridEligible = false
        gridMotion = null
    }

    @Suppress("DEPRECATION")
    internal fun applyImpulse(impulse: RecipeSegmentImpulse) {
        applyRegion(impulse.asKick().velocity(), false, null)
    }

    internal fun applyRegion(velocity: RegionVelocity, worldSpace: Boolean, selected: LongArray?): Int {
        if (velocity.geometry.empty || selected?.isEmpty() == true) return 0
        val grid = gridMotion
        if (grid == null) return velocity.apply(particles, if (worldSpace) this else null, selected)
        val hits = grid.apply(velocity, worldSpace, selected)
        if (grid.needsExpansion) requireIndividualMotion()
        return hits
    }

    private val removed = arrayListOf<Particle>()
    internal val removedParticles: List<Particle> get() = removed
    val finished get() = !emitting && live.isEmpty()

    /** 当前配方的槽位表；渲染端同步时按它直接读寄存器。 */
    val slots: RecipeSlots get() = expressions.slots

    /** 解释器的复用输入表。 */
    private val attrMap = HashMap<String, Double>(32)
    internal var frame: RecipeFrame? = RecipeFrame.IDENTITY
        private set

    init {
        requireCadence(recipe, burst)
        rebuildLayout()
    }

    /**
     * 仅用于已校验、由客户端持有的配方。变量声明变化或解释器路径仍走完整更新，
     * 避免沿用旧的槽位或样本缓存。调用返回前就能用筛选、编辑和下一次出生观察到新值。
     */
    internal fun rebindVariables(changes: Map<String, Double>): Boolean {
        if (expressions.fast == null || !recipe.variables.keys.containsAll(changes.keys)) return false
        requireLocalized(changes.values.all(Double::isFinite)) { translation("error.expression.variable_value") }
        val next = recipe.variables + changes
        expressions.rebindVariables(next)
        for ((name, value) in changes) {
            if (!keepsEmitterValue(name, value, recipe)) variables[name] = value
        }
        recipe = recipe.copy(variables = next)
        return true
    }

    // 初值逐位不变时才延续累积值。改变零的符号也会影响 atan2 等后续公式。
    private fun keepsEmitterValue(name: String, initial: Double, next: ParticleRecipe) =
        name in next.emitterUpdate && recipe.variables[name]?.toRawBits() == initial.toRawBits()

    fun update(next: ParticleRecipe) {
        next.validateParameters()
        requireCadence(next, burst)
        requireLocalized(next.state.keys == recipe.state.keys) { translation("error.recipe.state_change") }
        requireLocalized(curve == (next.seeds as? ProceduralSamples.Curve)?.sampling) {
            translation("error.command.v2.live_sample")
        }
        val ordered = next.copy(state = recipe.state.keys.associateWith(next.state::getValue))
        val compiled = RecipeExpressions(ordered, preferFast)
        // 首批出生前没有旧状态需要展开，已交出过成员列表的来源仍保持逐颗推进。
        if (live.isNotEmpty()) requireIndividualMotion()
        if (next.emissions != recipe.emissions) for (particle in live) particle.triggered = 0L
        if (recipe.spacing != ordered.spacing) {
            distance = distanceAdvance(ordered)
            previousOrigin = null
        }
        variables = ordered.variables.mapValuesTo(linkedMapOf()) { (name, initial) ->
            if (keepsEmitterValue(name, initial, ordered)) variables.getValue(name) else initial
        }
        recipe = ordered
        expressions = compiled
        candidateRegs = null
        variableSlots = variableSlots()
        inputs = RecipeInputReader(compiled, world, ordered.entityQuery, ordered.probes)
        checksKill = ordered.kill.trim() != "false"
        integrationOnly = integrationOnly(ordered)
        refreshNeighbors()
        rebuildLayout()
        // 新的临时槽可能更多：按需扩容已有粒子的寄存器
        registerCount = regSize()
        for (p in live) {
            if (p.regs.size < registerCount) p.regs = p.regs.copyOf(registerCount)
            p.slots = compiled.slots
            p.letCache = null
            p.numericSample = null
        }
        if (motionOutput != null || ranges != null || motion != null) enableRanges(motionOutput)
    }

    /** 每颗的运动只读取自身与本刻已确定的数值输入。 */
    internal val independentMotion: Boolean
        get() = recipe.collision == RecipeCollision.NONE && recipe.probes.isEmpty() &&
            neighbors == null && worldOverrides == 0 && expressions.externalInputs.none { it.needsWorld || it.readsNeighbors }

    private fun refreshNeighbors() {
        neighbors = if (inputs.readsNeighbors || neighborOverrides > 0) ParticleNeighbors(recipe.neighborRadius) else null
    }

    private fun rebuildLayout() {
        listens.fill(false)
        for (rule in recipe.emissions) listens[rule.event.ordinal] = true
    }

    private fun variableSlots() = recipe.emitterUpdate.keys.map { it to expressions.variableSlot(it) }

    private fun writeVariables(regs: DoubleArray) {
        for (index in variableSlots.indices) {
            val (name, slot) = variableSlots[index]
            regs[slot] = variables.getValue(name)
        }
    }

    /** 有没有锚点偏移公式。 */
    val hasOrbit: Boolean get() = expressions.hasOrbit

    /**
     * 求锚点偏移（格）：每 tick 一次，`t` 为发射器运行毫秒，按 partialTick 做帧内插值。
     * 结果写进调用方复用的 out[0..2]；没有公式返回 false。
     */
    fun orbitOffset(out: DoubleArray, partialTick: Float): Boolean {
        if (!expressions.hasOrbit) return false
        expressions.prepareAnchor(ticks * 50.0 + partialTick * 50.0, variables)
        expressions.orbitInto(out)
        return true
    }

    private fun orbitFrame(anchor: RecipeFrame?, out: DoubleArray): RecipeFrame? {
        if (anchor == null || !orbitOffset(out, 0f)) return anchor
        val position = anchor.origin.add(out[0], out[1], out[2])
        return if (ParticleOutput.position(position)) anchor.at(position) else null
    }

    /** 暂停期间经过的锚点行程不参与恢复首刻的扫掠或等距发射。 */
    internal fun resumeSimulation() {
        previousOrigin = null
        distance?.reset()
        if (recipe.follow) for (particle in particles) particle.previousWorldPosition = null
    }

    /** 一颗粒子需要多少个寄存器：热路径含临时槽，慢路径只要固定槽。 */
    private fun regSize(): Int = expressions.fast?.regCount ?: (expressions.slots.map.values.max() + 1)

    /** 旧粒子先推进，再生成本刻的新粒子；新生粒子保留 age=0 的完整首帧。 */
    fun tick(allowBirth: Boolean = true) = tickInFrame(if (allowBirth) RecipeFrame.IDENTITY else null)

    // A newly visible client starts at the source's current time; suspension preserves that clock.
    internal fun startCurveAt(elapsed: Int) {
        if (curve != null) ticks = elapsed.toLong()
    }

    internal fun advanceSuspendedCurve() {
        if (curve != null) ticks++
    }

    internal fun tickInFrame(
        anchor: RecipeFrame?,
        birthBudget: Int = ParticleRecipe.MAX_BIRTHS_PER_TICK,
        orbitOut: DoubleArray? = null,
    ) {
        triggers.clear()
        regions?.begin(frame)
        if (curveExpired) {
            this.frame = anchor
            emitting = false
            particles.forEach { it.alive = false }
            collectRemoved()
            return
        }
        expressions.updateEmitter(ticks * 50.0, variables, emitterOutput)
        val frame = if (orbitOut != null) orbitFrame(anchor, orbitOut) else anchor
        this.frame = frame
        if (emitting && ticks > 0 && liveCurve != null) ParticlePerf.measure(ParticlePerf.CURVE_RESAMPLE) { updateCurve() }
        neighbors?.let(::snapshotNeighbors)
        val fast = expressions.fast
        val parallel = ranges
        val grid = gridMotion
        if (grid != null) {
            val input = regions
            if (input != null) grid.saveStart()
            grid.advance { p ->
                p.age++
                // 共享代表只算原配方。局部作用命中后才为该成员写独立状态。
                advanceFastParticle(p, checkNotNull(fast), inputs, null, compiled = motion)
            }
            if (input != null) grid.applyFields(input, this, checkNotNull(fast))
        }
        val hasDead = when {
            // 代表照常推进。只有同一个输出已持有完整静止端点，且本刻没有区域修正时才免去展开。
            grid != null && regions == null && grid.canReuseEndpoints(motionOutput) -> false
            parallel != null && live.size >= RecipeMotionWorkers.MIN_SIZE -> parallel.run(live.size, grid)
            fast != null -> advanceFast(fast)
            else -> advanceSlow()
        }
        if (grid?.needsExpansion == true) requireIndividualMotion()
        if (hasDead) collectRemoved() else removed.clear()
        if (listens[ParticleEvent.DEATH.ordinal]) for (particle in removed) {
            trigger(ParticleEvent.DEATH, particle, frameOf(particle))
        }
        if (emitting) {
            if (curve == null) emitScheduled(frame, birthBudget)
            else if (frame != null) emitCurve(frame, birthBudget)
        }
        ticks++
    }

    private fun updateCurve() {
        val previous = checkNotNull(curveFrame)
        val next = checkNotNull(liveCurve).sample(ticks * 50.0)
        for (particle in particles) {
            val index = particle.seed.localIndex
            val delta = next.seeds[index].position.subtract(previous.seeds[index].position)
            particle.regs[Reg.X] += delta.x
            particle.regs[Reg.Y] += delta.y
            particle.regs[Reg.Z] += delta.z
        }
        curveFrame = next
    }

    private fun emitCurve(frame: RecipeFrame, budget: Int) {
        val seeds = checkNotNull(curveFrame).seeds
        val stop = minOf(seeds.size.toLong(), cursor + budget)
        while (cursor < stop) {
            spawn(seeds[cursor.toInt()], frame)
            cursor++
        }
    }

    private fun snapshotNeighbors(target: ParticleNeighbors) {
        target.clear()
        for (particle in particles) {
            if (!particle.alive) continue
            val space = inputFrame(particle) ?: continue
            val r = particle.regs
            val position = space.position(particle.x, particle.y, particle.z)
            val velocity = space.velocity(r[Reg.VX], r[Reg.VY], r[Reg.VZ])
            if (ParticleOutput.position(position) && ParticleOutput.position(velocity)) target.add(particle, position, velocity)
        }
    }

    private fun emitScheduled(frame: RecipeFrame?, budget: Int) {
        if (frame == null) {
            previousOrigin = null
            distance?.reset()
            return
        }
        // 发射窗口按运行刻数计：窗口之前只走时钟，窗口之后只停出生，已有粒子继续走寿命。
        if (ticks < recipe.emitFromTick) return
        if (recipe.emitUntilTick >= 0 && ticks >= recipe.emitUntilTick) {
            emitting = false
            return
        }
        val cadence = distance
        if (cadence == null) {
            if (ticks % recipe.interval == 0L) emitBatch(frame, minOf(recipe.rate, budget))
            return
        }
        val previous = previousOrigin
        previousOrigin = frame.origin
        if (previous == null || previous.distanceToSqr(frame.origin) > MAX_EMISSION_STEP * MAX_EMISSION_STEP) {
            cadence.reset()
            return
        }

        spawnPositions.clear()
        cadence.advance(previous, frame.origin, spawnPositions, budget / recipe.rate)
        for (position in spawnPositions) emitBatch(frame.at(position), recipe.rate, frame)
    }

    private fun emitBatch(frame: RecipeFrame, attempts: Int, followerFrame: RecipeFrame = frame) {
        val seeds = recipe.seeds
        val start = if (seeds is ProceduralSamples.Grid) ParticlePerf.start() else 0L
        try {
            val fast = expressions.fast
            val grid = (seeds as? ProceduralSamples.Grid)?.takeIf {
                fast != null && !expressions.acceptsBirthWithoutCheck &&
                    expressions.externalInputs.isEmpty() && recipe.probes.isEmpty()
            }
            repeat(attempts) {
                if (!emitting || live.size >= recipe.maxAlive) return
                val index = (cursor % seeds.size).toInt()
                if (grid != null && fast != null) spawnGridCandidate(grid, index, fast, frame, followerFrame)
                else spawn(seeds[index], frame, followerFrame = followerFrame)
                cursor++
                if (burst && cursor >= seeds.size) emitting = false
            }
        } finally {
            if (seeds is ProceduralSamples.Grid) ParticlePerf.end(ParticlePerf.GRID_BIRTH, start)
        }
    }

    private fun distanceAdvance(recipe: ParticleRecipe) =
        recipe.spacing.takeIf { it > 0.0 }?.let(::DistanceAdvance)

    /** 只求出生公式，刻时间和索引与普通单轮发射一致。 */
    internal fun bakeBurstBirths(anchor: RecipeFrame): List<Particle> {
        for (seed in recipe.seeds) {
            ticks = cursor / recipe.rate * recipe.interval
            spawn(seed, anchor)
            cursor++
        }
        return particles
    }

    /** 在事件位置尝试一轮样本。调用方负责总预算，现存粒子照常推进。 */
    internal fun emitAt(frame: RecipeFrame, event: EventInput, budget: Int): Int {
        var attempts = 0
        for (seed in recipe.seeds) {
            if (attempts >= budget || particles.size >= recipe.maxAlive) break
            spawn(seed, frame, event)
            cursor++
            attempts++
        }
        return attempts
    }

    private fun spawn(
        seed: ParticleSeed, frame: RecipeFrame, event: EventInput? = null, followerFrame: RecipeFrame = frame,
    ) {
        val fast = expressions.fast
        val regs = DoubleArray(registerCount)
        initRegs(regs, seed, cursor)
        val lifetime = curve?.let { (it.duration - ticks).toInt() } ?: recipe.lifetime
        val particle = Particle(cursor, seed, lifetime, regs, expressions.slots)
        particle.birthFrame = frame
        particle.event = event
        val accepted = if (fast != null) spawnFast(fast, particle) else spawnSlow(particle)
        if (accepted) addBornParticle(particle, frame, followerFrame)
    }

    private fun spawnGridCandidate(
        grid: ProceduralSamples.Grid, index: Int, fast: RecipeFast, frame: RecipeFrame, followerFrame: RecipeFrame,
    ) {
        grid.coordinates(index) { x, y, z, u ->
            // Transfer the registers to a particle only after birth validation and filtering.
            val regs = candidateRegs?.apply { fill(0.0) } ?: fast.newRegs().also { candidateRegs = it }
            initRegs(regs, x, y, z, Color.WHITE, u, cursor)
            runFastBirth(fast, regs)
            if (checkFastBirth(fast, regs)) {
                candidateRegs = null
                val seed = ParticleSeed(Vec3(x, y, z), u = u, localIndex = index)
                val particle = Particle(cursor, seed, recipe.lifetime, regs, expressions.slots)
                particle.birthFrame = frame
                particle.initialPosition = particle.position
                addBornParticle(particle, frame, followerFrame)
            }
        }
    }

    private fun addBornParticle(particle: Particle, frame: RecipeFrame, followerFrame: RecipeFrame) {
        val regs = particle.regs
        if (world != null && recipe.follow && recipe.collision != RecipeCollision.NONE) {
            particle.previousWorldPosition = frame.position(particle.x, particle.y, particle.z).takeIf(ParticleOutput::position)
        }
        val lane = regions?.lanes?.get(0)
        val constrain = lane?.constrains == true
        if (!constrain && listens[ParticleEvent.BIRTH.ordinal]) trigger(ParticleEvent.BIRTH, particle, frame)
        if (recipe.follow && followerFrame !== frame) {
            val worldPosition = frame.position(particle.x, particle.y, particle.z)
            val local = followerFrame.localPosition(worldPosition)
            regs[Reg.X] = local.x
            regs[Reg.Y] = local.y
            regs[Reg.Z] = local.z
            regs[RecipeExpressions.DX] = local.x
            regs[RecipeExpressions.DY] = local.y
            regs[RecipeExpressions.DZ] = local.z
            particle.initialPosition = local
        }
        if (constrain) {
            lane.finish(particle, this, particle.x, particle.y, particle.z, birth = true)
            if (listens[ParticleEvent.BIRTH.ordinal]) trigger(ParticleEvent.BIRTH, particle, frameOf(particle))
        }
        live += particle
    }

    private fun inputFrame(particle: Particle): RecipeFrame? =
        if (recipe.follow) frame else particle.birthFrame

    private fun trigger(
        kind: ParticleEvent, particle: Particle, space: RecipeFrame,
        surface: SurfaceHit? = null, incoming: Vec3? = null,
    ) {
        if (!listens[kind.ordinal]) return
        for ((index, rule) in recipe.emissions.withIndex()) {
            if (rule.event != kind || (rule.material != null && surface?.material != rule.material)) continue
            if (rule.surface != null && rule.surface != surface?.kind) continue
            val liquid = surface?.kind == RecipeCollision.LIQUID
            if (rule.decalRadius > 0.0 && !liquid && surface?.kind != RecipeCollision.SOLID) continue
            val bit = 1L shl index
            if (rule.once && particle.triggered and bit != 0L) continue
            if (triggers.size < MAX_EVENTS_PER_TICK) {
                val position = surface?.position ?: space.position(particle.x, particle.y, particle.z)
                val r = particle.regs
                val velocity = incoming ?: space.velocity(r[Reg.VX], r[Reg.VY], r[Reg.VZ])
                if (!ParticleOutput.position(position) || !ParticleOutput.position(velocity)) continue
                triggers += Trigger(rule, EventInput(
                    position, velocity, surface?.normal ?: Vec3.ZERO, surface?.material, rule.decalRadius, rule.wrapDecal, liquid,
                ))
                particle.triggered = particle.triggered or bit
            }
            if (rule.removeParent) particle.alive = false
            if (rule.stopPropagation) break
        }
    }

    // ── 热路径 ────────────────────────────────────────────────────────────────

    /** 由客户端实例批在首次出生后调用。发射、删减和触发器仍留在原线程。 */
    internal fun enableRanges(output: RecipeMotionWorkers.Output? = null) {
        disableRanges()
        motionOutput = output
        val fast = expressions.fast ?: return
        if (live.size < RecipeMotionWorkers.MIN_SIZE || !independentMotion || recipe.follow ||
            recipe.subEmit != null || recipe.emissions.isNotEmpty()) return
        val count = RecipeMotionWorkers.lanes
        val share = count > 1 && motionOverrides == 0 && gridEligible && recipe.seeds is ProceduralSamples.Grid &&
            cursor == live.size.toLong() && output?.supportsGridMotion == true && expressions.externalInputs.isEmpty() &&
            (!emitting || recipe.maxAlive == live.size || recipe.emitUntilTick >= 0 && ticks >= recipe.emitUntilTick)
        val program = fast.tick.program
        val rangesAllowed = program.supportsRanges()
        // 短程序逐颗分片通常不划算。网格可共享行列时，只需推进代表及少量脱离成员。
        val compiled = when {
            rangesAllowed -> RecipeRegisterMotion.bind(program)
            share -> RecipeRegisterMotion.bindShortGrid(program)
            else -> return
        }
        if (share && compiled != null) {
            gridMotion = RecipeGridMotion.bind(recipe, fast, live)
            regions?.lanes?.first()?.projectedBirths?.let { gridMotion?.projectBirths(it) }
            if (gridMotion?.needsExpansion == true) requireIndividualMotion()
        }
        if (!rangesAllowed && gridMotion == null) return
        motion = compiled
        // 覆盖运动的读取器和求值栈需要串行使用。其余成员仍可用原有数值程序。
        if (count <= 1 || motionOverrides > 0) return
        val readers = Array(count) { RecipeInputReader(expressions, null, recipe.entityQuery, emptyList()) }
        val stacks = Array(count) { DoubleArray(fast.tickStack.size) }
        ranges = RecipeMotionWorkers(count, RecipeMotionWorkers.pool) { lane, from, until ->
            val grid = gridMotion
            if (grid != null) {
                val region = regions?.lanes?.get(lane)
                // 密集冲击时，趁刚积分的寄存器还在缓存里直接写出这一段。
                val block = if (grid.independentCount >= live.size / 4) 1024 else until - from
                var begin = from
                while (begin < until) {
                    val end = minOf(until, begin + block)
                    grid.forIndependent(begin, end) { p ->
                        // 本刻刚脱离的成员已和共享代表一起积分过，不能再算一次。
                        if (p.age != grid.age) {
                            if (region != null) region.priorSize = p.regs[Reg.SC]
                            p.age++
                            advanceFastParticle(p, fast, readers[lane], region, stacks[lane], compiled)
                        }
                    }
                    checkNotNull(output).write(this, lane, begin, end)
                    begin = end
                }
                return@RecipeMotionWorkers false
            }
            val reader = readers[lane]
            val stack = stacks[lane]
            val dead = advanceParticles(from, until, lane) { p, region ->
                writeVariables(p.regs)
                advanceFastParticle(p, fast, reader, region, stack, compiled)
            }
            if (!dead) output?.write(this, lane, from, until)
            dead
        }
    }

    internal val motionBackend: String
        get() = when {
            gridMotion != null -> "grid"
            motion != null -> "compiled"
            integrationOnly -> "integrate"
            expressions.fast != null -> "scalar"
            else -> "expressions"
        }

    internal val motionLanes get() =
        if (ranges == null || live.size < RecipeMotionWorkers.MIN_SIZE) 1 else RecipeMotionWorkers.lanes

    internal fun disableRanges() {
        expandGrid()
        motionOutput = null
        ranges = null
        motion = null
    }

    private inline fun advanceParticles(
        from: Int = 0, end: Int = live.size, lane: Int = 0, advance: (Particle, RegionLane?) -> Unit,
    ): Boolean {
        val region = regions?.lanes?.get(lane)
        var hasDead = false
        for (index in from until end) {
            val p = live[index]
            if (p.alive) {
                p.age++
                if (p.lifetime > 0 && p.age >= p.lifetime) p.alive = false
                else {
                    if (region != null) region.priorSize = p.regs[Reg.SC]
                    advance(p, region)
                }
            }
            if (!p.alive) hasDead = true
        }
        return hasDead
    }

    private fun advanceFast(fast: RecipeFast): Boolean = advanceParticles { p, region ->
        val override = p.motionOverride
        if (override == null) {
            writeVariables(p.regs)
            advanceFastParticle(p, fast, inputs, region, compiled = motion)
        } else advanceOverride(p, override, region)
    }

    private fun advanceFastParticle(
        p: Particle, fast: RecipeFast, reader: RecipeInputReader, region: RegionLane?,
        stack: DoubleArray = fast.tickStack,
        compiled: RecipeRegisterMotion? = null,
    ) {
        val r = p.regs
        r[Reg.N] = sampleCount.toDouble()
        r[Reg.T] = ticks * 50.0
        r[RecipeExpressions.AGE] = p.age.toDouble()
        r[RecipeExpressions.PROGRESS] = if (p.lifetime > 0) p.age.toDouble() / p.lifetime else 0.0
        val x = p.x
        val y = p.y
        val z = p.z
        reader.prepare(p, inputFrame(p), neighbors)
        if (compiled != null) compiled.run(r) else fast.tick.program.exec(r, stack, null)
        if (r[fast.base] != 0.0) p.alive = false
        else {
            integrate(region, p, x, y, z, fast.writesX, fast.writesY, fast.writesZ)
            // 网格绑定已拒绝逐刻写外观，出生和每次外部编辑都单独校验。脱离者仍用同一配方。
            if (gridMotion == null) validateParticle(p)
        }
    }

    private fun advanceOverride(p: Particle, override: MotionOverride, region: RegionLane?) {
        if (checksKill) {
            prepare(p)
            if (expressions.kills()) {
                p.alive = false
                return
            }
        }
        val plan = override.expressions
        val fast = plan.fast
        if (fast != null) advanceFastParticle(p, fast, override.inputs, region)
        else {
            prepare(p, expressions = plan, inputs = override.inputs, variables = override.variables)
            applyMotion(p, plan, region)
        }
    }

    private fun spawnFast(fast: RecipeFast, p: Particle): Boolean {
        val regs = p.regs
        inputs.prepare(p, p.birthFrame, neighbors)
        runFastBirth(fast, regs)
        p.initialPosition = p.position
        if (expressions.acceptsBirthWithoutCheck) return true
        inputs.prepare(p, p.birthFrame, neighbors)
        return checkFastBirth(fast, regs)
    }

    private fun runFastBirth(fast: RecipeFast, regs: DoubleArray) {
        writeVariables(regs)
        fast.birth.program.exec(regs, fast.birthStack, null)
        validateRegisters(regs)
        regs[RecipeExpressions.DX] = regs[Reg.X]
        regs[RecipeExpressions.DY] = regs[Reg.Y]
        regs[RecipeExpressions.DZ] = regs[Reg.Z]
    }

    private fun checkFastBirth(fast: RecipeFast, regs: DoubleArray): Boolean {
        // where 在 base，kill 在 base+1
        fast.check.program.exec(regs, fast.checkStack, null)
        return regs[fast.base] != 0.0 && regs[fast.base + 1] == 0.0
    }

    private fun validateParticle(p: Particle) = validateRegisters(p.regs)

    private fun validateRegisters(r: DoubleArray) {
        r[Reg.SC] = ParticleOutput.finiteAppearance(r[Reg.SC], Float.MAX_VALUE.toDouble())
        r[Reg.R] = ParticleOutput.finiteAppearance(r[Reg.R], 1.0)
        r[Reg.G] = ParticleOutput.finiteAppearance(r[Reg.G], 1.0)
        r[Reg.B] = ParticleOutput.finiteAppearance(r[Reg.B], 1.0)
        r[Reg.A] = ParticleOutput.finiteAppearance(r[Reg.A], 1.0)
        r[Reg.GLOW] = ParticleOutput.finiteAppearance(r[Reg.GLOW], 1.0)
        r[Reg.LIGHT] = ParticleOutput.finiteAppearance(r[Reg.LIGHT], 15.0)
        requireLocalized(r[Reg.SC] >= 0.0) { translation("error.expression.scale") }
        requireLocalized(r[Reg.R] in 0.0..1.0) { translation("error.expression.red") }
        requireLocalized(r[Reg.G] in 0.0..1.0) { translation("error.expression.green") }
        requireLocalized(r[Reg.B] in 0.0..1.0) { translation("error.expression.blue") }
        requireLocalized(r[Reg.A] in 0.0..1.0) { translation("error.expression.alpha") }
        requireLocalized(r[Reg.LIGHT] in 0.0..15.0) { translation("error.expression.light") }
        requireLocalized(r[Reg.SC].toFloat().isFinite()) { translation("error.render.scale_range") }
    }

    // ── 解释器回退路径 ────────────────────────────────────────────────────────

    // init 后没有逐刻公式时无需逐颗填充解释器。冲击和初速度仍须按原规则积分。
    private fun integrationOnly(r: ParticleRecipe): Boolean = preferFast &&
        r.phases != null && r.phases.tickLets.isEmpty() && r.motion.isEmpty() && r.lets.isEmpty() &&
        r.kill.trim() == "false" && r.probes.isEmpty() && r.collision == RecipeCollision.NONE &&
        expressions.externalInputs.none { it.needsWorld || it.readsNeighbors }

    private fun advanceSlow(): Boolean {
        if (integrationOnly) return advanceParticles { p, region ->
            val override = p.motionOverride
            if (override != null) advanceOverride(p, override, region)
            else {
                integrate(region, p, p.x, p.y, p.z, false, false, false)
                validateParticle(p)
            }
        }
        val numeric = expressions.numeric
        val count = sampleCount
        val time = ticks * 50.0
        return advanceParticles { p, region ->
            val override = p.motionOverride
            if (override != null) advanceOverride(p, override, region)
            else if (numeric == null || !advanceNumeric(p, numeric, count, time, region)) {
                formulaExecutionCounts?.let {
                    it.interpretedUpdates++
                    if (numeric != null) it.generatedReplays++
                }
                prepare(p)
                if (expressions.kills()) p.alive = false
                else {
                    if (recipe.phases != null) expressions.prepareTick(p.initBindings)
                    applyMotion(p, expressions, region)
                }
            }
        }
    }

    private fun advanceNumeric(p: Particle, numeric: RecipeNumericProgram, count: Int, time: Double, region: RegionLane?): Boolean {
        val x = p.x
        val y = p.y
        val z = p.z
        if (!numeric.write(p, count, time)) return false
        integrate(region, p, x, y, z, expressions.writesMotionX, expressions.writesMotionY, expressions.writesMotionZ)
        validateParticle(p)
        return true
    }

    private fun applyMotion(p: Particle, plan: RecipeExpressions, region: RegionLane?) {
        val x = p.x
        val y = p.y
        val z = p.z
        plan.writeParticleOutputs(plan.motion, p.regs)
        integrate(region, p, x, y, z, plan.writesMotionX, plan.writesMotionY, plan.writesMotionZ)
        validateParticle(p)
    }

    private fun spawnSlow(p: Particle): Boolean {
        val regs = p.regs
        val program = expressions.numeric
        val numeric = program?.write(p, sampleCount, ticks * 50.0) == true
        if (!numeric) {
            formulaExecutionCounts?.let {
                it.interpretedBirths++
                if (program != null) it.generatedReplays++
            }
            prepare(p, p.birthFrame)
            if (recipe.phases != null) p.initBindings = expressions.captureInit()
            expressions.writeParticleOutputs(expressions.birth, regs)
        }
        validateParticle(p)
        p.initialPosition = p.position
        regs[RecipeExpressions.DX] = p.initialPosition.x
        regs[RecipeExpressions.DY] = p.initialPosition.y
        regs[RecipeExpressions.DZ] = p.initialPosition.z
        if (numeric || expressions.acceptsBirthWithoutCheck) return true
        prepare(p, p.birthFrame)
        return expressions.accepts() && !expressions.kills()
    }

    /** Copies presentation defaults and writes overrides without changing the particle registers. */
    internal fun frameValuesInto(p: Particle, partialTick: Float, out: DoubleArray): Int {
        p.regs.copyInto(out, Reg.X, Reg.X, Reg.SC + 1)
        if (expressions.frame.isEmpty()) return 0
        val timeMs = (maxOf(0, ticks - 1) + partialTick.coerceIn(0f, 1f).toDouble()) * 50.0
        prepare(p, timeMs = timeMs)
        expressions.prepareFrame(p.initBindings)
        val written = expressions.writeFrameOutputs(out)
        for (slot in Reg.R..Reg.A) {
            if (written and (1 shl slot) == 0) continue
            val value = ParticleOutput.finiteAppearance(out[slot], 1.0)
            requireLocalized(value in 0.0..1.0) { translation("error.command.v2.color_range") }
            out[slot] = value
        }
        if (written and (1 shl Reg.SC) != 0) {
            val value = ParticleOutput.finiteAppearance(out[Reg.SC], Float.MAX_VALUE.toDouble())
            requireLocalized(value >= 0.0 && value.toFloat().isFinite()) { translation("error.expression.scale") }
            out[Reg.SC] = value
        }
        return written
    }

    internal fun frameValues(p: Particle, partialTick: Float): Map<String, Double> {
        val out = DoubleArray(Reg.SC + 1)
        val written = frameValuesInto(p, partialTick, out)
        return buildMap {
            for ((name, slot) in Reg.ATTR_SLOTS) {
                if (written and (1 shl slot) != 0) put(name, out[slot])
            }
        }
    }

    internal fun frameOf(p: Particle): RecipeFrame = if (recipe.follow) frame ?: p.birthFrame else p.birthFrame

    /** 快慢路径用同一积分，显式写位置的轴仍参与碰撞。 */
    private fun integrate(
        region: RegionLane?, p: Particle, oldX: Double, oldY: Double, oldZ: Double,
        writesX: Boolean, writesY: Boolean, writesZ: Boolean,
    ) {
        val r = p.regs
        r[Reg.VX] += r[RecipeExpressions.AX]
        r[Reg.VY] += r[RecipeExpressions.AY]
        r[Reg.VZ] += r[RecipeExpressions.AZ]
        if (region?.accelerates == true) region.accelerate(p, frameOf(p), oldX, oldY, oldZ)
        if (!writesX) r[Reg.X] = oldX + r[Reg.VX]
        if (!writesY) r[Reg.Y] = oldY + r[Reg.VY]
        if (!writesZ) r[Reg.Z] = oldZ + r[Reg.VZ]

        region?.finish(p, this, oldX, oldY, oldZ)

        val mode = recipe.collision
        if (mode == RecipeCollision.NONE) {
            p.previousWorldPosition = null
            return
        }
        val query = world ?: return
        if (recipe.follow && frame == null) {
            p.previousWorldPosition = null
            return
        }

        val space = frameOf(p)
        val from = p.previousWorldPosition ?: space.position(oldX, oldY, oldZ)
        val to = space.position(p.x, p.y, p.z)
        val incoming = space.velocity(r[Reg.VX], r[Reg.VY], r[Reg.VZ])
        if (!ParticleOutput.position(from) || !ParticleOutput.position(to) || !ParticleOutput.position(incoming)) {
            p.previousWorldPosition = to.takeIf(ParticleOutput::position)
            return
        }
        val contact = solveMovement(p, query, space, from, to, incoming)
        p.previousWorldPosition = contact?.position ?: to
        if (contact == null) return
        val position = space.localPosition(contact.position)
        val localVelocity = space.localVelocity(contact.velocity)
        r[Reg.X] = position.x
        r[Reg.Y] = position.y
        r[Reg.Z] = position.z
        r[Reg.VX] = localVelocity.x
        r[Reg.VY] = localVelocity.y
        r[Reg.VZ] = localVelocity.z
    }

    private fun solveMovement(
        particle: Particle, world: ParticleWorld, space: RecipeFrame,
        from: Vec3, to: Vec3, incoming: Vec3,
    ): CollisionMath.Response? {
        var start = from
        var end = to
        var speed = incoming
        var remaining = 1.0
        var last: CollisionMath.Response? = null
        val reportsContacts = listens[ParticleEvent.CONTACT.ordinal]
        repeat(recipe.collisionSteps) {
            val hit = CollisionMath.resolve(
                recipe.collision, world, start, end, speed, recipe.bounce, recipe.friction,
                includeMaterial = reportsContacts, halfSize = recipe.collisionHalfSize,
            ) ?: return last?.copy(position = end)
            last = hit
            val delta = end.subtract(start)
            if (reportsContacts && delta.dot(hit.surface.normal) < 0.0) {
                trigger(ParticleEvent.CONTACT, particle, space, hit.surface, delta.scale(1.0 / remaining))
                if (!particle.alive) return hit
            }
            if (recipe.collisionSteps == 1) return hit
            val fraction = (start.distanceTo(hit.surface.center) / delta.length()).coerceIn(0.0, 1.0)
            remaining *= 1.0 - fraction
            speed = hit.velocity
            start = hit.position
            end = start.add(speed.scale(remaining))
            if (remaining < 1e-8 || speed.lengthSqr() == 0.0) return hit
        }
        return last
    }

    private fun storeOutputs(registers: DoubleArray, outputs: Map<String, Double>) {
        for ((name, value) in outputs) registers[expressions.outputSlot(name) ?: continue] = value
    }

    /** 域查询写入复用表，粒子自身属性由配方直接读取寄存器。 */
    private fun prepare(
        p: Particle, space: RecipeFrame? = inputFrame(p),
        expressions: RecipeExpressions = this.expressions, inputs: RecipeInputReader = this.inputs,
        neighbors: ParticleNeighbors? = this.neighbors,
        variables: Map<String, Double> = this.variables,
        timeMs: Double = ticks * 50.0,
    ) {
        attrMap.clear()
        inputs.readInto(p, space, neighbors, attrMap)
        expressions.prepareParticle(attrMap, p, sampleCount, timeMs, variables)
    }

    /** 写一颗粒子的初值：属性、本刻输入与 state（寄存器数组本身已清零）。 */
    private fun initRegs(regs: DoubleArray, seed: ParticleSeed, index: Long) =
        initRegs(regs, seed.position.x, seed.position.y, seed.position.z, seed.color, seed.u, index)

    private fun initRegs(regs: DoubleArray, x: Double, y: Double, z: Double, color: Color, u: Double, index: Long) {
        regs[Reg.X] = x
        regs[Reg.Y] = y
        regs[Reg.Z] = z
        regs[Reg.R] = color.r.toDouble()
        regs[Reg.G] = color.g.toDouble()
        regs[Reg.B] = color.b.toDouble()
        regs[Reg.A] = color.a.toDouble()
        regs[Reg.SC] = 1.0
        regs[Reg.GLOW] = if (recipe.visual.glowing) 1.0 else 0.0
        regs[Reg.LIGHT] = recipe.visual.lightLevel.toDouble()
        regs[Reg.I] = index.toDouble()
        regs[Reg.N] = sampleCount.toDouble()
        regs[Reg.T] = ticks * 50.0
        regs[RecipeExpressions.U] = u
        regs[RecipeExpressions.DT] = 1.0
        regs[RecipeExpressions.LIFE] = recipe.lifetime.toDouble()
        regs[RecipeExpressions.DX] = x
        regs[RecipeExpressions.DY] = y
        regs[RecipeExpressions.DZ] = z
        regs[RecipeExpressions.SX] = x
        regs[RecipeExpressions.SY] = y
        regs[RecipeExpressions.SZ] = z
        for ((name, value) in recipe.state) regs[expressions.stateSlot(name)] = value
    }

    /** 对选中的现存成员执行一次修改或删除，不改变以后出生的粒子。 */
    fun edit(predicate: String, changes: Map<String, String>, remove: Boolean): Int =
        prepareEdit(predicate, changes, remove)()

    internal fun prepareEdit(
        predicate: String, changes: Map<String, String>, remove: Boolean, beforeWrite: (() -> Unit)? = null,
    ): () -> Int {
        val plan = recipe.copy(lets = recipe.lets, birth = changes, motion = emptyMap(), where = predicate, kill = "false")
        val edit = plan.validatedExpressions(preferFast = false)
        // 出生前仍要校验公式，但不能通过收集死粒子或邻居快照提前交出成员。
        if (live.isEmpty()) return { removed.clear(); 0 }
        val appearanceOnly = edit.birth.all { group ->
            group.registers.all { it in Reg.R..Reg.A || it in Reg.SC..Reg.LIGHT }
        }
        val selected = arrayListOf<Pair<Particle, Map<String, Double>>>()
        val scratch = if (remove) null else DoubleArray(registerCount)
        forSelected(edit) { p ->
            if (scratch == null) {
                selected += p to emptyMap()
            } else {
                // 整组选区通过后才能移交、拆分或写寄存器。只在临时数组上预检，右值只求一次。
                val outputs = edit.evaluate(edit.birth)
                p.regs.copyInto(scratch, Reg.R, Reg.R, Reg.LIGHT + 1)
                storeOutputs(scratch, outputs)
                validateRegisters(scratch)
                selected += p to outputs
            }
        }
        return {
            // 多来源替换会先准备全部选择。只有实际提交的非空选择才需要移交成员。
            if (selected.isNotEmpty()) {
                beforeWrite?.invoke()
                motionOutput?.invalidatePendingFrame()
                if (remove) requireIndividualMotion()
            }
            for ((p, outputs) in selected) {
                if (remove) {
                    p.alive = false
                } else {
                    if (!appearanceOnly) gridMotion?.detach(p.index.toInt())
                    storeOutputs(p.regs, outputs)
                    if ("pos.x" in outputs || "pos.y" in outputs || "pos.z" in outputs) p.previousWorldPosition = null
                    validateParticle(p)
                    if (outputs.isNotEmpty()) gridMotion?.edited(p)
                }
            }
            if (gridMotion?.needsExpansion == true) requireIndividualMotion()
            if (gridMotion == null) collectRemoved() else removed.clear()
            selected.size
        }
    }

    /** 选中时绑定当前公式上下文。null 恢复来源运动，空映射只保留积分。 */
    fun motionWhere(predicate: String, motion: Map<String, String>?): Int = prepareMotionWhere(predicate, motion)()

    internal fun prepareMotionWhere(predicate: String, motion: Map<String, String>?): () -> Int {
        val plan = motionSelection(recipe, predicate, motion)
        plan.validate()
        val selector = RecipeExpressions(plan.copy(motion = emptyMap()), preferFast = false)
        val selected = arrayListOf<Particle>()
        forSelected(selector) { selected.add(it) }
        if (selected.isEmpty()) return { 0 }

        val override = motion?.let {
            val captured = variables.toMap()
            val compiled = RecipeExpressions(plan.copy(where = "true", variables = captured, emitterUpdate = emptyMap()), preferFast)
            MotionOverride(compiled, RecipeInputReader(compiled, world, recipe.entityQuery, recipe.probes), captured)
        }
        val size = override?.expressions?.fast?.regCount ?: 0
        return {
            for (particle in selected) {
                countOverride(particle.motionOverride, -1)
                particle.motionOverride = override
                countOverride(override, 1)
                if (particle.regs.size < size) particle.regs = particle.regs.copyOf(size)
            }
            if ((neighbors != null) != (inputs.readsNeighbors || neighborOverrides > 0)) refreshNeighbors()
            if (motionOutput != null || ranges != null || motion != null) enableRanges(motionOutput)
            selected.size
        }
    }

    private fun countOverride(value: MotionOverride?, delta: Int) {
        if (value == null) return
        motionOverrides += delta
        if (value.inputs.readsNeighbors) neighborOverrides += delta
        if (value.readsWorld) worldOverrides += delta
    }

    /** 选区在绑定时冻结。索引随出生单调递增，删除成员不改变其余成员的编号。 */
    internal fun regionIndices(predicate: String): LongArray {
        val plan = motionSelection(recipe, predicate, null)
        plan.validate()
        val selector = RecipeExpressions(plan, preferFast = false)
        val indices = LongArray(live.size)
        var count = 0
        forSelected(selector) { indices[count++] = it.index }
        return if (count == indices.size) indices else indices.copyOf(count)
    }

    private inline fun forSelected(selector: RecipeExpressions, action: (Particle) -> Unit) {
        val reader = RecipeInputReader(selector, world, recipe.entityQuery, recipe.probes)
        val selectionNeighbors = if (reader.readsNeighbors) ParticleNeighbors(recipe.neighborRadius).also(::snapshotNeighbors) else null
        val filter = if (preferFast && live.size >= 1024) selector.selectionFilter() else null
        val grid = gridMotion
        val range = if (grid != null && filter != null) selector.selectionRange(sampleCount) else live.indices
        val candidates = if (grid != null) filter?.gridCandidates(grid) else null
        var next = candidates?.nextSetBit(range.first) ?: range.first
        while (next >= 0 && next <= range.last) {
            val i = next
            next = candidates?.nextSetBit(i + 1) ?: (i + 1)
            val particle = grid?.current(i) ?: live[i]
            if (!particle.alive) continue
            if (filter != null) {
                if (!filter.accepts(particle, sampleCount, ticks * 50.0)) continue
                // 删除和持续覆盖只需要成员身份。一次性编辑仅为命中成员准备右值输入。
                if (selector.birth.isNotEmpty()) prepare(particle, expressions = selector, inputs = reader)
            } else {
                prepare(particle, expressions = selector, inputs = reader, neighbors = selectionNeighbors)
                if (!selector.accepts()) continue
            }
            action(particle)
        }
    }

    private fun collectRemoved() {
        removed.clear()
        particles.removeAll {
            if (it.alive) false else {
                countOverride(it.motionOverride, -1)
                removed.add(it)
            }
        }
        if (neighbors != null && !inputs.readsNeighbors && neighborOverrides == 0) neighbors = null
        // 删除最后一个带选区运动的成员，与显式清除它的覆盖一样可恢复分片。
        if (motionOutput != null && ranges == null && particles.size >= RecipeMotionWorkers.MIN_SIZE &&
            motionOverrides == 0 && removed.any { it.motionOverride != null }) {
            enableRanges(motionOutput)
        }
    }

    companion object {
        internal fun motionSelection(recipe: ParticleRecipe, predicate: String, motion: Map<String, String>?): ParticleRecipe =
            recipe.copy(birth = emptyMap(), motion = motion.orEmpty(), where = predicate, kill = "false", orbit = "")

        private const val MAX_EVENTS_PER_TICK = 65_536

        /** 瞬移保护：单刻位移超过该距离时按传送处理，丢掉这一段的里程发射，避免沿传送路径铺满粒子。 */
        internal const val MAX_EMISSION_STEP = 64.0

        internal fun requireCadence(recipe: ParticleRecipe, burst: Boolean) {
            requireLocalized(!burst || recipe.spacing == 0.0) { translation("error.recipe.distance_burst") }
            requireLocalized(!burst || recipe.simulationRange == 0.0) { translation("error.recipe.simulation_burst") }
        }

        /** 进入范围时保留一段回差，避免镜头在边界来回抖动时频繁重建。 */
        internal fun outsideSimulationRange(range: Double, anchor: Vec3?, observer: Vec3, suspended: Boolean): Boolean {
            if (range == 0.0) return false
            if (anchor == null) return suspended
            val threshold = if (suspended) range * 0.9 else range
            return anchor.distanceToSqr(observer) > threshold * threshold
        }

        /** 假定全部样本通过，计入存活上限、发射间隔和发射窗口起点，给服务端一个安全回收上界。 */
        fun retirementBudget(r: ParticleRecipe): Long {
            requireLocalized(r.lifetime > 0) { translation("error.recipe.unbounded_reclaim") }
            val batch = minOf(r.rate, r.maxAlive)
            return r.emitFromTick.toLong() +
                ((r.seeds.size.toLong() + batch - 1) / batch) * r.interval +
                ((r.seeds.size - 1L) / r.maxAlive + 1L) * r.lifetime + 4L
        }

        /** 粒子死亡后，服务端仍保留可清除拖尾的配方句柄。 */
        fun detachedTrailBudget(recipe: ParticleRecipe): Long {
            val linger = recipe.visual.trailStyle.lingerTicks.takeIf { recipe.visual.trailTicks > 0 } ?: 0
            val childBudget = recipe.emissions.maxOfOrNull { rule ->
                val child = rule.child
                if (child.visual.trailTicks > 0 && child.visual.trailStyle.lingerTicks > 0)
                    retirementBudget(child) + child.visual.trailStyle.lingerTicks else 0L
            } ?: 0L
            return maxOf(linger.toLong(), childBudget)
        }
    }
}
