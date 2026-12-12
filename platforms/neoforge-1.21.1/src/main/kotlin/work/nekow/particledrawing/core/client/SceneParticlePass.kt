package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.MeshData
import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexFormatElement
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.resources.Identifier
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.config.ParticleDrawingConfig

/** 在世界合成后绘制场景材质与穿透方块的粒子。 */
object SceneParticlePass {
    internal const val supportsSceneTexels = false
    private val format = VertexFormat.builder()
        .add("Position", VertexFormatElement.POSITION)
        .add("UV0", VertexFormatElement.UV0)
        .add("Color", VertexFormatElement.COLOR)
        .add("UV2", VertexFormatElement.UV2)
        .add("UV1", VertexFormatElement.UV1)
        .build()
    private var shader: LegacyShaderProvider? = null
    private val scene = ParticleSceneBuffers()
    private val sceneDepth = GlSceneDepth()
    private val bloom = GlParticleBloom()
    private var irisFramebuffer: GlParticleFramebuffer? = null
    private var vertices: ByteBufferBuilder? = null
    private var mesh: LegacySceneMesh? = null
    private val order = SceneParticleOrder()

    internal fun registerShaders(register: LegacyShaderRegistrar) {
        shader = register.register(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "scene_particle"), format)
    }

    private data class Batch(
        var texture: Identifier, var additive: Boolean, var throughBlocks: Boolean, var opaque: Boolean, var refractive: Boolean,
    )
    private data class Draw(val batch: Batch, val depthFade: Boolean, val emissive: Boolean)
    private data class Plan(
        val draws: List<Draw>, val solids: List<SceneParticleOrder.Range>, val translucent: List<SceneParticleOrder.Range>,
    )

    @JvmStatic
    @JvmOverloads
    fun render(
        camera: Camera, partialTick: Float, frustum: Frustum, lightmap: LightTexture,
        applyView: Runnable? = null, restoreView: Runnable? = null,
    ) {
        renderOnTarget(camera, partialTick, frustum, lightmap, applyView, restoreView,
            LegacyParticleTarget(Minecraft.getInstance().mainRenderTarget))
    }

    @JvmStatic
    fun renderIrisFinal(
        camera: Camera, partialTick: Float, frustum: Frustum, lightmap: LightTexture,
        applyView: Runnable, restoreView: Runnable, color: Int,
    ): Boolean {
        val main = Minecraft.getInstance().mainRenderTarget
        if (!glParticleTextureFits(color, main.width, main.height)) return false
        val framebuffer = irisFramebuffer ?: GlParticleFramebuffer().also { irisFramebuffer = it }
        renderOnTarget(camera, partialTick, frustum, lightmap, applyView, restoreView,
            LegacyParticleTarget(main, color, framebuffer))
        return true
    }

    private fun renderOnTarget(
        camera: Camera, partialTick: Float, frustum: Frustum, lightmap: LightTexture,
        applyView: Runnable?, restoreView: Runnable?, target: LegacyParticleTarget,
    ) {
        // 调试旧管线时由普通粒子路径接管。
        if (ShaderCompat.legacyPipelines()) return
        var state: LegacySceneState? = null
        try {
            renderPasses(camera, partialTick, frustum, lightmap, target) {
                if (state == null) {
                    val previous = LegacySceneState()
                    state = previous
                    applyView?.run()
                    previous.prepareScene()
                    target.prepareDepth(sceneDepth, RenderSystem.getProjectionMatrix())
                    target.bindWrite(true)
                }
            }
        } finally {
            state?.use { restoreView?.run() }
        }
    }

    private fun renderPasses(
        camera: Camera, partialTick: Float, frustum: Frustum, lightmap: LightTexture,
        target: LegacyParticleTarget, prepare: () -> Unit,
    ) {
        val sceneMaterials = ParticleDrawingConfig.CLIENT.sceneMaterials.get()
        val useOit = ParticleOitPass.enabled()
        val activeShader = shader?.get()
        val batches = linkedMapOf<Batch, MutableList<BridgeParticle>>()
        val probe = Batch(Identifier.withDefaultNamespace("missingno"), false, false, false, false)
        val customAdditive = ParticleDrawingConfig.CLIENT.customAdditivePipeline.get()
        fun collect(particle: BridgeParticle) {
            if (particle.visibleInFrustum(frustum, partialTick)) {
                val material = if (sceneMaterials) particle.sceneMaterial else ParticleSceneMaterial.NONE
                val solid = particle.sceneOpaque(partialTick) && material.depthFade == 0f && material.distortion == 0f
                probe.texture = particle.sceneTexture()
                probe.additive = particle.sceneAdditive && customAdditive
                probe.throughBlocks = particle.throughBlocks
                probe.opaque = solid
                probe.refractive = material.distortion > 0f
                val group = batches[probe] ?: arrayListOf<BridgeParticle>().also { batches[probe.copy()] = it }
                group.add(particle)
            }
        }
        if (activeShader != null) ClientParticleEngine.instance()?.let { engine ->
            engine.forEachBridgeParticle { particle ->
                if (particle.deferredThroughBlocks() || particle.deferredSceneMaterial() || particle.postShaderAdditive() ||
                    particle.deferredSortedAlpha(partialTick) ||
                    particle.deferredDistantDepth() && !(useOit && particle.weightedAlpha(partialTick))) collect(particle)
            }
        }
        val plan = if (activeShader != null && batches.isNotEmpty()) {
            prepare()
            uploadMeshes(batches, camera, partialTick, sceneMaterials)
        } else null
        if (activeShader != null && plan != null) {
            drawBatches(plan.draws, plan.solids, lightmap, activeShader, target, captureScene = false)
        }
        ParticleInstancePass.render(camera.position, lightmap, prepare)
        ParticleOitPass.render(camera, partialTick, frustum, lightmap, target, prepare)
        if (activeShader == null || plan == null) return
        val (draws, solids, translucent) = plan
        drawBatches(draws, translucent.sortedWith(compareBy({ draws[it.draw].batch.throughBlocks }, { draws[it.draw].batch.refractive })),
            lightmap, activeShader, target)
        if (ParticleDrawingConfig.CLIENT.particleBloom.get() && draws.any { it.emissive }) {
            if (draws.any { it.depthFade }) scene.capture(target, copyColor = false, copyDepth = true)
            bloom.begin(target.width, target.height, target.depthTextureId)
            val radiance = solids + translucent.sortedBy { draws[it.draw].batch.throughBlocks }
            drawBatches(draws, radiance, lightmap, activeShader, target, captureScene = false, emissive = true)
            bloom.composite(target.frameBufferId)
        }
    }

    private fun uploadMeshes(
        batches: Map<Batch, List<BridgeParticle>>, camera: Camera, partialTick: Float, sceneMaterials: Boolean,
    ): Plan? {
        val buffer = vertices ?: ByteBufferBuilder(16384).also { vertices = it }
        val view = RenderSystem.getModelViewMatrix()
        order.reset(-view.m02().toDouble(), -view.m12().toDouble(), -view.m22().toDouble())
        val draws = ArrayList<Draw>(batches.size)
        val solids = arrayListOf<SceneParticleOrder.Range>()
        val meshes = ArrayList<MeshData?>(batches.size)
        try {
            for ((batch, particles) in batches) {
                val index = order.addDraw()
                var depthFade = false
                var emissive = false
                val builder = BufferBuilder(buffer, VertexFormat.Mode.QUADS, format)
                val consumers = hashMapOf<ParticleSceneMaterial, SceneParticleVertices>()
                for (particle in particles) {
                    val material = if (sceneMaterials) particle.sceneMaterial else ParticleSceneMaterial.NONE
                    depthFade = depthFade || material.depthFade > 0f
                    emissive = emissive || material.emission > 0f
                    val consumer = consumers.getOrPut(material) {
                        SceneParticleVertices(builder, material, if (batch.opaque) null else order, index)
                    }
                    particle.renderGeometry(consumer, camera, partialTick, scenePass = true,
                        forceScene = particle.deferredSceneMaterial() || particle.deferredSortedAlpha(partialTick))
                }
                val data = builder.build()
                meshes += data
                draws += Draw(batch, depthFade && data != null, emissive && data != null)
                if (data != null && batch.opaque) solids += SceneParticleOrder.Range(index)
            }
            if (meshes.all { it == null }) return null
            val translucent = order.sort()
            val renderer = mesh ?: LegacySceneMesh().also { mesh = it }
            renderer.upload(format, meshes, order)
            return Plan(draws, solids, translucent)
        } finally {
            for (data in meshes) data?.close()
        }
    }

    private fun drawBatches(
        draws: List<Draw>, ranges: List<SceneParticleOrder.Range>, lightmap: LightTexture,
        activeShader: LegacyShader, target: LegacyParticleTarget, captureScene: Boolean = true, emissive: Boolean = false,
    ) {
        if (ranges.isEmpty()) return
        val renderer = checkNotNull(mesh)
        val previousShader = RenderSystem.getShader()
        val previousTexture = RenderSystem.getShaderTexture(0)
        val previousLightmap = RenderSystem.getShaderTexture(2)
        setLegacyShader(activeShader)
        lightmap.turnOnLightLayer()
        val sampleDepth = ranges.any { range ->
            val draw = draws[range.draw]
            draw.depthFade || draw.batch.refractive && !emissive
        }
        val fallback = RenderSystem.getShaderTexture(2)
        if (emissive) scene.bind(activeShader, fallback, sampleColor = false, sampleDepth = sampleDepth)
        var depthCaptured = false
        RenderSystem.disableCull()
        renderer.bind()
        try {
            var previousStage: Pair<Boolean, Boolean>? = null
            var previousBatch: Batch? = null
            val view = RenderSystem.getModelViewMatrix()
            val projection = RenderSystem.getProjectionMatrix()
            val window = Minecraft.getInstance().window
            for (range in ranges) {
                val batch = draws[range.draw].batch
                if (batch != previousBatch) {
                    val stage = batch.throughBlocks to batch.refractive
                    if (captureScene && stage != previousStage) {
                        val copyDepth = sampleDepth && !depthCaptured
                        if (batch.refractive || copyDepth) scene.capture(target, batch.refractive, copyDepth)
                        scene.bind(activeShader, fallback, batch.refractive, sampleDepth)
                        depthCaptured = depthCaptured || copyDepth
                        previousStage = stage
                    }
                    if (batch.throughBlocks) RenderSystem.disableDepthTest() else RenderSystem.enableDepthTest()
                    if (batch.opaque && !emissive) RenderSystem.disableBlend() else RenderSystem.enableBlend()
                    RenderSystem.depthMask(batch.opaque && !emissive)
                    activeShader.getUniform("PD_EmissionPass")?.set(if (!emissive) 0 else if (batch.additive) 2 else 1)
                    when {
                        emissive && batch.additive -> RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE)
                        emissive -> RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA)
                        batch.additive -> RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE)
                        else -> RenderSystem.defaultBlendFunc()
                    }
                    RenderSystem.setShaderTexture(0, batch.texture)
                    activeShader.setDefaultUniforms(VertexFormat.Mode.QUADS, view, projection, window)
                    activeShader.apply()
                    previousBatch = batch
                }
                renderer.draw(range)
            }
        } finally {
            activeShader.clear()
            activeShader.getUniform("PD_EmissionPass")?.set(0)
            setLegacyShader(previousShader)
            RenderSystem.setShaderTexture(0, previousTexture)
            RenderSystem.setShaderTexture(2, previousLightmap)
            RenderSystem.enableDepthTest()
            RenderSystem.depthMask(true)
            RenderSystem.defaultBlendFunc()
            RenderSystem.disableBlend()
            RenderSystem.enableCull()
        }
    }

    @JvmStatic fun close() {
        ParticleInstancePass.close()
        ParticleOitPass.close()
        vertices?.close()
        vertices = null
        mesh?.close()
        mesh = null
        scene.close()
        sceneDepth.close()
        bloom.close()
        irisFramebuffer?.close()
        irisFramebuffer = null
    }
}

