package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import work.nekow.particledrawing.platform.LoaderPlatform

internal const val PARTICLE_FULLSCREEN_VERTEX_SHADER = "core/screentriangle"

internal typealias SceneGpuFormat = com.mojang.renderpearl.api.GpuFormat
internal typealias SceneBindGroupLayout = com.mojang.renderpearl.api.pipeline.BindGroupLayout
internal typealias SceneBlendFunction = com.mojang.renderpearl.api.pipeline.BlendFunction
internal typealias SceneColorTargetState = com.mojang.renderpearl.api.pipeline.ColorTargetState
internal typealias SceneCompareOp = com.mojang.renderpearl.api.pipeline.CompareOp
internal typealias SceneDepthStencilState = com.mojang.renderpearl.api.pipeline.DepthStencilState
internal typealias SceneTopology = com.mojang.renderpearl.api.pipeline.PrimitiveTopology
internal typealias SceneRenderPipeline = com.mojang.blaze3d.pipeline.RenderPipeline
internal typealias SceneFilterMode = com.mojang.renderpearl.api.textures.FilterMode
internal typealias SceneVertexFormat = com.mojang.blaze3d.vertex.VertexFormat
internal typealias SceneRenderPass = com.mojang.renderpearl.api.commands.RenderPass
internal typealias SceneCommandEncoder = com.mojang.renderpearl.api.commands.CommandEncoder
internal typealias SceneUniformType = com.mojang.renderpearl.api.pipeline.UniformType
internal typealias SceneGlFramebufferCache = com.mojang.renderpearl.backend.opengl.FrameBufferCache
internal typealias SceneGlFramebufferKey = com.mojang.renderpearl.backend.opengl.FrameBufferCache.CacheKey
internal typealias SceneGpuTexture = com.mojang.renderpearl.api.textures.GpuTexture
internal typealias SceneTextureHandle = net.minecraft.client.renderer.texture.TextureHandle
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

internal fun sceneQuadTexelLimit(): Long = RenderSystem.getDevice().deviceInfo.limits().maxTexelBufferElements().toLong()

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
    setPipeline(RenderSystem.getCompiledPipeline(pipeline, activeSubpass()))

internal fun SceneRenderPass.bindSceneTexture(name: String, texture: SceneTextureView, sampler: SceneSampler) =
    setUniform(name, texture, sampler)

internal fun sceneGlInternalFormat(format: SceneGpuFormat): Int = com.mojang.renderpearl.backend.opengl.GlConst.toGlInternalId(format)

internal fun SceneRenderPipeline.particleColorState(): SceneColorTargetState = requireNotNull(colorTargetStates.single())

@Suppress("UNUSED_PARAMETER")
internal fun SceneCommandEncoder.particleDepthPass(color: SceneTextureView, depth: SceneTextureView): SceneRenderPass =
    createRenderPass({ "Particle world depth" }, sceneLayout(null, depth), depth)

@Suppress("UNUSED_PARAMETER")
internal fun particleDepthPipeline(format: SceneGpuFormat) = SceneRenderPipeline.builder()

internal fun useWeightedParticleTransparency(): Boolean =
    !ShaderCompat.legacyPipelines() &&
        (LoaderPlatform.preferWeightedParticleTransparency || ShaderCompat.postShaderParticles() ||
            (DistantTerrainDepth.enabled && Minecraft.getInstance().gameRenderer.useImprovedTransparency()))

internal fun createFloatParticleTarget(label: String, width: Int, height: Int, format: SceneGpuFormat) =
    com.mojang.blaze3d.pipeline.TextureTarget(label, width, height, format, null)

internal fun opaqueScenePipeline(original: SceneRenderPipeline, colorFormat: SceneGpuFormat, cache: MutableMap<Pair<SceneRenderPipeline, SceneGpuFormat>, SceneRenderPipeline>): SceneRenderPipeline = original

private typealias PassLayout = com.mojang.renderpearl.api.pipeline.RenderPassLayout
private val layouts = mutableMapOf<Pair<SceneGpuFormat?, SceneGpuFormat?>, PassLayout>()
private fun sceneLayout(color: SceneTextureView?, depth: SceneTextureView?): PassLayout {
    val formats = color?.texture()?.format to depth?.texture()?.format
    return layouts.getOrPut(formats) {
        val (c, d) = formats
        when {
            c == null -> PassLayout.simple("Particle depth", requireNotNull(d))
            d == null -> PassLayout.simple("Particle color", c)
            else -> PassLayout.simple("Particle color and depth", c, d)
        }
    }
}

internal fun SceneCommandEncoder.createRenderPass(
    label: java.util.function.Supplier<String>, color: SceneTextureView, clear: java.util.Optional<org.joml.Vector4fc>,
    depth: SceneTextureView? = null, clearDepth: java.util.OptionalDouble = java.util.OptionalDouble.empty(),
): SceneRenderPass {
    val layout = sceneLayout(color, depth)
    return if (depth == null) createRenderPass(label, layout, color, clear)
    else createRenderPass(label, layout, color, clear, depth, clearDepth)
}

internal fun SceneColorTargetState(blend: java.util.Optional<SceneBlendFunction>, format: SceneGpuFormat, mask: Int) =
    SceneColorTargetState(blend, mask)

internal val SceneTextureHandle.textureView get() = textureView()
internal val SceneTextureHandle.sampler get() = sampler()
internal fun net.minecraft.client.particle.SingleQuadParticle.Layer.pipeline() = requireNotNull(pipelineProvider().apply(null))

// 26.4 keeps native OpenGL texture wrappers package-private. Only Iris supplies external GL names.
private class ExternalGlAccess {
    val type = Class.forName("com.mojang.renderpearl.backend.opengl.GlTexture")
    val device = type.getDeclaredField("device").apply { isAccessible = true }
    val cache = type.getDeclaredField("frameBufferCache").apply { isAccessible = true }
    val id = type.getDeclaredField("id").apply { isAccessible = true }
    val fbos = type.getDeclaredField("fboKeys").apply { isAccessible = true }
    val constructor = type.declaredConstructors.single().apply { isAccessible = true }
}

private val externalGlAccess by lazy { runCatching { ExternalGlAccess() }.getOrNull() }

internal fun sceneGlId(texture: SceneGpuTexture): Int? =
    externalGlAccess?.takeIf { it.type.isInstance(texture) }?.id?.getInt(texture)

internal fun borrowSceneTexture(reference: SceneGpuTexture, id: Int, width: Int, height: Int, format: SceneGpuFormat, color: Boolean): SceneGpuTexture? {
    val gl = externalGlAccess?.takeIf { it.type.isInstance(reference) } ?: return null
    val usage = if (color) SceneGpuTexture.USAGE_RENDER_ATTACHMENT or SceneGpuTexture.USAGE_COPY_SRC else SceneGpuTexture.USAGE_TEXTURE_BINDING
    return gl.constructor.newInstance(gl.device.get(reference), usage, "External particle texture", format,
        width, height, 1, 1, id, gl.cache.get(reference)) as SceneGpuTexture
}

internal fun releaseBorrowedSceneTexture(texture: SceneGpuTexture) {
    val gl = requireNotNull(externalGlAccess)
    val cache = gl.cache.get(texture) as SceneGlFramebufferCache
    val keys = gl.fbos.get(texture) as List<*>
    // The framebuffer cache owns FBOs. Iris owns the texture name.
    keys.toList().forEach { cache.destroyFbo(it as SceneGlFramebufferKey) }
}
