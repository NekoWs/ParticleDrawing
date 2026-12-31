package work.nekow.particledrawing.pointset

import work.nekow.particledrawing.animation.recipe.NumericFormula
import work.nekow.particledrawing.animation.recipe.RegionGeometry
import work.nekow.particledrawing.animation.recipe.RegionProbe
import work.nekow.particledrawing.api.ParticleRegion
import work.nekow.particledrawing.api.RegionPose
import work.nekow.particledrawing.animation.recipe.RecipeNumericCompiler
import work.nekow.particledrawing.animation.script.CommandFormulaNames
import work.nekow.particledrawing.animation.script.FormulaMath
import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.animation.script.VarNode
import work.nekow.particledrawing.animation.script.bindFormulaMembers
import work.nekow.particledrawing.animation.script.formulaValue
import work.nekow.particledrawing.animation.script.Vec3 as ScriptVec3
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.util.rotateAround
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.random.Random

/** 点集的三个轴；旋转与镜像都绕原点。 */
enum class PointAxis {
    X, Y, Z;

    fun unit(): Vec3 = when (this) {
        X -> Vec3(1.0, 0.0, 0.0)
        Y -> Vec3(0.0, 1.0, 0.0)
        Z -> Vec3(0.0, 0.0, 1.0)
    }
}

/**
 * 点集的一条变换，按书写顺序应用。
 *
 * [Scaled] 与 [Mirrored] 都相对原点；要围绕别的中心先 [PointTransform.Translate] 再变换再移回，
 * 组合由调用方决定，这里不隐式挑中心。
 */
sealed class PointTransform {
    data class Translate(val delta: Vec3) : PointTransform()
    data class Rotate(val axis: PointAxis, val degrees: Double) : PointTransform()
    data class Scale(val factor: Double) : PointTransform()
    data class Mirror(val axis: PointAxis) : PointTransform()

    fun apply(point: Vec3): Vec3 = when (this) {
        is Translate -> point.add(delta)
        is Rotate -> point.rotateAround(axis.unit(), Math.toRadians(degrees))
        is Scale -> point.scale(factor)
        is Mirror -> when (axis) {
            PointAxis.X -> Vec3(-point.x, point.y, point.z)
            PointAxis.Y -> Vec3(point.x, -point.y, point.z)
            PointAxis.Z -> Vec3(point.x, point.y, -point.z)
        }
    }
}

/**
 * 只存点的不可变点集，用来在采样、命名点集、形变目标之间传递。
 *
 * 所有操作返回新对象；坐标是消费方自己的空间（通常相对消费者锚点），
 * 需要世界坐标时由消费者在最终使用处落锚点。点数上限沿用编排成员上限。
 */
data class PointSet(val points: List<Vec3>) {
    init {
        requireLocalized(points.size <= MAX_POINTS) { translation("error.pointset.size", MAX_POINTS) }
    }

    val size: Int get() = points.size
    val isEmpty: Boolean get() = points.isEmpty()

    /** 依次应用多条变换；空点集直接返回自身。 */
    fun transformed(transforms: Iterable<PointTransform>): PointSet {
        if (isEmpty) return this
        var current = points
        for (transform in transforms) current = current.map(transform::apply)
        return PointSet(current)
    }

    fun transformed(vararg transforms: PointTransform): PointSet = transformed(transforms.asIterable())

    fun translated(delta: Vec3): PointSet = PointSet(points.map { it.add(delta) })

    fun scaled(factor: Double): PointSet = PointSet(points.map { it.scale(factor) })

    fun rotated(axis: PointAxis, degrees: Double): PointSet = PointSet(points.map { it.rotateAround(axis.unit(), Math.toRadians(degrees)) })

    fun mirrored(axis: PointAxis): PointSet = transformed(PointTransform.Mirror(axis))

    /** 按顺序拼接，用于合并点集或拼出路径。 */
    fun concatenated(other: PointSet): PointSet = PointSet(points + other.points)

    fun filtered(predicate: (index: Int, point: Vec3) -> Boolean): PointSet =
        PointSet(points.filterIndexed(predicate))

