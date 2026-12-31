package work.nekow.particledrawing.core.server

import work.nekow.particledrawing.api.ParticleBudget
import work.nekow.particledrawing.api.ParticleBudgetSnapshot

/** 由对应关卡持有，只在所属主线程记账。预订与已出生粒子共用额度。 */
internal class NamespaceBudget(val namespace: String, val limits: ParticleBudget) {
    var available = limits.maxParticles
        private set
    private var emitters = 0

    fun snapshot(reservedParticles: Int) = ParticleBudgetSnapshot(
        namespace = namespace,
        limits = limits,
        activeParticles = limits.maxParticles - available - reservedParticles,
        reservedParticles = reservedParticles,
        activeEmitters = emitters,
    )

    fun occupy(count: Int = 1) {
        check(count in 0..available)
        available -= count
    }

    fun release(count: Int = 1) {
        check(count in 0..(limits.maxParticles - available))
        available += count
    }

    fun clearParticles() { available = limits.maxParticles }

    fun startEmitter(): Boolean {
        if (emitters >= limits.maxEmitters) return false
        emitters++
        return true
    }

    fun stopEmitter() {
        check(emitters > 0)
        emitters--
    }
}
