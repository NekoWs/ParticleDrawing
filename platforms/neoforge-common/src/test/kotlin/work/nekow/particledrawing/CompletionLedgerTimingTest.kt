package work.nekow.particledrawing

import work.nekow.particledrawing.api.GroupClock
import work.nekow.particledrawing.core.client.completionLedgerEndMs
import work.nekow.particledrawing.core.server.AnimationScheduler
import work.nekow.particledrawing.core.server.ServerProgramCompletion
import work.nekow.particledrawing.core.server.ServerProgramDelivery
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 完成账本的两条时效语义：走完的缓动终点要留到上报那一次，纯变量组不会错过上报；
 * 缓动重定向把账本往后挪之后旧任务不再收走这个组。
 */
class CompletionLedgerTimingTest {

    /** 兜底余量（`ServerProgramCompletion` 里的常量）：排任务时额外加在后面。 */
    private val fallbackMargin = 20

    @BeforeTest
    fun setUp() {
        ServerProgramCompletion.clearAll()
        AnimationScheduler.clearAll()
    }

    @AfterTest
    fun tearDown() {
        ServerProgramCompletion.clearAll()
        AnimationScheduler.clearAll()
    }

    @Test
    fun `走完的缓动终点留账到上报，纯变量组不会错过信号`() {
        // 缓动 20 tick 走完，账本终点 20；上报要等 +1 tick（桥接余量），那一 tick 缓动已经不在表里
        val activeEases = emptyList<Long>()
        assertEquals(20L, completionLedgerEndMs(-1L, expressionMode = true, expressionEndMs = -1L,
            varEaseEnds = activeEases, completedVarEndMs = 20L), "缓动摘掉后终点仍在账本上")
        assertEquals(-1L, completionLedgerEndMs(-1L, expressionMode = true, expressionEndMs = -1L,
            varEaseEnds = activeEases), "没有留账就是空的")
    }

    @Test
    fun `留账的终点与指令、表达式取最晚，且不超过后来重定向的新终点`() {
        assertEquals(60L, completionLedgerEndMs(30L, expressionMode = false, expressionEndMs = -1L,
            varEaseEnds = listOf(60L), completedVarEndMs = 20L))
        assertEquals(60L, completionLedgerEndMs(-1L, expressionMode = true, expressionEndMs = 35L,
            varEaseEnds = emptyList(), completedVarEndMs = 60L))
    }

    @Test
    fun `重定向后旧兜底不再触发`() {
        val group = UUID.randomUUID()
        var fired = 0
        // 登记：账本还剩 20 tick → 兜底排在 20 + 20
        ServerProgramCompletion.onComplete(group, UUID.randomUUID(), fallbackTicks = 20) { fired++ }
        // 缓动被重定向：账本往后挪到 44 tick → 兜底重排到 44 + 20（旧任务应失效）
        ServerProgramCompletion.rescheduleFallback(group, fallbackTicks = 44)

        repeat(20 + fallbackMargin + 1) { AnimationScheduler.tick() }   // 走过旧兜底时刻
        assertEquals(0, fired, "旧兜底不能在重排后把这次登记吃掉")

        repeat(24 + 1) { AnimationScheduler.tick() }                    // 走到新兜底时刻
        assertEquals(1, fired, "最后一次登记照常兜底，且只触发一次")

        repeat(10) { AnimationScheduler.tick() }
        assertEquals(1, fired)
    }

    @Test
    fun `累计延迟超过 Int 游戏刻后销毁和兜底不会提前`() {
        val group = UUID.randomUUID()
        val dimension = UUID.randomUUID()
        val now = AnimationScheduler.currentTick()
        val clock = GroupClock().apply { onProgramStart(now) }
        val future = Int.MAX_VALUE + 110L
        val delay = clock.ticksFromNow(future * 50, now)
        AnimationScheduler.scheduleOwned(dimension, delay, group) { error("提前销毁") }
        ServerProgramCompletion.retire(group, dimension, 2, delay)
        assertEquals(now + future, AnimationScheduler.nextDueTick())
        AnimationScheduler.cancelOwned(group)
        assertEquals(now + future + fallbackMargin, AnimationScheduler.nextDueTick())
        ServerProgramCompletion.rescheduleFallback(group, delay + 50)
        assertEquals(now + future + 50 + fallbackMargin, AnimationScheduler.nextDueTick())
    }

    @Test
    fun `十万次重定向只留一个兜底且撤销不影响同组的延迟出生`() {
        val group = UUID.randomUUID()
        val dimension = UUID.randomUUID()
        var spawned = 0
        AnimationScheduler.scheduleOwned(dimension, 3, group) { spawned++ }
        ServerProgramCompletion.onComplete(group, dimension, Int.MAX_VALUE) { error("提前完成") }
        AnimationScheduler.tick()
        repeat(100_000) { ServerProgramCompletion.rescheduleFallback(group, 100_000 + it) }
        assertEquals(2, AnimationScheduler.pendingCount())
        ServerProgramCompletion.cancel(group)
        assertEquals(1, AnimationScheduler.pendingCount())
        repeat(2) { AnimationScheduler.tick() }
        assertEquals(1, spawned)
        assertEquals(0, AnimationScheduler.pendingCount())
    }

