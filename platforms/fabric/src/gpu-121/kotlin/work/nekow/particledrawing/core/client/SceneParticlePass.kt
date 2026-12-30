package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.resources.Identifier
import org.joml.Matrix4f
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.config.ParticleDrawingConfig

/** Collects the legacy bridge quads and delegates custom passes to the shared OpenGL host. */
object SceneParticlePass {
    internal const val supportsSceneTexels = false
    private data class Layer(val texture: Identifier, val additive: Boolean, val throughBlocks: Boolean = false, val opaque: Boolean = false, val refractive: Boolean = false)
    private var vertices: ByteBufferBuilder? = null

    @JvmStatic
    @JvmName("render")
    internal fun render(camera: Camera, tick: Float, frustum: Frustum, view: Matrix4f, projection: Matrix4f, fog: GlParticleFog) {
        renderOnTarget(camera, tick, frustum, view, projection, fog, null)
    }

    @JvmStatic
    @JvmName("renderIrisFinal")
    internal fun renderIrisFinal(
        camera: Camera, tick: Float, frustum: Frustum, view: Matrix4f, projection: Matrix4f, fog: GlParticleFog, color: Int,
    ): Boolean {
        val main = Minecraft.getInstance().mainRenderTarget
        if (!glParticleTextureFits(color, main.width, main.height)) return false
        renderOnTarget(camera, tick, frustum, view, projection, fog, color)
        return true
    }

    private fun renderOnTarget(
        camera: Camera, tick: Float, frustum: Frustum, view: Matrix4f, projection: Matrix4f, fog: GlParticleFog, color: Int?,
    ) {
        if (ShaderCompat.legacyPipelines()) return
        val sceneMaterials = ParticleDrawingConfig.CLIENT.sceneMaterials.get()
        val useOit = ParticleOitPass.enabled()
        val oitParticles = linkedMapOf<Layer, MutableList<BridgeParticle>>()
        val sceneParticles = linkedMapOf<Layer, MutableList<BridgeParticle>>()
        ClientParticleEngine.instance()?.forEachBridgeParticle { particle ->
            if (!frustum.isVisible(particle.getRenderBoundingBox(tick))) return@forEachBridgeParticle
            when {
                particle.deferredThroughBlocks() || particle.deferredSceneMaterial() ||
                    particle.postShaderAdditive() || particle.deferredSortedAlpha(tick) -> {
                    val material = if (sceneMaterials) particle.sceneMaterial else ParticleSceneMaterial.NONE
                    val additive = particle.sceneAdditive && ParticleDrawingConfig.CLIENT.customAdditivePipeline.get()
                    val opaque = particle.sceneOpaque(tick) && material.distortion == 0f && material.depthFade == 0f
                    val layer = Layer(particle.sceneTexture(), additive, particle.throughBlocks, opaque, refractive = material.distortion > 0f)
                    sceneParticles.getOrPut(layer, ::arrayListOf).add(particle)
                }
                useOit && particle.weightedAlpha(tick) -> {
                    val layer = Layer(particle.sceneTexture(), false)
                    oitParticles.getOrPut(layer, ::arrayListOf).add(particle)
                }
                particle.deferredDistantDepth() -> {
                    val additive = particle.sceneAdditive && ParticleDrawingConfig.CLIENT.customAdditivePipeline.get()
                    val opaque = particle.sceneOpaque(tick)
                    val layer = Layer(particle.sceneTexture(), additive, opaque = opaque)
                    sceneParticles.getOrPut(layer, ::arrayListOf).add(particle)
                }
            }
        }
        val mc = Minecraft.getInstance()
        val target = mc.mainRenderTarget
        val sceneColor = color ?: target.colorTexture.glTextureIdOrNull() ?: return
        val depth = target.depthTexture.glTextureIdOrNull() ?: return
        val lightmap = gpuLightmapId(mc) ?: return
        val frame = GlParticleFrame(sceneColor, depth, target.width, target.height,
            lightmap, view, projection, camera.position, fog, frustum = frustum)
        val oit = arrayListOf<GlParticleBatch>()
        val scene = arrayListOf<GlParticleBatch>()
        var submitted = false
        try {
            val buffer = vertices ?: ByteBufferBuilder(16384).also { vertices = it }
            for ((layer, particles) in oitParticles) {
                val texture = checkNotNull(mc.textureManager.getTexture(layer.texture).texture.glTextureIdOrNull())
                val builder = BufferBuilder(buffer, VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE)
                particles.forEach { it.renderGeometry(builder, camera, tick) }
                builder.build()?.let { oit += GlParticleBatch(texture, it) }
            }
            for ((layer, particles) in sceneParticles) {
                val texture = checkNotNull(mc.textureManager.getTexture(layer.texture).texture.glTextureIdOrNull())
                val builder = BufferBuilder(buffer, VertexFormat.Mode.QUADS, GlParticlePasses.sceneVertexFormat)
                particles.forEach { particle ->
                    val material = if (sceneMaterials) particle.sceneMaterial else ParticleSceneMaterial.NONE
                    particle.renderGeometry(SceneParticleVertices(builder, material), camera, tick, scenePass = true,
                        forceScene = particle.deferredSceneMaterial() || particle.deferredSortedAlpha(tick))
                }
                builder.build()?.let { mesh ->
                    val emissive = sceneMaterials && particles.any { it.sceneMaterial.emission > 0f }
                    val depthFade = sceneMaterials && particles.any { it.sceneMaterial.depthFade > 0f }
                    scene += GlParticleBatch(texture, mesh, layer.additive, layer.throughBlocks, layer.opaque,
                        emissive, layer.refractive, depthFade)
                }
            }
            submitted = true
            GlParticlePasses.render(frame, oit, scene)
        } finally {
            if (!submitted) {
                oit.forEach { it.mesh.close() }
                scene.forEach { it.mesh.close() }
            }
        }
    }

    @JvmStatic
    fun close() {
        vertices?.close()
        vertices = null
        GlParticlePasses.close()
    }
}
