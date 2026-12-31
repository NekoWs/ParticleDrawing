package work.nekow.particledrawing.api

import work.nekow.particledrawing.animation.recipe.RegionGeometry
import work.nekow.particledrawing.animation.recipe.RegionProbe
import work.nekow.particledrawing.animation.recipe.RegionVelocity
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3

internal fun regionRange(valid: Boolean) {
    requireLocalized(valid) { translation("error.region.range") }
}

internal fun Vec3.bounded(limit: Double = 32_000_000.0) =
    x in -limit..limit && y in -limit..limit && z in -limit..limit

/** 对区域先按本地轴缩放，再依次绕 Z、X、Y 旋转（度），最后平移。 */
data class RegionPose @JvmOverloads constructor(
    val origin: Vec3,
    val scale: Vec3 = Vec3(1.0, 1.0, 1.0),
    val yaw: Double = 0.0,
    val pitch: Double = 0.0,
    val roll: Double = 0.0,
) {
    init {
        regionRange(origin.bounded() && scale.bounded(128.0) && minOf(scale.x, scale.y, scale.z) >= 1e-4 &&
            yaw.isFinite() && pitch.isFinite() && roll.isFinite())
    }

    companion object {
        @JvmField val IDENTITY = RegionPose(Vec3.ZERO)
    }
}

data class RegionBounds(val min: Vec3, val max: Vec3)

/** 距离按形状自身的坐标度量。盒和椭球边界为 1，其余形状的边界为半径。 */
data class RegionHit(val distance: Double, val normal: Vec3, val offset: Vec3)

/** 开边界。平头柱的起始面包含在内，终止面不包含在内。 */
sealed class ParticleRegion {
    data class Sphere(val center: Vec3, val radius: Double) : ParticleRegion() {
        init { regionRange(center.bounded() && radius > 0 && radius <= 128) }
    }

    data class Ellipsoid(val center: Vec3, val radii: Vec3) : ParticleRegion() {
        init { regionRange(center.bounded() && radii.bounded(128.0) && minOf(radii.x, radii.y, radii.z) >= 1e-4) }
    }

    data class Cylinder(val start: Vec3, val end: Vec3, val radius: Double) : ParticleRegion() {
        init { regionRange(start.bounded() && end.bounded() && radius > 0 && radius <= 128) }
    }

    data class Capsule(val start: Vec3, val end: Vec3, val radius: Double) : ParticleRegion() {
        init { regionRange(start.bounded() && end.bounded() && radius > 0 && radius <= 128) }
    }

    data class Box(val min: Vec3, val max: Vec3) : ParticleRegion() {
        init {
            regionRange(min.bounded() && max.bounded() && max.x > min.x && max.y > min.y && max.z > min.z &&
                max.subtract(min).bounded(256.0))
        }
    }

    internal val edge: Double get() = when (this) {
        is Cylinder -> radius
        is Capsule -> radius
        is Sphere -> radius
        is Box, is Ellipsoid -> 1.0
    }

    @JvmOverloads
    fun bounds(pose: RegionPose = RegionPose.IDENTITY): RegionBounds = RegionGeometry(this, pose).bounds

    @JvmOverloads
    fun sample(point: Vec3, pose: RegionPose = RegionPose.IDENTITY, index: Long = 0): RegionHit? {
        val geometry = RegionGeometry(this, pose)
        val probe = RegionProbe()
        if (!geometry.sample(point.x, point.y, point.z, probe)) return null
        geometry.normal(probe, index)
        return RegionHit(probe.distance, Vec3(probe.nx, probe.ny, probe.nz), Vec3(probe.qx, probe.qy, probe.qz))
    }

    companion object {
        @JvmStatic fun sphere(center: Vec3, radius: Double) = Sphere(center, radius)
        @JvmStatic fun ellipsoid(center: Vec3, radii: Vec3) = Ellipsoid(center, radii)
        @JvmStatic fun box(min: Vec3, max: Vec3) = Box(min, max)
        @JvmStatic fun cylinder(start: Vec3, end: Vec3, radius: Double) = Cylinder(start, end, radius)
        @JvmStatic fun capsule(start: Vec3, end: Vec3, radius: Double) = Capsule(start, end, radius)
    }
}

