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
        ParticleSceneMaterialField.DEPTH_FADE.validate(depthFade)
        ParticleSceneMaterialField.DISTORTION.validate(distortion)
        ParticleSceneMaterialField.DISPERSION.validate(dispersion)
        ParticleSceneMaterialField.REFRACTION_TINT.validate(refractionTint)
        ParticleSceneMaterialField.EMISSION.validate(emission)
    }

    val active: Boolean get() = depthFade > 0f || distortion > 0f || emission > 0f
    internal val extended: Boolean get() = dispersion > 0f || refractionTint > 0f || emission > 0f

    companion object {
        @JvmField val NONE = ParticleSceneMaterial()
    }
}

internal enum class ParticleSceneMaterialField(val key: String, val max: Int) {
    DEPTH_FADE("depth_fade", 16),
    DISTORTION("distortion", 32),
    DISPERSION("dispersion", 1),
    REFRACTION_TINT("refraction_tint", 1),
    EMISSION("emission", 8);

    fun validate(value: Float) {
        requireLocalized(value in 0f..max.toFloat()) { translation("error.visual.$key") }
    }
}
