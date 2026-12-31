package work.nekow.particledrawing.api

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 一次选择的来源固定。调用时重新检查存活、世界和整组选路。 */
class SourceSelection internal constructor(private val endpoint: RegionEndpoint) {
    fun world() = SourceRegion(endpoint, RegionSpace.WORLD, null)
    fun local() = SourceRegion(endpoint, RegionSpace.LOCAL, null)
}

/** where 冻结绑定时已存在的成员。未筛选的持续作用会包括后续出生的成员。 */
class SourceRegion internal constructor(
    private val endpoint: RegionEndpoint, val space: RegionSpace, private val predicate: String?,
) {
    fun where(predicate: String): SourceRegion {
        requireLocalized(predicate.isNotBlank() && predicate.length <= ParticleRecipe.MAX_EXPRESSION) {
            translation("error.region.predicate", ParticleRecipe.MAX_EXPRESSION)
        }
        return SourceRegion(endpoint, space, predicate)
    }

    fun support(): RegionSupport = endpoint.support(null, predicate)
    fun support(field: RegionField): RegionSupport = endpoint.support(field, predicate)
    fun once(kick: RegionKick): RegionStats = endpoint.once(space, predicate, kick)

    @JvmOverloads
    fun once(region: ParticleRegion, vector: RegionVector, weight: RegionWeight = RegionWeight.FLAT) =
        once(RegionKick(region, vector, weight))

    @JvmOverloads
    fun bind(field: RegionField, pose: RegionPose = RegionPose.IDENTITY): RegionBinding =
        endpoint.bind(space, predicate, field, pose, null)

    fun bind(field: RegionField, tracker: RegionTracker): RegionBinding =
        endpoint.bind(space, predicate, field, RegionPose.IDENTITY, tracker)
}

internal interface RegionEndpoint {
    fun support(field: RegionField?, predicate: String?): RegionSupport
    fun once(space: RegionSpace, predicate: String?, kick: RegionKick): RegionStats
    fun bind(
        space: RegionSpace, predicate: String?, field: RegionField, pose: RegionPose, tracker: RegionTracker?,
    ): RegionBinding
}
