package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.perf.ParticlePerf
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil

internal class GlParticleInstances : AutoCloseable {
    private data class Geometry(val vao: Int, val buffer: Int)
    private val buffers = GlInstanceBuffers()
    private val frameBuffer = glGenBuffers()
    private val geometry = hashMapOf<ParticleModelRenderer.Model?, Geometry>()
    private val usedGeometry = hashSetOf<ParticleModelRenderer.Model?>()

    fun resetShader() = buffers.resetShader()

    fun render(frame: GlParticleFrame, program: GlParticleProgram) {
        glBindBufferBase(GL_UNIFORM_BUFFER, 1, frameBuffer)
        val textures = Minecraft.getInstance().textureManager

        MemoryStack.stackPush().use { stack ->
            val uniforms = stack.calloc(ParticleInstanceDraws.FRAME_BYTES)
            var texture: Identifier? = null
            var previousBlend: ParticleInstanceDraws.Blend? = null
            var throughBlocks = false
            var previousFrame: ParticleInstanceDraws.Frame? = null
            buffers.render(program, program.id, frame.camera, frame.view, frame.frustum) { material, block, state, order, count ->
                if (throughBlocks != material.throughBlocks) {
                    throughBlocks = material.throughBlocks
                    if (throughBlocks) glDisable(GL_DEPTH_TEST) else glEnable(GL_DEPTH_TEST)
                }
                if (texture != material.texture) {
                    texture = material.texture
                    val textureId = checkNotNull(textures.getTexture(material.texture).texture.glTextureIdOrNull())
                    bindGlParticleTexture(0, textureId)
                }
                if (previousBlend != material.blend) {
                    previousBlend = material.blend
                    glDepthMask(material.blend == ParticleInstanceDraws.Blend.OPAQUE)
                    if (material.blend == ParticleInstanceDraws.Blend.ADDITIVE) additiveBlend() else alphaBlend()
                }
                if (order != null || previousFrame != state) {
                    uniforms.clear()
                    state.write(uniforms, order, count)
                    glBindBuffer(GL_UNIFORM_BUFFER, frameBuffer)
                    glBufferData(GL_UNIFORM_BUFFER, uniforms, GL_STREAM_DRAW)
                    previousFrame = state.takeIf { order == null }
                }
                buffers.bind(block, count)
                val model = material.model
                usedGeometry += model
                glBindVertexArray(geometry.getOrPut(model) { createGeometry(model) }.vao)
                val mode = if (model == null) GL_TRIANGLE_STRIP else GL_TRIANGLES
                glDrawArraysInstanced(mode, 0, ParticleInstanceGeometry.count(model), count)
                ParticlePerf.instanceDraw(count, texels = false)
            }
            if (throughBlocks) glEnable(GL_DEPTH_TEST)
        }
    }

    fun endFrame() {
        buffers.endFrame()
        geometry.entries.removeIf { (model, value) ->
            if (model in usedGeometry) false else { release(value); true }
        }
        usedGeometry.clear()
    }

    private fun createGeometry(model: ParticleModelRenderer.Model?): Geometry {
        val value = Geometry(glGenVertexArrays(), glGenBuffers())
        glBindVertexArray(value.vao)
        glBindBuffer(GL_ARRAY_BUFFER, value.buffer)
        val stride = ParticleInstanceGeometry.STRIDE
        val data = MemoryUtil.memAlloc(ParticleInstanceGeometry.count(model) * stride)
        try {
            ParticleInstanceGeometry.write(model, data)
            glBufferData(GL_ARRAY_BUFFER, data, GL_STATIC_DRAW)
        } finally {
            MemoryUtil.memFree(data)
        }
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0L)
        glVertexAttribPointer(1, 3, GL_FLOAT, false, stride, 12L)
        glVertexAttribPointer(2, 2, GL_FLOAT, false, stride, 24L)
        for (attribute in 0..2) glEnableVertexAttribArray(attribute)
        return value
    }

    private fun release(value: Geometry) {
        glDeleteVertexArrays(value.vao)
        glDeleteBuffers(value.buffer)
    }

    override fun close() {
        buffers.close()
        geometry.values.forEach(::release)
        glDeleteBuffers(frameBuffer)
    }
}
