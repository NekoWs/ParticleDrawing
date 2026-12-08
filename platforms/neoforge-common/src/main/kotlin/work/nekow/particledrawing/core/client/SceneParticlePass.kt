package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexSorting
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.StagedVertexBuffer
import net.minecraft.resources.Identifier
import org.lwjgl.opengl.ARBDirectStateAccess
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11C
import org.lwjgl.opengl.GL14C
import org.lwjgl.opengl.GL45C
import org.lwjgl.system.MemoryStack
import work.nekow.particledrawing.ParticleDrawing
import java.util.Optional
import java.util.OptionalDouble

/** 在世界合成后绘制场景材质与穿透方块的粒子。 */
object SceneParticlePass {
    private val vertexFormat = SceneVertexFormat.builder(0)
        .addAttribute("Position", SceneGpuFormat.RGB32_FLOAT)
        .addAttribute("UV0", SceneGpuFormat.RG32_FLOAT)
        .addAttribute("Color", SceneGpuFormat.RGBA8_UNORM)
        .addAttribute("UV2", SceneGpuFormat.RG16_SINT)
        .addAttribute("UV1", SceneGpuFormat.RG16_SINT)
        .build()
    private val sceneLayout = sceneSamplerLayout()
    private val shader = Identifier.fromNamespaceAndPath("particledrawing", "core/scene_particle")
    private data class PipelineKey(
        val additive: Boolean,
        val zeroToOne: Boolean,
        val throughBlocks: Boolean,
        val colorFormat: SceneGpuFormat,
        val emission: Boolean = false,
    )

