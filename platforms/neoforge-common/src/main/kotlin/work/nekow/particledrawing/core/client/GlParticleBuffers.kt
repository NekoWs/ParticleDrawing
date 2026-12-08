package work.nekow.particledrawing.core.client

import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33C.*
import java.nio.ByteBuffer

internal fun bindGlParticleTexture(unit: Int, texture: Int) {
    glActiveTexture(GL_TEXTURE0 + unit)
    glBindTexture(GL_TEXTURE_2D, texture)
    if (glParticleSamplerObjects()) glBindSampler(unit, 0)
}

/** The raw particle passes bind texture IDs without an engine sampler. */
internal fun enableLinearGlParticleSampling(texture: Int) {
    val previous = glGetInteger(GL_TEXTURE_BINDING_2D)
    glBindTexture(GL_TEXTURE_2D, texture)
    try {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    } finally {
        glBindTexture(GL_TEXTURE_2D, previous)
    }
}

internal fun glParticleSamplerObjects(): Boolean = GL.getCapabilities().let { it.OpenGL33 || it.GL_ARB_sampler_objects }

internal fun glParticleTextureFits(texture: Int, width: Int, height: Int): Boolean {
    if (texture <= 0 || !glIsTexture(texture)) return false
    val previous = glGetInteger(GL_TEXTURE_BINDING_2D)
    glBindTexture(GL_TEXTURE_2D, texture)
    return try {
        glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH) == width &&
            glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT) == height
    } finally {
        glBindTexture(GL_TEXTURE_2D, previous)
    }
}

internal fun allocateMatchingGlDepth(source: Int, width: Int, height: Int): GlParticleTexture {
    bindGlParticleTexture(0, source)
    val format = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_INTERNAL_FORMAT)
    return when (format) {
        GL_DEPTH24_STENCIL8 -> GlParticleTexture(width, height, format, GL_DEPTH_STENCIL, GL_UNSIGNED_INT_24_8)
        GL_DEPTH32F_STENCIL8 -> GlParticleTexture(width, height, format, GL_DEPTH_STENCIL, GL_FLOAT_32_UNSIGNED_INT_24_8_REV)
        GL_DEPTH_COMPONENT32F -> GlParticleTexture(width, height, format, GL_DEPTH_COMPONENT, GL_FLOAT)
        else -> GlParticleTexture(width, height, format, GL_DEPTH_COMPONENT, GL_UNSIGNED_INT)
    }
}

internal class GlParticleTexture(
    width: Int, height: Int, internalFormat: Int, format: Int, type: Int, filter: Int = GL_NEAREST,
) : AutoCloseable {
    val id = glGenTextures()

    init {
        bindGlParticleTexture(0, id)
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0)
        glTexImage2D(GL_TEXTURE_2D, 0, internalFormat, width, height, 0, format, type, null as ByteBuffer?)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }

    override fun close() = glDeleteTextures(id)
}

internal class GlParticleFramebuffer : AutoCloseable {
    val id = glGenFramebuffers()
    private var color = -1
    private var depth = -1

    fun bind(target: Int, colorTexture: Int, depthTexture: Int) {
        glBindFramebuffer(target, id)
        if (colorTexture == color && depthTexture == depth) return
        glFramebufferTexture2D(target, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, colorTexture, 0)
        glFramebufferTexture2D(target, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, depthTexture, 0)
        val status = glCheckFramebufferStatus(target)
        check(status == GL_FRAMEBUFFER_COMPLETE) { "Particle framebuffer is incomplete (0x${status.toString(16)})" }
        color = colorTexture
        depth = depthTexture
    }

    override fun close() = glDeleteFramebuffers(id)
}
