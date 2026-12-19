package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.client.ParticleTickList
import work.nekow.particledrawing.core.client.RenderParticle
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ParticleTickListTest {
    private fun particle(id: Int) = RenderParticle(UUID(0, id.toLong()), Vec3.ZERO, Color.WHITE, 1f, false, 0, 20)
    private val list = ParticleTickList()
    private fun batch(limit: Int) = buildList { list.batch(limit) { add(it) } }
    private fun all() = buildList { list.forEach { add(it) } }

    @Test fun `压缩不跳过游标且加入新粒子不延后正在进行的轮次`() {
        val p = List(9, ::particle)
        p.take(6).forEach(list::add)
        assertEquals(p.take(2), batch(2))
        list.remove(p[0])
        list.remove(p[2])
        list.remove(p[5])
        p.drop(6).forEach(list::add)
        assertEquals(listOf(p[3], p[4], p[1], p[6]), batch(4))
        assertEquals(listOf(p[7], p[8]), batch(2))
        assertEquals(listOf(p[1], p[3], p[4], p[6], p[7], p[8]), all())
        list.clear()
        assertTrue(p.all { it.tickSlot == -1 })
        assertTrue(batch(2).isEmpty())
        list.add(p[0])
        assertEquals(p.take(1), batch(2))
    }

    @Test fun `持续追加也能轮回开头且同刻不重复`() {
        val fixed = List(4, ::particle)
        fixed.forEach(list::add)
        assertEquals(fixed.take(2), batch(2))
        repeat(4) { list.add(particle(10 + it)) }
        assertEquals(fixed.drop(2), batch(2))
        repeat(4) { list.add(particle(20 + it)) }
        assertEquals(fixed.take(2), batch(2))
    }

    @Test fun `同号替换和随机增删始终只遍历存活项`() {
        val random = Random(721)
        val live = linkedMapOf<Int, RenderParticle>()
        repeat(600) {
            repeat(12) {
                val id = random.nextInt(192)
                live.remove(id)?.let(list::remove)
                if (random.nextBoolean()) live[id] = particle(id).also(list::add)
            }
            val limit = random.nextInt(0, 127)
            val visit = batch(limit)
            assertEquals(minOf(live.size, limit), visit.size)
            assertEquals(visit.size, visit.toSet().size)
            assertTrue(visit.all { live[it.id().leastSignificantBits.toInt()] === it })
            assertEquals(live.values.toList(), all())
        }
        live.values.forEach(list::remove)
        assertEquals(0, list.size)
        assertTrue(all().isEmpty())
    }
}
