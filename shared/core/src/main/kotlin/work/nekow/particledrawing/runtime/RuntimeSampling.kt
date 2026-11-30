package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.animation.script.mulberry32
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleMeshUv
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 采样元数据（CP-17）。
 *
 * 样本身份由 `(member, localIndex)` 派生；本能力只提供几何元数据，
 * 不创建/删除成员，也不决定采样数量（CP-18）。
 */
data class SampleMetadata(
    val localIndex: Int = -1,
    val normal: Vec3? = null,
    /** 面编号：方块六面或网格三角面。 */
    val face: Int = -1,
    /** 1 = 边，2 = 角，可叠加。 */
    val boundary: Int = 0,
    /** 采样元面积；点/线为 0。 */
    val area: Double = 0.0,
    val uv: ParticleMeshUv? = null,
    val member: Int = -1,
) {
    val onEdge: Boolean get() = boundary and SampleBoundaries.EDGE != 0
    val onCorner: Boolean get() = boundary and SampleBoundaries.CORNER != 0

    /** 转成配方样本；公式通过 `sample_*` 输入读取这些字段。 */
    fun toSeed(position: Vec3, color: Color = Color.WHITE, u: Double = 0.0): ParticleSeed =
        ParticleSeed(position, color, u, normal, uv, localIndex, face, boundary, area, member)

    companion object {
        @JvmStatic
        fun boundary(edge: Boolean, corner: Boolean): Int =
            (if (edge) SampleBoundaries.EDGE else 0) or (if (corner) SampleBoundaries.CORNER else 0)
    }
}

/** 边界标记位；0 表示内部样本。 */
object SampleBoundaries {
    const val NONE = 0
    const val EDGE = 1
    const val CORNER = 2
}

/** 采样器输出的一颗样本：位置 + 颜色 + 元数据。 */
data class SamplePoint(
    val position: Vec3,
    val color: Color = Color.WHITE,
    val u: Double = 0.0,
    val metadata: SampleMetadata = SampleMetadata(),
) {
    fun toSeed(member: Int = metadata.member): ParticleSeed =
        metadata.copy(member = member).toSeed(position, color, u)
}

/** 三者共用的三角形（覆盖采样用，几何无关）。 */
data class CoverageTriangle(val a: Vec3, val b: Vec3, val c: Vec3, val normal: Vec3? = null)

/** 覆盖采样的目标形状；全部是纯几何，不绑定方块。 */
sealed interface CoverageShape {
    data class Line(val from: Vec3, val to: Vec3) : CoverageShape

    data class Disc(val center: Vec3, val normal: Vec3, val radius: Double) : CoverageShape

    data class Sphere(val center: Vec3, val radius: Double, val surface: Boolean = true) : CoverageShape

    data class BoxSurface(val low: Vec3, val high: Vec3) : CoverageShape

    data class Mesh(val triangles: List<CoverageTriangle>) : CoverageShape
}

/** 边界策略：include 保留边界样本，exclude 避免边界重复，none 不处理。 */
enum class CoverageBoundary {
    NONE,
    INCLUDE,
    EXCLUDE,
    ;

