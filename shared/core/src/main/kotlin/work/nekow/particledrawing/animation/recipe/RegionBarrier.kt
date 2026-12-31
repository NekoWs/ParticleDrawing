package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.api.ParticleRegion
import work.nekow.particledrawing.api.RegionAction
import work.nekow.particledrawing.api.RegionBounds
import work.nekow.particledrawing.math.Vec3
import kotlin.math.*

/** 一个分片的两端位置和速度，均在作用域的坐标系中。 */
internal class RegionContact {
    var ax = 0.0; var ay = 0.0; var az = 0.0
    var bx = 0.0; var by = 0.0; var bz = 0.0
    var vx = 0.0; var vy = 0.0; var vz = 0.0
    var shifted = false

    fun reset(x: Double, y: Double, z: Double, u: Double, v: Double, w: Double, i: Double, j: Double, k: Double) {
        ax = x; ay = y; az = z
        bx = u; by = v; bz = w
        vx = i; vy = j; vz = k
        shifted = false
    }
}

/**
 * 固定朝向时在盒/椭球自身的正交基中扫相对线段。尺寸变化取两帧外包尺寸。
 * 旋转期间用绕姿态原点的包围球，避免只检查首尾朝向漏掉旋转中途的角。
 */
internal class RegionBarrier(before: RegionGeometry, now: RegionGeometry, private val action: RegionAction.KeepOutside) {
    private val axes = now.axes
    private val rotates = before.pose.yaw != now.pose.yaw || before.pose.pitch != now.pose.pitch ||
        before.pose.roll != now.pose.roll
    private val box = !rotates && now.shape is ParticleRegion.Box
    private val start = if (rotates) before.pose.origin else before.center
    private val end = if (rotates) now.pose.origin else now.center
    private val delta = end.subtract(start)
    private val extent: Vec3
    private val maximum: Double
    val bounds: RegionBounds

    init {
        require(now.shape is ParticleRegion.Sphere || now.shape is ParticleRegion.Ellipsoid || now.shape is ParticleRegion.Box)
        extent = if (rotates) {
            val radius = max(before.center.distanceTo(start), now.center.distanceTo(end)) +
                max(before.extent.length(), now.extent.length())
            Vec3(radius, radius, radius)
        } else Vec3(max(before.extent.x, now.extent.x), max(before.extent.y, now.extent.y), max(before.extent.z, now.extent.z))
        maximum = maxOf(extent.x, extent.y, extent.z)
        val size = axes.extent(extent).add(action.gap, action.gap, action.gap)
        bounds = RegionBounds(
            Vec3(min(start.x,end.x), min(start.y,end.y), min(start.z,end.z)).subtract(size),
            Vec3(max(start.x,end.x), max(start.y,end.y), max(start.z,end.z)).add(size),
        )
    }

