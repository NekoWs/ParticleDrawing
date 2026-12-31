package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3
import kotlin.math.min

/** 只在主线程更新。一个绑定只采集一次，分片和所有目标共享同一份只读样本。 */
internal class RegionTimeline(private val field: RegionField, private val space: RegionSpace) {
    private class Mark(
        val tick: Long, val shape: RegionGeometry, val velocity: Vec3, val direction: Vec3, val strength: Double,
    )

    private val marks = ArrayDeque<Mark>()
    private var tick = 0L
    private var last: RegionGeometry? = null
    private var stationary: RegionStep? = null

    fun reset() {
        marks.clear()
        last = null
        stationary = null
    }

    private fun envelope(fade: RegionFade, age: Double) = when (fade) {
        RegionFade.CONSTANT -> 1.0
        RegionFade.LINEAR -> 1.0 - age
        RegionFade.QUADRATIC -> (1.0 - age) * (1.0 - age)
    }

    fun advance(pose: RegionPose, elapsed: Long = 0): RegionStep? {
        val prev = last
        val same = prev?.pose == pose
        val next = if (same) prev else RegionGeometry(field.region, pose)
        last = next
        val history = field.history
        val steady = field.fade == RegionFade.CONSTANT
        if (same && history == null && steady) stationary?.let { return it }
        val gain = if (steady) 1.0 else envelope(field.fade, (elapsed.toDouble() / field.durationTicks).coerceAtMost(1.0))
        val distance = prev?.pose?.origin?.distanceTo(pose.origin) ?: 0.0
        val cut = distance > field.breakDistance
        if (cut) marks.clear()
        if (history == null) {
            val before = if (prev == null || cut) next else prev
            val step = RegionStep(field, space, arrayOf(RegionSlice(next, strength = gain)), before)
            stationary = if (before === next) step else null
            return step
        }
        tick++
        while (marks.isNotEmpty() && tick - marks.first().tick >= history.ticks) marks.removeFirst()
        if (prev != null && !cut && distance > history.minSpeed) {
            val direction = pose.origin.subtract(prev.pose.origin).scale(1.0 / distance)
            val speed = min(distance, history.maxSpeed)
            val velocity = direction.scale(speed)
            val mid = pose.copy(origin = pose.origin.lerp(prev.pose.origin, 0.5))
            marks.addLast(Mark(tick, RegionGeometry(field.region, mid), velocity,
                direction, min(1.0, speed / history.fullSpeed)))
        }
        if (marks.isEmpty()) return null
        // 最新段在前，等权时保持第一次命中。
        val samples = Array(marks.size) { i ->
            val mark = marks[marks.lastIndex - i]
            val age = (tick - mark.tick).toDouble() / history.ticks
            val strength = mark.strength * envelope(history.fade, age) * gain
            RegionSlice(mark.shape, mark.direction, mark.velocity, age, strength)
        }
        return RegionStep(field, space, samples, next)
    }
}

internal class RegionSlice(
    val shape: RegionGeometry,
    val direction: Vec3 = Vec3.ZERO,
    val velocity: Vec3 = Vec3.ZERO,
    val age: Double = 0.0,
    val strength: Double = 1.0,
)

internal class RegionStep(
    val field: RegionField,
    val space: RegionSpace,
    val samples: Array<RegionSlice>,
    previous: RegionGeometry,
) {
    val barrier = (field.action as? RegionAction.KeepOutside)?.let {
        RegionBarrier(previous, samples.single().shape, it)
    }
    val birthBarrier = if (barrier == null || previous === samples.single().shape) barrier
        else RegionBarrier(samples.single().shape, samples.single().shape, field.action as RegionAction.KeepOutside)
    val bounds = barrier?.bounds ?: RegionBounds(
        Vec3(samples.minOf { it.shape.bounds.min.x }, samples.minOf { it.shape.bounds.min.y },
            samples.minOf { it.shape.bounds.min.z }),
        Vec3(samples.maxOf { it.shape.bounds.max.x }, samples.maxOf { it.shape.bounds.max.y },
            samples.maxOf { it.shape.bounds.max.z }),
    )
    private val vector = when (val action = field.action) {
        is RegionAction.Acceleration -> action.vector
        is RegionAction.Advect -> action.vector
        is RegionAction.KeepOutside -> null
    }
    private val weight = when (val action = field.action) {
        is RegionAction.Acceleration -> action.weight
        is RegionAction.Advect -> action.weight
        is RegionAction.KeepOutside -> RegionWeight.FLAT
    }
    val transfer = (field.action as? RegionAction.Advect)?.transfer ?: 0.0

    fun vectorAt(x: Double, y: Double, z: Double, index: Long, probe: RegionProbe): Boolean {
        val dir = vector ?: return false
        val history = field.history
        val strongest = history == null || history.combine == RegionCombine.STRONGEST
        var sx = 0.0; var sy = 0.0; var sz = 0.0
        var best = 0.0
        for (slice in samples) {
            val shape = slice.shape
            if (!shape.sample(x, y, z, probe)) continue
            val gain = slice.strength * shape.weight(weight, probe, index)
            if (gain <= 0 || strongest && gain <= best) continue
            shape.evaluate(dir, probe, index, gain, slice.age, slice.direction, slice.velocity)
            if (strongest) {
                sx = probe.dx; sy = probe.dy; sz = probe.dz
            } else {
                sx += probe.dx; sy += probe.dy; sz += probe.dz
            }
            best = gain
        }
        if (best == 0.0) return false
        if (history?.combine == RegionCombine.CAPPED) {
            val d = sx * sx + sy * sy + sz * sz
            if (d > history.limit * history.limit) {
                val f = history.limit / kotlin.math.sqrt(d)
                sx *= f; sy *= f; sz *= f
            }
        }
        probe.dx = sx; probe.dy = sy; probe.dz = sz
        return true
    }
}