    companion object {
        @JvmStatic
        fun parse(value: String): CoverageBoundary? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

/**
 * 覆盖采样请求。
 *
 * [footprint] 是单颗粒子的世界尺寸（直径），[maxGap] 是允许的最大间隙；
 * 实际间距取两者较小者，返回的 `actualGap` 不会大于 [maxGap]（未截断时）。
 */
data class CoverageRequest(
    val shape: CoverageShape,
    val footprint: Double,
    val maxGap: Double? = null,
    val boundary: CoverageBoundary = CoverageBoundary.NONE,
    val seed: Int = 0,
    val limit: Int = 8192,
) {
    init {
        require(footprint > 0.0) { "footprint must be positive" }
        require(maxGap == null || maxGap > 0.0) { "max gap must be positive" }
        require(limit > 0) { "limit must be positive" }
    }
}

/** 覆盖采样结果；截断显式报告，覆盖率是估计值。 */
data class CoverageResult(
    val samples: List<SamplePoint>,
    val recommendedSize: Double,
    val actualGap: Double,
    val coverage: Double,
    val boundarySamples: Int,
    val truncated: Boolean,
) {
    fun seeds(): List<ParticleSeed> = samples.mapIndexed { index, point ->
        point.toSeed().let { seed -> if (seed.localIndex >= 0) seed else seed.copy(localIndex = index) }
    }
}

/**
 * 覆盖采样器（CP-18）：按覆盖目标生成间距/样本，并报告推荐尺寸、实际间隙与覆盖率。
 *
 * 语义是“让世界尺寸为 footprint 的粒子按间距铺满形状”；不做外观/颜色/成员管理。
 */
object CoverageSampler {
    /** 由粒子尺寸与最大间隙算出实际间距。 */
    @JvmStatic
    @JvmOverloads
    fun spacing(footprint: Double, maxGap: Double? = null): Double {
        requireLocalized(footprint.isFinite() && footprint > 0.0) { translation("error.runtime.coverage_footprint") }
        requireLocalized(maxGap == null || (maxGap.isFinite() && maxGap > 0.0)) { translation("error.runtime.coverage_gap") }
        return if (maxGap == null) footprint else min(footprint, maxGap)
    }

    @JvmStatic
    fun sample(request: CoverageRequest): CoverageResult {
        val spacing = spacing(request.footprint, request.maxGap)
        return when (val shape = request.shape) {
            is CoverageShape.Line -> line(shape, request, spacing)
            is CoverageShape.Disc -> disc(shape, request, spacing)
            is CoverageShape.Sphere -> sphere(shape, request, spacing)
            is CoverageShape.BoxSurface -> box(shape, request, spacing)
            is CoverageShape.Mesh -> mesh(shape, request, spacing)
        }
    }

    // ── 线 ────────────────────────────────────────────────────────────────────

    private fun line(shape: CoverageShape.Line, request: CoverageRequest, spacing: Double): CoverageResult {
        val length = shape.from.distanceTo(shape.to)
        requireLocalized(length.isFinite()) { translation("error.runtime.coverage_shape") }
        if (length < 1.0E-9) {
            val sample = SamplePoint(shape.from, metadata = SampleMetadata(localIndex = 0))
            return CoverageResult(listOf(sample), spacing, spacing, 1.0, 0, truncated = false)
        }
        val steps = max(1, ceil(length / spacing).toInt())
        val samples = ArrayList<SamplePoint>(min(steps, request.limit) + 2)
        val includeEnds = request.boundary != CoverageBoundary.EXCLUDE
        if (includeEnds) {
            for (i in 0..steps) {
                if (samples.size > request.limit) break
                val t = i.toDouble() / steps
                val position = shape.from.lerp(shape.to, t)
                val edge = request.boundary == CoverageBoundary.INCLUDE && (i == 0 || i == steps)
                samples += SamplePoint(
                    position,
                    metadata = SampleMetadata(
                        localIndex = samples.size,
                        boundary = if (edge) SampleBoundaries.EDGE else SampleBoundaries.NONE,
                    ),
                )
            }
        } else {
            for (i in 0 until max(0, steps - 1)) {
                if (samples.size > request.limit) break
                val t = (i + 0.5) / steps
                samples += SamplePoint(shape.from.lerp(shape.to, t), metadata = SampleMetadata(localIndex = samples.size))
            }
            if (samples.isEmpty()) {
                samples += SamplePoint(shape.from.lerp(shape.to, 0.5), metadata = SampleMetadata(localIndex = 0))
            }
        }
        return finish(samples, spacing, request.limit, spacing, length)
    }

    // ── 圆盘 ──────────────────────────────────────────────────────────────────

    private fun disc(shape: CoverageShape.Disc, request: CoverageRequest, spacing: Double): CoverageResult {
        requireLocalized(shape.radius > 0.0 && shape.normal.lengthSqr() > 0.0) { translation("error.runtime.coverage_shape") }
        val normal = shape.normal.normalize()
        val (u, v) = basis(normal)
        val radius = shape.radius
        val samples = ArrayList<SamplePoint>()
        val rawSteps = ceil(radius / spacing).toInt()
        // 采样点靠 limit 截断；步长先按 limit 收紧，避免半径/间距比过大时空转几十亿次。
        val maxSteps = max(1, ((sqrt(request.limit.toDouble() * 8.0) - 1.0) / 2.0).toInt())
        val steps = rawSteps.coerceAtMost(maxSteps)
        val degraded = rawSteps > maxSteps
        val exclusion = if (request.boundary == CoverageBoundary.EXCLUDE) spacing * 0.5 else 0.0
        outer@ for (ix in -steps..steps) {
            if (samples.size > request.limit) break
            for (iz in -steps..steps) {
            if (samples.size > request.limit) break@outer
            val x = ix * spacing
            val z = iz * spacing
            val distance = sqrt(x * x + z * z)
            if (distance > radius - exclusion) continue
            val position = shape.center.add(u.scale(x)).add(v.scale(z))
            val edge = request.boundary == CoverageBoundary.INCLUDE && distance > radius - spacing
            samples += SamplePoint(
                position,
                metadata = SampleMetadata(
                    localIndex = samples.size,
                    normal = normal,
                    boundary = if (edge) SampleBoundaries.EDGE else SampleBoundaries.NONE,
                    area = spacing * spacing,
                ),
            )
        }
        }
        if (request.boundary == CoverageBoundary.INCLUDE) {
            val ring = max(8, ceil(2 * PI * radius / spacing).toInt())
            for (i in 0 until ring) {
                if (samples.size > request.limit) break
                val angle = 2 * PI * i / ring
                val position = shape.center.add(u.scale(cos(angle) * radius)).add(v.scale(sin(angle) * radius))
                samples += SamplePoint(
                    position,
                    metadata = SampleMetadata(
                        localIndex = samples.size,
                        normal = normal,
                        boundary = SampleBoundaries.EDGE,
                    ),
                )
            }
        }
        if (samples.isEmpty()) samples += SamplePoint(shape.center, metadata = SampleMetadata(localIndex = 0, normal = normal))
        return finish(samples, spacing, request.limit, spacing * spacing, PI * radius * radius, degraded = degraded)
    }

    // ── 球 ────────────────────────────────────────────────────────────────────

    private fun sphere(shape: CoverageShape.Sphere, request: CoverageRequest, spacing: Double): CoverageResult {
        requireLocalized(shape.radius > 0.0) { translation("error.runtime.coverage_shape") }
        val samples = ArrayList<SamplePoint>()
        val radius = shape.radius
        if (shape.surface) {
            val count = max(1, ceil(4.0 * PI * radius * radius / (spacing * spacing)).toInt())
            for (i in 0 until count) {
                if (samples.size > request.limit) break
                // Fibonacci 球面：确定、均匀，不需要随机数。
                val y = 1.0 - 2.0 * (i + 0.5) / count
                val ring = sqrt(max(0.0, 1.0 - y * y))
                val angle = i * GOLDEN_ANGLE
                val normal = Vec3(cos(angle) * ring, y, sin(angle) * ring)
                samples += SamplePoint(
                    shape.center.add(normal.scale(radius)),
                    metadata = SampleMetadata(
                        localIndex = i,
                        normal = normal,
                        area = 4.0 * PI * radius * radius / count,
                    ),
                )
            }
        } else {
            val rawSteps = ceil(radius / spacing).toInt()
            val maxSteps = max(1, ((Math.cbrt(request.limit.toDouble() * 16.0) - 1.0) / 2.0).toInt())
            val steps = rawSteps.coerceAtMost(maxSteps)
            volume@ for (ix in -steps..steps) for (iy in -steps..steps) for (iz in -steps..steps) {
                if (samples.size > request.limit) break@volume
                val offset = Vec3(ix * spacing, iy * spacing, iz * spacing)
                if (offset.lengthSqr() > radius * radius) continue
                samples += SamplePoint(
                    shape.center.add(offset),
                    metadata = SampleMetadata(localIndex = samples.size, area = spacing * spacing * spacing),
                )
            }
            if (samples.isEmpty()) samples += SamplePoint(shape.center, metadata = SampleMetadata(localIndex = 0))
            val volumeArea = 4.0 / 3.0 * PI * radius * radius * radius
            return finish(
                samples, spacing, request.limit, spacing * spacing * spacing, volumeArea, degraded = rawSteps > maxSteps,
            )
        }
        val area = 4.0 * PI * radius * radius
        return finish(samples, spacing, request.limit, spacing * spacing, area)
    }

    // ── 盒表面 ────────────────────────────────────────────────────────────────

    private fun box(shape: CoverageShape.BoxSurface, request: CoverageRequest, spacing: Double): CoverageResult {
        val low = Vec3(min(shape.low.x, shape.high.x), min(shape.low.y, shape.high.y), min(shape.low.z, shape.high.z))
        val high = Vec3(max(shape.low.x, shape.high.x), max(shape.low.y, shape.high.y), max(shape.low.z, shape.high.z))
        val size = high.subtract(low)
        requireLocalized(size.x > 0.0 && size.y > 0.0 && size.z > 0.0) { translation("error.runtime.coverage_shape") }
        val samples = ArrayList<SamplePoint>()
        val seen = HashSet<Long>()
        // 6 个面：轴 0=x,1=y,2=z；first = 主轴，second = 平面内第二轴。
        val facesSpec = listOf(
            FaceSpec(0, -1, 1, 2),
            FaceSpec(0, 1, 1, 2),
            FaceSpec(1, -1, 0, 2),
            FaceSpec(1, 1, 0, 2),
            FaceSpec(2, -1, 0, 1),
            FaceSpec(2, 1, 0, 1),
        )
        for ((face, spec) in facesSpec.withIndex()) {
            if (samples.size > request.limit) break
            val axis = spec.axis
            val coordinate = low.component(axis).takeIf { spec.sign < 0 } ?: high.component(axis)
            val spanA = size.component(spec.first)
            val spanB = size.component(spec.second)
            val countA = max(1, ceil(spanA / spacing).toInt())
            val countB = max(1, ceil(spanB / spacing).toInt())
            for (ia in 0..countA) for (ib in 0..countB) {
                if (samples.size > request.limit) break
                val onEdgeA = ia == 0 || ia == countA
                val onEdgeB = ib == 0 || ib == countB
                if (request.boundary == CoverageBoundary.EXCLUDE && (onEdgeA || onEdgeB)) continue
                val position = low
                    .withComponent(axis, coordinate)
                    .withComponent(spec.first, low.component(spec.first) + spanA * ia / countA)
                    .withComponent(spec.second, low.component(spec.second) + spanB * ib / countB)
                val key = quantizedKey(position)
                if (!seen.add(key)) continue
                val flagged = request.boundary == CoverageBoundary.INCLUDE
                samples += SamplePoint(
                    position,
                    metadata = SampleMetadata(
                        localIndex = samples.size,
                        normal = axisNormal(axis, spec.sign),
                        face = face,
                        boundary = if (flagged) {
                            SampleMetadata.boundary(onEdgeA || onEdgeB, onEdgeA && onEdgeB)
                        } else SampleBoundaries.NONE,
                        area = spacing * spacing,
                    ),
                )
            }
        }
        val area = 2.0 * (size.x * size.y + size.y * size.z + size.x * size.z)
        return finish(samples, spacing, request.limit, spacing * spacing, area)
    }

    private class FaceSpec(val axis: Int, val sign: Int, val first: Int, val second: Int)

    // ── 网格 ──────────────────────────────────────────────────────────────────

    private fun mesh(shape: CoverageShape.Mesh, request: CoverageRequest, spacing: Double): CoverageResult {
        val triangles = shape.triangles
        requireLocalized(triangles.isNotEmpty()) { translation("error.runtime.coverage_shape") }
        val faces = ArrayList<MeshFace>(triangles.size)
        var total = 0.0
        for ((index, triangle) in triangles.withIndex()) {
            val ab = triangle.b.subtract(triangle.a)
            val ac = triangle.c.subtract(triangle.a)
            val cross = ab.cross(ac)
            val area = cross.length() / 2.0
            if (!area.isFinite() || area <= 0.0) continue
            total += area
            faces += MeshFace(triangle, area, total, cross.normalize(), index)
        }
        requireLocalized(total > 0.0) { translation("error.runtime.coverage_shape") }
        val count = max(1, ceil(total / (spacing * spacing)).toInt())
        val next = mulberry32(request.seed)
        val samples = ArrayList<SamplePoint>(min(count, request.limit))
        for (i in 0 until count) {
            val pick = next() * total
            val face = faces[faceIndex(faces, pick)]
            val spread = sqrt(next())
            val across = next()
            val weightB = spread * (1.0 - across)
            val weightC = spread * across
            val weightA = 1.0 - spread
            val position = face.triangle.a.scale(weightA)
                .add(face.triangle.b.scale(weightB))
                .add(face.triangle.c.scale(weightC))
            val normal = face.triangle.normal?.normalize() ?: face.normal
            val edge = min(weightA, min(weightB, weightC)) < 0.02
            val corner = max(weightA, max(weightB, weightC)) > 0.98
            samples += SamplePoint(
                position,
                metadata = SampleMetadata(
                    localIndex = i,
                    normal = normal,
                    face = face.originalIndex,
                    boundary = if (request.boundary == CoverageBoundary.INCLUDE) {
                        SampleMetadata.boundary(edge, corner)
                    } else SampleBoundaries.NONE,
                    area = spacing * spacing,
                ),
                u = if (count == 1) 0.0 else i.toDouble() / (count - 1),
            )
            if (samples.size > request.limit) break
        }
        return finish(samples, spacing, request.limit, spacing * spacing, total)
    }

    private class MeshFace(
        val triangle: CoverageTriangle, val area: Double, val end: Double, val normal: Vec3, val originalIndex: Int,
    )

    private fun faceIndex(faces: List<MeshFace>, sample: Double): Int {
        var low = 0
        var high = faces.lastIndex
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sample < faces[mid].end) high = mid else low = mid + 1
        }
        return low
    }

