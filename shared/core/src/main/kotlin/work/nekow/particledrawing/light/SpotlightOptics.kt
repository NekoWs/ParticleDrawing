package work.nekow.particledrawing.light

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import work.nekow.particledrawing.math.Vec3

/** 光锥内的单次散射近似。沿视线解析求长度，不沿像素步进，也不再查世界。 */
internal object SpotlightOptics {
    /**
     * p = dir * distance 在光锥内，eye 是相对灯头的相机位置，dir 和 axis 为单位向量。
     * 视线 p + t v 与有限光锥相交。只取含 p 的区间，且不积分到相机后。
     * 用该方向缓存的首次遮挡距离作为局部球面截断，真实的前景遮挡仍由深度测试裁剪。
     */
    fun pathLength(axis: Vec3, cosSquared: Double, eye: Vec3, dir: Vec3, distance: Double, limit: Double): Double {
        val x = eye.x - dir.x * distance
        val y = eye.y - dir.y * distance
        val z = eye.z - dir.z * distance
        val eyeDistance = sqrt(x * x + y * y + z * z)
        if (eyeDistance < 1e-8 || limit <= 0.0) return 0.0
        val mu = (x * axis.x + y * axis.y + z * axis.z) / eyeDistance
        val pv = distance * (x * dir.x + y * dir.y + z * dir.z) / eyeDistance
        val axial = distance * axis.dot(dir)
        val half = sqrt(max(0.0, pv * pv + limit * limit - distance * distance))
        var front = min(eyeDistance, half - pv)
        var back = half + pv
        // 限于正向锥，防止沿轴观察时跨过灯头进入反向锥。
        if (mu > 0.0) back = min(back, axial / mu)
        if (mu < 0.0) front = min(front, -axial / mu)

        // cos²θ |p+t v|² - (axis·(p+t v))² <= 0，即 a t² + 2 b t + c <= 0。
        val a = cosSquared - mu * mu
        val b = cosSquared * pv - axial * mu
        val c = min(0.0, cosSquared * distance * distance - axial * axial)
        val discriminant = b * b - a * c
        // 切线只接触锥面上的一个点。a <= 0 时可能沿母线或穿过锥顶，仍用正向锥截断。
        if (a > 0.0 && discriminant == 0.0) return 0.0
        if (discriminant > 0.0) {
            val root = sqrt(discriminant)
            front = min(front, exit(a, b, c, root))
            back = min(back, exit(a, -b, c, root))
        }
        return max(0.0, front + back)
    }

    // 接近平行时有一根趋于无穷。按符号有理化，避免相近浮点数相减。
    private fun exit(a: Double, b: Double, c: Double, root: Double): Double = when {
        b >= 0.0 -> -c / (root + b)
        a > 0.0 -> (root - b) / a
        else -> Double.POSITIVE_INFINITY
    }
}
