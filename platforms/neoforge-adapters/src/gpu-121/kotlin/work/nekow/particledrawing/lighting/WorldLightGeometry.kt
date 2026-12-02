package work.nekow.particledrawing.lighting

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.RenderType
import net.neoforged.neoforge.client.event.RenderLevelStageEvent

internal fun renderWorldLightGeometry(event: RenderLevelStageEvent) {
    val camera = event.camera.position
    val beams = SpotlightBeams.collect(camera)
    val pools = LightPools.build(camera)
    if (beams.isEmpty() && pools == null) return
    val type = RenderType.lightning()
    val buffers = Minecraft.getInstance().renderBuffers().bufferSource()
    val pose = event.poseStack.last()
    val vertices = buffers.getBuffer(type)
    if (beams.isNotEmpty()) SpotlightBeams.draw(beams, pose, vertices)
    if (pools != null) LightPools.draw(pools, camera, pose, vertices)
    buffers.endBatch(type)
}