    private fun buildPipeline(key: PipelineKey): SceneRenderPipeline = SceneRenderPipeline.builder()
        .withLocation(Identifier.fromNamespaceAndPath("particledrawing",
            "scene_particle_${if (key.additive) "additive" else "alpha"}_${if (key.zeroToOne) "zo" else "no"}" +
                (if (key.throughBlocks) "_through_blocks" else "") + if (key.emission) "_emission" else ""))
        .withVertexShader(shader)
        .withFragmentShader(shader)
        .withShaderDefine("PD_ZERO_TO_ONE", if (key.zeroToOne) 1 else 0)
        .withShaderDefine("PD_EMISSION", if (key.emission) 1 else 0)
        .withBindGroupLayout(BindGroupLayouts.GLOBALS)
        .withBindGroupLayout(BindGroupLayouts.PROJECTION)
        .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
        .withBindGroupLayout(BindGroupLayouts.FOG)
        .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER2)
        .withBindGroupLayout(sceneLayout)
        .withVertexBinding(0, vertexFormat)
        .withPrimitiveTopology(SceneTopology.QUADS)
        .withDepthStencilState(SceneDepthStencilState(
            if (key.throughBlocks) SceneCompareOp.ALWAYS_PASS else SceneCompareOp.GREATER_THAN_OR_EQUAL, false,
        ))
        .withColorTargetState(SceneColorTargetState(
            Optional.of(when {
                key.emission -> SceneBlendFunction.ADDITIVE
                key.additive -> SceneBlendFunction.LIGHTNING
                else -> SceneBlendFunction.TRANSLUCENT
            }),
            key.colorFormat, SceneColorTargetState.WRITE_ALL,
        ))
        .withCull(false)
        .build()

    private val pipelines = hashMapOf<PipelineKey, SceneRenderPipeline>()
    private val opaqueColorPipelines = hashMapOf<Pair<SceneRenderPipeline, SceneGpuFormat>, SceneRenderPipeline>()

    private data class Draw(
        val layer: SingleQuadParticle.Layer, val vertices: StagedVertexBuffer.Draw, val throughBlocks: Boolean,
        val material: work.nekow.particledrawing.api.ParticleSceneMaterial,
    )
    private val scene = ParticleSceneBuffers()
    private val bloom = ParticleBloom()
    private var vertices: StagedVertexBuffer? = null
    private var opaqueVertices: StagedVertexBuffer? = null
    private var savedWorldDepth: SceneTextureView? = null
    private var worldDepthPreserved = false
    private val viewportDepthPipelines = hashMapOf<SceneGpuFormat, SceneRenderPipeline>()

    private fun needsWorldDepth(): Boolean =
        !SceneParticleQuads.opaqueWorld.isEmpty ||
            (!ShaderCompat.legacyPipelines() && ParticleInstanceDraws.hasDraws()) || ParticleOitPass.hasDraws() ||
            SceneParticleQuads.batches.any { (batch, state) ->
                !state.isEmpty && (!batch.throughBlocks || batch.material.depthFade > 0f || batch.material.distortion > 0f)
            }

    @JvmStatic fun preserveWorldDepth() {
        if (!needsWorldDepth()) return
        copyWorldDepth(Minecraft.getInstance().gameRenderer.mainRenderTarget())
        worldDepthPreserved = true
    }

    private fun copyWorldDepth(
        target: RenderTarget, mapping: ShaderDepthViewport.Mapping = ShaderDepthViewport.current(),
    ): SceneTextureView {
        val depth = requireNotNull(target.depthTexture)
        val device = RenderSystem.getDevice()
        val saved = savedWorldDepth?.takeIf {
            it.getWidth(0) == target.width && it.getHeight(0) == target.height && it.texture().format == depth.format
        } ?: run {
            closeWorldDepth()
            val copy = device.createTexture({ "Particle world depth" },
                SceneGpuTexture.USAGE_COPY_SRC or SceneGpuTexture.USAGE_COPY_DST or SceneGpuTexture.USAGE_RENDER_ATTACHMENT,
                depth.format, target.width, target.height, 1, 1)
            device.createTextureView(copy).also { savedWorldDepth = it }
        }
        val encoder = device.createCommandEncoder()
        if (mapping == ShaderDepthViewport.identity) {
            encoder.copyTextureToTexture(depth, saved.texture(), 0, 0, 0, 0, 0, target.width, target.height)
        } else {
            val color = requireNotNull(target.colorTextureView)
            val pipeline = viewportDepthPipelines.getOrPut(color.texture().format) {
                particleDepthPipeline(color.texture().format)
                    .withLocation(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "viewport_depth"))
                    .withVertexShader("core/screenquad")
                    .withFragmentShader(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "core/viewport_depth"))
                    .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
                    .withBindGroupLayout(SceneBindGroupLayout.builder()
                        .withUniform("PDDepthViewport", SceneUniformType.UNIFORM_BUFFER).build())
                    .withPrimitiveTopology(SceneTopology.TRIANGLES)
                    .withDepthStencilState(SceneDepthStencilState(SceneCompareOp.ALWAYS_PASS, true))
                    .withCull(false)
                    .build()
            }
            val transform = MemoryStack.stackPush().use { stack ->
                val data = stack.calloc(16)
                data.putFloat(0, mapping.scale.x).putFloat(4, mapping.scale.y)
                    .putFloat(8, mapping.offsetX).putFloat(12, mapping.offsetY)
                encoder.transientMemory().uploadGpu(data, device.deviceInfo.limits().minUniformOffsetAlignment().toLong(),
                    SceneGpuBuffer.USAGE_UNIFORM)
            }
            encoder.particleDepthPass(color, saved).use { pass ->
                pass.useScenePipeline(pipeline)
                pass.setUniform("PDDepthViewport", transform)
                pass.bindSceneTexture("InSampler", requireNotNull(target.depthTextureView),
                    RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.NEAREST))
                pass.draw(3, 1, 0, 0)
            }
        }
        return saved
    }

    @JvmStatic fun render() = render(null)

    @JvmStatic fun renderIrisFinal(textureId: Int): Boolean {
        if (!hasDraws()) return false
        val target = Minecraft.getInstance().gameRenderer.mainRenderTarget()
        val color = IrisParticleColor.view(textureId, target) ?: return false
        render(color)
        return true
    }

    private fun hasDraws(): Boolean = !SceneParticleQuads.opaqueWorld.isEmpty ||
        ParticleInstanceDraws.hasDraws() || ParticleOitPass.hasDraws() ||
        SceneParticleQuads.batches.values.any { !it.isEmpty }

    private fun render(irisColor: SceneTextureView?) {
        val batches = SceneParticleQuads.batches
        if (!hasDraws()) return
        val mc = Minecraft.getInstance()
        val target = mc.gameRenderer.mainRenderTarget()
        val color = irisColor ?: requireNotNull(target.colorTextureView)
        val worldDepth = requireNotNull(target.depthTextureView)
        val distant = if (needsWorldDepth()) DistantTerrainDepth.current() else null
        val distantView = distant?.let {
            it.textureView as? SceneTextureView ?: ParticleDistantDepthPass.view(it.textureId, worldDepth)
        }?.takeUnless { it.isClosed || it.texture() === worldDepth.texture() }
        val mapping = if (worldDepthPreserved) ShaderDepthViewport.identity else ShaderDepthViewport.current()
        val depth = when {
            worldDepthPreserved -> requireNotNull(savedWorldDepth)
            irisColor != null || distantView != null || !SceneParticleQuads.opaqueWorld.isEmpty ||
                mapping != ShaderDepthViewport.identity -> copyWorldDepth(target, mapping)
            else -> worldDepth
        }
        worldDepthPreserved = false
        if (distant != null && distantView != null) ParticleDistantDepthPass.merge(distant, distantView, color, depth)
        renderOpaqueWorld(mc, color, depth)
        ParticleInstancePass.render(color, depth)
        ParticleOitPass.render(color, depth)
        if (batches.isEmpty()) return
        val staged = vertices ?: StagedVertexBuffer({ "Particle scene vertices" }, 16384).also { vertices = it }
        val draws = arrayListOf<Draw>()
        for ((batch, state) in batches.entries.sortedBy { it.key.throughBlocks }) {
            if (state.isEmpty) continue
            for (layer in state.layers()) {
                val draw = staged.appendDraw(vertexFormat, SceneTopology.QUADS, VertexSorting.DISTANCE_TO_ORIGIN)
                state.buildLayer(layer, SceneParticleVertices(staged.getVertexBuilder(draw), batch.material))
                draws += Draw(layer, draw, batch.throughBlocks, batch.material)
            }
        }
        if (draws.isEmpty()) return
        staged.upload()
        val stages = draws.groupBy { it.throughBlocks to (it.material.distortion > 0f) }
        var depthCaptured = false
        fun captureScene(sampleColor: Boolean, sampleDepth: Boolean) {
            val copyDepth = sampleDepth && !depthCaptured
            if (sampleColor || copyDepth) scene.capture(target, color.texture(), depth.texture(), sampleColor, copyDepth)
            // The material and emission passes only read the depth attachment.
            depthCaptured = depthCaptured || copyDepth
        }
        for ((key, stage) in stages.toSortedMap(compareBy({ it.first }, { it.second }))) {
            val sampleColor = key.second
            val sampleDepth = sampleColor || stage.any { it.material.depthFade > 0f }
            captureScene(sampleColor, sampleDepth)
            renderMaterials(mc, staged, stage, color, depth, emissive = false, sampleColor, sampleDepth)
        }
        if (work.nekow.particledrawing.config.ParticleDrawingConfig.CLIENT.particleBloom.get()) {
            val emitters = draws.filter { it.material.emission > 0f }
            if (emitters.isNotEmpty()) {
                val sampleDepth = emitters.any { it.material.depthFade > 0f }
                captureScene(sampleColor = false, sampleDepth)
                val emission = bloom.emission(color.getWidth(0), color.getHeight(0))
                renderMaterials(mc, staged, emitters, emission, depth, emissive = true, sampleColor = false, sampleDepth)
                bloom.composite(color)
            }
        }
    }

    private fun renderMaterials(
        mc: Minecraft, staged: StagedVertexBuffer, draws: List<Draw>, color: SceneTextureView,
        depth: SceneTextureView, emissive: Boolean, sampleColor: Boolean, sampleDepth: Boolean,
    ) {
        val transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy())
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.LINEAR)
        val zeroToOne = RenderSystem.getDevice().deviceInfo.isZZeroToOne
        RenderSystem.getDevice().createCommandEncoder().createRenderPass(
            { if (emissive) "Accumulate particle emission" else "Particle scene materials" }, color,
            if (emissive) Optional.of(org.joml.Vector4f()) else Optional.empty(), depth, OptionalDouble.empty(),
        ).use { pass ->
            RenderSystem.bindDefaultUniforms(pass)
            pass.setUniform("DynamicTransforms", transforms)
            val lightmap = mc.gameRenderer.lightmap()
            pass.bindSceneTexture("Sampler2", lightmap, sampler)
            // Unsampled bindings still require a valid texture distinct from the pass attachments.
            scene.bind(pass, lightmap, sampleColor, sampleDepth)
            for ((layer, draw, throughBlocks) in draws) {
                val info = staged.getExecuteInfo(draw) ?: continue
                val key = PipelineKey(layer.pipeline() === ADDITIVE_PARTICLE, zeroToOne, throughBlocks, color.texture().format, emissive)
                val pipeline = pipelines.getOrPut(key) { buildPipeline(key) }
                val texture = mc.textureManager.getTexture(layer.textureAtlasLocation())
                pass.useScenePipeline(pipeline)
                pass.bindSceneTexture("Sampler0", texture.textureView, texture.sampler)
                pass.setVertexBuffer(0, info.vertexBuffer().slice())
                pass.setIndexBuffer(info.indexBuffer(), info.indexType())
                pass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0)
            }
        }
    }

    private fun renderOpaqueWorld(mc: Minecraft, color: SceneTextureView, depth: SceneTextureView) {
        val quads = SceneParticleQuads.opaqueWorld
        if (quads.isEmpty) return
        val staged = opaqueVertices ?: StagedVertexBuffer({ "Opaque particle vertices" }, 16384).also { opaqueVertices = it }
        val draws = quads.layers().associateWith { layer ->
            staged.appendDraw(DefaultVertexFormat.PARTICLE, SceneTopology.QUADS).also { draw ->
                quads.buildLayer(layer, staged.getVertexBuilder(draw))
            }
        }
        staged.upload()
        val transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy())
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.NEAREST)
        RenderSystem.getDevice().createCommandEncoder().createRenderPass(
            { "Opaque particles against distant terrain" }, color, Optional.empty(), depth, OptionalDouble.empty(),
        ).use { pass ->
            RenderSystem.bindDefaultUniforms(pass)
            pass.setUniform("DynamicTransforms", transforms)
            pass.bindSceneTexture("Sampler2", mc.gameRenderer.lightmap(), sampler)
            for ((layer, draw) in draws) {
                val info = staged.getExecuteInfo(draw) ?: continue
                val texture = mc.textureManager.getTexture(layer.textureAtlasLocation())
                val original = layer.pipeline()
                val colorFormat = color.texture().format
                val state = original.particleColorState()
                val pipeline = if (state.format() == colorFormat) original else opaqueColorPipelines.getOrPut(original to colorFormat) {
                    SceneRenderPipeline.builder(RenderPipelines.PARTICLE_SNIPPET)
                        .withLocation(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID,
                            "external_opaque/${original.location.namespace}/${original.location.path}/${colorFormat.name.lowercase()}"))
                        .withColorTargetState(SceneColorTargetState(state.blendFunction(), colorFormat, state.writeMask()))
                        .build()
                }
                pass.useScenePipeline(pipeline)
                pass.bindSceneTexture("Sampler0", texture.textureView, texture.sampler)
                pass.setVertexBuffer(0, info.vertexBuffer().slice())
                pass.setIndexBuffer(info.indexBuffer(), info.indexType())
                pass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0)
            }
        }
    }

    @JvmStatic fun endFrame() {
        worldDepthPreserved = false
        if (!IrisFinalParticles.enabled()) IrisParticleColor.close()
        ParticleInstancePass.endFrame()
        ParticleOitPass.endFrame()
        SceneParticleQuads.reset()
        vertices?.endFrame()
        opaqueVertices?.endFrame()
    }

    @JvmStatic fun close() {
        ParticleInstancePass.close()
        ParticleOitPass.close()
        SceneParticleQuads.reset()
        vertices?.close()
        vertices = null
        opaqueVertices?.close()
        opaqueVertices = null
        scene.close()
        bloom.close()
        IrisParticleColor.close()
        closeWorldDepth()
        ParticleDistantDepthPass.close()
    }

    private fun closeWorldDepth() {
        val saved = savedWorldDepth ?: return
        saved.texture().close()
        saved.close()
        savedWorldDepth = null
    }
}

