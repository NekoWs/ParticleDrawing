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

    internal fun apply(particles: List<RecipeRuntime.Particle>) {
        if (length == 0.0) return
        val random = RandState(0)
        for (particle in particles) {
            if (!particle.alive) continue
            val dx = particle.x - start.x
            val dy = particle.y - start.y
            val dz = particle.z - start.z
            val distanceAlong = dx * heading.x + dy * heading.y + dz * heading.z
            if (distanceAlong < 0.0 || distanceAlong >= length) continue
            val px = dx - heading.x * distanceAlong
            val py = dy - heading.y * distanceAlong
            val pz = dz - heading.z * distanceAlong
            val distance2 = px * px + py * py + pz * pz
            if (distance2 >= radius2) continue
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
}
