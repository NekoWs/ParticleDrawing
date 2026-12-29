package work.nekow.particledrawing

import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.core.client.ParticleFrustumBounds
import work.nekow.particledrawing.core.client.ParticleRenderEffects
import work.nekow.particledrawing.core.client.visibleBounds
import work.nekow.particledrawing.mixin.ParticleFrustumInvoker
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

    @Test fun `视锥钩子的返回类型与目标游戏一致`() {
        val parameters = Array(6) { java.lang.Double.TYPE }
        val game = Frustum::class.java.getDeclaredMethod("cubeInFrustum", *parameters)
        val shadow = ParticleFrustumInvoker::class.java.getDeclaredMethod(game.name, *parameters)
        assertEquals(game.returnType, shadow.returnType)
    }

    @Test fun `整数视锥保留边缘相交的包围盒`() {
        val view = object : Frustum(Matrix4f(), Matrix4f()), ParticleFrustumBounds {
            var result = 0
            override fun `pd$intersectBounds`(
                minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double,
            ) = result
        }
        for (result in listOf(-2, -1, 0, 1, 2, 3, 4, 5)) {
            view.result = result
            assertEquals(result < 0, view.visibleBounds(0.9, 0.0, 0.0, 1.1, 0.1, 0.1))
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
