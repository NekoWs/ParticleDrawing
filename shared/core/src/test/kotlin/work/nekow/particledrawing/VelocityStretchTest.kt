package work.nekow.particledrawing

import work.nekow.particledrawing.api.VelocityStretch
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 速度拉丝的方向数学：长轴是局部 X，旋转按 Rz·Ry·Rx 组合。 */
class VelocityStretchTest {

    private val out = DoubleArray(3)

    @Test
    fun `静止不做对齐`() {
        assertFalse(VelocityStretch.spinDegrees(0.0, 0.0, 0.0, out))
    }

    @Test
    fun `沿正 X 前进时不需要旋转`() {
        assertTrue(VelocityStretch.spinDegrees(0.5, 0.0, 0.0, out))
        assertEquals(0.0, out[0], 1e-9)
        assertEquals(0.0, out[1], 1e-9)
        assertEquals(0.0, out[2], 1e-9)
    }

    @Test
    fun `竖直向上时绕 Z 抬九十度`() {
        assertTrue(VelocityStretch.spinDegrees(0.0, 0.5, 0.0, out))
        assertEquals(90.0, out[2], 1e-9)
        assertEquals(0.0, out[1], 1e-9)
    }

    @Test
    fun `沿正 Z 前进时俯仰负九十度`() {
        assertTrue(VelocityStretch.spinDegrees(0.0, 0.0, 0.5, out))
        assertEquals(-90.0, out[1], 1e-9)
    }

    @Test
    fun `局部 Y 正轴对齐各方向速度`() {
        val directions = listOf(
            doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(-1.0, 0.0, 0.0),
            doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, -1.0, 0.0),
            doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, -1.0),
            doubleArrayOf(2.0, -3.0, 5.0),
        )
        for ((x, y, z) in directions) {
            assertTrue(VelocityStretch.spinDegrees(x, y, z, out, VelocityStretch.Axis.Y))
            val rx = Math.toRadians(out[0])
            val ry = Math.toRadians(out[1])
            val rz = Math.toRadians(out[2])
            val length = sqrt(x * x + y * y + z * z)
            // Rz·Ry·Rx × (0, 1, 0)
            assertEquals(x / length, cos(rz) * sin(ry) * sin(rx) - sin(rz) * cos(rx), 1e-9)
            assertEquals(y / length, sin(rz) * sin(ry) * sin(rx) + cos(rz) * cos(rx), 1e-9)
            assertEquals(z / length, cos(ry) * sin(rx), 1e-9)
        }
        val previous = out.copyOf()
        assertFalse(VelocityStretch.spinDegrees(0.0, 0.0, 0.0, out, VelocityStretch.Axis.Y))
        assertTrue(previous.contentEquals(out))
    }

    @Test
    fun `长度系数随速度增长并夹在上限`() {
        assertEquals(1.0, VelocityStretch.lengthFactor(0.0, 0.6), 1e-9)
        assertEquals(1.6, VelocityStretch.lengthFactor(1.0, 0.6), 1e-9)
        assertEquals(VelocityStretch.MAX_LENGTH_FACTOR, VelocityStretch.lengthFactor(1000.0, 0.6), 1e-9)
        assertEquals(1.0, VelocityStretch.lengthFactor(1.0, 0.0), 1e-9)
    }
}