/** 空间权重。inner 与 RegionHit.distance 同单位。 */
class RegionWeight private constructor(
    internal val kind: Kind, val inner: Double, internal val jitter: Double = 0.0, internal val seed: Int = 39,
) {
    internal enum class Kind { FLAT, SMOOTH, QUADRATIC }
    init { regionRange(inner >= 0.0 && inner.isFinite() && jitter in 0.0..1.0) }

    /** 整个向量共用一个按原始序号确定的乘数，范围 [1 - amount, 1]。 */
    @JvmOverloads fun randomize(amount: Double, seed: Int = 39) = RegionWeight(kind, inner, amount, seed)

    override fun equals(other: Any?) = other is RegionWeight && kind == other.kind &&
        inner.toBits() == other.inner.toBits() && jitter.toBits() == other.jitter.toBits() && seed == other.seed
    override fun hashCode() = 31 * (31 * (31 * kind.hashCode() + inner.hashCode()) + jitter.hashCode()) + seed

    internal fun at(distance: Double, edge: Double): Double {
        if (kind == Kind.FLAT) return 1.0
        val t = ((distance - inner) / (edge - inner)).coerceIn(0.0, 1.0)
        if (kind == Kind.QUADRATIC) {
            val f = 1.0 - t * t
            return f * f
        }
        return 1.0 - t * t * (3.0 - 2.0 * t)
    }

    companion object {
        @JvmField val FLAT = RegionWeight(Kind.FLAT, 0.0)
        @JvmStatic @JvmOverloads fun smooth(inner: Double = 0.0) = RegionWeight(Kind.SMOOTH, inner)
        @JvmStatic @JvmOverloads fun quadratic(inner: Double = 0.0) = RegionWeight(Kind.QUADRATIC, inner)
    }
}

/** 最多叠加八项。方向与速度使用选择器的坐标系，姿态缩放不改变单位方向的长度。 */
class RegionVector internal constructor(internal val terms: List<Term>) {
    internal enum class Kind { FIXED, AXIS, NORMAL, OFFSET, TRAVEL, VELOCITY }
    internal data class Term(
        val kind: Kind, val amount: Double, val end: Double = amount,
        val jitter: Double = 0.0, val seed: Int = 39, val vector: Vec3 = Vec3.ZERO,
    ) {
        init {
            regionRange(amount in -128.0..128.0 && end in -128.0..128.0 && jitter in 0.0..128.0 &&
                vector.bounded(128.0))
        }
    }

    init { regionRange(terms.size in 1..MAX_TERMS) }

    override fun equals(other: Any?) = other is RegionVector && terms == other.terms
    override fun hashCode() = terms.hashCode()

    operator fun plus(other: RegionVector) = RegionVector(terms + other.terms)

    internal fun validate(region: ParticleRegion, history: Boolean) {
        for (term in terms) when (term.kind) {
            Kind.AXIS -> regionRange(region is ParticleRegion.Cylinder || region is ParticleRegion.Capsule)
            Kind.TRAVEL, Kind.VELOCITY -> regionRange(history)
            else -> Unit
        }
    }

    companion object {
        internal const val MAX_TERMS = 8
        @JvmStatic fun fixed(vector: Vec3) = RegionVector(listOf(Term(Kind.FIXED, 1.0, vector = vector)))

        /** 正向随机增量。每颗按原始发射序号加 seed 取样。 */
        @JvmStatic @JvmOverloads fun axis(speed: Double, jitter: Double = 0.0, seed: Int = 39) =
            RegionVector(listOf(Term(Kind.AXIS, speed, jitter = jitter, seed = seed)))

        @JvmStatic fun outward(speed: Double) = RegionVector(listOf(Term(Kind.NORMAL, speed)))

        /** 沿离轴向量按比例作用。历史路径以采样时刻的行进方向为轴。 */
        @JvmStatic @JvmOverloads fun perpendicularOffset(factor: Double, endFactor: Double = factor) =
            RegionVector(listOf(Term(Kind.OFFSET, factor, endFactor)))

        @JvmStatic fun alongPath(speed: Double) = RegionVector(listOf(Term(Kind.TRAVEL, speed)))
        @JvmStatic fun pathVelocity(multiplier: Double) = RegionVector(listOf(Term(Kind.VELOCITY, multiplier)))
    }
}

enum class RegionSpace { LOCAL, WORLD }

/** 一次性速度增量，单位为格/刻。 */
data class RegionKick @JvmOverloads constructor(
    val region: ParticleRegion,
    val vector: RegionVector,
    val weight: RegionWeight = RegionWeight.FLAT,
    val pose: RegionPose = RegionPose.IDENTITY,
) {
    init {
        regionRange(weight.inner < region.edge)
        vector.validate(region, history = false)
    }

    // 多次使用同一声明时复用几何和向量项。随机状态与采样临时量仍由调用方独占。
    @Transient @Volatile private var prepared: RegionVelocity? = null
    internal fun velocity(): RegionVelocity = prepared ?: RegionVelocity(this).also { prepared = it }
}
