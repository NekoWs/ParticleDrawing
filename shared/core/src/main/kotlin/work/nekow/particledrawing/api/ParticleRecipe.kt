package work.nekow.particledrawing.api

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.animation.recipe.ParticleEntityQuery
import work.nekow.particledrawing.animation.recipe.ParticleProbe
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import java.util.UUID
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 一颗出生样本；位置是锚点相对坐标，颜色可来自图片像素。
 *
 * [localIndex] / [face] / [boundary] / [area] / [member] 是采样元数据（CP-17）：
 * 它们随过滤、变换和形变跟着样本走，公式里以 `sample_*` 输入读取。
 * 没有几何来源时保持 -1/0，不产生 NaN，消费方用 `sample_has_*` 判断。
 *
 * ABI 说明：这些字段是在 1.0.29-ALPHA 追加到主构造器的，会改变 `copy`/默认参数合成签名，
 * 使用方需重新编译；后续新增采样元数据不要再加主构造器参数，改为嵌套对象/新 API，避免再次破坏 ABI。
 */
data class ParticleSeed @JvmOverloads constructor(
    val position: Vec3,
    val color: Color = Color.WHITE,
    val u: Double = 0.0,
    val normal: Vec3? = null,
    val meshUv: ParticleMeshUv? = null,
    /** 成员内局部序号；-1 表示采样源没有提供。 */
    val localIndex: Int = -1,
    /** 面编号（方块六面 / 网格三角面）；-1 表示没有。 */
    val face: Int = -1,
    /** 边界标记：1 = 边，2 = 角，可叠加；0 = 内部。 */
    val boundary: Int = 0,
    /** 采样元面积；0 表示未知。 */
    val area: Double = 0.0,
    /** 所属运行时成员编号；-1 表示不属于任何成员。 */
    val member: Int = -1,
) {
    val hasNormal: Boolean get() = normal != null
    val onEdge: Boolean get() = boundary and 1 != 0
    val onCorner: Boolean get() = boundary and 2 != 0
}

/**
 * 子发射：粒子正常死亡时在原地炸出一批短寿命粒子。
 *
 * 只做一层，子粒子不会再触发子发射——递归会让数量指数爆炸，也很难在客户端做预算。
 * 子粒子沿用父配方外观，只是更小、更短命，用来表现破碎或消散。
 */
data class SubEmit(
    /** 每次爆发几颗。 */
    val count: Int = 8,
    /** 子粒子寿命（刻）。 */
    val lifetime: Int = 12,
    /** 初速（格/刻）；方向在球面上均匀分布。 */
    val speed: Double = 0.12,
    /** 尺寸相对父粒子的比例。 */
    val scale: Double = 0.6,
) {
    fun validate() {
        requireLocalized(count in 1..MAX_COUNT) { translation("error.recipe.subemit_count", MAX_COUNT) }
        requireLocalized(lifetime in 1..ParticleRecipe.MAX_LIFETIME) { translation("error.recipe.subemit_lifetime", ParticleRecipe.MAX_LIFETIME) }
        requireLocalized(speed in 0.0..MAX_SPEED) { translation("error.recipe.subemit_speed", MAX_SPEED) }
        requireLocalized(scale in MIN_SCALE..MAX_SCALE) { translation("error.recipe.subemit_scale") }
    }

    /** 每次爆发使用稳定的种子，方向在球面上均匀分布。 */
    internal inline fun forEachVelocity(index: Long, tick: Long, action: (Vec3) -> Boolean) {
        val next = work.nekow.particledrawing.animation.script.mulberry32((31L * index + tick).toInt())
        repeat(count) {
            val y = next() * 2.0 - 1.0
            val angle = next() * Math.PI * 2.0
            val ring = kotlin.math.sqrt(1.0 - y * y)
            val velocity = Vec3(ring * kotlin.math.cos(angle), y, ring * kotlin.math.sin(angle)).scale(speed)
            if (!action(velocity)) return
        }
    }

    companion object {
        const val MAX_FACE_INDEX = 1_000_000
        const val MAX_MEMBERS = 100_000
        const val MAX_COUNT = 4096
        const val MAX_SPEED = 64.0
        const val MIN_SCALE = 0.001
        const val MAX_SCALE = 64.0
    }
}

