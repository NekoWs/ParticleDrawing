package work.nekow.particledrawing.api

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** AUTO 跟随客户端和光影环境，NATIVE 交给光影包，CUSTOM 使用 PD 自带泛光。 */
enum class ParticleBloomMode(val key: String) {
    AUTO("auto"), NATIVE("native"), CUSTOM("custom");

    internal companion object {
        val keys = entries.map { it.key }
        fun fromKey(value: String): ParticleBloomMode? = entries.firstOrNull { it.key == value }
    }
}

/** 场景折射、深度淡出和发光。默认不启用任何效果。 */
data class ParticleSceneMaterial(
    val depthFade: Float = 0f,
    val distortion: Float = 0f,
    /** 折射偏移在红、绿、蓝三通道间的相对差值。 */
    val dispersion: Float = 0f,
    /** 按粒子 RGB 染色的比例。Alpha 仍控制覆盖率。 */
    val refractionTint: Float = 0f,
    /** PD 浮点泛光强度。设为零时不切换渲染方式。 */
    val emission: Float = 0f,
    val bloom: ParticleBloomMode,
) {
    // 保留原有的 Java 重载和 Kotlin 默认参数入口。
    @JvmOverloads
    constructor(
        depthFade: Float = 0f, distortion: Float = 0f, dispersion: Float = 0f, refractionTint: Float = 0f,
        emission: Float = 0f,
    ) : this(depthFade, distortion, dispersion, refractionTint, emission, ParticleBloomMode.AUTO)

    @JvmName("copy")
    internal fun copyLegacy(
        depthFade: Float = this.depthFade, distortion: Float = this.distortion, dispersion: Float = this.dispersion,
        refractionTint: Float = this.refractionTint, emission: Float = this.emission,
    ) = ParticleSceneMaterial(depthFade, distortion, dispersion, refractionTint, emission, bloom)

    init {
        ParticleSceneMaterialField.DEPTH_FADE.validate(depthFade)
        ParticleSceneMaterialField.DISTORTION.validate(distortion)
        ParticleSceneMaterialField.DISPERSION.validate(dispersion)
        ParticleSceneMaterialField.REFRACTION_TINT.validate(refractionTint)
        ParticleSceneMaterialField.EMISSION.validate(emission)
    }

    val active: Boolean get() = depthFade > 0f || distortion > 0f || emission > 0f
    internal val extended: Boolean get() = dispersion > 0f || refractionTint > 0f || emission > 0f

    // 原生泛光只去掉 emission。光影切换时复用深度和折射参数。
    internal val nonEmissive: ParticleSceneMaterial? =
        if (emission > 0f && (depthFade > 0f || distortion > 0f)) copy(emission = 0f, bloom = ParticleBloomMode.AUTO)
        else null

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
