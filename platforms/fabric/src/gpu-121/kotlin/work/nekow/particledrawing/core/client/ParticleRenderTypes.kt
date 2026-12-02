package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.BlendFunction
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.platform.DestFactor
import com.mojang.blaze3d.platform.SourceFactor
import net.minecraft.client.particle.ParticleRenderType
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.RenderStateShard
import net.minecraft.client.renderer.RenderType
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.config.ParticleDrawingConfig
import java.util.concurrent.ConcurrentHashMap

private data class ParticleLayer(val texture: Identifier, val translucent: Boolean, val additive: Boolean)

private const val TYPE_NAME = "particledrawing_particles"
private val renderTypes = ConcurrentHashMap<ParticleLayer, ParticleRenderType>()
private val additivePipeline = RenderPipeline.builder(RenderPipelines.PARTICLE_SNIPPET)
    .withLocation(Identifier.fromNamespaceAndPath("particledrawing", "pipeline/additive_particle"))
    .withDepthWrite(false)
    .withBlend(BlendFunction(SourceFactor.SRC_ALPHA, DestFactor.ONE, SourceFactor.ONE, DestFactor.ONE))
    .build()

fun particleRenderType(texture: Identifier, translucent: Boolean, additive: Boolean): ParticleRenderType {
    val customAdditive = additive && ParticleDrawingConfig.CLIENT.customAdditivePipeline.get() && !ShaderCompat.legacyPipelines()
    val layer = ParticleLayer(texture, translucent, customAdditive)
    return renderTypes.computeIfAbsent(layer) { key ->
        val pipeline = when {
            key.additive -> additivePipeline
            key.translucent -> RenderPipelines.TRANSLUCENT_PARTICLE
            else -> RenderPipelines.OPAQUE_PARTICLE
        }
        val state = RenderType.CompositeState.builder()
            .setTextureState(particleTextureState(key.texture))
            .setLightmapState(RenderStateShard.LIGHTMAP)
            .setOutputState(RenderStateShard.PARTICLES_TARGET)
            .createCompositeState(false)
        val renderType: RenderType = RenderType.create(TYPE_NAME, 1536, false, key.translucent, pipeline, state)
        ParticleRenderType(TYPE_NAME, renderType)
    }
}

fun isParticleDrawingRenderType(type: ParticleRenderType): Boolean = type.name() == TYPE_NAME

fun isTranslucentParticleDrawingRenderType(type: ParticleRenderType): Boolean = type.renderType()?.sortOnUpload() == true
