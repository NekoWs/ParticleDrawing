package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.RandState
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3
import kotlin.math.*

/** 一个工作分片复用一份，采样不创建临时向量。 */
internal class RegionProbe {
    val random = RandState(0)
    var distance = 0.0
    var qx = 0.0
    var qy = 0.0
    var qz = 0.0
    var nx = 0.0
    var ny = 0.0
    var nz = 0.0
    var dx = 0.0
    var dy = 0.0
    var dz = 0.0
}

internal class RegionAxes(pose: RegionPose) {
    val x: Vec3
    val y: Vec3
    val z: Vec3
    val identity = pose.yaw == 0.0 && pose.pitch == 0.0 && pose.roll == 0.0

    init {
        val a = Math.toRadians(pose.yaw % 360.0)
        val b = Math.toRadians(pose.pitch % 360.0)
        val c = Math.toRadians(pose.roll % 360.0)
        val ca = cos(a); val sa = sin(a)
        val cb = cos(b); val sb = sin(b)
        val cc = cos(c); val sc = sin(c)
        x = Vec3(ca * cc + sa * sb * sc, cb * sc, -sa * cc + ca * sb * sc)
        y = Vec3(-ca * sc + sa * sb * cc, cb * cc, sa * sc + ca * sb * cc)
        z = Vec3(sa * cb, -sb, ca * cb)
    }

    fun projectX(a: Double, b: Double, c: Double) = x.x * a + x.y * b + x.z * c
    fun projectY(a: Double, b: Double, c: Double) = y.x * a + y.y * b + y.z * c
    fun projectZ(a: Double, b: Double, c: Double) = z.x * a + z.y * b + z.z * c
    fun worldX(a: Double, b: Double, c: Double) = x.x * a + y.x * b + z.x * c
    fun worldY(a: Double, b: Double, c: Double) = x.y * a + y.y * b + z.y * c
    fun worldZ(a: Double, b: Double, c: Double) = x.z * a + y.z * b + z.z * c
    fun rotate(v: Vec3) = Vec3(worldX(v.x, v.y, v.z), worldY(v.x, v.y, v.z), worldZ(v.x, v.y, v.z))
    fun extent(v: Vec3) = Vec3(
        abs(x.x) * v.x + abs(y.x) * v.y + abs(z.x) * v.z,
        abs(x.y) * v.x + abs(y.y) * v.y + abs(z.y) * v.z,
        abs(x.z) * v.x + abs(y.z) * v.y + abs(z.z) * v.z,
    )
}

/** 平头柱排除末面，胶囊的最近点在闭段内。方向、法线和距离分别变换。 */
internal class RegionGeometry(val shape: ParticleRegion, val pose: RegionPose) {
    val axes = RegionAxes(pose)
    val center: Vec3
    val extent: Vec3
    val bounds: RegionBounds
    val edge = shape.edge
    private val scale: Vec3
    private val identity: Boolean
    private val axis: Vec3
    val direction: Vec3
    private val length: Double
    private val square = edge * edge
    private val cylinder = shape is ParticleRegion.Cylinder
    private val segment = cylinder || shape is ParticleRegion.Capsule
    private val box = shape is ParticleRegion.Box

    init {
        val origin = when (shape) {
            is ParticleRegion.Sphere -> shape.center
            is ParticleRegion.Ellipsoid -> shape.center
            is ParticleRegion.Box -> shape.min.add(shape.max).scale(0.5)
            is ParticleRegion.Cylinder -> shape.start
            is ParticleRegion.Capsule -> shape.start
        }
        val line = when (shape) {
            is ParticleRegion.Cylinder -> shape.end.subtract(origin)
            is ParticleRegion.Capsule -> shape.end.subtract(origin)
            else -> Vec3.ZERO
        }
        scale = when (shape) {
            is ParticleRegion.Ellipsoid -> pose.scale.multiply(shape.radii)
            is ParticleRegion.Box -> pose.scale.multiply(shape.max.subtract(shape.min).scale(0.5))
            else -> pose.scale
        }
        identity = axes.identity && scale.x == 1.0 && scale.y == 1.0 && scale.z == 1.0
        center = if (pose == RegionPose.IDENTITY) origin else pose.origin.add(axes.rotate(origin.multiply(pose.scale)))
        length = line.length()
        axis = if (length > 0.0) line.scale(1.0 / length) else Vec3.ZERO
        val span = axes.rotate(line.multiply(scale))
        direction = if (identity) axis else if (span.length() > 0) span.scale(1.0 / span.length()) else Vec3.ZERO
        extent = scale.scale(edge)
        val worldExtent = axes.extent(extent)
        bounds = RegionBounds(
            center.add(min(0.0, span.x), min(0.0, span.y), min(0.0, span.z)).subtract(worldExtent),
            center.add(max(0.0, span.x), max(0.0, span.y), max(0.0, span.z)).add(worldExtent),
        )
    }

