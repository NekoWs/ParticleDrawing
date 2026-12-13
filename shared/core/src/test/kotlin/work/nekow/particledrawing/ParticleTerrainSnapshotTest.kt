package work.nekow.particledrawing

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import work.nekow.particledrawing.api.ParticleFloorHit
import work.nekow.particledrawing.api.ParticleTerrainColumns
import work.nekow.particledrawing.api.ParticleTerrainSnapshot
import work.nekow.particledrawing.api.ParticleTerrainTop
import work.nekow.particledrawing.math.Vec3

class ParticleTerrainSnapshotTest {
    @Test
    fun rotatedFootprintsCoverCollisionTopsOfSlabsStairsAndSteps() {
        val origin = Vec3(0.5, 10.0, 0.5)
        for (yaw in listOf(0.0, 0.4537, 2.11)) {
            val snapshot = ParticleTerrainSnapshot.capture(origin, yaw, 8) { x, z ->
                when {
                    z == 0 && x == 0 -> listOf(top(0.0, 1.0, 9.5)) // Floor below the peak's minimum.
                    z == 0 && x == 1 -> listOf(top(1.0, 2.0, 10.5)) // Lower slab.
                    z == 0 && x == 2 -> listOf(top(2.0, 3.0, 11.0)) // Upper slab.
                    z == 0 && x == 3 -> listOf(top(3.5, 4.0, 11.0), top(3.0, 4.0, 10.5))
                    z == 0 && x in 4..7 -> listOf(top(x.toDouble(), x + 1.0, 8.0 + x))
                    else -> emptyList()
                }
            }
            assertEquals(ParticleFloorHit(0.0, true, true), snapshot.peak(0.25))
            assertEquals(ParticleFloorHit(5.0, true, true), snapshot.peak(7.0))

            fun sample(worldX: Double, width: Double): Double {
                val dx = worldX - origin.x
                val hit = snapshot.floorAt(Vec3(dx * cos(yaw), 100.0, dx * sin(yaw)), width, -1.0)
                assertTrue(hit.complete && hit.hasSurface)
                return hit.y
            }
            assertEquals(0.5, sample(1.5, 0.1))
            assertEquals(1.0, sample(2.5, 0.1))
            assertEquals(0.5, sample(3.2, 0.1))
            assertEquals(1.0, sample(3.8, 0.1))
            assertEquals(2.0, sample(3.6, 0.55)) // A footprint crossing into the next block raises the entire visual.
        }
    }

    @Test
    fun featherRaisesOutsideFootprintSmoothlyAndNeverReducesClearance() {
        val snapshot = ParticleTerrainSnapshot.capture(Vec3(0.5, 0.0, 0.5), 0.0, 4) { x, z ->
            if (x == 2 && z == 0) listOf(top(2.0, 3.0, 4.0)) else emptyList()
        }
        assertEquals(ParticleFloorHit(4.0, true, true), snapshot.floorAt(Vec3(1.25, 0.0, 0.0), 0.25, 0.0, 1.0))
        assertEquals(ParticleFloorHit(2.0, true, true), snapshot.floorAt(Vec3(0.75, 0.0, 0.0), 0.25, 0.0, 1.0))
        assertEquals(ParticleFloorHit(0.0, true, false), snapshot.floorAt(Vec3(0.25, 0.0, 0.0), 0.25, 0.0, 1.0))
        assertEquals(ParticleFloorHit(5.0, true, true), snapshot.floorAt(Vec3(1.5, 0.0, 0.0), 0.25, 5.0, 1.0))
    }

    @Test
    fun sampledWaveSegmentsClearTheFiveStepSlope() {
        val origin = Vec3(0.5, 0.0, 0.5)
        for (yaw in listOf(0.0, 0.4537, 2.11)) {
            fun toWorld(p: Vec3) = origin.add(
                p.x * cos(yaw) + p.z * sin(yaw),
                p.y,
                -p.x * sin(yaw) + p.z * cos(yaw),
            )
            val snapshot = ParticleTerrainSnapshot.capture(origin, yaw, 21) { x, z ->
                val height = x.coerceIn(0, 5).toDouble()
                listOf(ParticleTerrainTop(x.toDouble(), z.toDouble(), x + 1.0, z + 1.0, height))
            }
            val wave = List(128) { i ->
                val a = 2 * PI * i / 128
                val point = Vec3(18.0 * cos(a), 0.0, 18.0 * sin(a))
                val hit = snapshot.floorAt(point, 1.34, 0.0, 1.5)
                assertTrue(hit.complete && hit.hasSurface)
                point.add(0.0, hit.y + 0.13, 0.0)
            }
            for (i in wave.indices) {
                for (sample in 0..8) {
                    val point = toWorld(wave[i].lerp(wave[(i + 1) % wave.size], sample / 8.0))
                    // Check the whole 0.82-block-wide band, including uphill from each sample.
                    val ground = kotlin.math.floor(point.x + 0.41).coerceIn(0.0, 5.0)
                    assertTrue(point.y - ground > 0.05)
                }
            }
        }
    }

    @Test
    fun snapshotsCopyBoxesAndMarkMissingProtrusionSourcesAndBounds() {
        var reads = 0
        val boxes = mutableListOf(top(15.5, 17.0, 8.0))
        val origin = Vec3(15.5, 0.0, 0.5)
        val known = ParticleTerrainSnapshot.capture(origin, 0.0, 0) { x, z ->
            reads++
            if (x == 16 && z == 0) boxes else emptyList()
        }
        val captureReads = reads
        boxes.clear()
        assertEquals(ParticleFloorHit(8.0, true, true), known.peak(0.0))
        assertEquals(captureReads, reads)
        assertFalse(known.peak(0.51).complete)

        val missing = ParticleTerrainSnapshot.capture(origin, 0.0, 3) { x, _ ->
            if (x >= 16) null else emptyList()
        }
        assertEquals(ParticleFloorHit(0.0, false, false), missing.peak(0.0))
        assertEquals(ParticleFloorHit(-2.0, true, false), missing.floorAt(Vec3(-1.5, 0.0, 0.0), 0.1, -2.0))
        assertFalse(missing.floorAt(Vec3(-1.5, 0.0, 0.0), 0.1, -2.0, 0.95).complete)
    }

    @Test
    fun rejectsInvalidRangesBeforeReadingColumns() {
        val unreachable = ParticleTerrainColumns { _, _ -> error("unexpected read") }
        assertFailsWith<IllegalArgumentException> { ParticleTerrainSnapshot.capture(Vec3.ZERO, 0.0, Int.MAX_VALUE, unreachable) }
        assertFailsWith<IllegalArgumentException> { ParticleTerrainSnapshot.capture(Vec3.ZERO, Double.NaN, 4, unreachable) }
        assertFailsWith<IllegalArgumentException> {
            ParticleTerrainSnapshot.capture(Vec3(Double.POSITIVE_INFINITY, 0.0, 0.0), 0.0, 4, unreachable)
        }
        val snapshot = ParticleTerrainSnapshot.capture(Vec3.ZERO, 0.0, 1) { _, _ -> emptyList() }
        assertFailsWith<IllegalArgumentException> { snapshot.peak(Double.NaN) }
        assertFailsWith<IllegalArgumentException> { snapshot.floorAt(Vec3.ZERO, 1.0, 0.0, Double.MAX_VALUE) }
    }

    private fun top(minX: Double, maxX: Double, y: Double) = ParticleTerrainTop(minX, 0.0, maxX, 1.0, y)
}