    /**
     * 按公式保留点。变量 `pos.x` / `pos.y` / `pos.z` 是坐标，`i` 是序号，`n` 是总数，`u = i/(n-1)`；
     * 真值保留（布尔 true 或非 0 有限数）。公式编译一次，可放心用于上千个点。
     */
    fun filteredByFormula(formula: String): PointSet {
        if (isEmpty) return this
        val runner = try {
            ScriptRuntime.ExpressionRunner(formula)
        } catch (error: RuntimeException) {
            throw LocalizedArgumentException(translation("error.pointset.filter", formula, error.message ?: error.javaClass.simpleName), error)
        }
        val coordinates = listOf("pos.x", "pos.y", "pos.z")
        val bound = runner.node.bindFormulaMembers(methodFunction = { CommandFormulaNames.mathFunction(it, FormulaMath.names) }) { path, node ->
            when (path) {
                "pos" -> formulaValue(coordinates, node)
                in coordinates -> VarNode(path, node.line, node.col)
                else -> CommandFormulaNames.bind(path, node, emptyMap())
            }
        }
        val numeric = NumericFormula.compile(bound, coordinates + listOf("i", "n", "u"), RecipeNumericCompiler.Result.SCALAR)
        val n = points.size.toDouble()
        val kept = ArrayList<Vec3>(points.size)
        val values = HashMap<String, Any?>(7)
        val ctx = ScriptRuntime.ProcessCtx(0.0, n, 0.0, 1.0, 1.0, 0.0, 0.0, values)
        values["n"] = n
        for ((index, point) in points.withIndex()) {
            val i = index.toDouble()
            ctx.i = i
            values["i"] = i
            values["u"] = if (n <= 1) 0.0 else i / (n - 1)
            values["pos.x"] = point.x
            values["pos.y"] = point.y
            values["pos.z"] = point.z
            val value = try {
                numeric?.eval(ctx) ?: run {
                    values["pos"] = ScriptVec3(point.x, point.y, point.z)
                    runner.evalAny(ctx)
                }
            } catch (error: RuntimeException) {
                throw LocalizedArgumentException(translation("error.pointset.filter", formula, error.message ?: error.javaClass.simpleName), error)
            }
            val keep = when (value) {
                is Boolean -> value
                is Double -> {
                    requireLocalized(value.isFinite()) { translation("error.pointset.filter_value", formula) }
                    value != 0.0
                }
                else -> throw LocalizedArgumentException(translation("error.pointset.filter_value", formula))
            }
            if (keep) kept += point
        }
        return PointSet(kept)
    }

    /** 用与粒子作用相同的开边界选点，保持原索引顺序。 */
    @JvmOverloads
    fun indicesIn(region: ParticleRegion, pose: RegionPose = RegionPose.IDENTITY): List<Int> {
        val shape = RegionGeometry(region, pose)
        val probe = RegionProbe()
        val result = arrayListOf<Int>()
        for (i in points.indices) {
            val point = points[i]
            if (shape.sample(point.x, point.y, point.z, probe)) result.add(i)
        }
        return result
    }

