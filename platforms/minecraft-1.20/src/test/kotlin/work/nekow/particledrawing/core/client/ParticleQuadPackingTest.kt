package work.nekow.particledrawing.core.client

import org.joml.Quaternionf
import org.joml.Vector3f
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParticleQuadPackingTest {
    @Test
    fun quadMatchesIndividualParticleVertices() {
        val rng = Random(415)
        val v = Vector3f()
        val stride = 28
        val offset = 48
        fun buffer() = ByteBuffer.allocate(offset + 5 * stride).order(ByteOrder.LITTLE_ENDIAN)
        repeat(256) { i ->
            val q = Quaternionf().rotationXYZ(rng.nextFloat() * 6, rng.nextFloat() * 6, rng.nextFloat() * 6)
            val w = rng.nextFloat() * 2
            val h = if (i % 2 == 0) w else rng.nextFloat() * 4
            val colors = List(4) { rng.nextFloat() }
            val light = rng.nextInt()
            val actual = buffer()
            actual.position(3)
            assertTrue(ParticleQuadPacking.write(actual, offset, v, q, 3f, -8.5f, 12f, w, h,
                0.1f, 0.75f, 0.2f, 0.4f, colors[0], colors[1], colors[2], colors[3], light))
            assertEquals(3, actual.position())
            val expected = buffer()
            expected.position(offset)
            for ((nx, ny) in listOf(1f to -1f, 1f to 1f, -1f to 1f, -1f to -1f)) {
                if (w == h) v.set(nx, ny, 0f).rotate(q).mul(w) else v.set(nx * w, ny * h, 0f).rotate(q)
                expected.putFloat(v.x + 3f).putFloat(v.y - 8.5f).putFloat(v.z + 12f)
                expected.putFloat(if (nx > 0) 0.75f else 0.1f).putFloat(if (ny > 0) 0.2f else 0.4f)
                colors.forEach { expected.put((it * 255).toInt().toByte()) }
                expected.putShort(light.toShort()).putShort((light ushr 16).toShort())
            }
            assertContentEquals(expected.array(), actual.array())
        }
    }

    @Test
    fun fallbackDoesNotTouchTheBuffer() {
        fun checkBuffer(bytes: Int, order: ByteOrder) {
            val buf = ByteBuffer.allocate(bytes).order(order)
            assertFalse(ParticleQuadPacking.write(buf, 0, Vector3f(), Quaternionf(), 1f, 2f, 3f, 0.5f, 0.3f,
                0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1234))
            assertContentEquals(ByteArray(bytes), buf.array())
        }
        checkBuffer(5 * 28 - 1, ByteOrder.LITTLE_ENDIAN)
        checkBuffer(5 * 28, ByteOrder.BIG_ENDIAN)
    }
}
