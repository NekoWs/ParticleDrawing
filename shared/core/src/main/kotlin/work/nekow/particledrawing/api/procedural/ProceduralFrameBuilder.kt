package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.math.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Camera-relative vertex snapshot. Its storage belongs to this view through deferred submission. */
internal class ProceduralLayer(
    val style: ProceduralStyle,
    private val data: IntArray,
    val vertexCount: Int,
    val depth: Double,
) {
    fun x(index: Int) = Float.fromBits(data[index * 4])
    fun y(index: Int) = Float.fromBits(data[index * 4 + 1])
    fun z(index: Int) = Float.fromBits(data[index * 4 + 2])
    fun color(index: Int) = data[index * 4 + 3]
}

internal class ProceduralFrameBudget(private val limits: ProceduralLimits) {
    private var layers = 0
    private var points = 0
    private var vertices = 0
    private var triangles = 0
    private var gridCandidates = 0
    private var retainedVertexBytes = 0

    fun remaining() = ProceduralLimits(
        limits.layers - layers, limits.points - points, limits.vertices - vertices,
        limits.triangles - triangles, limits.gridCandidates - gridCandidates, limits.temporaryBytes - retainedVertexBytes,
    )

    fun snapshot(view: Long) = ProceduralBudgetSnapshot(view, remaining(), retainedVertexBytes)

    fun add(stats: ProceduralFrameStats, memory: ProceduralLayerMemory) {
        layers++
        points += stats.directPoints + stats.gridPoints
        vertices += stats.vertices
        triangles += stats.triangles
        gridCandidates += stats.gridCandidates
        retainedVertexBytes += memory.retainedVertexBytes
    }

    fun discardOutput(stats: ProceduralFrameStats, memory: ProceduralLayerMemory) {
        layers--
        points -= stats.directPoints + stats.gridPoints
        vertices -= stats.vertices
        retainedVertexBytes -= memory.retainedVertexBytes
    }
}

internal class ProceduralFramePlan @JvmOverloads constructor(
    val age: Double,
    val seed: Long,
    val camera: ProceduralCamera,
    val lod: Int,
    origin: Vec3,
    private val layerLimit: Int,
    val qualityScale: Double = (1 shl lod).toDouble(),
) {
    val layers = ArrayList<Layer>()
    var layerLimitHit = false
        private set
    private var open = true
    private val ids = HashSet<String>()
    val frame: ProceduralFrame = Frame(ProceduralTransform.at(origin), 0)

    class Layer(
        val id: String,
        val style: ProceduralStyle,
        val priority: ProceduralPriority,
        val transform: ProceduralTransform,
        val draw: ProceduralCanvasDraw,
        val limits: ProceduralLayerLimits = ProceduralLayerLimits.DEFAULT,
    )

    fun close() { open = false }

    private inner class Frame(private val transform: ProceduralTransform, private val depth: Int) : ProceduralFrame {
        override val age get() = this@ProceduralFramePlan.age
        override val seed get() = this@ProceduralFramePlan.seed
        override val cameraWorld get() = camera.position
        override val cameraLocal get() = transform.local(camera.position)
        override val lod get() = this@ProceduralFramePlan.lod
        override val qualityScale get() = this@ProceduralFramePlan.qualityScale

        override fun local(translation: Vec3, yaw: Double, pitch: Double, scale: Vec3, draw: ProceduralFrameDraw) {
            check(open)
            require(depth < 32) { "Procedural transform depth exceeds 32" }
            draw.draw(Frame(transform.child(translation, yaw, pitch, scale), depth + 1))
        }

        override fun layer(id: String, style: ProceduralStyle, priority: ProceduralPriority, draw: ProceduralCanvasDraw) =
            layer(id, style, priority, ProceduralLayerLimits.DEFAULT, draw)

        override fun layer(
            id: String, style: ProceduralStyle, priority: ProceduralPriority, limits: ProceduralLayerLimits, draw: ProceduralCanvasDraw,
        ) {
            check(open)
            require(id.isNotBlank() && id.length <= 128 && id !in ids) { "Invalid or duplicate layer: $id" }
            if (limits.limits?.layers == 0) return
            if (layers.size == layerLimit) {
                layerLimitHit = true
                val worst = layers.maxOfOrNull { it.priority }
                val drop = layers.indexOfLast { it.priority == worst }
                if (drop < 0 || layers[drop].priority <= priority) return
                ids.remove(layers.removeAt(drop).id)
            }
            ids.add(id)
            layers.add(Layer(id, style, priority, transform, draw, limits))
        }
    }
}

