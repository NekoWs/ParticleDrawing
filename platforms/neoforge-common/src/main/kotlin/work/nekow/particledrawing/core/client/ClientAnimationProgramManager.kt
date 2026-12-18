package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.platform.PlatformCompat
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.morph.MorphRuntime
import work.nekow.particledrawing.animation.morph.MorphSample
import work.nekow.particledrawing.animation.morph.MorphSlot
import work.nekow.particledrawing.animation.morph.MorphSlotFormulas
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import work.nekow.particledrawing.render.ParticleOutput
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.platform.toMinecraft
import work.nekow.particledrawing.animation.script.CompiledExpression
import work.nekow.particledrawing.animation.script.GroupFormulaInputs
import work.nekow.particledrawing.animation.script.InputKey
import work.nekow.particledrawing.animation.script.evaluate
import work.nekow.particledrawing.api.EntityProp
import work.nekow.particledrawing.api.Orient
import work.nekow.particledrawing.api.WorldProp
import work.nekow.particledrawing.animation.program.AnimInstruction
import work.nekow.particledrawing.animation.program.EntityBinding
import work.nekow.particledrawing.animation.program.PivotRef
import work.nekow.particledrawing.animation.program.finiteDurationMs
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.ProgramCompletePayload
import work.nekow.particledrawing.util.rotateAround
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import work.nekow.particledrawing.diagnostics.DiagnosticLevel
import work.nekow.particledrawing.diagnostics.Diagnostics
import work.nekow.particledrawing.i18n.translation

// 客户端动画程序运行时：解释 AnimInstruction 指令流并直写渲染。
// 组级状态（pivot/pathOffset/scaleMul/pulseMul/fade 因子）+ 粒子级相对轴心的偏移 rel；
// 旋转按每帧增量累加到 rel，表达式每 tick 求值，再按世界坐标或组锚点局部坐标落地。
internal object ClientAnimationProgramManager {

    private val LOGGER = com.mojang.logging.LogUtils.getLogger()

    private val entityByUuid = ConcurrentHashMap<UUID, Entity>()
    @JvmStatic
    fun onEntityJoin(entity: Entity) {
        entityByUuid[entity.uuid] = entity
    }
    @JvmStatic
    fun onEntityLeave(entity: Entity) {
        entityByUuid.remove(entity.uuid, entity)
    }

    // 找实体：本地玩家 → 缓存（校验存活与维度）→ 全局注册表直查 → 渲染列表兜底
    internal fun findEntity(uuid: UUID): Entity? {
        val mc = Minecraft.getInstance()
        mc.player?.let { if (it.uuid == uuid) return it }
        entityByUuid[uuid]?.let { cached ->
            if (cached.isAlive && cached.level() === mc.level) return cached
            LOGGER.warn(translation("log.program.entity_cache").resolve(), uuid)
            entityByUuid.remove(uuid, cached)
        }
        val level = mc.level ?: return null
        // 实体全局注册表 O(1) 直查，覆盖尚未进入渲染列表的实体
        PlatformCompat.clientEntityByUuid(level, uuid)?.let { entityByUuid[uuid] = it; return it }
        for (e in level.entitiesForRendering()) {
            if (e.uuid == uuid) { entityByUuid[uuid] = e; return e }
        }
        return null
    }

    /** 粒子静态基态。 */
    private class PState(
        val baseR: Float, val baseG: Float, val baseB: Float, val baseA: Float,
        val baseScale: Float,
        var rel: Vec3,
        val heightRatio: Float,
    ) {
        var morphSize: Float? = null
    }

    /** 指令槽位：首用快照。 */
    private class Slot(val ins: AnimInstruction) {
        var applied = false
        var snapPathOffset: Vec3 = Vec3.ZERO          // 平移类：应用前组位移
        val rotation = RotationSlot()                 // 旋转类：角度累加账本
        var rotationAxis: Vec3? = null                // 最近一次已应用的旋转轴
        var rotationTotal: Double = 0.0               // 最近一次已应用的总角度
        val scale = ScaleLedger()                     // 缩放类：执行起点倍率账本
        var driftScale = 0f                           // MoveEach：本帧的「沿各自偏移方向」倍率
    }

    /** 一个正在渐变的变量：从 [from] 缓动到 [to]，[startMs] 为首帧（程序相对毫秒）。 */
    private class VarEase(
        val from: Double,
        val to: Double,
        val durationMs: Int,
        val easing: EasingType,
        var startMs: Long = -1L,
    )

