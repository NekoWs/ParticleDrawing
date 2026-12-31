package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexSorting
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.StagedVertexBuffer
import net.minecraft.resources.Identifier
import org.joml.Vector4f
import org.joml.Vector4fc
import org.lwjgl.opengl.ARBDirectStateAccess
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11C
import org.lwjgl.opengl.GL14C
import org.lwjgl.opengl.GL45C
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.lighting.SpotlightBeams
import work.nekow.particledrawing.perf.ParticlePerf
import java.nio.ByteBuffer
import java.nio.IntBuffer
import java.util.Optional
import java.util.OptionalDouble

// Even a page of expanded models fits the minimum 65,536-texel buffer limit.
internal const val SCENE_QUAD_PAGE_CAPACITY = 7680
internal const val SCENE_QUAD_TEXTURE_SLOTS = 4

/** 各 draw 在渲染线程依次上传，复用一份直接内存。只在场景材质实际提交时分配。 */
internal class SceneQuadStaging {
    private var bytes: ByteBuffer? = null
    private var ints: IntBuffer? = null
    private val usage = SceneBufferUsage()

    fun reserve(words: Int): IntBuffer {
        val previous = bytes
        val size = words * Int.SIZE_BYTES
        if (previous == null || previous.capacity() < size) {
            val capacity = maxOf(4096, Integer.highestOneBit(size - 1) * 2)
            val next = if (previous == null) MemoryUtil.memAlloc(capacity)
                else MemoryUtil.memRealloc(previous.clear(), capacity)
            bytes = next
            ints = next.asIntBuffer()
        }
        val buffer = checkNotNull(ints)
        usage.record(words.toLong(), buffer.capacity().toLong())
        return buffer
    }

    fun view(words: Int): ByteBuffer = checkNotNull(bytes).clear().limit(words * Int.SIZE_BYTES)

    fun trim(frame: Long) {
        if (bytes != null && usage.expired(frame)) close()
    }

    fun close() {
        bytes?.let { MemoryUtil.memFree(it) }
        bytes = null
        ints = null
    }
}

internal interface SceneQuadBatch : VertexConsumer, SceneQuadReceiver {
    fun begin(order: SceneParticleOrder, draw: Int)
    fun material(material: ParticleSceneMaterial, textureSlot: Int, additive: Boolean)
    fun upload(indices: IntArray, count: Int, staging: SceneQuadStaging)
    val usage: SceneBufferUsage
    val pageCapacity: Int
    fun page(index: Int): SceneGpuBufferSlice
    fun close()
}

