package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3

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

    fun asKick() = RegionKick(
        ParticleRegion.Cylinder(start, end, outer),
        RegionVector.axis(speed, jitter) + RegionVector.perpendicularOffset(radial),
        RegionWeight.smooth(inner),
    )

    internal val empty get() = start.subtract(end).length() == 0.0

    internal fun apply(particles: List<RecipeRuntime.Particle>) {
        RegionVelocity(asKick()).apply(particles)
    }
}
