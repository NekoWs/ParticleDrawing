package work.nekow.particledrawing.lighting

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer

internal fun VertexConsumer.lightVertex(pose: PoseStack.Pose, x: Float, y: Float, z: Float, color: Int) {
    vertex(pose.pose(), x, y, z).color(color).endVertex()
}
