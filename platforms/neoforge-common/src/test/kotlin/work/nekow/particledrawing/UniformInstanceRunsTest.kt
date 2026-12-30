package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.client.ParticleInstanceDraws
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Blend
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Block
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.CpuPages
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.DrawConsumer
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Frame
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Material
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Sample
import work.nekow.particledrawing.core.client.UniformInstanceRuns
import work.nekow.particledrawing.platform.minecraftId
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UniformInstanceRunsTest {
    @Test
    fun chooseOnlySupportedAlignedBlocks() {
        fun select(bytes: Int, alignment: Int = 256) =
            UniformInstanceRuns.select(bytes.toLong(), alignment) { true }
        assertEquals(128, select(0))
        assertEquals(128, select(16_384))
        assertEquals(128, select(32_767))
        assertEquals(256, select(32_768))
        assertEquals(512, select(65_536))
        assertEquals(512, select(98_304))
        assertEquals(4096, select(1_048_575))
        assertEquals(8192, select(1_048_576))
        assertEquals(8192, select(Int.MAX_VALUE))
        assertEquals(8192, UniformInstanceRuns.select(0xffff_ffffL, 16) { true })
        assertEquals(128, select(-1))
        assertEquals(128, select(1_048_576, 0))
        assertEquals(128, select(1_048_576, 384))
        assertEquals(128, select(1_048_576, 32_768))
    }

    @Test
    fun rejectFailedProgramsAndAlwaysKeepTheOriginal() {
        val attempts = mutableListOf<Int>()
        assertEquals(2048, UniformInstanceRuns.select(4_194_304, 256) { attempts += it; it == 2048 })
        assertEquals(listOf(8192, 4096, 2048), attempts)
        attempts.clear()
        assertEquals(128, UniformInstanceRuns.select(65_536, 16) { attempts += it; false })
        assertEquals(listOf(512, 256), attempts)
        assertEquals(128, UniformInstanceRuns.select(16_384, 256) { error("No optional program") })
    }

    private class Pages(count: Int) : AutoCloseable {
        val frame = Frame(Vec3.ZERO, -1f, 0f, 0f, 0f)
        val material = Material(minecraftId("particledrawing", "test"), null, Blend.OPAQUE)
        val arena = CpuPages()
        val blocks = List(count) { Block().also(arena::add) }
        val draws = mutableListOf<Pair<Int, Int>>()
        val consumer = DrawConsumer { _, first, _, _, size -> draws.add(first.pageIndex to size) }

        fun DrawConsumer.page(i: Int, size: Int = 128, m: Material = material, f: Frame = frame) {
            draw(m, blocks[i], f, null, size)
        }

        override fun close() {
            arena.close()
            blocks.forEach { it.close() }
        }
    }

    @Test
    fun bindingFitsEveryCulledTailWithoutPaddingEachPage() {
        for (pages in listOf(2, 4, 8, 16, 32, 64)) {
            val range = pages * 16_384
            for (n in 1..140) {
                val bytes = 16_384 * n
                val dynamic = UniformInstanceRuns.arenaBytes(bytes, range, seeds = false)
                val seeds = UniformInstanceRuns.arenaBytes(bytes, range, seeds = true)
                assertTrue(dynamic >= bytes && dynamic < bytes + range)
                assertTrue(seeds in bytes.toLong()..dynamic)
                if (n == 1 || n % pages <= 1) assertEquals(bytes.toLong(), seeds)
                if (n > 1) assertTrue((n - 2) * 16_384L + range <= dynamic)
                for (i in 0 until n step pages) {
                    val size = if (n - i == 1) 16_384 else range
                    assertTrue(i * 16_384L + size <= seeds)
                }
            }
        }
    }

    @Test
    fun fullRunsTailAndMultipleDeviceLimits() {
        Pages(782).use { p ->
            with(p) {
                for (capacity in listOf(128, 256, 512, 4096, 8192)) {
                    draws.clear()
                    UniformInstanceRuns { capacity }.collect(consumer) { target ->
                        for (i in blocks.indices) target.page(i, minOf(128, 100_000 - i * 128))
                    }
                    assertEquals((100_000 + capacity - 1) / capacity, draws.size)
                    assertEquals(100_000, draws.sumOf { it.second })
                    draws.forEachIndexed { index, (page, count) ->
                        assertEquals(index * capacity / 128, page)
                        assertEquals(minOf(100_000 - index * capacity, capacity), count)
                    }
                }
            }
        }
    }

    @Test
    fun independentPipelineLimitsCanFallbackAndRecoverInOneArena() {
        Pages(12).use { p ->
            with(p) {
                val small = material.copy(blend = Blend.ALPHA)
                val medium = material.copy(blend = Blend.ADDITIVE)
                val runs = UniformInstanceRuns { m ->
                    when (m.blend) {
                        Blend.OPAQUE -> 8192
                        Blend.ALPHA -> 128
                        Blend.ADDITIVE -> 256
                    }
                }
                runs.collect(consumer) { target ->
                    for (i in 0..2) target.page(i)
                    for (i in 3..4) target.page(i, m = small)
                    for (i in 5..8) target.page(i, m = medium)
                    target.page(9)
                    target.page(10, 1)
                    target.page(11)
                }
                assertEquals(listOf(0 to 384, 3 to 128, 4 to 128, 5 to 256, 7 to 256, 9 to 129, 11 to 128), draws)
                draws.clear()
                runs.collect(consumer) { target -> for (i in 0..11) target.page(i) }
                assertEquals(listOf(0 to 1536), draws)
            }
        }
    }

    @Test
    fun wideDrawNeverIndexesPastTheOriginalOrderTable() {
        val frame = Frame(Vec3.ZERO, -1f, 0f, 0f, 0.25f)
        val data = ByteBuffer.allocate(ParticleInstanceDraws.FRAME_BYTES)
        val sorted = IntArray(128) { 127 - it }
        frame.write(data, sorted, 128)
        assertEquals(544, data.remaining())
        assertEquals(1f, data.getFloat(28))
        sorted.forEachIndexed { i, slot -> assertEquals(slot, data.getInt(32 + i * 4)) }
        frame.write(data.clear(), null, 8192)
        assertEquals(544, data.remaining())
        assertEquals(0f, data.getFloat(28))
        assertEquals(0.25f, data.getFloat(24))
    }

    @Test
    fun doNotCrossCullingHolesSparseTailsMaterialsFramesOrArenas() {
        Pages(9).use { p ->
            with(p) {
                Pages(10).use { other ->
                    val runs = UniformInstanceRuns { error("No join is legal") }
                    runs.collect(consumer) { target ->
                        target.page(0)
                        target.page(2, 17)
                        target.page(3)
                        target.page(4, m = material.copy())
                        target.page(5)
                        target.page(6, f = frame.copy())
                        target.page(7)
                        target.draw(material, other.blocks[8], frame, null, 128)
                    }
                    assertEquals(listOf(0, 2, 3, 4, 5, 6, 7, 8), draws.map { it.first })
                    assertEquals(17, draws[1].second)
                }
            }
        }
    }

    @Test
    fun preserveSortedOrderAndDropPendingWorkAfterFailure() {
        Pages(5).use { p ->
            with(p) {
                val seen = arrayListOf<Int>()
                val runs = UniformInstanceRuns { 8192 }
                assertFailsWith<IllegalStateException> {
                    runs.collect(consumer) { target ->
                        target.page(0)
                        error("cancelled")
                    }
                }
                val alpha = material.copy(blend = Blend.ALPHA)
                val indices = intArrayOf(5, 4)
                runs.collect(DrawConsumer { m, block, frame, order, count ->
                    consumer.draw(m, block, frame, order, count)
                    order?.let { seen += it.first() }
                }) { target ->
                    target.page(0)
                    target.page(1)
                    target.draw(alpha, blocks[2], frame, indices, 2)
                    indices[0] = 11
                    target.draw(alpha, blocks[2], frame, indices, 1)
                    target.page(3)
                    target.page(4, 1)
                }
                assertEquals(listOf(0 to 256, 2 to 2, 2 to 1, 3 to 129), draws)
                assertEquals(listOf(5, 11), seen)
            }
        }
    }

    @Test
    fun physicalRecordsStayContiguousAcrossPageBoundaries() {
        Pages(65).use { p ->
            val point = Sample()
            repeat(8193) { i ->
                point.from.set(i.toDouble(), 0.0, 0.0)
                point.color1.set(1f, 0f, i / 8192f, 1f)
                p.blocks[i / 128].append(point, Vec3.ZERO)
            }
            val bytes = p.arena.bytes(16_384)
            assertTrue(bytes.remaining() >= 8193 * 128)
            for (i in listOf(0, 127, 128, 511, 512, 8191, 8192)) {
                assertEquals(i.toFloat(), bytes.getFloat(i * 128))
                assertEquals(i / 8192f, bytes.getFloat(i * 128 + 88))
            }
        }
    }
}
