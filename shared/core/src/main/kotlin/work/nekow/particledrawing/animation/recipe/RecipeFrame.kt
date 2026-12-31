package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.math.rotateEntityOffset

/** 同一锚点变换供渲染、碰撞和生命周期事件使用。 */
internal class RecipeFrame private constructor(
    val origin: Vec3,
    private val xAxis: Vec3,
    private val yAxis: Vec3,
    private val zAxis: Vec3,
) {
    private constructor(origin: Vec3, xAxis: Vec3, yAxis: Vec3) :
        this(origin, xAxis, yAxis, xAxis.cross(yAxis).normalize())

    constructor(origin: Vec3, yaw: Float = 0f, pitch: Float = 0f, local: Boolean = false) : this(
        origin,
        if (local) axis(yaw, pitch, 1.0, 0.0, 0.0) else RIGHT,
        if (local) axis(yaw, pitch, 0.0, 1.0, 0.0) else UP,
    )

    fun at(position: Vec3): RecipeFrame = RecipeFrame(position, xAxis, yAxis, zAxis)

    fun position(x: Double, y: Double, z: Double): Vec3 =
        Vec3(worldX(x, y, z), worldY(x, y, z), worldZ(x, y, z))

    fun positionInto(x: Double, y: Double, z: Double, out: DoubleArray) {
        out[0] = worldX(x, y, z)
        out[1] = worldY(x, y, z)
        out[2] = worldZ(x, y, z)
    }

    fun velocity(v: Vec3): Vec3 = velocity(v.x, v.y, v.z)
    fun velocity(x: Double, y: Double, z: Double): Vec3 =
        Vec3(xAxis.x * x + yAxis.x * y + zAxis.x * z,
            xAxis.y * x + yAxis.y * y + zAxis.y * z,
            xAxis.z * x + yAxis.z * y + zAxis.z * z)
    fun localPosition(p: Vec3): Vec3 = localVelocity(p.subtract(origin))
    fun localVelocity(v: Vec3): Vec3 = Vec3(v.dot(xAxis), v.dot(yAxis), v.dot(zAxis))

    fun localX(x: Double, y: Double, z: Double) = xAxis.x * x + xAxis.y * y + xAxis.z * z
    fun localY(x: Double, y: Double, z: Double) = yAxis.x * x + yAxis.y * y + yAxis.z * z
    fun localZ(x: Double, y: Double, z: Double) = zAxis.x * x + zAxis.y * y + zAxis.z * z

    fun worldX(x: Double, y: Double, z: Double) = origin.x + xAxis.x * x + yAxis.x * y + zAxis.x * z
    fun worldY(x: Double, y: Double, z: Double) = origin.y + xAxis.y * x + yAxis.y * y + zAxis.y * z
    fun worldZ(x: Double, y: Double, z: Double) = origin.z + xAxis.z * x + yAxis.z * y + zAxis.z * z

    companion object {
        private val RIGHT = Vec3(1.0, 0.0, 0.0)
        private val UP = Vec3(0.0, 1.0, 0.0)
        val IDENTITY = RecipeFrame(Vec3.ZERO)

        private fun axis(yaw: Float, pitch: Float, x: Double, y: Double, z: Double): Vec3 =
            rotateEntityOffset(yaw, pitch, x, y, z) { a, b, c -> Vec3(a.toDouble(), b.toDouble(), c.toDouble()).normalize() }
    }
}
