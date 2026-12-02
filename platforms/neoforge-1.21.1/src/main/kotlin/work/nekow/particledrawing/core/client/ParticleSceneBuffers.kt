package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.platform.GlStateManager
import org.joml.Matrix4f
import org.lwjgl.opengl.GL30

/** 场景的只读副本可在写回主缓冲时绑定为纹理。 */
internal class ParticleSceneBuffers : AutoCloseable {
    private var snapshot: TextureTarget? = null

    fun capture(source: LegacyParticleTarget) {
        val current = snapshot
        val target = if (current != null && current.width == source.width && current.height == source.height) current else {
            current?.destroyBuffers()
            legacyTextureTarget(source.width, source.height, true).also { snapshot = it }
        }
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, source.frameBufferId)
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.frameBufferId)
        GlStateManager._glBlitFrameBuffer(
            0, 0, source.width, source.height, 0, 0, target.width, target.height,
            GL30.GL_COLOR_BUFFER_BIT or GL30.GL_DEPTH_BUFFER_BIT, GL30.GL_NEAREST,
        )
        source.bindWrite(false)
    }

    fun bind(shader: LegacyShader) {
        val target = requireNotNull(snapshot)
        shader.bindLegacySampler("SceneDepth", target.depthTextureId)
        shader.bindLegacySampler("SceneColor", target.colorTextureId)
    }

    override fun close() {
        snapshot?.destroyBuffers()
        snapshot = null
    }
}

internal class LegacyParticleTarget(private val main: RenderTarget) {
    private var merged: GlDistantDepth.Attachment? = null
    val width: Int get() = main.width
    val height: Int get() = main.height
    val frameBufferId: Int get() = merged?.framebufferId ?: main.frameBufferId
    val depthTextureId: Int get() = merged?.textureId ?: main.depthTextureId

    fun mergeDistantDepth(merger: GlDistantDepth, projection: Matrix4f) {
        val distant = DistantTerrainDepth.current() ?: return
        merged = merger.merge(main.colorTextureId, main.depthTextureId, width, height, projection, false, distant)
        if (merged != null) bindWrite(false)
    }

    fun bindWrite(viewport: Boolean) {
        if (merged == null) {
            main.bindWrite(viewport)
        } else {
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, frameBufferId)
            if (viewport) GlStateManager._viewport(0, 0, width, height)
        }
    }
}