    /** Original indices of points within [radius] of the closed segment, in source order. */
    fun indicesNearSegment(start: Vec3, end: Vec3, radius: Double): List<Int> {
        requireLocalized(radius.isFinite() && radius >= 0 && start.isFinite() && end.isFinite()) {
            translation("error.pointset.segment")
        }
        val minX = minOf(start.x, end.x) - radius
        val minY = minOf(start.y, end.y) - radius
        val minZ = minOf(start.z, end.z) - radius
        val maxX = maxOf(start.x, end.x) + radius
        val maxY = maxOf(start.y, end.y) + radius
        val maxZ = maxOf(start.z, end.z) + radius
        val magnitude = maxOf(radius, abs(start.x), abs(start.y), abs(start.z), abs(end.x), abs(end.y), abs(end.z))
        // Powers of two keep ordinary coordinates exact and keep squares finite at extreme scales.
        val scale = when {
            magnitude > 1e150 -> Math.scalb(1.0, -600)
            magnitude > 0 && magnitude < 1e-150 -> Math.scalb(1.0, 600)
            else -> 1.0
        }
        val a = start.scale(scale)
        val d = end.scale(scale).subtract(a)
        val length2 = d.lengthSqr()
        val lengthScale = maxOf(abs(d.x), abs(d.y), abs(d.z))
        val smallDirection = if (length2 < java.lang.Double.MIN_NORMAL && lengthScale > 0) {
            Vec3(d.x / lengthScale, d.y / lengthScale, d.z / lengthScale)
        } else null
        val smallLength2 = smallDirection?.lengthSqr() ?: 0.0
        val r = radius * scale
        // The broad phase limits each candidate coordinate to twice the query magnitude.
        val roundoff = Math.ulp(magnitude * scale) * 128.0
        val inner = maxOf(0.0, r - roundoff)
        val outer = r + roundoff
        val inner2 = inner * inner
        val outer2 = outer * outer
        val exact by lazy(LazyThreadSafetyMode.NONE) { ExactSegment(start, end, radius) }
        return buildList {
            for (index in points.indices) {
                val p = points[index]
                if (!(p.x >= minX && p.x <= maxX && p.y >= minY && p.y <= maxY && p.z >= minZ && p.z <= maxZ) ||
                    !p.isFinite()) continue
                val x = p.x * scale - a.x
                val y = p.y * scale - a.y
                val z = p.z * scale - a.z
                val t = when {
                    smallDirection != null -> ((x * smallDirection.x + y * smallDirection.y +
                        z * smallDirection.z) / smallLength2 / lengthScale).coerceIn(0.0, 1.0)
                    length2 > 0 -> ((x * d.x + y * d.y + z * d.z) / length2).coerceIn(0.0, 1.0)
                    else -> 0.0
                }
                val dx = x - d.x * t
                val dy = y - d.y * t
                val dz = z - d.z * t
                val distance2 = dx * dx + dy * dy + dz * dz
                if (distance2 < inner2 || (!(distance2 > outer2) && exact.contains(p))) add(index)
            }
        }
    }

    private fun Vec3.isFinite() = x.isFinite() && y.isFinite() && z.isFinite()

    /** Compare squared distances exactly only when floating-point rounding can affect the result. */
    private class ExactSegment(start: Vec3, end: Vec3, radius: Double) {
        private val a = ExactPoint(start)
        private val b = ExactPoint(end)
        private val direction = b - a
        private val length2 = direction.dot(direction)
        private val r2 = BigDecimal(radius).pow(2)

        fun contains(point: Vec3): Boolean {
            val p = ExactPoint(point)
            val offset = p - a
            val projection = offset.dot(direction)
            if (projection.signum() <= 0) return offset.dot(offset) <= r2
            if (projection >= length2) {
                val fromEnd = p - b
                return fromEnd.dot(fromEnd) <= r2
            }
            return (offset.dot(offset) - r2) * length2 <= projection * projection
        }
    }

    private class ExactPoint(val x: BigDecimal, val y: BigDecimal, val z: BigDecimal) {
        constructor(p: Vec3) : this(BigDecimal(p.x), BigDecimal(p.y), BigDecimal(p.z))

        operator fun minus(p: ExactPoint) = ExactPoint(x - p.x, y - p.y, z - p.z)
        fun dot(p: ExactPoint) = x * p.x + y * p.y + z * p.z
    }

    /** 按标量排序，用于 `allocation index` 的配对顺序；排序稳定。 */
    fun sortedBy(selector: (index: Int, point: Vec3) -> Double): PointSet =
        PointSet(points.withIndex().sortedBy { selector(it.index, it.value) }.map { it.value })

    /** 固定种子的洗牌，结果可复现。 */
    fun shuffled(seed: Long): PointSet = PointSet(points.shuffled(Random(seed)))

    companion object {
        const val MAX_POINTS = 65_536
        val EMPTY = PointSet(emptyList())

        fun of(points: List<Vec3>): PointSet = if (points.isEmpty()) EMPTY else PointSet(points)
    }
}
