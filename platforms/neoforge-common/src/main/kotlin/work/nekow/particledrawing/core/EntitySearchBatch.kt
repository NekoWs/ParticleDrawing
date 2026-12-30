package work.nekow.particledrawing.core

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.recipe.ParticleEntityQuery

/** 一次配方推进内查询同一类型的实体。格子只共享候选，最近目标仍由每颗粒子单独决定。 */
internal class EntitySearchBatch<T>(val query: ParticleEntityQuery, private val find: (AABB) -> List<T>) {
    private val cells = hashMapOf<BlockPos, List<T>>()
    private var references = 0
    private var reused = false
    private var sparse = false

    fun candidates(cell: BlockPos, box: AABB): List<T> {
        if (sparse) return find(box)
        cells[cell]?.let {
            reused = true
            return it
        }
        // 整批格子都只访问了一次，余下的粒子直接查原范围。下一刻重新判断。
        if (!reused && cells.size == MAX_CELLS) {
            sparse = true
            cells.clear()
            return find(box)
        }
        val candidates = find(AABB(cell).inflate(query.radius))
        if (candidates.size > MAX_REFERENCES) return candidates
        if (cells.size >= MAX_CELLS || references + candidates.size > MAX_REFERENCES) {
            cells.clear()
            references = 0
        }
        cells[cell] = candidates
        references += candidates.size
        return candidates
    }

    private companion object {
        const val MAX_CELLS = 256
        const val MAX_REFERENCES = 8192
    }
}

/** 格子扩张后的范围大于单次查询，仍要检查原盒边界。等距时按实体 ID 决定。 */
internal inline fun <T> nearestEntityOffset(
    point: Vec3, radius: Double, box: AABB, candidates: List<T>,
    bounds: (T) -> AABB, location: (T) -> Vec3, id: (T) -> Int,
): Vec3? {
    var nearest: Vec3? = null
    var closest = radius * radius
    var bestId = Int.MAX_VALUE
    for (entity in candidates) {
        if (!bounds(entity).intersects(box)) continue
        val pos = location(entity)
        val distance = pos.distanceToSqr(point)
        if (distance > closest || (distance == closest && id(entity) >= bestId)) continue
        nearest = pos
        closest = distance
        bestId = id(entity)
    }
    return nearest?.subtract(point)
}
