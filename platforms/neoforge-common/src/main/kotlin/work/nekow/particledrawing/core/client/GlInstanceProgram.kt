package work.nekow.particledrawing.core.client

import org.apache.logging.log4j.LogManager
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.CAPACITY

/**
 * 只为需要合并的旧版实例创建一个可选程序。沿用游戏已展开导入、雾和资源包的源码，
 * 不改写已注册的程序。驱动不提供源码、接口不匹配或链接失败时仍可立即使用原程序。
 */
internal class GlInstanceProgram(private val base: Int, private val alignment: Int) : AutoCloseable {
    private data class Uniform(val from: Int, val to: Int, val type: Int)

    private val limit = glGetInteger(GL_MAX_UNIFORM_BLOCK_SIZE).toLong()
    private var selected = UniformInstanceRuns.select(limit, alignment) { true }
    private var wide: GlParticleProgram? = null
    private var uniforms = emptyArray<Uniform>()
    private var applied = false
    private var active = false

    val maximum get() = selected

    init {
        if (selected == CAPACITY) LOGGER.info("[PD-UBO] limit={} alignment={} capacity={}", limit, alignment, CAPACITY)
    }

    fun capacity(): Int {
        if (selected > CAPACITY && wide == null) {
            try {
                build()
            } catch (error: RuntimeException) {
                selected = CAPACITY
                LOGGER.warn("[PD-UBO] Using {} instances per draw: {}", CAPACITY, error.message)
            }
        }
        return selected
    }

    private fun build() {
        check(glGetProgrami(base, GL_ATTACHED_SHADERS) == 2) { "Shader stages unavailable" }
        val stages = IntArray(2)
        glGetAttachedShaders(base, null, stages)
        fun source(stage: Int): String {
            val id = stages.single { glGetShaderi(it, GL_SHADER_TYPE) == stage }
            return glGetShaderSource(id)
        }
        val vertex = source(GL_VERTEX_SHADER)
        val fragment = source(GL_FRAGMENT_SHADER)
        val define = "#define PD_INSTANCE_CAPACITY "
        check(define + CAPACITY in vertex) { "Custom instance shader layout" }
        val maximum = selected
        selected = UniformInstanceRuns.select(limit, alignment) { count ->
            val candidate = try {
                GlParticleProgram("particle_instances_$count",
                    vertex.replace(define + CAPACITY, define + count), fragment, ATTRIBUTES)
            } catch (error: IllegalStateException) {
                LOGGER.warn("[PD-UBO] Rejected {} instances: {}", count, error.message)
                return@select false
            }
            try {
                val id = candidate.id
                val bytes = count * UniformInstanceRuns.RECORD_BYTES
                if (blockSize(id, "PDInstances") != bytes || blockSize(id, "PDFrame") != ParticleInstanceDraws.FRAME_BYTES) {
                    LOGGER.warn("[PD-UBO] Unexpected block layout for {} instances", count)
                    return@select false
                }
                candidate.bindBlock("PDInstances", 0)
                candidate.bindBlock("PDFrame", 1)
                candidate.bindBlock("Fog", 2)
                uniforms = mapUniforms(id)
                wide = candidate
                true
            } finally {
                if (wide !== candidate) candidate.close()
            }
        }
        LOGGER.info("[PD-UBO] limit={} max={} capacity={}", limit, maximum, selected)
    }

    private fun blockSize(id: Int, name: String): Int {
        val index = glGetUniformBlockIndex(id, name)
        return if (index == GL_INVALID_INDEX) 0 else glGetActiveUniformBlocki(id, index, GL_UNIFORM_BLOCK_DATA_SIZE)
    }

    // 游戏各代给 Sampler2 分配的纹理单元、雾及视图变量不同。只检查一次原程序的小布局。
    private fun mapUniforms(id: Int): Array<Uniform> = MemoryStack.stackPush().use { stack ->
        for (i in 0 until glGetProgrami(base, GL_ACTIVE_UNIFORM_BLOCKS)) {
            val name = glGetActiveUniformBlockName(base, i)
            check(name == "PDInstances" || name == "PDFrame" || name == "Fog") { "Unknown block $name" }
        }
        val result = arrayListOf<Uniform>()
        val size = stack.mallocInt(1)
        val type = stack.mallocInt(1)
        for (i in 0 until glGetProgrami(base, GL_ACTIVE_UNIFORMS)) {
            if (glGetActiveUniformsi(base, i, GL_UNIFORM_BLOCK_INDEX) != -1) continue
            val name = glGetActiveUniform(base, i, size, type)
            val kind = type[0]
            check(size[0] == 1 && kind in SUPPORTED) { "Unknown uniform $name" }
            val from = glGetUniformLocation(base, name)
            val to = glGetUniformLocation(id, name)
            check(from >= 0 && to >= 0) { "Unmatched uniform $name" }
            result += Uniform(from, to, kind)
        }
        result.toTypedArray()
    }

    fun useWide() {
        if (active) return
        checkNotNull(wide).use()
        active = true
        if (applied) return
        // 只同步一次当前视图，后续纹理切换改变绑定的纹理而非采样器编号。
        MemoryStack.stackPush().use { stack ->
            val data = stack.mallocFloat(16)
            for (u in uniforms) when (u.type) {
                GL_INT, GL_SAMPLER_2D -> glUniform1i(u.to, glGetUniformi(base, u.from))
                GL_FLOAT -> glUniform1f(u.to, glGetUniformf(base, u.from))
                GL_FLOAT_VEC4 -> {
                    glGetUniformfv(base, u.from, data)
                    glUniform4f(u.to, data[0], data[1], data[2], data[3])
                }
                GL_FLOAT_MAT4 -> {
                    glGetUniformfv(base, u.from, data)
                    glUniformMatrix4fv(u.to, false, data)
                }
            }
        }
        applied = true
    }

    fun useBase() {
        if (active) glUseProgram(base)
        active = false
    }

    fun finishView() {
        useBase()
        applied = false
    }

    override fun close() {
        finishView()
        wide?.close()
        wide = null
    }

    private companion object {
        val LOGGER = LogManager.getLogger("ParticleDrawing")
        val ATTRIBUTES = listOf("Corner", "FaceNormal", "ModelUV")
        val SUPPORTED = intArrayOf(GL_FLOAT_MAT4, GL_FLOAT_VEC4, GL_FLOAT, GL_INT, GL_SAMPLER_2D)
    }
}