    private class Program(
        /** 程序 id（= 粒子组 id）。 */
        val animationId: UUID,
        val particleIds: List<UUID>,
        /** 程序启动时的轴心；迟到成员的 rel 以它为基准。 */
        val initialPivot: Vec3,
        val anchorOffset: Long,
        /** 程序原始起点（服务端 gameTime）；迟到补发时仍保留它，不能用接收时刻替代。 */
        val startAnchor: Long,
        val states: MutableMap<UUID, PState>,
    ) {
        val memberIds = particleIds.toHashSet()
        val slots = ArrayList<Slot>()
        // 轴心
        var pivotFixed: Vec3 = Vec3.ZERO
        var pivotEntity: EntityBinding? = null
        var pivotEntityOffset: Vec3 = Vec3.ZERO
        var pivotEntityLocal = false

        // 组级动画状态
        var pathOffset: Vec3 = Vec3.ZERO
        var pulseMul = 1f
        var scaleMul = 1f                              // ScaleBy 当前倍率
        var recolor: Recolor? = null
        var fadeInStart = -1L; var fadeInDur = 0; var fadeInEase = EasingType.EASE_OUT
        var fadeOutStart = -1L; var fadeOutDur = 0; var fadeOutEase = EasingType.EASE_IN
        var continuousFrozenMs: Long? = null

        // 实体注册表 / 变量 / 表达式
        val entityBindings = ArrayList<EntityBinding>()
        val vars = LinkedHashMap<String, Double>()
        var expressionCode: String? = null
        var expressionLocal = false
        var anchorHidden = false
        var expressionStartMs = 0L

        var morph: MorphRuntime? = null
        /** 渲染循环复用：每颗粒子只查一次形变表，避免 position/yaw/pitch 各查一遍。 */
        val morphSample = MorphSample()
        var activeMorph: AnimInstruction.Morph? = null

        /** 表达式自己的有限时长终点（程序相对毫秒）；-1 = 一直求值。 */
        var expressionEndMs: Long = -1L
        var expressionFrameHeld = false
        var compiled: CompiledExpression? = null

        // 可移动轴心：BindPivot(Movable) 绑定，位置走 ProgramAnchorPayload 逐 tick 更新
        var movableAnchor = false
        var movableOrientLocal = true
        var anchorPos: Vec3 = Vec3.ZERO
        var anchorPrev: Vec3 = Vec3.ZERO
        var anchorVelocity: Vec3 = Vec3.ZERO
        var anchorSampleNanos: Long = 0L
        /** 本 tick 是否让粒子位置跳变（瞬移/断流刚恢复）。 */
        var anchorSnapPending = false

        /** 有限指令的最晚结束时刻（程序相对毫秒）；-1 = 没有有限指令。 */
        var instructionEndMs: Long = -1L

        /**
         * 已经走完、但还没上报的变量缓动终点：缓动到点即从 [varEases] 摘掉，
         * 留这一笔是为了在 [COMPLETION_MARGIN_MS] 的桥接余量里仍能判到账本终点。
         */
        var completedVarEndMs: Long = -1L

        /** 上一次上报的账本终点：账本再往后延（追加指令 / 重定向缓动）就允许再报一次。 */
        var reportedEndMs: Long = -1L

        /** 渐变中的变量：名字 → 目标与进度。 */
        val varEases = HashMap<String, VarEase>()

        /** 名字 -> 注册序号（公式 getter 参数解析用）。 */
        val handleIndexByName: Map<String, Int>
            get() = entityBindings.withIndex().associate { it.value.handle to it.index }

        // 被动输入：编译期发现的「合成变量名 → 输入键」需求清单。
        // 每 tick 只采样被引用的值；速度按相邻 tick 位置差分，同 tick 内不重复计差。
        var extNames: Array<String> = emptyArray()
        var requiredKeys: List<InputKey> = emptyList()
        var latestInputs: Map<String, Double> = emptyMap()
        var prevPos: Map<UUID, Vec3> = emptyMap()
        var currentPos = HashMap<UUID, Vec3>()
        val sampledEntities = HashMap<Int, Entity?>()
        val sampledInputs = HashMap<InputKey, Double>()
        var lastSampleGameTime = Long.MIN_VALUE

        /** 输入实体连续解析失败的采样次数，成功解析即清零。 */
        var missStreak = 0

        // 求值缓冲
        var extVals = DoubleArray(0)
        var regs = DoubleArray(0)
        var stack = DoubleArray(0)
        val out = DoubleArray(8)
    }

    /** 同时运行的编排程序上限。 */
    private const val MAX_PROGRAMS = 512

    private val programs = ConcurrentHashMap<UUID, Program>()

    /** 空程序巡检的节拍计数（每 [PRUNE_INTERVAL_TICKS] tick 走一次全量探活）。 */
    private var pruneCounter = 0

    private const val PRUNE_INTERVAL_TICKS = 40

    /** 程序变量名的长度上限；已在册的名字不受限，只有新名字会被挡下。 */
    private const val MAX_VAR_NAME_LENGTH = 64

    fun arm(
        programId: UUID,
        particleIds: List<UUID>,
        anchorGameTime: Long,
        programStartGameTime: Long,
        initialPivot: Vec3,
        entitiesIn: List<EntityBinding>,
        varsIn: Map<String, Double>,
        instructions: List<AnimInstruction>,
    ) {
        if (!programs.containsKey(programId) && programs.size >= MAX_PROGRAMS) {
            LOGGER.warn(translation("log.program.limit", MAX_PROGRAMS).resolve())
            return
        }
        val level = Minecraft.getInstance().level
        val p = Program(
            programId,
            particleIds,
            initialPivot,
            anchorGameTime - (level?.gameTime ?: 0L),
            programStartGameTime,
            HashMap(),
        )
        p.pivotFixed = initialPivot
        p.entityBindings.addAll(entitiesIn)
        for ((k, v) in varsIn) p.vars[k] = v

        ClientParticleEngine.instance()?.let { engine ->
            for (id in particleIds) addState(p, engine, id)
        }
        // 程序按可见成员投递：这里允许只有部分成员有状态；其余成员出生时由
        // onParticleSpawned 补挂，不重复入场也不改全局 i/n 顺序。
        if (p.states.isEmpty()) {
            LOGGER.debug(
                "[ParticleDrawing] program {} armed before members are visible ({} ids); waiting for late spawns",
                programId, particleIds.size,
            )
        }
        for (ins in instructions) addInstruction(p, ins)
        programs[programId] = p
    }


    /**
     * 迟到/重新可见成员：按当前程序时间补挂状态。
     *
     * 已应用过的旋转一次性补到 rel；缩放、轴心和平移仍由下一帧的当前值统一施加，
     * 因此不会重播入场、也不会回到满尺寸。表达式模式直接按当前 t 求值。
     */
    fun onParticleSpawned(programId: UUID, particleId: UUID) {
        val p = programs[programId] ?: return
        if (particleId !in p.memberIds || p.states.containsKey(particleId)) return
        val engine = ClientParticleEngine.instance() ?: return
        addState(p, engine, particleId)
    }

    /** 粒子离开视野/销毁：去掉它的状态；程序本身由 pruneDeadPrograms 收尾。 */
    fun onParticleRemoved(particleId: UUID) {
        if (programs.isEmpty()) return
        for (p in programs.values) p.states.remove(particleId)
    }

