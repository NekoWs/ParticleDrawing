package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.state.LevelRenderState
import org.joml.Matrix4f
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.lighting.LightPools
import work.nekow.particledrawing.lighting.SpotlightBeams
import work.nekow.particledrawing.mixin.fabric.GlBufferHandleAccessor
import work.nekow.particledrawing.platform.extractedLightRenderType

object SceneParticlePass {
    internal const val supportsSceneTexels = false
    @JvmStatic
    fun submitLights(poses: PoseStack, state: LevelRenderState, collector: SubmitNodeCollector) {
        val camera = state.cameraRenderState.pos
        val beams = SpotlightBeams.collect(camera)
        val pools = LightPools.build(camera)
        if (beams.isEmpty() && pools == null) return
        collector.submitCustomGeometry(poses, extractedLightRenderType()) { pose, vertices ->
            if (beams.isNotEmpty()) SpotlightBeams.draw(beams, pose, vertices)
            if (pools != null) LightPools.draw(pools, camera, pose, vertices)
        }
    }

    @JvmStatic
    fun render(camera: Camera, view: Matrix4f, projection: Matrix4f, fog: GpuBufferSlice) {
        renderOnTarget(camera, view, projection, fog, null)
    }

    @JvmStatic
    fun renderIrisFinal(camera: Camera, view: Matrix4f, projection: Matrix4f, fog: GpuBufferSlice, color: Int): Boolean {
        if (ParticleOitPass.quads.isEmpty() && SceneParticleQuads.opaqueWorld.isEmpty() &&
            SceneParticleQuads.batches.values.all { it.isEmpty() } && !ParticleInstanceDraws.hasDraws()) return false
        val main = Minecraft.getInstance().mainRenderTarget
        if (!glParticleTextureFits(color, main.width, main.height)) return false
        renderOnTarget(camera, view, projection, fog, color)
        return true
    }

    private fun renderOnTarget(camera: Camera, view: Matrix4f, projection: Matrix4f, fog: GpuBufferSlice, color: Int?) {
        val quads = ParticleOitPass.quads
        val materials = SceneParticleQuads.batches
        val opaque = SceneParticleQuads.opaqueWorld
        try {
            if (quads.isEmpty() && materials.isEmpty() && opaque.isEmpty() && !ParticleInstanceDraws.hasDraws()) return
            val minecraft = Minecraft.getInstance()
            val target = minecraft.mainRenderTarget
            val sceneColor = color ?: target.colorTexture.glTextureIdOrNull() ?: return
            val depth = target.depthTexture.glTextureIdOrNull() ?: return
            val lightmap = minecraft.gameRenderer.lightTexture().textureView.texture().glTextureIdOrNull() ?: return
            val fogBuffer = (fog.buffer() as GlBufferHandleAccessor).pdrawGetHandle()
            val frame = GlParticleFrame(
                sceneColor, depth, target.width, target.height, lightmap, view, projection, camera.position(),
                GlParticleFog.Buffer(fogBuffer, fog.offset().toLong(), fog.length().toLong()),
                frustum = if (ClientParticleEngine.instance()?.recipeInstances == null) null else {
                    val position = camera.position()
                    minecraft.levelRenderer.capturedFrustum ?: Frustum(view, projection).apply {
                        prepare(position.x, position.y, position.z)
                    }
                },
            )
            ByteBufferBuilder(16384).use { storage ->
                val weighted = ArrayList<GlParticleBatch>()
                val scene = ArrayList<GlParticleBatch>()
                var handedOff = false
                try {
                    for (layer in quads.layers()) {
                        val builder = BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE)
                        quads.buildLayer(layer, builder)
                        val texture = checkNotNull(minecraft.textureManager.getTexture(layer.textureAtlasLocation()).texture.glTextureIdOrNull())
                        builder.build()?.let { weighted += GlParticleBatch(texture, it) }
                    }
                    for (layer in opaque.layers()) {
                        val builder = BufferBuilder(storage, VertexFormat.Mode.QUADS, GlParticlePasses.sceneVertexFormat)
                        opaque.buildLayer(layer, SceneParticleVertices(builder, ParticleSceneMaterial.NONE))
                        val texture = checkNotNull(minecraft.textureManager.getTexture(layer.textureAtlasLocation()).texture.glTextureIdOrNull())
                        builder.build()?.let { scene += GlParticleBatch(texture, it, opaque = true) }
                    }
                    for ((batch, state) in materials) for (layer in state.layers()) {
                        val builder = BufferBuilder(storage, VertexFormat.Mode.QUADS, GlParticlePasses.sceneVertexFormat)
                        state.buildLayer(layer, SceneParticleVertices(builder, batch.material))
                        val texture = checkNotNull(minecraft.textureManager.getTexture(layer.textureAtlasLocation()).texture.glTextureIdOrNull())
                        builder.build()?.let { mesh ->
                            scene += GlParticleBatch(texture, mesh, layer.pipeline() === ADDITIVE_PARTICLE, batch.throughBlocks, batch.opaque,
                                emissive = batch.material.emission > 0f, refractive = batch.material.distortion > 0f,
                                depthFade = batch.material.depthFade > 0f)
                        }
                    }
                    handedOff = true
                    GlParticlePasses.render(frame, weighted, scene)
                } finally {
                    if (!handedOff) {
                        weighted.forEach { it.mesh.close() }
                        scene.forEach { it.mesh.close() }
                    }
                }
            }
        } finally {
            quads.clear()
            SceneParticleQuads.reset()
            ParticleInstanceDraws.endFrame()
        }
    }

    @JvmStatic
    fun close() {
        ParticleOitPass.quads.clear()
        SceneParticleQuads.reset(release = true)
        GlParticlePasses.close()
    }
}
