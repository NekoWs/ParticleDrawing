package work.nekow.particledrawing.core.client

import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4fc
import org.lwjgl.opengl.GL33C.*
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.BLOCK_BYTES
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Block
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.CAPACITY
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.CpuPages
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.DrawConsumer

/** 1.20 和 1.21 的两代 GL 入口共用实例上传、合批、程序选择与回收。 */
internal class GlInstanceBuffers : AutoCloseable {
    private class Arena(val buffer: Int) {
        var revision = Long.MIN_VALUE
        var bytes = 0L
        var range = BLOCK_BYTES
    }

    private val resident = hashMapOf<Block, Int>()
    private val used = hashSetOf<Block>()
    private val arenas = hashMapOf<CpuPages, Arena>()
    private val usedArenas = hashSetOf<CpuPages>()
    private var stride = BLOCK_BYTES
    private var owner: Any? = null
    private var program: GlInstanceProgram? = null
    private val runs = UniformInstanceRuns { program!!.capacity() }

    fun render(
        shader: Any, id: Int, camera: Vec3, view: Matrix4fc, frustum: Frustum?, draw: DrawConsumer,
    ) {
        // 资源重载后，即使驱动复用了程序编号，也重新检测实际着色器。
        if (owner !== shader) {
            resetShader()
            val alignment = glGetInteger(GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT)
            val align = alignment.coerceAtLeast(1)
            stride = (BLOCK_BYTES + align - 1) / align * align
            program = GlInstanceProgram(id, alignment)
            owner = shader
        }
        val active = checkNotNull(program)
        if (active.maximum == CAPACITY) {
            ParticleInstanceDraws.forEach(camera, view, frustum, draw = draw)
            return
        }
        try {
            runs.collect(draw) {
                ParticleInstanceDraws.forEach(camera, view, frustum, uniformCapacity = active.maximum, draw = it)
            }
        } finally {
            active.finishView()
        }
    }

    fun useBase() = program!!.useBase()

    fun bind(block: Block, count: Int) {
        val active = checkNotNull(program)
        val wide = count > CAPACITY
        if (wide) active.useWide() else active.useBase()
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
            return
        }
        val size = if (wide) active.capacity() * UniformInstanceRuns.RECORD_BYTES else BLOCK_BYTES
        val offset = block.pageIndex.toLong() * stride
        usedArenas += pages
        val arena = arenas.getOrPut(pages) { Arena(glGenBuffers()) }
        // 记住上一轮需要的大批次，避免每刻先画短材质、再画长材质时重复上传整组。
        val range = maxOf(size, arena.range)
        if (arena.revision != pages.revision || arena.bytes < offset + size) {
            val data = pages.bytes(stride)
            val usage = if (pages.seeds) GL_STATIC_DRAW else GL_STREAM_DRAW
            glBindBuffer(GL_UNIFORM_BUFFER, arena.buffer)
            val bytes = UniformInstanceRuns.arenaBytes(data.remaining(), range, pages.seeds)
            if (bytes > data.remaining()) {
                glBufferData(GL_UNIFORM_BUFFER, bytes, usage)
                glBufferSubData(GL_UNIFORM_BUFFER, 0L, data)
            } else {
                glBufferData(GL_UNIFORM_BUFFER, data, usage)
            }
            if (pages.seeds) pages.releaseStaging()
            if (arena.revision != pages.revision) arena.range = BLOCK_BYTES
            arena.revision = pages.revision
            arena.bytes = bytes
        }
        if (wide) arena.range = size
        glBindBufferRange(GL_UNIFORM_BUFFER, 0, arena.buffer, offset, size.toLong())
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
    }

    fun resetShader() {
        program?.close()
        program = null
        owner = null
    }

    override fun close() {
        resetShader()
        resident.values.forEach { glDeleteBuffers(it) }
        resident.clear()
        used.clear()
        arenas.values.forEach { glDeleteBuffers(it.buffer) }
        arenas.clear()
        usedArenas.clear()
    }
}
