package work.nekow.particledrawing.render

import work.nekow.particledrawing.math.Vec3

/** Particle formula results cross from double precision into float render buffers. */
internal object ParticleOutput {
    fun position(x: Double, y: Double, z: Double): Boolean =
        x.toFloat().isFinite() && y.toFloat().isFinite() && z.toFloat().isFinite()

    fun position(value: Vec3): Boolean = position(value.x, value.y, value.z)

    fun offset(value: Double): Float =
        if (value.isNaN()) 0f else value.coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()

    fun finiteAppearance(value: Double, upper: Double): Double = when (value) {
        Double.POSITIVE_INFINITY -> upper
        Double.NEGATIVE_INFINITY -> 0.0
        else -> if (value.isNaN()) 0.0 else value
    }

    fun scale(value: Double): Float =
        finiteAppearance(value, Float.MAX_VALUE.toDouble()).coerceIn(0.0, Float.MAX_VALUE.toDouble()).toFloat()
}
