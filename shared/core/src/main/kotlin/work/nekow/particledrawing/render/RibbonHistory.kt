package work.nekow.particledrawing.render

import work.nekow.particledrawing.api.ParticleTrailProfile
import work.nekow.particledrawing.api.ParticleTrailStyle
import work.nekow.particledrawing.math.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 固定长度的刻级世界坐标历史。首点由渲染器按分数刻插值。 */
internal class RibbonHistory(private val ticks: Int, start: Vec3) {
    // 一条尾迹一个环形缓冲。世界坐标一直保留 Double 精度，只在查询快照时创建向量。
    private val samples = DoubleArray((ticks + 1) * 3)
    private var newest = 0
    var size = 1
        private set

    init {
        reset(start)
    }

    fun record(position: Vec3) = record(position.x, position.y, position.z)

    fun record(x: Double, y: Double, z: Double) {
        newest += 3
        if (newest == samples.size) newest = 0
        samples[newest] = x
        samples[newest + 1] = y
        samples[newest + 2] = z
        size = minOf(size + 1, ticks + 1)
    }

    fun reset(position: Vec3) {
        newest = 0
        samples[0] = position.x
        samples[1] = position.y
        samples[2] = position.z
        size = 1
    }

    private fun offset(age: Int): Int {
        val index = newest - age * 3
        return if (index < 0) index + samples.size else index
    }

    fun sample(age: Int): Vec3 {
        require(age in 0 until size)
        val at = offset(age)
        return Vec3(samples[at], samples[at + 1], samples[at + 2])
    }

    inline fun forEachPoint(visit: (Double, Double, Double) -> Unit) {
        for (age in 0 until size) {
            val at = offset(age)
            visit(samples[at], samples[at + 1], samples[at + 2])
        }
    }

    fun hasPath(): Boolean {
        for (age in 1 until size) {
            val at = offset(age)
            for (axis in 0..2) if (samples[at + axis].toBits() != samples[newest + axis].toBits()) return true
        }
        return false
    }

    fun oldestFirst(): List<Vec3> = List(size) { sample(size - 1 - it) }

    fun restore(points: List<Vec3>) {
        require(points.size in 1..ticks + 1)
        reset(points.first())
        for (i in 1 until points.size) record(points[i])
    }

    fun copyFrom(history: RibbonHistory) {
        require(history.samples.size == samples.size)
        history.samples.copyInto(samples)
        newest = history.newest
        size = history.size
    }

    data class Edge(val left: Vec3, val right: Vec3, val progress: Float)
    data class Ring(val vertices: List<Vec3>, val progress: Float)

    /** 标量归一化：只在需要时构造一个 Vec3，省掉 subtract/normalize 的中间对象。 */
    private fun normalized(x: Double, y: Double, z: Double): Vec3 {
        val length = sqrt(x * x + y * y + z * z)
        return if (length < 1.0E-4) Vec3.ZERO else Vec3(x / length, y / length, z / length)
    }

    /** 标量叉积后归一化（拖尾每段的热路径）。 */
    private fun crossNormalized(
        ax: Double, ay: Double, az: Double,
        bx: Double, by: Double, bz: Double,
    ): Vec3 = normalized(ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx)

