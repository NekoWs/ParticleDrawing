package work.nekow.particledrawing.render

import work.nekow.particledrawing.math.Vec3

data class WorldBounds(val low: Vec3, val high: Vec3)

/** 正交投影到碰撞形状的外侧表面。相同投影位置只保留最前的面。 */
internal object SurfaceDecal {
    data class Vertex(val position: Vec3, val u: Float, val v: Float)
    data class Patch(val vertices: List<Vertex>)

    internal data class Rectangle(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
        fun intersects(other: Rectangle): Boolean =
            minOf(x1, other.x1) > maxOf(x0, other.x0) && minOf(y1, other.y1) > maxOf(y0, other.y0)

        fun clip(other: Rectangle): Rectangle? =
            if (intersects(other)) Rectangle(maxOf(x0, other.x0), maxOf(y0, other.y0), minOf(x1, other.x1), minOf(y1, other.y1))
            else null

        fun subtract(other: Rectangle): List<Rectangle> {
            val a = maxOf(x0, other.x0)
            val b = minOf(x1, other.x1)
            val c = maxOf(y0, other.y0)
            val d = minOf(y1, other.y1)
            if (a >= b || c >= d) return listOf(this)
            return listOfNotNull(
                if (x0 < a) Rectangle(x0, y0, a, y1) else null,
                if (b < x1) Rectangle(b, y0, x1, y1) else null,
                if (y0 < c) Rectangle(a, y0, b, c) else null,
                if (d < y1) Rectangle(a, d, b, y1) else null,
            )
        }
    }

    private data class Face(val rectangle: Rectangle, val offset: Double)

    fun project(
        origin: Vec3, normal: Vec3, radius: Double, shapes: List<WorldBounds>, mergeCoplanar: Boolean = false,
    ): List<Patch> {
        val axisX = if (normal.x == 0.0) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 1.0, 0.0)
        val axisY = normal.cross(axisX)
        if (axisY.lengthSqr() != 1.0 || normal.lengthSqr() != 1.0) return emptyList()

        val faces = shapes.mapNotNull { box ->
            val low = box.low.subtract(origin)
            val high = box.high.subtract(origin)
            val plane = maxOf(low.dot(normal), high.dot(normal))
            if (plane !in -DEPTH..DEPTH) return@mapNotNull null
            val x0 = maxOf(-radius, minOf(low.dot(axisX), high.dot(axisX)))
            val x1 = minOf(radius, maxOf(low.dot(axisX), high.dot(axisX)))
            val y0 = maxOf(-radius, minOf(low.dot(axisY), high.dot(axisY)))
            val y1 = minOf(radius, maxOf(low.dot(axisY), high.dot(axisY)))
            if (x0 >= x1 || y0 >= y1) null else Face(Rectangle(x0, y0, x1, y1), plane)
        }
        // 水面通常每格一个形状。在面片预算生效前合并同一高度、共享完整边的矩形。
        // 两轮各在输出时交换坐标轴，分别拼接行和列，最终 UV 坐标系不变。
        val ordered = if (mergeCoplanar && faces.size > MAX_PATCHES) {
            mergeRows(mergeRows(faces))
        } else faces.sortedByDescending(Face::offset)

        val covered = arrayListOf<Rectangle>()
        val patches = arrayListOf<Patch>()
        for ((rectangle, depth) in ordered) {
            var remaining = listOf(rectangle)
            for (occupied in covered) {
                remaining = remaining.flatMap { it.subtract(occupied) }
                if (remaining.isEmpty()) break
            }
            for (part in remaining) {
                covered += part
                patches += patch(part, normal.scale(depth + SURFACE_OFFSET), axisX, axisY, radius)
                if (patches.size == MAX_PATCHES) return patches
            }
        }
        return patches
    }

    private fun mergeRows(faces: List<Face>): List<Face> {
        val ordered = faces.sortedWith(compareByDescending<Face> { it.offset }
            .thenBy { it.rectangle.y0 }.thenBy { it.rectangle.y1 }.thenBy { it.rectangle.x0 })
        val result = arrayListOf<Face>()
        var i = 0
        while (i < ordered.size) {
            val (row, depth) = ordered[i++]
            var end = row.x1
            while (i < ordered.size) {
                val (next, nextDepth) = ordered[i]
                if (nextDepth != depth || next.y0 != row.y0 || next.y1 != row.y1 || next.x0 != end) break
                end = next.x1
                i++
            }
            result += Face(Rectangle(row.y0, row.x0, row.y1, end), depth)
        }
        return result
    }

    internal fun patch(rect: Rectangle, center: Vec3, axisX: Vec3, axisY: Vec3, radius: Double): Patch {
        fun point(x: Double, y: Double): Vertex {
            val position = center.add(axisX.scale(x)).add(axisY.scale(y))
            return Vertex(position, ((x + radius) / (2.0 * radius)).toFloat(), ((y + radius) / (2.0 * radius)).toFloat())
        }
        return Patch(listOf(point(rect.x0, rect.y0), point(rect.x1, rect.y0), point(rect.x1, rect.y1), point(rect.x0, rect.y1)))
    }

    const val DEPTH = 0.6
    const val SURFACE_OFFSET = 0.001
    const val MAX_PATCHES = 64
}
