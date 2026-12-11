package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.api.ParticleSceneMaterial

/** 场景材质沿用同一模型、四边形与拖尾顶点生成。 */
internal object SceneParticleQuads {
    data class Batch(var material: ParticleSceneMaterial, var throughBlocks: Boolean, var opaque: Boolean)

    private val lookup = Batch(ParticleSceneMaterial.NONE, false, false)
    private var last: OrientedQuadRenderState? = null

    val batches = linkedMapOf<Batch, OrientedQuadRenderState>()
    private val texelInstances get() = SceneParticlePass.supportsSceneTexels
    val opaqueWorld = OrientedQuadRenderState()
    private val spare = ArrayDeque<OrientedQuadRenderState>()
    private val spareCompact = ArrayDeque<OrientedQuadRenderState>()

    fun forMaterial(material: ParticleSceneMaterial, throughBlocks: Boolean = false, opaque: Boolean = false): OrientedQuadRenderState {
        if (lookup.material === material && lookup.throughBlocks == throughBlocks && lookup.opaque == opaque) {
            last?.let { return it }
        }
        lookup.material = material
        lookup.throughBlocks = throughBlocks
        lookup.opaque = opaque
        val state = batches[lookup] ?: batches.getOrPut(lookup.copy()) {
            val compact = texelInstances && !opaque
            val pool = if (compact) spareCompact else spare
            pool.removeFirstOrNull() ?: OrientedQuadRenderState(compact)
        }
        last = state
        return state
    }

    fun reset() {
        opaqueWorld.clear()
        for (state in batches.values) {
            state.clear()
            val pool = if (state.compactScene) spareCompact else spare
            if (pool.size < 16) pool.addLast(state)
        }
        batches.clear()
        lookup.material = ParticleSceneMaterial.NONE
        last = null
    }
}
