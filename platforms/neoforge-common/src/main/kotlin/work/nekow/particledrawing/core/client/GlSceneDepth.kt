package work.nekow.particledrawing.core.client

import org.apache.logging.log4j.LogManager
import org.joml.Matrix4f
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack
import kotlin.math.roundToInt

/** Prepares a full-size private depth attachment for the OpenGL particle passes. */
internal class GlSceneDepth : AutoCloseable {
    data class Attachment(val textureId: Int, val framebufferId: Int)

    private var source: GlParticleFramebuffer? = null
    private var target: GlParticleFramebuffer? = null
    private var depth: GlParticleTexture? = null
    private var depthSource = 0
    private var depthWidth = 0
    private var depthHeight = 0
    private var program: GlParticleProgram? = null
    private var uniforms = 0
    private var vao = 0
    private var failed = false

    fun prepare(
        colorTexture: Int, depthTexture: Int, width: Int, height: Int,
        projection: Matrix4f, reversedDepth: Boolean, distant: DistantTerrainDepth.Frame?,
        distantTexture: Int = distant?.textureId ?: 0,
    ): Attachment? {
        if (failed || depthTexture <= 0 || width <= 0 || height <= 0) return null
        val scaleX = if (ShaderCompat.postShaderParticles()) ShaderDepthViewport.scaleX() else 1f
        val scaleY = if (ShaderCompat.postShaderParticles()) ShaderDepthViewport.scaleY() else 1f
        val distantDepth = distant?.takeIf { distantTexture > 0 && depthTexture != distantTexture }
        if (distantDepth == null && scaleX == 1f && scaleY == 1f) return null
        return try {
            GlParticleState().use {
                val merged = resolveDepth(depthTexture, width, height)
                val read = source ?: GlParticleFramebuffer().also { source = it }
                val draw = target ?: GlParticleFramebuffer().also { target = it }
                read.bind(GL_READ_FRAMEBUFFER, colorTexture, depthTexture)
                draw.bind(GL_DRAW_FRAMEBUFFER, colorTexture, merged.id)
                glDisable(GL_SCISSOR_TEST)
                // Iris may enlarge the final color while retaining depth in the lower-left viewport.
                val sourceWidth = (width * scaleX).roundToInt().coerceIn(1, width)
                val sourceHeight = (height * scaleY).roundToInt().coerceIn(1, height)
                glBlitFramebuffer(0, 0, sourceWidth, sourceHeight, 0, 0, width, height, GL_DEPTH_BUFFER_BIT, GL_NEAREST)

                if (distantDepth != null) {
                    drawDistantDepth(width, height, projection, reversedDepth, distantDepth, distantTexture)
                }
                Attachment(merged.id, draw.id)
            }
        } catch (error: IllegalStateException) {
            failed = true
            LogManager.getLogger("ParticleDrawing").warn("[PD-compat] Cannot prepare OpenGL particle depth", error)
            null
        }
    }

    private fun drawDistantDepth(
        width: Int, height: Int, projection: Matrix4f, reversedDepth: Boolean,
        distant: DistantTerrainDepth.Frame, distantTexture: Int,
    ) {
        val shader = program ?: createProgram().also { program = it }
        glViewport(0, 0, width, height)
        glColorMask(false, false, false, false)
        glDisable(GL_CULL_FACE)
        glDisable(GL_STENCIL_TEST)
        glEnable(GL_DEPTH_TEST)
        glDepthFunc(if (reversedDepth) GL_GEQUAL else GL_LEQUAL)
        glDepthMask(true)
        shader.use()
        shader.matrix("ProjMat", projection)
        shader.int("InSampler", 0)
        bindGlParticleTexture(0, distantTexture)
        glBindBufferBase(GL_UNIFORM_BUFFER, 0, uniforms)
        MemoryStack.stackPush().use { stack ->
            val encoding = (if (distant.reversed) 1f else 0f) + (if (distant.zeroToOne) 2f else 0f)
            glBufferData(GL_UNIFORM_BUFFER, stack.floats(
                distant.projection.m22(), distant.projection.m32(), encoding, 0f,
            ), GL_STREAM_DRAW)
        }
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLES, 0, 3)
    }

    private fun resolveDepth(texture: Int, width: Int, height: Int): GlParticleTexture {
        depth?.takeIf { depthSource == texture && depthWidth == width && depthHeight == height }?.let { return it }
        val replacement = allocateMatchingGlDepth(texture, width, height)
        depth?.close()
        depth = replacement
        depthSource = texture
        depthWidth = width
        depthHeight = height
        return replacement
    }

    private fun createProgram(): GlParticleProgram {
        val include = checkNotNull(javaClass.getResource("/assets/particledrawing/shaders/include/distant_depth.glsl")).readText()
        return GlParticleProgram("distant_depth", VERTEX, """
            #version 150
            uniform mat4 ProjMat;
            in vec2 uv;
            $include
            void main() { mergeDistantDepth(uv); }
        """.trimIndent(), emptyList()).also {
            it.bindBlock("PDDistantProjection", 0)
            uniforms = glGenBuffers()
            vao = glGenVertexArrays()
        }
    }

    override fun close() {
        source?.close()
        source = null
        target?.close()
        target = null
        depth?.close()
        depth = null
        program?.close()
        program = null
        if (uniforms != 0) glDeleteBuffers(uniforms)
        uniforms = 0
        if (vao != 0) glDeleteVertexArrays(vao)
        vao = 0
        failed = false
    }

    private companion object {
        val VERTEX = """
            #version 150
            out vec2 uv;
            void main() {
                uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            }
        """.trimIndent()
    }
}
