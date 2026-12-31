package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.math.Vec3
import kotlin.math.floor

/** 同一配方内读取本刻推进前的邻居快照。 */
internal class ParticleNeighbors(private val radius: Double) {
    private data class Cell(val x: Long, val y: Long, val z: Long) {
        // Long.hashCode 会把原点两侧的 -1 和 0、-2 和 1 等映射到同一桶。
        override fun hashCode() = (x.toInt() * 31 + y.toInt()) * 31 + z.toInt()
    }
    private data class Member(val particle: RecipeRuntime.Particle, val position: Vec3, val velocity: Vec3)
    data class Sample(val count: Int, val offset: Vec3, val velocity: Vec3)

    private class Bucket : ArrayList<Member>() {
        var candidates: Candidates? = null
    }

    // 只对快照的实际包围盒裁剪。出生、选择器等查询点可能落在盒外。
    private class Candidates(val sizeAtBuild: Int, members: Bucket) {
        private val low: Vec3
        private val high: Vec3
        val ordered = arrayListOf<Member>()

        init {
            var x0 = Double.POSITIVE_INFINITY
            var y0 = Double.POSITIVE_INFINITY
            var z0 = Double.POSITIVE_INFINITY
            var x1 = Double.NEGATIVE_INFINITY
            var y1 = Double.NEGATIVE_INFINITY
            var z1 = Double.NEGATIVE_INFINITY
            for (member in members) {
                val p = member.position
                x0 = minOf(x0, p.x); y0 = minOf(y0, p.y); z0 = minOf(z0, p.z)
                x1 = maxOf(x1, p.x); y1 = maxOf(y1, p.y); z1 = maxOf(z1, p.z)
            }
            low = Vec3(x0, y0, z0)
            high = Vec3(x1, y1, z1)
        }

        fun contains(p: Vec3) = p.x in low.x..high.x && p.y in low.y..high.y && p.z in low.z..high.z

        fun distanceSquared(p: Vec3): Double {
            val x = p.x - p.x.coerceIn(low.x, high.x)
            val y = p.y - p.y.coerceIn(low.y, high.y)
            val z = p.z - p.z.coerceIn(low.z, high.z)
            return x * x + y * y + z * z
        }
    }

    private val cells = hashMapOf<Cell, Bucket>()
    private var compact: Compact? = null
    private var indexedSize = 0
    private val radiusSquared = radius * radius
    private var size = 0
    private var dense = false
    private var cached = 0

    fun clear() {
        cells.clear()
        compact = null
        indexedSize = 0
        size = 0
        dense = false
        cached = 0
    }

    fun add(particle: RecipeRuntime.Particle, position: Vec3, velocity: Vec3) {
        val bucket = cells.getOrPut(cellOf(position)) { Bucket() }
        bucket.add(Member(particle, position, velocity))
        size++
        if (bucket.size == MIN_GROUP) dense = true
    }

    /**
     * 紧凑快照按 y、z、x 和格内出生次序排放原有样本。相邻三列共享两个端点，
     * 查询最多读九段。只改候选的存放方式，三维距离、排除自身和逐项加法保持原序。
     */
    private class Compact(
        val low: Cell, val nx: Int, val ny: Int, val nz: Int, cells: Map<Cell, Bucket>,
    ) {
        private val offsets = IntArray(nx * ny * nz + 1)
        private val samples = ArrayList<Member>()

        init {
            val ordered = arrayOfNulls<Bucket>(offsets.size - 1)
            for ((cell, bucket) in cells) {
                val yz = (cell.y - low.y).toInt() * nz + (cell.z - low.z).toInt()
                ordered[yz * nx + (cell.x - low.x).toInt()] = bucket
            }
            for (i in ordered.indices) {
                val bucket = ordered[i]
                if (bucket != null) {
                    for (j in bucket.indices step stride(bucket.size)) samples.add(bucket[j])
                }
                offsets[i + 1] = samples.size
            }
        }

        inline fun visit(cell: Cell, read: (Member) -> Unit) {
            // 出生和编辑查询可能位于快照外。先用 Long 判断，防止远处查询截断后落回盒内。
            val x = cell.x - low.x
            val y = cell.y - low.y
            val z = cell.z - low.z
            if (x !in -1L..nx.toLong() || y !in -1L..ny.toLong() || z !in -1L..nz.toLong()) return
            val begin = maxOf(0, x.toInt() - 1)
            val end = minOf(nx, x.toInt() + 2)
            for (row in maxOf(0, y.toInt() - 1)..minOf(ny - 1, y.toInt() + 1)) {
                for (layer in maxOf(0, z.toInt() - 1)..minOf(nz - 1, z.toInt() + 1)) {
                    val base = (row * nz + layer) * nx
                    for (i in offsets[base + begin] until offsets[base + end]) read(samples[i])
                }
            }
        }
    }

