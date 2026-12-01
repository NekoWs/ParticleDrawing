package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.config.ParticleDrawingConfig

internal object ParticleOitPass {
    fun enabled(): Boolean = ParticleDrawingConfig.CLIENT.weightedParticleTransparency.get() && !ShaderCompat.legacyPipelines()
}
