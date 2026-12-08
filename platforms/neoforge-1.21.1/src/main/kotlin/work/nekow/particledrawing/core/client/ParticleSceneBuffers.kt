package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.platform.GlStateManager
import org.joml.Matrix4f
import org.lwjgl.opengl.GL30

/** 场景的只读副本可在写回主缓冲时绑定为纹理。 */
internal class ParticleSceneBuffers : AutoCloseable {
    private var snapshot: TextureTarget? = null

    fun capture(source: LegacyParticleTarget, copyColor: Boolean, copyDepth: Boolean) {
        val current = snapshot
        val target = if (current != null && current.width == source.width && current.height == source.height) current else {
            current?.destroyBuffers()
            legacyTextureTarget(source.width, source.height, true).also { snapshot = it }
        }
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, source.frameBufferId)
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.frameBufferId)
        GlStateManager._glBlitFrameBuffer(
            0, 0, source.width, source.height, 0, 0, target.width, target.height,
            (if (copyColor) GL30.GL_COLOR_BUFFER_BIT else 0) or (if (copyDepth) GL30.GL_DEPTH_BUFFER_BIT else 0), GL30.GL_NEAREST,
        )
        source.bindWrite(false)
    }

    fun bind(shader: LegacyShader, fallback: Int, sampleColor: Boolean, sampleDepth: Boolean) {
        shader.bindLegacySampler("SceneDepth", if (sampleDepth) requireNotNull(snapshot).depthTextureId else fallback)
        shader.bindLegacySampler("SceneColor", if (sampleColor) requireNotNull(snapshot).colorTextureId else fallback)
    }

    override fun close() {
        snapshot?.destroyBuffers()
        snapshot = null
    }
}

internal class LegacyParticleTarget(
    private val main: RenderTarget,
    private val color: Int = main.colorTextureId,
    private val framebuffer: GlParticleFramebuffer? = null,
) {
    private var preparedDepth: GlSceneDepth.Attachment? = null
    val width: Int get() = main.width
    val height: Int get() = main.height
    val frameBufferId: Int get() = preparedDepth?.framebufferId ?: framebuffer?.id ?: main.frameBufferId
    val depthTextureId: Int get() = preparedDepth?.textureId ?: main.depthTextureId

    fun prepareDepth(sceneDepth: GlSceneDepth, projection: Matrix4f) {
        preparedDepth = sceneDepth.prepare(
            color, main.depthTextureId, width, height,
            projection, false, DistantTerrainDepth.current(),
        )
    }

    fun bindWrite(viewport: Boolean) {
        if (preparedDepth == null && framebuffer == null) {
            main.bindWrite(viewport)
            return
        }
        if (preparedDepth != null) {
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, frameBufferId)
        } else {
            checkNotNull(framebuffer).bind(GL30.GL_FRAMEBUFFER, color, depthTextureId)
        }
        if (viewport) GlStateManager._viewport(0, 0, width, height)
    }
}
