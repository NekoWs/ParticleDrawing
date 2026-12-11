package work.nekow.particledrawing.animation.emitter

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

// 发射器的推进逻辑：纯数学，不碰渲染与网络，便于单测。
// 里程口径按段内插值发射，因为要的是一颗正好落在段中间的位置。

/**
 * 按里程发射的推进器：喂进锚点每帧的插值位置，吐出这一帧该在哪些位置发射。
 *
 * 锚点从 [from] 走到 [to]，累计里程每满 [spacing] 格发射一颗，位置落在段内的等距点上，
 * 所以粒子间距不受帧率影响。
 */
internal class DistanceAdvance(private val spacing: Double) {

    init {
        requireLocalized(spacing > 0.0) { translation("error.spacing") }
    }

    private var carry = 0.0

    /** 沿 [from] → [to] 推进，返回本帧要发射的位置（0..n 个，按先后顺序）。 */
    fun reset() { carry = 0.0 }

    fun advance(from: Vec3, to: Vec3, out: MutableList<Vec3>, limit: Int = Int.MAX_VALUE) {
        advance(from.x, from.y, from.z, to.x, to.y, to.z, limit) { _, x, y, z -> out.add(Vec3(x, y, z)) }
    }

    fun advanceInto(from: DoubleArray, to: DoubleArray, out: DoubleArray, limit: Int): Int =
        advance(from[0], from[1], from[2], to[0], to[1], to[2], minOf(limit, out.size / 3)) { index, x, y, z ->
            val at = index * 3
            out[at] = x
            out[at + 1] = y
            out[at + 2] = z
        }

    private inline fun advance(
        x: Double, y: Double, z: Double, toX: Double, toY: Double, toZ: Double, limit: Int,
        point: (Int, Double, Double, Double) -> Unit,
    ): Int {
        val dx = toX - x
        val dy = toY - y
        val dz = toZ - z
        val dist = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        if (dist <= 0.0) return 0

        val total = carry + dist
        if (total < spacing) {
            carry = total
            return 0
        }
        // 本段里第一颗的位置：距段起点 (spacing - carry) 格，之后每 spacing 格一颗
        var offset = spacing - carry
        var emitted = 0
        while (offset <= dist && emitted < limit) {
            val f = offset / dist
            point(emitted, x + dx * f, y + dy * f, z + dz * f)
            emitted++
            offset += spacing
        }
        // 余下的里程留到下一帧，恒 < spacing
        carry = if (offset <= dist) total % spacing else (total - emitted * spacing).coerceIn(0.0, spacing)
        return emitted
    }
}

/**
 * 按时间发射的推进器：喂进两帧之间的毫秒数，吐出这一帧该发射几颗。
 *
 * 时间粒度跟渲染帧走而不是 tick。单帧时长超过一个间隔时补齐多颗，掉帧或卡顿时尾迹不断档。
 */
internal class TimeAdvance(private val intervalMs: Double, private val maxPerFrame: Int = 64) {

    init {
        requireLocalized(intervalMs > 0.0) { translation("error.interval_ms") }
    }

    private var carry = 0.0

    /** 推进 [deltaMs] 毫秒，返回本帧应发射的颗数；上限 [maxPerFrame]，超出部分舍弃而不记账堆积。 */
    fun advance(deltaMs: Double): Int {
        if (deltaMs <= 0.0) return 0
        carry += deltaMs
        var count = (carry / intervalMs).toInt()
        if (count <= 0) return 0
        carry -= count * intervalMs
        if (count > maxPerFrame) count = maxPerFrame
        return count
    }
}
