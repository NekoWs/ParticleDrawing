package work.nekow.particledrawing.animation.emitter

import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 逐颗抖动的确定性哈希：偏移只由发射器 id 的种子与第几颗决定。
 *
 * 不依赖调用顺序，同一声明在任何客户端上第 N 颗的偏移都相同，重连或重挂后也不变。
 */
internal object EmitterSampling {

    /** 发射器 id → 稳定的种子。 */
    fun seedOf(id: UUID): Long = id.mostSignificantBits xor id.leastSignificantBits

    /** 第 [index] 颗、第 [salt] 个随机数（[0,1)）。 */
    fun unit(seed: Long, index: Long, salt: Long): Double {
        val h = mix(seed xor mix(index * -0x61C8864680B583EBL + salt))
        return ((h ushr 11).toDouble() / (1L shl 53).toDouble()).coerceIn(0.0, 1.0)
    }

    /**
     * 第 [index] 颗粒子的位置偏移：沿运动方向前移 [along] 格，
     * 再在垂直于运动方向的圆盘里抖动，半径不超过 [jitter] 格。
     */
    fun offset(seed: Long, index: Long, direction: Vec3, jitter: Double, along: Double): Vec3 {
        val out = DoubleArray(3)
        offsetInto(seed, index, direction.x, direction.y, direction.z, jitter, along, out)
        return Vec3(out[0], out[1], out[2])
    }

    fun offsetInto(seed: Long, index: Long, x: Double, y: Double, z: Double, jitter: Double, along: Double, out: DoubleArray) {
        val lengthSq = x * x + y * y + z * z
        val length = sqrt(lengthSq)
        val useForward = lengthSq < 1e-12
        val dx = if (useForward) 0.0 else x / length
        val dy = if (useForward) 0.0 else y / length
        val dz = if (useForward) 1.0 else z / length
        var ox = dx * along
        var oy = dy * along
        var oz = dz * along
        if (jitter > 0.0) {
            val basisLength = sqrt(dx * dx + dy * dy + dz * dz)
            val bx = if (basisLength < 1e-4) 0.0 else dx / basisLength
            val by = if (basisLength < 1e-4) 0.0 else dy / basisLength
            val bz = if (basisLength < 1e-4) 1.0 else dz / basisLength
            val hx = if (abs(by) < 0.9) 0.0 else 1.0
            val hy = 1.0 - hx
            val crossX = by * 0.0 - bz * hy
            val crossY = bz * hx - bx * 0.0
            val crossZ = bx * hy - by * hx
            val uLength = sqrt(crossX * crossX + crossY * crossY + crossZ * crossZ)
            val ux = if (uLength < 1e-4) 0.0 else crossX / uLength
            val uy = if (uLength < 1e-4) 0.0 else crossY / uLength
            val uz = if (uLength < 1e-4) 0.0 else crossZ / uLength
            // sqrt 让点在圆盘内均匀，不做这一步会全挤在圆心附近
            val radius = jitter * sqrt(unit(seed, index, 1L))
            val angle = 2.0 * PI * unit(seed, index, 2L)
            val alongU = radius * cos(angle)
            val alongV = radius * sin(angle)
            ox = (ox + ux * alongU) + (by * uz - bz * uy) * alongV
            oy = (oy + uy * alongU) + (bz * ux - bx * uz) * alongV
            oz = (oz + uz * alongU) + (bx * uy - by * ux) * alongV
        }
        out[0] = ox; out[1] = oy; out[2] = oz
    }

    /** 单位方向；零向量时给 +Z，抖动平面保持稳定。 */
    fun unitDirection(direction: Vec3): Vec3 {
        val lengthSq = direction.lengthSqr()
        if (lengthSq < 1e-12) return Vec3(0.0, 0.0, 1.0)
        val length = sqrt(lengthSq)
        return Vec3(direction.x / length, direction.y / length, direction.z / length)
    }

    /** 与 [direction] 垂直的一组正交基 (u, v)。 */
    fun perpendicularBasis(direction: Vec3): Pair<Vec3, Vec3> {
        val d = unitDirection(direction)
        val helper = if (abs(d.y) < 0.9) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0)
        val u = d.cross(helper).normalize()
        return u to d.cross(u)
    }

    /** splitmix64：把种子与序号摊开，避免相邻序号得到相似的随机数。 */
    private fun mix(z0: Long): Long {
        var z = z0
        z = (z xor (z ushr 30)) * -0x40A7B892E31B1A47L
        z = (z xor (z ushr 27)) * -0x6B2FB644ECCEEE15L
        return z xor (z ushr 31)
    }
}
