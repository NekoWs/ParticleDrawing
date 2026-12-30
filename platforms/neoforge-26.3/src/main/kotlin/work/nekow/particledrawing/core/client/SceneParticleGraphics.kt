package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33C
import work.nekow.particledrawing.platform.LoaderPlatform

internal const val PARTICLE_FULLSCREEN_VERTEX_SHADER = "core/screenquad"

internal typealias SceneGpuFormat = com.mojang.renderpearl.api.GpuFormat
internal typealias SceneBindGroupLayout = com.mojang.renderpearl.api.pipeline.BindGroupLayout
internal typealias SceneBlendFunction = com.mojang.renderpearl.api.pipeline.BlendFunction
internal typealias SceneColorTargetState = com.mojang.renderpearl.api.pipeline.ColorTargetState
internal typealias SceneCompareOp = com.mojang.renderpearl.api.pipeline.CompareOp
internal typealias SceneDepthStencilState = com.mojang.renderpearl.api.pipeline.DepthStencilState
internal typealias SceneTopology = com.mojang.renderpearl.api.pipeline.PrimitiveTopology
internal typealias SceneRenderPipeline = com.mojang.renderpearl.api.pipeline.RenderPipeline
internal typealias SceneFilterMode = com.mojang.renderpearl.api.textures.FilterMode
internal typealias SceneVertexFormat = com.mojang.renderpearl.api.vertex.VertexFormat
internal typealias SceneRenderPass = com.mojang.renderpearl.api.commands.RenderPass
internal typealias SceneCommandEncoder = com.mojang.renderpearl.api.commands.CommandEncoder
internal typealias SceneUniformType = com.mojang.renderpearl.api.pipeline.UniformType
internal typealias SceneGlTexture = com.mojang.renderpearl.backend.opengl.GlTexture
internal typealias SceneGlFramebufferCache = com.mojang.renderpearl.backend.opengl.FrameBufferCache
internal typealias SceneGlFramebufferKey = com.mojang.renderpearl.backend.opengl.FrameBufferCache.CacheKey
internal typealias SceneGpuTexture = com.mojang.renderpearl.api.textures.GpuTexture
internal typealias SceneTextureHandle = net.minecraft.client.renderer.texture.AbstractTexture
internal typealias SceneTextureView = com.mojang.renderpearl.api.textures.GpuTextureView
internal typealias SceneSampler = com.mojang.renderpearl.api.textures.GpuSampler
internal typealias SceneGpuBuffer = com.mojang.renderpearl.api.buffers.GpuBuffer
internal typealias SceneGpuBufferSlice = com.mojang.renderpearl.api.buffers.GpuBufferSlice

internal fun sceneSamplerLayout(): SceneBindGroupLayout = SceneBindGroupLayout.builder()
    .withUniform("SceneDepth", com.mojang.renderpearl.api.pipeline.UniformType.COMBINED_IMAGE_SAMPLER)
    .withUniform("SceneColor", com.mojang.renderpearl.api.pipeline.UniformType.COMBINED_IMAGE_SAMPLER)
    .build()

internal fun sceneQuadInstanceLayout(): SceneBindGroupLayout? =
    SceneBindGroupLayout.builder()
        .withUniform("PDSceneQuads", SceneUniformType.TEXEL_BUFFER, SceneGpuFormat.RGBA32_UINT)
        .apply {
            for (slot in 0 until SCENE_QUAD_TEXTURE_SLOTS)
                withUniform("PDSceneTexture" + slot, SceneUniformType.COMBINED_IMAGE_SAMPLER)
        }.build()

internal fun sceneQuadBufferUsage(): Int = SceneGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER or SceneGpuBuffer.USAGE_COPY_DST

// 此版本的 DeviceLimits 未公开 texel 缓冲上限。只有当前 OpenGL 上下文能直接查询。
internal fun sceneQuadTexelLimit(): Long {
    if (RenderSystem.getDevice().deviceInfo.backendName() != "OpenGL") return 65536L
    val caps = try { GL.getCapabilities() } catch (_: IllegalStateException) { return 65536L }
    if (!caps.OpenGL31) return 65536L
    return Integer.toUnsignedLong(GL33C.glGetInteger(GL33C.GL_MAX_TEXTURE_BUFFER_SIZE))
}

internal fun createSceneQuadInstances(): SceneQuadBatch = object : SceneQuadInstances() {
    override fun setUv3(u: Float, v: Float): com.mojang.blaze3d.vertex.VertexConsumer = this
}

internal fun createSceneUniformBatches(): SceneUniformBatches? = null

