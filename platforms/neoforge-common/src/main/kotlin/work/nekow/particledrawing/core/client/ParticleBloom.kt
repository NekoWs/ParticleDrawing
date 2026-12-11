package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.perf.ParticlePerf
import java.util.Optional

/** Accumulates only opted-in particle radiance, then blurs it at half resolution. */
internal class ParticleBloom : AutoCloseable {
    private val format = SceneGpuFormat.RGBA16_FLOAT
    private val pipelines = hashMapOf<Pair<Int, SceneGpuFormat>, SceneRenderPipeline>()
    private var targets: Targets? = null

    fun emission(width: Int, height: Int): SceneTextureView {
        val current = targets?.takeIf { it.width == width && it.height == height } ?: run {
            close()
            Targets(width, height, format).also { targets = it }
        }
        return requireNotNull(current.emission.colorTextureView)
    }

    fun composite(destination: SceneTextureView) {
        val current = requireNotNull(targets)
        val emission = requireNotNull(current.emission.colorTextureView)
        val horizontal = requireNotNull(current.horizontal.colorTextureView)
        val vertical = requireNotNull(current.vertical.colorTextureView)
        draw(emission, horizontal, 0)
        draw(horizontal, vertical, 1)
        draw(vertical, destination, 2)
    }

    private fun draw(source: SceneTextureView, target: SceneTextureView, phase: Int) {
        val colorFormat = target.texture().format
        val blend = if (phase == 2) Optional.of(SceneBlendFunction.ADDITIVE) else Optional.empty()
        val pipeline = pipelines.getOrPut(phase to colorFormat) {
            SceneRenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "particle_bloom/$phase/${colorFormat.name.lowercase()}"))
                .withVertexShader(PARTICLE_FULLSCREEN_VERTEX_SHADER)
                .withFragmentShader(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "core/particle_bloom"))
                .withShaderDefine("PD_BLOOM_PASS", phase)
                .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
                .withPrimitiveTopology(SceneTopology.TRIANGLES)
                .withColorTargetState(SceneColorTargetState(blend, colorFormat, SceneColorTargetState.WRITE_COLOR))
                .withCull(false)
                .build()
        }
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.LINEAR)
        val encoder = RenderSystem.getDevice().createCommandEncoder()
        encoder.createRenderPass({ "Particle bloom" }, target, Optional.empty()).use { pass ->
            pass.useScenePipeline(pipeline)
            pass.bindSceneTexture("InSampler", source, sampler)
            ParticlePerf.draw()
            pass.draw(3, 1, 0, 0)
        }
    }

    override fun close() {
        targets?.close()
        targets = null
    }

    private class Targets(val width: Int, val height: Int, private val format: SceneGpuFormat) : AutoCloseable {
        val emission = createFloatParticleTarget("Particle emission", width, height, format)
        private fun halfTarget(name: String): TextureTarget =
            createFloatParticleTarget(name, (width + 1) / 2, (height + 1) / 2, format)

        val horizontal = halfTarget("Particle bloom horizontal")
        val vertical = halfTarget("Particle bloom vertical")

        override fun close() {
            emission.destroyBuffers()
            horizontal.destroyBuffers()
            vertical.destroyBuffers()
        }
    }
}
