package work.nekow.particledrawing

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import work.nekow.particledrawing.api.ProgramUpdates
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.SetProgramVarEasePayload
import work.nekow.particledrawing.core.network.SetProgramVarPayload
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProgramUpdatesTest {
    private val id = UUID.randomUUID()
    private val updates = ProgramUpdates()

    private fun replay(now: Long): List<CustomPacketPayload> = buildList { updates.replay(id, now, ::add) }

    @Test
    fun `热更新与声明共用变量上限且已有名字仍可重定向`() {
        val vars = (1..8191).associate { "k$it" to 0.0 }.toMutableMap()
        updates.checkName("live", vars)
        updates.record("live", "1", 0, null)
        updates.checkName("live", vars)
        updates.checkName("k1", vars)
        assertFailsWith<IllegalArgumentException> { updates.checkName("extra", vars) }
        updates.clear("live")
        vars["live"] = 0.0
        assertFailsWith<IllegalArgumentException> { updates.checkName("extra", vars) }
    }

    @Test
    fun `补发保留每个变量最后一次写入和依赖顺序`() {
        repeat(10000) { updates.record("speed", it.toString(), it.toLong(), null) }
        updates.record("radius", "speed * 2", 10000, null)
        assertEquals(listOf(SetProgramVarPayload(id, "speed", "9999"), SetProgramVarPayload(id, "radius", "speed * 2")), replay(10001))
        updates.clear("speed")
        assertEquals(listOf(SetProgramVarPayload(id, "radius", "speed * 2")), replay(10002))
    }

    @Test
    fun `重新进入从当前线性缓动值继续且不重复整段时间`() {
        updates.record("x", "20", 10, 0.0, 20)
        updates.record("x", "30", 20, 0.0, 10)
        assertEquals(listOf(
            SetProgramVarPayload(id, "x", "20"),
            SetProgramVarEasePayload(id, "x", "30", 250, EasingType.LINEAR),
        ), replay(25))
        assertEquals(listOf(SetProgramVarPayload(id, "x", "30")), replay(30))
        updates.record("x", "4", 31, 0.0)
        assertEquals(listOf(SetProgramVarPayload(id, "x", "4")), replay(32))
    }
}
