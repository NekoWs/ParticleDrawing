package work.nekow.particledrawing.core.client

import com.mojang.renderpearl.api.pipeline.RenderPipeline
import net.minecraft.client.renderer.oit.OitPipelineSet
import net.minecraft.resources.Identifier

internal fun createAdditiveOitPipeline(base: RenderPipeline.Builder): OitPipelineSet =
    OitPipelineSet.builder("additive_particle", base)
        .withDepthBoundsModifier { it.withLocation(stageId("depth_bounds")) }
        .withTransmittanceModifier { it.withLocation(stageId("transmittance")) }
        .withAccumulateModifier { it.withLocation(stageId("accumulate")) }
        .build()

private fun stageId(stage: String): Identifier =
    Identifier.fromNamespaceAndPath("particledrawing", "pipeline/oit_${stage}_additive_particle")