internal fun particleInstanceLayout(texels: Boolean = false): SceneBindGroupLayout = SceneBindGroupLayout.builder()
    .withUniform("Sampler0", com.mojang.renderpearl.api.pipeline.UniformType.COMBINED_IMAGE_SAMPLER)
    .withUniform("Sampler2", com.mojang.renderpearl.api.pipeline.UniformType.COMBINED_IMAGE_SAMPLER)
    .apply {
        if (texels) withUniform("PDInstanceTexels", SceneUniformType.TEXEL_BUFFER, SceneGpuFormat.RGBA32_FLOAT)
        else withUniform("PDInstances", SceneUniformType.UNIFORM_BUFFER)
    }
    .withUniform("PDFrame", com.mojang.renderpearl.api.pipeline.UniformType.UNIFORM_BUFFER)
    .build()

internal fun SceneRenderPass.useScenePipeline(pipeline: SceneRenderPipeline) =
    setPipeline(RenderSystem.getCompiledPipeline(pipeline))

internal fun SceneRenderPass.bindSceneTexture(name: String, texture: SceneTextureView, sampler: SceneSampler) =
    setUniform(name, texture, sampler)

internal fun sceneGlInternalFormat(format: SceneGpuFormat): Int = com.mojang.renderpearl.backend.opengl.GlConst.toGlInternalId(format)

internal fun SceneRenderPipeline.particleColorState(): SceneColorTargetState = requireNotNull(colorTargetStates.single())

@Suppress("UNUSED_PARAMETER")
internal fun SceneCommandEncoder.particleDepthPass(color: SceneTextureView, depth: SceneTextureView): SceneRenderPass =
    createRenderPass(com.mojang.renderpearl.api.commands.RenderPassDescriptor.builder { "Particle world depth" }
        .withDepthAttachment(depth)
        .withRenderArea(com.mojang.renderpearl.api.commands.RenderPass.RenderArea(0, 0, depth.getWidth(0), depth.getHeight(0)))
        .build())

@Suppress("UNUSED_PARAMETER")
internal fun particleDepthPipeline(format: SceneGpuFormat) = SceneRenderPipeline.builder()

internal fun useWeightedParticleTransparency(): Boolean =
    !ShaderCompat.legacyPipelines() &&
        (LoaderPlatform.preferWeightedParticleTransparency || ShaderCompat.postShaderParticles() ||
            (DistantTerrainDepth.enabled && Minecraft.getInstance().gameRenderer.useImprovedTransparency()))

internal fun createFloatParticleTarget(label: String, width: Int, height: Int, format: SceneGpuFormat) =
    com.mojang.blaze3d.pipeline.TextureTarget(label, width, height, format, null)

internal fun opaqueScenePipeline(original: SceneRenderPipeline, colorFormat: SceneGpuFormat, cache: MutableMap<Pair<SceneRenderPipeline, SceneGpuFormat>, SceneRenderPipeline>): SceneRenderPipeline {
    val state = original.particleColorState()
    return if (state.format() == colorFormat) original else cache.getOrPut(original to colorFormat) {
        SceneRenderPipeline.builder(net.minecraft.client.renderer.RenderPipelines.PARTICLE_SNIPPET)
            .withLocation(net.minecraft.resources.Identifier.fromNamespaceAndPath("particledrawing",
                "external_opaque/${original.location.namespace}/${original.location.path}/${colorFormat.name.lowercase()}"))
            .withColorTargetState(SceneColorTargetState(state.blendFunction(), colorFormat, state.writeMask()))
            .build()
    }
}

private class BorrowedColor(
    id: Int, width: Int, height: Int, format: SceneGpuFormat, private val cache: SceneGlFramebufferCache,
) : SceneGlTexture(
    SceneGpuTexture.USAGE_RENDER_ATTACHMENT or SceneGpuTexture.USAGE_COPY_SRC,
    "Iris final particle color", format, width, height, 1, 1, id, cache,
) {
    private val framebuffers = mutableSetOf<SceneGlFramebufferKey>()

    override fun addAssociatedFbo(key: SceneGlFramebufferKey) { framebuffers.add(key) }
    override fun removeAssociatedFbo(key: SceneGlFramebufferKey) { framebuffers.remove(key) }
    override fun close() {
        while (framebuffers.isNotEmpty()) cache.destroyFbo(framebuffers.first())
    }
}

private val cacheField by lazy {
    SceneGlTexture::class.java.declaredFields.firstOrNull {
        it.type == SceneGlFramebufferCache::class.java && it.trySetAccessible()
    }
}

internal fun sceneGlId(texture: SceneGpuTexture): Int? = (texture as? SceneGlTexture)?.glId()

internal fun borrowSceneTexture(reference: SceneGpuTexture, id: Int, width: Int, height: Int, format: SceneGpuFormat, color: Boolean): SceneGpuTexture? {
    val cache = cacheField?.get(reference) as? SceneGlFramebufferCache ?: return null
    if (color) return BorrowedColor(id, width, height, format, cache)
    return object : SceneGlTexture(SceneGpuTexture.USAGE_TEXTURE_BINDING, "Distant Horizons depth", format, width, height, 1, 1, id, cache) {
        override fun close() = Unit
    }
}

internal fun releaseBorrowedSceneTexture(texture: SceneGpuTexture) = texture.close()
