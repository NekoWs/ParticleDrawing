package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.animation.ParticleUvRegion
import work.nekow.particledrawing.animation.UvData

/** 把本帧的时钟与已加载贴图交给核心选帧。 */
internal fun ParticleUvRegion.updateFromTexture(
    entry: TextureCache.Entry,
    uv: UvData?,
    animationStartNanos: Long,
    clock: RenderParticle?,
    age: Int,
    partialTick: Float,
) {
    val elapsed = if (uv?.mode == UvData.Mode.ANIMATED) {
        (System.nanoTime() - animationStartNanos) / 1_000_000_000.0
    } else 0.0
    val sprite = entry.animation
    if (sprite?.animated == true) {
        val ageTicks = clock?.ageTicks(partialTick)?.toDouble() ?: (age + partialTick).toDouble()
        update(uv, entry.width, entry.height, elapsed, sprite, ageTicks, clock?.lifetimeTicks() ?: -1)
    } else {
        update(uv, entry.width, entry.height, elapsed, sprite, 0.0, -1)
    }
}