    private fun addState(p: Program, engine: ClientParticleEngine, particleId: UUID): Boolean {
        val s = engine.snapshot(particleId) ?: return false
        val ratio = if (s.scale > 0f) s.height / s.scale else 1f
        val st = PState(s.r, s.g, s.b, s.a, s.scale, s.position.subtract(p.initialPivot), ratio)
        for (slot in p.slots) {
            val axis = slot.rotationAxis ?: continue
            if (slot.rotationTotal != 0.0) {
                st.rel = st.rel.rotateAround(axis, slot.rotationTotal)
            }
        }
        p.states[particleId] = st
        // 既有粒子从旧组改挂到新组：新程序接管后，旧程序不再写这颗粒子。
        for ((otherId, other) in programs) {
            if (otherId != p.animationId) other.states.remove(particleId)
        }
        // 组重着色进行到一半时补挂：从当前合成色继续到目标，不在出生帧硬跳满色。
        p.recolor?.let { rc ->
            val now = programNowMs(p)
            val k = if (now == null) 0f else eased(rc.ease, progress(now - rc.startMs, rc.durationMs))
            rc.from[particleId] = floatArrayOf(
                lerp(s.r, rc.r, k),
                lerp(s.g, rc.g, k),
                lerp(s.b, rc.b, k),
                lerp(s.a, rc.a, k),
            )
        }
        return true
    }

    fun append(programId: UUID, instructions: List<AnimInstruction>) {
        val p = programs[programId] ?: return
        for (ins in instructions) addInstruction(p, ins)
    }

    /**
     * 热更程序变量：expr 为公式，求值环境 = 其余变量 + 被动输入当前值。
     * 公式里的 get_* 调用先重写为合成变量再求值；求值失败则放弃热更。
     */
    fun setVariable(programId: UUID, name: String, expr: String) {
        val p = programs[programId] ?: return
        if (name !in p.vars && name.length > MAX_VAR_NAME_LENGTH) {
            LOGGER.warn(
                translation("log.program.variable_limit").resolve(),
                name.length, MAX_VAR_NAME_LENGTH, name,
            )
            return
        }
        val v = evaluateVar(p, name, expr) ?: return
        val hadCode = p.expressionCode != null
        // 立即赋值取消同名的渐变（后到的指令说了算）
        p.varEases.remove(name)
        p.vars[name] = v
        // 变量名集合可能扩大：表达式指令的 externals 布局需随之重建
        if (hadCode) recompileExpression(p) else prepareExpressionBuffers(p)
    }

    /** 变量公式使用当前变量和被动输入。失败时保留原值，并记录组和变量名。 */
    private fun evaluateVar(p: Program, name: String, expr: String): Double? = try {
        val inputs = GroupFormulaInputs(p.handleIndexByName)
        val expression = inputs.expression(expr)
        val scope = HashMap<String, Any>(p.vars)
        scope.putAll(sampleInputs(p, inputs.names, inputs.keys))
        val value = evaluate(expression, scope)
        require(value.isFinite()) { translation("error.expression.nonfinite").resolve() }
        value
    } catch (error: RuntimeException) {
        Diagnostics.report(DiagnosticLevel.WARN, "program.variable",
            "Group ${p.animationId}, variable $name: ${expr.take(512)}", error)
        null
    }

    /** 每 tick 推进渐变中的变量（到点即从表里摘掉，值停在目标上）。 */
    private fun applyVarEases(p: Program, now: Long) {
        if (p.varEases.isEmpty()) return
        val it = p.varEases.entries.iterator()
        while (it.hasNext()) {
            val (name, ease) = it.next()
            if (ease.startMs < 0L) ease.startMs = now
            val k = progress(now - ease.startMs, ease.durationMs)
            p.vars[name] = ease.from + (ease.to - ease.from) * eased(ease.easing, k).toDouble()
            if (k >= 1f) {
                // 终点留账，上报那一 tick 才用得上
                val end = ease.startMs + ease.durationMs
                if (end > p.completedVarEndMs) p.completedVarEndMs = end
                it.remove()
            }
        }
    }

    /**
     * 某个变量此刻的值：正在渐变就按当前程序时钟求旧曲线的值，否则取静态快照。
     */
    private fun currentVarValue(p: Program, name: String, now: Long): Double? {
        val ease = p.varEases[name] ?: return p.vars[name]
        if (ease.startMs < 0L) return p.vars[name]
        val k = progress(now - ease.startMs, ease.durationMs)
        return ease.from + (ease.to - ease.from) * eased(ease.easing, k).toDouble()
    }

    /**
     * 程序相对毫秒：锚点差补上「下发时刻 − 接收时刻」，再减原程序起点。
     *
     * 迟到补发时 `anchorOffset` 不代表程序起点，原起点由 [Program.startAnchor] 保留，
     * 因此首次收到补发程序也会带着已 elapsed 的相位，而不是从零重播。
     */
    internal fun programElapsedMs(clientGameTime: Long, anchorOffset: Long, startAnchor: Long): Long =
        (clientGameTime + anchorOffset - startAnchor) * 50L

    /** 程序相对毫秒的当前值（按客户端的 gameTime 与程序时钟锚点算）。 */
    private fun programNowMs(p: Program): Long? {
        val level = Minecraft.getInstance().level ?: return null
        return programElapsedMs(level.gameTime, p.anchorOffset, p.startAnchor)
    }

    fun stop(programId: UUID, destroyParticles: Boolean) {
        val p = programs.remove(programId) ?: return
        if (destroyParticles) ClientParticleEngine.instance()?.destroyParticles(p.particleIds.toTypedArray())
    }

    /** 维度卸载 / 断线清理。 */
    @JvmStatic
    fun clearAll() { programs.clear(); entityByUuid.clear() }

