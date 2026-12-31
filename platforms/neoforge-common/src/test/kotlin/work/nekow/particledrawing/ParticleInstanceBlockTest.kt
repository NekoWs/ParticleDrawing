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