internal data class ProceduralLayerResult(
    val layer: ProceduralLayer?,
    val stats: ProceduralFrameStats,
    val error: Exception?,
    val memory: ProceduralLayerMemory,
)

internal class ProceduralLayerBuilder(
    private val plan: ProceduralFramePlan,
    private val layer: ProceduralFramePlan.Layer,
    limits: ProceduralLimits,
    private val pitchMultiplier: Double,
) : ProceduralCanvas {
    private val budget = layer.limits.limits?.let(limits::capped) ?: limits
    private val camera = plan.camera
    private val viewRight = camera.right.unit(Vec3(1.0, 0.0, 0.0))
    private val viewUp = camera.up.subtract(viewRight.scale(camera.up.dot(viewRight))).unit(Vec3(0.0, 1.0, 0.0))
    private val grid = layer.style.grid
    private val gridDisabled = grid != null && layer.limits.maxGridPoints == 0
    private val mesh = ArrayList<GridTriangle>()
    private val vertices = VertexBuffer(camera.position, budget.vertices)
    private val limits = linkedSetOf<ProceduralLimit>()
    private var scratchBytes = 0
    private var highWaterBytes = 0
    private var scratchPeakBytes = 0
    private var triangles = 0
    private var directPoints = 0
    private var gridPoints = 0
    private var candidates = 0
    private var open = true

    fun build(view: Long): ProceduralLayerResult {
        val start = System.nanoTime()
        var error: Exception? = null
        try {
            layer.draw.draw(this)
            if (grid != null && mesh.isNotEmpty()) rasterize(grid)
        } catch (e: Exception) {
            limits += ProceduralLimit.CALLBACK
            error = e
        } finally {
            open = false
        }
        val completed = if (error == null && vertices.count > 0) {
            ProceduralLayer(layer.style, vertices.data, vertices.count, vertices.meanDepth(viewRight.cross(viewUp)))
        } else null
        val stats = ProceduralFrameStats(
            view, plan.lod, triangles, candidates,
            if (error == null) gridPoints else 0, if (error == null) directPoints else 0,
            completed?.vertexCount ?: 0, if (completed == null) 0 else 1, System.nanoTime() - start,
            (completed?.vertexCount ?: 0) * VERTEX_BYTES, highWaterBytes, limits.toSet(),
        )
        val memory = ProceduralLayerMemory(scratchPeakBytes, if (completed == null) 0 else vertices.bytes)
        return ProceduralLayerResult(completed, stats, error, memory)
    }

    override fun remainingBudget(): ProceduralLimits {
        check(open)
        return budget.copy(
            points = budget.points - directPoints - gridPoints,
            vertices = budget.vertices - vertices.count,
            triangles = budget.triangles - triangles,
            gridCandidates = budget.gridCandidates - candidates,
            temporaryBytes = availableBytes(),
        )
    }

    override fun point(x: Double, y: Double, z: Double, diameter: Double, argb: Int) {
        check(open)
        if (!diameter.isFinite() || diameter < 0.0) return invalid()
        if (diameter == 0.0 || argb ushr 24 == 0) return
        val transform = layer.transform
        val wx = transform.worldX(x, y, z)
        val wy = transform.worldY(x, y, z)
        val wz = transform.worldZ(x, y, z)
        if (pointWorld(wx, wy, wz, diameter, argb)) directPoints++
    }

    private fun pointWorld(x: Double, y: Double, z: Double, diameter: Double, argb: Int): Boolean {
        val d = diameter * 0.5
        if (!vertices.accepts(x, y, z, d)) {
            invalid()
            return false
        }
        if (directPoints + gridPoints >= budget.points) {
            limits += ProceduralLimit.POINTS
            return false
        }
        if (!reserve(6)) return false
        val ax = d * viewRight.x
        val ay = d * viewRight.y
        val az = d * viewRight.z
        val bx = d * viewUp.x
        val by = d * viewUp.y
        val bz = d * viewUp.z
        vertices.add(x - ax - bx, y - ay - by, z - az - bz, argb)
        vertices.add(x + ax - bx, y + ay - by, z + az - bz, argb)
        vertices.add(x + ax + bx, y + ay + by, z + az + bz, argb)
        vertices.add(x - ax - bx, y - ay - by, z - az - bz, argb)
        vertices.add(x + ax + bx, y + ay + by, z + az + bz, argb)
        vertices.add(x - ax + bx, y - ay + by, z - az + bz, argb)
        return true
    }

    override fun triangle(a: Vec3, b: Vec3, c: Vec3, ca: Int, cb: Int, cc: Int) {
        check(open)
        if (skipGridGeometry()) return
        val transform = layer.transform
        triangleWorld(transform.position(a), transform.position(b), transform.position(c), ca, cb, cc)
    }

    override fun quad(a: Vec3, b: Vec3, c: Vec3, d: Vec3, ca: Int, cb: Int, cc: Int, cd: Int) {
        check(open)
        if (skipGridGeometry()) return
        val transform = layer.transform
        quadWorld(transform.position(a), transform.position(b), transform.position(c), transform.position(d), ca, cb, cc, cd)
    }

    private fun quadWorld(a: Vec3, b: Vec3, c: Vec3, d: Vec3, ca: Int, cb: Int, cc: Int, cd: Int) {
        if (!roomForTriangles(2)) return
        triangleWorld(a, b, c, ca, cb, cc)
        triangleWorld(a, c, d, ca, cc, cd)
    }

    private fun roomForTriangles(count: Int): Boolean {
        if (count > budget.triangles - triangles) {
            limits += ProceduralLimit.TRIANGLES
            return false
        }
        if (grid == null) return reserve(count * 3)
        if (count * TRIANGLE_BYTES <= availableBytes()) return true
        limits += ProceduralLimit.TEMPORARY_BYTES
        return false
    }

    private fun triangleWorld(a: Vec3, b: Vec3, c: Vec3, ca: Int, cb: Int, cc: Int) {
        if (!roomForTriangles(1)) return
        triangles++
        if (!vertices.accepts(a) || !vertices.accepts(b) || !vertices.accepts(c)) return invalid()
        if ((ca or cb or cc) ushr 24 == 0 || b.subtract(a).cross(c.subtract(a)).lengthSqr() <= 1e-24) return
        if (!layer.style.doubleSided && grid != null && b.subtract(a).cross(c.subtract(a)).dot(camera.position.subtract(a)) <= 0) return
        if (grid != null) {
            scratchBytes += TRIANGLE_BYTES
            measureBytes()
            mesh.add(GridTriangle(a, b, c, ca, cb, cc))
        } else {
            vertices.add(a.x, a.y, a.z, ca)
            vertices.add(b.x, b.y, b.z, cb)
            vertices.add(c.x, c.y, c.z, cc)
        }
    }

    override fun line(a: Vec3, b: Vec3, width: Double, start: Int, endWidth: Double, end: Int) {
        check(open)
        if (skipGridGeometry()) return
        if (!width.isFinite() || !endWidth.isFinite() || width < 0.0 || endWidth < 0.0) return invalid()
        if (width == 0.0 && endWidth == 0.0) return
        val p = layer.transform.position(a)
        val q = layer.transform.position(b)
        val tangent = q.subtract(p)
        if (tangent.lengthSqr() <= 1e-24) return
        val toEye = camera.position.subtract(p.lerp(q, 0.5))
        val side = toEye.cross(tangent).unit(viewUp.cross(tangent).unit(viewRight.cross(tangent).unit(viewRight)))
        val first = side.scale(width * 0.5)
        val last = side.scale(endWidth * 0.5)
        quadWorld(p.add(first), p.subtract(first), q.subtract(last), q.add(last), start, start, end, end)
    }

    override fun surface(uSteps: Int, vSteps: Int, at: ProceduralSurface, color: ProceduralSurfaceColor) {
        check(open)
        if (skipGridGeometry()) return
        if (uSteps <= 0 || vSteps <= 0) return invalid()
        val cells = uSteps.toLong() * vSteps
        if (cells > (budget.triangles - triangles) / 2 || !roomForTriangles((cells * 2).toInt())) {
            if (cells > (budget.triangles - triangles) / 2) limits += ProceduralLimit.TRIANGLES
            return
        }
        val rowBytes = (uSteps + 1) * 96
        val meshBytes = if (grid != null) cells * 2 * TRIANGLE_BYTES else 0
        if (rowBytes + meshBytes > availableBytes()) {
            limits += ProceduralLimit.TEMPORARY_BYTES
            return
        }
        scratchBytes += rowBytes
        measureBytes()
        try {
            var previous = surfaceRow(uSteps, 0.0, at, color)
            for (j in 1..vSteps) {
                val next = surfaceRow(uSteps, j.toDouble() / vSteps, at, color)
                for (i in 0 until uSteps) {
                    quadWorld(previous[i].position, previous[i + 1].position, next[i + 1].position, next[i].position,
                        previous[i].argb, previous[i + 1].argb, next[i + 1].argb, next[i].argb)
                }
                previous = next
            }
        } finally {
            scratchBytes -= rowBytes
        }
    }

    private fun surfaceRow(uSteps: Int, v: Double, at: ProceduralSurface, color: ProceduralSurfaceColor) =
        Array(uSteps + 1) { i ->
            val u = i.toDouble() / uSteps
            SurfaceVertex(layer.transform.position(at.at(u, v)), color.argb(u, v))
        }

    private data class SurfaceVertex(val position: Vec3, val argb: Int)

    override fun ribbon(
        path: ProceduralPath, maxGap: Double, limit: Int, reveal: Double,
        width: ProceduralPathValue, twistRad: ProceduralPathValue, color: ProceduralPathColor,
    ): PathSampling {
        check(open)
        if (skipGridGeometry()) return PathSampling(0, true)
        return samplePath(path) { world ->
            val maximumSegments = (budget.triangles - triangles) / 2
            val sections = minOf(limit, maximumSegments + if (path.closed && reveal == 1.0) 0 else 1)
            if (sections < 2) PathSampling(0, true)
            else world.ribbon(maxGap, sections, reveal, width::at, twistRad::at, color::argb) { a, b ->
                quadWorld(a.left, a.right, b.right, b.left, a.argb, a.argb, b.argb, b.argb)
            }
        }
    }

    override fun pathPoints(
        path: ProceduralPath, spacing: Double, limit: Int, reveal: Double,
        diameter: ProceduralPathValue, color: ProceduralPathColor,
    ): PathSampling = samplePath(path) { world ->
        val count = minOf(limit, budget.points - directPoints, (budget.vertices - vertices.count) / 6)
        if (count < 1) PathSampling(0, true)
        else world.sample(spacing, count, reveal) { progress, p ->
            val size = diameter.at(progress)
            if (!size.isFinite() || size < 0.0) invalid()
            else if (size > 0.0 && pointWorld(p.x, p.y, p.z, size, color.argb(progress))) directPoints++
        }
    }

    private inline fun samplePath(path: ProceduralPath, sample: (ProceduralPath) -> PathSampling): PathSampling {
        check(open)
        val bytes = path.nodeCount * 160
        if (bytes > availableBytes()) {
            limits += ProceduralLimit.TEMPORARY_BYTES
            return PathSampling(0, true)
        }
        scratchBytes += bytes
        measureBytes()
        try {
            return sample(path.transformed(layer.transform::position)).also { if (it.limited) limits += ProceduralLimit.PATH }
        } finally {
            scratchBytes -= bytes
        }
    }

    private fun rasterize(grid: ProceduralGrid) {
        val pointRoom = budget.points - directPoints
        val vertexRoom = (budget.vertices - vertices.count) / 6
        val memoryRoom = max(
            minOf(vertices.spare / 6, availableBytes() / GRID_CELL_BYTES),
            (availableBytes() - vertices.count * VERTEX_BYTES) / (GRID_CELL_BYTES + 6 * VERTEX_BYTES),
        )
        val maxGridPoints = layer.limits.maxGridPoints
        val remainingPoints = minOf(pointRoom, vertexRoom, memoryRoom, maxGridPoints)
        val densityLimit = when (remainingPoints) {
            maxGridPoints -> ProceduralLimit.GRID_POINTS
            pointRoom -> ProceduralLimit.POINTS
            vertexRoom -> ProceduralLimit.VERTICES
            else -> ProceduralLimit.TEMPORARY_BYTES
        }
        if (remainingPoints <= 0 || budget.gridCandidates == 0) {
            limits += if (budget.gridCandidates == 0) ProceduralLimit.GRID_CANDIDATES else densityLimit
            return
        }
        val baseScratch = scratchBytes
        val baseVertexBytes = vertices.bytes
        val raster = ProceduralGridSampler(camera, layer.transform, grid, plan.seed xor layer.id.hashCode().toLong())
        try {
            val result = raster.sample(mesh, pitchMultiplier, budget.gridCandidates, remainingPoints, object : ProceduralGridPoint {
                override fun prepare(pointCount: Int, cellBytes: Int) {
                    scratchBytes = baseScratch + cellBytes
                    measureBytes()
                    if (pointCount > 0) reserve(pointCount * 6)
                }

                override fun emit(x: Double, y: Double, z: Double, diameter: Double, argb: Int) {
                    if (pointWorld(x, y, z, diameter, argb)) gridPoints++
                }
            })
            candidates = result.candidates
            for (reason in result.limits) {
                limits += if (reason == ProceduralLimit.POINTS) densityLimit else reason
            }
            val samplingPeak = baseScratch + result.peakCellBytes
            scratchPeakBytes = max(scratchPeakBytes, samplingPeak)
            highWaterBytes = max(highWaterBytes, baseVertexBytes + samplingPeak)
        } finally {
            scratchBytes = baseScratch
        }
    }

    private fun skipGridGeometry(): Boolean {
        if (!gridDisabled) return false
        limits += ProceduralLimit.GRID_POINTS
        return true
    }

    private fun invalid() { limits += ProceduralLimit.INVALID_GEOMETRY }
    private fun availableBytes() = budget.temporaryBytes - scratchBytes - vertices.bytes
    private fun measureBytes(replacedVertexBytes: Int = 0) {
        scratchPeakBytes = max(scratchPeakBytes, scratchBytes)
        highWaterBytes = max(highWaterBytes, scratchBytes + vertices.bytes + replacedVertexBytes)
    }

    private fun reserve(count: Int): Boolean {
        if (count > budget.vertices - vertices.count) {
            limits += ProceduralLimit.VERTICES
            return false
        }
        val oldBytes = vertices.bytes
        if (!vertices.reserve(count, budget.temporaryBytes - scratchBytes)) {
            limits += ProceduralLimit.TEMPORARY_BYTES
            return false
        }
        measureBytes(if (vertices.bytes == oldBytes) 0 else oldBytes)
        return true
    }

    private class VertexBuffer(private val origin: Vec3, private val capacity: Int) {
        var data = IntArray(0)
            private set
        var count = 0
            private set
        val bytes get() = data.size * Int.SIZE_BYTES
        val spare get() = data.size / 4 - count
        private var sumX = 0.0
        private var sumY = 0.0
        private var sumZ = 0.0

        fun accepts(p: Vec3) = accepts(p.x, p.y, p.z, 0.0)
        fun accepts(x: Double, y: Double, z: Double, radius: Double) =
            abs(x - origin.x) + radius < 1e12 && abs(y - origin.y) + radius < 1e12 && abs(z - origin.z) + radius < 1e12

        fun reserve(add: Int, byteLimit: Int): Boolean {
            val needed = count + add
            if (needed <= data.size / 4) return true
            val maxVertices = minOf(capacity, (byteLimit - bytes) / VERTEX_BYTES)
            if (needed > maxVertices) return false
            val desired = maxOf(needed, 96, (data.size / 4) * 3 / 2)
            data = data.copyOf(minOf(desired, maxVertices) * 4)
            return true
        }

        fun add(x: Double, y: Double, z: Double, color: Int) {
            val dx = x - origin.x
            val dy = y - origin.y
            val dz = z - origin.z
            val offset = count++ * 4
            data[offset] = dx.toFloat().toRawBits()
            data[offset + 1] = dy.toFloat().toRawBits()
            data[offset + 2] = dz.toFloat().toRawBits()
            data[offset + 3] = color
            sumX += dx
            sumY += dy
            sumZ += dz
        }

        fun meanDepth(back: Vec3) = -(sumX * back.x + sumY * back.y + sumZ * back.z) / count
    }

    private companion object {
        // Includes the six projected coordinates stored alongside each grid triangle.
        const val TRIANGLE_BYTES = 208
        const val GRID_CELL_BYTES = 160
        const val VERTEX_BYTES = 16
    }
}

internal data class GridTriangle(val a: Vec3, val b: Vec3, val c: Vec3, val ca: Int, val cb: Int, val cc: Int)

internal fun Vec3.unit(fallback: Vec3): Vec3 {
    val len = sqrt(lengthSqr())
    return if (len.isFinite() && len > 1e-12) scale(1.0 / len) else fallback
}
