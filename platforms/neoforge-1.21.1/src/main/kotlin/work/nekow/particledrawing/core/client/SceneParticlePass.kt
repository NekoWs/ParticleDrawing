package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexFormatElement
import com.mojang.blaze3d.vertex.VertexSorting
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.resources.Identifier
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.config.ParticleDrawingConfig

/** 在世界合成后绘制场景材质与穿透方块的粒子。 */
object SceneParticlePass {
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

    internal fun registerShaders(register: LegacyShaderRegistrar) {
        shader = register.register(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "scene_particle"), format)
    }

    private data class Batch(
        val texture: Identifier, val additive: Boolean, val throughBlocks: Boolean, val opaque: Boolean, val refractive: Boolean,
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
        val postShader = ShaderCompat.postShaderParticles()
        val useOit = ParticleOitPass.enabled()
        val withDistantDepth = deferredLegacyDistantDepth()
        val activeShader = shader?.get()
        val batches = linkedMapOf<Batch, MutableList<BridgeParticle>>()
        val opaque = linkedMapOf<Batch, MutableList<BridgeParticle>>()
        fun collect(particle: BridgeParticle, ordinary: Boolean = false) {
            if (frustum.isVisible(particle.getRenderBoundingBox(partialTick))) {
                val solid = ordinary && !particle.sceneAdditive && !particle.weightedAlpha(partialTick)
                val additive = particle.sceneAdditive && (!ordinary || ParticleDrawingConfig.CLIENT.customAdditivePipeline.get())
                val refractive = !ordinary && sceneMaterials && particle.sceneMaterial.distortion > 0f
                val batch = Batch(particle.sceneTexture(), additive, particle.throughBlocks, solid, refractive)
                (if (solid) opaque else batches).getOrPut(batch) { arrayListOf() }.add(particle)
            }
        }
        if (activeShader != null) ClientParticleEngine.instance()?.let { engine ->
            if (postShader || withDistantDepth) {
                engine.forEachBridgeParticle { particle ->
                    when {
                        particle.throughBlocks || particle.deferredSceneMaterial() || particle.postShaderAdditive() -> collect(particle)
                        particle.deferredDistantDepth() && !(useOit && particle.weightedAlpha(partialTick)) -> collect(particle, ordinary = true)
                    }
                }
            } else {
                engine.forEachSceneParticle { particle ->
                    if (particle.throughBlocks || sceneMaterials) collect(particle)
                }
            }
        }
        if (activeShader != null && opaque.isNotEmpty()) {
            prepare()
            drawBatches(opaque, camera, partialTick, lightmap, activeShader, false, target, captureScene = false)
        }
        ParticleInstancePass.render(camera.position, lightmap, prepare)
        ParticleOitPass.render(camera, partialTick, frustum, lightmap, target, prepare)
        if (activeShader != null && batches.isNotEmpty()) {
            prepare()
            drawBatches(batches, camera, partialTick, lightmap, activeShader, sceneMaterials, target)
            if (sceneMaterials && ParticleDrawingConfig.CLIENT.particleBloom.get()) {
                val emitters = batches.mapValues { (_, particles) -> particles.filter { it.sceneMaterial.emission > 0f } }
                    .filterValues { it.isNotEmpty() }
                if (emitters.isNotEmpty()) {
                    bloom.begin(target.width, target.height, target.depthTextureId)
                    drawBatches(emitters, camera, partialTick, lightmap, activeShader, true, target,
                        captureScene = false, emissive = true)
                    bloom.composite(target.frameBufferId)
                }
            }
        }
    }

    private fun drawBatches(
        batches: Map<Batch, List<BridgeParticle>>, camera: Camera, partialTick: Float, lightmap: LightTexture,
        activeShader: LegacyShader, sceneMaterials: Boolean, target: LegacyParticleTarget, captureScene: Boolean = true, emissive: Boolean = false,
    ) {
        val buffer = vertices ?: ByteBufferBuilder(16384).also { vertices = it }
        val previousShader = RenderSystem.getShader()
        val previousTexture = RenderSystem.getShaderTexture(0)
        val previousLightmap = RenderSystem.getShaderTexture(2)
        setLegacyShader(activeShader)
        lightmap.turnOnLightLayer()
        val sampleDepth = sceneMaterials && batches.any { (batch, particles) ->
            (batch.refractive && !emissive) || particles.any { it.sceneMaterial.depthFade > 0f }
        }
        val fallback = RenderSystem.getShaderTexture(2)
        if (emissive) scene.bind(activeShader, fallback, sampleColor = false, sampleDepth = sampleDepth)
        var depthCaptured = false
        activeShader.getUniform("PD_EmissionPass")?.set(if (emissive) 1 else 0)
        RenderSystem.disableCull()
        try {
            var previousStage: Pair<Boolean, Boolean>? = null
            for ((batch, particles) in batches.entries.sortedWith(compareBy({ it.key.throughBlocks }, { it.key.refractive }))) {
                val stage = batch.throughBlocks to batch.refractive
                if (captureScene && stage != previousStage) {
                    val copyDepth = sampleDepth && !depthCaptured
                    if (batch.refractive || copyDepth) scene.capture(target, batch.refractive, copyDepth)
                    scene.bind(activeShader, fallback, batch.refractive, sampleDepth)
                    depthCaptured = depthCaptured || copyDepth
                    previousStage = stage
                }
                if (batch.throughBlocks) RenderSystem.disableDepthTest() else RenderSystem.enableDepthTest()
                if (batch.opaque) RenderSystem.disableBlend() else RenderSystem.enableBlend()
                RenderSystem.depthMask(batch.opaque)
                when {
                    emissive -> RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE)
                    batch.additive -> RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE)
                    else -> RenderSystem.defaultBlendFunc()
                }
                RenderSystem.setShaderTexture(0, batch.texture)
                val builder = BufferBuilder(buffer, VertexFormat.Mode.QUADS, format)
                for (particle in particles) {
                    val material = if (sceneMaterials) particle.sceneMaterial else ParticleSceneMaterial.NONE
                    particle.renderGeometry(SceneParticleVertices(builder, material), camera, partialTick, scenePass = true)
                }
                val mesh = builder.build() ?: continue
                if (!batch.opaque) mesh.sortQuads(buffer, VertexSorting.DISTANCE_TO_ORIGIN)
                BufferUploader.drawWithShader(mesh)
            }
        } finally {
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
