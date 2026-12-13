package work.nekow.particledrawing.core.client

import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent

internal fun RegisterRenderPipelinesEvent.registerProceduralPipeline(pipeline: SceneRenderPipeline) {
    registerPipeline(pipeline)
}
