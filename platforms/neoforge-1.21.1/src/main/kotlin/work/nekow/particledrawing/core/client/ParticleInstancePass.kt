package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.perf.ParticlePerf
import work.nekow.particledrawing.platform.minecraftId
import net.minecraft.world.phys.Vec3
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack
import work.nekow.particledrawing.ParticleDrawing

internal object ParticleInstancePass {
    private val format = instanceFormat()
    private var shader: LegacyShaderProvider? = null
    private var boundShader: LegacyShader? = null
    private var frame = 0
    private data class Geometry(val vao: Int, val buffer: Int)
    private val buffers = GlInstanceBuffers()
    private val geometry = hashMapOf<ParticleModelRenderer.Model?, Geometry>()
    private val usedGeometry = hashSetOf<ParticleModelRenderer.Model?>()

    @JvmStatic fun registerShaders(register: LegacyShaderRegistrar) {
        shader = register.register(minecraftId(ParticleDrawing.MODID, "particle_instances"), format)
        boundShader = null
    }

    fun render(camera: Vec3, lightmap: LightTexture, frustum: Frustum, prepare: () -> Unit) {
        if (ShaderCompat.legacyPipelines()) return
        try {
            if (!ParticleInstanceDraws.hasDraws()) return
            val active = shader?.get() ?: return
            prepare()
            if (boundShader !== active) {
                val id = active.legacyId()
                glUniformBlockBinding(id, glGetUniformBlockIndex(id, "PDInstances"), 0)
                glUniformBlockBinding(id, glGetUniformBlockIndex(id, "PDFrame"), 1)
                boundShader = active
            }
            renderInstances(active, camera, lightmap, frustum)
        } finally {
            ParticleInstanceDraws.endFrame()
            buffers.endFrame()
            geometry.entries.removeIf { (model, mesh) ->
                if (model in usedGeometry) false else { release(mesh); true }
            }
            usedGeometry.clear()
        }
    }

