package work.nekow.particledrawing.core.client

import org.joml.Matrix4f
import org.joml.Vector4f
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack

internal class GlParticleProgram(name: String, vertex: String, fragment: String, attributes: List<String>) : AutoCloseable {
    private val uniforms = hashMapOf<String, Int>()
    private val id: Int

    init {
        val vert = compile("$name vertex", GL_VERTEX_SHADER, vertex)
        try {
            val frag = compile("$name fragment", GL_FRAGMENT_SHADER, fragment)
            try {
                val program = glCreateProgram()
                try {
                    glAttachShader(program, vert)
                    glAttachShader(program, frag)
                    attributes.forEachIndexed { index, attribute -> glBindAttribLocation(program, index, attribute) }
                    glLinkProgram(program)
                    check(glGetProgrami(program, GL_LINK_STATUS) == GL_TRUE) {
                        "Failed to link $name: ${glGetProgramInfoLog(program)}"
                    }
                } catch (error: Throwable) {
                    glDeleteProgram(program)
                    throw error
                }
                id = program
            } finally {
                glDeleteShader(frag)
            }
        } finally {
            glDeleteShader(vert)
        }
    }

    fun use() = glUseProgram(id)

    fun matrix(name: String, matrix: Matrix4f) {
        MemoryStack.stackPush().use { stack -> glUniformMatrix4fv(uniform(name), false, matrix.get(stack.mallocFloat(16))) }
    }

    fun int(name: String, value: Int) = glUniform1i(uniform(name), value)
    fun float(name: String, value: Float) = glUniform1f(uniform(name), value)
    fun vector(name: String, value: Vector4f) = glUniform4f(uniform(name), value.x, value.y, value.z, value.w)

    fun bindBlock(name: String, index: Int) {
        val block = glGetUniformBlockIndex(id, name)
        if (block != GL_INVALID_INDEX) glUniformBlockBinding(id, block, index)
    }

    private fun uniform(name: String): Int = uniforms.getOrPut(name) { glGetUniformLocation(id, name) }

    override fun close() = glDeleteProgram(id)

    private fun compile(name: String, type: Int, source: String): Int {
        val shader = glCreateShader(type)
        glShaderSource(shader, source)
        glCompileShader(shader)
        if (glGetShaderi(shader, GL_COMPILE_STATUS) != GL_TRUE) {
            val error = glGetShaderInfoLog(shader)
            glDeleteShader(shader)
            error("Failed to compile $name: $error")
        }
        return shader
    }
}
