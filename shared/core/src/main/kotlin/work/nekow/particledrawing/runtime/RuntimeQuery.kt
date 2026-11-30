package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import java.util.UUID

/**
 * 只读世界查询（CP-06）的值类型与缓存。
 *
 * 查询字段是封闭枚举：方块状态只以资源 ID、标签、属性值、光照这几类结构化结果出现，
 * 不允许任意 NBT/字符串查询。宿主实现 [WorldQueryBackend]，同一 tick 的重复查询走缓存。
 */

/** 单点查询能读取的字段。只有请求的字段会被宿主计算。 */
enum class QueryField {
    LOADED,
    BLOCK_ID,
    BLOCK_TAGS,
    BLOCK_PROPERTIES,
    FLUID_ID,
    BLOCK_LIGHT,
    SKY_LIGHT,
    OPEN_SKY,
    SOLID,
    IN_FLUID,
    BIOME,
    BLOCK_ENTITY,
    ENTITY_NEAREST,
    ENTITY_COUNT,
}

/** 区域内扫描顺序；确定性由宿主保证。 */
enum class ScanOrder {
    /** 按 x→y→z 的固定顺序。 */
    ROW_MAJOR,

    /** 离 [RegionQuerySpec.origin] 由近到远。 */
    NEAREST_FIRST,
}

data class EntitySnapshot(
    val uuid: UUID?,
    val type: ResourceId?,
    val position: Vec3,
    val distance: Double,
)

/** 单点查询结果；未加载时 [loaded] 为 false，其它字段保持默认值。 */
data class PointQueryResult(
    val loaded: Boolean = false,
    val blockId: ResourceId? = null,
    val tags: Set<ResourceId> = emptySet(),
    val properties: Map<String, String> = emptyMap(),
    val fluidId: ResourceId? = null,
    val blockLight: Int = 0,
    val skyLight: Int = 0,
    val openSky: Boolean = false,
    val solid: Boolean = false,
    val inFluid: Boolean = false,
    /** 是否真的查询过方块标签；false 时标签谓词无法判定，[matches] 一律返回 false。 */
    val tagsKnown: Boolean = tags.isNotEmpty(),
    val biome: ResourceId? = null,
    val blockEntity: ResourceId? = null,
    val nearestEntity: EntitySnapshot? = null,
    val entityCount: Int = 0,
) {
    /** 方块谓词命中；标签由宿主在 [tags] 里给出，未请求标签时按不匹配处理。 */
    fun matches(matcher: BlockMatcher): Boolean {
        if (matcher.tags.isNotEmpty() && !tagsKnown) return false
        val tagSet = tags
        return matcher.matches(blockId, properties) { it in tagSet }
    }
}

/** 区域查询请求：范围 + 可选方块谓词 + 上限。 */
data class RegionQuerySpec(
    val dimension: ResourceId,
    val box: RuntimeBox,
    val matcher: BlockMatcher? = null,
    val limit: Int = 4096,
    val order: ScanOrder = ScanOrder.ROW_MAJOR,
    val origin: Vec3? = null,
) {
    init {
        require(limit > 0) { "region query limit must be positive" }
        if (order == ScanOrder.NEAREST_FIRST) requireNotNull(origin) { "nearest-first region query needs an origin" }
    }
}

/** 区域命中的方块单元。 */
data class RegionCell(
    val position: Pos3i,
    val blockId: ResourceId?,
    val distance: Double = 0.0,
)

/** 区域查询结果；截断必须显式报告，不允许静默丢数据。 */
data class RegionQueryResult(
    val cells: List<RegionCell>,
    val scanned: Int,
    val loaded: Int,
    val truncated: Boolean,
)

/** 宿主世界查询端口；实现必须只读、线程限定在服务端主线程。 */
interface WorldQueryBackend {
    fun point(dimension: ResourceId, position: Vec3, fields: Set<QueryField>): PointQueryResult

    fun region(spec: RegionQuerySpec): RegionQueryResult
}

/** 查询统计，供指标（CP-16）与诊断使用。 */
data class QueryStats(
    val pointQueries: Int = 0,
    val pointCacheHits: Int = 0,
    val regionQueries: Int = 0,
    val regionCacheHits: Int = 0,
    val lastErrors: Int = 0,
)

/**
 * 每 tick 的查询缓存。
 *
 * 同一游戏刻内相同（维度 + 位置 + 字段）与相同区域请求只查一次世界；
 * [beginTick] 换刻清空。区域结果上限由 [maxRegionEntries] 控制，避免大范围扫描常驻。
 */
class WorldQueryCache(
    private val backend: WorldQueryBackend,
    private val maxPointEntries: Int = 8192,
    private val maxRegionEntries: Int = 64,
) {
    private data class PointKey(val dimension: ResourceId, val x: Long, val y: Long, val z: Long, val fields: Int)

    private val points = object : LinkedHashMap<PointKey, PointQueryResult>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PointKey, PointQueryResult>?): Boolean =
            size > maxPointEntries
    }
    private val regions = object : LinkedHashMap<RegionQuerySpec, RegionQueryResult>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<RegionQuerySpec, RegionQueryResult>?): Boolean =
            size > maxRegionEntries
    }
    private var tick: Long = Long.MIN_VALUE
    private var stats = QueryStats()

    fun beginTick(gameTime: Long) {
        if (gameTime == tick) return
        tick = gameTime
        points.clear()
        regions.clear()
    }

    fun point(dimension: ResourceId, position: Vec3, fields: Set<QueryField> = DEFAULT_FIELDS): PointQueryResult {
        val key = PointKey(dimension, quantize(position.x), quantize(position.y), quantize(position.z), fieldMask(fields))
        points[key]?.let {
            stats = stats.copy(pointQueries = stats.pointQueries + 1, pointCacheHits = stats.pointCacheHits + 1)
            return it
        }
        stats = stats.copy(pointQueries = stats.pointQueries + 1)
        return backend.point(dimension, position, fields).also { points[key] = it }
    }

    fun region(spec: RegionQuerySpec): RegionQueryResult {
        regions[spec]?.let {
            stats = stats.copy(regionQueries = stats.regionQueries + 1, regionCacheHits = stats.regionCacheHits + 1)
            return it
        }
        stats = stats.copy(regionQueries = stats.regionQueries + 1)
        return backend.region(spec).also { regions[spec] = it }
    }

    /** 强制下一次读取重新查询世界（例如事件后对账）。 */
    fun invalidate() {
        points.clear()
        regions.clear()
    }

    fun stats(): QueryStats = stats

    fun resetStats() {
        stats = QueryStats()
    }

    private fun fieldMask(fields: Set<QueryField>): Int =
        fields.fold(0) { mask, field -> mask or (1 shl field.ordinal) }

    private fun quantize(value: Double): Long = value.toRawBits()

    companion object {
        @JvmField
        val DEFAULT_FIELDS: Set<QueryField> = setOf(
            QueryField.LOADED, QueryField.BLOCK_ID, QueryField.BLOCK_LIGHT, QueryField.SKY_LIGHT,
            QueryField.OPEN_SKY, QueryField.SOLID, QueryField.IN_FLUID,
        )
    }
}