    private fun renderInstances(active: LegacyShader, camera: Vec3, lightmap: LightTexture, frustum: Frustum) {
        val previousProgram = glGetInteger(GL_CURRENT_PROGRAM)
        val previousTexture = RenderSystem.getShaderTexture(0)
        val previousLightmap = RenderSystem.getShaderTexture(2)
        val previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING)
        val previousArray = glGetInteger(GL_ARRAY_BUFFER_BINDING)
        val previousUniform = glGetInteger(GL_UNIFORM_BUFFER_BINDING)
        val previousInstances = UniformBinding(0)
        val previousFrame = UniformBinding(1)
        val depth = glIsEnabled(GL_DEPTH_TEST)
        val writeDepth = glGetBoolean(GL_DEPTH_WRITEMASK)
        val blend = glIsEnabled(GL_BLEND)
        val cull = glIsEnabled(GL_CULL_FACE)
        val src = glGetInteger(GL_BLEND_SRC_RGB)
        val dst = glGetInteger(GL_BLEND_DST_RGB)
        val srcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA)
        val dstAlpha = glGetInteger(GL_BLEND_DST_ALPHA)
        try {
            if (frame == 0) frame = glGenBuffers()
            RenderSystem.enableDepthTest()
            RenderSystem.depthMask(false)
            RenderSystem.disableCull()
            RenderSystem.enableBlend()
            lightmap.turnOnLightLayer()
            val mc = Minecraft.getInstance()
            val view = RenderSystem.getModelViewMatrix()
            glBindBufferBase(GL_UNIFORM_BUFFER, 1, frame)
            MemoryStack.stackPush().use { stack ->
                val uniforms = stack.calloc(ParticleInstanceDraws.FRAME_BYTES)
                var texture: Identifier? = null
                var blendMode: ParticleInstanceDraws.Blend? = null
                var throughBlocks = false
                var previousFrameData: ParticleInstanceDraws.Frame? = null
                buffers.render(active, active.legacyId(), camera, view, frustum) { material, block, state, order, count ->
                    if (throughBlocks != material.throughBlocks) {
                        throughBlocks = material.throughBlocks
                        if (throughBlocks) RenderSystem.disableDepthTest() else RenderSystem.enableDepthTest()
                    }
                    if (texture != material.texture) {
                        buffers.useBase()
                        texture = material.texture
                        RenderSystem.setShaderTexture(0, material.texture)
                        active.setDefaultUniforms(VertexFormat.Mode.TRIANGLES, view, RenderSystem.getProjectionMatrix(), mc.window)
                        active.apply()
                    }
                    if (blendMode != material.blend) {
                        blendMode = material.blend
                        RenderSystem.depthMask(material.blend == ParticleInstanceDraws.Blend.OPAQUE)
                        if (material.blend == ParticleInstanceDraws.Blend.ADDITIVE) GlStateManager._blendFuncSeparate(GL_SRC_ALPHA, GL_ONE, GL_ONE, GL_ONE)
                        else RenderSystem.defaultBlendFunc()
                    }
                    if (order != null || state != previousFrameData) {
                        uniforms.clear()
                        state.write(uniforms, order, count)
                        glBindBuffer(GL_UNIFORM_BUFFER, frame)
                        glBufferData(GL_UNIFORM_BUFFER, uniforms, GL_STREAM_DRAW)
                        previousFrameData = if (order == null) state else null
                    }
                    val model = material.model
                    usedGeometry += model
                    val mesh = geometry.getOrPut(model) { createGeometry(model) }
                    GlStateManager._glBindVertexArray(mesh.vao)
                    buffers.bind(block, count)
                    val topology = if (model == null) GL_TRIANGLE_STRIP else GL_TRIANGLES
                    glDrawArraysInstanced(topology, 0, ParticleInstanceGeometry.count(model), count)
                    ParticlePerf.instanceDraw(count, texels = false)
                }
            }
        } finally {
            active.clear()
            GlStateManager._glUseProgram(previousProgram)
            RenderSystem.setShaderTexture(0, previousTexture)
            RenderSystem.setShaderTexture(2, previousLightmap)
            GlStateManager._glBindVertexArray(previousVao)
            GlStateManager._glBindBuffer(GL_ARRAY_BUFFER, previousArray)
            previousInstances.restore()
            previousFrame.restore()
            glBindBuffer(GL_UNIFORM_BUFFER, previousUniform)
            GlStateManager._blendFuncSeparate(src, dst, srcAlpha, dstAlpha)
            RenderSystem.depthMask(writeDepth)
            if (depth) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
            if (!blend) RenderSystem.disableBlend()
            if (cull) RenderSystem.enableCull()
        }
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

    private fun createGeometry(model: ParticleModelRenderer.Model?): Geometry {
        val mesh = Geometry(glGenVertexArrays(), glGenBuffers())
        GlStateManager._glBindVertexArray(mesh.vao)
        GlStateManager._glBindBuffer(GL_ARRAY_BUFFER, mesh.buffer)
        val stride = ParticleInstanceGeometry.STRIDE
        MemoryStack.stackPush().use { stack ->
            val data = stack.malloc(ParticleInstanceGeometry.count(model) * stride)
            ParticleInstanceGeometry.write(model, data)
            glBufferData(GL_ARRAY_BUFFER, data, GL_STATIC_DRAW)
        }
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0L)
        glVertexAttribPointer(1, 3, GL_FLOAT, false, stride, 12L)
        glVertexAttribPointer(2, 2, GL_FLOAT, false, stride, 24L)
        for (attribute in 0..2) glEnableVertexAttribArray(attribute)
        return mesh
    }

    private fun release(mesh: Geometry) {
        glDeleteVertexArrays(mesh.vao)
        glDeleteBuffers(mesh.buffer)
    }

    fun close() {
        ParticleInstanceDraws.close()
        buffers.close()
        for (mesh in geometry.values) release(mesh)
        geometry.clear()
        usedGeometry.clear()
        if (frame != 0) glDeleteBuffers(frame)
        frame = 0
    }
}
