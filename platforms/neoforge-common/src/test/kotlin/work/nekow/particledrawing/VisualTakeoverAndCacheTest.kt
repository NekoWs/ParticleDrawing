package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.LightCachePolicy
import work.nekow.particledrawing.core.client.RenderParticle
import work.nekow.particledrawing.core.client.completionLedgerEndMs
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 接管与缓存的两条语义：track 只接管位置，外观仍由寿命曲线逐帧驱动；
 * 动态光版本变化立刻重查，世界光变化用分摊超时兜住。
 */
class VisualTakeoverAndCacheTest {

    // 位置 / 外观接管

    private val id = UUID.randomUUID()
    private val particle = RenderParticle(id, Vec3.ZERO, Color.WHITE, 1f, false, 0, 20)
    private val engine = ClientParticleEngine().also {
        val field = ClientParticleEngine::class.java.getDeclaredField("particles").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(it) as MutableMap<UUID, RenderParticle>)[id] = particle
    }

    @Test
    fun `track 只接管位置：外观仍归寿命曲线管`() {
        particle.takePosition()
        assertTrue(particle.takeover.hasPosition, "位置归直写管：分批缓动与速度积分要让位")
        assertFalse(particle.takeover.hasAppearance, "外观不该被一起接管，否则尺寸曲线会冻结在出生那一帧")
    }

    @Test
    fun `动画直写同时接管位置与最终外观`() {
        engine.updateParticleDirect(id, Vec3.ZERO, Color.WHITE, 1f, false, 0)
        particle.takePosition()
        assertTrue(particle.takeover.hasPosition)
        assertTrue(particle.takeover.hasAppearance)
    }

    @Test
    fun `组程序写入基础外观后寿命曲线恢复采样`() {
        engine.updateParticleDirect(id, Vec3.ZERO, Color.WHITE, 1f, false, 0)
        engine.applyProgramFrame(id, Vec3.ZERO, 1f, 1f, 1f, 1f, 1f)
        assertTrue(particle.takeover.hasPosition)
        assertFalse(particle.takeover.hasAppearance)
    }

    @Test
    fun `交还接管权后两者都清掉（缓动或速度重新接手）`() {
        engine.updateParticleDirect(id, Vec3.ZERO, Color.WHITE, 1f, false, 0)
        engine.setVelocity(id, 0.0, 1.0, 0.0)
        assertFalse(particle.takeover.hasPosition)
        assertFalse(particle.takeover.hasAppearance)
    }

    // 光照缓存

    @Test
    fun `动态光版本一变就重查，与超时无关`() {
        val now = 1_000_000_000L
        val due = now + LightCachePolicy.REFRESH_NANOS
        assertTrue(
            LightCachePolicy.shouldQuery(true, blockChanged = false, lightVersionChanged = true, dueNanos = due, nowNanos = now),
            "光源移动/销毁/关掉：下一帧就得恢复正确亮度",
        )
        assertFalse(
            LightCachePolicy.shouldQuery(true, blockChanged = false, lightVersionChanged = false, dueNanos = due, nowNanos = now),
            "什么都没变就复用缓存（5w 粒子不能每帧全量查）",
        )
    }

    @Test
    fun `方块变了立刻重查，没有缓存也重查`() {
        val now = 5_000L
        val due = now + LightCachePolicy.REFRESH_NANOS
        assertTrue(LightCachePolicy.shouldQuery(true, blockChanged = true, lightVersionChanged = false, dueNanos = due, nowNanos = now))
        assertTrue(LightCachePolicy.shouldQuery(false, blockChanged = false, lightVersionChanged = false, dueNanos = 0L, nowNanos = now))
    }

    @Test
    fun `世界光变化：到点重查，且重查时刻按粒子散开`() {
        val now = 10_000_000L
        val due = now - 1L
        assertTrue(
            LightCachePolicy.shouldQuery(true, blockChanged = false, lightVersionChanged = false, dueNanos = due, nowNanos = now),
            "超时到点必须重查，否则插了火把/昼夜变化的片元永远不变",
        )

        val span = LightCachePolicy.REFRESH_NANOS
        val offsets = (0 until 64).map { LightCachePolicy.jitterNanos(it * 7919) }
        assertTrue(offsets.all { it >= 0L && it < span }, "抖动必须落在 [0, 周期) 内")
        assertTrue(offsets.distinct().size > 32, "不同粒子应错开到期时刻（否则同帧几万次查询）")

        val nextDue = LightCachePolicy.nextDueNanos(now, 12345)
        assertTrue(nextDue >= now + span && nextDue < now + 2 * span, "下次重查落在 [周期, 2×周期) 内")
    }

    // 完成账本

    @Test
    fun `账本取最晚终点：指令、表达式时长、变量缓动三者取大`() {
        assertEquals(-1L, completionLedgerEndMs(-1L, expressionMode = false, expressionEndMs = -1L, varEaseEnds = emptyList()))
        assertEquals(400L, completionLedgerEndMs(400L, expressionMode = false, expressionEndMs = -1L, varEaseEnds = emptyList()))
        assertEquals(400L, completionLedgerEndMs(400L, expressionMode = false, expressionEndMs = -1L, varEaseEnds = listOf(250L)))
        assertEquals(900L, completionLedgerEndMs(400L, expressionMode = false, expressionEndMs = -1L, varEaseEnds = listOf(900L, 350L)))
    }

    @Test
    fun `表达式模式只看表达式自己的时长，不认不生效的糖指令`() {
        // 表达式组里糖指令不执行，不作为完成标记
        assertEquals(-1L, completionLedgerEndMs(400L, expressionMode = true, expressionEndMs = -1L, varEaseEnds = emptyList()))
        // 表达式自己给了有限时长时取它
        assertEquals(600L, completionLedgerEndMs(400L, expressionMode = true, expressionEndMs = 600L, varEaseEnds = emptyList()))
        // 变量缓动照样并进来
        assertEquals(600L, completionLedgerEndMs(-1L, expressionMode = true, expressionEndMs = 350L, varEaseEnds = listOf(600L)))
    }
}

