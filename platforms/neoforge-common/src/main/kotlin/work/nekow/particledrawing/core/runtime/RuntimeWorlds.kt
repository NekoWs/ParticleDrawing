package work.nekow.particledrawing.core.runtime

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.Property
import java.util.UUID
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.platform.toMinecraft
import work.nekow.particledrawing.runtime.AnchorContext
import work.nekow.particledrawing.runtime.AnchorSpec
import work.nekow.particledrawing.runtime.BlockMatcher
import work.nekow.particledrawing.runtime.EntitySnapshot
import work.nekow.particledrawing.runtime.Frame
import work.nekow.particledrawing.runtime.OwnerRef
import work.nekow.particledrawing.runtime.OwnerState
import work.nekow.particledrawing.runtime.OwnerStatus
import work.nekow.particledrawing.runtime.PointQueryResult
import work.nekow.particledrawing.runtime.Pos3i
import work.nekow.particledrawing.runtime.QueryField
import work.nekow.particledrawing.runtime.RegionCell
import work.nekow.particledrawing.runtime.RegionQueryResult
import work.nekow.particledrawing.runtime.RegionQuerySpec
import work.nekow.particledrawing.runtime.SampleBoundaries
import work.nekow.particledrawing.runtime.SampleMetadata
import work.nekow.particledrawing.runtime.SamplePoint
import work.nekow.particledrawing.runtime.ScanOrder
import work.nekow.particledrawing.runtime.WorldQueryBackend
import work.nekow.particledrawing.util.ParticleUtils

/**
 * 世界查询与 owner/锚点解析的宿主实现（CP-03 / CP-06）。
 *
 * 全部只读：方块、光照、群系、实体都通过服务端世界读取；查询预算按 tick 计数，
 * 超限时返回未加载/截断等显式状态，不静默伪装成功。
 */
internal object RuntimeWorlds {
    private val logger = org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing")
    private var queryBudget = 65_536

    fun beginTick(maxQueries: Int = 65_536) {
        queryBudget = maxQueries
    }

    fun dimension(level: Level): ResourceId {
        val id = work.nekow.particledrawing.platform.PlatformCompat.keyId(level.dimension())
        return ResourceId(id.namespace, id.path)
    }

    fun level(dimension: ResourceId): ServerLevel? {
        val server = RuntimeServer.server ?: return null
        return server.allLevels.firstOrNull { dimension(it) == dimension }
    }

    /** 返回 false 表示本 tick 查询额度用完。 */
    fun consumeQuery(): Boolean {
        if (queryBudget <= 0) return false
        // CP-14：先扣全局预算账本，再扣本刻硬上限。
        if (RuntimeServer.requestQueries(1) <= 0) return false
        queryBudget--
        return true
    }

    // ── WorldQueryBackend ───────────────────────────────────────────────────

    fun backend(): WorldQueryBackend = Backend

    private object Backend : WorldQueryBackend {
        override fun point(dimension: ResourceId, position: Vec3, fields: Set<QueryField>): PointQueryResult {
            val level = level(dimension) ?: return PointQueryResult()
            if (!consumeQuery()) return PointQueryResult()
            return pointAt(level, position, fields)
        }

        override fun region(spec: RegionQuerySpec): RegionQueryResult {
            val level = level(spec.dimension) ?: return RegionQueryResult(emptyList(), 0, 0, false)
            if (!consumeQuery()) return RegionQueryResult(emptyList(), 0, 0, true)
            return regionAt(level, spec)
        }
    }

