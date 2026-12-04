package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 运行时原子能力的公共值类型。
 *
 * 这一层不依赖 Minecraft：实例身份、所有者、锚点、错误码都在这里定义，
 * 平台层只负责把世界、命令和网络接到这些语义上。
 */

// ── 位置与范围 ────────────────────────────────────────────────────────────────

/** 方块坐标（整数）。世界坐标向下取整后得到方块位置。 */
data class Pos3i(val x: Int, val y: Int, val z: Int) {
    fun offset(x: Int = 0, y: Int = 0, z: Int = 0) = Pos3i(this.x + x, this.y + y, this.z + z)
    fun center() = Vec3(x + 0.5, y + 0.5, z + 0.5)
    fun lowCorner() = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
    fun packed() = "${x},${y},${z}"

    companion object {
        @JvmStatic
        fun containing(position: Vec3) = Pos3i(
            floor(position.x).toInt(), floor(position.y).toInt(), floor(position.z).toInt(),
        )

        @JvmStatic
        fun parse(text: String): Pos3i? {
            val parts = text.split(',')
            if (parts.size != 3) return null
            val values = parts.map { it.trim().toIntOrNull() ?: return null }
            return Pos3i(values[0], values[1], values[2])
        }
    }
}

/** 轴对齐范围；两个角会归一化，查询不会因为顺序写反而失效。 */
data class RuntimeBox(val low: Vec3, val high: Vec3) {
    val center: Vec3 get() = Vec3((low.x + high.x) / 2.0, (low.y + high.y) / 2.0, (low.z + high.z) / 2.0)
    val size: Vec3 get() = Vec3(high.x - low.x, high.y - low.y, high.z - low.z)
    val volume: Double get() = size.x * size.y * size.z

    fun contains(position: Vec3) = position.x in low.x..high.x && position.y in low.y..high.y && position.z in low.z..high.z
    fun contains(pos: Pos3i) = pos.x + 1 > low.x && pos.x < high.x && pos.y + 1 > low.y && pos.y < high.y && pos.z + 1 > low.z && pos.z < high.z
    fun expand(amount: Double) = RuntimeBox(
        Vec3(low.x - amount, low.y - amount, low.z - amount),
        Vec3(high.x + amount, high.y + amount, high.z + amount),
    )
    fun intersect(other: RuntimeBox) = RuntimeBox(
        Vec3(max(low.x, other.low.x), max(low.y, other.low.y), max(low.z, other.low.z)),
        Vec3(min(high.x, other.high.x), min(high.y, other.high.y), min(high.z, other.high.z)),
    )
    fun intersects(other: RuntimeBox) = low.x <= other.high.x && high.x >= other.low.x &&
        low.y <= other.high.y && high.y >= other.low.y && low.z <= other.high.z && high.z >= other.low.z

    /** 范围内的方块坐标个数；[high] 按半开区间处理，超长范围先钳到 [limit]。 */
    fun blockCount(limit: Long = MAX_BLOCKS): Long = totalBlocks(limit)

    /** 未钳制的方块数量；溢出时返回 [Long.MAX_VALUE]，供调用方显式判断是否超限。 */
    fun rawBlockCount(): Long = totalBlocks(Long.MAX_VALUE)

    private fun totalBlocks(limit: Long): Long {
        val fx = (ceil(high.x - 1.0E-9) - floor(low.x)).toLong()
        val fy = (ceil(high.y - 1.0E-9) - floor(low.y)).toLong()
        val fz = (ceil(high.z - 1.0E-9) - floor(low.z)).toLong()
        if (fx <= 0 || fy <= 0 || fz <= 0) return 0
        val total = fx.toDouble() * fy.toDouble() * fz.toDouble()
        return total.coerceIn(0.0, limit.toDouble()).toLong()
    }

    companion object {
        const val MAX_BLOCKS = 262_144L

        @JvmStatic
        fun of(a: Vec3, b: Vec3) = RuntimeBox(
            Vec3(min(a.x, b.x), min(a.y, b.y), min(a.z, b.z)),
            Vec3(max(a.x, b.x), max(a.y, b.y), max(a.z, b.z)),
        )

        @JvmStatic
        fun around(position: Vec3, radius: Double) = RuntimeBox(
            Vec3(position.x - radius, position.y - radius, position.z - radius),
            Vec3(position.x + radius, position.y + radius, position.z + radius),
        )

        @JvmStatic
        fun between(low: Pos3i, high: Pos3i) = RuntimeBox(
            Vec3(min(low.x, high.x).toDouble(), min(low.y, high.y).toDouble(), min(low.z, high.z).toDouble()),
            Vec3((max(low.x, high.x) + 1).toDouble(), (max(low.y, high.y) + 1).toDouble(), (max(low.z, high.z) + 1).toDouble()),
        )
    }
}

