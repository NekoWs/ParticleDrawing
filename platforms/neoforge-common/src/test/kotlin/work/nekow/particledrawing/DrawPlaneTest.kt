package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.Frames
import work.nekow.particledrawing.api.ParticleTextSampler
import kotlin.test.*

class DrawPlaneTest {
    private val center = Vec3(12.0, -11.5, 17.0)
    private val right = Vec3(-3.0, 0.0, 4.0)

    @Test
    fun `水平重载保留原求值顺序、字点顺序及方向校验`() {
        val samples = ParticleTextSampler.sample("HI", 128, 2.0)
        val horizontal = Draw.textPoints("HI", center, right, 128, 2.0)
        assertEquals(samples.map { center.add(-0.6 * it.x, it.y, 0.8 * it.x) }, horizontal)
        assertEquals(Draw.textPoints("HI", center, 128, 2.0), Draw.textPoints("HI", Frames.fixed(center), 128, 2.0))
        for (bad in listOf(Vec3.ZERO, Vec3(1.0, 1.0, 0.0), Vec3(Double.NaN, 0.0, 0.0))) {
            assertFailsWith<IllegalArgumentException> { Draw.textPoints("HI", center, bad, 128, 2.0) }
        }
        assertFailsWith<IllegalArgumentException> {
            Draw.textPoints("HI", Frames.fixed(Vec3(Double.NaN, 0.0, 0.0)), 128, 2.0)
        }
    }

    @Test
    fun `同一组字点可以铺在地面和倾斜平面`() {
        val wall = Draw.textPoints("HI", Vec3.ZERO, 128, 2.0)
        val floor = Frames.fixed(center, Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, -1.0))
        val tilted = Frames.fixed(center, Vec3(1.0, 1.0, 2.0))
        for (frame in listOf(floor, tilted)) {
            val points = Draw.textPoints("HI", frame, 128, 2.0)
            assertEquals(wall.size, points.size)
            for (i in points.indices) {
                assertTrue(frame.apply(wall[i]).distanceTo(points[i]) < 1e-12)
                assertEquals(0.0, points[i].subtract(center).dot(frame.forward), 1e-12)
            }
        }
        assertEquals(wall.map { center.add(it.x, 0.0, -it.y) }, Draw.textPoints("HI", floor, 128, 2.0))
    }
}