    /**
     * 巡检并收掉「粒子已经全没了」的程序（每 [PRUNE_INTERVAL_TICKS] tick 一次）。
     * 成员寿命由 spawn 包定死，按 id 逐个探活，遇到第一个还在的就短路。
     */
    private fun pruneDeadPrograms(engine: ClientParticleEngine) {
        if (programs.isEmpty()) return
        val it = programs.entries.iterator()
        while (it.hasNext()) {
            val (programId, p) = it.next()
            if (p.particleIds.any { engine.containsParticle(it) }) continue
            LOGGER.debug(translation("log.program.no_particles").resolve(), programId)
            it.remove()
        }
    }

    /** 到点与上报之间留给桥接插值的余量（毫秒）：1 tick。 */
    private const val COMPLETION_MARGIN_MS = 50L

    private fun addInstruction(p: Program, ins: AnimInstruction) {
        if (ins is AnimInstruction.Expression) {
            // 表达式唯一化：后到覆盖先到
            p.expressionCode = ins.code
            p.expressionLocal = ins.local
            p.expressionStartMs = instructionTimeMs(ins.startMs)
            // 有限时长的表达式也算一笔账（到期即完成）；0 = 一直求值
            p.expressionEndMs = if (ins.durationMs > 0) p.expressionStartMs + ins.durationMs else -1L
            p.expressionFrameHeld = false
            recompileExpression(p)
            return
        }
        if (ins is AnimInstruction.BindPivot && ins.pivot is PivotRef.Movable) {
            // 可移动轴心：绑定一次，位置之后只走 ProgramAnchorPayload
            val ref = ins.pivot
            p.movableAnchor = true
            p.movableOrientLocal = ref.orient == Orient.VELOCITY
            p.anchorPos = ref.pos
            p.anchorPrev = ref.pos
            p.anchorVelocity = ref.velocity
            p.anchorSampleNanos = System.nanoTime()
        }
        // 时间轴被延长，账本跟着往后
        ins.finiteDurationMs()?.let { duration ->
            val end = instructionTimeMs(ins.startMs) + duration
            if (end > p.instructionEndMs) p.instructionEndMs = end
        }
        p.slots.add(Slot(ins))
    }

    /**
     * 账本走完时向服务端上报一次（多给 1 tick 余量，等桥接粒子的插值端点收尾）。
     *
     * 账本 = 指令终点 ∪ 变量缓动终点（见 [completionLedgerEndMs]）：表达式组没有可执行的糖指令，
     * 但最后一条 `setVariableInterpolated` 缓动或有限的表达式时长同样会让它完成，两个分支都走这里。
     * 账本再往后延（追加指令 / 重定向缓动）后允许再报一次。
     */
    private fun reportCompletionIfDue(p: Program, ledgerEndMs: Long, now: Long) {
        if (p.states.isEmpty()) return
        if (ledgerEndMs < 0L) return
        if (now < ledgerEndMs + COMPLETION_MARGIN_MS) return
        if (ledgerEndMs <= p.reportedEndMs) return
        p.reportedEndMs = ledgerEndMs
        PlatformCompat.sendToServer(ProgramCompletePayload(p.animationId))
    }

    /**
     * 本轮账本的终点：必须在 [applyVarEases] 之前取，这一 tick 恰好结束的缓动还在表里。
     */
    private fun ledgerEndMs(p: Program, now: Long): Long {
        val easeEnds = p.varEases.values.map { ease ->
            if (ease.startMs >= 0L) ease.startMs + ease.durationMs else now + ease.durationMs
        }
        return completionLedgerEndMs(
            instructionEndMs = p.instructionEndMs,
            expressionMode = p.expressionCode != null,
            expressionEndMs = p.expressionEndMs,
            varEaseEnds = easeEnds,
            completedVarEndMs = p.completedVarEndMs,
        )
    }

    /**
     * 移动轴心的相邻样本（服务端每 tick 一条）：位置直接采用本 tick 的样本，
     * 渲染帧之间的插值由桥接粒子的 `xo/x` 完成；[prev] 用于判断瞬移与断流恢复，两种情况按跳变处理。
     */
    fun applyAnchor(programId: UUID, prev: Vec3, current: Vec3, velocity: Vec3) {
        val p = programs[programId] ?: return
        val now = System.nanoTime()
        val stale = p.anchorSampleNanos != 0L && now - p.anchorSampleNanos > MovableAnchorSamples.STALE_NANOS
        if (stale || current.distanceTo(prev) > MovableAnchorSamples.TELEPORT_LIMIT) {
            p.anchorSnapPending = true
        }
        p.anchorPrev = prev
        p.anchorPos = current
        if (velocity.lengthSqr() > 1e-12) p.anchorVelocity = velocity
        p.anchorSampleNanos = now
    }

    /**
     * 热更变量并渐变到目标值：先按与 [setVariable] 相同的环境求出目标，
     * 再在 [durationMs] 内从当前值缓动过去。
     */
    fun setVariableEased(programId: UUID, name: String, expr: String, durationMs: Int, easing: EasingType) {
        val p = programs[programId] ?: return
        val target = evaluateVar(p, name, expr) ?: return
        if (durationMs <= 0) {
            p.varEases.remove(name)
            p.vars[name] = target
        } else {
            // 重定向：起点取旧渐变按当前时钟的值，不是上一 tick 的快照
            val now = programNowMs(p)
            val from = if (now != null) currentVarValue(p, name, now) ?: target else p.vars[name] ?: target
            p.vars[name] = from
            p.varEases[name] = VarEase(from, target, durationMs, easing)
        }
        // 变量名集合可能扩大：表达式指令的 externals 布局需随之重建
        if (p.expressionCode != null) recompileExpression(p) else prepareExpressionBuffers(p)
    }

