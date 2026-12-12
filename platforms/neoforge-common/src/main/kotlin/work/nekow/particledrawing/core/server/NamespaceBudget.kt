package work.nekow.particledrawing.core.server

import work.nekow.particledrawing.api.ParticleBudget

/** 由维度引擎持有，只在服务端主线程记账。预订与已出生粒子共用额度。 */
internal class NamespaceBudget(val namespace: String, val limits: ParticleBudget) {
    var available = limits.maxParticles
        private set
    private var emitters = 0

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
