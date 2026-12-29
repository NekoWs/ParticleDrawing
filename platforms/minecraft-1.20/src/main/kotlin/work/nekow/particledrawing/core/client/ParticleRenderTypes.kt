package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.Tesselator
import net.minecraft.client.particle.ParticleRenderType
import net.minecraft.client.renderer.texture.TextureManager
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.config.ParticleDrawingConfig
import java.util.concurrent.ConcurrentHashMap

/** 同一贴图、透明阶段和混合方式共用一次顶点提交。 */
private val renderTypes = ConcurrentHashMap<String, ParticleRenderType>()

/**
 * 取（或建立）与贴图和混合方式对应的分组。
 *
 * 加法混合用 `(SRC_ALPHA, ONE)`：粒子着色器输出直通 alpha（texture × vertexColor，无预乘），
 * 而预乘的 `(ONE, ONE)` 会让 alpha=0.3 的粒子以满亮度相加，与编辑器预览不一致。
 */
fun particleRenderType(texture: Identifier, translucent: Boolean, additive: Boolean): ParticleRenderType {
    val key = texture.toString() + '/' + (if (additive) "add" else if (translucent) "trans" else "opaque")
    return renderTypes.computeIfAbsent(key) { PdParticleRenderType(texture, translucent, additive) }
}

fun isParticleDrawingRenderType(type: ParticleRenderType): Boolean = type is PdParticleRenderType

fun isTranslucentParticleDrawingRenderType(type: ParticleRenderType): Boolean =
    type is PdParticleRenderType && type.isTranslucent()

// NeoForge queries this method itself; Fabric uses the same value for its render order.
private interface LegacyParticleRenderPhase {
    fun isTranslucent(): Boolean
}

private class PdParticleRenderType(
    private val texture: Identifier,
    private val translucent: Boolean,
    private val additive: Boolean,
) : ParticleRenderType, LegacyParticleRenderPhase {

    private var customAdditive = false

    override fun isTranslucent(): Boolean = translucent

    override fun begin(vertices: BufferBuilder, textureManager: TextureManager) {
        val sheet = if (translucent) ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT else ParticleRenderType.PARTICLE_SHEET_OPAQUE
        sheet.begin(vertices, textureManager)
        RenderSystem.setShaderTexture(0, texture)
        customAdditive = additive && ParticleDrawingConfig.CLIENT.customAdditivePipeline.get() && !ShaderCompat.legacyPipelines()
        if (customAdditive) {
            RenderSystem.enableBlend()
            RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE)
            RenderSystem.depthMask(false)
        } else if (translucent) {
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            RenderSystem.depthMask(false)
        } else {
            RenderSystem.disableBlend()
            RenderSystem.depthMask(true)
        }
    }

    override fun end(tesselator: Tesselator) {
        try {
            if (customAdditive) endAdditiveBatch(tesselator) else tesselator.end()
        } finally {
            RenderSystem.depthMask(true)
            RenderSystem.defaultBlendFunc()
        }
    }

    override fun toString(): String = "particledrawing:$texture"
}
