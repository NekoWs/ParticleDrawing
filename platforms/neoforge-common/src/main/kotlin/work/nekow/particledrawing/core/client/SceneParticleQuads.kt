package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.api.ParticleSceneMaterial

/** 场景材质沿用同一模型、四边形与拖尾顶点生成。 */
internal object SceneParticleQuads {
    data class Batch(val material: ParticleSceneMaterial, val throughBlocks: Boolean, val opaque: Boolean)

    val batches = linkedMapOf<Batch, OrientedQuadRenderState>()
    val opaqueWorld = OrientedQuadRenderState()
    private val spare = ArrayDeque<OrientedQuadRenderState>()

    fun forMaterial(material: ParticleSceneMaterial, throughBlocks: Boolean = false, opaque: Boolean = false): OrientedQuadRenderState =
        batches.getOrPut(Batch(material, throughBlocks, opaque)) { spare.removeFirstOrNull() ?: OrientedQuadRenderState() }

    fun reset() {
        opaqueWorld.clear()
        for (state in batches.values) {
            state.clear()
            if (spare.size < 16) spare.addLast(state)
        }
        batches.clear()
    }
}
