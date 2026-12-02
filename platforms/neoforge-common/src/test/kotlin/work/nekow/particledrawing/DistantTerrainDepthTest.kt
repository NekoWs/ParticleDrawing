package work.nekow.particledrawing

import org.joml.Matrix4f
import work.nekow.particledrawing.core.client.DistantTerrainDepth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class DistantTerrainDepthTest {
    @Test
    fun reconstructsDistanceFromBothClipRangesAndBothDepthDirections() {
        for (zeroToOne in listOf(false, true)) {
            for (reversed in listOf(false, true)) {
                val near = if (reversed) 800f else 5f
                val far = if (reversed) 5f else 800f
                val source = Matrix4f().setPerspective(1f, 1.5f, near, far, zeroToOne)
                val forward = DistantTerrainDepth.forwardProjection(source, reversed, zeroToOne)
                for (distance in listOf(5f, 75f, 88f, 800f)) {
                    val clipZ = -source.m22() + source.m32() / distance
                    val raw = if (zeroToOne) clipZ else (clipZ + 1f) / 2f
                    val sample = if (reversed) 1f - raw else raw
                    val ndc = if (zeroToOne) sample else sample * 2f - 1f
                    val reconstructed = forward.m32() / (ndc + forward.m22())
                    assertEquals(distance, reconstructed, distance * 0.00003f)
                }
            }
        }
    }

    @Test
    fun keepsAnAlreadyForwardProjectionWhenTheStoredDepthIsReversed() {
        val forward = Matrix4f().setPerspective(1f, 1.5f, 5f, 800f)
        assertSame(forward, DistantTerrainDepth.forwardProjection(forward, reversed = true, zeroToOne = false))
    }
}
