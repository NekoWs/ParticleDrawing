package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer

internal fun VertexConsumer.particleVertex(
    x: Float, y: Float, z: Float, u: Float, v: Float, color: Int, light: Int,
) {
    addVertex(x, y, z).setUv(u, v).setColor(color).setLight(light)
}

internal fun VertexConsumer.particleVertex(
    x: Float, y: Float, z: Float, u: Float, v: Float, r: Float, g: Float, b: Float, a: Float, light: Int,
) {
    addVertex(x, y, z).setUv(u, v).setColor(r, g, b, a).setLight(light)
}