    /**
     * 编译表达式：先把 get_* 调用重写为合成外部变量（同时发现输入需求），再走纯标量快路径。
     * 未知名或未登记句柄在此抛错，表达式不生效并记日志。
     */
    private fun recompileExpression(p: Program) {
        val code = p.expressionCode ?: return
        val inputs = GroupFormulaInputs(p.handleIndexByName)
        try {
            p.compiled = inputs.compile(code, p.vars.keys)
            p.extNames = (inputs.names + p.vars.keys).toTypedArray()
            p.requiredKeys = inputs.keys
            if (p.compiled == null) LOGGER.error(translation("log.program.expression_compile").resolve(), code)
        } catch (error: RuntimeException) {
            LOGGER.error(translation("log.program.expression_compile").resolve(), code, error)
            p.compiled = null
            p.requiredKeys = emptyList()
            p.extNames = emptyArray()
        }
        prepareExpressionBuffers(p)
    }

    private fun prepareExpressionBuffers(p: Program) {
        if (p.expressionCode == null || p.compiled == null) return
        p.extVals = DoubleArray(p.extNames.size)
        val cf = p.compiled ?: return
        p.regs = cf.allocRegs()
        p.stack = cf.allocStack()
    }

    /**
     * 按 [extNames] 名字序注入当前输入值；缺失值落 0，槽位不错位。
     */
    private fun fillExternal(p: Program) {
        val src = p.latestInputs
        for ((i, name) in p.extNames.withIndex()) p.extVals[i] = src[name] ?: 0.0
    }

    /**
     * 每 tick 刷新程序的被动输入快照（同名同 tick 只采一次）。
     * 只采样 [Program.requiredKeys] 引用的值；实体缺失时相关 getter 全部读 0；
     * 速度按相邻 tick 位置差分，首 tick 与闪现后为 0。
     */
    private fun refreshInputs(p: Program) {
        val values = sampleInputs(p, p.extNames.asList(), p.requiredKeys)
        p.latestInputs = if (values.isEmpty()) p.vars.toMap() else values + p.vars
        val missing = p.sampledEntities.filterValues { it == null }.keys
        if (missing.isEmpty()) {
            p.missStreak = 0
        } else if (++p.missStreak % 60 == 0) {
            LOGGER.warn(
                translation("log.program.entities_missing").resolve(), p.missStreak,
                missing.mapNotNull { p.entityBindings.getOrNull(it)?.handle },
            )
        }
    }

    private fun sampleInputs(p: Program, names: List<String>, keys: List<InputKey>): Map<String, Double> {
        if (keys.isEmpty()) return emptyMap()
        val level = Minecraft.getInstance().level ?: return emptyMap()
        val tick = level.gameTime
        if (tick != p.lastSampleGameTime) {
            p.prevPos = if (tick - 1 == p.lastSampleGameTime) p.currentPos else emptyMap()
            p.currentPos = HashMap()
            p.sampledEntities.clear()
            p.sampledInputs.clear()
            p.lastSampleGameTime = tick
        }
        return keys.mapIndexed { index, key ->
            names[index] to p.sampledInputs.getOrPut(key) {
                when (key) {
                    is InputKey.Entity -> {
                        val entity = if (key.handleIndex in p.sampledEntities) p.sampledEntities[key.handleIndex]
                        else p.entityBindings.getOrNull(key.handleIndex)?.let { findEntity(it.uuid) }
                            .also { p.sampledEntities[key.handleIndex] = it }
                        if (entity == null) 0.0 else {
                            val pos = p.currentPos.getOrPut(entity.uuid) { entity.position() }
                            val velocity = p.prevPos[entity.uuid]?.let(pos::subtract) ?: Vec3.ZERO
                            sampleEntityProp(entity, key.prop, velocity)
                        }
                    }
                    is InputKey.World -> sampleWorldProp(level, key.prop)
                }
            }
        }.toMap()
    }

    /** 实体属性取值（枚举穷举）；实体缺失由调用方短路为 0。 */
    private fun sampleEntityProp(e: Entity, prop: EntityProp, vel: Vec3): Double = when (prop) {
        EntityProp.X -> e.x
        EntityProp.Y -> e.y
        EntityProp.Z -> e.z
        EntityProp.POS -> 0.0 // 整取形态在重写期已展开为三分量，不会到达此处
        EntityProp.EXISTS -> 1.0
        EntityProp.YAW -> e.yRot.toDouble()
        EntityProp.PITCH -> e.xRot.toDouble()
        EntityProp.DIR_X -> e.getViewVector(1f).x
        EntityProp.DIR_Y -> e.getViewVector(1f).y
        EntityProp.DIR_Z -> e.getViewVector(1f).z
        EntityProp.VEL_X -> vel.x
        EntityProp.VEL_Y -> vel.y
        EntityProp.VEL_Z -> vel.z
        EntityProp.HP -> (e as? LivingEntity)?.health?.toDouble() ?: 0.0
        EntityProp.HP_MAX -> (e as? LivingEntity)?.maxHealth?.toDouble() ?: 0.0
        EntityProp.GROUND -> if (e.onGround()) 1.0 else 0.0
        EntityProp.SNEAKING -> if (e.isShiftKeyDown()) 1.0 else 0.0
        EntityProp.ON_FIRE -> if (e.isOnFire()) 1.0 else 0.0
        EntityProp.SWIMMING -> if (e.isSwimming()) 1.0 else 0.0
        EntityProp.SPRINTING -> if (e.isSprinting()) 1.0 else 0.0
    }

    /** 世界属性取值，时钟取自 PlatformCompat.clockTime(level)。 */
    private fun sampleWorldProp(level: net.minecraft.client.multiplayer.ClientLevel, prop: WorldProp): Double {
        val clock = PlatformCompat.clockTime(level)
        return when (prop) {
            WorldProp.DAY_TIME -> (clock % 24000L).toDouble()
            WorldProp.GAME_TIME -> clock.toDouble()
            WorldProp.RAIN -> level.getRainLevel(1f).toDouble()
            WorldProp.THUNDER -> level.getThunderLevel(1f).toDouble()
            WorldProp.MOON_PHASE -> (clock / 24000L % 8L + 8L).toDouble()
        }
    }

