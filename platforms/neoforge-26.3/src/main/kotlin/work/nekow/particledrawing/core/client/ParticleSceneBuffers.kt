package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.blaze3d.systems.RenderSystem

/** 场景的只读副本可在写回主缓冲时绑定为纹理。 */
internal class ParticleSceneBuffers : AutoCloseable {
    private var snapshot: TextureTarget? = null

    fun capture(source: RenderTarget, color: SceneGpuTexture, depth: SceneGpuTexture, copyColor: Boolean, copyDepth: Boolean) {
        val current = snapshot
        val target = if (current != null && current.width == source.width && current.height == source.height &&
            current.colorTexture?.format == color.format && current.depthTexture?.format == depth.format
        ) current else {
            current?.destroyBuffers()
            TextureTarget("Particle scene", source.width, source.height, color.format, depth.format).also { snapshot = it }
        }
        val encoder = RenderSystem.getDevice().createCommandEncoder()
        if (copyColor) encoder.copyTextureToTexture(
            color, requireNotNull(target.colorTexture), 0, 0, 0, 0, 0, source.width, source.height,
        )
        if (copyDepth) encoder.copyTextureToTexture(
            depth, requireNotNull(target.depthTexture), 0, 0, 0, 0, 0, source.width, source.height,
        )
    }

    fun bind(pass: RenderPass, fallback: SceneTextureView, sampleColor: Boolean, sampleDepth: Boolean) {
        val depth = if (sampleDepth) requireNotNull(snapshot?.depthTextureView) else fallback
        val color = if (sampleColor) requireNotNull(snapshot?.colorTextureView) else fallback
        val samplers = RenderSystem.getSamplerCache()
        pass.setUniform("SceneDepth", depth, samplers.getClampToEdge(FilterMode.NEAREST))
        pass.setUniform("SceneColor", color, samplers.getClampToEdge(FilterMode.LINEAR))
    }

    override fun close() {
        snapshot?.destroyBuffers()
        snapshot = null
    }
}