/** Preserve the caller's framebuffer and OpenGL state around the legacy particle passes. */
private class LegacySceneState : AutoCloseable {
    private val readFramebuffer = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
    private val drawFramebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
    private val viewport = IntArray(4).also { glGetIntegerv(GL_VIEWPORT, it) }
    private val program = glGetInteger(GL_CURRENT_PROGRAM)
    private val shader = RenderSystem.getShader()
    private val colorTexture = RenderSystem.getShaderTexture(0)
    private val lightmapTexture = RenderSystem.getShaderTexture(2)
    private val vao = glGetInteger(GL_VERTEX_ARRAY_BINDING)
    private val array = glGetInteger(GL_ARRAY_BUFFER_BINDING)
    private val unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING)
    private val activeTexture = glGetInteger(GL_ACTIVE_TEXTURE)
    private val textures = IntArray(4)
    private val samplerObjects = GL.getCapabilities().let { it.OpenGL33 || it.GL_ARB_sampler_objects }
    private val samplers = IntArray(textures.size)
    private val blend = glIsEnabled(GL_BLEND)
    private val cull = glIsEnabled(GL_CULL_FACE)
    private val depth = glIsEnabled(GL_DEPTH_TEST)
    private val scissor = glIsEnabled(GL_SCISSOR_TEST)
    private val depthFunc = glGetInteger(GL_DEPTH_FUNC)
    private val writeDepth = glGetBoolean(GL_DEPTH_WRITEMASK)
    private val blendSrc = glGetInteger(GL_BLEND_SRC_RGB)
    private val blendDst = glGetInteger(GL_BLEND_DST_RGB)
    private val blendSrcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA)
    private val blendDstAlpha = glGetInteger(GL_BLEND_DST_ALPHA)
    private val blendEquation = glGetInteger(GL_BLEND_EQUATION_RGB)
    private val blendEquationAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA)
    private val colorMask = MemoryStack.stackPush().use { stack ->
        val flags = stack.malloc(4)
        glGetBooleanv(GL_COLOR_WRITEMASK, flags)
        BooleanArray(4) { flags[it].toInt() != 0 }
    }

    init {
        for (unit in textures.indices) {
            glActiveTexture(GL_TEXTURE0 + unit)
            textures[unit] = glGetInteger(GL_TEXTURE_BINDING_2D)
            if (samplerObjects) samplers[unit] = glGetInteger(GL_SAMPLER_BINDING)
        }
        glActiveTexture(activeTexture)
    }

    fun prepareScene() {
        GlStateManager._activeTexture(GL_TEXTURE0)
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0)
        if (samplerObjects) for (unit in samplers.indices) glBindSampler(unit, 0)
        GlStateManager._disableScissorTest()
        RenderSystem.depthFunc(GL_LEQUAL)
        RenderSystem.colorMask(true, true, true, true)
        glBlendEquation(GL_FUNC_ADD)
    }

    override fun close() {
        GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, readFramebuffer)
        GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFramebuffer)
        GlStateManager._viewport(viewport[0], viewport[1], viewport[2], viewport[3])
        setLegacyShader(shader)
        RenderSystem.setShaderTexture(0, colorTexture)
        RenderSystem.setShaderTexture(2, lightmapTexture)
        GlStateManager._glUseProgram(program)
        BufferUploader.invalidate()
        GlStateManager._glBindVertexArray(vao)
        GlStateManager._glBindBuffer(GL_ARRAY_BUFFER, array)
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack)
        for (unit in textures.indices) {
            GlStateManager._activeTexture(GL_TEXTURE0 + unit)
            GlStateManager._bindTexture(textures[unit])
            if (samplerObjects) glBindSampler(unit, samplers[unit])
        }
        GlStateManager._activeTexture(activeTexture)
        if (blend) RenderSystem.enableBlend() else RenderSystem.disableBlend()
        if (cull) RenderSystem.enableCull() else RenderSystem.disableCull()
        if (depth) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
        if (scissor) GlStateManager._enableScissorTest() else GlStateManager._disableScissorTest()
        RenderSystem.depthFunc(depthFunc)
        RenderSystem.depthMask(writeDepth)
        GlStateManager._blendFuncSeparate(blendSrc, blendDst, blendSrcAlpha, blendDstAlpha)
        glBlendEquationSeparate(blendEquation, blendEquationAlpha)
        RenderSystem.colorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3])
    }
}

