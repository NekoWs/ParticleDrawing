package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.RandState
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3
import kotlin.math.sqrt

/** One-shot velocity change along a finite segment in the recipe's local coordinates. */
data class RecipeSegmentImpulse(
    val start: Vec3, val end: Vec3,
    val outer: Double, val inner: Double, val speed: Double, val jitter: Double, val radial: Double,
) {
    init {
        requireLocalized(listOf(start.x, start.y, start.z, end.x, end.y, end.z).all { it in -1_000_000.0..1_000_000.0 } &&
            outer > inner && outer <= 128.0 && inner >= 0.0 &&
            speed >= 0.0 && jitter >= 0.0 && speed + jitter <= 128.0 && radial in 0.0..16.0) {
            translation("error.recipe.impulse_range")
        }
    }

    private val segment = end.subtract(start)
    private val length = segment.length()
    private val heading = if (length > 0.0) segment.scale(1.0 / length) else Vec3.ZERO
    private val radius2 = outer * outer
    internal val empty get() = length == 0.0

    internal fun apply(particles: List<RecipeRuntime.Particle>) {
        if (empty) return
        val random = RandState(0)
        for (particle in particles) {
            if (particle.alive) applyTo(particle, random)
        }
    }

    internal fun applyTo(p: RecipeRuntime.Particle, random: RandState) =
        applyAt(p.x, p.y, p.z, random) { p }

    // 命中点的轴向投影在 [0, length) 内。用相同的减法顺序保守排除整行/列，精确边界仍由 applyAt 判定。
    internal fun mayHitX(x: Double) = mayHit(x - start.x, heading.x)
    internal fun mayHitY(y: Double) = mayHit(y - start.y, heading.y)
    internal fun mayHitZ(z: Double) = mayHit(z - start.z, heading.z)

    private fun mayHit(delta: Double, direction: Double): Boolean {
        val span = direction * length
        return !(delta - maxOf(0.0, span) > outer || delta - minOf(0.0, span) < -outer)
    }

    /** 先用当前局部坐标判断，确实命中时才取出独立运动状态。 */
    internal inline fun applyAt(
        x: Double, y: Double, z: Double, random: RandState, hit: () -> RecipeRuntime.Particle,
    ) {
        val dx = x - start.x
        val dy = y - start.y
        val dz = z - start.z
        val distanceAlong = dx * heading.x + dy * heading.y + dz * heading.z
        if (distanceAlong < 0.0 || distanceAlong >= length) return
        val px = dx - heading.x * distanceAlong
        val py = dy - heading.y * distanceAlong
        val pz = dz - heading.z * distanceAlong
        val distance2 = px * px + py * py + pz * pz
        if (distance2 >= radius2) return
        val particle = hit()
        val t = ((sqrt(distance2) - inner) / (outer - inner)).coerceIn(0.0, 1.0)
        val strength = 1.0 - t * t * (3.0 - 2.0 * t)
        random.a = (particle.index + 39).toInt()
        val along = (speed + jitter * random.next()) * strength
        val outward = radial * strength
        val r = particle.regs
        r[Reg.VX] += heading.x * along + px * outward
        r[Reg.VY] += heading.y * along + py * outward
        r[Reg.VZ] += heading.z * along + pz * outward
    }
}
