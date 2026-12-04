package work.nekow.particledrawing.api

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import kotlin.math.hypot

/** 有序截面顶点，坐标以当前拖尾半宽为单位。闭合截面会连接最后一个顶点与第一个顶点。 */
class ParticleTrailProfile @JvmOverloads constructor(points: List<Point>, val closed: Boolean = true) {
    data class Point(val x: Float, val y: Float)

    val points: List<Point> = java.util.List.copyOf(points)
    internal val edges = if (closed) this.points.size else this.points.size - 1
    internal val radius: Float
    internal val textureV: FloatArray

    init {
        val min = if (closed) 3 else 2
        requireLocalized(this.points.size in min..MAX_POINTS) {
            translation("error.visual.trail_profile_count", min, MAX_POINTS)
        }
        requireLocalized(this.points.all { it.x in -MAX_COORDINATE..MAX_COORDINATE && it.y in -MAX_COORDINATE..MAX_COORDINATE }) {
            translation("error.visual.trail_profile_coordinate", MAX_COORDINATE.toInt())
        }
        radius = this.points.maxOf { hypot(it.x, it.y) }
        textureV = FloatArray(edges + 1)
        for (i in 0 until edges) {
            val a = this.points[i]
            val b = this.points[(i + 1) % this.points.size]
            requireLocalized(a.x != b.x || a.y != b.y) { translation("error.visual.trail_profile_edge") }
            textureV[i + 1] = textureV[i] + hypot(b.x - a.x, b.y - a.y)
        }
        val perimeter = textureV.last()
        for (i in 1..edges) textureV[i] /= perimeter
    }

    override fun equals(other: Any?): Boolean = other is ParticleTrailProfile && closed == other.closed && points == other.points
    override fun hashCode(): Int = 31 * points.hashCode() + closed.hashCode()

    companion object {
        const val MAX_POINTS = 16
        const val MAX_COORDINATE = 4f
    }
}

/** 截面可覆盖规则管面。扭转角从头部的零度累计到尾端，长度上限以格为单位。 */
data class ParticleTrailGeometry @JvmOverloads constructor(
    val profile: ParticleTrailProfile? = null,
    val twistDegrees: Float = 0f,
    val maxLength: Float = 0f,
    val hideHead: Boolean = false,
) {
    init {
        requireLocalized(twistDegrees in -MAX_TWIST_DEGREES..MAX_TWIST_DEGREES) {
            translation("error.visual.trail_twist", MAX_TWIST_DEGREES.toInt())
        }
        requireLocalized(maxLength.isFinite() && maxLength >= 0f) { translation("error.visual.trail_length") }
    }

    companion object {
        @JvmField val DEFAULT = ParticleTrailGeometry()
        const val MAX_TWIST_DEGREES = 3600f
    }
}