    fun solve(c: RegionContact, index: Long, radius: Double, checkOnly: Boolean = false): Boolean {
        val pad = if (action.includeVisualExtent) radius else 0.0
        if (!bounds.intersects(c.ax, c.ay, c.az, c.bx, c.by, c.bz, pad)) return false
        val clearance = action.gap + pad
        val a = c.ax - start.x; val b = c.ay - start.y; val d = c.az - start.z
        val e = c.bx - end.x; val f = c.by - end.y; val g = c.bz - end.z
        val x = axes.projectX(a,b,d); val y = axes.projectY(a,b,d); val z = axes.projectZ(a,b,d)
        val u = axes.projectX(e,f,g); val v = axes.projectY(e,f,g); val w = axes.projectZ(e,f,g)
        // 用椭球支撑函数的平方上界包住「椭球 + 片元外接球」。最长轴只增长 clearance，
        // 细长区域不会因为最短轴很小而把粒子沿长轴推到很远。等轴时就是精确球半径。
        val factor = if (box || clearance == 0.0) 0.0 else 1.0 + clearance / maximum
        val shell = clearance * (clearance + maximum)
        val sx = if (factor == 0.0) extent.x + clearance else sqrt(extent.x * extent.x * factor + shell)
        val sy = if (factor == 0.0) extent.y + clearance else sqrt(extent.y * extent.y * factor + shell)
        val sz = if (factor == 0.0) extent.z + clearance else sqrt(extent.z * extent.z * factor + shell)
        var nx = 0.0; var ny = 0.0; var nz = 0.0
        var plane: Double
        if (box) {
            if (abs(x) < sx && abs(y) < sy && abs(z) < sz) {
                val gx = sx - abs(x); val gy = sy - abs(y); val gz = sz - abs(z)
                when {
                    gx <= gy && gx <= gz -> nx = signOf(x, index)
                    gy <= gz -> ny = signOf(y, index)
                    else -> nz = signOf(z, index)
                }
            } else {
                // 三个轴的入射/离开区间必须相交。入射最晚的面把整条弦隔在外面。
                var entry = Double.NEGATIVE_INFINITY
                var leave = 1.0
                for (axis in 0..2) {
                    val from = when (axis) { 0 -> x; 1 -> y; else -> z }
                    val to = when (axis) { 0 -> u; 1 -> v; else -> w }
                    val half = when (axis) { 0 -> sx; 1 -> sy; else -> sz }
                    val step = to - from
                    if (step == 0.0) {
                        if (abs(from) >= half) return false
                        continue
                    }
                    val face = if (step > 0.0) -1.0 else 1.0
                    val enter = (face * half - from) / step
                    if (enter > entry) {
                        entry = enter
                        nx = if (axis == 0) face else 0.0
                        ny = if (axis == 1) face else 0.0
                        nz = if (axis == 2) face else 0.0
                    }
                    leave = min(leave, (-face * half - from) / step)
                    if (entry > leave || leave <= 0.0) return false
                }
                if (entry < 0.0 || entry > 1.0) return false
            }
            plane = abs(nx) * sx + abs(ny) * sy + abs(nz) * sz
        } else {
            val tx = x / sx; val ty = y / sy; val tz = z / sz
            val ax = u / sx - tx; val ay = v / sy - ty; val az = w / sz - tz
            val aa = ax * ax + ay * ay + az * az
            val ab = tx * ax + ty * ay + tz * az
            val start2 = tx * tx + ty * ty + tz * tz
            val t = if (aa > 0.0) (-ab / aa).coerceIn(0.0, 1.0) else 0.0
            val px = tx + t * ax; val py = ty + t * ay; val pz = tz + t * az
            if (px * px + py * py + pz * pz >= 1.0) return false
            // 在单位球求第一次接触，再用逆转置把切平面法向变回正交坐标。
            if (start2 < 1e-24) {
                nx = signOf(0.0, index)
                plane = sx
            } else {
                val entry = if (start2 <= 1.0) 0.0 else
                    (start2 - 1.0) / (-ab + sqrt(max(0.0, ab * ab - aa * (start2 - 1.0))))
                nx = (tx + ax * entry) / sx
                ny = (ty + ay * entry) / sy
                nz = (tz + az * entry) / sz
                val len = sqrt(nx * nx + ny * ny + nz * nz)
                nx /= len; ny /= len; nz /= len
                plane = sqrt(sx * sx * nx * nx + sy * sy * ny * ny + sz * sz * nz * nz)
            }
        }
        if (checkOnly) return true
        val normalX = axes.worldX(nx, ny, nz)
        val normalY = axes.worldY(nx, ny, nz)
        val normalZ = axes.worldZ(nx, ny, nz)
        val p = plane + 1e-6
        val back = p - (nx * x + ny * y + nz * z)
        if (back > 0) {
            c.ax += back * normalX; c.ay += back * normalY; c.az += back * normalZ
            c.shifted = true
        }
        val push = p - (nx * u + ny * v + nz * w)
        if (push > 0) { c.bx += push * normalX; c.by += push * normalY; c.bz += push * normalZ }
        val approach = (c.vx - delta.x) * normalX + (c.vy - delta.y) * normalY + (c.vz - delta.z) * normalZ
        if (approach < 0) {
            c.vx -= approach * normalX; c.vy -= approach * normalY; c.vz -= approach * normalZ
        }
        return true
    }

    private fun signOf(v: Double, i: Long) = if (v < 0 || v == 0.0 && i and 1L != 0L) -1.0 else 1.0
}

internal fun RegionBounds.intersects(
    x: Double, y: Double, z: Double, u: Double, v: Double, w: Double, pad: Double,
): Boolean = maxOf(x, u) + pad >= min.x && minOf(x, u) - pad <= max.x &&
    maxOf(z, w) + pad >= min.z && minOf(z, w) - pad <= max.z &&
    maxOf(y, v) + pad >= min.y && minOf(y, v) - pad <= max.y
