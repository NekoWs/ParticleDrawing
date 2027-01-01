package work.nekow.particledrawing.api

import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 寿命曲线通道。
 *
 * 各通道的取值是乘数（缺省 1.0），逐帧乘在粒子自身的颜色/缩放之上；
 * 多条曲线落在同一通道时相乘（见 [ParticleLifeCurve]）。
 */
enum class CurveChannel {
    /** 透明度乘数。 */
    ALPHA,

    /** 尺寸乘数（各向同性；各向异性粒子的两个轴同乘）。 */
    SCALE,

    RED, GREEN, BLUE,

    /**
     * 对外光强乘数。
     *
     * 只作用于动态光照，不改变片元颜色、透明度或全亮标志；最终光强还会跟随
     * 透明度、尺寸、出生/退场包络与运行时 [ParticleHandle.lightIntensity] 一起收束。
     */
    LIGHT,
}

/**
 * 曲线关键帧。
 *
 * @param tTicks 从生成那一刻算起的 tick 数（1 tick = 50ms），首个关键帧可以大于 0
 * @param value 该时刻的通道值（乘数）
 * @param easing 从上一关键帧到本帧的缓动（本帧是目标帧）
 */
class CurveKey(
    @JvmField val tTicks: Float,
    @JvmField val value: Float,
    @JvmField val easing: EasingType = EasingType.LINEAR,
) {
    init {
        requireLocalized(tTicks.isFinite() && tTicks >= 0f && value.isFinite()) {
            translation("error.curve.key_value")
        }
    }

    companion object {
        /** 线性关键帧。 */
        @JvmStatic
        fun at(tTicks: Number, value: Number): CurveKey =
            CurveKey(checked(tTicks), checked(value), EasingType.LINEAR)

        /** 带缓动的关键帧；缓动作用于本帧到下一帧这一段。 */
        @JvmStatic
        fun at(tTicks: Number, value: Number, easing: EasingType): CurveKey =
            CurveKey(checked(tTicks), checked(value), easing)

        /** 阶跃关键帧：值保持到下一关键帧才跳变。 */
        @JvmStatic
        fun step(tTicks: Number, value: Number): CurveKey =
            CurveKey(checked(tTicks), checked(value), EasingType.NONE)

        /** 显式时间入口；曲线保留小数刻。 */
        @JvmStatic
        fun at(time: Time, value: Number): CurveKey = at(time.ticks, value)

        /** 显式时间与公开缓动入口。 */
        @JvmStatic
        fun at(time: Time, value: Number, easing: Ease): CurveKey =
            at(time.ticks, value, easing.toEasingType())

        /** 显式时间的阶跃关键帧。 */
        @JvmStatic
        fun step(time: Time, value: Number): CurveKey = step(time.ticks, value)

        /** Double 超 Float 范围时不能静默变成 Infinity。 */
        private fun checked(value: Number): Float {
            val f = value.toFloat()
            requireLocalized(f.isFinite()) { translation("error.curve.key_value") }
            return f
        }
    }
}

/**
 * 一条寿命曲线：某个通道随时间（生成后 tick 数）的乘数。
 *
 * 作用于单颗粒子在其寿命内的外观，生成时随 spawn 包下发一次即可。
 * 关键帧按 [CurveKey.tTicks] 升序存放（构造时排序）；取值时刻落在首尾之外时取端点值。
 */
