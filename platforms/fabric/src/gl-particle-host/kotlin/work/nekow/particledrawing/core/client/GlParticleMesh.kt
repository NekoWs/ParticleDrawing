package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexFormatElement
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryUtil

internal class GlParticleMesh : AutoCloseable {
    private val vao = glGenVertexArrays()
    private val vertices = glGenBuffers()
    private val sorted = glGenBuffers()
    private val sequential = glGenBuffers()
    private var sequentialCount = 0

    fun draw(batches: List<GlParticleBatch>, format: VertexFormat) {
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vertices)
        val stride = format.vertexSize
        bindAttribute(0, 3, GL_FLOAT, false, false, stride, format.getOffset(VertexFormatElement.POSITION).toLong())
        bindAttribute(1, 2, GL_FLOAT, false, false, stride, format.getOffset(VertexFormatElement.UV0).toLong())
        bindAttribute(2, 4, GL_UNSIGNED_BYTE, true, false, stride, format.getOffset(VertexFormatElement.COLOR).toLong())
        bindAttribute(3, 2, GL_SHORT, false, true, stride, format.getOffset(VertexFormatElement.UV2).toLong())
        if (format.contains(VertexFormatElement.UV1)) {
            bindAttribute(4, 2, GL_SHORT, false, true, stride, format.getOffset(VertexFormatElement.UV1).toLong())
        } else glDisableVertexAttribArray(4)
        for ((texture, mesh) in batches) {
            bindGlParticleTexture(0, texture)
            glBufferData(GL_ARRAY_BUFFER, mesh.vertexBuffer(), GL_STREAM_DRAW)
            val state = mesh.drawState()
            val indices = mesh.indexBuffer()
            val indexType = if (indices != null) {
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, sorted)
                glBufferData(GL_ELEMENT_ARRAY_BUFFER, indices, GL_STREAM_DRAW)
                if (state.indexType() == VertexFormat.IndexType.SHORT) GL_UNSIGNED_SHORT else GL_UNSIGNED_INT
            } else {
                bindSequential(state.indexCount())
                GL_UNSIGNED_INT
            }
            glDrawElements(GL_TRIANGLES, state.indexCount(), indexType, 0L)
        }
    }

    fun fullscreen() {
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLES, 0, 3)
    }

    override fun close() {
        glDeleteVertexArrays(vao)
        glDeleteBuffers(vertices)
        glDeleteBuffers(sorted)
        glDeleteBuffers(sequential)
    }

    private fun bindAttribute(index: Int, count: Int, type: Int, normalized: Boolean, integer: Boolean, stride: Int, offset: Long) {
        if (integer) glVertexAttribIPointer(index, count, type, stride, offset)
        else glVertexAttribPointer(index, count, type, normalized, stride, offset)
        glEnableVertexAttribArray(index)
    }

    private fun bindSequential(indexCount: Int) {
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, sequential)
        if (indexCount <= sequentialCount) return
        val capacity = ((maxOf(indexCount, sequentialCount * 2) + 5) / 6) * 6
        val indices = MemoryUtil.memAllocInt(capacity)
        try {
            for (quad in 0 until capacity / 6) {
                val i = 4 * quad
                indices.put(i).put(i + 1).put(i + 2).put(i + 2).put(i + 3).put(i)
            }
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, indices.flip(), GL_STATIC_DRAW)
            sequentialCount = capacity
        } finally {
            MemoryUtil.memFree(indices)
        }
    }
}
