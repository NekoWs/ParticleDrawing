package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.opengl.GlTexture
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexSorting
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.state.LevelRenderState
import org.joml.Matrix4f
import work.nekow.particledrawing.lighting.LightPools
import work.nekow.particledrawing.lighting.SpotlightBeams
import work.nekow.particledrawing.mixin.fabric.GlBufferHandleAccessor
import work.nekow.particledrawing.platform.extractedLightRenderType

object SceneParticlePass {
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
        val quads = ParticleOitPass.quads
        val materials = SceneParticleQuads.batches
        try {
            if (quads.isEmpty() && materials.isEmpty() && !ParticleInstanceDraws.hasDraws()) return
            val minecraft = Minecraft.getInstance()
            val target = minecraft.mainRenderTarget
            val color = (target.colorTexture as? GlTexture)?.glId() ?: return
            val depth = (target.depthTexture as? GlTexture)?.glId() ?: return
            val lightmap = (minecraft.gameRenderer.lightTexture().textureView.texture() as GlTexture).glId()
            val fogBuffer = (fog.buffer() as GlBufferHandleAccessor).pdrawGetHandle()
            val frame = GlParticleFrame(
                color, depth, target.width, target.height, lightmap, view, projection, camera.position(),
                GlParticleFog.Buffer(fogBuffer, fog.offset().toLong(), fog.length().toLong()),
            )
            ByteBufferBuilder(16384).use { storage ->
                val weighted = ArrayList<GlParticleBatch>()
                val scene = ArrayList<GlParticleBatch>()
                var handedOff = false
                try {
                    for (layer in quads.layers()) {
                        val builder = BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE)
                        quads.buildLayer(layer, builder)
                        val texture = minecraft.textureManager.getTexture(layer.textureAtlasLocation()).texture as GlTexture
                        builder.build()?.let { weighted += GlParticleBatch(texture.glId(), it) }
                    }
                    for ((material, state) in materials) for (layer in state.layers()) {
                        val builder = BufferBuilder(storage, VertexFormat.Mode.QUADS, GlParticlePasses.sceneVertexFormat)
                        state.buildLayer(layer, SceneParticleVertices(builder, material))
                        val texture = minecraft.textureManager.getTexture(layer.textureAtlasLocation()).texture as GlTexture
                        builder.build()?.let { mesh ->
                            scene += GlParticleBatch(texture.glId(), mesh, layer.pipeline() === ADDITIVE_PARTICLE)
                            mesh.sortQuads(storage, VertexSorting.DISTANCE_TO_ORIGIN)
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
        SceneParticleQuads.reset()
        GlParticlePasses.close()
    }
}
