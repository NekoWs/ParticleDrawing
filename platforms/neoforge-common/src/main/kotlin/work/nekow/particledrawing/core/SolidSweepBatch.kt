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
    private val cells = hashMapOf<BlockPos, List<Box>?>()

    fun trace(from: Vec3, to: Vec3, halfSize: Double, fallback: () -> Pair<BlockPos, SurfaceHit>?): Pair<BlockPos, SurfaceHit>? {
        if (halfSize <= 0.0 || halfSize > 1.0) return fallback()
        val cell = singleCell(from, to) ?: return fallback()
        val boxes = if (cells.containsKey(cell)) cells[cell] else {
            if (cells.size == MAX_CELLS) cells.clear()
            collect(cell).also { cells[cell] = it }
        }
        if (boxes == null) return fallback()
        var best: SurfaceHit? = null
        var block: BlockPos? = null
        for (box in boxes) {
            val hit = BoxSweep.first(from, to, box.low, box.high, halfSize) ?: continue
            if (BoxSweep.nearer(from, best, hit) === hit) {
                best = hit
                block = box.block
            }
        }
        return if (best == null) null else requireNotNull(block) to best
    }

    // 原版会略微延长两端，不能只比较起终点向下取整后的坐标。
    private fun singleCell(from: Vec3, to: Vec3): BlockPos? {
        var first: BlockPos? = null
        val crossed = BlockGetter.traverseBlocks<Boolean, Unit>(from.toMinecraft(), to.toMinecraft(), Unit, { _, pos ->
            if (first != null) true else {
                first = pos.immutable()
                null
            }
        }, { false })
        return if (crossed) null else first
    }

    private fun collect(cell: BlockPos): List<Box>? {
        val boxes = arrayListOf<Box>()
        // 0 < 半宽 <= 1 时扩展两格。保留越出方块的形状和等距命中的访问顺序。
        for (y in -2..2) for (z in -2..2) for (x in -2..2) {
            val pos = cell.offset(x, y, z)
            val shape = staticShape(pos) ?: return null
            if (shape.isEmpty) continue
            for (box in shape.toAabbs()) {
                if (boxes.size == MAX_BOXES) return null
                boxes.add(Box(pos, Vec3(box.minX + pos.x, box.minY + pos.y, box.minZ + pos.z),
                    Vec3(box.maxX + pos.x, box.maxY + pos.y, box.maxZ + pos.z)))
            }
        }
        return boxes
    }

    private companion object {
        const val MAX_CELLS = 256
        const val MAX_BOXES = 256
    }
}
