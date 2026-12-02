package work.nekow.particledrawing.core.client

import net.minecraft.CrashReport
import net.minecraft.ReportedException
import net.minecraft.client.Camera
import net.minecraft.client.particle.ParticleEngine
import net.minecraft.client.particle.ParticleRenderType
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.state.level.ParticleGroupRenderState
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.config.ParticleDrawingConfig

/**
 * 自定义粒子渲染分组：绕开原版 SINGLE_QUADS 分组每 group 的粒子数硬上限，
 * 让大批量动画粒子也能进入原版批量渲染管线。
 */
val BATCHED_QUADS: ParticleRenderType = batchedQuadRenderType()

/**
 * 无粒子数上限的 quad 粒子分组：提取流程复用原版，渲染状态换成 [OrientedQuadRenderState]，
 * 后者按宽高两个尺寸出图，能画定向线段。
 */
class BatchedQuadParticleGroup(
    engine: ParticleEngine,
    private val particleType: ParticleRenderType,
) : BatchedQuadGroupBase(engine, particleType) {

    private val renderState = OrientedQuadRenderState()

    /** 与原版 QuadParticleGroup 同一套提取逻辑（含崩溃归因），只换了渲染状态。 */
    override fun extractRenderState(frustum: Frustum, camera: Camera, partialTickTime: Float): ParticleGroupRenderState {
        SceneParticleQuads.reset()
        val weighted = ParticleOitPass.beginFrame()
        val customPipelines = !ShaderCompat.legacyPipelines()
        val sceneMaterials = customPipelines && ParticleDrawingConfig.CLIENT.sceneMaterials.get()
        val distantTerrain = customPipelines && DistantTerrainDepth.enabled
        for (particle in particles) {
            val bridge = particle as BridgeParticle
            if (bridge.inFrustum(frustum, partialTickTime)) {
                try {
                    val destination = when {
                        customPipelines && bridge.throughBlocks -> SceneParticleQuads.forMaterial(
                            if (sceneMaterials) bridge.sceneMaterial else ParticleSceneMaterial.NONE, throughBlocks = true,
                        )
                        sceneMaterials && bridge.sceneMaterial.active -> SceneParticleQuads.forMaterial(bridge.sceneMaterial)
                        bridge.postShaderAdditive() -> SceneParticleQuads.forMaterial(ParticleSceneMaterial.NONE)
                        weighted != null && bridge.weightedAlpha(partialTickTime) -> weighted
                        distantTerrain && bridge.opaqueWorld(partialTickTime) ->
                            SceneParticleQuads.opaqueWorld
                        distantTerrain -> SceneParticleQuads.forMaterial(ParticleSceneMaterial.NONE)
                        else -> renderState
                    }
                    bridge.extract(destination, camera, partialTickTime)
                } catch (t: Throwable) {
                    val report = CrashReport.forThrowable(t, "Rendering Particle")
                    val category = report.addCategory("Particle being rendered")
                    category.setDetail("Particle") { bridge.toString() }
                    category.setDetail("Particle Type") { particleType.toString() }
                    throw ReportedException(report)
                }
            }
        }
        return renderState
    }
}
