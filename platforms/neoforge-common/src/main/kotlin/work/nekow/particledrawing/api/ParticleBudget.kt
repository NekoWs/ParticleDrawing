package work.nekow.particledrawing.api

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 同一维度内一个命名空间的额外上限。各项可为零，全局配置仍然生效。
 * @param maxParticles 常规粒子数，包含组成员和 Draw.place 预订的位置。
 * @param maxEmitters 同时登记的发射器数。
 * @param maxEmitterParticles 每个客户端上所有这些发射器生成的存活粒子总数。
 */
data class ParticleBudget(
    val maxParticles: Int,
    val maxEmitters: Int,
    val maxEmitterParticles: Int,
) {
    init {
        requireLocalized(maxParticles >= 0 && maxEmitters >= 0 && maxEmitterParticles >= 0) {
            translation("error.manager.negative_budget")
        }
    }

    internal companion object {
        const val MAX_NAMESPACE_LENGTH = 256
        private val validName = Regex("[a-z0-9_.-]+")

        fun validateNamespace(namespace: String) {
            requireLocalized(namespace.length <= MAX_NAMESPACE_LENGTH && validName.matches(namespace)) {
                translation("error.manager.namespace", namespace)
            }
        }
    }
}
