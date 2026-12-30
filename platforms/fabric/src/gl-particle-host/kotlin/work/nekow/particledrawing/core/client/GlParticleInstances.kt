package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.perf.ParticlePerf
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil

internal class GlParticleInstances : AutoCloseable {
    private data class Geometry(val vao: Int, val buffer: Int)
    private data class Arena(val buffer: Int, var revision: Long = Long.MIN_VALUE)

    private val frameBuffer = glGenBuffers()
    private val resident = hashMapOf<ParticleInstanceDraws.Block, Int>()
    private val used = hashSetOf<ParticleInstanceDraws.Block>()
    private val arenas = hashMapOf<ParticleInstanceDraws.CpuPages, Arena>()
    private val usedArenas = hashSetOf<ParticleInstanceDraws.CpuPages>()
    private val geometry = hashMapOf<ParticleModelRenderer.Model?, Geometry>()
    private val usedGeometry = hashSetOf<ParticleModelRenderer.Model?>()

    fun render(frame: GlParticleFrame) {
        val alignment = glGetInteger(GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT)
        val blockSize = ParticleInstanceDraws.BLOCK_BYTES
        val stride = (blockSize + alignment - 1) / alignment * alignment
        glBindBufferBase(GL_UNIFORM_BUFFER, 1, frameBuffer)
        val textures = Minecraft.getInstance().textureManager

        MemoryStack.stackPush().use { stack ->
            val uniforms = stack.calloc(ParticleInstanceDraws.FRAME_BYTES)
            var texture: Identifier? = null
            var previousBlend: ParticleInstanceDraws.Blend? = null
            var throughBlocks = false
            var previousFrame: ParticleInstanceDraws.Frame? = null
            ParticleInstanceDraws.forEach(frame.camera, frame.view, frame.frustum) { material, block, state, order, count ->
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
                bindBlock(block, stride, blockSize)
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
        resident.entries.removeIf { (block, buffer) ->
            if (block in used) false else { glDeleteBuffers(buffer); true }
        }
        used.clear()
        arenas.entries.removeIf { (pages, arena) ->
            if (pages in usedArenas) false else { glDeleteBuffers(arena.buffer); true }
        }
        usedArenas.clear()
        geometry.entries.removeIf { (model, value) ->
            if (model in usedGeometry) false else { release(value); true }
        }
        usedGeometry.clear()
    }

    private fun bindBlock(block: ParticleInstanceDraws.Block, stride: Int, blockSize: Int) {
        val pages = block.pageSet
        if (pages == null) {
            used += block
            val buffer = resident.getOrPut(block) {
                glGenBuffers().also {
                    glBindBuffer(GL_UNIFORM_BUFFER, it)
                    glBufferData(GL_UNIFORM_BUFFER, block.bytes(), GL_STATIC_DRAW)
                }
            }
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, buffer)
        } else {
            usedArenas += pages
            val arena = arenas.getOrPut(pages) { Arena(glGenBuffers()) }
            if (arena.revision != pages.revision) {
                glBindBuffer(GL_UNIFORM_BUFFER, arena.buffer)
                glBufferData(GL_UNIFORM_BUFFER, pages.bytes(stride), GL_STREAM_DRAW)
                arena.revision = pages.revision
            }
            glBindBufferRange(GL_UNIFORM_BUFFER, 0, arena.buffer, block.pageIndex.toLong() * stride, blockSize.toLong())
        }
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
        resident.values.forEach { glDeleteBuffers(it) }
        arenas.values.forEach { glDeleteBuffers(it.buffer) }
        geometry.values.forEach(::release)
        glDeleteBuffers(frameBuffer)
    }
}
