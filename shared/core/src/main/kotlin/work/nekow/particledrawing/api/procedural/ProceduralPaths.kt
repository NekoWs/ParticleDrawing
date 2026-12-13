package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.api.AdaptiveCurveParameters
import work.nekow.particledrawing.math.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Curve in its original parameter domain [0, 1]. */
fun interface Path3 {
    fun at(u: Double): Vec3
}

/** Number of samples or ribbon sections used, and whether a resolution or output limit was hit. */
data class PathSampling(val count: Int, val limited: Boolean)

/** The two edges of a ribbon at a normalized arc-length position. */
data class RibbonSection(val progress: Double, val center: Vec3, val left: Vec3, val right: Vec3, val argb: Int)

/** Reusable cumulative arc-length table. Widths and gaps use the same coordinate space as the path. */
class ProceduralPath private constructor(
    private val points: List<Vec3>,
    private val distances: DoubleArray,
    val closed: Boolean,
    val resolutionLimited: Boolean,
    private val preserveCorners: Boolean,
) {
    val length: Double get() = distances.last()
    internal val nodeCount: Int get() = points.size

    private data class Frame(val tangent: Vec3, val side: Vec3)
    private val frames by lazy {
        var previous: Frame? = null
        points.indices.map { index ->
            val incoming = when {
                index > 0 -> direction(points[index - 1], points[index])
                closed -> direction(points[points.lastIndex - 1], points[0])
                else -> null
            }
            val outgoing = when {
                index < points.lastIndex -> direction(points[index], points[index + 1])
                closed -> direction(points[0], points[1])
                else -> null
            }
            val tangent = when {
                incoming == null -> checkNotNull(outgoing)
                outgoing == null -> incoming
                else -> unit(incoming.add(outgoing)) ?: outgoing
            }
            Frame(tangent, previous?.let { transport(it, tangent) } ?: perpendicular(tangent)).also { previous = it }
        }
    }

    /** Transforms the baked points and recomputes arc length in the target coordinate space. */
    fun transformed(position: (Vec3) -> Vec3): ProceduralPath {
        val source = if (closed && points.size > 1 && points.first() == points.last()) {
            points.subList(0, points.lastIndex)
        } else {
            points
        }
        return create(source.map(position), closed, resolutionLimited, preserveCorners)
    }

    /** Position at normalized arc length, including the closing point at 1 on a closed path. */
    fun at(progress: Double): Vec3 {
        validateProgress(progress)
        if (progress == 0.0) return points.first()
        val distance = progress * length
        val knot = distances.binarySearch(distance)
        return if (knot >= 0) points[knot] else positionBetween(-knot - 2, distance)
    }

    /**
     * Emits points at evenly spaced distances up to the reveal boundary. A completed closed path
     * emits its first point once. Reducing [limit] increases spacing while preserving the reveal
     * endpoint when at least two samples fit.
     */
    fun sample(
        spacing: Double,
        limit: Int,
        reveal: Double = 1.0,
        emit: (progress: Double, point: Vec3) -> Unit,
    ): PathSampling {
        validateSampling(spacing, limit, reveal)
        if (length == 0.0) {
            emit(0.0, points.first())
            return PathSampling(1, resolutionLimited)
        }
        val wraps = closed && reveal == 1.0
        val requested = sampleCount(spacing, reveal, wraps)
        val count = minOf(requested, limit.toDouble()).toInt()
        repeat(count) { index ->
            val progress = if (count == 1) 0.0 else reveal * index / (if (wraps) count else count - 1)
            emit(progress, at(progress))
        }
        return PathSampling(count, resolutionLimited || requested > limit)
    }

    /**
     * Emits adjacent pairs of cross-sections in winding order. Width is full width, and twist is
     * in radians about the transported tangent. Use periodic width and twist on closed paths.
     * The final segment of a completed loop reuses its initial section.
     */
    fun ribbon(
        maxGap: Double,
        limit: Int,
        reveal: Double = 1.0,
        width: (progress: Double) -> Double,
        twistRad: (progress: Double) -> Double = { 0.0 },
        color: (progress: Double) -> Int,
        emit: (start: RibbonSection, end: RibbonSection) -> Unit,
    ): PathSampling {
        validateSampling(maxGap, limit, reveal)
        if (length == 0.0 || reveal == 0.0) return PathSampling(0, resolutionLimited)

        val wraps = closed && reveal == 1.0
        val minimum = if (wraps) 3 else 2
        if (limit < minimum) return PathSampling(0, true)

        val corners = if (preserveCorners) cornerProgresses(maxGap, limit, reveal, wraps, minimum) else null
        val requested = maxOf(minimum.toDouble(), sampleCount(maxGap, reveal, wraps))
        val count = corners?.size ?: minOf(requested, limit.toDouble()).toInt()
        val first = section(0.0, width, twistRad, color)
        var previous = first
        for (index in 1 until count) {
            val progress = corners?.get(index) ?: (reveal * index / (if (wraps) count else count - 1))
            val next = section(progress, width, twistRad, color)
            emit(previous, next)
            previous = next
        }
        if (wraps) emit(previous, first)
        return PathSampling(count, resolutionLimited || requested > limit || (preserveCorners && corners == null))
    }

    private fun sampleCount(spacing: Double, reveal: Double, wraps: Boolean): Double {
        val intervals = ceil(length * reveal / spacing).coerceAtLeast(if (wraps) 1.0 else 0.0)
        return intervals + if (wraps) 0.0 else 1.0
    }

    private fun cornerProgresses(gap: Double, limit: Int, reveal: Double, wraps: Boolean, minimum: Int): List<Double>? {
        val end = reveal * length
        val result = ArrayList<Double>()
        result.add(0.0)
        for (index in 1 until distances.size) {
            val start = distances[index - 1]
            val stop = minOf(distances[index], end)
            val sections = ceil((stop - start) / gap).coerceAtLeast(1.0)
            val omitEnd = wraps && index == points.lastIndex
            if (sections - (if (omitEnd) 1 else 0) > limit - result.size) return null
            val segments = sections.toInt()
            for (i in 1..(if (omitEnd) segments - 1 else segments)) {
                result.add(if (stop == end && i == segments) reveal else (start + (stop - start) * i / segments) / length)
            }
            if (stop == end) break
        }
        return if (result.size >= minimum) result else null
    }

    private fun section(
        progress: Double,
        width: (Double) -> Double,
        twistRad: (Double) -> Double,
        color: (Double) -> Int,
    ): RibbonSection {
        val distance = progress * length
        val knot = distances.binarySearch(distance)
        val frame: Frame
        val center: Vec3
        if (knot >= 0) {
            center = points[knot]
            frame = frames[knot]
        } else {
            val start = -knot - 2
            center = positionBetween(start, distance)
            val fraction = (distance - distances[start]) / (distances[start + 1] - distances[start])
            frame = interpolate(frames[start], frames[start + 1], fraction)
        }
        val widthValue = width(progress)
        val twist = twistRad(progress)
        require(widthValue.isFinite() && widthValue >= 0.0) { "Ribbon width must be finite and non-negative" }
        require(twist.isFinite()) { "Ribbon twist must be finite" }
        val side = rotate(rotate(frame.side, frame.tangent, loopCorrection * progress), frame.tangent, twist)
        val extent = side.scale(widthValue * 0.5)
        return RibbonSection(progress, center, checked(center.add(extent)), checked(center.subtract(extent)), color(progress))
    }

    private val loopCorrection by lazy {
        if (!closed) 0.0 else {
            val initial = frames.first()
            val end = frames.last().side
            atan2(initial.tangent.dot(end.cross(initial.side)), end.dot(initial.side))
        }
    }

    private fun positionBetween(start: Int, distance: Double): Vec3 =
        points[start].lerp(points[start + 1], (distance - distances[start]) / (distances[start + 1] - distances[start]))

    companion object {
        const val MAX_PATH_POINTS = 16_384

        @JvmStatic @JvmOverloads
        fun polyline(points: List<Vec3>, closed: Boolean = false): ProceduralPath =
            create(points, closed, resolutionLimited = false, preserveCorners = true)

        @JvmStatic @JvmOverloads
        fun cubicBezier(
            a: Vec3, b: Vec3, c: Vec3, d: Vec3,
            maxGap: Double = 0.25,
            limit: Int = 4_096,
            closed: Boolean = false,
        ): ProceduralPath = curve(Path3 { u ->
            val middle = b.lerp(c, u)
            a.lerp(b, u).lerp(middle, u).lerp(middle.lerp(c.lerp(d, u), u), u)
        }, maxGap, limit, closed)

        /** Builds an approximate arc-length table with bounded adaptive refinement. */
        @JvmStatic @JvmOverloads
        fun curve(
            path: Path3,
            maxGap: Double = 0.25,
            limit: Int = 4_096,
            closed: Boolean = false,
        ): ProceduralPath {
            validateSampling(maxGap, limit, 1.0)
            require(limit >= 2) { "Curve table requires at least two points" }
            val parameters = AdaptiveCurveParameters.initial(limit)
            val positions = HashMap<Double, Vec3>()
            fun point(u: Double): Vec3 = positions.getOrPut(u) { checked(path.at(u)) }
            val limited = AdaptiveCurveParameters.refine(parameters, limit, maxGap, ::point)
            return create(parameters.sorted().map(::point), closed, limited, preserveCorners = false)
        }

        private fun create(source: List<Vec3>, closed: Boolean, resolutionLimited: Boolean, preserveCorners: Boolean): ProceduralPath {
            require(source.size in 1..MAX_PATH_POINTS) { "Invalid path point count" }
            val points = ArrayList<Vec3>(source.size + 1)
            val distances = DoubleArray(source.size + 1)
            fun add(position: Vec3) {
                val previous = points.lastOrNull()
                if (previous != null) {
                    val total = distances[points.lastIndex] + magnitude(position.subtract(previous))
                    require(total.isFinite()) { "Path length must be finite" }
                    if (total == distances[points.lastIndex]) return
                    distances[points.size] = total
                }
                points += position
            }
            source.forEach { add(checked(it)) }
            if (closed) add(points.first())
            return ProceduralPath(points, distances.copyOf(points.size), closed, resolutionLimited, preserveCorners)
        }

        private fun validateSampling(gap: Double, limit: Int, progress: Double) {
            require(gap.isFinite() && gap > 0.0) { "Path spacing must be finite and positive" }
            require(limit in 1..MAX_PATH_POINTS) { "Invalid path sample limit" }
            validateProgress(progress)
        }

        private fun validateProgress(progress: Double) {
            require(progress in 0.0..1.0) { "Path progress must be in [0, 1]" }
        }

        private fun checked(value: Vec3): Vec3 {
            require(value.x.isFinite() && value.y.isFinite() && value.z.isFinite()) { "Path position must be finite" }
            return value
        }

        private fun magnitude(vec: Vec3): Double = hypot(hypot(vec.x, vec.y), vec.z)
        private fun unit(vec: Vec3): Vec3? {
            val size = magnitude(vec)
            if (size == 0.0) return null
            return Vec3(vec.x / size, vec.y / size, vec.z / size)
        }

        private fun direction(a: Vec3, b: Vec3): Vec3 = checkNotNull(unit(b.subtract(a)))

        private fun perpendicular(tangent: Vec3): Vec3 {
            val axis = if (abs(tangent.y) < 0.9) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0)
            return checkNotNull(unit(axis.cross(tangent)))
        }

        private fun transport(from: Frame, tangent: Vec3): Vec3 {
            val axis = from.tangent.cross(tangent)
            val sine = magnitude(axis)
            // At a reversal retain the old side, which is perpendicular to both tangents.
            if (sine <= 1.0e-10) return from.side
            return rotate(from.side, checkNotNull(unit(axis)), atan2(sine, from.tangent.dot(tangent)))
        }

        private fun interpolate(start: Frame, end: Frame, fraction: Double): Frame {
            val axis = start.tangent.cross(end.tangent)
            val sine = magnitude(axis)
            val cosine = start.tangent.dot(end.tangent)
            if (sine <= 1.0e-10 && cosine > 0.0) return start
            val rotationAxis = if (sine <= 1.0e-10) start.side else checkNotNull(unit(axis))
            val angle = atan2(sine, cosine) * fraction
            return Frame(rotate(start.tangent, rotationAxis, angle), rotate(start.side, rotationAxis, angle))
        }

        private fun rotate(vector: Vec3, axis: Vec3, angle: Double): Vec3 {
            val cosine = cos(angle)
            return vector.scale(cosine).add(axis.cross(vector).scale(sin(angle)))
                .add(axis.scale(axis.dot(vector) * (1.0 - cosine)))
        }
    }
}