/** Keep one vertex/index upload while the legacy shader switches textures and blend modes in depth order. */
private class LegacySceneMesh : AutoCloseable {
    private val vao = GlStateManager._glGenVertexArrays()
    private val vertices = GlStateManager._glGenBuffers()
    private val indices = GlStateManager._glGenBuffers()
    private var indexOffsets = IntArray(0)
    private var indexCounts = IntArray(0)

    fun upload(format: VertexFormat, draws: List<MeshData?>, order: SceneParticleOrder) {
        bind()
        GlStateManager._glBindBuffer(GL_ARRAY_BUFFER, vertices)
        format.setupBufferState()
        GlStateManager._glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices)
        val vertexBytes = draws.sumOf { it?.vertexBuffer()?.remaining() ?: 0 }
        val indexCount = draws.sumOf { it?.drawState()?.indexCount() ?: 0 }
        glBufferData(GL_ARRAY_BUFFER, vertexBytes.toLong(), GL_STREAM_DRAW)
        indexOffsets = IntArray(draws.size)
        indexCounts = IntArray(draws.size)
        val storage = MemoryUtil.memAllocInt(indexCount)
        try {
            var offset = 0
            for ((draw, mesh) in draws.withIndex()) {
                if (mesh == null) continue
                val data = mesh.vertexBuffer()
                glBufferSubData(GL_ARRAY_BUFFER, offset.toLong(), data)
                val base = offset / format.vertexSize
                offset += data.remaining()
                indexOffsets[draw] = storage.position()
                indexCounts[draw] = mesh.drawState().indexCount()
                val sorted = order.indices(draw)
                for (quad in 0 until indexCounts[draw] / 6) {
                    val vertex = base + (if (sorted.isEmpty()) quad else sorted[quad]) * 4
                    storage.put(vertex).put(vertex + 1).put(vertex + 2).put(vertex + 2).put(vertex + 3).put(vertex)
                }
            }
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, storage.flip(), GL_STREAM_DRAW)
        } finally {
            MemoryUtil.memFree(storage)
        }
    }

    fun bind() {
        BufferUploader.invalidate()
        GlStateManager._glBindVertexArray(vao)
    }

    fun draw(range: SceneParticleOrder.Range) {
        val first = indexOffsets[range.draw] + range.firstQuad * 6
        val count = range.quadCount?.times(6) ?: indexCounts[range.draw]
        glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_INT, first.toLong() * Int.SIZE_BYTES)
    }

    override fun close() {
        RenderSystem.glDeleteBuffers(vertices)
        RenderSystem.glDeleteBuffers(indices)
        RenderSystem.glDeleteVertexArrays(vao)
    }
}
