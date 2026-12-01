package work.nekow.particledrawing.core.client

import com.mojang.renderpearl.api.pipeline.RenderPipeline
import net.minecraft.client.renderer.oit.OitPipelineSet
import net.minecraft.resources.Identifier

internal fun createAdditiveOitPipeline(base: RenderPipeline.Builder): OitPipelineSet =
    OitPipelineSet.builder(Identifier.fromNamespaceAndPath("particledrawing", "additive_particle"), base).build()
