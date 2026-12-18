package work.nekow.particledrawing

import work.nekow.particledrawing.core.server.ParticleVisibilityManager
import work.nekow.particledrawing.core.server.ServerParticleSources
import work.nekow.particledrawing.core.network.RecipeOperation
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceVisibilityTest {
    @Test
    fun `可见性撤销清掉永不消失的粒子但保留有限尾迹`() {
        assertEquals(RecipeOperation.REMOVE, ServerParticleSources.revocationOperation(false, -1))
        assertEquals(RecipeOperation.REMOVE, ServerParticleSources.revocationOperation(true, 30))
        assertEquals(RecipeOperation.STOP, ServerParticleSources.revocationOperation(false, 30))
    }

    @Test
    fun `撤销只影响当前维度已收到来源且不再可见的玩家`() {
        val ids = List(5) { UUID(0, it.toLong()) }
        val online = ids.take(4).associateWith { it.leastSignificantBits.toInt() }
        val sent = hashSetOf(ids[0], ids[1], ids[2], ids[4])
        val revoked = mutableListOf<Int>()
        repeat(2) {
            ServerParticleSources.revokeHidden(sent, online, { it == 1 }) { revoked += it }
        }
        assertEquals(listOf(0, 2), revoked.sorted())
        assertEquals(setOf(ids[1], ids[4]), sent)
        assertTrue(sent.add(ids[0]))
        ServerParticleSources.revokeHidden(sent, online, { true }) { error("visible") }
        assertEquals(setOf(ids[0], ids[1], ids[4]), sent)
    }

    @Test
    fun `视距快照包含三维球面边界`() {
        val view = ParticleVisibilityManager.View(3.0, 64.0, -2.0, 32.0 * 32.0)
        assertTrue(view.contains(3.0, 96.0, -2.0))
        assertFalse(view.contains(3.0, 96.0, -1.99))
        assertTrue(view.contains(-29.0, 64.0, -2.0))
        assertFalse(view.contains(3.0, 64.0, -34.01))
    }
}
