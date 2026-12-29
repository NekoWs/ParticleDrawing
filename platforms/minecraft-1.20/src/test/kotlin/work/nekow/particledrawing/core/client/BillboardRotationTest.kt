package work.nekow.particledrawing.core.client

import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BillboardRotationTest {
    @Test
    fun cameraBasisKeepsFrontFaceAndTextureOrientation() {
        for (yaw in listOf(0f, 0.5f, 2.9f, -1.6f)) for (pitch in listOf(0f, 1.55f, -0.8f)) {
            for (roll in listOf(0f, -0.6f, 1.7f)) checkRotation(yaw, pitch, roll)
        }
    }

    private fun checkRotation(yaw: Float, pitch: Float, roll: Float) {
        val camera = Quaternionf().rotationYXZ(-yaw, pitch, roll)
        val original = Quaternionf(camera)
        val basis = camera.billboardRotation()
        val expected = Quaternionf().rotationYXZ(PI.toFloat() - yaw, -pitch, -roll)
        for (axis in listOf(Vector3f(1f, 0f, 0f), Vector3f(0f, 1f, 0f), Vector3f(0f, 0f, 1f))) {
            val actual = Vector3f(axis).rotate(basis)
            assertTrue(actual.distance(axis.rotate(expected)) < 1e-5f)
        }
        assertEquals(original, camera)
    }
}
