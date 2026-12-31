package work.nekow.particledrawing.api

/** 持续作用。加速度先于积分，平流在积分后，约束最后处理两端的相对运动。 */
sealed class RegionAction {
    data class Acceleration @JvmOverloads constructor(
        val vector: RegionVector, val weight: RegionWeight = RegionWeight.FLAT,
    ) : RegionAction()

    data class Advect @JvmOverloads constructor(
        val vector: RegionVector, val transfer: Double = 0.0, val weight: RegionWeight = RegionWeight.FLAT,
    ) : RegionAction() {
        init { regionRange(transfer in 0.0..1.0) }
    }

    /** 包含连续检测。无法确定片元范围时，只有明确关闭 includeVisualExtent 才能按中心检测。 */
    data class KeepOutside @JvmOverloads constructor(
        val gap: Double = 0.0, val includeVisualExtent: Boolean = true,
    ) : RegionAction() {
        init { regionRange(gap in 0.0..128.0) }
    }
}

enum class RegionCombine { STRONGEST, SUM, CAPPED }
enum class RegionFade { CONSTANT, LINEAR, QUADRATIC }

/** 沿经过的轨迹留样。速度低于 minSpeed 时不再留样，达到 fullSpeed 时强度为 1。 */
data class RegionHistory @JvmOverloads constructor(
    val ticks: Int,
    val minSpeed: Double = 0.0,
    val fullSpeed: Double = 1.0,
    val fade: RegionFade = RegionFade.QUADRATIC,
    val combine: RegionCombine = RegionCombine.STRONGEST,
    val limit: Double = 1.0,
    val maxSpeed: Double = 1024.0,
) {
    init {
        regionRange(ticks in 1..MAX_TICKS && minSpeed in 0.0..128.0 &&
            fullSpeed > 0.0 && fullSpeed <= 128.0 && limit > 0.0 && limit <= 128.0 &&
            maxSpeed > minSpeed && maxSpeed <= 1024.0)
    }

    companion object {
        const val MAX_TICKS = 64
    }
}

/** 固定区域或有限轨迹上的持续作用。durationTicks 为 0 时持续至关闭或最后一个来源消失。 */
data class RegionField @JvmOverloads constructor(
    val region: ParticleRegion,
    val action: RegionAction,
    val history: RegionHistory? = null,
    val durationTicks: Int = 0,
    val breakDistance: Double = 16.0,
    val fade: RegionFade = RegionFade.CONSTANT,
) {
    init {
        regionRange(durationTicks in 0..1_728_000 && breakDistance > 0.0 && breakDistance <= 1024.0)
        regionRange(fade == RegionFade.CONSTANT || (durationTicks > 0 && action !is RegionAction.KeepOutside))
        when (action) {
            is RegionAction.Acceleration -> validate(action.vector, action.weight)
            is RegionAction.Advect -> validate(action.vector, action.weight)
            is RegionAction.KeepOutside -> regionRange(history == null &&
                (region !is ParticleRegion.Sphere || region.radius >= 1e-4))
        }
    }

    private fun validate(vector: RegionVector, weight: RegionWeight) {
        vector.validate(region, history != null)
        regionRange(weight.inner < region.edge)
    }

    class Builder internal constructor(private val region: ParticleRegion, private val action: RegionAction) {
        private var history: RegionHistory? = null
        private var ticks = 0
        private var distance = 16.0
        private var fade = RegionFade.CONSTANT
        fun history(path: RegionHistory) = apply { history = path }
        fun duration(ticks: Int) = apply { this.ticks = ticks }
        fun breakDistance(blocks: Double) = apply { distance = blocks }
        fun fade(curve: RegionFade) = apply { fade = curve }
        fun build() = RegionField(region, action, history, ticks, distance, fade)
    }

    companion object {
        @JvmStatic fun builder(region: ParticleRegion, action: RegionAction) = Builder(region, action)
    }
}

enum class RegionSupport {
    SUPPORTED, WRONG_LEVEL, ENDED, GPU, SYNCED, SHAPE, FRAME_POSITION, VISUAL_EXTENT, COLLISION, BUDGET, EMPTY, PREDICATE,
}

/** 一次调用或最近一个模拟刻的计数。elapsedNanos 为参与来源的模拟耗时，包含配方本身。 */
data class RegionStats(
    val candidates: Long, val hits: Long, val unresolved: Long, val elapsedNanos: Long,
) {
    companion object {
        @JvmField val EMPTY = RegionStats(0, 0, 0, 0)
    }
}

/** 仅由所属主线程调用。把实体或自定义轨迹采样为一次不可变变换。 */
fun interface RegionTracker {
    fun sample(): RegionPose
}

/** 持续绑定由所有选中来源共用。关闭不停止源的发射。 */
interface RegionBinding : AutoCloseable {
    val active: Boolean
    val paused: Boolean
    val stats: RegionStats
    fun move(pose: RegionPose): RegionBinding
    fun follow(tracker: RegionTracker): RegionBinding
    fun update(field: RegionField): RegionBinding
    fun pause(): RegionBinding
    fun resume(): RegionBinding
    override fun close()
}