    @Test
    fun `旧终点在途回报和异维度回报不能提前销毁组`() {
        val group = UUID.randomUUID()
        val dimension = UUID.randomUUID()
        val player = UUID.randomUUID()
        val other = UUID.randomUUID()
        var finished = 0
        ServerProgramDelivery.register(group, dimension, emptyList()) {}
        try {
            ServerProgramDelivery.markSent(group, player)
            ServerProgramCompletion.onComplete(group, dimension, 2) { finished++ }
            repeat(2) { AnimationScheduler.tick() }
            ServerProgramCompletion.rescheduleFallback(group, 4)
            ServerProgramCompletion.completeFromPlayer(group, player, dimension)
            repeat(4) { AnimationScheduler.tick() }
            ServerProgramCompletion.completeFromPlayer(group, player, UUID.randomUUID())
            ServerProgramCompletion.completeFromPlayer(group, other, dimension)
            assertEquals(0, finished)
            ServerProgramCompletion.completeFromPlayer(group, player, dimension)
            ServerProgramCompletion.completeFromPlayer(group, player, dimension)
            assertEquals(1, finished)
            assertEquals(0, AnimationScheduler.pendingCount())
        } finally {
            ServerProgramDelivery.clear(group)
        }
    }

    @Test
    fun `完成回调异常仍然保留退休任务`() {
        val group = UUID.randomUUID()
        val dimension = UUID.randomUUID()
        ServerProgramCompletion.onComplete(group, dimension, 10) { error("回调异常") }
        ServerProgramCompletion.retire(group, dimension, 3, 10)
        assertFailsWith<IllegalStateException> { ServerProgramCompletion.complete(group) }
        assertEquals(1, AnimationScheduler.pendingCount())
        AnimationScheduler.cancelOwned(group)
        assertEquals(0, AnimationScheduler.pendingCount())
    }

    @Test
    fun `同刻任务保持顺序并允许在回调中取消和重排`() {
        val world = UUID.randomUUID()
        val other = UUID.randomUUID()
        val owner = UUID.randomUUID()
        val events = mutableListOf<Int>()
        AnimationScheduler.scheduleOwned(other, 1, owner) { events += -1 }
        AnimationScheduler.scheduleOwned(world, 1, owner) {
            events += 1
            AnimationScheduler.cancelOwned(owner)
            AnimationScheduler.scheduleOwned(world, 0, owner) { events += 3 }
        }
        AnimationScheduler.scheduleOwned(world, 1, owner) { events += -2 }
        AnimationScheduler.schedule(world, 1) { events += 2 }
        AnimationScheduler.clearDimension(other)
        AnimationScheduler.tick()
        assertEquals(listOf(1, 2), events)
        AnimationScheduler.tick()
        assertEquals(listOf(1, 2, 3), events)
        assertEquals(0, AnimationScheduler.pendingCount())
    }

    @Test
    fun `客户端上报先到：兜底不再重复触发`() {
        val group = UUID.randomUUID()
        var fired = 0
        ServerProgramCompletion.onComplete(group, UUID.randomUUID(), fallbackTicks = 5) { fired++ }
        ServerProgramCompletion.complete(group)
        assertEquals(1, fired, "客户端上报即回调")

        repeat(5 + fallbackMargin + 5) { AnimationScheduler.tick() }
        assertEquals(1, fired, "上报之后兜底必须失效")
    }

    @Test
    fun `账本被立即赋值清空时兜底按立即到点排，不丢收尾`() {
        val group = UUID.randomUUID()
        var fired = 0
        ServerProgramCompletion.onComplete(group, UUID.randomUUID(), fallbackTicks = 40) { fired++ }
        // 调用方在账本变空时按 -1 重排（例如缓动被立即赋值取消）：兜底按 0 处理，仍要收尾
        ServerProgramCompletion.rescheduleFallback(group, fallbackTicks = -1)

        repeat(fallbackMargin + 1) { AnimationScheduler.tick() }
        assertEquals(1, fired, "已经登记的组不能因为账本变空就再也不收尾")
    }

    @Test
    fun `没登记过的组重排兜底是空操作`() {
        val existing = UUID.randomUUID()
        var completed = 0
        ServerProgramCompletion.onComplete(existing, UUID.randomUUID(), fallbackTicks = 50) { completed++ }
        ServerProgramCompletion.rescheduleFallback(UUID.randomUUID(), fallbackTicks = 3)
        repeat(30) { AnimationScheduler.tick() }
        assertEquals(0, completed)
        ServerProgramCompletion.complete(existing)
        assertEquals(1, completed)
    }
}