    /** 由本地玩家 game tick 事件调用。 */
    @JvmStatic
    fun tick() {
        val level = Minecraft.getInstance().level ?: return
        val engine = ClientParticleEngine.instance() ?: return
        val nowClient = level.gameTime

        // 巡检：程序控的粒子全没了（成员寿命到期、被别的路径销毁）就把程序也收掉
        if (++pruneCounter % PRUNE_INTERVAL_TICKS == 0) pruneDeadPrograms(engine)

        for ((programId, p) in programs.toList()) {
            // 统一到「程序相对毫秒」域：clientGameTime + anchorOffset ≈ 服务端绝对 gameTime，
            // 再减程序起点、×50 得相对毫秒。指令 startMs 与公式变量 t 都落在该域。
            val now = programElapsedMs(nowClient, p.anchorOffset, p.startAnchor)
            // 账本在推进缓动之前取：这一 tick 恰好结束的缓动还在表里
            val ledgerEnd = ledgerEndMs(p, now)
            // 先推进变量渐变、再形成表达式输入快照，否则公式读到的是上一 tick 的旧值
            applyVarEases(p, now)
            refreshInputs(p)

            if (p.expressionCode != null) {
                expressionFrame(p, engine, now)
            } else {
                sugarFrame(p, engine, now)
            }
            // 表达式组没有糖指令，照样按变量缓动终点完成上报
            reportCompletionIfDue(p, ledgerEnd, now)
        }
    }

    private fun expressionFrame(p: Program, engine: ClientParticleEngine, now: Long) {
        val cf = p.compiled ?: return
        // 公式接管几何输出，锚点和透明度仍按组时间线执行。
        for (slot in p.slots) {
            if (slot.ins is AnimInstruction.BindPivot || slot.ins is AnimInstruction.FadeIn || slot.ins is AnimInstruction.FadeOut) {
                applySlot(p, slot, now)
            }
        }
        val pivot = if (p.expressionLocal) resolvePivot(p) else null
        if (p.expressionLocal && pivot == null) {
            if (!p.anchorHidden) {
                for (uuid in p.particleIds) engine.applyProgramFrame(uuid, p.initialPivot, 1f, 1f, 1f, 0f, 0f, true)
            }
            p.anchorHidden = true
            return
        }
        // 先让最后一帧正常插值，下一 tick 再把两端收齐，避免之后每 tick 重播最后一段。
        if (p.expressionEndMs >= 0L && now > p.expressionEndMs) {
            if (!p.expressionFrameHeld) {
                for (uuid in p.states.keys) engine.holdProgramFrame(uuid)
                p.expressionFrameHeld = true
            }
            return
        }
        if (p.regs.size != cf.regCount) prepareExpressionBuffers(p)
        val local = (now - p.expressionStartMs).coerceAtLeast(0).toDouble()
        fillExternal(p)

        val n = p.particleIds.size.toDouble()
        val fadeIn = fadeFactor(p.fadeInStart, p.fadeInDur, p.fadeInEase, now, default = 1f)
        val fadeOut = fadeFactor(p.fadeOutStart, p.fadeOutDur, p.fadeOutEase, now, default = 0f)
        val snap = p.anchorHidden || p.anchorSnapPending

        for ((index, uuid) in p.particleIds.withIndex()) {
            val st = p.states[uuid] ?: continue
            try {
                cf.eval(index.toDouble(), n, local, p.regs, p.stack, p.extVals)
            } catch (error: RuntimeException) {
                p.compiled = null
                Diagnostics.report(DiagnosticLevel.ERROR, "program.expression",
                    "Group ${p.animationId}, member $index: ${p.expressionCode.orEmpty().take(512)}", error)
                return
            }
            val o = p.out
            readAttrs(p.regs, o)
            val alpha = (ParticleOutput.finiteAppearance(o[3], 1.0).toFloat() * fadeIn * (1f - fadeOut)).coerceIn(0f, 1f)
            val scl = ParticleOutput.scale(ParticleOutput.finiteAppearance(o[4], Float.MAX_VALUE.toDouble()) * st.baseScale)
            val outputPosition = Vec3(o[0], o[1], o[2])
            engine.applyProgramFrame(
                uuid, pivot?.apply(outputPosition) ?: outputPosition,
                o[5].toFloat(), o[6].toFloat(), o[7].toFloat(),
                alpha, scl, snap,
            )
        }
        p.anchorHidden = false
        p.anchorSnapPending = false
    }

    private fun readAttrs(regs: DoubleArray, out: DoubleArray) {
        out[0] = regs[3]; out[1] = regs[4]; out[2] = regs[5]   // x y z
        out[3] = regs[9]                                        // a
        out[4] = regs[13]                                       // sc
        out[5] = regs[6]; out[6] = regs[7]; out[7] = regs[8]   // r g b
    }