internal class SpotlightPipelines(val air: SceneRenderPipeline, val surface: SceneRenderPipeline)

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
    private val sceneInstancesLayout = sceneQuadInstanceLayout()
    internal val supportsSceneTexels get() = sceneInstancesLayout != null
    private val shader = Identifier.fromNamespaceAndPath("particledrawing", "core/scene_particle")
    private data class PipelineKey(
        val additive: Boolean,
        val zeroToOne: Boolean,
        val throughBlocks: Boolean,
        val colorFormat: SceneGpuFormat,
        val emission: Boolean = false,
        val opaque: Boolean = false,
        val instanced: Boolean = false,
    )

    private fun buildPipeline(key: PipelineKey): SceneRenderPipeline = SceneRenderPipeline.builder()
        .withLocation(Identifier.fromNamespaceAndPath("particledrawing",
            "scene_particle_${if (key.instanced) "premultiplied" else if (key.additive) "additive" else "alpha"}_${if (key.zeroToOne) "zo" else "no"}" +
                (if (key.throughBlocks) "_through_blocks" else "") +
                (if (key.emission) "_emission" else "") + (if (key.opaque) "_opaque" else "") +
                (if (key.instanced) "_instanced" else "")))
        .withVertexShader(shader)
        .withFragmentShader(shader)
        .withShaderDefine("PD_ZERO_TO_ONE", if (key.zeroToOne) 1 else 0)
        .withShaderDefine("PD_EMISSION", if (!key.emission) 0 else if (!key.instanced && key.additive) 2 else 1)
        .withBindGroupLayout(BindGroupLayouts.GLOBALS)
        .withBindGroupLayout(BindGroupLayouts.PROJECTION)
        .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
        .withBindGroupLayout(BindGroupLayouts.FOG)
        .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER2)
        .withBindGroupLayout(sceneLayout)
        .apply {
            if (key.instanced) {
                withShaderDefine("PD_SCENE_INSTANCED", 1)
                if (!key.opaque) withShaderDefine("PD_SCENE_PREMULTIPLIED", 1)
                withBindGroupLayout(checkNotNull(sceneInstancesLayout))
                withPrimitiveTopology(SceneTopology.TRIANGLES)
            } else {
                withVertexBinding(0, vertexFormat)
                withPrimitiveTopology(SceneTopology.QUADS)
            }
        }
        .withDepthStencilState(SceneDepthStencilState(
            if (key.throughBlocks) SceneCompareOp.ALWAYS_PASS else SceneCompareOp.GREATER_THAN_OR_EQUAL, key.opaque,
        ))
        .withColorTargetState(SceneColorTargetState(
            Optional.ofNullable(when {
                key.opaque -> null
                key.instanced -> SceneBlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA
                key.emission && key.additive -> SceneBlendFunction.ADDITIVE
                key.additive -> SceneBlendFunction.LIGHTNING
                else -> SceneBlendFunction.TRANSLUCENT
            }),
            key.colorFormat, SceneColorTargetState.WRITE_ALL,
        ))
        .withCull(false)
        .build()

    private val pipelines = Array(SceneGpuFormat.entries.size) { arrayOfNulls<SceneRenderPipeline>(64) }
    private val sceneTextureBindings = Array(SCENE_QUAD_TEXTURE_SLOTS) { "PDSceneTexture$it" }
    private val emissionClear = Optional.of<Vector4fc>(Vector4f())

    private fun pipeline(format: SceneGpuFormat, flags: Int): SceneRenderPipeline {
        val formats = pipelines[format.ordinal]
        return formats[flags] ?: buildPipeline(PipelineKey(
            flags and 1 != 0, flags and 2 != 0, flags and 4 != 0, format,
            flags and 8 != 0, flags and 16 != 0, flags and 32 != 0,
        )).also { formats[flags] = it }
    }
    private val opaqueColorPipelines = hashMapOf<Pair<SceneRenderPipeline, SceneGpuFormat>, SceneRenderPipeline>()

    private class Draw(val index: Int) {
        var additive = false
        val textures = arrayListOf<Identifier>()
        val resolvedTextures = arrayOfNulls<SceneTextureHandle>(SCENE_QUAD_TEXTURE_SLOTS)
        var vertices: StagedVertexBuffer.Draw? = null
        var throughBlocks = false
        var distortion = false
        var opaque = false
        var instances: SceneQuadBatch? = null
        var depthFade = false
        var emission = false

        fun clear() {
            textures.clear()
            resolvedTextures.fill(null)
            vertices = null
            instances = null
            depthFade = false
            emission = false
        }
    }

    private val draws = arrayListOf<Draw>()
    private var drawCount = 0
    private val instanceDraws = Array(4) { arrayListOf<Draw>() }
    private val solids = arrayListOf<SceneParticleOrder.Span>()
    private val solidStorage = arrayListOf<SceneParticleOrder.Span>()
    private val stages = Array(4) { arrayListOf<SceneParticleOrder.Span>() }
    private val emissionOrder = arrayListOf<SceneParticleOrder.Span>()

    private fun stageIndex(throughBlocks: Boolean, distortion: Boolean): Int =
        (if (throughBlocks) 2 else 0) + if (distortion) 1 else 0

    private fun clearDraws() {
        for (index in 0 until drawCount) draws[index].clear()
        drawCount = 0
        instanceDraws.forEach { it.clear() }
        solids.clear()
        stages.forEach { it.clear() }
        emissionOrder.clear()
    }

    private val scene = ParticleSceneBuffers()
    private val bloom = ParticleBloom()
    private var order = SceneParticleOrder()
    private val instanceStorage = arrayListOf<SceneQuadBatch?>()
    private val instanceStaging = SceneQuadStaging()
    private val perfLogger = LogUtils.getLogger()
    private var nextInstanceReport = 0L
    private var vertices: StagedVertexBuffer? = null
    private var opaqueVertices: StagedVertexBuffer? = null
    private val opaqueTextures = arrayListOf<SceneTextureHandle>()
    private var savedWorldDepth: SceneTextureView? = null
    private var worldDepthPreserved = false
    private val viewportDepthPipelines = hashMapOf<SceneGpuFormat, SceneRenderPipeline>()

    private var spotlights: List<SpotlightBeams.Beam> = emptyList()
    private var spotPipelines: SpotlightPipelines? = null
    private var spotVertices: StagedVertexBuffer? = null

    internal fun queueSpotlights(beams: List<SpotlightBeams.Beam>, pipelines: SpotlightPipelines) {
        spotlights = beams
        spotPipelines = pipelines
    }

    // 复用合成后的颜色和保留的世界深度，无需再拷贝场景颜色或分配全屏目标。
    private fun renderSpotlights(color: SceneTextureView, depth: SceneTextureView) {
        val pipelines = spotPipelines ?: return
        val staged = spotVertices ?: StagedVertexBuffer({ "Spotlight vertices" }, 16384).also { spotVertices = it }
        val pose = PoseStack().last()
        val surface = if (spotlights.any { it.field.patches.isNotEmpty() }) {
            staged.appendDraw(DefaultVertexFormat.POSITION_COLOR, SceneTopology.QUADS).also {
                SpotlightBeams.drawReceivers(spotlights, pose, staged.getVertexBuilder(it))
            }
        } else null
        val air = if (spotlights.any { it.air }) {
            staged.appendDraw(DefaultVertexFormat.POSITION_COLOR, SceneTopology.QUADS).also {
                SpotlightBeams.drawAir(spotlights, pose, staged.getVertexBuilder(it))
            }
        } else null
        if (surface == null && air == null) return
        staged.upload()
        val transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy())
        RenderSystem.getDevice().createCommandEncoder().createRenderPass(
            { "Particle spotlights" }, color, Optional.empty(), depth, OptionalDouble.empty(),
        ).use { pass ->
            RenderSystem.bindDefaultUniforms(pass)
            pass.setUniform("DynamicTransforms", transforms)
            fun submit(draw: StagedVertexBuffer.Draw?, pipeline: SceneRenderPipeline) {
                if (draw == null) return
                val info = staged.getExecuteInfo(draw) ?: return
                pass.useScenePipeline(pipeline)
                pass.setVertexBuffer(0, info.vertexBuffer().slice())
                pass.setIndexBuffer(info.indexBuffer(), info.indexType())
                ParticlePerf.draw()
                pass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0)
            }
            submit(surface, pipelines.surface)
            submit(air, pipelines.air)
        }
    }

    private fun needsWorldDepth(): Boolean = spotlights.isNotEmpty() ||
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
                    .withVertexShader(PARTICLE_FULLSCREEN_VERTEX_SHADER)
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
                ParticlePerf.draw()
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

    private fun hasDraws(): Boolean = spotlights.isNotEmpty() || !SceneParticleQuads.opaqueWorld.isEmpty ||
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
        renderSpotlights(color, depth)
        if (batches.isEmpty()) {
            ParticleInstancePass.render(color, depth)
            ParticleOitPass.render(color, depth)
            return
        }
        val staged = vertices ?: StagedVertexBuffer({ "Particle scene vertices" }, 16384).also { vertices = it }
        val view = RenderSystem.getModelViewStack()
        order.reset(-view.m02().toDouble(), -view.m12().toDouble(), -view.m22().toDouble())
        clearDraws()
        for ((batch, state) in batches) {
            if (state.isEmpty) continue
            for (layer in state.layers()) {
                val texture = layer.textureAtlasLocation()
                val additive = layer.pipeline() === ADDITIVE_PARTICLE
                val distortion = batch.material.distortion > 0f
                val groups = if (state.compactScene) instanceDraws[stageIndex(batch.throughBlocks, distortion)] else null
                var draw: Draw? = null
                if (groups != null) {
                    for (groupIndex in groups.indices) {
                        val group = groups[groupIndex]
                        if (texture in group.textures) {
                            draw = group
                            break
                        }
                    }
                    if (draw == null && groups.isNotEmpty()) {
                        draw = groups.last().takeIf { it.textures.size < SCENE_QUAD_TEXTURE_SLOTS }
                    }
                }
                if (draw == null) {
                    val index = order.addDraw(reuseIndices = groups != null)
                    draw = if (index < draws.size) draws[index] else Draw(index).also { draws.add(it) }
                    drawCount++
                    draw.additive = additive && groups == null
                    draw.throughBlocks = batch.throughBlocks
                    draw.distortion = distortion
                    draw.opaque = batch.opaque

                    if (groups != null) {
                        while (instanceStorage.size <= index) instanceStorage.add(null)
                        val instances = instanceStorage[index] ?: createSceneQuadInstances().also { instanceStorage[index] = it }
                        instances.begin(order, index)
                        draw.instances = instances
                        groups.add(draw)
                    } else {
                        draw.vertices = if (batch.opaque) staged.appendDraw(vertexFormat, SceneTopology.QUADS)
                        else staged.appendDraw(vertexFormat, SceneTopology.QUADS, VertexSorting { order.indices(index) })
                    }
                    if (batch.opaque) {
                        val slot = solids.size
                        val span = if (slot < solidStorage.size) solidStorage[slot] else
                            SceneParticleOrder.Span(index).also { solidStorage.add(it) }
                        span.draw = index
                        solids.add(span)
                    }
                }
                var textureSlot = draw.textures.indexOf(texture)
                if (textureSlot < 0) {
                    textureSlot = draw.textures.size
                    draw.textures.add(texture)
                }
                draw.depthFade = draw.depthFade || batch.material.depthFade > 0f
                draw.emission = draw.emission || batch.material.emission > 0f
                val instances = draw.instances
                instances?.material(batch.material, textureSlot, additive)
                val consumer = instances ?: staged.getVertexBuilder(checkNotNull(draw.vertices))
                state.buildLayer(layer, SceneParticleVertices(consumer, batch.material,
                    if (batch.opaque) null else order, draw.index))
            }
        }
        val ordered = ParticlePerf.measure(ParticlePerf.DEPTH_SORT) { order.sortSpans() }
        for (index in 0 until drawCount) {
            if (draws[index].vertices != null) {
                staged.upload()
                break
            }
        }
        for (index in 0 until drawCount) {
            draws[index].instances?.let {
                val count = order.quadCount(index)
                ParticlePerf.measure(ParticlePerf.INSTANCE_PACK) { it.upload(order.indices(index), count, instanceStaging) }
            }
        }
        if (ParticlePerf.enabled) {
            val now = System.nanoTime()
            if (now >= nextInstanceReport) {
                var quadCount = 0
                var texelPages = 0
                for (index in 0 until drawCount) {
                    val instances = draws[index].instances ?: continue
                    val count = order.quadCount(index)
                    quadCount += count
                    texelPages += (count + instances.pageCapacity - 1) / instances.pageCapacity
                }
                if (quadCount > 0) {
                    perfLogger.info("[PD-perf] sceneInstances={} texelPages={}", quadCount, texelPages)
                    nextInstanceReport = now + 1_000_000_000L
                }
            }
        }
        // TextureManager.getTexture may upload a resource on its first use.
        // Resolve the texture slots before any render pass is opened.
        for (index in 0 until drawCount) {
            val draw = draws[index]
            for (slot in draw.textures.indices) {
                draw.resolvedTextures[slot] = mc.textureManager.getTexture(draw.textures[slot])
            }
        }
        if (solids.isNotEmpty()) renderMaterials(mc, staged, solids, color, depth,
            emissive = false, sampleColor = false, sampleDepth = false)
        ParticleInstancePass.render(color, depth)
        ParticleOitPass.render(color, depth)
        if (drawCount == 0) return
        for (index in ordered.indices) {
            val range = ordered[index]
            val draw = draws[range.draw]
            stages[stageIndex(draw.throughBlocks, draw.distortion)].add(range)
        }
        var depthCaptured = false
        fun captureScene(sampleColor: Boolean, sampleDepth: Boolean) {
            val copyDepth = sampleDepth && !depthCaptured
            if (sampleColor || copyDepth) scene.capture(target, color.texture(), depth.texture(), sampleColor, copyDepth)
            // The material and emission passes only read the depth attachment.
            depthCaptured = depthCaptured || copyDepth
        }
        for (index in stages.indices) {
            val stage = stages[index]
            if (stage.isEmpty()) continue
            val sampleColor = index and 1 != 0
            var sampleDepth = sampleColor
            for (rangeIndex in stage.indices) {
                if (draws[stage[rangeIndex].draw].depthFade) {
                    sampleDepth = true
                    break
                }
            }
            captureScene(sampleColor, sampleDepth)
            renderMaterials(mc, staged, stage, color, depth, emissive = false, sampleColor, sampleDepth)
        }
        if (ParticleDrawingConfig.CLIENT.particleBloom.get()) {
            var hasEmission = false
            var sampleDepth = false
            for (index in 0 until drawCount) {
                hasEmission = hasEmission || draws[index].emission
                sampleDepth = sampleDepth || draws[index].depthFade
            }
            if (hasEmission) {
                captureScene(sampleColor = false, sampleDepth)
                val emission = bloom.emission(color.getWidth(0), color.getHeight(0))
                for (index in solids.indices) emissionOrder.add(solids[index])
                // Keep exact depth order within each of the two through-blocks groups.
                for (index in ordered.indices) {
                    val range = ordered[index]
                    if (!draws[range.draw].throughBlocks) emissionOrder.add(range)
                }
                for (index in ordered.indices) {
                    val range = ordered[index]
                    if (draws[range.draw].throughBlocks) emissionOrder.add(range)
                }
                renderMaterials(mc, staged, emissionOrder, emission, depth, emissive = true, sampleColor = false, sampleDepth)
                bloom.composite(color)
            }
        }
    }

    private fun renderMaterials(
        mc: Minecraft, staged: StagedVertexBuffer, ranges: List<SceneParticleOrder.Span>, color: SceneTextureView,
        depth: SceneTextureView, emissive: Boolean, sampleColor: Boolean, sampleDepth: Boolean,
    ) {
        val transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy())
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.LINEAR)
        val zeroToOne = RenderSystem.getDevice().deviceInfo.isZZeroToOne
        val submitStart = ParticlePerf.start()
        RenderSystem.getDevice().createCommandEncoder().createRenderPass(
            { if (emissive) "Accumulate particle emission" else "Particle scene materials" }, color,
            if (emissive) emissionClear else Optional.empty(), depth, OptionalDouble.empty(),
        ).use { pass ->
            RenderSystem.bindDefaultUniforms(pass)
            pass.setUniform("DynamicTransforms", transforms)
            val lightmap = mc.gameRenderer.lightmap()
            pass.bindSceneTexture("Sampler2", lightmap, sampler)
            // Unsampled bindings still require a valid texture distinct from the pass attachments.
            scene.bind(pass, lightmap, sampleColor, sampleDepth)
            var previous = -1
            var previousPage = -1
            var previousPipeline = -1
            val format = color.texture().format
            var previousTexture: Identifier? = null
            var info: StagedVertexBuffer.ExecuteInfo? = null
            for (rangeIndex in ranges.indices) {
                val range = ranges[rangeIndex]
                val index = range.draw
                val firstQuad = range.firstQuad
                val quadCount = range.count
                val draw = draws[index]
                val instanced = draw.instances != null
                if (index != previous) {
                    info = draw.vertices?.let(staged::getExecuteInfo)
                    previous = index
                    previousPage = -1
                    if (info != null || instanced) {
                        val flags = (if (draw.additive) 1 else 0) or (if (zeroToOne) 2 else 0) or
                            (if (draw.throughBlocks) 4 else 0) or (if (emissive) 8 else 0) or
                            (if (draw.opaque && !emissive) 16 else 0) or (if (instanced) 32 else 0)
                        if (flags != previousPipeline) {
                            pass.useScenePipeline(pipeline(format, flags))
                            previousPipeline = flags
                            previousTexture = null
                        }
                        if (instanced) {
                            for (slot in 0 until SCENE_QUAD_TEXTURE_SLOTS) {
                                val texture = checkNotNull(draw.resolvedTextures[slot] ?: draw.resolvedTextures[0])
                                pass.bindSceneTexture(sceneTextureBindings[slot], texture.textureView, texture.sampler)
                                if (slot == 0) pass.bindSceneTexture("Sampler0", texture.textureView, texture.sampler)
                            }
                        } else {
                            val textureId = draw.textures.single()
                            if (textureId != previousTexture) {
                                val texture = checkNotNull(draw.resolvedTextures[0])
                                pass.bindSceneTexture("Sampler0", texture.textureView, texture.sampler)
                                previousTexture = textureId
                            }
                        }
                        info?.let {
                            pass.setVertexBuffer(0, it.vertexBuffer().slice())
                            pass.setIndexBuffer(it.indexBuffer(), it.indexType())
                        }
                    }
                }
                if (instanced) {
                    val instances = checkNotNull(draw.instances)
                    val capacity = instances.pageCapacity
                    var start = firstQuad
                    val end = start + quadCount
                    while (start < end) {
                        val page = start / capacity
                        val offset = start % capacity
                        val count = minOf(end - start, capacity - offset)
                        if (previousPage != page) {
                            pass.setUniform("PDSceneQuads", instances.page(page))
                            previousPage = page
                        }
                        ParticlePerf.draw()
                        pass.draw(6, count, 6 * offset, 0)
                        start += count
                    }
                } else {
                    val buffer = info ?: continue
                    ParticlePerf.draw()
                    pass.drawIndexed(if (quadCount >= 0) quadCount * 6 else buffer.indexCount(), 1,
                        buffer.firstIndex() + firstQuad * 6, buffer.baseVertex(), 0)
                }
            }
        }
        ParticlePerf.end(ParticlePerf.DRAW_SUBMIT, submitStart)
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
        opaqueTextures.clear()
        for (layer in draws.keys) {
            opaqueTextures.add(mc.textureManager.getTexture(layer.textureAtlasLocation()))
        }
        val transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy())
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.NEAREST)
        RenderSystem.getDevice().createCommandEncoder().createRenderPass(
            { "Opaque particles against distant terrain" }, color, Optional.empty(), depth, OptionalDouble.empty(),
        ).use { pass ->
            RenderSystem.bindDefaultUniforms(pass)
            pass.setUniform("DynamicTransforms", transforms)
            pass.bindSceneTexture("Sampler2", mc.gameRenderer.lightmap(), sampler)
            var textureIndex = 0
            for ((layer, draw) in draws) {
                val texture = opaqueTextures[textureIndex++]
                val info = staged.getExecuteInfo(draw) ?: continue
                val original = layer.pipeline()
                val colorFormat = color.texture().format
                val pipeline = opaqueScenePipeline(original, colorFormat, opaqueColorPipelines)
                pass.useScenePipeline(pipeline)
                pass.bindSceneTexture("Sampler0", texture.textureView, texture.sampler)
                pass.setVertexBuffer(0, info.vertexBuffer().slice())
                pass.setIndexBuffer(info.indexBuffer(), info.indexType())
                ParticlePerf.draw()
                pass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0)
            }
        }
    }

    @JvmStatic fun endFrame() {
        worldDepthPreserved = false
        if (!IrisFinalParticles.enabled()) IrisParticleColor.close()
        ParticleInstancePass.endFrame()
        ParticleOitPass.endFrame()
        opaqueTextures.clear()
        SceneParticleQuads.reset()
        val frame = TextureCache.renderFrameSequence()
        if (order.shouldRelease(frame, drawCount > 0)) order = SceneParticleOrder()
        clearDraws()
        if (instanceStorage.isNotEmpty()) trimInstances(frame)
        vertices?.endFrame()
        opaqueVertices?.endFrame()
        spotlights = emptyList()
        spotPipelines = null
        spotVertices?.endFrame()
    }

    private fun trimInstances(frame: Long) {
        instanceStaging.trim(frame)
        for (index in instanceStorage.indices) {
            val batch = instanceStorage[index] ?: continue
            if (batch.usage.expired(frame)) {
                batch.close()
                instanceStorage[index] = null
            }
        }
        while (instanceStorage.isNotEmpty() && instanceStorage.last() == null) instanceStorage.removeLast()
        if (instanceStorage.isEmpty()) instanceStaging.close()
    }

    @JvmStatic fun close() {
        ParticleInstancePass.close()
        ParticleOitPass.close()
        opaqueTextures.clear()
        SceneParticleQuads.reset(release = true)
        clearDraws()
        vertices?.close()
        vertices = null
        opaqueVertices?.close()
        opaqueVertices = null
        spotlights = emptyList()
        spotPipelines = null
        spotVertices?.close()
        spotVertices = null
        instanceStorage.forEach { it?.close() }
        instanceStorage.clear()
        instanceStaging.close()
        order = SceneParticleOrder()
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
    private val formats by lazy {
        SceneGpuFormat.entries
            .filter { it.name.endsWith("_UNORM") || it.name.endsWith("_SNORM") || it.name.endsWith("_FLOAT") }
            .filter { it.name.startsWith("RGB") || it == SceneGpuFormat.RG11B10_FLOAT }
            .associateBy(::sceneGlInternalFormat)
    }
    private var view: SceneTextureView? = null
    private var reportedFailure = false

    fun view(id: Int, main: RenderTarget): SceneTextureView? {
        val mainColor = main.colorTexture?.let(::sceneGlId)
            ?: return unavailable(id, "world color is ${main.colorTexture?.javaClass?.name}")
        if (id <= 0 || id == mainColor || !GL11C.glIsTexture(id)) {
            return unavailable(id, "not an external OpenGL color texture (world color ${mainColor})")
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
        val texture = current?.texture()
        if (texture != null && sceneGlId(texture) == id && texture.format == format &&
            current.getWidth(0) == main.width && current.getHeight(0) == main.height) return current
        close()
        val borrowed = borrowSceneTexture(requireNotNull(main.colorTexture), id, main.width, main.height, format, true)
            ?: return unavailable(id, "world framebuffer cache unavailable")
        return RenderSystem.getDevice().createTextureView(borrowed)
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
        releaseBorrowedSceneTexture(texture)
    }
}

/** 将 Iris 管理的远景深度换算到粒子使用的世界投影。 */
private object ParticleDistantDepthPass {
    private val pipelines = hashMapOf<SceneGpuFormat, SceneRenderPipeline>()

    private fun pipeline(format: SceneGpuFormat): SceneRenderPipeline = pipelines.getOrPut(format) {
        particleDepthPipeline(format)
            .withLocation(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "distant_depth"))
            .withVertexShader(PARTICLE_FULLSCREEN_VERTEX_SHADER)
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
    private var inputView: SceneTextureView? = null
    private var targetWidth = 0
    private var targetHeight = 0

    fun view(textureId: Int, worldDepth: SceneTextureView): SceneTextureView? {
        if (textureId <= 0) return null
        val worldTexture = worldDepth.texture()
        if (sceneGlId(worldTexture) == null || textureId == sceneGlId(worldTexture) || !GL11C.glIsTexture(textureId)) return null
        val width = worldDepth.getWidth(0)
        val height = worldDepth.getHeight(0)
        val current = inputView
        if (current?.texture()?.let(::sceneGlId) == textureId && targetWidth == width && targetHeight == height) {
            return current
        }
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
            val borrowed = borrowSceneTexture(worldTexture, textureId, depthWidth, depthHeight, SceneGpuFormat.D32_FLOAT, false) ?: return null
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
            ParticlePerf.draw()
            pass.draw(3, 1, 0, 0)
        }
    }

    fun close() {
        inputView?.close()
        inputView = null
    }
}
