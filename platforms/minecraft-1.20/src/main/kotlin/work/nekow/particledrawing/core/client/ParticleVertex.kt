package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer

internal fun VertexConsumer.particleVertex(
    x: Float, y: Float, z: Float, u: Float, v: Float, color: Int, light: Int,
) {
    vertex(x.toDouble(), y.toDouble(), z.toDouble()).uv(u, v).color(color).uv2(light)
    if (this is SceneParticleVertices) finish(x, y, z)
    endVertex()
}

internal fun VertexConsumer.particleVertex(
    x: Float, y: Float, z: Float, u: Float, v: Float, r: Float, g: Float, b: Float, a: Float, light: Int,
) {
    vertex(x.toDouble(), y.toDouble(), z.toDouble()).uv(u, v).color(r, g, b, a).uv2(light)
    if (this is SceneParticleVertices) finish(x, y, z)
    endVertex()
}
