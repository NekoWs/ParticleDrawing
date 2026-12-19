package work.nekow.particledrawing

import net.minecraft.resources.Identifier
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.core.client.OrientedQuadRenderState
import work.nekow.particledrawing.core.client.SceneParticleVertices
import work.nekow.particledrawing.core.client.SCENE_QUAD_PAGE_CAPACITY
import work.nekow.particledrawing.core.client.SceneBufferUsage
import work.nekow.particledrawing.core.client.SceneParticleOrder
import work.nekow.particledrawing.core.client.SceneQuadInstances
import work.nekow.particledrawing.core.client.SceneQuadStaging
import work.nekow.particledrawing.core.client.createSceneQuadInstances
import work.nekow.particledrawing.core.client.packSceneMaterial
import work.nekow.particledrawing.core.client.particleLayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SceneQuadPageTest {
    @Test fun `等宽粒子和宽度覆盖混排时层内顺序正确且清空后不沿用前帧宽度`() {
        val state = OrientedQuadRenderState(true)
        val batch = createSceneQuadInstances() as SceneQuadInstances
        val staging = SceneQuadStaging()
        val order = SceneParticleOrder()
        val id = Identifier.fromNamespaceAndPath("particledrawing", "test/width")
        val layer = particleLayer(id, true, false)
        try {
            for (overrides in listOf(mapOf(70 to 4f, 136 to 8f), mapOf(2 to 9f), emptyMap())) {
                order.reset(0.0, 0.0, 1.0)
                batch.begin(order, order.addDraw(true))
                repeat(150) { i ->
                    state.pendingWidth = overrides[i] ?: -1f
                    state.add(particleLayer(id, true, false), i.toFloat(), 0f, 0f, 0f, 0f, 0f, 1f,
                        0.25f, 0f, 1f, 0f, 1f, -1, 0)
                }
                state.buildLayer(layer, SceneParticleVertices(batch, ParticleSceneMaterial.NONE))
                val page = batch.packPage(IntArray(150) { it }, 0, 150, staging).asIntBuffer()
                repeat(150) { i ->
                    val offset = (page[i * 2] and 0x1FFFFFFF) * 4
                    assertEquals(i.toFloat(), Float.fromBits(page[offset]))
                    assertEquals(overrides[i] ?: 0.25f, Float.fromBits(page[offset + 8]))
                    assertEquals(0.25f, Float.fromBits(page[offset + 9]))
                }
                state.clear()
                assertTrue(state.isEmpty)
            }
        } finally {
            batch.close()
            staging.close()
        }
    }

    @Test fun `高峰之间保留缓冲，持续低负载或闲置时才释放`() {
        val use = SceneBufferUsage()
        use.record(900000, 1048576, 50)
        use.record(10000, 1048576, 160)
        assertFalse(use.expired(169))
        assertTrue(use.expired(170))
        use.record(262144, 1048576, 200)
        assertFalse(use.expired(319))
        use.record(16, 262144, 319)
        assertFalse(use.expired(320))
        assertTrue(use.expired(439))
    }

    @Test fun `混合记录在单页和跨页时都按排序槽位寻址并支持复用`() {
        val batch = createSceneQuadInstances() as SceneQuadInstances
        val order = SceneParticleOrder()
        val capacity = SCENE_QUAD_PAGE_CAPACITY
        val staging = SceneQuadStaging()
        val lengths = intArrayOf(16, 32, 28, 28, 20)
        val materials = Array(17) { ParticleSceneMaterial(depthFade = it / 16f) }
        try {
            val small = batch.pageWordLimit(65536, Long.MAX_VALUE)
            val large = batch.pageWordLimit(262144, Long.MAX_VALUE)
            assertEquals(65536 * 4, small)
            assertEquals(small, batch.pageWordLimit(131071, Long.MAX_VALUE))
            assertEquals(small, batch.pageWordLimit(262144, 2L * 1024 * 1024 - 1))
            assertEquals(32 * 1024 * 1024 / 4, batch.pageWordLimit(Int.MAX_VALUE.toLong(), Long.MAX_VALUE))
            for (count in listOf(0, capacity + 1, 5, capacity, capacity * 2 + 7)) {
                order.reset(0.0, 0.0, 1.0)
                batch.begin(order, order.addDraw(true))
                for (i in 0 until count) {
                    val kind = i % lengths.size
                    batch.material(materials[i % materials.size], i % 4, i % 3 == 0)
                    when (kind) {
                        0 -> batch.sprite(i.toFloat(), 0f, 0f, 0f, 0f, 0f, 1f, 1f, 1f, 0f, 1f, 0f, 1f, i, i)
                        1 -> repeat(4) { batch.addVertex(i.toFloat(), 0f, 0f).setColor(i).setUv2(i, 0) }
                        else -> {
                            val words = IntArray(lengths[kind]) { i }
                            words[0] = i.toFloat().toRawBits()
                            words[3] = kind
                            batch.ribbon(words, 0)
                        }
                    }
                }
                // 排在第一页的图元可能位于原始记录的最后，复用的索引数组还可能有多余的尾项。
                val indices = IntArray(count + 1) { count - 1 - it }
                if (count == 0) {
                    batch.upload(indices, 0, staging)
                    continue
                }
                assertEquals(count, batch.quadsPerPage(large))
                if (count > capacity * 2) assertEquals(capacity, batch.quadsPerPage(small))
                fun verifyPage(pageSize: Int, first: Int) {
                    val end = minOf(count, first + pageSize)
                    val page = batch.packPage(indices, first, end, staging).asIntBuffer()
                    var size = ((end - first) * 2 + 3) and -4
                    for (slot in first until end) {
                        val i = indices[slot]
                        val kind = i % lengths.size
                        val h = (slot - first) * 2
                        val at = (page[h] and 0x1FFFFFFF) * 4
                        assertEquals(i % 3 == 0, page[h] < 0)
                        assertEquals(i % 4, (page[h] ushr 29) and 3)
                        assertEquals(packSceneMaterial(materials[i % materials.size]), page[h + 1])
                        assertEquals(kind, page[at + 3])
                        assertEquals(i.toFloat().toRawBits(), page[at + if (kind == 1) 4 else 0])
                        assertEquals(i, page[at + if (kind == 0) 11 else lengths[kind] - 1])
                        size += lengths[kind]
                    }
                    assertEquals(size, page.remaining())
                }
                for (pageSize in setOf(batch.quadsPerPage(small), batch.quadsPerPage(large))) {
                    for (first in 0 until count step pageSize) verifyPage(pageSize, first)
                }
            }
        } finally {
            batch.close()
            staging.close()
        }
    }
}
