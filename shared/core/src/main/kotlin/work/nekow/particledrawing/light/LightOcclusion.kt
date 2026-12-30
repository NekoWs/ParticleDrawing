package work.nekow.particledrawing.light

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.WorldBounds
import kotlin.math.sqrt

/** 对不可变形状快照查询光线遮挡，供并行的地形网格生成读取。 */
internal class LightOcclusion private constructor(private val root: Node?) {
    /**
     * 一片受光面共用一次 BVH 查询。灯盘和面上所有点之间的线段都落在两个包围盒的凸包内。
     * 将两个端点盒的上下界线性插值，每个轴分别给出可能相交的 t 区间，三个区间无交即可整片跳过。
     * 保守测试通过后，仍用原来的射线精确判断可见度。
     */
    fun forFace(origin: Vec3, radius: Double, box: WorldBounds, normal: Vec3): LightOcclusion? {
        val tree = root ?: return null
        val lo = box.low
        val hi = box.high
        val hull = FaceHull(
            Interval(origin.x, radius, if (normal.x > 0) hi.x else lo.x, if (normal.x < 0) lo.x else hi.x),
            Interval(origin.y, radius, if (normal.y > 0) hi.y else lo.y, if (normal.y < 0) lo.y else hi.y),
            Interval(origin.z, radius, if (normal.z > 0) hi.z else lo.z, if (normal.z < 0) lo.z else hi.z),
        )
        // 少量候选直接测，不再逐个顶点从树根遍历。密集场景回到原树。
        val candidates = ArrayList<WorldBounds>()
        if (!tree.collect(hull, candidates)) return this
        if (candidates.isEmpty()) return null
        return LightOcclusion(Leaf(tree.bounds, candidates.toTypedArray()))
    }

    private class Interval(center: Double, radius: Double, val low: Double, val high: Double) {
        val startLow = center - radius
        val startHigh = center + radius
    }

    private class FaceHull(val x: Interval, val y: Interval, val z: Interval) {
        private var entry = 0.0
        private var exit = 1.0

        fun hits(box: WorldBounds): Boolean {
            entry = 0.0
            exit = 1.0
            return overlaps(x, box.low.x, box.high.x) && overlaps(y, box.low.y, box.high.y) &&
                overlaps(z, box.low.z, box.high.z)
        }

        private fun overlaps(axis: Interval, low: Double, high: Double): Boolean {
            // 只在 t=1 接触的面不会挡住灯光。
            if (axis.startHigh <= low) {
                if (axis.high <= low) return false
                entry = maxOf(entry, (low - axis.startHigh) / (axis.high - axis.startHigh))
            } else if (axis.high <= low) {
                exit = minOf(exit, (axis.startHigh - low) / (axis.startHigh - axis.high))
            }
            if (axis.startLow >= high) {
                if (axis.low >= high) return false
                entry = maxOf(entry, (axis.startLow - high) / (axis.startLow - axis.low))
            } else if (axis.low >= high) {
                exit = minOf(exit, (high - axis.startLow) / (axis.low - axis.startLow))
            }
            return entry <= exit
        }
    }

    fun blocks(from: Vec3, x: Double, y: Double, z: Double): Boolean {
        val tree = root ?: return false
        val dx = x - from.x
        val dy = y - from.y
        val dz = z - from.z
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        if (length <= 2.0 * END_MARGIN) return false
        val minimum = END_MARGIN / length
        return tree.blocks(from, Ray(dx, dy, dz, minimum))
    }

    /** 单位射线首个命中的距离和世界坐标碰撞盒。 */
    data class Hit(val distance: Double, val box: WorldBounds)

    fun firstHit(from: Vec3, direction: Vec3, range: Double): Hit? {
        val tree = root ?: return null
        val ray = Ray(direction.x, direction.y, direction.z, END_MARGIN, range)
        tree.trace(from, ray)
        return ray.hit?.let { Hit(ray.limit, it) }
    }

    private class Ray(x: Double, y: Double, z: Double, private val minimum: Double, var limit: Double = 1.0 - minimum) {
        var hit: WorldBounds? = null
        private val invX = 1.0 / x
        private val invY = 1.0 / y
        private val invZ = 1.0 / z

