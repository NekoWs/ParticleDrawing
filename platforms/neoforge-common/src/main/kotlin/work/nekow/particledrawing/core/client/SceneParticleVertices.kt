package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.api.ParticleSceneMaterial
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 两个短整型顶点属性跨 OpenGL 和 Vulkan 共用。旧材质沿用 1/256 精度。 */
internal fun packSceneMaterial(material: ParticleSceneMaterial): Int = if (!material.extended) {
    (material.distortion * 256f).roundToInt().shl(16) or (material.depthFade * 256f).roundToInt()
} else {
    val fade = encodePositive(material.depthFade, 255f / 16f)
    val distortion = encodePositive(material.distortion, 255f / 32f)
    val dispersion = (material.dispersion * 31f).roundToInt()
    val tint = (material.refractionTint * 31f).roundToInt()
    val emission = encodePositive(sqrt(material.emission / 8f), 31f)
    Int.MIN_VALUE or emission.shl(26) or tint.shl(21) or dispersion.shl(16) or distortion.shl(8) or fade
}

private fun encodePositive(value: Float, scale: Float): Int =
    if (value == 0f) 0 else (value * scale).roundToInt().coerceAtLeast(1)

internal interface SceneQuadReceiver {
    fun sprite(
        x: Float, y: Float, z: Float, qx: Float, qy: Float, qz: Float, qw: Float,
        width: Float, height: Float, u0: Float, u1: Float, v0: Float, v1: Float, color: Int, light: Int,
    )

    fun ribbon(section: IntArray, start: Int)
}