// ── 错误与结果 ────────────────────────────────────────────────────────────────

/** 结构化错误码；命令层按码翻译，不把内部异常文本直接丢给玩家。 */
enum class RuntimeErrorCode {
    NOT_FOUND,
    ALREADY_EXISTS,
    LIMIT_REACHED,
    INVALID_ARGUMENT,
    INVALID_STATE,
    OWNER_INVALID,
    QUERY_FAILED,
    DEPENDENCY_MISSING,
    VERSION_MISMATCH,
    UNSUPPORTED,
    FORBIDDEN,
    INTERNAL,
}

/**
 * 一次运行时操作的错误。
 *
 * @param code 错误类别
 * @param target 出错对象（实例名、定义名、成员 key 等）
 * @param field 具体字段
 * @param detail 补充信息，可为空；命令层只在有值时拼接
 */
data class RuntimeError(
    val code: RuntimeErrorCode,
    val target: String? = null,
    val field: String? = null,
    val detail: String? = null,
) {
    fun withTarget(value: String?): RuntimeError = copy(target = value ?: target)

    companion object {
        @JvmStatic fun notFound(target: String?) = RuntimeError(RuntimeErrorCode.NOT_FOUND, target)
        @JvmStatic fun exists(target: String?) = RuntimeError(RuntimeErrorCode.ALREADY_EXISTS, target)
        @JvmStatic fun limit(target: String? = null, detail: String? = null) = RuntimeError(RuntimeErrorCode.LIMIT_REACHED, target, detail = detail)
        @JvmStatic fun invalid(field: String? = null, detail: String? = null) = RuntimeError(RuntimeErrorCode.INVALID_ARGUMENT, field = field, detail = detail)
        @JvmStatic fun state(target: String? = null, detail: String? = null) = RuntimeError(RuntimeErrorCode.INVALID_STATE, target, detail = detail)
        @JvmStatic fun unsupported(detail: String? = null) = RuntimeError(RuntimeErrorCode.UNSUPPORTED, detail = detail)
        @JvmStatic fun internal(detail: String? = null) = RuntimeError(RuntimeErrorCode.INTERNAL, detail = detail)
    }
}

/** 准备阶段的校验失败：命令层捕获后转成一条失败回复，不执行任何变更。 */
class RuntimeValidationException(val error: RuntimeError) : IllegalArgumentException(error.code.name)

// ── 所有者 ────────────────────────────────────────────────────────────────────

enum class OwnerKind { ENTITY, BLOCK, REGION, ITEM, CUSTOM }

/** 所有者失效后的处理策略。 */
enum class OwnerPolicy {
    /** 只标记不可用，实例继续运行；适合实体换维度之类的短暂空档。 */
    RETAIN,

    /** 停止出生，现存成员自然走完。 */
    STOP,

    /** 立即清理实例。 */
    REMOVE,

    /** 等所有者重新出现后由对账器重建。 */
    RESTART,
}

enum class OwnerStatus { VALID, INVALID, UNKNOWN }

/** 所有者当前状态；位置由 CP-03 的锚点解析给出，这里只做有效性判断。 */
data class OwnerState(
    val status: OwnerStatus,
    val position: Vec3? = null,
    val detail: String? = null,
) {
    val valid: Boolean get() = status == OwnerStatus.VALID

    companion object {
        @JvmField val VALID = OwnerState(OwnerStatus.VALID)
        @JvmField val UNKNOWN = OwnerState(OwnerStatus.UNKNOWN)
        @JvmStatic fun invalid(detail: String? = null) = OwnerState(OwnerStatus.INVALID, detail = detail)
    }
}

/**
 * 封闭的方块谓词：身份集合（方块 ID 或标签，任一命中）加属性约束（全部满足）。
 *
 * 标签判断需要宿主提供 `hasTag`，核心只定义语义，这样谓词可以脱离世界单测。
 */
