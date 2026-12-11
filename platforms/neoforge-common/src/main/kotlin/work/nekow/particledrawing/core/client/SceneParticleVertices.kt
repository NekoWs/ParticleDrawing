package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import work.nekow.particledrawing.api.ParticleSceneMaterial
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 两个短整型顶点属性跨 OpenGL 和 Vulkan 共用。旧材质沿用 1/256 精度。 */
internal class SceneParticleVertices(
    private val consumer: VertexConsumer, material: ParticleSceneMaterial,
    private val order: SceneParticleOrder? = null, private val draw: Int = 0,
) : VertexConsumer by consumer {
    private var corners = 0
    private var depth = 0.0
    private val packed = packSceneMaterial(material)
    internal val instances get() = consumer as? SceneQuadReceiver

    override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer {
        if (order != null) {
            depth += order.depth(x, y, z)
            if (++corners == 4) {
                order.addQuad(draw, depth * 0.25)
                corners = 0
                depth = 0.0
            }
        }
        return consumer.addVertex(x, y, z).setUv1(packed.toShort().toInt(), (packed shr 16).toShort().toInt())
    }
}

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

    fun centerline(section: IntArray, start: Int)
}
