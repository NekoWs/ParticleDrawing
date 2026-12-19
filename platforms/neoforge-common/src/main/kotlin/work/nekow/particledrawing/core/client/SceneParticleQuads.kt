package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.api.ParticleSceneMaterial

/** 场景材质沿用同一模型、四边形与拖尾顶点生成。 */
internal object SceneParticleQuads {
    data class Batch(var material: ParticleSceneMaterial, var throughBlocks: Boolean, var opaque: Boolean) {
        // 回收时间不参与批次的相等性或哈希。
        var returnedAt = 0L
    }

    private val lookup = Batch(ParticleSceneMaterial.NONE, false, false)
    private var last: OrientedQuadRenderState? = null

    val batches = linkedMapOf<Batch, OrientedQuadRenderState>()
    private val texelInstances get() = SceneParticlePass.supportsSceneTexels
    val opaqueWorld = OrientedQuadRenderState()
    private val spare = BatchPool<OrientedQuadRenderState>()
    private val spareCompact = BatchPool<OrientedQuadRenderState>()

    /** 优先复用相同材质的容量，材质变化时才借最早归还的缓冲。避免大拖尾让每个小图层都扩容。 */
    internal class BatchPool<T : Any> {
        private val free = linkedMapOf<Batch, T>()

        fun take(key: Batch): T? = free.remove(key) ?: free.pollFirstEntry()?.value

        fun put(key: Batch, value: T, frame: Long) {
            if (free.size >= 32) return
            key.returnedAt = frame
            free[key] = value
        }

        fun trim(frame: Long) {
            while (free.isNotEmpty() && frame - free.keys.first().returnedAt >= SceneBufferUsage.RETAIN_FRAMES) {
                free.pollFirstEntry()
            }
        }

        fun clear() = free.clear()
    }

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
            pool.take(lookup) ?: OrientedQuadRenderState(compact)
        }
        last = state
        return state
    }

    fun reset(release: Boolean = false) {
        opaqueWorld.clear()
        if (release) {
            spare.clear()
            spareCompact.clear()
        } else {
            val frame = TextureCache.renderFrameSequence()
            spare.trim(frame)
            spareCompact.trim(frame)
            for ((key, state) in batches) {
                state.clear()
                val pool = if (state.compactScene) spareCompact else spare
                pool.put(key, state, frame)
            }
        }
        batches.clear()
        lookup.material = ParticleSceneMaterial.NONE
        last = null
    }
}