data class BlockMatcher(
    val ids: Set<ResourceId> = emptySet(),
    val tags: Set<ResourceId> = emptySet(),
    val properties: Map<String, Set<String>> = emptyMap(),
    val negate: Boolean = false,
) {
    val isUnconstrained: Boolean get() = ids.isEmpty() && tags.isEmpty() && properties.isEmpty()

    fun matches(blockId: ResourceId?, blockProperties: Map<String, String>, hasTag: (ResourceId) -> Boolean): Boolean {
        if (isUnconstrained) return !negate
        if (blockId == null) return negate
        val identity = if (ids.isEmpty() && tags.isEmpty()) true else blockId in ids || tags.any(hasTag)
        val propertyHit = properties.all { (key, allowed) ->
            val value = blockProperties[key]
            value != null && value in allowed
        }
        val hit = identity && propertyHit
        return if (negate) !hit else hit
    }

    companion object {
        @JvmField val ANY = BlockMatcher()
        @JvmStatic fun id(value: ResourceId) = BlockMatcher(ids = setOf(value))
        @JvmStatic fun tag(value: ResourceId) = BlockMatcher(tags = setOf(value))
    }
}

/**
 * 所有者引用。
 *
 * 身份按值比较：方块/区域带维度与坐标，实体/物品带 UUID 与 epoch。
 * 方块被替换成另一种方块时仍算同一 owner（位置相同），是否继续有效由 [BlockMatcher] 判断。
 */
sealed interface OwnerRef {
    val kind: OwnerKind
    val dimension: ResourceId?

    data class Entity(val uuid: UUID, val epoch: Long = 0) : OwnerRef {
        override val kind: OwnerKind get() = OwnerKind.ENTITY
        override val dimension: ResourceId? get() = null
    }

    data class Block(
        override val dimension: ResourceId,
        val position: Pos3i,
        val matcher: BlockMatcher = BlockMatcher.ANY,
    ) : OwnerRef {
        override val kind: OwnerKind get() = OwnerKind.BLOCK
    }

    data class Region(
        override val dimension: ResourceId,
        val low: Pos3i,
        val high: Pos3i,
        val matcher: BlockMatcher = BlockMatcher.ANY,
        val limit: Int = 4096,
    ) : OwnerRef {
        override val kind: OwnerKind get() = OwnerKind.REGION
        val box: RuntimeBox get() = RuntimeBox.between(low, high)
    }

    data class Item(val uuid: UUID, val epoch: Long = 0) : OwnerRef {
        override val kind: OwnerKind get() = OwnerKind.ITEM
        override val dimension: ResourceId? get() = null
    }

    data class Custom(val id: ResourceId, val key: String) : OwnerRef {
        override val kind: OwnerKind get() = OwnerKind.CUSTOM
        override val dimension: ResourceId? get() = null
    }
}

/** owner 变化后的动作；由 CP-02 政策映射，守卫/对账只消费结果。 */
enum class OwnerReaction { KEEP, STOP_EMITTING, REMOVE, RESTART }

fun OwnerPolicy.reaction(): OwnerReaction = when (this) {
    OwnerPolicy.RETAIN -> OwnerReaction.KEEP
    OwnerPolicy.STOP -> OwnerReaction.STOP_EMITTING
    OwnerPolicy.REMOVE -> OwnerReaction.REMOVE
    OwnerPolicy.RESTART -> OwnerReaction.RESTART
}

// ── 锚点与帧 ──────────────────────────────────────────────────────────────────

/**
 * 世界坐标系中的一次定位结果。
 *
 * @param origin 世界坐标原点
 * @param yawDegrees 朝向（水平，角度制）
 * @param pitchDegrees 俯仰（角度制）
 * @param scale 整体缩放
 * @param velocity 可选的每刻速度
 */
data class Frame(
    val origin: Vec3,
    val yawDegrees: Double = 0.0,
    val pitchDegrees: Double = 0.0,
    val scale: Double = 1.0,
    val velocity: Vec3 = Vec3.ZERO,
) {
    /**
     * 把局部偏移按当前朝向旋转后叠加到原点；[local] 为 false 时直接加世界偏移。
     *
     * 朝向约定与项目其它实体锚点一致：先绕 X 轴转 pitch，再绕 Y 轴转负 yaw（MC 视角朝向）。
     */
    fun apply(offset: Vec3, local: Boolean): Vec3 {
        if (!local) return origin.add(offset.scale(scale))
        val yaw = -Math.toRadians(yawDegrees)
        val pitch = Math.toRadians(pitchDegrees)
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cx = cos(pitch)
        val sx = sin(pitch)
        val y1 = offset.y * cx - offset.z * sx
        val z1 = offset.y * sx + offset.z * cx
        val x = offset.x * cy + z1 * sy
        val z = -offset.x * sy + z1 * cy
        return Vec3(origin.x + x * scale, origin.y + y1 * scale, origin.z + z * scale)
    }

    companion object {
        @JvmField val ORIGIN = Frame(Vec3.ZERO)
        @JvmStatic fun at(position: Vec3) = Frame(position)
        @JvmStatic fun lookingAt(position: Vec3, target: Vec3): Frame {
            val delta = target.subtract(position)
            val horizontal = delta.horizontalDistance()
            val yaw = Math.toDegrees(kotlin.math.atan2(-delta.x, delta.z))
            val pitch = Math.toDegrees(-kotlin.math.atan2(delta.y, horizontal))
            return Frame(position, yaw, pitch)
        }
    }
}

