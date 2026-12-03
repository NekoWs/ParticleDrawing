package work.nekow.particledrawing.core.client

import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack
import work.nekow.particledrawing.ParticleDrawing

/** Shared by OpenGL hosts that cannot render into floating-point targets through the game API. */
internal class GlParticleBloom : AutoCloseable {
    private var targets: Targets? = null
    private var program: GlParticleProgram? = null
    private var vao = 0

    fun begin(width: Int, height: Int, depth: Int) {
        val current = targets?.takeIf { it.width == width && it.height == height } ?: run {
            targets?.close()
            Targets(width, height).also { targets = it }
        }
        current.framebuffer.bind(GL_DRAW_FRAMEBUFFER, current.emission.id, depth)
        MemoryStack.stackPush().use { stack -> glClearBufferfv(GL_COLOR, 0, stack.callocFloat(4)) }
    }

    fun composite(destination: Int) {
        val current = requireNotNull(targets)
        val shader = program ?: createProgram().also { program = it }
        if (vao == 0) vao = glGenVertexArrays()
        glBindVertexArray(vao)
        shader.use()
        shader.int("InSampler", 0)
        glDisable(GL_DEPTH_TEST)
        glDepthMask(false)
        glDisable(GL_BLEND)
        glColorMask(true, true, true, false)
        glViewport(0, 0, current.halfWidth, current.halfHeight)
        current.framebuffer.bind(GL_DRAW_FRAMEBUFFER, current.horizontal.id, 0)
        draw(shader, current.emission.id, 0)
        current.framebuffer.bind(GL_DRAW_FRAMEBUFFER, current.vertical.id, 0)
        draw(shader, current.horizontal.id, 1)
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, destination)
        glViewport(0, 0, current.width, current.height)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        draw(shader, current.vertical.id, 2)
    }

    private fun draw(shader: GlParticleProgram, source: Int, phase: Int) {
        shader.int("Phase", phase)
        bindGlParticleTexture(0, source)
        glDrawArrays(GL_TRIANGLES, 0, 3)
    }

    private fun createProgram(): GlParticleProgram {
        val resource = Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "shaders/include/particle_bloom.glsl")
        val blur = Minecraft.getInstance().resourceManager.open(resource).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return GlParticleProgram("particle bloom", """
            #version 150
            out vec2 uv;
            void main() {
                uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            }
        """.trimIndent(), """
            #version 150
            uniform sampler2D InSampler;
            uniform int Phase;
            in vec2 uv;
            out vec4 fragColor;
            $blur
            void main() {
                vec3 light = Phase == 0 ? particleBloomBlur(InSampler, uv, vec2(2.0, 0.0))
                           : Phase == 1 ? particleBloomBlur(InSampler, uv, vec2(0.0, 1.0))
                                        : texture(InSampler, uv).rgb;
                fragColor = vec4(light, 0.0);
            }
        """.trimIndent(), emptyList())
    }

    fun reloadShader() {
        program?.close()
        program = null
    }

    override fun close() {
        targets?.close()
        targets = null
        reloadShader()
        if (vao != 0) glDeleteVertexArrays(vao)
        vao = 0
    }

    private class Targets(val width: Int, val height: Int) : AutoCloseable {
        val halfWidth = (width + 1) / 2
        val halfHeight = (height + 1) / 2
        val framebuffer = GlParticleFramebuffer()
        val emission = texture(width, height)
        val horizontal = texture(halfWidth, halfHeight)
        val vertical = texture(halfWidth, halfHeight)

        private fun texture(width: Int, height: Int) =
            GlParticleTexture(width, height, GL_RGBA16F, GL_RGBA, GL_FLOAT, GL_LINEAR)

        override fun close() {
            framebuffer.close()
            emission.close()
            horizontal.close()
            vertical.close()
        }
    }
}
