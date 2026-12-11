package work.nekow.particledrawing.api

import work.nekow.particledrawing.math.Vec3
import java.util.PriorityQueue

/** Shared parameter refinement for curve emitters and composition draws. */
internal object AdaptiveCurveParameters {
    private const val INITIAL_SEGMENTS = 32
    private const val PROBE_FRACTION = 0.3819660112501051

    fun initial(limit: Int): ArrayList<Double> {
        val count = minOf(INITIAL_SEGMENTS + 1, limit)
        return ArrayList<Double>(count).apply {
            repeat(count) { add(it.toDouble() / (count - 1)) }
        }
    }

    private data class Interval(val lo: Double, val hi: Double, val midpoint: Double, val length: Double)

    fun refine(parameters: MutableList<Double>, limit: Int, maxGap: Double, point: (Double) -> Vec3): Boolean =
        refineByLength(parameters, limit, maxGap) { lo, hi -> estimateLength(lo, hi, point) }

    fun estimateLength(lo: Double, hi: Double, point: (Double) -> Vec3): Double {
        val width = hi - lo
        // Off-center probes catch oscillations that return to the same point at the ends and midpoint.
        val a = point(lo)
        val b = point(lo + width * PROBE_FRACTION)
        val c = point(lo + width * 0.5)
        val d = point(hi - width * PROBE_FRACTION)
        val e = point(hi)
        return a.distanceTo(b) + b.distanceTo(c) + c.distanceTo(d) + d.distanceTo(e)
    }

    fun refineByLength(
        parameters: MutableList<Double>, limit: Int, maxGap: Double, intervalLength: (Double, Double) -> Double,
    ): Boolean {
        val gaps = PriorityQueue(compareByDescending<Interval> { it.length }.thenBy { it.lo })
        fun enqueue(lo: Double, hi: Double) {
            val length = intervalLength(lo, hi)
            if (length > maxGap) gaps.add(Interval(lo, hi, lo + (hi - lo) * 0.5, length))
        }

        val sorted = parameters.sorted()
        for (index in 1 until sorted.size) enqueue(sorted[index - 1], sorted[index])
        var resolutionLimited = false
        while (gaps.isNotEmpty() && parameters.size < limit) {
            val gap = gaps.remove()
            if (gap.midpoint <= gap.lo || gap.midpoint >= gap.hi) {
                resolutionLimited = true
                continue
            }
            parameters += gap.midpoint
            enqueue(gap.lo, gap.midpoint)
            enqueue(gap.midpoint, gap.hi)
        }
        return resolutionLimited || gaps.isNotEmpty()
    }
}