    private fun compactSnapshot(): Compact? {
        // 小快照不做额外整理，密集团继续复用紧致候选，远距离稀疏分布仍用哈希表。
        if (size < 256 || size > cells.size * 6) return null
        val budget = minOf(32_768, size * 6)
        var x0 = Long.MAX_VALUE; var y0 = Long.MAX_VALUE; var z0 = Long.MAX_VALUE
        var x1 = Long.MIN_VALUE; var y1 = Long.MIN_VALUE; var z1 = Long.MIN_VALUE
        for (c in cells.keys) {
            x0 = minOf(x0, c.x); x1 = maxOf(x1, c.x)
            y0 = minOf(y0, c.y); y1 = maxOf(y1, c.y)
            z0 = minOf(z0, c.z); z1 = maxOf(z1, c.z)
        }
        // 饱和坐标沿用原来的 Long 环绕语义。逐轴限长后再相乘，避免体积溢出。
        if (minOf(x0, y0, z0) == Long.MIN_VALUE || maxOf(x1, y1, z1) == Long.MAX_VALUE) return null
        val nx = x1 - x0 + 1
        val ny = y1 - y0 + 1
        val nz = z1 - z0 + 1
        if (nx !in 1L..budget || ny !in 1L..budget || nz !in 1L..budget || nx * ny * nz > budget) return null
        return Compact(Cell(x0, y0, z0), nx.toInt(), ny.toInt(), nz.toInt(), cells)
    }

    private inline fun sampled(cell: Cell, visit: (Member) -> Unit) {
        val index = compact
        if (index != null) return index.visit(cell, visit)
        for (y in -1L..1L) for (z in -1L..1L) for (x in -1L..1L) {
            val nearby = cells[Cell(cell.x + x, cell.y + y, cell.z + z)] ?: continue
            // 按出生顺序分布取样，让密集粒子团的开销有上界。
            for (index in nearby.indices step stride(nearby.size)) visit(nearby[index])
        }
    }

    private fun candidates(cell: Cell, position: Vec3): ArrayList<Member>? {
        val bucket = cells[cell] ?: return null
        if (bucket.size < MIN_GROUP) return null
        var group = bucket.candidates
        if (group == null || group.sizeAtBuild != size) {
            if (cached >= MAX_CACHED) return null
            group = Candidates(size, bucket)
            sampled(cell) {
                if (group.distanceSquared(it.position) <= radiusSquared) group.ordered.add(it)
            }
            cached += group.ordered.size
            bucket.candidates = group
        }
        return if (group.contains(position)) group.ordered else null
    }

    private inline fun visit(cell: Cell, position: Vec3, read: (Member) -> Unit) {
        // 即使总体稀疏，也要给局部密集粒子团保留包围盒裁剪。
        val list = if (dense) candidates(cell, position) else null
        if (list == null) sampled(cell, read)
        else for (i in list.indices) read(list[i])
    }

    fun at(particle: RecipeRuntime.Particle, position: Vec3, countOnly: Boolean = false): Sample {
        if (indexedSize != size) {
            compact = compactSnapshot()
            indexedSize = size
        }
        val cell = cellOf(position)
        var count = 0
        if (countOnly) {
            visit(cell, position) { other ->
                if (other.particle !== particle && position.distanceToSqr(other.position) <= radiusSquared) count++
            }
            return if (count == 0) EMPTY else Sample(count, Vec3.ZERO, Vec3.ZERO)
        }
        var px = 0.0
        var py = 0.0
        var pz = 0.0
        var vx = 0.0
        var vy = 0.0
        var vz = 0.0
        visit(cell, position) { candidate ->
            if (candidate.particle === particle || position.distanceToSqr(candidate.position) > radiusSquared) return@visit
            count++
            px += candidate.position.x - position.x
            py += candidate.position.y - position.y
            pz += candidate.position.z - position.z
            vx += candidate.velocity.x
            vy += candidate.velocity.y
            vz += candidate.velocity.z
        }
        if (count == 0) return EMPTY
        val inv = 1.0 / count
        return Sample(count, Vec3(px * inv, py * inv, pz * inv), Vec3(vx * inv, vy * inv, vz * inv))
    }

    private fun cellOf(p: Vec3) = Cell(
        floor(p.x / radius).toLong(), floor(p.y / radius).toLong(), floor(p.z / radius).toLong(),
    )

    companion object {
        private const val CELL_BUDGET = 24
        private const val MIN_GROUP = 4
        private const val MAX_CACHED = 262_144
        private fun stride(size: Int) = (size + CELL_BUDGET - 1) / CELL_BUDGET
        val EMPTY = Sample(0, Vec3.ZERO, Vec3.ZERO)
    }
}
