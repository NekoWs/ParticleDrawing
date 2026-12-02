package work.nekow.particledrawing.core.client

import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack

/** Restores the driver state behind Minecraft's RenderSystem caches after drawing custom passes. */
internal class GlParticleState : AutoCloseable {
    private val framebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
    private val readFramebuffer = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
    private val program = glGetInteger(GL_CURRENT_PROGRAM)
    private val vao = glGetInteger(GL_VERTEX_ARRAY_BINDING)
    private val arrayBuffer = glGetInteger(GL_ARRAY_BUFFER_BINDING)
    private val unpackBuffer = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING)
    private val uniformBuffer = glGetInteger(GL_UNIFORM_BUFFER_BINDING)
    private val uniformBindings = Array(3, ::UniformBinding)
    private val activeTexture = glGetInteger(GL_ACTIVE_TEXTURE)
    private val samplerObjects = glParticleSamplerObjects()
    private val textureBindings = IntArray(TEXTURE_COUNT)
    private val samplers = IntArray(TEXTURE_COUNT)
    private val blend = glIsEnabled(GL_BLEND)
    private val depth = glIsEnabled(GL_DEPTH_TEST)
    private val cull = glIsEnabled(GL_CULL_FACE)
    private val scissor = glIsEnabled(GL_SCISSOR_TEST)
    private val stencil = glIsEnabled(GL_STENCIL_TEST)
    private val depthFunc = glGetInteger(GL_DEPTH_FUNC)
    private val writeDepth = glGetBoolean(GL_DEPTH_WRITEMASK)
    private val blendSrc = glGetInteger(GL_BLEND_SRC_RGB)
    private val blendDst = glGetInteger(GL_BLEND_DST_RGB)
    private val blendSrcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA)
    private val blendDstAlpha = glGetInteger(GL_BLEND_DST_ALPHA)
    private val blendEquation = glGetInteger(GL_BLEND_EQUATION_RGB)
    private val blendEquationAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA)
    private val viewport = IntArray(4)
    private val colorMask = BooleanArray(4)

    init {
        for (slot in 0 until TEXTURE_COUNT) {
            glActiveTexture(GL_TEXTURE0 + slot)
            textureBindings[slot] = glGetInteger(GL_TEXTURE_BINDING_2D)
            if (samplerObjects) samplers[slot] = glGetInteger(GL_SAMPLER_BINDING)
        }
        glActiveTexture(activeTexture)
        MemoryStack.stackPush().use { stack ->
            val ints = stack.mallocInt(4)
            glGetIntegerv(GL_VIEWPORT, ints)
            ints.get(viewport)
            val flags = stack.malloc(4)
            glGetBooleanv(GL_COLOR_WRITEMASK, flags)
            for (index in colorMask.indices) colorMask[index] = flags[index].toInt() != 0
        }
    }

    override fun close() {
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer)
        glBindFramebuffer(GL_READ_FRAMEBUFFER, readFramebuffer)
        glUseProgram(program)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, arrayBuffer)
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpackBuffer)
        uniformBindings.forEach(UniformBinding::restore)
        glBindBuffer(GL_UNIFORM_BUFFER, uniformBuffer)
        for (slot in 0 until TEXTURE_COUNT) {
            glActiveTexture(GL_TEXTURE0 + slot)
            glBindTexture(GL_TEXTURE_2D, textureBindings[slot])
            if (samplerObjects) glBindSampler(slot, samplers[slot])
        }
        glActiveTexture(activeTexture)
        setEnabled(GL_BLEND, blend)
        setEnabled(GL_DEPTH_TEST, depth)
        setEnabled(GL_CULL_FACE, cull)
        setEnabled(GL_SCISSOR_TEST, scissor)
        setEnabled(GL_STENCIL_TEST, stencil)
        glDepthFunc(depthFunc)
        glDepthMask(writeDepth)
        glBlendFuncSeparate(blendSrc, blendDst, blendSrcAlpha, blendDstAlpha)
        glBlendEquationSeparate(blendEquation, blendEquationAlpha)
        glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3])
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
    }

    private class UniformBinding(private val index: Int) {
        private val buffer = glGetIntegeri(GL_UNIFORM_BUFFER_BINDING, index)
        private val offset = glGetInteger64i(GL_UNIFORM_BUFFER_START, index)
        private val size = glGetInteger64i(GL_UNIFORM_BUFFER_SIZE, index)

        fun restore() {
            if (buffer != 0 && size > 0) glBindBufferRange(GL_UNIFORM_BUFFER, index, buffer, offset, size)
            else glBindBufferBase(GL_UNIFORM_BUFFER, index, buffer)
        }
    }

    private fun setEnabled(capability: Int, enabled: Boolean) {
        if (enabled) glEnable(capability) else glDisable(capability)
    }

    companion object {
        private const val TEXTURE_COUNT = 5
    }
}
