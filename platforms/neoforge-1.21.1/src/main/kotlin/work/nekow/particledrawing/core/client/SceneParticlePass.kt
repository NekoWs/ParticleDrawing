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
    private var vertices: ByteBufferBuilder? = null

    internal fun registerShaders(register: LegacyShaderRegistrar) {
        shader = register.register(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "scene_particle"), format)
    }

    private data class Batch(val texture: Identifier, val additive: Boolean, val throughBlocks: Boolean)

    @JvmStatic fun render(camera: Camera, partialTick: Float, frustum: Frustum, lightmap: LightTexture) {
        // 调试旧管线时由普通粒子路径接管。
        if (ShaderCompat.legacyPipelines()) return
        ParticleInstancePass.render(camera.position, lightmap)
        ParticleOitPass.render(camera, partialTick, frustum, lightmap)
        val sceneMaterials = ParticleDrawingConfig.CLIENT.sceneMaterials.get()
        val postShader = ShaderCompat.postShaderParticles()
        val activeShader = shader?.get() ?: return
        val engine = ClientParticleEngine.instance() ?: return
        val batches = linkedMapOf<Batch, MutableList<BridgeParticle>>()
        fun collect(particle: BridgeParticle) {
            if (frustum.isVisible(particle.getRenderBoundingBox(partialTick))) {
                val batch = Batch(particle.sceneTexture(), particle.sceneAdditive, particle.throughBlocks)
                batches.getOrPut(batch) { arrayListOf() }.add(particle)
            }
        }
        if (postShader) {
            engine.forEachBridgeParticle { particle ->
                if (particle.throughBlocks || particle.deferredSceneMaterial() || particle.postShaderAdditive()) collect(particle)
            }
        } else {
            engine.forEachSceneParticle { particle ->
                if (particle.throughBlocks || sceneMaterials) collect(particle)
            }
        }
        if (batches.isEmpty()) return
        scene.capture(Minecraft.getInstance().mainRenderTarget)
        val buffer = vertices ?: ByteBufferBuilder(16384).also { vertices = it }
        val previousShader = RenderSystem.getShader()
        val previousTexture = RenderSystem.getShaderTexture(0)
        val previousLightmap = RenderSystem.getShaderTexture(2)
        setLegacyShader(activeShader)
        lightmap.turnOnLightLayer()
        scene.bind(activeShader)
        RenderSystem.enableBlend()
        RenderSystem.disableCull()
        RenderSystem.depthMask(false)
        try {
            for ((batch, particles) in batches.entries.sortedBy { it.key.throughBlocks }) {
                if (batch.throughBlocks) RenderSystem.disableDepthTest() else RenderSystem.enableDepthTest()
                if (batch.additive) RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE)
                else RenderSystem.defaultBlendFunc()
                RenderSystem.setShaderTexture(0, batch.texture)
                val builder = BufferBuilder(buffer, VertexFormat.Mode.QUADS, format)
                for (particle in particles) {
                    val material = if (sceneMaterials) particle.sceneMaterial else ParticleSceneMaterial.NONE
                    particle.renderGeometry(SceneParticleVertices(builder, material), camera, partialTick, scenePass = true)
                }
                val mesh = builder.build() ?: continue
                mesh.sortQuads(buffer, VertexSorting.DISTANCE_TO_ORIGIN)
                BufferUploader.drawWithShader(mesh)
            }
        } finally {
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
    }
}