/** 命令绘制的实体锚点以 UUID 为身份，网络 id 只用于快速查找。 */
data class RecipeAnchor(
    val position: Vec3,
    val entity: UUID? = null,
    val entityId: Int = -1,
    val offset: Vec3 = Vec3.ZERO,
    val local: Boolean = false,
)

data class ParticleEmitterPhases(
    val initLets: Map<String, String> = emptyMap(),
    val tickLets: Map<String, String> = emptyMap(),
    val frameLets: Map<String, String> = emptyMap(),
    val frame: Map<String, String> = emptyMap(),
)

/**
 * 可组合的粒子生成声明。出生样本、出生公式和逐刻行为分开配置；运行期只同步声明的改动。
 * 时间单位：t 为发射器运行毫秒，age/life 与发射窗口为刻数，dt 固定为 1 刻，速度单位为格/刻。
 */
data class ParticleRecipe(
    val seeds: List<ParticleSeed>,
    val rate: Int = 8,
    val interval: Int = 1,
    val lifetime: Int = 80,
    val maxAlive: Int = MAX_ALIVE,
    val follow: Boolean = false,
    val variables: Map<String, Double> = emptyMap(),
    val state: Map<String, Double> = emptyMap(),
    val lets: Map<String, String> = emptyMap(),
    val birth: Map<String, String> = emptyMap(),
    val motion: Map<String, String> = emptyMap(),
    val where: String = "true",
    val kill: String = "false",
    val visual: ParticleVisual = ParticleVisual(),
    val lifeCurve: ParticleLifeCurve? = null,
    /**
     * 锚点偏移公式（vec3），按发射器运行毫秒 `t` 求值，叠加在锚点原点之上。
     * 空串表示不偏移。只允许引用 `t`、variable、state 与 let。
     */
    val orbit: String = "",
    /** 与世界的碰撞方式；NONE 时粒子按速度自由穿过。 */
    val collision: RecipeCollision = RecipeCollision.NONE,
    /** 撞到后法线方向保留的速度比例，0 = 直接停下，1 = 完全弹性。 */
    val bounce: Double = 0.35,
    /** 撞到后切向速度的保留比例，越小越「黏地」。 */
    val friction: Double = 0.55,
    /** 子发射；null = 死亡后什么都不留。 */
    val subEmit: SubEmit? = null,
    val emissions: List<RecipeEmission> = emptyList(),
    /** 每走多少格执行一次发射；0 时按 [interval] 刻发射。 */
    val spacing: Double = 0.0,
    /** 粒子碰撞盒的世界格半宽。0 使用中心点。 */
    val collisionHalfSize: Double = 0.0,
    val collisionSteps: Int = 1,
    val entityQuery: ParticleEntityQuery = ParticleEntityQuery(),
    val neighborRadius: Double = 2.0,
    /** 世界探测组；按声明顺序编号，最多 [MAX_PROBES] 组。 */
    val probes: List<ParticleProbe> = emptyList(),
    /** 持续配方离镜头超过该距离时回收全部粒子，回到范围时重新发射。0 表示始终模拟。 */
    val simulationRange: Double = 0.0,
    val preserveSimulation: Boolean = false,
    /**
     * 从实例运行的第几刻开始出生粒子。之前的 tick 只推进时钟，不发射；
     * 用来把一个效果拆成「先开场、后持续」两段，不需要外部调度。
     */
    val emitFromTick: Int = 0,
    /**
     * 出生粒子到第几刻为止（不含该刻）。-1 表示一直发射到 stop/remove。
     * 窗口到期后只停止出生，已经存在的粒子仍按 [lifetime] 走完。
     */
    val emitUntilTick: Int = -1,
    /** 相邻多少个出生样本构成一条光带。0 时各样本独立绘制。 */
    val strandSamples: Int = 0,
    /** 每个模拟刻开始时，从同一份旧值计算并提交发射器变量。 */
    val emitterUpdate: Map<String, String> = emptyMap(),
    /** 按左、右边界成对提供样本。每条带至少要有两对。 */
    val strandEdgePairs: Boolean = false,
    /** Optional block-emitter bindings and purely presentational per-frame outputs. */
    val phases: ParticleEmitterPhases? = null,
) {
    /**
     * 让曲线直接给出透明度。将出生 alpha 设为 1，替换传入的曲线通道，保留其余通道。
     * 后续 motion 或外部操作仍可改变基础透明度。
     */
    fun withAbsoluteAlpha(curves: ParticleLifeCurve): ParticleRecipe {
        requireLocalized(curves.has(CurveChannel.ALPHA)) { translation("error.recipe.alpha_curve") }
        val retained = lifeCurve?.curves.orEmpty().filterNot { curves.has(it.channel) }
        return copy(birth = birth + ("color.a" to "1.0"),
            lifeCurve = if (retained.isEmpty()) curves else ParticleLifeCurve(retained + curves.curves))
    }

    fun validate() {
        validatedExpressions(preferFast = false)
    }

    internal fun validatedExpressions(preferFast: Boolean): RecipeExpressions {
        validateParameters()
        return RecipeExpressions(this, preferFast)
    }

    /** 仅供紧接着构建 RecipeExpressions 的运行时使用，公式在编译时一并校验。 */
    internal fun validateParameters() {
        requireLocalized(seeds is ProceduralSamples || seeds.size in 1..MAX_SEEDS) { translation("error.recipe.seed_count", MAX_SEEDS) }
        requireLocalized(rate in 1..MAX_RATE && interval in 1..MAX_EMIT_TICK) { translation("error.recipe.cadence", MAX_RATE) }
        requireLocalized(spacing == 0.0 || spacing in MIN_SPACING..MAX_SPACING) {
            translation("error.recipe.spacing", MIN_SPACING, MAX_SPACING)
        }
        requireLocalized(lifetime == -1 || lifetime in 1..MAX_LIFETIME) { translation("error.recipe.lifetime", MAX_LIFETIME) }
        requireLocalized(maxAlive in 1..MAX_ALIVE) { translation("error.recipe.max_alive", MAX_ALIVE) }
        (seeds as? ProceduralSamples.Curve)?.sampling?.let { curve ->
            curve.initial
            requireLocalized(maxAlive >= curve.strategy.limit) {
                translation("error.recipe.curve_capacity", curve.strategy.limit)
            }
            requireLocalized(spacing == 0.0 && emitFromTick == 0 && emitUntilTick < 0 && strandSamples == 0) {
                translation("error.recipe.curve_schedule")
            }
        }
        requireLocalized(emitFromTick in 0..MAX_EMIT_TICK) { translation("error.recipe.emit_from", MAX_EMIT_TICK) }
        requireLocalized(emitUntilTick == -1 || emitUntilTick in (emitFromTick + 1)..MAX_EMIT_TICK) {
            translation("error.recipe.emit_window", MAX_EMIT_TICK)
        }
        requireLocalized(strandSamples == 0 || (strandSamples in 2..MAX_RATE && seeds.size % strandSamples == 0 &&
            !visual.lightOnly && visual.model == null && visual.trailTicks == 0 &&
            subEmit == null && emissions.isEmpty())) { translation("error.recipe.strand_appearance") }
        requireLocalized(!strandEdgePairs || (strandSamples >= 4 && strandSamples % 2 == 0)) {
            translation("error.recipe.strand_edge_pairs")
        }
        requireLocalized(visual.uvGrid == null || (visual.model == ParticleUvGrid.CUBE && phases == null &&
            seeds !is ProceduralSamples.Curve && strandSamples == 0 && subEmit == null && emissions.isEmpty())) {
            translation("error.recipe.uv_grid_appearance")
        }
        requireLocalized(visual.lightLevel in 0..15) { translation("error.expression.light") }
        requireLocalized(orbit.length <= MAX_EXPRESSION) { translation("error.recipe.anchor_length", MAX_EXPRESSION) }
        requireLocalized(collisionHalfSize in 0.0..MAX_COLLISION_HALF_SIZE) {
            translation("error.recipe.sweep_size", MAX_COLLISION_HALF_SIZE)
        }
        requireLocalized(collisionSteps in 1..MAX_COLLISION_STEPS) { translation("error.recipe.collision_iterations", MAX_COLLISION_STEPS) }
        requireLocalized(neighborRadius in 0.05..MAX_NEIGHBOR_RADIUS) { translation("error.recipe.neighbor_radius") }
        requireLocalized(simulationRange in 0.0..MAX_SIMULATION_RANGE) {
            translation("error.recipe.simulation_range", MAX_SIMULATION_RANGE)
        }
        requireLocalized(bounce in 0.0..1.0) { translation("error.recipe.bounce") }
        requireLocalized(friction in 0.0..1.0) { translation("error.recipe.friction") }
        for (s in if (seeds is ProceduralSamples) emptyList() else seeds) {
            requireLocalized(s.position.x.isFinite() && s.position.y.isFinite() && s.position.z.isFinite() && s.u.isFinite()) {
                translation("error.recipe.seed_finite")
            }
            s.normal?.let { normal ->
                requireLocalized(normal.x.isFinite() && normal.y.isFinite() && normal.z.isFinite()) { translation("error.mesh.finite") }
            }
            s.meshUv?.let { uv ->
                requireLocalized(uv.u.isFinite() && uv.v.isFinite()) { translation("error.mesh.finite") }
            }
            requireLocalized(s.color.r in 0f..1f && s.color.g in 0f..1f && s.color.b in 0f..1f && s.color.a in 0f..1f) {
                translation("error.recipe.seed_color")
            }
            requireLocalized(s.localIndex >= -1 && s.localIndex <= MAX_SEEDS) { translation("error.recipe.seed_metadata") }
            requireLocalized(s.face >= -1 && s.face <= MAX_FACE_INDEX) { translation("error.recipe.seed_metadata") }
            requireLocalized(s.boundary in 0..3) { translation("error.recipe.seed_metadata") }
            requireLocalized(s.area.isFinite() && s.area >= 0.0) { translation("error.recipe.seed_metadata") }
            requireLocalized(s.member >= -1 && s.member <= MAX_MEMBERS) { translation("error.recipe.seed_metadata") }
        }
        requireLocalized(probes.size <= MAX_PROBES) { translation("error.recipe.probe_count", MAX_PROBES) }
        subEmit?.validate()
        requireLocalized(emissions.size <= RecipeEmission.MAX_RULES) { translation("error.recipe.event_limit", RecipeEmission.MAX_RULES) }
        emissions.forEach(RecipeEmission::validate)
    }

    /** 复制可变输入。程序化采样保留索引声明，不能展开为显式样本表。 */
    internal fun snapshot(): ParticleRecipe = copy(
        seeds = if (seeds is ProceduralSamples) seeds else seeds.toList(),
        visual = visual.copy(),
        variables = LinkedHashMap(variables), state = LinkedHashMap(state), lets = LinkedHashMap(lets),
        birth = LinkedHashMap(birth), motion = LinkedHashMap(motion), emitterUpdate = LinkedHashMap(emitterUpdate),
        probes = probes.toList(), emissions = emissions.map { it.copy(child = it.child.snapshot()) },
        phases = phases?.let {
            it.copy(initLets = LinkedHashMap(it.initLets), tickLets = LinkedHashMap(it.tickLets),
                frameLets = LinkedHashMap(it.frameLets), frame = LinkedHashMap(it.frame))
        },
    )

    /**
     * Java 链式配方。先用 [samples] 指定样本，其余项沿用主构造器默认值。
     * 单项设置保留声明顺序，同名覆盖；传 Map 会替换整张表。
     */
    class Builder internal constructor() {
        private val variables = linkedMapOf<String, Double>()
        private val state = linkedMapOf<String, Double>()
        private val lets = linkedMapOf<String, String>()
        private val birth = linkedMapOf<String, String>()
        private val motion = linkedMapOf<String, String>()
        private val emitterUpdate = linkedMapOf<String, String>()
        private var draft = ParticleRecipe(emptyList(), variables = variables, state = state, lets = lets,
            birth = birth, motion = motion, emitterUpdate = emitterUpdate)

        fun samples(value: List<ParticleSeed>) = apply { draft = draft.copy(seeds = value) }
        fun rate(value: Int) = apply { draft = draft.copy(rate = value) }
        fun interval(ticks: Int) = apply { draft = draft.copy(interval = ticks) }
        fun lifetime(ticks: Int) = apply { draft = draft.copy(lifetime = ticks) }
        fun maxAlive(value: Int) = apply { draft = draft.copy(maxAlive = value) }
        fun follow(value: Boolean) = apply { draft = draft.copy(follow = value) }
        fun spacing(blocks: Double) = apply { draft = draft.copy(spacing = blocks) }
        fun emitFromTick(tick: Int) = apply { draft = draft.copy(emitFromTick = tick) }
        fun emitUntilTick(tick: Int) = apply { draft = draft.copy(emitUntilTick = tick) }

        fun variable(name: String, value: Double) = apply { variables[name] = value }
        fun variables(values: Map<String, Double>) = apply { variables.replaceWith(values) }
        fun state(name: String, value: Double) = apply { state[name] = value }
        fun state(values: Map<String, Double>) = apply { state.replaceWith(values) }
        fun let(name: String, expression: String) = apply { lets[name] = expression }
        fun lets(values: Map<String, String>) = apply { lets.replaceWith(values) }
        fun birth(field: String, expression: String) = apply { birth[field] = expression }
        fun birth(values: Map<String, String>) = apply { birth.replaceWith(values) }
        fun motion(field: String, expression: String) = apply { motion[field] = expression }
        fun motion(values: Map<String, String>) = apply { motion.replaceWith(values) }
        fun emitterUpdate(name: String, expression: String) = apply { emitterUpdate[name] = expression }
        fun emitterUpdate(values: Map<String, String>) = apply { emitterUpdate.replaceWith(values) }
        fun where(expression: String) = apply { draft = draft.copy(where = expression) }
        fun kill(expression: String) = apply { draft = draft.copy(kill = expression) }
        fun orbit(expression: String) = apply { draft = draft.copy(orbit = expression) }
        fun phases(value: ParticleEmitterPhases?) = apply { draft = draft.copy(phases = value) }

        fun visual(value: ParticleVisual) = apply { draft = draft.copy(visual = value) }
        fun lifeCurve(value: ParticleLifeCurve?) = apply { draft = draft.copy(lifeCurve = value) }
        fun strandSamples(value: Int) = apply { draft = draft.copy(strandSamples = value) }
        fun strandEdgePairs(value: Boolean) = apply { draft = draft.copy(strandEdgePairs = value) }
        fun collision(value: RecipeCollision) = apply { draft = draft.copy(collision = value) }
        fun bounce(value: Double) = apply { draft = draft.copy(bounce = value) }
        fun friction(value: Double) = apply { draft = draft.copy(friction = value) }
        fun collisionHalfSize(blocks: Double) = apply { draft = draft.copy(collisionHalfSize = blocks) }
        fun collisionSteps(value: Int) = apply { draft = draft.copy(collisionSteps = value) }
        fun subEmit(value: SubEmit?) = apply { draft = draft.copy(subEmit = value) }
        fun emissions(value: List<RecipeEmission>) = apply { draft = draft.copy(emissions = value) }
        fun entityQuery(value: ParticleEntityQuery) = apply { draft = draft.copy(entityQuery = value) }
        fun neighborRadius(blocks: Double) = apply { draft = draft.copy(neighborRadius = blocks) }
        fun probes(value: List<ParticleProbe>) = apply { draft = draft.copy(probes = value) }
        fun simulationRange(blocks: Double) = apply { draft = draft.copy(simulationRange = blocks) }
        fun preserveSimulation(value: Boolean) = apply { draft = draft.copy(preserveSimulation = value) }

        private fun <T> MutableMap<String, T>.replaceWith(values: Map<String, T>) {
            clear()
            putAll(values)
        }

        /** 校验参数、子发射和公式。复用构建器不会改变已返回的配方。 */
        fun build(): ParticleRecipe {
            // 先拒绝过大的显式表和嵌套子发射，再分配快照。
            draft.validate()
            return draft.snapshot()
        }
    }

    companion object {
        @JvmStatic fun builder(): Builder = Builder()

        const val MAX_FACE_INDEX = 1_000_000
        const val MAX_MEMBERS = 100_000
        const val MAX_PROBES = 64
        /** 显式出生样本表的容量。程序化采样另行校验。 */
        const val MAX_SEEDS = 65_536
        /** 同时存活的粒子数上限；只是安全上界，实际由服务端与客户端配置决定。 */
        const val MAX_ALIVE = Int.MAX_VALUE
        const val MAX_RATE = 1_048_576
        /** 单刻出生尝试上限；走里程发射时按 `budget / rate` 折算成位置数。 */
        const val MAX_BIRTHS_PER_TICK = MAX_RATE
        const val MIN_SPACING = 0.001
        const val MAX_SPACING = 4096.0
        const val MAX_COLLISION_HALF_SIZE = 64.0
        const val MAX_COLLISION_STEPS = 64
        const val MAX_SIMULATION_RANGE = 1_000_000.0
        const val MAX_LIFETIME = 1_000_000
        const val MAX_EMIT_TICK = 1_000_000
        const val MAX_NEIGHBOR_RADIUS = 1024.0
        const val MAX_EXPRESSION = 2048
    }
}
