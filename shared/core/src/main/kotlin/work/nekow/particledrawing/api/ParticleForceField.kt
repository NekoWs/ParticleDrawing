package work.nekow.particledrawing.api

import work.nekow.particledrawing.animation.script.makePermutation
import work.nekow.particledrawing.animation.script.noise3D
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3
import kotlin.math.abs
import kotlin.math.pow

enum class ForceFieldKind { WIND, ATTRACT, VORTEX, TURBULENCE }

/** 球形影响范围内的加速度，坐标和距离均使用世界格。 */
data class ParticleForceField(
    val kind: ForceFieldKind,
    val radius: Double,
    val strength: Double,
    val direction: Vec3 = Vec3(0.0, 1.0, 0.0),
    val falloff: Double = 1.0,
    val seed: Int = 0,
) {
    init {
        requireLocalized(radius in 0.05..128.0 && abs(strength) <= 4.0 && falloff in 0.0..8.0) {
            translation("error.field.parameters")
        }
        requireLocalized(direction.x.isFinite() && direction.y.isFinite() && direction.z.isFinite()) {
            translation("error.field.direction")
        }
        if (kind == ForceFieldKind.WIND || kind == ForceFieldKind.VORTEX) {
            requireLocalized(direction.lengthSqr() >= 1e-8 && direction.lengthSqr().isFinite()) {
                translation("error.field.direction")
            }
        }
    }

    // 每个湍流场只绑定一次三张置换表。即使脚本已占满共享缓存，也不会按粒子重复洗牌。
    private val turbulence = if (kind == ForceFieldKind.TURBULENCE) lazy(LazyThreadSafetyMode.PUBLICATION) {
        arrayOf(makePermutation(seed), makePermutation(seed xor 0x631a2), makePermutation(seed xor 0x362ce))
    } else null

    /** 位移从力场中心指向采样点。吸引为正，排斥为负。 */
    fun acceleration(offset: Vec3, worldDirection: Vec3 = direction, tick: Long = 0): Vec3 {
        val axis = if (kind == ForceFieldKind.WIND) worldDirection.normalize() else worldDirection
        sample(offset.x, offset.y, offset.z, axis, tick) { x, y, z -> return Vec3(x, y, z) }
        return Vec3.ZERO
    }

    // 批量采样时每个风场只在刷新锚点时归一化一次。直接累加分量，保留原来的乘法顺序。
    internal inline fun sample(
        dx: Double, dy: Double, dz: Double, axis: Vec3, tick: Long,
        emit: (Double, Double, Double) -> Unit,
    ) {
        val distanceSquared = dx * dx + dy * dy + dz * dz
        if (distanceSquared >= radius * radius || strength == 0.0) return
        val distance = kotlin.math.sqrt(distanceSquared)
        val base = 1.0 - distance / radius
        val weight = (if (falloff == 1.0) base else base.pow(falloff)) * strength
        when (kind) {
            ForceFieldKind.WIND -> emit(axis.x * weight, axis.y * weight, axis.z * weight)
            ForceFieldKind.ATTRACT -> {
                if (distance <= 1e-8) {
                    emit(-0.0 * weight, -0.0 * weight, -0.0 * weight)
                } else {
                    val inv = -1.0 / distance
                    emit(dx * inv * weight, dy * inv * weight, dz * inv * weight)
                }
            }
            ForceFieldKind.VORTEX -> {
                val unit = if (distance > 1e-8) Vec3(dx, dy, dz).scale(1.0 / distance) else Vec3.ZERO
                val v = axis.cross(unit).normalize()
                emit(v.x * weight, v.y * weight, v.z * weight)
            }
            ForceFieldKind.TURBULENCE -> {
                val v = turbulentVector(dx * 0.45, dy * 0.45, dz * 0.45, tick)
                emit(v.x * weight, v.y * weight, v.z * weight)
            }
        }
    }

    internal fun turbulentVector(x: Double, y: Double, z: Double, tick: Long): Vec3 {
        val tables = requireNotNull(turbulence).value
        val t = (tick % 100_000L) * 0.035
        return Vec3(
            noise3D(x + t, y, z, tables[0]),
            noise3D(x, y + t, z, tables[1]),
            noise3D(x, y, z + t, tables[2]),
        )
    }

    companion object {
        const val MAX_FIELDS = 256
    }
}
