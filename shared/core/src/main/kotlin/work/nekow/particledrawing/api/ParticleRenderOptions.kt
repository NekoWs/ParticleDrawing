package work.nekow.particledrawing.api

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId

/** 依赖粒子运动或附近表面的外观设置。 */
data class ParticleRenderOptions(
    val alignVelocity: Boolean = false,
    val stretch: Double = 0.6,
    val softFade: Double = 0.0,
    val trailTicks: Int = 0,
    val trailSides: Int = 0,
    val trailStyle: ParticleTrailStyle = ParticleTrailStyle.DEFAULT,
    val sceneMaterial: ParticleSceneMaterial = ParticleSceneMaterial.NONE,
    val model: ResourceId? = null,
    val velocityAxis: VelocityStretch.Axis,
) {
    // 保留已有 Java 重载和 Kotlin 构造器、copy 的默认参数入口。
    @JvmOverloads
    constructor(
        alignVelocity: Boolean = false, stretch: Double = 0.6, softFade: Double = 0.0,
        trailTicks: Int = 0, trailSides: Int = 0, trailStyle: ParticleTrailStyle = ParticleTrailStyle.DEFAULT,
        sceneMaterial: ParticleSceneMaterial = ParticleSceneMaterial.NONE, model: ResourceId? = null,
    ) : this(alignVelocity, stretch, softFade, trailTicks, trailSides, trailStyle, sceneMaterial, model, VelocityStretch.Axis.X)

    @JvmName("copy")
    internal fun copyLegacy(
        alignVelocity: Boolean = this.alignVelocity, stretch: Double = this.stretch, softFade: Double = this.softFade,
        trailTicks: Int = this.trailTicks, trailSides: Int = this.trailSides, trailStyle: ParticleTrailStyle = this.trailStyle,
        sceneMaterial: ParticleSceneMaterial = this.sceneMaterial, model: ResourceId? = this.model,
    ) = ParticleRenderOptions(alignVelocity, stretch, softFade, trailTicks, trailSides, trailStyle, sceneMaterial, model, velocityAxis)

    val active: Boolean get() = alignVelocity || softFade > 0.0 || trailTicks > 0
    val trailLingerMs: Int get() = if (trailTicks > 0) trailStyle.lingerTicks * 50 else 0

    init {
        validateStretch(stretch)
        validateSoftFade(softFade)
        validateTrail(trailTicks)
        validateTrailSides(trailSides)
        requireLocalized(model == null || model.toString().length <= ParticleVisual.MAX_MODEL_ID) {
            translation("error.mesh.model_id", ParticleVisual.MAX_MODEL_ID)
        }
    }

    companion object {
        @JvmField val DEFAULT = ParticleRenderOptions()

        internal fun validateStretch(value: Double) {
            requireLocalized(value in 0.0..VelocityStretch.MAX_STRETCH) {
                translation("error.visual.stretch", VelocityStretch.MAX_STRETCH.toInt())
            }
        }

        internal fun validateSoftFade(value: Double) {
            requireLocalized(value in 0.0..SoftFade.MAX_DISTANCE) {
                translation("error.visual.soft_fade", SoftFade.MAX_DISTANCE.toInt())
            }
        }

        internal fun validateTrailSides(value: Int) {
            requireLocalized(value == 0 || value in 3..12) { translation("error.visual.trail_sides") }
        }

        internal fun validateTrail(value: Int) {
            requireLocalized(value in 0..ParticleVisual.MAX_TRAIL_TICKS) {
                translation("error.visual.trail_ticks", ParticleVisual.MAX_TRAIL_TICKS)
            }
        }
    }
}
