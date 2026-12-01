package work.nekow.particledrawing.animation

/** 普通粒子的速度单位为格/毫秒。与编辑器一致，关键帧之间用梯形面积，两端恒速延伸。 */
internal class VelocityIntegral(private val keys: List<AnimKeyframe>) {
    private val prefix = DoubleArray(keys.size).also { sums ->
        for (i in 1 until keys.size) {
            val a = keys[i - 1]
            val b = keys[i]
            sums[i] = sums[i - 1] + (a.value + b.value) * 0.5 * (b.ms.toDouble() - a.ms)
        }
    }
    private val origin = integralFromFirst(0.0)

    fun at(ms: Double): Double = integralFromFirst(ms) - origin

    private fun integralFromFirst(ms: Double): Double {
        val first = keys.first()
        val last = keys.last()
        if (ms <= first.ms) return (ms - first.ms) * first.value
        if (ms >= last.ms) return prefix.last() + (ms - last.ms) * last.value
        var left = 0
        var right = keys.lastIndex
        while (left + 1 < right) {
            val mid = (left + right) ushr 1
            if (keys[mid].ms <= ms) left = mid else right = mid
        }
        val a = keys[left]
        val b = keys[right]
        val span = ms - a.ms
        val velocity = a.value + (b.value - a.value) * (span / (b.ms.toDouble() - a.ms))
        return prefix[left] + (a.value + velocity) * 0.5 * span
    }
}