    /** 应用最新到点的形变指令，同一时刻调用多次时采用最后一条。 */
    private fun ensureMorph(p: Program, engine: ClientParticleEngine, now: Long) {
        var latest: AnimInstruction.Morph? = null
        for (slot in p.slots) {
            val candidate = slot.ins as? AnimInstruction.Morph ?: continue
            if (instructionTimeMs(candidate.startMs) <= now &&
                (latest == null || instructionTimeMs(candidate.startMs) >= instructionTimeMs(latest.startMs))) {
                latest = candidate
            }
        }
        val ins = latest ?: return
        if (p.activeMorph === ins) return

        val particles = p.particleIds.mapIndexedNotNull { index, id ->
            if (id !in p.states) return@mapIndexedNotNull null
            engine.morphParticle(id, index, p.morph?.velocityOf(id) ?: CoreVec3.ZERO)
        }
        if (particles.isEmpty()) return
        p.activeMorph = ins

        try {
            // 局域形变以组锚点为原点；锚点每 tick 重新解析，组移动时目标跟着平移。
            val anchor = { resolvePivot(p)?.apply(Vec3.ZERO)?.toCore() }
            val slots = ins.slots
            if (slots != null) {
                p.morph = MorphRuntime(particles, slots.map {
                    MorphSlot(it.position.toCore(), it.yaw ?: Double.NaN, it.pitch ?: Double.NaN, it.size ?: Double.NaN)
                }, ins.spec.toOptions(), anchorProvider = anchor)
            } else {
                val formulas = MorphSlotFormulas(ins.slotCount, ins.position, ins.yaw, ins.pitch, ins.size, ins.control1, ins.control2)
                p.morph = MorphRuntime(
                    particles, formulas.build(0.0), ins.spec.toOptions(), anchor,
                    if (ins.spec.dynamicSlots) formulas::build else null,
                )
            }
        } catch (e: IllegalArgumentException) {
            LOGGER.error(translation("log.morph.slot_evaluation").resolve(), e.message)
        }
    }

    private fun sugarFrame(p: Program, engine: ClientParticleEngine, now: Long) {
        for (slot in p.slots) applySlot(p, slot, now)
        val pivot = resolvePivot(p) ?: return

        // 逐成员各自方向的漂移倍率：多条 MoveEach 叠加
        var driftScale = 0f
        for (slot in p.slots) driftScale += slot.driftScale

        val fadeIn = fadeFactor(p.fadeInStart, p.fadeInDur, p.fadeInEase, now, default = 1f)
        val fadeOut = fadeFactor(p.fadeOutStart, p.fadeOutDur, p.fadeOutEase, now, default = 0f)
        val rc = p.recolor
        val kR = if (rc == null) 1f else eased(rc.ease, progress(now - rc.startMs, rc.durationMs))

        // 轴心瞬移/断流恢复：这一帧让位置跳变
        val anchorSnap = p.anchorSnapPending
        p.anchorSnapPending = false

        ensureMorph(p, engine, now)
        val morph = p.morph
        try {
            morph?.tick(1.0)
        } catch (e: IllegalArgumentException) {
            morph?.cancel()
            LOGGER.error(translation("log.morph.dynamic_slot").resolve(), e.message)
        }

        for ((uuid, st) in p.states) {
            val r: Float; val g: Float; val b: Float; val aBase: Float
            if (rc != null) {
                val from = rc.from[uuid]
                if (from != null) {
                    r = lerp(from[0], rc.r, kR); g = lerp(from[1], rc.g, kR)
                    b = lerp(from[2], rc.b, kR); aBase = lerp(from[3], rc.a, kR)
                } else { r = st.baseR; g = st.baseG; b = st.baseB; aBase = st.baseA }
            } else { r = st.baseR; g = st.baseG; b = st.baseB; aBase = st.baseA }

            val alpha = (aBase * fadeIn * (1f - fadeOut)).coerceIn(0f, 1f)
            var position: Vec3? = null
            var yaw: Double? = null
            var pitch: Double? = null
            if (morph != null && morph.sampleOf(uuid, p.morphSample)) {
                val sample = p.morphSample
                // 倍率可以到 0：0 = 完全收起，不画
                if (!sample.size.isNaN()) st.morphSize = sample.size.toFloat()
                position = sample.position.toMinecraft()
                yaw = sample.yaw.takeUnless { it.isNaN() }
                pitch = sample.pitch.takeUnless { it.isNaN() }
            }
            val scale = st.morphSize ?: (st.baseScale * p.scaleMul * p.pulseMul).coerceAtLeast(0f)
            val local = radialRel(st.rel, p.scaleMul, p.pulseMul)
            // 沿各自偏移方向外移：方向用当前的 rel（跟着旋转一起转），幅度 = 倍率 × 偏移长度
            val shifted = if (driftScale == 0f) local else local.add(st.rel.scale(driftScale.toDouble()))
            engine.applyProgramFrame(
                uuid, position ?: pivot.apply(p.pathOffset.add(shifted)),
                r, g, b, alpha, scale, anchorSnap,
                height = (scale * st.heightRatio).coerceAtMost(Float.MAX_VALUE),
                yaw = yaw, pitch = pitch,
            )
        }
    }

    /** 组级重着色的首用快照与目标。 */
    private class Recolor(
        val startMs: Long, val durationMs: Int, val ease: EasingType,
        val r: Float, val g: Float, val b: Float, val a: Float,
        val from: MutableMap<UUID, FloatArray>,
    )

    private fun resolvePivot(p: Program): PivotFrame? {
        // 可移动轴心：位置来自逐 tick 的样本；orient=VELOCITY 时整组随运动方向转向
        if (p.movableAnchor) {
            if (!p.movableOrientLocal) return PivotFrame(p.anchorPos, Vec3.ZERO, 0f, 0f, false)
            val yp = EffectAnchorResolver.yawPitchDegrees(p.anchorVelocity) ?: return PivotFrame(p.anchorPos, Vec3.ZERO, 0f, 0f, false)
            return PivotFrame(p.anchorPos, Vec3.ZERO, yp[0].toFloat(), yp[1].toFloat(), true)
        }
        val ch = p.pivotEntity ?: return PivotFrame(p.pivotFixed, Vec3.ZERO, 0f, 0f, false)
        val e = findEntity(ch.uuid) ?: return null
        return PivotFrame(e.position(), p.pivotEntityOffset, e.yRot, e.xRot, p.pivotEntityLocal)
    }

    // 组指令起点始终非负。沿用 VarInt 的原始 32 位，跨过 Int.MAX_VALUE 毫秒时不做符号扩展。
    internal fun instructionTimeMs(encoded: Int): Long = Integer.toUnsignedLong(encoded)

