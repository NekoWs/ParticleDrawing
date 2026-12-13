package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.math.Vec3
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class ProceduralGridSampler(
    camera: ProceduralCamera,
    transform: ProceduralTransform,
    private val grid: ProceduralGrid,
    private val seed: Long,
) {
    private val center = transform.origin
    private val front = center.subtract(camera.position).unit(camera.up.cross(camera.right).unit(Vec3(0.0, 0.0, 1.0)))
    private val viewX = Vec3(front.z, 0.0, -front.x).unit(camera.right.unit(Vec3(1.0, 0.0, 0.0)))
    private val horizontal = if (grid.plane == ProceduralGridPlane.VIEW) viewX else transform.x.unit(viewX)
    private val normal = if (grid.plane == ProceduralGridPlane.VIEW) front
        else horizontal.cross(transform.z).unit(front)
    private val vertical = if (grid.plane == ProceduralGridPlane.VIEW) normal.cross(horizontal)
        else horizontal.cross(normal)

    class Result(val candidates: Int, val peakCells: Int, val limits: Set<ProceduralLimit>)
    private data class Sample(val point: Vec3, val depth: Double, val argb: Int)
    private class Vertex(val point: Vec3, val x: Double, val y: Double)
    private class Bounds(val x0: Int, val x1: Int, val y0: Int, val y1: Int) {
        fun work(): Long = max(0L, x1.toLong() - x0 + 1) * max(0L, y1.toLong() - y0 + 1)
    }

    fun sample(
        mesh: List<GridTriangle>, multiplier: Double, workLimit: Int, cellLimit: Int,
        emit: (Double, Double, Double, Double, Int) -> Unit,
    ): Result {
        var pitch = grid.pitch * multiplier
        var candidates = 0
        var peakCells = 0
        val limits = linkedSetOf<ProceduralLimit>()
        val samples = HashMap<Long, Sample>()
        for (attempt in 0 until 24) {
            var estimated = 0L
            for (triangle in mesh) {
                val tri = Projected(triangle, pitch)
                estimated += tri.bounds.work() + if (grid.keepThinLines) tri.edgeSteps else 0
                if (estimated > workLimit - candidates) break
            }
            if (estimated > workLimit - candidates) {
                limits += ProceduralLimit.GRID_CANDIDATES
                pitch *= 2.0
                continue
            }
            samples.clear()
            var overflow = false
            for (triangle in mesh) {
                val tri = Projected(triangle, pitch)
                var hits = 0
                val bounds = tri.bounds
                if (abs(tri.area) > 1e-12 && bounds.work() > 0L) {
                    for (y in bounds.y0..bounds.y1) for (x in bounds.x0..bounds.x1) {
                        candidates++
                        val uv = tri.weights(x.toDouble(), y.toDouble())
                        val u = uv.first
                        val v = uv.second
                        if (u < -1e-9 || v < -1e-9 || u + v > 1.0 + 1e-9) continue
                        hits++
                        if (!insert(samples, cellLimit, x, y, tri.point(u, v), tri.color(u, v))) overflow = true
                    }
                }
                if (grid.keepThinLines && (hits == 0 || abs(tri.area) < 1.4)) {
                    val (start, end) = tri.longest
                    for (i in 0 until tri.edgeSteps) {
                        candidates++
                        val t = i.toDouble() / tri.edgeSteps
                        val x = (start.x + (end.x - start.x) * t).roundToInt()
                        val y = (start.y + (end.y - start.y) * t).roundToInt()
                        val u = tri.vertexWeight(start, end, tri.b, t)
                        val v = tri.vertexWeight(start, end, tri.c, t)
                        if (!insert(samples, cellLimit, x, y, tri.point(u, v), tri.color(u, v))) overflow = true
                    }
                }
                if (overflow) break
            }
            peakCells = max(peakCells, samples.size)
            if (!overflow) {
                for ((key, sample) in samples.toSortedMap()) {
                    val shift = pitch * grid.jitterCells
                    val h = (random(key xor seed) - 0.5) * 2.0 * shift
                    val v = (random(key xor seed xor -7046029254386353131L) - 0.5) * 2.0 * shift
                    val p = sample.point.add(horizontal.scale(h)).add(vertical.scale(v))
                    emit(p.x, p.y, p.z, pitch * grid.diameterRatio, sample.argb)
                }
                return Result(candidates, peakCells, limits)
            }
            limits += ProceduralLimit.POINTS
            pitch *= 1.6
        }
        return Result(candidates, peakCells, limits)
    }

    private fun insert(
        samples: MutableMap<Long, Sample>, limit: Int, x: Int, y: Int, point: Vec3, argb: Int,
    ): Boolean {
        if (argb ushr 24 == 0) return true
        val key = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
        val depth = point.subtract(center).dot(front)
        val previous = samples[key]
        if (previous == null && samples.size >= limit) return false
        if (previous == null || depth < previous.depth ||
            depth == previous.depth && tieBreak(point, argb, previous)) {
            samples[key] = Sample(point, depth, argb)
        }
        return true
    }

    private fun tieBreak(p: Vec3, argb: Int, previous: Sample): Boolean {
        val q = previous.point
        if (p.x != q.x) return p.x < q.x
        if (p.y != q.y) return p.y < q.y
        if (p.z != q.z) return p.z < q.z
        return Integer.compareUnsigned(argb, previous.argb) < 0
    }

    private inner class Projected(val triangle: GridTriangle, pitch: Double) {
        val a = project(triangle.a, pitch)
        val b = project(triangle.b, pitch)
        val c = project(triangle.c, pitch)
        private val ux = b.x - a.x
        private val uy = b.y - a.y
        private val vx = c.x - a.x
        private val vy = c.y - a.y
        val area = ux * vy - uy * vx
        val bounds = Bounds(
            ceil(minOf(a.x, b.x, c.x)).coerceIn(-1e9, 1e9).toInt(),
            floor(maxOf(a.x, b.x, c.x)).coerceIn(-1e9, 1e9).toInt(),
            ceil(minOf(a.y, b.y, c.y)).coerceIn(-1e9, 1e9).toInt(),
            floor(maxOf(a.y, b.y, c.y)).coerceIn(-1e9, 1e9).toInt(),
        )
        val longest: Pair<Vertex, Vertex>
        val edgeSteps: Int

        init {
            val ab = ux * ux + uy * uy
            val ac = vx * vx + vy * vy
            val dx = c.x - b.x
            val dy = c.y - b.y
            val bc = dx * dx + dy * dy
            longest = when (maxOf(ab, ac, bc)) {
                ab -> a to b
                ac -> a to c
                else -> b to c
            }
            edgeSteps = ceil(sqrt(maxOf(ab, ac, bc))).coerceIn(0.0, 1e9).toInt()
        }

        fun weights(x: Double, y: Double): Pair<Double, Double> {
            val dx = x - a.x
            val dy = y - a.y
            return (dx * vy - dy * vx) / area to (ux * dy - uy * dx) / area
        }

        fun vertexWeight(start: Vertex, end: Vertex, vertex: Vertex, t: Double) =
            if (start === vertex) 1.0 - t else if (end === vertex) t else 0.0

        fun point(u: Double, v: Double) = a.point.add(b.point.subtract(a.point).scale(u)).add(c.point.subtract(a.point).scale(v))

        fun color(u: Double, v: Double): Int {
            fun channel(shift: Int): Int {
                val a = triangle.ca ushr shift and 255
                val b = triangle.cb ushr shift and 255
                val c = triangle.cc ushr shift and 255
                return (a + (b - a) * u + (c - a) * v).roundToInt().coerceIn(0, 255)
            }
            return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }

    private fun project(p: Vec3, pitch: Double): Vertex {
        val relative = p.subtract(center)
        return Vertex(p, relative.dot(horizontal) / pitch, relative.dot(vertical) / pitch)
    }

    private fun random(seed: Long): Double {
        var n = (seed xor (seed ushr 30)) * -4658895280553007687L
        n = (n xor (n ushr 27)) * -7723592293110705685L
        return ((n xor (n ushr 31)) ushr 11) / 9007199254740992.0
    }
}
