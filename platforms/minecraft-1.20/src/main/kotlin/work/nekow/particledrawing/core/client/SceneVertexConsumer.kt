package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import work.nekow.particledrawing.api.ParticleSceneMaterial

/** 旧 BufferBuilder 必须按顶点格式顺序写属性，材质 UV1 在光照 UV2 之后提交。 */
internal class SceneParticleVertices(
    private val consumer: VertexConsumer, material: ParticleSceneMaterial,
    private val order: SceneParticleOrder? = null, private val draw: Int = 0,
) : VertexConsumer by consumer {
    private var corners = 0
    private var depth = 0.0
    private val packed = packSceneMaterial(material)
    internal val instances get() = consumer as? SceneQuadReceiver

    fun finish(x: Float, y: Float, z: Float) {
        if (order != null) {
            depth += order.depth(x, y, z)
            if (++corners == 4) {
                order.addQuad(draw, depth * 0.25)
                corners = 0
                depth = 0.0
            }
        }
        consumer.overlayCoords(packed)
    }
}
