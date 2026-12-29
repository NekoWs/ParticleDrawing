package work.nekow.particledrawing.lighting

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.RenderType
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import net.minecraftforge.client.event.RenderLevelStageEvent
import work.nekow.particledrawing.ParticleDrawing

/** 光影包生效时提交地面光照网格；1.20 走 RenderLevelStageEvent + RenderType。 */
@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
object LightPoolRenderer {
    @JvmStatic
    @SubscribeEvent
    fun render(event: RenderLevelStageEvent) {
        if (event.stage != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return
        val camera = event.camera.position
        val mesh = LightPools.build(camera) ?: return
        val type = RenderType.lightning()
        val buffers = Minecraft.getInstance().renderBuffers().bufferSource()
        LightPools.draw(mesh, camera, event.poseStack.particlePose(), buffers.getBuffer(type))
        buffers.endBatch(type)
    }
}