    // 局部平头柱的初筛必须保持轴向投影的减法次序，直接和 start ± radius 比较会丢掉极端边界。
    fun mayHitX(x: Double) = if (cylinder && identity) mayHit(x - center.x, axis.x)
        else x >= bounds.min.x && x <= bounds.max.x
    fun mayHitY(y: Double) = if (cylinder && identity) mayHit(y - center.y, axis.y)
        else y >= bounds.min.y && y <= bounds.max.y
    fun mayHitZ(z: Double) = if (cylinder && identity) mayHit(z - center.z, axis.z)
        else z >= bounds.min.z && z <= bounds.max.z

    private fun mayHit(delta: Double, direction: Double): Boolean {
        val span = direction * length
        return !(delta - maxOf(0.0, span) > edge || delta - minOf(0.0, span) < -edge)
    }

    val empty get() = cylinder && length == 0.0
    val unscaledSegment get() = segment && identity

    /** 公用的有限轴投影。仅在精确命中后才读粒子或拆分网格成员。 */
    inline fun segmentAt(
        dx: Double, dy: Double, dz: Double,
        accept: (qx: Double, qy: Double, qz: Double, distance: Double) -> Unit,
    ): Boolean {
        val s = dx * axis.x + dy * axis.y + dz * axis.z
        if (cylinder && (length == 0.0 || s < 0.0 || s >= length)) return false
        val along = if (cylinder) s else s.coerceIn(0.0, length)
        val qx = dx - axis.x * along
        val qy = dy - axis.y * along
        val qz = dz - axis.z * along
        val distance2 = qx * qx + qy * qy + qz * qz
        if (!(distance2 < square)) return false
        accept(qx, qy, qz, sqrt(distance2))
        return true
    }

    fun sample(x: Double, y: Double, z: Double, p: RegionProbe): Boolean {
        val a = x - center.x
        val b = y - center.y
        val c = z - center.z
        val dx = if (identity) a else axes.projectX(a, b, c) / scale.x
        val dy = if (identity) b else axes.projectY(a, b, c) / scale.y
        val dz = if (identity) c else axes.projectZ(a, b, c) / scale.z
        if (segment) return segmentAt(dx, dy, dz) { qx, qy, qz, distance ->
            p.distance = distance
            writeOffsets(qx, qy, qz, p)
        }
        if (box) {
            p.distance = maxOf(abs(dx), abs(dy), abs(dz))
            if (!(p.distance < 1.0)) return false
        } else {
            val distance2 = dx * dx + dy * dy + dz * dz
            if (distance2 < java.lang.Double.MIN_NORMAL && (square == 0.0 || dx != 0.0 || dy != 0.0 || dz != 0.0)) {
                // 极小半径或接近中心的偏移可能在平方时下溢。
                p.distance = hypot(hypot(dx, dy), dz)
                if (!(p.distance < edge)) return false
            } else {
                if (!(distance2 < square)) return false
                p.distance = sqrt(distance2)
            }
        }
        writeOffsets(dx, dy, dz, p)
        return true
    }