    fun pointAt(level: ServerLevel, position: Vec3, fields: Set<QueryField>): PointQueryResult {
        val pos = BlockPos.containing(position.toMinecraft())
        if (!level.chunkSource.hasChunk(pos.x shr 4, pos.z shr 4)) return PointQueryResult()
        val state = level.getBlockState(pos)
        val fluid = level.getFluidState(pos)
        val local = position.subtract(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble())
        val solid = if (QueryField.SOLID in fields) {
            state.getCollisionShape(level, pos).toAabbs().any { box ->
                local.x > box.minX - 1.0E-6 && local.x < box.maxX + 1.0E-6 &&
                    local.y > box.minY - 1.0E-6 && local.y < box.maxY + 1.0E-6 &&
                    local.z > box.minZ - 1.0E-6 && local.z < box.maxZ + 1.0E-6
            }
        } else false
        val inFluid = if (QueryField.IN_FLUID in fields) {
            !fluid.isEmpty && position.y - pos.y < fluid.getHeight(level, pos)
        } else false
        val nearest = if (QueryField.ENTITY_NEAREST in fields || QueryField.ENTITY_COUNT in fields) {
            nearestEntity(level, position, 8.0)
        } else null
        val entityCount = if (QueryField.ENTITY_COUNT in fields) {
            level.getEntities(null, net.minecraft.world.phys.AABB.ofSize(position.toMinecraft(), 16.0, 16.0, 16.0)) {
                it.isAlive && !it.isSpectator
            }.size
        } else 0
        return PointQueryResult(
            loaded = true,
            blockId = if (QueryField.BLOCK_ID in fields) blockId(state) else null,
            tags = if (QueryField.BLOCK_TAGS in fields) blockTags(state) else emptySet(),
            tagsKnown = QueryField.BLOCK_TAGS in fields,
            properties = if (QueryField.BLOCK_PROPERTIES in fields) blockProperties(state) else emptyMap(),
            fluidId = if (QueryField.FLUID_ID in fields && !fluid.isEmpty) fluidId(level, pos) else null,
            blockLight = if (QueryField.BLOCK_LIGHT in fields) level.getBrightness(LightLayer.BLOCK, pos) else 0,
            skyLight = if (QueryField.SKY_LIGHT in fields) level.getBrightness(LightLayer.SKY, pos) else 0,
            openSky = QueryField.OPEN_SKY in fields && level.canSeeSky(pos),
            solid = solid,
            inFluid = inFluid,
            biome = if (QueryField.BIOME in fields) {
                runCatching {
                    val key = work.nekow.particledrawing.platform.PlatformCompat.biomeId(level, pos) ?: return@runCatching null
                    ResourceId(key.namespace, key.path)
                }.onFailure { error ->
                    RuntimeServer.metrics.increment("global", "world_query_field_failures")
                    logger.debug("biome query failed at {}: {}", pos, error.message)
                }.getOrNull()
            } else null,
            blockEntity = if (QueryField.BLOCK_ENTITY in fields) {
                runCatching {
                    val blockEntity = level.getBlockEntity(pos) ?: return@runCatching null
                    val key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.type) ?: return@runCatching null
                    ResourceId(key.namespace, key.path)
                }.onFailure { error ->
                    RuntimeServer.metrics.increment("global", "world_query_field_failures")
                    logger.debug("block entity query failed at {}: {}", pos, error.message)
                }.getOrNull()
            } else null,
            nearestEntity = nearest,
            entityCount = entityCount,
        )
    }

    fun regionAt(level: ServerLevel, spec: RegionQuerySpec): RegionQueryResult {
        val low = BlockPos(
            kotlin.math.floor(spec.box.low.x).toInt(),
            kotlin.math.floor(spec.box.low.y).toInt(),
            kotlin.math.floor(spec.box.low.z).toInt(),
        )
        val high = BlockPos(
            kotlin.math.ceil(spec.box.high.x - 1.0E-9).toInt() - 1,
            kotlin.math.ceil(spec.box.high.y - 1.0E-9).toInt() - 1,
            kotlin.math.ceil(spec.box.high.z - 1.0E-9).toInt() - 1,
        )
        val cells = ArrayList<RegionCell>()
        var scanned = 0
        var loaded = 0
        var matched = 0
        var truncated = false
        val origin = spec.origin
        val budget = maxOf(spec.limit * 8, 4096)
        for (pos in BlockPos.betweenClosed(low, high)) {
            if (scanned >= budget) {
                truncated = true
                break
            }
            scanned++
            if (!level.chunkSource.hasChunk(pos.x shr 4, pos.z shr 4)) continue
            loaded++
            val state = level.getBlockState(pos)
            val matcher = spec.matcher
            if (matcher != null) {
                val id = blockId(state)
                val keys = if (matcher.tags.isEmpty()) emptySet() else blockTags(state)
                if (!matcher.matches(id, blockProperties(state)) { it in keys }) continue
            }
            matched++
            if (cells.size < spec.limit) {
                val distance = if (origin != null) {
                    val center = Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
                    center.distanceToSqr(origin)
                } else 0.0
                cells += RegionCell(Pos3i(pos.x, pos.y, pos.z), blockId(state), distance)
            } else {
                truncated = true
            }
        }
        if (spec.order == ScanOrder.NEAREST_FIRST) cells.sortBy { it.distance }
        return RegionQueryResult(cells, scanned, loaded, truncated)
    }

    // ── owner 解析 ─────────────────────────────────────────────────────────

    fun ownerState(owner: OwnerRef): OwnerState = when (owner) {
        is OwnerRef.Entity -> {
            val entity = findEntity(owner.uuid)
            if (entity != null && entity.isAlive) OwnerState(OwnerStatus.VALID, entity.position().toCore())
            else OwnerState.invalid("entity missing")
        }
        is OwnerRef.Item -> OwnerState.invalid("item owner is not supported")
        is OwnerRef.Custom -> OwnerState(OwnerStatus.VALID)
        is OwnerRef.Block -> blockOwnerState(owner)
        is OwnerRef.Region -> regionOwnerState(owner)
    }

    private fun blockOwnerState(owner: OwnerRef.Block): OwnerState {
        val level = level(owner.dimension) ?: return OwnerState(OwnerStatus.UNKNOWN, detail = "dimension not loaded")
        val pos = BlockPos(owner.position.x, owner.position.y, owner.position.z)
        if (!level.chunkSource.hasChunk(pos.x shr 4, pos.z shr 4)) return OwnerState(OwnerStatus.UNKNOWN, detail = "chunk not loaded")
        val state = level.getBlockState(pos)
        val keys = blockTags(state)
        val hit = owner.matcher.matches(blockId(state), blockProperties(state)) { it in keys }
        return if (hit) OwnerState(OwnerStatus.VALID, Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)) else OwnerState.invalid("block predicate mismatch")
    }

    private fun regionOwnerState(owner: OwnerRef.Region): OwnerState {
        val level = level(owner.dimension) ?: return OwnerState(OwnerStatus.UNKNOWN, detail = "dimension not loaded")
        val low = BlockPos(owner.low.x, owner.low.y, owner.low.z)
        val high = BlockPos(owner.high.x, owner.high.y, owner.high.z)
        var visited = 0
        for (pos in BlockPos.betweenClosed(low, high)) {
            if (visited++ > owner.limit) break
            if (!level.chunkSource.hasChunk(pos.x shr 4, pos.z shr 4)) continue
            val state = level.getBlockState(pos)
            val keys = blockTags(state)
            if (owner.matcher.matches(blockId(state), blockProperties(state)) { it in keys }) {
                return OwnerState(
                    OwnerStatus.VALID,
                    Vec3(owner.low.x + 0.5, (owner.low.y + owner.high.y + 1) * 0.5, owner.low.z + 0.5),
                )
            }
        }
        return OwnerState.invalid("no matching blocks in region")
    }

    /** owner 的参考帧：实体带朝向，方块/区域取中心；用于没有显式锚点的实例跟随。 */
    fun ownerFrame(owner: OwnerRef, fallbackYaw: Double, fallbackPitch: Double): Frame? = when (owner) {
        is OwnerRef.Entity -> {
            val entity = findEntity(owner.uuid) ?: return null
            Frame(entity.position().toCore(), entity.yRot.toDouble(), entity.xRot.toDouble(), velocity = entity.deltaMovement.toCore())
        }
        is OwnerRef.Block -> owner.position.center().let { Frame(it) }
        is OwnerRef.Region -> ownerPosition(owner)?.let { Frame(it) }
        else -> null
    }

    fun ownerPosition(owner: OwnerRef): Vec3? = when (owner) {
        is OwnerRef.Entity -> findEntity(owner.uuid)?.position()?.toCore()
        is OwnerRef.Block -> owner.position.center()
        is OwnerRef.Region -> Vec3(
            (owner.low.x + owner.high.x + 1) * 0.5,
            (owner.low.y + owner.high.y + 1) * 0.5,
            (owner.low.z + owner.high.z + 1) * 0.5,
        )
        is OwnerRef.Item -> null
        is OwnerRef.Custom -> null
    }

    // ── 锚点解析 ───────────────────────────────────────────────────────────

    fun resolveAnchor(anchor: AnchorSpec, context: AnchorContext = AnchorContext()): Frame? = when (anchor) {
        is AnchorSpec.Fixed -> Frame.at(anchor.position)
        is AnchorSpec.MemberAnchor -> {
            val base = context.memberFrame ?: context.memberPosition?.let(Frame::at) ?: return null
            Frame(base.apply(anchor.offset, anchor.local), base.yawDegrees, base.pitchDegrees, base.scale, base.velocity)
        }
        is AnchorSpec.Entity -> {
            val entity = findEntity(anchor.uuid) ?: return null
            frameOfEntity(entity, anchor.offset, anchor.local)
        }
        is AnchorSpec.OwnerAnchor -> {
            val owner = anchor.owner
            when (owner) {
                is OwnerRef.Entity -> {
                    val entity = findEntity(owner.uuid) ?: return null
                    frameOfEntity(entity, anchor.offset, anchor.local)
                }
                else -> {
                    val position = ownerPosition(owner) ?: return null
                    Frame.at(position).apply(anchor.offset, anchor.local).let { Frame(it) }
                }
            }
        }
        is AnchorSpec.PointSetAnchor -> {
            val level = context.dimension?.let(::level) ?: RuntimeServer.anyLevel() ?: return null
            work.nekow.particledrawing.api.PointSets.find(ParticleUtils.dimensionUUID(level), anchor.name)
                ?.points?.points?.getOrNull(anchor.index)?.let { Frame.at(it) }
        }
    }

    /** 实体身份不绑定维度，按全部已加载维度查找。 */
    private fun findEntity(uuid: UUID): Entity? {
        val server = RuntimeServer.server ?: return null
        for (level in server.allLevels) {
            level.getEntity(uuid)?.let { return it }
        }
        return null
    }

    private fun frameOfEntity(entity: Entity, offset: Vec3, local: Boolean): Frame {
        val attach = work.nekow.particledrawing.util.AttachMath.resolve(
            entity.position(), entity.yRot, entity.xRot, offset.toMinecraft(), local,
        )
        return Frame(attach.toCore(), entity.yRot.toDouble(), entity.xRot.toDouble(), velocity = entity.deltaMovement.toCore())
    }

    // ── 方块表面采样（CP-17/18 的平台侧） ─────────────────────────────────

    /**
     * 采样一个方块外露碰撞面的点。
     *
     * 每个碰撞盒的 6 个面按朝向检查邻居是否遮挡，未被遮挡的面用网格采样；
     * 采样点带法线、面编号、边界标记和局部序号，尺寸由覆盖目标给出。
     * `faces all` 时额外跳过“邻居也是本实例成员”的共享面，避免相邻成员重复采样。
     */
    fun surfaceSamples(
        level: ServerLevel,
        pos: Pos3i,
        footprint: Double,
        maxGap: Double? = null,
        boundary: work.nekow.particledrawing.runtime.CoverageBoundary =
            work.nekow.particledrawing.runtime.CoverageBoundary.NONE,
        exposedOnly: Boolean = true,
        limit: Int = 8192,
        claimed: MutableSet<Vec3>? = null,
    ): SurfaceSampleSet {
        val blockPos = BlockPos(pos.x, pos.y, pos.z)
        if (!level.chunkSource.hasChunk(blockPos.x shr 4, blockPos.z shr 4)) return SurfaceSampleSet(emptyList(), false)
        val state = level.getBlockState(blockPos)
        val boxes = state.getCollisionShape(level, blockPos).toAabbs()
        if (boxes.isEmpty()) return SurfaceSampleSet(emptyList(), false)
        val spacing = work.nekow.particledrawing.runtime.CoverageSampler.spacing(footprint, maxGap)
        val samples = ArrayList<SamplePoint>()
        val seen = HashSet<Long>()
        val origin = Vec3(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble())
        for (box in boxes) {
            for (direction in Direction.values()) {
                val axis = direction.axis
                val positive = direction.axisDirection == Direction.AxisDirection.POSITIVE
                val coordinate = when (axis) {
                    Direction.Axis.X -> if (positive) box.maxX else box.minX
                    Direction.Axis.Y -> if (positive) box.maxY else box.minY
                    Direction.Axis.Z -> if (positive) box.maxZ else box.minZ
                }
                val faceCenter = Vec3(
                    pos.x + (box.minX + box.maxX) / 2.0 + direction.stepX * 0.5,
                    pos.y + (box.minY + box.maxY) / 2.0 + direction.stepY * 0.5,
                    pos.z + (box.minZ + box.maxZ) / 2.0 + direction.stepZ * 0.5,
                )
                val probe = BlockPos.containing(faceCenter.add(
                    direction.stepX * 1.0E-4, direction.stepY * 1.0E-4, direction.stepZ * 1.0E-4,
                ).toMinecraft())
                if (exposedOnly && probe != blockPos) {
                    val neighbor = level.getBlockState(probe)
                    val blocked = neighbor.getCollisionShape(level, probe).toAabbs().any { other ->
                        val center = faceCenter.add(direction.stepX * 1.0E-3, direction.stepY * 1.0E-3, direction.stepZ * 1.0E-3)
                        val local = Vec3(center.x - probe.x, center.y - probe.y, center.z - probe.z)
                        local.x > other.minX - 1.0E-4 && local.x < other.maxX + 1.0E-4 &&
                            local.y > other.minY - 1.0E-4 && local.y < other.maxY + 1.0E-4 &&
                            local.z > other.minZ - 1.0E-4 && local.z < other.maxZ + 1.0E-4
                    }
                    if (blocked) continue
                }
                val first = when (direction.axis) {
                    Direction.Axis.X -> Direction.Axis.Y
                    Direction.Axis.Y -> Direction.Axis.X
                    Direction.Axis.Z -> Direction.Axis.X
                }
                val second = when (direction.axis) {
                    Direction.Axis.X -> Direction.Axis.Z
                    Direction.Axis.Y -> Direction.Axis.Z
                    Direction.Axis.Z -> Direction.Axis.Y
                }
                val spanA = box.max(first) - box.min(first)
                val spanB = box.max(second) - box.min(second)
                if (spanA <= 0.0 || spanB <= 0.0) continue
                val countA = maxOf(1, kotlin.math.ceil(spanA / spacing).toInt())
                val countB = maxOf(1, kotlin.math.ceil(spanB / spacing).toInt())
                for (ia in 0..countA) {
                    for (ib in 0..countB) {
                        if (samples.size >= limit) return SurfaceSampleSet(samples, true)
                        if (boundary == work.nekow.particledrawing.runtime.CoverageBoundary.EXCLUDE &&
                            (ia == 0 || ia == countA || ib == 0 || ib == countB)
                        ) continue
                        val a = box.min(first) + spanA * ia / countA
                        val b = box.min(second) + spanB * ib / countB
                        val local = when (direction.axis) {
                            Direction.Axis.X -> Vec3(coordinate, a, b)
                            Direction.Axis.Y -> Vec3(a, coordinate, b)
                            Direction.Axis.Z -> Vec3(a, b, coordinate)
                        }
                        val world = origin.add(local)
                        val key = quantized(world)
                        if (!seen.add(key)) continue
                        // faces all：跨成员共享的平面由首次遇到的成员采样，之后同一世界坐标直接跳过。
                        if (claimed != null && !claimed.add(world)) continue
                        val edgeA = ia == 0 || ia == countA
                        val edgeB = ib == 0 || ib == countB
                        samples += SamplePoint(
                            world,
                            metadata = SampleMetadata(
                                localIndex = samples.size,
                                normal = Vec3(direction.stepX.toDouble(), direction.stepY.toDouble(), direction.stepZ.toDouble()),
                                face = direction.ordinal,
                                boundary = if (boundary == work.nekow.particledrawing.runtime.CoverageBoundary.INCLUDE) {
                                    SampleMetadata.boundary(edgeA || edgeB, edgeA && edgeB)
                                } else SampleBoundaries.NONE,
                                area = spacing * spacing,
                            ),
                        )
                    }
                }
            }
        }
        return SurfaceSampleSet(samples, false)
    }

    /** 方块表面采样结果；[truncated] 表示采样点达到 limit 被截断，调用方应上报而不是静默丢弃。 */
    data class SurfaceSampleSet(val points: List<SamplePoint>, val truncated: Boolean)

    // ── 基础方块查询 ───────────────────────────────────────────────────────

    fun blockId(state: BlockState): ResourceId? = BuiltInRegistries.BLOCK.getKey(state.block)
        .let { ResourceId(it.namespace, it.path) }

    fun fluidId(level: ServerLevel, pos: BlockPos): ResourceId? = BuiltInRegistries.FLUID.getKey(level.getFluidState(pos).type)
        .let { ResourceId(it.namespace, it.path) }

    @Suppress("DEPRECATION")
    fun blockTags(state: BlockState): Set<ResourceId> {
        val holder = state.block.builtInRegistryHolder()
        return holder.tags().map { tag -> ResourceId(tag.location.namespace, tag.location.path) }.toList().toSet()
    }

    fun blockProperties(state: BlockState): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (property in state.properties) addProperty(out, state, property)
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun addProperty(out: MutableMap<String, String>, state: BlockState, property: Property<*>) {
        val typed = property as Property<Comparable<Any>>
        out[typed.name] = typed.getName(state.getValue(typed))
    }

    private fun nearestEntity(level: ServerLevel, position: Vec3, radius: Double): EntitySnapshot? {
        val point = position.toMinecraft()
        val scale = radius * 2.0
        var best: Entity? = null
        var bestDistance = radius * radius
        for (entity in level.getEntities(null, net.minecraft.world.phys.AABB.ofSize(point, scale, scale, scale)) {
            it.isAlive && !it.isSpectator
        }) {
            val distance = entity.position().distanceToSqr(point)
            if (distance <= bestDistance) {
                best = entity
                bestDistance = distance
            }
        }
        return best?.let {
            val type = BuiltInRegistries.ENTITY_TYPE.getKey(it.type)
            EntitySnapshot(it.uuid, ResourceId(type.namespace, type.path), it.position().toCore(), kotlin.math.sqrt(bestDistance))
        }
    }

    private fun quantized(position: Vec3): Long {
        val x = Math.round(position.x * 512.0)
        val y = Math.round(position.y * 512.0)
        val z = Math.round(position.z * 512.0)
        return x * 31_558_513L xor y * 1_000_003L xor z
    }

}
