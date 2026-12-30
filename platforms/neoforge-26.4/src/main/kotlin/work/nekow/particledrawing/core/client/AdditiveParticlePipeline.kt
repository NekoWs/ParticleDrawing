package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.oit.OitStage
import net.minecraft.client.renderer.pipeline.RenderPipelines
import net.minecraft.client.renderer.pipeline.variant.ParticleRenderPipelineVariant
import net.minecraft.resources.Identifier

private val additiveVariant = ParticleRenderPipelineVariant(
    "particledrawing_additive", ColorTargetState(BlendFunction.LIGHTNING),
    DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false), true, false,
)

internal val ADDITIVE_PARTICLE by lazy { RenderPipelines.particle(RenderPipelines.ParticleParameters(additiveVariant, null)) }

internal val additiveOit = OitStage.entries.associateWith { stage ->
    val snippet = when (stage) {
        OitStage.DEPTH_BOUNDS -> RenderPipelines.OIT_DEPTH_BOUNDS_SNIPPET
        OitStage.TRANSMITTANCE -> RenderPipelines.OIT_TRANSMITTANCE_SNIPPET
        OitStage.ACCUMULATE -> RenderPipelines.OIT_ACCUMULATE_SNIPPET
    }
    val builder = RenderPipeline.builder(snippet)
        .withLocation(Identifier.fromNamespaceAndPath("particledrawing", "additive_particle_" + stage.name.lowercase()))
        .withVertexShader("core/particle")
        .withFragmentShader("core/particle")
        .withShaderDefine("OIT_ADDITIVE")
        .withBindGroupLayout(BindGroupLayouts.PROJECTION)
        .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
        .withBindGroupLayout(BindGroupLayouts.FOG)
        .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
        .withVertexBinding(0, DefaultVertexFormat.PARTICLE)
        .withPrimitiveTopology(PrimitiveTopology.QUADS)
        .withCull(false)
    if (stage == OitStage.ACCUMULATE) builder.withBindGroupLayout(BindGroupLayouts.SAMPLER2)
    builder.build()
}

fun particleLayer(texture: Identifier, translucent: Boolean, additive: Boolean): SingleQuadParticle.Layer {
    val base = if (translucent) SingleQuadParticle.Layer.TRANSLUCENT else SingleQuadParticle.Layer.OPAQUE
    if (!additive) return SingleQuadParticle.Layer(translucent, texture, base.pipelineProvider())
    return SingleQuadParticle.Layer(true, texture) { stage ->
        if (stage == null) ADDITIVE_PARTICLE
        else additiveOit.getValue(stage)
    }
}

internal val spotlightRenderType get() = net.minecraft.client.renderer.rendertype.RenderTypes.lightning()
internal val spotlightScenePipelines: SpotlightPipelines? get() = null
