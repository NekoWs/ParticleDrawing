package work.nekow.particledrawing

import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.core.client.ParticleFrustumBounds
import work.nekow.particledrawing.core.client.ParticleRenderEffects
import kotlin.test.Test
import kotlin.test.assertEquals

class TrailVisibilityTest {
    private class View : Frustum(Matrix4f(), Matrix4f()), ParticleFrustumBounds {
        var checks = 0
        override fun `pd$intersectBounds`(
            minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double,
        ): Int {
            checks++
            return if (isVisible(AABB(minX, minY, minZ, maxX, maxY, maxZ))) -2 else 0
        }
    }

    @Test fun `头部入镜可直接接受，出镜仍检查尾迹与宽度`() {
        val view = View()
        val fallback = Frustum(Matrix4f(), Matrix4f())
        val effect = ParticleRenderEffects(ParticleRenderOptions(trailTicks = 4), Vec3.ZERO)
        fun checkAt(x: Double, visible: Boolean, checks: Int) {
            view.checks = 0
            assertEquals(visible, effect.visibleInFrustum(view, x, 0.0, 0.0, 0.5f))
            assertEquals(checks, view.checks)
            assertEquals(visible, effect.visibleInFrustum(fallback, x, 0.0, 0.0, 0.5f))
        }
        checkAt(0.0, true, 1)
        checkAt(8.0, true, 2)
        repeat(5) { effect.record(8.0, 0.0, 0.0) }
        checkAt(8.0, false, 2)
        checkAt(1.25, true, 2)
    }
}
