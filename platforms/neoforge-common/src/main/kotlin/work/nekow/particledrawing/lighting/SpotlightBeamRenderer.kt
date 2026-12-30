package work.nekow.particledrawing.lighting

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.client.SceneParticlePass
import work.nekow.particledrawing.core.client.ShaderCompat
import work.nekow.particledrawing.core.client.spotlightRenderType
import work.nekow.particledrawing.core.client.spotlightScenePipelines

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
object SpotlightBeamRenderer {
    @JvmStatic
    @SubscribeEvent
    fun submit(event: SubmitCustomGeometryEvent) {
        if (ShaderCompat.renderingShadowPass()) return
        val pipelines = if (ShaderCompat.postShaderParticles()) spotlightScenePipelines else null
        val beams = SpotlightBeams.collect(event.levelRenderState.cameraRenderState.pos, pipelines != null)
        if (beams.isEmpty()) return
        if (pipelines != null) {
            SceneParticlePass.queueSpotlights(beams, pipelines)
            return
        }
        event.submitNodeCollector.submitCustomGeometry(event.poseStack, spotlightRenderType) { pose, vertices ->
            SpotlightBeams.draw(beams, pose, vertices)
        }
    }
}
