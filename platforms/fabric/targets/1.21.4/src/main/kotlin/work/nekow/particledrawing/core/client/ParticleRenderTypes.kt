package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.particle.ParticleRenderType
import net.minecraft.client.renderer.RenderStateShard
import net.minecraft.client.renderer.RenderType
import net.minecraft.resources.Identifier
import net.minecraft.util.TriState
import work.nekow.particledrawing.config.ParticleDrawingConfig
import java.util.concurrent.ConcurrentHashMap

private val renderTypes = ConcurrentHashMap<String, ParticleRenderType>()
private val additiveTransparency = RenderStateShard.TransparencyStateShard("particledrawing_additive", {
    RenderSystem.enableBlend()
    if (ParticleDrawingConfig.CLIENT.customAdditivePipeline.get() && !ShaderCompat.legacyPipelines()) {
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE)
    } else {
        RenderSystem.defaultBlendFunc()
    }
}, {
    RenderSystem.defaultBlendFunc()
    RenderSystem.disableBlend()
})

fun particleRenderType(texture: Identifier, translucent: Boolean, additive: Boolean): ParticleRenderType {
    val key = "particledrawing:$texture/" + (if (additive) "add" else if (translucent) "trans" else "opaque")
    return renderTypes.computeIfAbsent(key) {
        val transparency = when {
            additive -> additiveTransparency
            translucent -> RenderStateShard.TRANSLUCENT_TRANSPARENCY
            else -> RenderStateShard.NO_TRANSPARENCY
        }
        val state = RenderType.CompositeState.builder()
            .setShaderState(RenderStateShard.PARTICLE_SHADER)
            .setTextureState(RenderStateShard.TextureStateShard(texture, TriState.FALSE, false))
            .setCullState(RenderStateShard.NO_CULL)
            .setLightmapState(RenderStateShard.LIGHTMAP)
            .setTransparencyState(transparency)
            .setWriteMaskState(if (translucent) RenderStateShard.COLOR_WRITE else RenderStateShard.COLOR_DEPTH_WRITE)
            .createCompositeState(false)
        val type: RenderType = RenderType.create(key, DefaultVertexFormat.PARTICLE, VertexFormat.Mode.QUADS, 1536, false, translucent, state)
        ParticleRenderType(key, type)
    }
}

fun isParticleDrawingRenderType(type: ParticleRenderType): Boolean = type.name().startsWith("particledrawing:")

fun isTranslucentParticleDrawingRenderType(type: ParticleRenderType): Boolean = type.renderType()?.sortOnUpload() == true
