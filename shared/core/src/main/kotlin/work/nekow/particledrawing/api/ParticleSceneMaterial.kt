package work.nekow.particledrawing.api

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 读取本帧场景的粒子外观。场景折射、深度淡出和独立发光。所有设置默认为零。 */
data class ParticleSceneMaterial @JvmOverloads constructor(
    val depthFade: Float = 0f,
    val distortion: Float = 0f,
    /** 折射偏移在红、绿、蓝三通道间的相对差值。 */
    val dispersion: Float = 0f,
    /** 按粒子 RGB 染色的比例。Alpha 仍控制覆盖率。 */
    val refractionTint: Float = 0f,
    /** 写入浮点泛光缓冲的强度。 */
    val emission: Float = 0f,
) {
    init {
        requireLocalized(depthFade in 0f..16f) { translation("error.visual.depth_fade") }
        requireLocalized(distortion in 0f..32f) { translation("error.visual.distortion") }
        requireLocalized(dispersion in 0f..1f) { translation("error.visual.dispersion") }
        requireLocalized(refractionTint in 0f..1f) { translation("error.visual.refraction_tint") }
        requireLocalized(emission in 0f..8f) { translation("error.visual.emission") }
    }

    val active: Boolean get() = depthFade > 0f || distortion > 0f || emission > 0f
    internal val extended: Boolean get() = dispersion > 0f || refractionTint > 0f || emission > 0f

    companion object {
        @JvmField val NONE = ParticleSceneMaterial()
    }
}