        fun hits(from: Vec3, box: WorldBounds, nearest: Boolean = false): Boolean {
            if (invX.isInfinite() && (from.x <= box.low.x || from.x >= box.high.x)) return false
            if (invY.isInfinite() && (from.y <= box.low.y || from.y >= box.high.y)) return false
            if (invZ.isInfinite() && (from.z <= box.low.z || from.z >= box.high.z)) return false
            val x0 = (box.low.x - from.x) * invX; val x1 = (box.high.x - from.x) * invX
            val y0 = (box.low.y - from.y) * invY; val y1 = (box.high.y - from.y) * invY
            val z0 = (box.low.z - from.z) * invZ; val z1 = (box.high.z - from.z) * invZ
            val entry = maxOf(minimum, maxOf(minOf(x0, x1), minOf(y0, y1), minOf(z0, z1)))
            val exit = minOf(limit, minOf(maxOf(x0, x1), maxOf(y0, y1), maxOf(z0, z1)))
            if (nearest && entry < exit) {
                limit = entry
                hit = box
            }
            return entry < exit
        }
    }

    private sealed class Node(val bounds: WorldBounds) {
        fun collect(hull: FaceHull, out: MutableList<WorldBounds>): Boolean {
            if (!hull.hits(bounds)) return true
            when (this) {
                is Branch -> return left.collect(hull, out) && right.collect(hull, out)
                is Leaf -> for (box in boxes) if (hull.hits(box)) {
                    if (out.size >= 2 * LEAF_SIZE) return false
                    out.add(box)
                }
            }
            return true
        }

        fun trace(from: Vec3, ray: Ray) {
            if (!ray.hits(from, bounds)) return
            when (this) {
                is Branch -> {
                    left.trace(from, ray)
                    right.trace(from, ray)
                }
                is Leaf -> for (box in boxes) ray.hits(from, box, nearest = true)
            }
        }

        fun blocks(from: Vec3, ray: Ray): Boolean = ray.hits(from, bounds) && blocksInside(from, ray)
        protected abstract fun blocksInside(from: Vec3, ray: Ray): Boolean
    }

    private class Leaf(bounds: WorldBounds, val boxes: Array<WorldBounds>) : Node(bounds) {
        override fun blocksInside(from: Vec3, ray: Ray): Boolean = boxes.any { ray.hits(from, it) }
    }

    private class Branch(bounds: WorldBounds, val left: Node, val right: Node) : Node(bounds) {
        override fun blocksInside(from: Vec3, ray: Ray): Boolean = left.blocks(from, ray) || right.blocks(from, ray)
    }

    companion object {
        private const val END_MARGIN = 0.002
        private const val LEAF_SIZE = 8
        private val byX = compareBy<WorldBounds> { it.low.x + it.high.x }
        private val byY = compareBy<WorldBounds> { it.low.y + it.high.y }
        private val byZ = compareBy<WorldBounds> { it.low.z + it.high.z }

        fun from(boxes: List<WorldBounds>): LightOcclusion =
            LightOcclusion(if (boxes.isEmpty()) null else build(boxes.toTypedArray(), 0, boxes.size))

        private fun build(boxes: Array<WorldBounds>, start: Int, end: Int): Node {
            val first = boxes[start]
            var minX = first.low.x; var minY = first.low.y; var minZ = first.low.z
            var maxX = first.high.x; var maxY = first.high.y; var maxZ = first.high.z
            for (index in start + 1 until end) {
                val box = boxes[index]
                minX = minOf(minX, box.low.x); minY = minOf(minY, box.low.y); minZ = minOf(minZ, box.low.z)
                maxX = maxOf(maxX, box.high.x); maxY = maxOf(maxY, box.high.y); maxZ = maxOf(maxZ, box.high.z)
            }
            val bounds = WorldBounds(Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
            if (end - start <= LEAF_SIZE) return Leaf(bounds, boxes.copyOfRange(start, end))
            val x = maxX - minX; val y = maxY - minY; val z = maxZ - minZ
            val comparator = when {
                x >= y && x >= z -> byX
                y >= z -> byY
                else -> byZ
            }
            boxes.sortWith(comparator, start, end)
            val mid = (start + end) ushr 1
            return Branch(bounds, build(boxes, start, mid), build(boxes, mid, end))
        }
    }
}
