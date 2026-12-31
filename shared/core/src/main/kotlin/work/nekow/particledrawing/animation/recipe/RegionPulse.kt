package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.api.*

/** 所有来源共享编译后的几何。首刻前的作用只在第一次尝试成功时执行。 */
internal class RegionPulse(private val space: RegionSpace, val predicate: String?, kick: RegionKick) {
    private val velocity = RegionVelocity(kick)

    fun apply(runtime: RecipeRuntime, selected: LongArray? = predicate?.let(runtime::regionIndices)): Int =
        runtime.applyRegion(velocity, space == RegionSpace.WORLD, selected)
}

/** 旧协议可以无损表示的局部组合继续使用原来的载荷与字段顺序。 */
@Suppress("DEPRECATION")
internal fun RegionKick.segmentOrNull(space: RegionSpace, predicate: String?): RecipeSegmentImpulse? {
    val cylinder = region as? ParticleRegion.Cylinder ?: return null
    if (space != RegionSpace.LOCAL || predicate != null || pose != RegionPose.IDENTITY ||
        weight.kind != RegionWeight.Kind.SMOOTH || weight.jitter != 0.0 || !cylinder.start.bounded(1e6) || !cylinder.end.bounded(1e6)) return null
    var axis: RegionVector.Term? = null
    var radial: RegionVector.Term? = null
    for (term in vector.terms) {
        if (term.amount != term.end) return null
        when (term.kind) {
            RegionVector.Kind.AXIS -> {
                if (axis != null || term.jitter != 0.0 && term.seed != 39 ||
                    term.amount < 0 || term.amount + term.jitter > 128.0) return null
                axis = term
            }
            RegionVector.Kind.OFFSET -> {
                if (radial != null || term.amount !in 0.0..16.0 || term.jitter != 0.0) return null
                radial = term
            }
            else -> return null
        }
    }
    return RecipeSegmentImpulse(cylinder.start, cylinder.end, cylinder.radius, weight.inner,
        axis?.amount ?: 0.0, axis?.jitter ?: 0.0, radial?.amount ?: 0.0)
}