class ParticleCurve(
    @JvmField val channel: CurveChannel,
    keys: List<CurveKey>,
) {

    /** 关键帧，按时刻升序。 */
    @JvmField
    val keys: List<CurveKey> = java.util.List.copyOf(keys.sortedBy { it.tTicks })

    init {
        requireLocalized(this.keys.isNotEmpty()) { translation("error.curve.empty") }
        requireLocalized(this.keys.size <= MAX_KEYS) { translation("error.curve.key_limit", this.keys.size, MAX_KEYS) }
        requireLocalized(this.keys.first().tTicks >= 0f) { translation("error.curve.key_time") }
    }

    /** [ticks]（生成后 tick 数）处的通道值；段内按后一关键帧的缓动插值。 */
    fun valueAt(ticks: Float): Float {
        val k = keys
        val first = k[0]
        if (ticks <= first.tTicks) return first.value
        val last = k[k.size - 1]
        if (ticks >= last.tTicks || ticks.isNaN()) return last.value

        // 取第一个达到采样时刻的关键帧，保留同刻关键帧的原有边界顺序。
        var lo = 1
        var hi = k.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (ticks <= k[mid].tTicks) hi = mid else lo = mid + 1
        }
        val a = k[lo - 1]
        val b = k[lo]
        val f = (ticks - a.tTicks) / (b.tTicks - a.tTicks)
        return a.value + (b.value - a.value) * b.easing.evaluate(f)
    }

    /** 复制一份。 */
    fun copy(): ParticleCurve = ParticleCurve(channel, keys)

    companion object {
        /** 单条曲线的关键帧上限（超出报错，不截断）。 */
        const val MAX_KEYS = 256

        @JvmStatic
        fun of(channel: CurveChannel, vararg keys: CurveKey): ParticleCurve =
            ParticleCurve(channel, keys.toList())

        @JvmStatic
        fun alpha(vararg keys: CurveKey): ParticleCurve = ParticleCurve(CurveChannel.ALPHA, keys.toList())

        @JvmStatic
        fun scale(vararg keys: CurveKey): ParticleCurve = ParticleCurve(CurveChannel.SCALE, keys.toList())

        @JvmStatic
        fun red(vararg keys: CurveKey): ParticleCurve = ParticleCurve(CurveChannel.RED, keys.toList())

        @JvmStatic
        fun green(vararg keys: CurveKey): ParticleCurve = ParticleCurve(CurveChannel.GREEN, keys.toList())

        @JvmStatic
        fun blue(vararg keys: CurveKey): ParticleCurve = ParticleCurve(CurveChannel.BLUE, keys.toList())

        /** 对外光强曲线（乘数）。只影响动态光照，不改片元外观。 */
        @JvmStatic
        fun light(vararg keys: CurveKey): ParticleCurve = ParticleCurve(CurveChannel.LIGHT, keys.toList())
    }
}

/**
 * 一颗粒子的整套寿命曲线：各通道的乘数，可叠加。
 *
 * 不可变，用 [plus] 叠加新曲线（原对象不变）。
 */
class ParticleLifeCurve(curves: List<ParticleCurve>) {

    /** 全部曲线（同通道可有多条，取值时相乘）。 */
    @JvmField
    val curves: List<ParticleCurve> = java.util.List.copyOf(curves)

    init {
        requireLocalized(this.curves.size <= MAX_CURVES) { translation("error.curve.limit", this.curves.size, MAX_CURVES) }
    }

    fun isEmpty(): Boolean = curves.isEmpty()

    /** 是否含某个通道（逐帧取值用）。 */
    fun has(channel: CurveChannel): Boolean {
        for (c in curves) if (c.channel == channel) return true
        return false
    }

    /** [ticks] 处某个通道的总乘数；该通道没有曲线时返回 1（即不改变原外观）。 */
    fun valueAt(channel: CurveChannel, ticks: Float): Float {
        var v = 1f
        for (c in curves) {
            if (c.channel == channel) v *= c.valueAt(ticks)
        }
        return v
    }

    /** 叠加一条曲线，返回新对象（原对象不变）。 */
    fun plus(curve: ParticleCurve): ParticleLifeCurve = ParticleLifeCurve(curves + curve)

    /** 叠加一整套曲线，返回新对象。 */
    fun plus(other: ParticleLifeCurve): ParticleLifeCurve = ParticleLifeCurve(curves + other.curves)

    companion object {
        /** 整套曲线的条数上限（协议边界）。 */
        const val MAX_CURVES = 8

        @JvmField
        val EMPTY = ParticleLifeCurve(emptyList())

        @JvmStatic
        fun of(vararg curves: ParticleCurve): ParticleLifeCurve = ParticleLifeCurve(curves.toList())
    }
}
