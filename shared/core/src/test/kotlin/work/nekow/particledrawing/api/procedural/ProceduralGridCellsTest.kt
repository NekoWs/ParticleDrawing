package work.nekow.particledrawing.api.procedural

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProceduralGridCellsTest {
    @Test
    fun growsAndPreservesSignedKeyOrderIncludingZeroAndNegativeCoordinates() {
        val cells = ProceduralGridCells()
        val keys = (20 downTo -20).flatMap { x ->
            listOf(-1, 0, 1).map { y -> (x.toLong() shl 32) or (y.toLong() and 0xffffffffL) }
        }
        cells.begin(keys.size)
        assertEquals(0L, cells.allocatedBytes)
        for (key in keys) assertTrue(cells.offer(key, 0.0, 0.0, 0.0, 0.0, -1))
        assertFalse(cells.offer(Long.MIN_VALUE, 0.0, 0.0, 0.0, 0.0, -1))
        val sorted = mutableListOf<Long>()
        cells.forEachSorted { key, _, _, _, _ -> sorted += key }
        assertEquals(keys.sorted(), sorted)
        assertTrue(cells.allocatedBytes <= keys.size * 160L)

        val allocated = cells.allocatedBytes
        cells.begin(keys.size)
        assertEquals(allocated, cells.allocatedBytes)
        assertEquals(0, cells.size)
        for (key in keys) assertTrue(cells.offer(key, 0.0, 0.0, 0.0, 0.0, -1))
        assertEquals(keys.size, cells.size)
        cells.begin(1)
        assertTrue(cells.allocatedBytes <= 160L)
        assertTrue(cells.offer(0, 0.0, 0.0, 0.0, 0.0, -1))
    }

    @Test
    fun fullStorageStillReplacesSamplesByDepthThenCoordinatesThenUnsignedColor() {
        val cells = ProceduralGridCells()
        cells.begin(1)
        assertTrue(cells.offer(0, 0.0, 0.0, 0.0, 2.0, 0x01000000))
        assertTrue(cells.offer(0, 3.0, 3.0, 3.0, 1.0, -1))
        assertTrue(cells.offer(0, 2.0, 4.0, 4.0, 1.0, -1))
        assertTrue(cells.offer(0, 2.0, 1.0, 5.0, 1.0, -1))
        assertTrue(cells.offer(0, 2.0, 1.0, 0.0, 1.0, -1))
        assertTrue(cells.offer(0, 2.0, 1.0, 0.0, 1.0, 0x7fffffff))
        assertTrue(cells.offer(0, 2.0, 1.0, 0.0, 1.0, -1))
        assertTrue(cells.offer(0, 3.0, 0.0, 0.0, 1.0, 0x01000000))
        var emitted = 0
        cells.forEachSorted { key, x, y, z, argb ->
            assertEquals(0L, key)
            assertEquals(2.0, x)
            assertEquals(1.0, y)
            assertEquals(0.0, z)
            assertEquals(0x7fffffff, argb)
            emitted++
        }
        assertEquals(1, emitted)
    }
}
