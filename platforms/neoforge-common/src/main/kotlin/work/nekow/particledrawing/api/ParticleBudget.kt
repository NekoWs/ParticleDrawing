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

    companion object {
        /** 一组 1024 颗常规粒子、4 台发射器、每个客户端 1024 颗发射存量。 */
        @JvmStatic
        fun conservative(): ParticleBudget = forGroups(1)

        /** 按四组同时运行设置上限。 */
        @JvmStatic
        fun balanced(): ParticleBudget = forGroups(4)

        /** 按两批各四组重叠运行设置上限。 */
        @JvmStatic
        fun high(): ParticleBudget = forGroups(8)

        /** 不另设低于 Int.MAX_VALUE 的命名空间上限，仍受全局配置和单台发射器限制。 */
        @JvmStatic
        fun unlimited(): ParticleBudget = ParticleBudget(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)

        private fun forGroups(count: Int) = ParticleBudget(
            maxParticles = 1024 * count,
            maxEmitters = 4 * count,
            maxEmitterParticles = 1024 * count,
        )

        internal const val MAX_NAMESPACE_LENGTH = 256
        private val validName = Regex("[a-z0-9_.-]+")

        // 保留原 internal companion 上的方法名，避免 internal 方法追加模块名。
        @JvmName("validateNamespace")
        internal fun validateNamespace(namespace: String) {
            requireLocalized(namespace.length <= MAX_NAMESPACE_LENGTH && validName.matches(namespace)) {
                translation("error.manager.namespace", namespace)
            }
        }
    }
}

/**
 * [ParticleManager.budgetSnapshot] 调用时的命名空间占用，不随之后的生成或回收改变。
 * [ParticleBudget.maxEmitterParticles] 是每个客户端的上限，快照不统计客户端发射存量。
 */
class ParticleBudgetSnapshot internal constructor(
    val namespace: String,
    val limits: ParticleBudget,
    /** 已出生、尚未回收的常规粒子数。 */
    val activeParticles: Int,
    /** [Draw.place] 已预订、尚未领取的位置数，不含普通延迟出生任务。 */
    val reservedParticles: Int,
    /** 已登记、尚未停止的发射器数。 */
    val activeEmitters: Int,
) {
    /** 已占用的 [ParticleBudget.maxParticles] 额度。 */
    val usedParticles: Int get() = activeParticles + reservedParticles
}