    private fun applySlot(p: Program, slot: Slot, now: Long) {
        val ins = slot.ins
        val start = instructionTimeMs(ins.startMs)
        if (now < start) return

        if (!slot.applied) {
            slot.applied = true
            when (ins) {
                is AnimInstruction.Translate, is AnimInstruction.MovePath ->
                    slot.snapPathOffset = p.pathOffset
                else -> {}
            }
        }
        val local = now - start

        when (ins) {
            // 编队变换是组级行为，在 sugarFrame 里统一推进，这里不做逐粒子处理。
            is AnimInstruction.Morph -> Unit
            is AnimInstruction.BindPivot -> when (val ref = ins.pivot) {
                is PivotRef.Fixed -> {
                    p.pivotFixed = ref.pos; p.pivotEntity = null
                    p.pivotEntityOffset = Vec3.ZERO; p.pivotEntityLocal = false
                    p.movableAnchor = false
                }
                is PivotRef.FollowEntity -> {
                    p.pivotEntity = EntityBinding("__pivot__", ref.uuid)
                    p.pivotEntityOffset = ref.offset
                    p.pivotEntityLocal = ref.local
                    p.movableAnchor = false
                }
                // 可移动轴心：绑定状态在 addInstruction 里就位，位置只走 ProgramAnchorPayload
                is PivotRef.Movable -> Unit
            }

            is AnimInstruction.FadeIn -> { p.fadeInStart = start; p.fadeInDur = ins.durationMs; p.fadeInEase = ins.easing }
            is AnimInstruction.FadeOut -> { p.fadeOutStart = start; p.fadeOutDur = ins.durationMs; p.fadeOutEase = ins.easing }

            is AnimInstruction.Recolor -> {
                if (p.recolor == null) {
                    p.recolor = Recolor(start, ins.durationMs, ins.easing,
                        ins.r, ins.g, ins.b, ins.a,
                        p.states.mapValuesTo(HashMap()) {
                            floatArrayOf(it.value.baseR, it.value.baseG, it.value.baseB, it.value.baseA)
                        })
                }
            }

            is AnimInstruction.ScaleBy -> {
                val k = eased(ins.easing, progress(local, ins.durationMs))
                val target = slot.scale.begin(p.scaleMul, ins.ratio, absolute = false)
                p.scaleMul = slot.scale.valueAt(target, k)
            }

            is AnimInstruction.ScaleTo -> {
                val k = eased(ins.easing, progress(local, ins.durationMs))
                val target = slot.scale.begin(p.scaleMul, ins.target, absolute = true)
                p.scaleMul = slot.scale.valueAt(target, k)
            }

            is AnimInstruction.Translate -> {
                p.pathOffset = slot.snapPathOffset.add(ins.delta.scale(eased(ins.easing, progress(local, ins.durationMs)).toDouble()))
            }

            is AnimInstruction.RotateOnce -> {
                val angle = ins.radians * eased(ins.easing, progress(local, ins.durationMs))
                applyRotation(p, slot, ins.axis, angle)
            }

            is AnimInstruction.Spin -> {
                val effective = if (p.continuousFrozenMs != null)
                    (p.continuousFrozenMs!! - start).coerceAtLeast(0)
                else (now - start).coerceAtLeast(0)
                applyRotation(p, slot, ins.axis, ins.radiansPerMs * effective.toDouble())
            }

            is AnimInstruction.Pulse -> {
                if (p.continuousFrozenMs != null) return
                val half = ins.halfPeriodMs.coerceAtLeast(1)
                val phase = (local % (half * 2L)).toFloat() / half
                val tri = if (phase <= 1f) phase else 2f - phase
                p.pulseMul = 1f + (ins.peakRatio - 1f) * tri
            }

            is AnimInstruction.MovePath -> {
                val k = eased(ins.easing, progress(local, ins.durationMs))
                p.pathOffset = slot.snapPathOffset.add(samplePath(ins.points, k).subtract(ins.points.first()))
            }

            is AnimInstruction.StopContinuous ->
                if (p.continuousFrozenMs == null || p.continuousFrozenMs!! > now) p.continuousFrozenMs = now

            is AnimInstruction.MoveEach -> {
                slot.driftScale = ins.offsetScale * eased(ins.easing, progress(local, ins.durationMs))
            }

            is AnimInstruction.Expression -> {} // 表达式由 addInstruction 分流，不进入糖指令槽
        }
    }

    /**
     * 旋转增量落地：每帧只把「本指令应达到的总角度」与「已写入角度」之差叠加到各粒子 rel 上，
     * 多条旋转指令因此互相叠加。
     */
    private fun applyRotation(p: Program, slot: Slot, axis: Vec3, angleTotal: Double) {
        val nAxis = axis.normalize()
        slot.rotationAxis = nAxis
        slot.rotationTotal = angleTotal
        val delta = slot.rotation.take(angleTotal)
        if (delta == 0.0) return
        for (st in p.states.values) st.rel = st.rel.rotateAround(nAxis, delta)
    }

    private fun samplePath(points: List<Vec3>, t: Float): Vec3 {
        if (points.isEmpty()) return Vec3.ZERO
        if (points.size == 1) return points[0]
        val ft = t.coerceIn(0f, 1f) * (points.size - 1)
        val i = floor(ft.toDouble()).toInt().coerceIn(0, points.size - 2)
        val f = ft - i
        val a = points[i]; val b = points[i + 1]
        return Vec3(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, a.z + (b.z - a.z) * f)
    }

    private fun fadeFactor(start: Long, dur: Int, ease: EasingType, now: Long, default: Float): Float =
        if (start < 0) default else eased(ease, progress(now - start, dur))

    private fun progress(local: Long, durationMs: Int): Float {
        if (durationMs <= 0) return 1f
        return (local.toFloat() / durationMs).coerceIn(0f, 1f)
    }

    private fun eased(easing: EasingType, t: Float): Float = easing.evaluate(t.coerceIn(0f, 1f))

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
