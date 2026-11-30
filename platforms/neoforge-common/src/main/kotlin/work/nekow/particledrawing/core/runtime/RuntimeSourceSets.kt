package work.nekow.particledrawing.core.runtime

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import work.nekow.particledrawing.api.PointSets
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.platform.toMinecraft
import work.nekow.particledrawing.runtime.MemberKeys
import work.nekow.particledrawing.runtime.MemberSource
import work.nekow.particledrawing.runtime.Pos3i
import work.nekow.particledrawing.runtime.RegionQuerySpec
import work.nekow.particledrawing.runtime.SourceElement
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.util.ParticleUtils

/**
 * 成员来源解析（CP-05 的宿主侧）。
 *
 * 把声明式 [MemberSource] 解析成带稳定 key 的元素列表：
 * 区域按方块谓词扫、点集取快照、实体选择器按 UUID、显式列表原样返回。
 * 这里只做解析，不创建实例（由 RuntimeInstances 负责）。
 */
internal object RuntimeSourceSets {
    fun resolve(level: ServerLevel, source: MemberSource): List<SourceElement> = when (source) {
        is MemberSource.Explicit -> source.elements
        is MemberSource.One -> listOf(source.element)
        is MemberSource.Region -> region(level, source)
        is MemberSource.NamedSet -> namedSet(level, source)
        is MemberSource.Entities -> entities(level, source)
    }

    private fun region(level: ServerLevel, source: MemberSource.Region): List<SourceElement> {
        requireLocalized(source.box.rawBlockCount() <= source.limit.toLong() * 64) {
            translation("error.runtime.region_scan", source.limit)
        }
        val spec = RegionQuerySpec(source.dimension, source.box, source.matcher, source.limit)
        val result = RuntimeWorlds.regionAt(level, spec)
        requireLocalized(!result.truncated) { translation("error.runtime.region_truncated", source.limit) }
        return result.cells.map { cell ->
            val center = Vec3(cell.position.x + 0.5, cell.position.y + 0.5, cell.position.z + 0.5)
            val key = MemberKeys.derive(source.keyPattern, center, blockId = cell.blockId, type = cell.blockId)
            SourceElement(
                key = key,
                position = center,
                tags = if (cell.blockId == null) emptySet() else setOf(cell.blockId.toString()),
                type = cell.blockId,
                blockId = cell.blockId,
            )
        }
    }

    private fun namedSet(level: ServerLevel, source: MemberSource.NamedSet): List<SourceElement> {
        val entry = PointSets.find(ParticleUtils.dimensionUUID(level), source.name)
        requireLocalized(entry != null) { translation("error.pointset.not_found", source.name) }
        return entry.points.points.mapIndexed { index, point ->
            SourceElement(MemberKeys.derive(source.keyPattern, point, index = index), point)
        }
    }

    private fun entities(level: ServerLevel, source: MemberSource.Entities): List<SourceElement> {
        val center = source.center ?: Vec3.ZERO
        val radius = source.radius
        val box = net.minecraft.world.phys.AABB.ofSize(
            center.toMinecraft(), radius * 2.0, radius * 2.0, radius * 2.0,
        )
        val out = ArrayList<SourceElement>()
        val filter = java.util.function.Predicate<Entity> { candidate ->
            if (!candidate.isAlive || candidate.isSpectator) return@Predicate false
            val type = source.type
            if (type != null) {
                val key = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(candidate.type)
                if (key.namespace != type.namespace || key.path != type.path) return@Predicate false
            }
            true
        }
        for (entity in level.getEntities(null, box, filter)) {
            if (out.size >= source.limit) break
            val key = MemberKeys.derive(
                source.keyPattern,
                entity.position().toCore(),
                entity = entity.uuid,
                type = ResourceId(
                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).namespace,
                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).path,
                ),
            )
            out += SourceElement(
                key = key,
                position = entity.position().toCore(),
                frame = work.nekow.particledrawing.runtime.Frame(
                    entity.position().toCore(),
                    entity.yRot.toDouble(),
                    entity.xRot.toDouble(),
                    velocity = entity.deltaMovement.toCore(),
                ),
                type = ResourceId(
                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).namespace,
                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).path,
                ),
                params = (entity as? LivingEntity)?.let { mapOf("health" to it.health.toDouble()) } ?: emptyMap(),
            )
        }
        return out
    }
}
