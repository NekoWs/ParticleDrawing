package work.nekow.particledrawing.core.client


internal typealias SceneGpuFormat = com.mojang.blaze3d.GpuFormat
internal typealias SceneBindGroupLayout = com.mojang.blaze3d.pipeline.BindGroupLayout
internal typealias SceneBlendFunction = com.mojang.blaze3d.pipeline.BlendFunction
internal typealias SceneColorTargetState = com.mojang.blaze3d.pipeline.ColorTargetState
internal typealias SceneCompareOp = com.mojang.blaze3d.platform.CompareOp
internal typealias SceneDepthStencilState = com.mojang.blaze3d.pipeline.DepthStencilState
internal typealias SceneTopology = com.mojang.blaze3d.PrimitiveTopology
internal typealias SceneRenderPipeline = com.mojang.blaze3d.pipeline.RenderPipeline
internal typealias SceneFilterMode = com.mojang.blaze3d.textures.FilterMode
internal typealias SceneVertexFormat = com.mojang.blaze3d.vertex.VertexFormat
internal typealias SceneRenderPass = com.mojang.blaze3d.systems.RenderPass
internal typealias SceneCommandEncoder = com.mojang.blaze3d.systems.CommandEncoder
internal typealias SceneUniformType = com.mojang.blaze3d.shaders.UniformType
internal typealias SceneGlTexture = com.mojang.blaze3d.opengl.GlTexture
internal typealias SceneGlFramebufferCache = com.mojang.blaze3d.opengl.FrameBufferCache
internal typealias SceneGlFramebufferKey = com.mojang.blaze3d.opengl.FrameBufferCache.CacheKey
internal typealias SceneGpuTexture = com.mojang.blaze3d.textures.GpuTexture
internal typealias SceneTextureView = com.mojang.blaze3d.textures.GpuTextureView
internal typealias SceneSampler = com.mojang.blaze3d.textures.GpuSampler
internal typealias SceneGpuBuffer = com.mojang.blaze3d.buffers.GpuBuffer
internal typealias SceneGpuBufferSlice = com.mojang.blaze3d.buffers.GpuBufferSlice

internal fun sceneSamplerLayout(): SceneBindGroupLayout =
    SceneBindGroupLayout.builder().withSampler("SceneDepth").withSampler("SceneColor").build()

internal fun particleInstanceLayout(): SceneBindGroupLayout = SceneBindGroupLayout.builder()
    .withSampler("Sampler0")
    .withSampler("Sampler2")
    .withUniform("PDInstances", com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER)
    .withUniform("PDFrame", com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER)
    .build()

internal fun SceneRenderPass.useScenePipeline(pipeline: SceneRenderPipeline) = setPipeline(pipeline)

internal fun SceneRenderPass.bindSceneTexture(name: String, texture: SceneTextureView, sampler: SceneSampler) =
    bindTexture(name, texture, sampler)

internal fun sceneGlInternalFormat(format: SceneGpuFormat): Int = com.mojang.blaze3d.opengl.GlConst.toGlInternalId(format)

internal fun SceneRenderPipeline.particleColorState(): SceneColorTargetState = requireNotNull(colorTargetState)

internal fun SceneCommandEncoder.particleDepthPass(color: SceneTextureView, depth: SceneTextureView): SceneRenderPass =
    createRenderPass(com.mojang.blaze3d.systems.RenderPassDescriptor.create { "Particle world depth" }
        .withColorAttachment(color)
        .withDepthAttachment(depth)
        .withRenderArea(com.mojang.blaze3d.systems.RenderPass.RenderArea(0, 0, depth.getWidth(0), depth.getHeight(0))))

// 26.2 requires a color attachment. Load it with all color writes masked off.
internal fun particleDepthPipeline(format: SceneGpuFormat) = SceneRenderPipeline.builder()
    .withColorTargetState(SceneColorTargetState(java.util.Optional.empty(), format, 0))

internal fun useWeightedParticleTransparency(): Boolean = !ShaderCompat.legacyPipelines()

internal fun createFloatParticleTarget(label: String, width: Int, height: Int, format: SceneGpuFormat) =
    com.mojang.blaze3d.pipeline.TextureTarget(label, width, height, false, format)
