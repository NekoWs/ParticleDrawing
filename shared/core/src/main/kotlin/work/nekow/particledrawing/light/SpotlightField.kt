package work.nekow.particledrawing.light

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.WorldBounds
import kotlin.math.*

/** 灯光局部空间的遮挡距离和受光面。转动相机或调色、调亮度时复用。 */
internal class SpotlightField(
    shape: LightShape,
    val range: Double,
    val resolution: Int,
    origin: Vec3,
    index: LightOcclusion?,
    val surfaces: Boolean,
    val emitterRadius: Double = 0.0,
    traceDistance: (Vec3) -> Double,
) {
    class Sample(val dir: Vec3, val length: Double, val density: Double)
    class Patch(val stride: Int, val positions: Array<Vec3>, val brightness: DoubleArray)
    private data class Face(val box: WorldBounds, val normal: Vec3)

    val axis = LightMath.directionOf(shape.yawDeg, shape.pitchDeg)
    val right = LightMath.directionOf(shape.yawDeg - 90.0, 0.0)
    val up = axis.cross(right)
    val patches = ArrayList<Patch>()
    private val slope = tan(Math.toRadians(min(MAX_ANGLE, shape.outerDeg)))
    val sinHalfAngle = slope / sqrt(1.0 + slope * slope)
    val cosSquared = 1.0 / (1.0 + slope * slope)
    private val stride = 2 * resolution + 1
    private val depths = DoubleArray(stride * stride) { range }
    private val light = LightEmission(0.0, 0.0, 0.0, 1.0, range, axis.x, axis.y, axis.z,
        shape.innerCos(), shape.outerCos(), shape.falloff, shape.edge)

    init {
        // 仅没有阴影快照时走原版碰撞检测。索引中的空射线无需再查世界。
        val faces = linkedSetOf<Face>()
        for (y in -resolution..resolution) for (x in -resolution..resolution) {
            if (x * x + y * y > resolution * resolution) continue
            val dir = direction(x.toDouble() / resolution, y.toDouble() / resolution)
            val i = (y + resolution) * stride + x + resolution
            if (index == null) {
                depths[i] = traceDistance(dir)
                continue
            }
            val hit = index.firstHit(origin, dir, range) ?: continue
            depths[i] = hit.distance
            if (surfaces) rememberFace(faces, origin, dir, hit)
        }

        // 按命中的面去重后分别铺网，避免把墙、台阶和地板连成悬空三角形。
        if (index != null && faces.isNotEmpty()) {
            val emitter = emitterSamples(origin, index)
            if (emitter.isNotEmpty()) discoverPenumbra(faces, origin, emitter, index)
            for (face in faces) addFace(face, origin, index, faces.size, emitter)
        }
    }

    private fun rememberFace(faces: MutableSet<Face>, start: Vec3, dir: Vec3, hit: LightOcclusion.Hit) {
        if (hit.distance <= BIAS) return
        val n = entryNormal(start.add(dir.scale(hit.distance)), dir, hit.box)
        if (n != Vec3.ZERO) faces.add(Face(hit.box, n))
    }

    // 灯心看不到的墙面可能仍能看到灯盘边缘。只在深度突变的近侧从相应边缘补一条射线，
    // 向远侧深度会聚。补出的面仍要逐点做遮挡测试，不改变空气光束的中心深度。
    private fun discoverPenumbra(faces: MutableSet<Face>, origin: Vec3, emitter: List<Vec3>, index: LightOcclusion) {
        val offsets = intArrayOf(1, stride, -1, -stride)
        for (y in 1 until stride - 1) for (x in 1 until stride - 1) {
            val i = y * stride + x
            val near = depths[i]
            if (near >= range) continue
            for (edge in offsets.indices) {
                val far = depths[i + offsets[edge]]
                if (far >= range || far - near < max(0.25, 1.5 * near * slope / resolution)) continue
                val start = emitter[edge]
                val axisRay = direction((x - resolution).toDouble() / resolution, (y - resolution).toDouble() / resolution)
                val dir = origin.subtract(start).add(axisRay.scale(far)).normalize()
                val hit = index.firstHit(start, dir, range) ?: continue
                rememberFace(faces, start, dir, hit)
            }
        }
    }

    private fun direction(x: Double, y: Double) =
        axis.add(right.scale(slope * x)).add(up.scale(slope * y)).normalize()

    // 只插值缓存中的距离。观察方向影响切片位置，不参与碰撞检测。
    fun sample(x: Double, y: Double): Sample {
        val u = (x + 1.0).coerceIn(0.0, 2.0) * resolution
        val v = (y + 1.0).coerceIn(0.0, 2.0) * resolution
        val ix = min(u.toInt(), stride - 2)
        val iy = min(v.toInt(), stride - 2)
        val i = iy * stride + ix
        val a = depths[i] + (depths[i + 1] - depths[i]) * (u - ix)
        val b = depths[i + stride] + (depths[i + stride + 1] - depths[i + stride]) * (u - ix)
        val density = max(0.0, 1.0 - x * x - y * y)
        val dir = direction(x, y)
        val cone = LightMath.coneFactor(light, dir.x, dir.y, dir.z)
        return Sample(dir, a + (b - a) * (v - iy), density * density * (0.35 + 0.65 * cone))
    }

    // 固定在灯头局部坐标，转动镜头不重新抽样。被墙截断的灯头不能从墙后漏光。
    private fun emitterSamples(origin: Vec3, index: LightOcclusion): List<Vec3> {
        if (emitterRadius == 0.0) return emptyList()
        return List(8) { i ->
            val theta = (i % 4) * PI / 2.0 + if (i < 4) 0.0 else PI / 4.0
            val radius = emitterRadius * if (i < 4) 0.78 else 0.55
            val q = origin.add(right.scale(radius * cos(theta))).add(up.scale(radius * sin(theta)))
            if (index.blocks(origin, q.x, q.y, q.z)) origin else q
        }
    }

    private fun visibility(index: LightOcclusion, origin: Vec3, emitter: List<Vec3>, p: Vec3): Double {
        val x = origin.x + p.x
        val y = origin.y + p.y
        val z = origin.z + p.z
        var visible = if (index.blocks(origin, x, y, z)) 0 else 1
        if (emitter.isEmpty()) return visible.toDouble()
        // 从接收点看，遮挡物离它越远，灯盘上不同位置的射线就分离得越开。
        for (i in 0..3) if (!index.blocks(emitter[i], x, y, z)) visible++
        if (visible == 0 || visible == 5) return visible / 5.0
        for (i in 4..7) if (!index.blocks(emitter[i], x, y, z)) visible++
        return visible / 9.0
    }

    private fun addFace(face: Face, origin: Vec3, index: LightOcclusion, faceCount: Int, emitter: List<Vec3>) {
        val n = face.normal
        val b = face.box
        val extent = b.high.subtract(b.low)
        val center = b.low.lerp(b.high, 0.5).subtract(origin).add(n.multiply(extent).scale(0.5))
        val u = if (n.x == 0.0) X else Y
        val v = n.cross(u)
        val halfU = abs(u.dot(extent)) * 0.5
        val halfV = abs(v.dot(extent)) * 0.5
        var left = -halfU
        var right = halfU
        var bottom = -halfV
        var top = halfV

        // 窄光斑可能整个落在一个网格内。用锥体与平面的交线范围裁剪采样区。
        val facing = -n.dot(axis)
        val near = facing - slope * sqrt(max(0.0, 1.0 - facing * facing))
        if (near > 1e-6) {
            val t = -n.dot(center) / facing
            val offset = axis.scale(t).subtract(center)
            val radius = t * slope / near
            left = max(left, offset.dot(u) - radius)
            right = min(right, offset.dot(u) + radius)
            bottom = max(bottom, offset.dot(v) - radius)
            top = min(top, offset.dot(v) + radius)
            if (left >= right || bottom >= top) return
        }

        // 按受光面积分配细分，小光斑保留更多细节，宽光束限制总面数。
        val count = when {
            faceCount <= 6 -> 8
            faceCount <= 36 -> 4
            faceCount <= 192 -> 2
            else -> 1
        }
        // 给硬边约一个采样间距的过滤带；已有的宽软边保持原曲线。
        val filter = 0.62 * max(right - left, top - bottom) / count
        val row = count + 1
        val blockers = index.forFace(origin, emitterRadius, b, n)
        val levels = DoubleArray(row * row)
        val points = Array(levels.size) { i ->
            val x = left + (right - left) * (i % row) / count
            val y = bottom + (top - bottom) * (i / row) / count
            val p = center.add(u.scale(x)).add(v.scale(y))
            val d = p.length()
            val strength = LightMath.attenuation(d, range, light.falloff) *
                LightMath.coneFactorOf(p.x, p.y, p.z, axis.x, axis.y, axis.z,
                    light.innerCos, light.outerCos, light.edge, filter)
            if (strength > 0.0 && d > BIAS) {
                // 在棱边稍微向面内取样，让相邻台阶各自判断遮挡。
                val visible = if (blockers != null) visibility(blockers, origin, emitter, p.lerp(center, 0.0001)) else 1.0
                levels[i] = strength * max(0.0, -n.dot(p) / d) * visible
            }
            p.add(n.scale(BIAS))
        }
        if (levels.any { it > 0.002 }) patches += Patch(row, points, levels)
    }

    companion object {
        const val MAX_ANGLE = 60.0
        private const val BIAS = 0.003
        private val X = Vec3(1.0, 0.0, 0.0)
        private val Y = Vec3(0.0, 1.0, 0.0)
        private val Z = Vec3(0.0, 0.0, 1.0)

        private fun entryNormal(p: Vec3, dir: Vec3, b: WorldBounds): Vec3 = when {
            dir.x > 0 && abs(p.x - b.low.x) < 1e-5 -> X.scale(-1.0)
            dir.x < 0 && abs(p.x - b.high.x) < 1e-5 -> X
            dir.y > 0 && abs(p.y - b.low.y) < 1e-5 -> Y.scale(-1.0)
            dir.y < 0 && abs(p.y - b.high.y) < 1e-5 -> Y
            dir.z > 0 && abs(p.z - b.low.z) < 1e-5 -> Z.scale(-1.0)
            dir.z < 0 && abs(p.z - b.high.z) < 1e-5 -> Z
            else -> Vec3.ZERO
        }
    }
}
