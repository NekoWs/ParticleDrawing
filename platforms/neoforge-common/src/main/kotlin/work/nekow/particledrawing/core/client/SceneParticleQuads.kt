package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.api.ParticleSceneMaterial

/** 场景材质沿用同一模型、四边形与拖尾顶点生成。 */
internal object SceneParticleQuads {
    data class Batch(val material: ParticleSceneMaterial, val throughBlocks: Boolean, val opaque: Boolean)

    val batches = linkedMapOf<Batch, OrientedQuadRenderState>()
    var preferIndexed = false
    private val texelInstances get() = SceneParticlePass.supportsSceneTexels
    val opaqueWorld = OrientedQuadRenderState()
    private val spare = ArrayDeque<OrientedQuadRenderState>()
    private val spareCompact = ArrayDeque<OrientedQuadRenderState>()

    fun forMaterial(material: ParticleSceneMaterial, throughBlocks: Boolean = false, opaque: Boolean = false): OrientedQuadRenderState =
        batches.getOrPut(Batch(material, throughBlocks, opaque)) {
            val compact = texelInstances && !opaque && !preferIndexed
            val pool = if (compact) spareCompact else spare
            pool.removeFirstOrNull() ?: OrientedQuadRenderState(compact)
        }

    fun reset() {
        opaqueWorld.clear()
        for (state in batches.values) {
            state.clear()
            val pool = if (state.compactScene) spareCompact else spare
            if (pool.size < 16) pool.addLast(state)
        }
        batches.clear()
    }
}
