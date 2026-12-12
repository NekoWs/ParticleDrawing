package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.client.ParticleInstanceDraws
import kotlin.test.Test
import kotlin.test.assertEquals

class ParticleInstanceBlockTest {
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
