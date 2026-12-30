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
    private val radiusSquared = radius * radius
    private var size = 0
    private var dense = false
    private var cached = 0

    fun clear() {
        cells.clear()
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

    private inline fun sampled(cell: Cell, visit: (Member) -> Unit) {
        for (y in -1L..1L) for (z in -1L..1L) for (x in -1L..1L) {
            val nearby = cells[Cell(cell.x + x, cell.y + y, cell.z + z)] ?: continue
            // 按出生顺序分布取样，让密集粒子团的开销有上界。
            val stride = (nearby.size + CELL_BUDGET - 1) / CELL_BUDGET
            for (index in nearby.indices step stride) visit(nearby[index])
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
        val list = if (dense) candidates(cell, position) else null
        if (list == null) sampled(cell, read)
        else for (i in list.indices) read(list[i])
    }

    fun at(particle: RecipeRuntime.Particle, position: Vec3, countOnly: Boolean = false): Sample {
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
        val EMPTY = Sample(0, Vec3.ZERO, Vec3.ZERO)
    }
}