/** 仅持有 Iris 颜色纹理的视图和 PD 创建的帧缓冲对象。 */
private object IrisParticleColor {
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
    private val formats by lazy {
        SceneGpuFormat.entries
            .filter { it.name.endsWith("_UNORM") || it.name.endsWith("_SNORM") || it.name.endsWith("_FLOAT") }
            .filter { it.name.startsWith("RGB") || it == SceneGpuFormat.RG11B10_FLOAT }
            .associateBy(::sceneGlInternalFormat)
    }
    private var view: SceneTextureView? = null
    private var reportedFailure = false

    fun view(id: Int, main: RenderTarget): SceneTextureView? {
        val mainColor = main.colorTexture as? SceneGlTexture
            ?: return unavailable(id, "world color is ${main.colorTexture?.javaClass?.name}")
        if (id <= 0 || id == mainColor.glId() || !GL11C.glIsTexture(id)) {
            return unavailable(id, "not an external OpenGL color texture (world color ${mainColor.glId()})")
        }
        val caps = GL.getCapabilities()
        val direct = caps.OpenGL45 || caps.GL_ARB_direct_state_access
        val oldBinding = if (direct) 0 else
            GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D).also { GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, id) }
        fun parameter(name: Int): Int = when {
            caps.OpenGL45 -> GL45C.glGetTextureLevelParameteri(id, 0, name)
            caps.GL_ARB_direct_state_access -> ARBDirectStateAccess.glGetTextureLevelParameteri(id, 0, name)
            else -> GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, name)
        }
        val format = try {
            val width = parameter(GL11C.GL_TEXTURE_WIDTH)
            val height = parameter(GL11C.GL_TEXTURE_HEIGHT)
            val internalFormat = parameter(GL11C.GL_TEXTURE_INTERNAL_FORMAT)
            if (width != main.width || height != main.height || internalFormat !in formats) {
                return unavailable(id,
                    "${width}x$height format 0x${internalFormat.toString(16)}, world ${main.width}x${main.height}")
            }
            formats.getValue(internalFormat)
        } finally {
            if (!direct) GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, oldBinding)
        }
        val current = view
        val texture = current?.texture() as? BorrowedColor
        if (texture?.glId() == id && texture.format == format &&
            current.getWidth(0) == main.width && current.getHeight(0) == main.height) return current
        val cache = cacheField?.get(mainColor) as? SceneGlFramebufferCache
            ?: return unavailable(id, "world framebuffer cache unavailable")
        close()
        return RenderSystem.getDevice().createTextureView(BorrowedColor(id, main.width, main.height, format, cache))
            .also { view = it }
    }

    private fun unavailable(id: Int, reason: String): SceneTextureView? {
        if (!reportedFailure) {
            reportedFailure = true
            LogUtils.getLogger().warn("[PD-compat] Cannot draw into Iris final color {}: {}", id, reason)
        }
        return null
    }

    fun close() {
        val previous = view ?: return
        view = null
        val texture = previous.texture()
        previous.close()
        texture.close()
    }
}

