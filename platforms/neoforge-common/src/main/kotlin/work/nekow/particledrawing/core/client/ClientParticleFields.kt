package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.core.ParticleFieldSamples
import work.nekow.particledrawing.core.network.FieldPlacement
import work.nekow.particledrawing.math.Vec3

internal object ClientParticleFields {
    private var placements = emptyList<FieldPlacement>()
    private val samples = ParticleFieldSamples()
    private var localPlacements: Collection<FieldPlacement> = emptyList()
    private var localSamples: ParticleFieldSamples? = null

    fun replace(next: List<FieldPlacement>) {
        placements = next
        refresh()
    }

    fun replaceLocal(next: Collection<FieldPlacement>) {
        localPlacements = next
        localSamples = if (next.isEmpty()) null else (localSamples ?: ParticleFieldSamples())
        localSamples?.refresh(localPlacements, ::resolveRecipeAnchor)
    }

    fun refresh() {
        samples.refresh(placements, ::resolveRecipeAnchor)
        localSamples?.refresh(localPlacements, ::resolveRecipeAnchor)
    }

    fun accelerationAt(position: Vec3, tick: Long): Vec3 = samples.accelerationAt(position, tick)

    fun localAccelerationAt(position: Vec3, tick: Long): Vec3 =
        localSamples?.accelerationAt(position, tick) ?: Vec3.ZERO

    fun clear() {
        replaceLocal(emptyList())
        replace(emptyList())
    }
}