/**
 * 锚点声明。
 *
 * 与 [OwnerRef] 分开：owner 回答“属于谁”，anchor 回答“放在哪”；
 * 同一实例可以 owner 是区域、anchor 是区域中心，也可以逐成员用不同锚点。
 */
sealed interface AnchorSpec {
    data class Fixed(val position: Vec3) : AnchorSpec

    data class Entity(val uuid: UUID, val offset: Vec3 = Vec3.ZERO, val local: Boolean = false) : AnchorSpec

    data class OwnerAnchor(val owner: OwnerRef, val offset: Vec3 = Vec3.ZERO, val local: Boolean = false) : AnchorSpec

    /** 命名点集中的第 [index] 个点；点集在服务端内存中，锚点取快照。 */
    data class PointSetAnchor(val name: String, val index: Int = 0) : AnchorSpec

    /** 成员自身位置（由源码元素提供），偏移相对该位置。 */
    data class MemberAnchor(val offset: Vec3 = Vec3.ZERO, val local: Boolean = false) : AnchorSpec
}

/** 锚点解析端口；平台实现负责取实体、方块、点集位置。解析失败返回 null，不抛异常。 */
fun interface AnchorResolver {
    fun resolve(anchor: AnchorSpec): Frame?
}

/** 实例锚点解析上下文：成员锚点需要成员位置，其它锚点由宿主解析。 */
data class AnchorContext(
    val memberPosition: Vec3? = null,
    val memberFrame: Frame? = null,
    /** 解析点集锚点等需要维度上下文时使用。 */
    val dimension: work.nekow.particledrawing.math.ResourceId? = null,
)

// ── 实例 ──────────────────────────────────────────────────────────────────────

enum class InstanceState {
    STARTING,
    RUNNING,
    STOPPING,
    FINISHED,
    FAILED,
    ;

    val terminal: Boolean get() = this == FINISHED || this == FAILED
}

/** 与现有配方模式一一对应，另有纯逻辑实例（不直接发行粒子）。 */
enum class InstanceMode { STANDARD, INSTANCED, SYNCED, GPU, LOGICAL }

/**
 * 实例记录。
 *
 * 成员数量是冗余字段，由成员集合变更后同步，方便列表/查询不必反查每个实例。
 * [generation] 随每次元数据更新递增，异步回调可用它拒绝过期操作。
 */
data class InstanceRecord(
    val id: UUID,
    val name: String?,
    val definition: ResourceId?,
    val owner: OwnerRef?,
    val anchor: AnchorSpec,
    val dimension: ResourceId,
    val state: InstanceState,
    val mode: InstanceMode,
    val createdTick: Long,
    val createdGameTime: Long,
    val members: Int = 0,
    val tags: Set<String> = emptySet(),
    val priority: Int = 0,
    val policy: OwnerPolicy = OwnerPolicy.RETAIN,
    val lastError: RuntimeError? = null,
    val generation: Long = 1,
) {
    fun matches(query: InstanceQuery): Boolean {
        if (query.dimension != null && query.dimension != dimension) return false
        if (query.namePattern != null && (name == null || !NameGlob.matches(query.namePattern, name))) return false
        if (query.owner != null && query.owner != owner) return false
        if (query.definition != null && query.definition != definition) return false
        if (query.states.isNotEmpty() && state !in query.states) return false
        if (query.tags.isNotEmpty() && !tags.containsAll(query.tags)) return false
        if (query.createdAfterTick != null && createdTick < query.createdAfterTick) return false
        if (query.priorityAtLeast != null && priority < query.priorityAtLeast) return false
        return true
    }
}

/** 实例查询条件；空字段表示不过滤。 */
data class InstanceQuery(
    val dimension: ResourceId? = null,
    val namePattern: String? = null,
    val owner: OwnerRef? = null,
    val definition: ResourceId? = null,
    val states: Set<InstanceState> = emptySet(),
    val tags: Set<String> = emptySet(),
    val createdAfterTick: Long? = null,
    val priorityAtLeast: Int? = null,
    val limit: Int = 256,
)

