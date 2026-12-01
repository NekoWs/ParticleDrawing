package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.BlendFunction
import com.mojang.blaze3d.pipeline.RenderPipeline
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

val ADDITIVE_PARTICLE: RenderPipeline = RenderPipeline.builder(RenderPipelines.PARTICLE_SNIPPET)
    .withLocation(Identifier.fromNamespaceAndPath("particledrawing", "additive_particle"))
    .withBlend(BlendFunction.LIGHTNING)
    .withDepthWrite(false)
    .build()

fun particleLayer(texture: Identifier, translucent: Boolean, additive: Boolean): SingleQuadParticle.Layer {
    val pipeline = when {
        additive -> ADDITIVE_PARTICLE
        translucent -> RenderPipelines.TRANSLUCENT_PARTICLE
        else -> RenderPipelines.OPAQUE_PARTICLE
    }
    return SingleQuadParticle.Layer(translucent || additive, texture, pipeline)
}
