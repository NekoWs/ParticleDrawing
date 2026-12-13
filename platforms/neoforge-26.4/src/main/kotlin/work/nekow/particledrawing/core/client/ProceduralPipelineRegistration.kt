package work.nekow.particledrawing.core.client

import net.minecraft.client.renderer.RenderPassLayouts
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent

internal fun RegisterRenderPipelinesEvent.registerProceduralPipeline(pipeline: SceneRenderPipeline) {
    registerStaticPipeline(pipeline, RenderPassLayouts.COLOR_DEPTH)
}
