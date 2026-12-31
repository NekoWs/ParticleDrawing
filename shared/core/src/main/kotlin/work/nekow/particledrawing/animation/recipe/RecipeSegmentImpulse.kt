package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3

/** 兼容旧的局部半开柱速度增量。新代码用 RegionKick 与 SourceRegion.once。 */
@Deprecated(
    "Use RegionKick(ParticleRegion.cylinder(start, end, outer), RegionVector.axis(speed, jitter) + " +
        "RegionVector.perpendicularOffset(radial), RegionWeight.smooth(inner)) with select().local().once(...).",
    level = DeprecationLevel.WARNING,
)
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

    @Transient @Volatile private var cached: RegionKick? = null

    fun asKick(): RegionKick = cached ?: RegionKick(
        ParticleRegion.Cylinder(start, end, outer),
        RegionVector.axis(speed, jitter) + RegionVector.perpendicularOffset(radial),
        RegionWeight.smooth(inner),
    ).also { cached = it }

    internal val empty get() = asKick().velocity().geometry.empty

    internal fun apply(particles: List<RecipeRuntime.Particle>) {
        asKick().velocity().apply(particles)
    }
}

/** 命令解析沿用旧构造器的参数范围、异常类型和本地化错误。 */
@Suppress("DEPRECATION")
internal fun segmentKick(
    start: Vec3, end: Vec3, outer: Double, inner: Double, speed: Double, jitter: Double, radial: Double,
) = RecipeSegmentImpulse(start, end, outer, inner, speed, jitter, radial).asKick()
