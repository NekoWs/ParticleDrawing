package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.MeshData
import com.mojang.blaze3d.vertex.VertexFormat
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryUtil

/** Keep one vertex/index upload while the legacy shader switches textures and blend modes in depth order. */
internal class LegacySceneMesh : AutoCloseable {
    private val vao = GlStateManager._glGenVertexArrays()
    private val vertices = GlStateManager._glGenBuffers()
    private val indices = GlStateManager._glGenBuffers()
    private var indexOffsets = IntArray(0)
    private var indexCounts = IntArray(0)

    fun upload(format: VertexFormat, draws: List<MeshData?>, order: SceneParticleOrder) {
        bind()
        GlStateManager._glBindBuffer(GL_ARRAY_BUFFER, vertices)
        format.setupBufferState()
        GlStateManager._glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices)
        val vertexBytes = draws.sumOf { it?.vertexBuffer()?.remaining() ?: 0 }
        val indexCount = draws.sumOf { it?.drawState()?.indexCount() ?: 0 }
        glBufferData(GL_ARRAY_BUFFER, vertexBytes.toLong(), GL_STREAM_DRAW)
        indexOffsets = IntArray(draws.size)
        indexCounts = IntArray(draws.size)
        val storage = MemoryUtil.memAllocInt(indexCount)
        try {
            var offset = 0
            for ((draw, mesh) in draws.withIndex()) {
                if (mesh == null) continue
                val data = mesh.vertexBuffer()
                glBufferSubData(GL_ARRAY_BUFFER, offset.toLong(), data)
                val base = offset / format.vertexSize
                offset += data.remaining()
                indexOffsets[draw] = storage.position()
                indexCounts[draw] = mesh.drawState().indexCount()
                val sorted = order.indices(draw)
                for (quad in 0 until indexCounts[draw] / 6) {
                    val vertex = base + (if (sorted.isEmpty()) quad else sorted[quad]) * 4
                    storage.put(vertex).put(vertex + 1).put(vertex + 2).put(vertex + 2).put(vertex + 3).put(vertex)
                }
            }
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, storage.flip(), GL_STREAM_DRAW)
        } finally {
            MemoryUtil.memFree(storage)
        }
    }

    fun bind() {
        BufferUploader.invalidate()
        GlStateManager._glBindVertexArray(vao)
    }

    fun draw(range: SceneParticleOrder.Range) {
        val first = indexOffsets[range.draw] + range.firstQuad * 6
        val count = range.quadCount?.times(6) ?: indexCounts[range.draw]
        glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_INT, first.toLong() * Int.SIZE_BYTES)
    }

    override fun close() {
        RenderSystem.glDeleteBuffers(vertices)
        RenderSystem.glDeleteBuffers(indices)
        RenderSystem.glDeleteVertexArrays(vao)
    }
}
