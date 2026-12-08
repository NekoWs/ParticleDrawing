package work.nekow.particledrawing

import work.nekow.particledrawing.render.TextureAlpha
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextureAlphaTest {
    @Test
    fun nearestUsesOnlySelectedTile() {
        val alpha = TextureAlpha.read(4, 2, false) { x, y -> if (x >= 2 && y == 0) 200 else 255 }
        assertFalse(alpha.samplesAlpha(0f, 0f, 0.5f, 1f))
        assertFalse(alpha.samplesAlpha(1f, 1f, 0.5f, 0.5f))
        assertTrue(alpha.samplesAlpha(1f, 0.5f, 0.5f, 0f))
        assertTrue(alpha.samplesAlpha(0.5f, 0f, 0.5f, 1f))
        assertFalse(alpha.samplesAlpha(0f, 0f, 0f, 0f))
        assertTrue(alpha.samplesAlpha(0f, 0f, 1f, 1f))
    }

    @Test
    fun linearOnlyIncludesNeighborsWithNonzeroWeight() {
        val alpha = TextureAlpha.read(4, 1, true) { x, _ -> if (x == 2) 0 else 255 }
        assertFalse(alpha.samplesAlpha(0f, 0f, 0.375f, 1f))
        assertTrue(alpha.samplesAlpha(0f, 0f, 0.376f, 1f))
        assertFalse(alpha.samplesAlpha(0.375f, 0f, 0.375f, 0f))
        assertTrue(alpha.samplesAlpha(0.5f, 0f, 0.5f, 0f))
    }

    @Test
    fun findsPixelsAfterSkippedRowsAndClampsToEdges() {
        val alpha = TextureAlpha.read(4, 5, false) { x, y -> if (x == 1 && y == 3 || x == 3 && y == 0) 0 else 255 }
        assertTrue(alpha.samplesAlpha(0.25f, 0f, 0.5f, 1f))
        assertFalse(alpha.samplesAlpha(0.5f, 0.2f, 0.75f, 0.6f))
        assertTrue(alpha.samplesAlpha(1f, 0f, 2f, 0f))
        assertFalse(alpha.samplesAlpha(-1f, 0f, -0.5f, 1f))
    }
}
