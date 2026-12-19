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

/** Share the selected frame between routing, batch invalidation and vertex submission. */
internal class ParticleTextureSample {
    val region = ParticleUvRegion()
    private var entry: TextureCache.Entry? = null
    private var frame = Long.MIN_VALUE
    private var changed = false
    private var animated = false
    private var classificationValid = false
    private var translucent = false
    private var cell = 0
    private var centerColumn = false

    fun invalidate() {
        entry = null
        classificationValid = false
    }

    fun update(
        entry: TextureCache.Entry,
        uv: UvData?,
        animationStartNanos: Long,
        clock: RenderParticle?,
        age: Int,
        partialTick: Float,
    ): Boolean {
        val sameEntry = entry === this.entry
        // 静态区域只在换贴图或 setUv 失效后重算。同帧重复查询仍返回首次采样的变化标志。
        if (sameEntry && !animated) return changed && frame == TextureCache.renderFrameSequence()
        val current = TextureCache.renderFrameSequence()
        if (sameEntry && frame == current) return changed
        frame = current
        if (!sameEntry) {
            this.entry = entry
            animated = entry.animatedUv(uv)
        }
        val u0 = region.u0; val v0 = region.v0; val u1 = region.u1; val v1 = region.v1
        region.updateFromTexture(entry, uv, animationStartNanos, clock, age, partialTick)
        changed = u0 != region.u0 || v0 != region.v0 || u1 != region.u1 || v1 != region.v1
        if (changed || !sameEntry) classificationValid = false
        return changed
    }

    fun samplesAlpha(cell: Int, centerColumn: Boolean = false): Boolean {
        val texture = entry ?: return false
        if (!texture.translucent) return false
        val alpha = texture.alphaCoverage ?: return true
        if (!classificationValid || cell != this.cell || centerColumn != this.centerColumn) {
            val center = (region.u0 + region.u1) * 0.5f
            translucent = when {
                centerColumn -> alpha.samplesAlpha(center, region.v0, center, region.v1)
                cell != 0 -> ParticleModelRenderer.cellSamplesAlpha(alpha, region, cell)
                else -> alpha.samplesAlpha(region.u0, region.v0, region.u1, region.v1)
            }
            this.cell = cell
            this.centerColumn = centerColumn
            classificationValid = true
        }
        return translucent
    }
}

internal fun TextureCache.Entry.animatedUv(uv: UvData?): Boolean =
    animation?.animated == true || uv?.mode == UvData.Mode.ANIMATED
