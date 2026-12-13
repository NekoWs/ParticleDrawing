package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.math.Vec3
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun interface ProceduralGridPoint {
    fun emit(x: Double, y: Double, z: Double, diameter: Double, argb: Int)
    fun prepare(pointCount: Int, cellBytes: Int) {}
}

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

    class Result(val candidates: Int, val peakCellBytes: Int, val limits: Set<ProceduralLimit>)

    fun sample(
        mesh: List<GridTriangle>, multiplier: Double, workLimit: Int, cellLimit: Int, emit: ProceduralGridPoint,
    ): Result {
        val work = scratch.get()
        val coordinates = work.coordinates(mesh.size * COORDINATES_PER_TRIANGLE)
        val cells = work.cells ?: ProceduralGridCells()
        // The emitter can invoke another sampler. Only the outer sampling call keeps this workspace.
        work.cells = null
        try {
            for (i in mesh.indices) {
                val source = mesh[i]
                val offset = i * COORDINATES_PER_TRIANGLE
                project(source.a, coordinates, offset)
                project(source.b, coordinates, offset + 2)
                project(source.c, coordinates, offset + 4)
            }
            return rasterize(mesh, coordinates, cells, multiplier, workLimit, cellLimit, emit)
        } finally {
            if (cells.allocatedBytes <= MAX_RETAINED_CELL_BYTES) work.cells = cells
        }
    }

    private fun rasterize(
        mesh: List<GridTriangle>, coordinates: DoubleArray, cells: ProceduralGridCells,
        multiplier: Double, workLimit: Int, cellLimit: Int, emit: ProceduralGridPoint,
    ): Result {
        var pitch = grid.pitch * multiplier
        var candidates = 0
        var peakCellBytes = 0
        val limits = linkedSetOf<ProceduralLimit>()
        val tri = Projected()
        for (attempt in 0 until 24) {
            var estimated = 0L
            for (i in mesh.indices) {
                tri.load(coordinates, i * COORDINATES_PER_TRIANGLE, pitch, grid.keepThinLines)
                estimated += tri.work + tri.edgeSteps
                if (estimated > workLimit - candidates) break
            }
            if (estimated > workLimit - candidates) {
                limits += ProceduralLimit.GRID_CANDIDATES
                pitch *= 2.0
                continue
            }
            cells.begin(cellLimit)
            var overflow = false
            for (i in mesh.indices) {
                tri.load(coordinates, i * COORDINATES_PER_TRIANGLE, pitch, grid.keepThinLines)
                val source = mesh[i]
                var hits = 0
                if (abs(tri.area) > 1e-12 && tri.work > 0L) {
                    candidates += tri.work.toInt()
                    for (y in tri.y0..tri.y1) {
                        val dy = y - tri.ay
                        val rowU = dy * tri.vx
                        val rowV = tri.ux * dy
                        for (x in tri.x0..tri.x1) {
                            val dx = x - tri.ax
                            val u = (dx * tri.vy - rowU) / tri.area
                            val v = (rowV - tri.uy * dx) / tri.area
                            if (u < -1e-9 || v < -1e-9 || u + v > 1.0 + 1e-9) continue
                            hits++
                            if (!offer(cells, source, x, y, u, v)) overflow = true
                        }
                    }
                }
                if (tri.edgeSteps > 0 && (hits == 0 || abs(tri.area) < 1.4)) {
                    candidates += tri.edgeSteps
                    for (step in 0 until tri.edgeSteps) {
                        val t = step.toDouble() / tri.edgeSteps
                        val x = (tri.edgeX + tri.edgeDx * t).roundToInt()
                        val y = (tri.edgeY + tri.edgeDy * t).roundToInt()
                        val u = when (tri.edge) {
                            0 -> t
                            1 -> 0.0
                            else -> 1.0 - t
                        }
                        val v = if (tri.edge == 0) 0.0 else t
                        if (!offer(cells, source, x, y, u, v)) overflow = true
                    }
                }
                if (overflow) break
            }
            if (!overflow) {
                cells.prepareEmission()
                emit.prepare(cells.size, cells.allocatedBytes.toInt())
                emitCells(cells, pitch, emit)
                return Result(candidates, max(peakCellBytes, cells.allocatedBytes.toInt()), limits)
            }
            peakCellBytes = max(peakCellBytes, cells.allocatedBytes.toInt())
            limits += ProceduralLimit.POINTS
            pitch *= 1.6
        }
        return Result(candidates, peakCellBytes, limits)
    }

    private fun offer(cells: ProceduralGridCells, tri: GridTriangle, x: Int, y: Int, u: Double, v: Double): Boolean {
        val ca = tri.ca
        val cb = tri.cb
        val cc = tri.cc
        val argb = if (ca == cb && cb == cc) ca else
            (channel(ca, cb, cc, 24, u, v) shl 24) or
                (channel(ca, cb, cc, 16, u, v) shl 16) or
                (channel(ca, cb, cc, 8, u, v) shl 8) or channel(ca, cb, cc, 0, u, v)
        if (argb ushr 24 == 0) return true
        val key = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
        val a = tri.a
        val b = tri.b
        val c = tri.c
        val px = a.x + (b.x - a.x) * u + (c.x - a.x) * v
        val py = a.y + (b.y - a.y) * u + (c.y - a.y) * v
        val pz = a.z + (b.z - a.z) * u + (c.z - a.z) * v
        val depth = (px - center.x) * front.x + (py - center.y) * front.y + (pz - center.z) * front.z
        return cells.offer(key, px, py, pz, depth, argb)
    }

    private fun channel(ca: Int, cb: Int, cc: Int, shift: Int, u: Double, v: Double): Int {
        val a = ca ushr shift and 255
        val b = cb ushr shift and 255
        val c = cc ushr shift and 255
        return (a + (b - a) * u + (c - a) * v).roundToInt().coerceIn(0, 255)
    }

    private fun emitCells(cells: ProceduralGridCells, pitch: Double, emit: ProceduralGridPoint) {
        val shift = pitch * grid.jitterCells
        val diameter = pitch * grid.diameterRatio
        if (shift == 0.0) {
            cells.forEachSorted { _, x, y, z, argb -> emit.emit(x, y, z, diameter, argb) }
            return
        }
        cells.forEachSorted { key, x, y, z, argb ->
            val h = (random(key xor seed) - 0.5) * 2.0 * shift
            val v = (random(key xor seed xor -7046029254386353131L) - 0.5) * 2.0 * shift
            emit.emit(x + horizontal.x * h + vertical.x * v, y + horizontal.y * h + vertical.y * v,
                z + horizontal.z * h + vertical.z * v, diameter, argb)
        }
    }

    private fun project(p: Vec3, coordinates: DoubleArray, offset: Int) {
        val x = p.x - center.x
        val y = p.y - center.y
        val z = p.z - center.z
        coordinates[offset] = x * horizontal.x + y * horizontal.y + z * horizontal.z
        coordinates[offset + 1] = x * vertical.x + y * vertical.y + z * vertical.z
    }

    private class Projected {
        var ax = 0.0
        var ay = 0.0
        var ux = 0.0
        var uy = 0.0
        var vx = 0.0
        var vy = 0.0
        var area = 0.0
        var x0 = 0
        var x1 = 0
        var y0 = 0
        var y1 = 0
        var work = 0L
        var edge = 0
        var edgeX = 0.0
        var edgeY = 0.0
        var edgeDx = 0.0
        var edgeDy = 0.0
        var edgeSteps = 0

        fun load(coordinates: DoubleArray, offset: Int, pitch: Double, keepThinLines: Boolean) {
            ax = coordinates[offset] / pitch
            ay = coordinates[offset + 1] / pitch
            val bx = coordinates[offset + 2] / pitch
            val by = coordinates[offset + 3] / pitch
            val cx = coordinates[offset + 4] / pitch
            val cy = coordinates[offset + 5] / pitch
            ux = bx - ax
            uy = by - ay
            vx = cx - ax
            vy = cy - ay
            area = ux * vy - uy * vx
            x0 = ceil(minOf(ax, bx, cx)).coerceIn(-1e9, 1e9).toInt()
            x1 = floor(maxOf(ax, bx, cx)).coerceIn(-1e9, 1e9).toInt()
            y0 = ceil(minOf(ay, by, cy)).coerceIn(-1e9, 1e9).toInt()
            y1 = floor(maxOf(ay, by, cy)).coerceIn(-1e9, 1e9).toInt()
            work = max(0L, x1.toLong() - x0 + 1) * max(0L, y1.toLong() - y0 + 1)
            if (!keepThinLines) {
                edgeSteps = 0
                return
            }
            val ab = ux * ux + uy * uy
            val ac = vx * vx + vy * vy
            val dx = cx - bx
            val dy = cy - by
            val bc = dx * dx + dy * dy
            val longest = maxOf(ab, ac, bc)
            edge = if (longest == ab) 0 else if (longest == ac) 1 else 2
            edgeX = if (edge == 2) bx else ax
            edgeY = if (edge == 2) by else ay
            edgeDx = when (edge) {
                0 -> ux
                1 -> vx
                else -> dx
            }
            edgeDy = when (edge) {
                0 -> uy
                1 -> vy
                else -> dy
            }
            edgeSteps = ceil(sqrt(longest)).coerceIn(0.0, 1e9).toInt()
        }
    }

    private class Scratch {
        var cells: ProceduralGridCells? = ProceduralGridCells()
        private var projection = DoubleArray(0)

        fun coordinates(size: Int): DoubleArray {
            if (size > MAX_RETAINED_TRIANGLES * COORDINATES_PER_TRIANGLE || cells == null) return DoubleArray(size)
            if (size > projection.size) projection = DoubleArray(size)
            return projection
        }
    }

    private companion object {
        const val COORDINATES_PER_TRIANGLE = 6
        const val MAX_RETAINED_TRIANGLES = 4_096
        const val MAX_RETAINED_CELL_BYTES = 512 * 1024
        val scratch = ThreadLocal.withInitial(::Scratch)

        fun random(seed: Long): Double {
            var n = (seed xor (seed ushr 30)) * -4658895280553007687L
            n = (n xor (n ushr 27)) * -7723592293110705685L
            return ((n xor (n ushr 31)) ushr 11) / 9007199254740992.0
        }
    }
}
