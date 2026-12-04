package work.nekow.particledrawing.render

import work.nekow.particledrawing.api.ParticleTrailProfile
import work.nekow.particledrawing.api.ParticleTrailStyle
import work.nekow.particledrawing.math.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 固定长度的刻级世界坐标历史。首点由渲染器按分数刻插值。 */
internal class RibbonHistory(private val ticks: Int, start: Vec3) {
    private val samples = arrayOfNulls<Vec3>(ticks + 1)
    private var newest = 0
    var size = 1
        private set

    init {
        samples[0] = start
    }

    fun record(position: Vec3) {
        val previous = sample(0)
        newest = (newest + 1) % samples.size
        samples[newest] = if (previous == position) previous else position
        size = minOf(size + 1, samples.size)
    }

    fun reset(position: Vec3) {
        samples.fill(null)
        newest = 0
        samples[0] = position
        size = 1
    }

    fun sample(age: Int): Vec3 = checkNotNull(samples[(newest - age + samples.size) % samples.size])

    fun hasPath(): Boolean = (1 until size).any { sample(it) != sample(0) }

    fun oldestFirst(): List<Vec3> = List(size) { sample(size - 1 - it) }

    fun restore(points: List<Vec3>) {
        require(points.size in 1..samples.size)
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

    private inline fun walk(head: Vec3, partialTick: Float, style: ParticleTrailStyle, visit: (Vec3, Vec3, Float, Boolean) -> Unit) {
        val limit = style.geometry.maxLength.toDouble()
        var length = 0.0
        if (style.byDistance) {
            var last = head
            for (i in 1 until size) {
                val point = sample(i)
                length += sqrt(last.distanceToSqr(point))
                if (limit > 0.0 && length >= limit) {
                    length = limit
                    break
                }
                last = point
            }
        }
        var travelled = 0.0
        var previous = head
        for (i in 0 until size) {
            var point = if (i == 0) head else sample(i)
            if (length > 0.0) {
                val distance = sqrt(previous.distanceToSqr(point))
                if (limit > 0.0 && travelled + distance > limit) {
                    point = previous.lerp(point, (limit - travelled) / distance)
                    travelled = limit
                } else {
                    travelled += distance
                }
            }
            val atLimit = limit > 0.0 && travelled >= limit
            val older = if (!atLimit && i + 1 < size) sample(i + 1) else point
            val tangent = normalized(
                previous.x - older.x, previous.y - older.y, previous.z - older.z,
            )
            val age = if (i == 0) 0f else i - 1f + partialTick
            val progress = if (length > 0.0) {
                (1.0 - travelled / length).toFloat().coerceIn(0f, 1f)
            } else (1f - age / ticks).coerceIn(0f, 1f)
            visit(point, tangent, progress, point != previous)
            if (atLimit) break
            previous = point
        }
    }

    /**
     * 相邻段共用一条边。切向量取两侧采样点，相机对准切向时用上一条边的方向。
     * 进度从尾端的 0 到头部的 1，同时供宽度、UV 和透明度使用。
     */
    fun forEachSegment(head: Vec3, camera: Vec3, width: Float, partialTick: Float,
                       style: ParticleTrailStyle = ParticleTrailStyle.DEFAULT, emit: (Edge, Edge) -> Unit) {
        if (size < 2 || width <= 0f) return
        var side = Vec3.ZERO
        var edge: Edge? = null
        walk(head, partialTick, style) { point, tangent, progress, moved ->
            val up = if (kotlin.math.abs(tangent.y) < 0.9) UP else RIGHT
            var nextSide = crossNormalized(
                tangent.x, tangent.y, tangent.z,
                camera.x - point.x, camera.y - point.y, camera.z - point.z,
            )
            if (nextSide == Vec3.ZERO) {
                nextSide = side
                if (nextSide == Vec3.ZERO) {
                    nextSide = crossNormalized(tangent.x, tangent.y, tangent.z, up.x, up.y, up.z)
                }
            }
            if (side.x * nextSide.x + side.y * nextSide.y + side.z * nextSide.z < 0.0) {
                nextSide = Vec3(-nextSide.x, -nextSide.y, -nextSide.z)
            }
            side = nextSide
            val radius = width.toDouble() * style.widthAt(progress)
            val ox = side.x * radius
            val oy = side.y * radius
            val oz = side.z * radius
            val next = Edge(
                Vec3(point.x + ox, point.y + oy, point.z + oz),
                Vec3(point.x - ox, point.y - oy, point.z - oz),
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
        walk(head, partialTick, style) { point, tangent, progress, moved ->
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
                    point.add(
                        normal.x * side + binormal.x * up,
                        normal.y * side + binormal.y * up,
                        normal.z * side + binormal.z * up,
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
