package work.nekow.particledrawing.core

import net.minecraft.core.BlockPos
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.phys.shapes.VoxelShape
import work.nekow.particledrawing.animation.recipe.BoxSweep
import work.nekow.particledrawing.animation.recipe.SurfaceHit
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.toMinecraft

/** 一次客户端配方推进内的固体候选。null 形状表示不能复用，空形状才表示没有碰撞。 */
internal class SolidSweepBatch(private val staticShape: (BlockPos) -> VoxelShape?) {
    private class Box(val block: BlockPos, val low: Vec3, val high: Vec3)
    private class Geometry(val pos: BlockPos, val boxes: List<Box>)
    private var geometry: Array<Geometry?>? = null
    // 第一个格子取完整邻域，其余格子只取前进方向的新增面。各方向的面不能混用。
    private val regions = Array(7) { hashMapOf<BlockPos, List<Box>?>() }
    private val path = arrayOfNulls<BlockPos>(4)

    fun trace(
        from: Vec3, to: Vec3, halfSize: Double, crossCells: Boolean = false,
        fallback: () -> Pair<BlockPos, SurfaceHit>?,
    ): Pair<BlockPos, SurfaceHit>? {
        if (halfSize <= 0.0 || halfSize > 1.0) return fallback()
        // 原版会略微延长两端，不能只比较起终点向下取整后的坐标。
        var count = 0
        val limit = if (crossCells) path.size else 1
        val tooLong = BlockGetter.traverseBlocks<Boolean, Unit>(from.toMinecraft(), to.toMinecraft(), Unit, { _, pos ->
            if (count == limit) true else {
                path[count++] = pos.immutable()
                null
            }
        }, { false })
        if (tooLong || count == 0) return fallback()
        var best: SurfaceHit? = null
        var block: BlockPos? = null
        for (i in 0 until count) {
            val cell = checkNotNull(path[i])
            val prev = if (i == 0) cell else checkNotNull(path[i - 1])
            val dx = cell.x - prev.x
            val dy = cell.y - prev.y
            val dz = cell.z - prev.z
            // 遍历沿各轴单调前进。新面超出此前所有邻域，等价于原循环按首次访问去重。
            val part = when {
                i == 0 -> 0
                kotlin.math.abs(dx) + kotlin.math.abs(dy) + kotlin.math.abs(dz) != 1 -> return fallback()
                dx != 0 -> if (dx < 0) 1 else 2
                dy != 0 -> if (dy < 0) 3 else 4
                else -> if (dz < 0) 5 else 6
            }
            val cells = regions[part]
            val boxes = if (cells.containsKey(cell)) cells[cell] else {
                if (cells.size == MAX_CELLS) cells.clear()
                collect(cell, dx, dy, dz, crossCells).also { cells[cell] = it }
            }
            if (boxes == null) return fallback()
            for (box in boxes) {
                val hit = BoxSweep.first(from, to, box.low, box.high, halfSize) ?: continue
                if (BoxSweep.nearer(from, best, hit) === hit) {
                    best = hit
                    block = box.block
                }
            }
        }
        return if (best == null) null else requireNotNull(block) to best
    }

    private fun collect(cell: BlockPos, dx: Int, dy: Int, dz: Int, crossCells: Boolean): List<Box>? {
        val boxes = arrayListOf<Box>()
        // 相邻首格和新增面会多次访问同一方块。只在本批内保留一个 16³ 的直接映射缓存。
        val cache = if (!crossCells) null else geometry ?: arrayOfNulls<Geometry>(4096).also { geometry = it }
        // 0 < 半宽 <= 1 时扩展两格。保留越出方块的形状和等距命中的访问顺序。
        fun range(step: Int) = if (step == 0) -2..2 else (step * 2)..(step * 2)
        val xs = range(dx)
        val zs = range(dz)
        for (y in range(dy)) for (z in zs) for (x in xs) {
            val px = cell.x + x; val py = cell.y + y; val pz = cell.z + z
            val index = ((py and 15) shl 8) or ((pz and 15) shl 4) or (px and 15)
            val prior = cache?.get(index)
            if (prior != null && prior.pos.x == px && prior.pos.y == py && prior.pos.z == pz) {
                if (boxes.size + prior.boxes.size > MAX_BOXES) return null
                for (i in prior.boxes.indices) boxes.add(prior.boxes[i])
                continue
            }
            val pos = cell.offset(x, y, z)
            val shape = staticShape(pos) ?: return null
            if (shape.isEmpty) {
                if (cache != null) cache[index] = Geometry(pos, emptyList())
                continue
            }
            val begin = boxes.size
            for (box in shape.toAabbs()) {
                if (boxes.size == MAX_BOXES) return null
                boxes.add(Box(pos, Vec3(box.minX + pos.x, box.minY + pos.y, box.minZ + pos.z),
                    Vec3(box.maxX + pos.x, box.maxY + pos.y, box.maxZ + pos.z)))
            }
            if (cache != null && boxes.size - begin <= 8) {
                // 不持有原列表的 subList，避免一个小方块引用整个已淘汰的邻域。
                cache[index] = Geometry(pos, List(boxes.size - begin) { boxes[begin + it] })
            }
        }
        return boxes
    }

    private companion object {
        const val MAX_CELLS = 512
        const val MAX_BOXES = 256
    }
}
