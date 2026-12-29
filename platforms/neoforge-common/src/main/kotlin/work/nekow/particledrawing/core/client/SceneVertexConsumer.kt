package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import work.nekow.particledrawing.api.ParticleSceneMaterial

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
