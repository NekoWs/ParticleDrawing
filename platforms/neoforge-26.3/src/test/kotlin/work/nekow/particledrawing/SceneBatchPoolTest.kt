package work.nekow.particledrawing

import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.core.client.SceneParticleQuads.Batch
import work.nekow.particledrawing.core.client.SceneParticleQuads.BatchPool
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class SceneBatchPoolTest {
    private fun key(n: Int) = Batch(ParticleSceneMaterial(emission = n / 100f), false, false)

    @Test fun `不同提交顺序仍然取回原图层且不会同时使用同一份缓冲`() {
        val pool = BatchPool<Any>()
        val states = List(21) { Any() }
        for (i in states.indices) pool.put(key(i), states[i], 1L)
        for (i in states.indices.reversed()) assertSame(states[i], pool.take(key(i)))
        assertNull(pool.take(key(0)))
    }

    @Test fun `材质变化时按归还顺序复用并释放闲置和超量缓冲`() {
        val pool = BatchPool<Int>()
        repeat(40) { pool.put(key(it), it, it.toLong()) }
        assertEquals(0, pool.take(key(50)))
        pool.trim(122L)
        assertEquals(3, pool.take(key(50)))
        assertEquals(28, generateSequence { pool.take(key(50)) }.count())
        pool.put(key(0), 0, 125L)
        pool.clear()
        assertNull(pool.take(key(0)))
    }
}