/**
 * 实例注册表（CP-01）。
 *
 * 职责只有身份与查询：创建/停止由调用方执行，注册表不决定实例如何衰减。
 * 名字是维度内别名；ID 全局唯一且永不复用。
 */
class InstanceRegistry(private val maxInstances: Int = MAX_INSTANCES) {
    private val records = linkedMapOf<UUID, InstanceRecord>()
    private val aliases = hashMapOf<AliasKey, UUID>()

    private data class AliasKey(val dimension: ResourceId, val name: String)

    fun capacityFull(): Boolean = records.size >= maxInstances

    /** 登记一个新实例；名字在同一维度内必须唯一。 */
    fun insert(record: InstanceRecord): RuntimeError? {
        if (record.id in records) return RuntimeError.exists(record.id.toString())
        if (capacityFull()) return RuntimeError.limit()
        val name = record.name
        if (name != null) {
            val key = AliasKey(record.dimension, name)
            if (key in aliases) return RuntimeError.exists(name)
            aliases[key] = record.id
        }
        records[record.id] = record
        return null
    }

    fun get(id: UUID): InstanceRecord? = records[id]

    /** 按维度内名称别名查找。 */
    fun find(dimension: ResourceId, name: String): InstanceRecord? = aliases[AliasKey(dimension, name)]?.let(records::get)

    fun nameOf(id: UUID): String? = records[id]?.name

    /** 重命名；旧别名立即失效。 */
    fun rename(id: UUID, name: String?): RuntimeError? {
        val record = records[id] ?: return RuntimeError.notFound(id.toString())
        if (record.name == name) return null
        record.name?.let { aliases.remove(AliasKey(record.dimension, it)) }
        if (name != null) {
            val key = AliasKey(record.dimension, name)
            val holder = aliases[key]
            if (holder != null && holder != id) {
                record.name?.let { aliases[AliasKey(record.dimension, it)] = id }
                return RuntimeError.exists(name)
            }
            aliases[key] = id
        }
        records[id] = record.copy(name = name, generation = record.generation + 1)
        return null
    }

    /** 更新记录；不存在返回 null。generation 自动递增。名字/维度只能通过 [rename] 修改。 */
    fun update(id: UUID, transform: (InstanceRecord) -> InstanceRecord): InstanceRecord? {
        val record = records[id] ?: return null
        val transformed = transform(record)
        check(transformed.name == record.name && transformed.dimension == record.dimension) {
            "use rename to change instance name or dimension"
        }
        val next = transformed.copy(generation = record.generation + 1)
        records[id] = next
        return next
    }

    fun remove(id: UUID): InstanceRecord? {
        val record = records.remove(id) ?: return null
        record.name?.let { aliases.remove(AliasKey(record.dimension, it)) }
        return record
    }

    fun query(query: InstanceQuery): List<InstanceRecord> =
        records.values.asSequence().filter { it.matches(query) }.take(query.limit.coerceAtLeast(0)).toList()

    fun count(): Int = records.size

    fun countIn(dimension: ResourceId): Int = records.values.count { it.dimension == dimension }

    fun names(dimension: ResourceId): List<String> =
        records.values.filter { it.dimension == dimension }.mapNotNull { it.name }

    fun all(): List<InstanceRecord> = records.values.toList()

    fun clear() {
        records.clear()
        aliases.clear()
    }

    companion object {
        const val MAX_INSTANCES = 1_000_000
    }
}

// ── 名称通配 ──────────────────────────────────────────────────────────────────

/** 简单通配：`*` 匹配任意长度，`?` 匹配一个字符；按完整名字匹配。 */
object NameGlob {
    fun matches(pattern: String, value: String): Boolean {
        if (pattern == "*") return true
        if (pattern.indexOf('*') < 0 && pattern.indexOf('?') < 0) return pattern == value
        val regex = buildString {
            append('^')
            for (char in pattern) {
                when (char) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    else -> append(Regex.escape(char.toString()))
                }
            }
            append('$')
        }
        return Regex(regex).matches(value)
    }

    fun select(pattern: String, candidates: Collection<String>): List<String> =
        candidates.filter { matches(pattern, it) }
}

// ── 小工具 ────────────────────────────────────────────────────────────────────

/** 把用户输入的名字规范成成员/定义键：只允许字母数字与 `_.:-/`。 */
fun requireRuntimeName(value: String, field: String): String {
    requireLocalized(value.length in 1..MAX_NAME && value.matches(NAME)) {
        translation("error.runtime.name", field, MAX_NAME)
    }
    return value
}

internal const val MAX_NAME = 64
private val NAME = Regex("[A-Za-z0-9_.:/-]+")
