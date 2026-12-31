package work.nekow.particledrawing

import work.nekow.particledrawing.light.LightOcclusion
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.light.SpotlightField
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.WorldBounds
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

class SpotlightFieldTest {
    private val down = Vec3(0.0, -1.0, 0.0)
    private val floor = WorldBounds(Vec3(-4.0, -5.0, -4.0), Vec3(4.0, -4.0, 4.0))
    private val spot = LightShape.spot(12.0, 25.0)

    private fun field(shape: LightShape, boxes: List<WorldBounds>, origin: Vec3 = Vec3.ZERO) =
        SpotlightField(shape, shape.range, 12, origin, LightOcclusion.from(boxes), true) {
            fail("阴影索引已有结果，不应回退到世界查询")
        }

    @Test fun `跨分支取最近的碰撞盒并遵守距离与切线边界`() {
        val boxes = List(20) {
            WorldBounds(Vec3(-1.0, -it - 2.0, -1.0), Vec3(1.0, -it - 1.0, 1.0))
        }
        val index = LightOcclusion.from(boxes.reversed())
        val hit = requireNotNull(index.firstHit(Vec3.ZERO, down, 24.0))
        assertEquals(1.0, hit.distance)
        assertSame(boxes.first(), hit.box)
        assertNull(index.firstHit(Vec3.ZERO, down, 0.99))
        assertNull(index.firstHit(Vec3(1.0, 0.0, 0.0), down, 24.0))
        assertNull(index.firstHit(Vec3.ZERO, down.scale(-1.0), 24.0))
        assertTrue(index.blocks(Vec3.ZERO, 0.0, -3.0, 0.0))
    }

    @Test fun `光柱和受光面共用遮挡且不跨台阶`() {
        val step = WorldBounds(Vec3(-0.4, -4.0, -1.0), Vec3(0.4, -2.0, 1.0))
        val f = field(spot, listOf(floor, step))
        assertEquals(2.0, f.sample(0.0, 0.0).length, 1e-8)
        assertTrue(f.sample(0.75, 0.0).length > 4.0)
        assertEquals(2, f.patches.size)
        for (patch in f.patches) {
            val y = patch.positions.first().y
            assertTrue(patch.positions.all { it.y == y })
            if (y < -3.0) {
                val center = patch.positions.size / 2
                assertEquals(0.0, patch.brightness[center])
                assertTrue(patch.brightness.any { it > 0.0 })
            }
        }
        assertEquals(4.0, field(spot, listOf(floor)).sample(0.0, 0.0).length, 1e-8)
    }

    @Test fun `远离世界原点的一度硬边光斑落在方块内部`() {
        val origin = Vec3(500000.13, 218.5, -800000.35)
        val block = WorldBounds(Vec3(500000.0, 213.0, -800001.0), Vec3(500001.0, 214.0, -800000.0))
        val f = field(LightShape.spot(12.0, 1.0, 1.0), listOf(block), origin)
        val patch = f.patches.single()
        assertTrue(patch.brightness.max() > 0.6)
        assertTrue(patch.positions.all { abs(it.x) < 0.11 && abs(it.z) < 0.11 && abs(it.y + 4.5) < 0.005 })
    }

    @Test fun `横向射灯投在墙面并在遮挡后停止`() {
        val wall = WorldBounds(Vec3(-3.0, -3.0, 4.0), Vec3(3.0, 3.0, 5.0))
        val f = field(spot.withDirection(0.0, 0.0), listOf(wall))
        assertTrue(f.patches.single().positions.all { it.z in 3.99..4.0 })
        assertEquals(4.0, f.sample(0.0, 0.0).length, 1e-8)
        val empty = field(spot.withDirection(0.0, 90.0), listOf(floor))
        assertTrue(empty.patches.isEmpty())
        assertEquals(spot.range, empty.sample(0.0, 0.0).length)
    }

    @Test fun `无阴影预算时只查束内距离且视角变化不重复查世界`() {
        var calls = 0
        val f = SpotlightField(spot, spot.range, 5, Vec3.ZERO, null, false) {
            calls++
            assertEquals(1.0, it.length(), 1e-8)
            3.0
        }
        assertTrue(f.patches.isEmpty())
        assertEquals(81, calls)
        for (i in -50..50) {
            assertEquals(3.0, f.sample(i / 50.0, 0.0).length, 1e-8)
        }
        assertEquals(0.0, f.sample(1.0, 0.0).density)
        assertEquals(81, calls)
    }
}