/** 将 Iris 管理的远景深度换算到粒子使用的世界投影。 */
private object ParticleDistantDepthPass {
    private val framebufferCache by lazy {
        SceneGlTexture::class.java.declaredFields.firstOrNull {
            it.type == SceneGlFramebufferCache::class.java && it.trySetAccessible()
        }.also { field ->
            if (field == null) LogUtils.getLogger().warn("[PD-compat] Cannot wrap the Iris Distant Horizons depth texture")
        }
    }
    private val pipelines = hashMapOf<SceneGpuFormat, SceneRenderPipeline>()

    private fun pipeline(format: SceneGpuFormat): SceneRenderPipeline = pipelines.getOrPut(format) {
        particleDepthPipeline(format)
            .withLocation(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "distant_depth"))
            .withVertexShader("core/screenquad")
            .withFragmentShader(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "core/distant_depth"))
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
            .withBindGroupLayout(SceneBindGroupLayout.builder()
                .withUniform("PDDistantProjection", SceneUniformType.UNIFORM_BUFFER).build())
            .withPrimitiveTopology(SceneTopology.TRIANGLES)
            .withDepthStencilState(SceneDepthStencilState(SceneCompareOp.GREATER_THAN_OR_EQUAL, true))
            .withCull(false)
            .build()
    }

    // DH 拥有 OpenGL 纹理。这个包装只用于采样，不注册 framebuffer，不销毁纹理。
    private class BorrowedDepth(id: Int, width: Int, height: Int, cache: SceneGlFramebufferCache) : SceneGlTexture(
        SceneGpuTexture.USAGE_TEXTURE_BINDING, "Distant Horizons depth", SceneGpuFormat.D32_FLOAT,
        width, height, 1, 1, id, cache,
    ) {
        override fun close() = Unit
    }

    private var inputView: SceneTextureView? = null
    private var targetWidth = 0
    private var targetHeight = 0

    fun view(textureId: Int, worldDepth: SceneTextureView): SceneTextureView? {
        if (textureId <= 0) return null
        val worldTexture = worldDepth.texture() as? SceneGlTexture ?: return null
        if (textureId == worldTexture.glId() || !GL11C.glIsTexture(textureId)) return null
        val width = worldDepth.getWidth(0)
        val height = worldDepth.getHeight(0)
        val current = inputView
        if ((current?.texture() as? BorrowedDepth)?.glId() == textureId && targetWidth == width && targetHeight == height) {
            return current
        }
        val cache = framebufferCache?.get(worldTexture) as? SceneGlFramebufferCache ?: return null
        close()
        val caps = GL.getCapabilities()
        val boundTexture = if (caps.OpenGL45 || caps.GL_ARB_direct_state_access) 0 else {
            GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D).also { GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, textureId) }
        }
        try {
            fun parameter(key: Int): Int = when {
                caps.OpenGL45 -> GL45C.glGetTextureLevelParameteri(textureId, 0, key)
                caps.GL_ARB_direct_state_access -> ARBDirectStateAccess.glGetTextureLevelParameteri(textureId, 0, key)
                else -> GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, key)
            }
            if (parameter(GL14C.GL_TEXTURE_DEPTH_SIZE) <= 0) return null
            val depthWidth = parameter(GL11C.GL_TEXTURE_WIDTH)
            val depthHeight = parameter(GL11C.GL_TEXTURE_HEIGHT)
            if (depthWidth <= 0 || depthHeight <= 0) return null
            targetWidth = width
            targetHeight = height
            val borrowed = BorrowedDepth(textureId, depthWidth, depthHeight, cache)
            return RenderSystem.getDevice().createTextureView(borrowed).also { inputView = it }
        } finally {
            if (!caps.OpenGL45 && !caps.GL_ARB_direct_state_access) {
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, boundTexture)
            }
        }
    }

    fun merge(frame: DistantTerrainDepth.Frame, source: SceneTextureView, color: SceneTextureView, target: SceneTextureView) {
        val device = RenderSystem.getDevice()
        val encoder = device.createCommandEncoder()
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.NEAREST)
        val alignment = device.deviceInfo.limits().minUniformOffsetAlignment().toLong()
        val projection = MemoryStack.stackPush().use { stack ->
            val sourceConvention = (if (frame.reversed) 1f else 0f) + (if (frame.zeroToOne) 2f else 0f)
            val values = stack.malloc(16)
                .putFloat(frame.projection.m22()).putFloat(frame.projection.m32())
                .putFloat(sourceConvention)
                .putFloat(if (device.deviceInfo.isZZeroToOne) 1f else 0f).flip()
            encoder.transientMemory().uploadGpu(values, alignment, SceneGpuBuffer.USAGE_UNIFORM)
        }
        encoder.particleDepthPass(color, target).use { pass ->
            pass.useScenePipeline(pipeline(color.texture().format))
            RenderSystem.bindDefaultUniforms(pass)
            pass.setUniform("PDDistantProjection", projection)
            pass.bindSceneTexture("InSampler", source, sampler)
            pass.draw(3, 1, 0, 0)
        }
    }

    fun close() {
        inputView?.close()
        inputView = null
    }
}
