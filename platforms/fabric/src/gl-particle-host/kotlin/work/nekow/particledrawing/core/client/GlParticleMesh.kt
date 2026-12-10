package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexFormatElement
import org.joml.Matrix4fc
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryUtil

internal class GlParticleMesh : AutoCloseable {
    private val vao = glGenVertexArrays()
    private val vertices = glGenBuffers()
    private val sorted = glGenBuffers()
    private val sequential = glGenBuffers()
    private var sequentialCount = 0
    private val order = SceneParticleOrder()
    private var offsets = IntArray(0)

    private fun bindFormat(format: VertexFormat) {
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
    }

    fun draw(batches: List<GlParticleBatch>, format: VertexFormat) {
        bindFormat(format)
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

    fun prepareOrdered(batches: List<GlParticleBatch>, format: VertexFormat, view: Matrix4fc): List<SceneParticleOrder.Range> {
        order.reset(-view.m02().toDouble(), -view.m12().toDouble(), -view.m22().toDouble())
        val stride = format.vertexSize
        val positions = format.getOffset(VertexFormatElement.POSITION)
        var indices = 0
        var verticesSize = 0
        for (batch in batches) {
            val draw = order.addDraw()
            val data = batch.mesh.vertexBuffer()
            if (!batch.opaque) {
                for (first in data.position() until data.limit() step stride * 4) {
                    var depth = 0.0
                    for (corner in 0..3) {
                        val v = first + corner * stride + positions
                        depth += order.depth(data.getFloat(v), data.getFloat(v + 4), data.getFloat(v + 8))
                    }
                    order.addQuad(draw, depth * 0.25)
                }
            }
            verticesSize += data.remaining()
            indices += batch.mesh.drawState().indexCount()
        }
        val ranges = order.sort()
        bindFormat(format)
        glBufferData(GL_ARRAY_BUFFER, verticesSize.toLong(), GL_STREAM_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, sorted)
        val storage = MemoryUtil.memAllocInt(indices)
        try {
            offsets = IntArray(batches.size)
            var vertexOffset = 0
            for ((draw, batch) in batches.withIndex()) {
                val data = batch.mesh.vertexBuffer()
                glBufferSubData(GL_ARRAY_BUFFER, vertexOffset.toLong(), data)
                val base = vertexOffset / stride
                vertexOffset += data.remaining()
                offsets[draw] = storage.position()
                val ordered = order.indices(draw)
                for (quad in 0 until batch.mesh.drawState().indexCount() / 6) {
                    val vertex = base + (if (batch.opaque) quad else ordered[quad]) * 4
                    storage.put(vertex).put(vertex + 1).put(vertex + 2).put(vertex + 2).put(vertex + 3).put(vertex)
                }
            }
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, storage.flip(), GL_STREAM_DRAW)
        } finally {
            MemoryUtil.memFree(storage)
        }
        return ranges
    }

    fun drawRange(batch: GlParticleBatch, range: SceneParticleOrder.Range) {
        bindGlParticleTexture(0, batch.texture)
        val count = range.quadCount?.times(6) ?: batch.mesh.drawState().indexCount()
        val first = offsets[range.draw] + range.firstQuad * 6
        glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_INT, first.toLong() * Int.SIZE_BYTES)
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
