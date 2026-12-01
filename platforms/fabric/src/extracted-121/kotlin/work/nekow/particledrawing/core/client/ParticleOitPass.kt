package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.config.ParticleDrawingConfig

internal object ParticleOitPass {
    val quads = OrientedQuadRenderState()

    fun beginFrame(): OrientedQuadRenderState? {
        quads.clear()
        return quads.takeIf {
            ParticleDrawingConfig.CLIENT.weightedParticleTransparency.get() && !ShaderCompat.legacyPipelines()
        }
    }
}