    private fun writeOffsets(dx: Double, dy: Double, dz: Double, p: RegionProbe) {
        if (identity) {
            p.qx = dx; p.qy = dy; p.qz = dz
        } else {
            val u = dx * scale.x; val v = dy * scale.y; val w = dz * scale.z
            p.qx = axes.worldX(u, v, w)
            p.qy = axes.worldY(u, v, w)
            p.qz = axes.worldZ(u, v, w)
        }
        p.nx = dx; p.ny = dy; p.nz = dz
    }

    fun normal(p: RegionProbe, index: Long) {
        var a = p.nx; var b = p.ny; var c = p.nz
        if (p.distance == 0.0) {
            // 轴心没有唯一法线。用稳定发射序号选方向，删减或换分片不会改变它。
            val sign = if (index and 1L == 0L) 1.0 else -1.0
            if (segment && length > 0.0) {
                if (abs(axis.x) < 0.8) { b = -axis.z * sign; c = axis.y * sign }
                else { a = axis.z * sign; c = -axis.x * sign }
            } else when ((index ushr 1) % 3L) {
                0L -> a = sign
                1L -> b = sign
                else -> c = sign
            }
        } else if (box) {
            if (abs(a) == p.distance) { b = 0.0; c = 0.0 }
            else if (abs(b) == p.distance) { a = 0.0; c = 0.0 }
            else { a = 0.0; b = 0.0 }
        }
        if (box) {
            // 盒面法线与当地坐标轴平行，方向不随面宽变化。
            a = sign(a); b = sign(b); c = sign(c)
        } else {
            if (p.distance > 0.0 && p.distance < sqrt(java.lang.Double.MIN_NORMAL) * maxOf(scale.x,scale.y,scale.z)) {
                a /= p.distance; b /= p.distance; c /= p.distance
            }
            a /= scale.x; b /= scale.y; c /= scale.z
        }
        val n = 1.0 / sqrt(a * a + b * b + c * c)
        p.nx = axes.worldX(a, b, c) * n
        p.ny = axes.worldY(a, b, c) * n
        p.nz = axes.worldZ(a, b, c) * n
    }

    fun weight(w: RegionWeight, p: RegionProbe, index: Long): Double {
        val result = w.at(p.distance, edge)
        if (w.jitter == 0.0) return result
        p.random.a = (index + w.seed).toInt()
        return result * (1.0 - w.jitter * p.random.next())
    }

    fun evaluate(
        vector: RegionVector, p: RegionProbe, index: Long, weight: Double, age: Double = 0.0,
        travel: Vec3 = Vec3.ZERO, velocity: Vec3 = Vec3.ZERO,
    ) {
        var x = 0.0; var y = 0.0; var z = 0.0
        var unit = false
        for (i in vector.terms.indices) {
            val t = vector.terms[i]
            val k = t.amount + (t.end - t.amount) * age
            val f = t.vary(k, index, p.random) * weight
            when (t.kind) {
                RegionVector.Kind.NORMAL -> {
                    if (!unit) { normal(p, index); unit = true }
                    x += p.nx * f; y += p.ny * f; z += p.nz * f
                }
                RegionVector.Kind.OFFSET -> {
                    if (travel === Vec3.ZERO) {
                        x += p.qx * f; y += p.qy * f; z += p.qz * f
                    } else {
                        val d = travel.x * p.qx + travel.y * p.qy + travel.z * p.qz
                        x += (p.qx - d * travel.x) * f
                        y += (p.qy - d * travel.y) * f
                        z += (p.qz - d * travel.z) * f
                    }
                }
                else -> {
                    val dir = when (t.kind) {
                        RegionVector.Kind.AXIS -> direction
                        RegionVector.Kind.TRAVEL -> travel
                        RegionVector.Kind.VELOCITY -> velocity
                        else -> t.vector
                    }
                    x += dir.x * f; y += dir.y * f; z += dir.z * f
                }
            }
        }
        p.dx = x; p.dy = y; p.dz = z
    }
}

internal fun RegionVector.Term.vary(value: Double, index: Long, random: RandState): Double {
    if (jitter == 0.0) return value
    random.a = (index + seed).toInt()
    return value + jitter * random.next()
}