    private fun distance(x: Double, y: Double, z: Double, at: Int): Double {
        val dx = x - samples[at]
        val dy = y - samples[at + 1]
        val dz = z - samples[at + 2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private inline fun walk(
        headX: Double, headY: Double, headZ: Double, partialTick: Float, style: ParticleTrailStyle,
        distances: DoubleArray? = null,
        visit: (x: Double, y: Double, z: Double, tx: Double, ty: Double, tz: Double, progress: Float, moved: Boolean) -> Unit,
    ) {
        val limit = style.geometry.maxLength.toDouble()
        var length = 0.0
        if (style.byDistance) {
            var x = headX
            var y = headY
            var z = headZ
            for (i in 1 until size) {
                val at = offset(i)
                val distance = distance(x, y, z, at)
                if (distances != null) distances[i] = distance
                length += distance
                if (limit > 0.0 && length >= limit) {
                    length = limit
                    break
                }
                x = samples[at]
                y = samples[at + 1]
                z = samples[at + 2]
            }
        }
        var travelled = 0.0
        var px = headX
        var py = headY
        var pz = headZ
        for (i in 0 until size) {
            val at = offset(i)
            var x = if (i == 0) headX else samples[at]
            var y = if (i == 0) headY else samples[at + 1]
            var z = if (i == 0) headZ else samples[at + 2]
            if (i != 0 && length > 0.0) {
                val distance = distances?.get(i) ?: distance(px, py, pz, at)
                if (limit > 0.0 && travelled + distance > limit) {
                    val t = (limit - travelled) / distance
                    x = px + (x - px) * t
                    y = py + (y - py) * t
                    z = pz + (z - pz) * t
                    travelled = limit
                } else {
                    travelled += distance
                }
            }
            val atLimit = limit > 0.0 && travelled >= limit
            val older = if (!atLimit && i + 1 < size) offset(i + 1) else -1
            val dx = px - if (older < 0) x else samples[older]
            val dy = py - if (older < 0) y else samples[older + 1]
            val dz = pz - if (older < 0) z else samples[older + 2]
            val magnitude = sqrt(dx * dx + dy * dy + dz * dz)
            val age = if (i == 0) 0f else i - 1f + partialTick
            val progress = if (length > 0.0) {
                (1.0 - travelled / length).toFloat().coerceIn(0f, 1f)
            } else (1f - age / ticks).coerceIn(0f, 1f)
            val zero = magnitude < 1.0E-4
            // 与 Vec3.equals 一致，包含带符号的零。
            val moved = x.toBits() != px.toBits() || y.toBits() != py.toBits() || z.toBits() != pz.toBits()
            visit(x, y, z, if (zero) 0.0 else dx / magnitude, if (zero) 0.0 else dy / magnitude,
                if (zero) 0.0 else dz / magnitude, progress, moved)
            if (atLimit) break
            px = x
            py = y
            pz = z
        }
    }

    /**
     * 相邻段共用一条边。切向量取两侧采样点，相机对准切向时用上一条边的方向。
     * 进度从尾端的 0 到头部的 1，同时供宽度、UV 和透明度使用。
     */
    inline fun forEachEdge(
        headX: Double, headY: Double, headZ: Double, camera: Vec3, width: Float, partialTick: Float, style: ParticleTrailStyle,
        distances: DoubleArray?,
        emit: (x: Double, y: Double, z: Double, ox: Double, oy: Double, oz: Double, progress: Float, moved: Boolean) -> Unit,
    ) {
        if (size < 2 || width <= 0f) return
        var sx = 0.0
        var sy = 0.0
        var sz = 0.0
        walk(headX, headY, headZ, partialTick, style, distances) { x, y, z, tx, ty, tz, progress, moved ->
            val vx = camera.x - x
            val vy = camera.y - y
            val vz = camera.z - z
            var nx = ty * vz - tz * vy
            var ny = tz * vx - tx * vz
            var nz = tx * vy - ty * vx
            var length = sqrt(nx * nx + ny * ny + nz * nz)
            if (length < 1.0E-4 && sx == 0.0 && sy == 0.0 && sz == 0.0) {
                val up = if (kotlin.math.abs(ty) < 0.9) UP else RIGHT
                nx = ty * up.z - tz * up.y
                ny = tz * up.x - tx * up.z
                nz = tx * up.y - ty * up.x
                length = sqrt(nx * nx + ny * ny + nz * nz)
            }
            if (length >= 1.0E-4) {
                nx /= length
                ny /= length
                nz /= length
                val flip = sx * nx + sy * ny + sz * nz < 0.0
                sx = if (flip) -nx else nx
                sy = if (flip) -ny else ny
                sz = if (flip) -nz else nz
            }
            val radius = width.toDouble() * style.widthAt(progress)
            emit(x, y, z, sx * radius, sy * radius, sz * radius, progress, moved)
        }
    }

    fun forEachSegment(head: Vec3, camera: Vec3, width: Float, partialTick: Float,
                       style: ParticleTrailStyle = ParticleTrailStyle.DEFAULT, emit: (Edge, Edge) -> Unit) {
        var edge: Edge? = null
        forEachEdge(head.x, head.y, head.z, camera, width, partialTick, style, null) { x, y, z, ox, oy, oz, progress, moved ->
            val next = Edge(
                Vec3(x + ox, y + oy, z + oz),
                Vec3(x - ox, y - oy, z - oz),
                progress,
            )
            edge?.let { if (moved) emit(it, next) }
            edge = next
        }
    }

    fun forEachProfileSegment(head: Vec3, width: Float, partialTick: Float, profile: ParticleTrailProfile,
                             style: ParticleTrailStyle = ParticleTrailStyle.DEFAULT, emit: (Ring, Ring) -> Unit) {
        if (size < 2 || width <= 0f) return
        var ring: Ring? = null
        var lastTangent = Vec3.ZERO
        var normal = Vec3.ZERO
        val twist = Math.toRadians(style.geometry.twistDegrees.toDouble())
        walk(head.x, head.y, head.z, partialTick, style) { px, py, pz, tx, ty, tz, progress, moved ->
            val tangent = Vec3(tx, ty, tz)
            val forward = if (tangent != Vec3.ZERO) tangent else lastTangent
            if (forward != Vec3.ZERO) {
                val along = normal.x * forward.x + normal.y * forward.y + normal.z * forward.z
                val projected = normalized(
                    normal.x - forward.x * along,
                    normal.y - forward.y * along,
                    normal.z - forward.z * along,
                )
                normal = if (projected != Vec3.ZERO) projected
                    else crossNormalized(
                        forward.x, forward.y, forward.z,
                        if (kotlin.math.abs(forward.y) < 0.9) UP.x else RIGHT.x,
                        if (kotlin.math.abs(forward.y) < 0.9) UP.y else RIGHT.y,
                        if (kotlin.math.abs(forward.y) < 0.9) UP.z else RIGHT.z,
                    )
                val binormal = crossNormalized(forward.x, forward.y, forward.z, normal.x, normal.y, normal.z)
                val radius = width.toDouble() * style.widthAt(progress)
                val angle = twist * (1f - progress)
                val c = if (angle == 0.0) 1.0 else cos(angle)
                val s = if (angle == 0.0) 0.0 else sin(angle)
                val vertices = profile.points.map { (x, y) ->
                    val side = (x * c - y * s) * radius
                    val up = (x * s + y * c) * radius
                    Vec3(
                        px + (normal.x * side + binormal.x * up),
                        py + (normal.y * side + binormal.y * up),
                        pz + (normal.z * side + binormal.z * up),
                    )
                }
                val next = Ring(vertices, progress)
                ring?.let { if (moved) emit(it, next) }
                ring = next
                lastTangent = forward
            }
        }
    }

    companion object {
        private val UP = Vec3(0.0, 1.0, 0.0)
        private val RIGHT = Vec3(1.0, 0.0, 0.0)
        private val strip = ParticleTrailProfile(
            listOf(ParticleTrailProfile.Point(-1f, 0f), ParticleTrailProfile.Point(1f, 0f)), closed = false,
        )
        private val profiles = List(13) { sides ->
            if (sides < 3) null else ParticleTrailProfile(List(sides) { i ->
                val angle = 2.0 * Math.PI * i / sides
                ParticleTrailProfile.Point(cos(angle).toFloat(), sin(angle).toFloat())
            })
        }

        fun profile(sides: Int, style: ParticleTrailStyle): ParticleTrailProfile? =
            style.geometry.profile ?: profiles.getOrNull(sides) ?: strip.takeIf { style.geometry.twistDegrees != 0f }
    }
}