    // ── 公共 ──────────────────────────────────────────────────────────────────

    private fun finish(
        samples: List<SamplePoint>, spacing: Double, limit: Int, perSampleArea: Double, totalArea: Double,
        degraded: Boolean = false,
    ): CoverageResult {
        val truncated = samples.size > limit || degraded
        val kept = if (truncated) samples.subList(0, limit) else samples
        val boundaryCount = kept.count { it.metadata.boundary != SampleBoundaries.NONE }
        val coverage = if (totalArea <= 0.0) 0.0 else kept.size * perSampleArea / totalArea
        return CoverageResult(
            samples = kept.toList(),
            recommendedSize = spacing,
            actualGap = spacing,
            coverage = coverage.coerceIn(0.0, 1.0),
            boundarySamples = boundaryCount,
            truncated = truncated,
        )
    }

    private fun basis(normal: Vec3): Pair<Vec3, Vec3> {
        val up = if (abs(normal.y) < 0.9) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0)
        val tangent = up.cross(normal).normalize().let { if (it == Vec3.ZERO) Vec3(1.0, 0.0, 0.0) else it }
        val bitangent = normal.cross(tangent).normalize()
        return tangent to bitangent
    }

    private fun axisNormal(axis: Int, sign: Int): Vec3 = when (axis) {
        0 -> Vec3(sign.toDouble(), 0.0, 0.0)
        1 -> Vec3(0.0, sign.toDouble(), 0.0)
        else -> Vec3(0.0, 0.0, sign.toDouble())
    }

    private fun quantizedKey(position: Vec3): Long {
        val x = Math.round(position.x * 512.0)
        val y = Math.round(position.y * 512.0)
        val z = Math.round(position.z * 512.0)
        return x * 31_558_513L xor y * 1_000_003L xor z
    }

    private fun Vec3.component(axis: Int): Double = when (axis) {
        0 -> x
        1 -> y
        else -> z
    }

    private fun Vec3.withComponent(axis: Int, value: Double): Vec3 = when (axis) {
        0 -> Vec3(value, y, z)
        1 -> Vec3(x, value, z)
        else -> Vec3(x, y, value)
    }

    private const val GOLDEN_ANGLE = 2.399963229728653
}
