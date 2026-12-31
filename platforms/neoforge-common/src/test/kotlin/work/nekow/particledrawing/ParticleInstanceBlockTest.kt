package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.client.ParticleInstanceDraws
import work.nekow.particledrawing.util.VisualMath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParticleInstanceBlockTest {
    @Test
    fun motionOnlyUpdatesMatchFullRecordsAcrossPageSizesAndCellBoundaries() {
        val origin = Vec3(0.0, 256.0, 0.0)
        val from = doubleArrayOf(8.0, 260.0, 7.0, -0.0, 255.0, -128.0, 127.999, 258.0, -0.0)
        val to = doubleArrayOf(0.0, 0.0, 0.0, Double.MIN_VALUE, 262.0, 128.0, -0.0, 260.0, -1.0)
        val colors = FloatArray(12) { it / 15f }
        val point = ParticleInstanceDraws.Sample().apply { uv.set(0f, 0f, 1f, 1f) }
        fun fill(block: ParticleInstanceDraws.Block, initial: Boolean) {
            for (i in 1..2) {
                val j = i * 3
                point.from.set(from[j], from[j + 1], from[j + 2])
                fun end(k: Int) = if (initial) from[k] else from[k] + (to[k] - from[k])
                point.to.set(end(j), end(j + 1), end(j + 2))
                val half = colors[i * 4 + 3] * VisualMath.EDITOR_TO_MC_SCALE
                point.width0 = half; point.width1 = half; point.height0 = half; point.height1 = half
                point.color0.set(colors[i * 4], colors[i * 4 + 1], colors[i * 4 + 2], 1f)
                point.color1.set(point.color0)
                block.includeBounds(point)
                block.append(point, origin)
            }
        }
        for (capacity in listOf(128, 512)) {
            ParticleInstanceDraws.Block(capacity).use { updated ->
                ParticleInstanceDraws.Block(capacity).use { reference ->
                    fill(updated, true)
                    fill(reference, false)
                    val prior = updated.revision
                    assertTrue(updated.rewriteMotion(from, to, colors, 1, origin, point))
                    assertEquals(reference.bytes(), updated.bytes())
                    assertTrue(updated.revision > prior)
                    val crossed = from.copyOf().apply { this[6] = 128.0 }
                    assertFalse(updated.rewriteMotion(crossed, to, colors, 1, origin, point))
                }
            }
        }
    }

    @Test
    fun directTexelsReconstructEveryWordAndReleaseTheFormatOnReuse() {
        val point = ParticleInstanceDraws.Sample().apply { uv.set(0f, 0f, 1f, 1f) }
        val origin = Vec3.ZERO
        val widths = floatArrayOf(-0f, 0f, Float.MIN_VALUE, 1f, 1e-8f, 0.6f, Float.MAX_VALUE)
        val count = 513
        val from = DoubleArray(count * 3) { if (it % 2 == 0) 0.0 else -0.0 }
        val to = DoubleArray(count * 3) { if (it % 3 == 0) -0.0 else it * 0.0625 }
        val colors = FloatArray(count * 4)
        ParticleInstanceDraws.Block(1024).use { page ->
            ParticleInstanceDraws.Block(1024).use { full ->
                repeat(5) { pass ->
                    val prior = page.revision
                    page.reset()
                    full.reset()
                    assertTrue(page.revision > prior)
                    assertFalse(page.directTexels)
                    if (pass % 2 == 1) {
                        point.width0 = 7f
                        point.height0 = 2f
                        page.append(point, origin)
                        assertEquals(128, page.bytes().remaining())
                        assertEquals(2f, page.bytes().getFloat(28))
                        return@repeat
                    }
                    page.beginDirectPage()
                    val motion = pass == 2
                    for (i in 0 until count) {
                        val j = i * 3
                        point.from.set(from[j], from[j + 1], from[j + 2])
                        fun end(k: Int) = from[k] + (to[k] - from[k])
                        point.to.set(end(j), end(j + 1), end(j + 2))
                        val start = widths[i % widths.size]
                        val finish = if (motion) start else widths[(i + 1) % widths.size]
                        colors[4 * i + 3] = start
                        val half = start * VisualMath.EDITOR_TO_MC_SCALE
                        point.width0 = half
                        point.height0 = half
                        point.width1 = half + (finish * VisualMath.EDITOR_TO_MC_SCALE - half)
                        point.height1 = point.width1
                        point.color0.set(-0f, i / 1024f, 1f, 1f)
                        if (motion) point.color1.set(point.color0)
                        else point.color1.set(Float.MIN_VALUE, 0f, 1f + (1e-8f - 1f), 1f)
                        full.append(point, origin)
                        if (motion) {
                            point.from.set(7.0, 8.0, 9.0)
                            point.to.set(point.from)
                        }
                        page.includeBounds(point)
                        page.append(point, origin)
                    }
                    if (motion) {
                        assertTrue(page.rewriteMotion(from, to, colors, 0, origin, point))
                        assertEquals((-0f).toRawBits(), page.bytes().getInt(12))
                        assertEquals(0, page.bytes().getInt(28))
                        assertEquals(0, page.bytes().getInt(16))
                    }
                    val compact = page.bytes()
                    val reference = full.bytes()
                    assertEquals(count * 64, compact.remaining())
                    assertEquals(count * 128, reference.remaining())
                    for (i in 0 until count) {
                        fun word(n: Int) = compact.getInt(i * 64 + n * 4)
                        val decoded = intArrayOf(
                            word(0), word(1), word(2), word(3), word(4), word(5), word(6), word(3),
                            word(7), word(7), (-1f).toRawBits(), 0, word(8), word(9), word(10), word(11),
                            0, 0, 1f.toRawBits(), 1f.toRawBits(), word(12), word(13), word(14), word(15),
                            0, 0, 0, 0, 0, 0, 0, 0,
                        )
                        for (bits in decoded) assertEquals(reference.int, bits)
                    }
                }
            }
        }
        ParticleInstanceDraws.Block().use { small ->
            small.beginDirectPage()
            assertFalse(small.directTexels)
            assertEquals(ParticleInstanceDraws.BLOCK_BYTES, small.bytes().remaining())
        }
    }


    @Test
    fun instanceRecordsSurviveGrowthCopyAndReuse() {
        val page = ParticleInstanceDraws.CAPACITY
        val stride = ParticleInstanceDraws.BLOCK_BYTES / page
        val sample = ParticleInstanceDraws.Sample()
        ParticleInstanceDraws.Block(page * 4).use { block ->
            repeat(2) { pass ->
                block.reset()
                val count = 2 * page + 1
                repeat(count) { i ->
                    sample.from.set(i.toDouble() + pass, 2.0, 3.0)
                    sample.color0.set(0f, 0f, 1f, i / 512f)
                    sample.uvGridCell = i + 7
                    block.append(sample, Vec3.ZERO)
                }
                assertEquals(count, block.count)
                val data = block.bytes()
                assertEquals(count * stride, data.remaining())
                repeat(count) { i ->
                    assertEquals((i + pass).toFloat(), data.getFloat(i * stride))
                    assertEquals(i / 512f, data.getFloat(i * stride + 60))
                    assertEquals((i + 7).toFloat(), data.getFloat(i * stride + 112))
                }
                ParticleInstanceDraws.Block().use { copy ->
                    copy.appendRecord(block, page)
                    copy.appendRecord(block, page * 2)
                    val bytes = copy.bytes()
                    assertEquals((page + pass).toFloat(), bytes.getFloat(0))
                    assertEquals((page * 2 + pass).toFloat(), bytes.getFloat(stride))
                }
            }
        }
    }
}
