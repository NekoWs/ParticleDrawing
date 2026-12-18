package work.nekow.particledrawing

import work.nekow.particledrawing.api.GroupClock
import work.nekow.particledrawing.command.v2.GroupActions.Action
import work.nekow.particledrawing.command.v2.ProgramCommands
import work.nekow.particledrawing.core.easing.EasingType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 组时间轴换算：作者游标（`delay` 累加的毫秒）→ 程序时刻（客户端 `now` 域）。
 *
 * 同一 tick 内连续录制算一次会话，delay 依次排开；跨 tick 追加则从追加那一刻重新起算。
 */
class GroupClockTest {

    private val anchorTick = 1_000L

    /** 首次全量下发（程序起点）。 */
    private fun armed(): GroupClock = GroupClock().apply { onProgramStart(anchorTick) }

    @Test
    fun `长时间运行后追加指令和销毁仍按当前游戏刻计算`() {
        val clock = armed()
        val elapsed = 30L * 86400 * 20
        val now = anchorTick + elapsed
        val start = clock.programTime(250, now)
        assertEquals(elapsed * 50 + 250, start)
        assertEquals(5, clock.ticksFromNow(start, now))
        assertEquals(15, clock.ticksFromNow(clock.programTime(250, now) + 500, now))
        val veryLate = anchorTick + 3 * elapsed
        assertEquals(10, clock.ticksFromNow(clock.programTime(500, veryLate), veryLate))
    }

    @Test
    fun `累计 delay 超过 32 位后跨会话仍从当前刻追加`() {
        val clock = armed()
        val cursor = 90L * 86_400_000
        assertEquals(cursor, clock.programTime(cursor, anchorTick))
        clock.onEmit(anchorTick, cursor)
        val now = anchorTick + 4_000_000_000L
        val at = clock.programTime(cursor + 500, now)
        assertEquals(200_000_000_500L, at)
        assertEquals(10, clock.ticksFromNow(at, now))
        clock.beginAppend(now)
        assertEquals(at, clock.programTime(500, now))
    }

    @Test
    fun `追加命令只校验本段的 delay 和持续时间`() {
        val state = ProgramCommands.State(true, 0L, false, emptySet(), emptySet())
        val fade = ProgramCommands.Step(Action.FadeIn(10, EasingType.LINEAR))
        val delay = ProgramCommands.Step(Action.Delay(5))
        val next = ProgramCommands.validate(listOf(delay, fade), state)
        assertEquals(250L, next.cursor)
        assertFailsWith<IllegalArgumentException> {
            ProgramCommands.validate(listOf(ProgramCommands.Step(Action.Delay(Int.MAX_VALUE / 50)), fade), state)
        }
    }

    @Test
    fun `建组时录制的指令按绝对游标下发`() {
        val clock = armed()
        assertEquals(0, clock.programTime(0, anchorTick))
        assertEquals(250, clock.programTime(250, anchorTick))
        clock.onEmit(anchorTick, 250)
        assertEquals(5, clock.ticksFromNow(250, anchorTick), "250ms = 5 tick")
    }

    @Test
    fun `运行中追加的 delay 从现在起算，不被已运行时长吞掉`() {
        val clock = armed()
        clock.onEmit(anchorTick, 0) // 建组时录完（游标停在 0）

        val later = anchorTick + 100 // 跑了 100 tick = 5000ms
        val at = clock.programTime(50, later) // delay(1) → 游标 50

        assertEquals(5050, at, "delay(1) 应该是「现在 + 1 tick」，而不是落在程序起点附近")
        assertEquals(5000, clock.elapsedMs(later))
        assertEquals(1, clock.ticksFromNow(at, later), "服务端销毁要按相对 now 排")
    }

    @Test
    fun `同一 tick 内连续录制属于一次会话，延迟依次累加`() {
        val clock = armed()
        clock.onEmit(anchorTick, 0)

        val later = anchorTick + 100
        val first = clock.programTime(250, later)
        clock.onEmit(later, 250)
        val second = clock.programTime(500, later)
        clock.onEmit(later, 500)
        val third = clock.programTime(750, later)

        assertEquals(5250, first)
        assertEquals(5500, second)
        assertEquals(5750, third, "同一会话里逐块 delay 必须是阶梯，不能都堆在同一时刻")
    }

    @Test
    fun `下一次会话以会话结束时的游标为基准`() {
        val clock = armed()
        clock.onEmit(anchorTick, 0)

        // 第一段追加：跑了 100 tick，作者游标 0 → 500
        val t1 = anchorTick + 100
        clock.programTime(250, t1)
        clock.onEmit(t1, 250)
        clock.programTime(500, t1)
        clock.onEmit(t1, 500)

        // 第二段追加：又跑了 50 tick（=2500ms），作者游标 500 → 750
        val t2 = t1 + 50
        val at = clock.programTime(750, t2)
        assertEquals(7750, at, "7500（已运行）+ 250（本段 delay）")
        assertEquals(5, clock.ticksFromNow(at, t2))
    }

    @Test
    fun `新的命令从当前播放时刻计算延迟`() {
        val clock = armed()
        clock.onEmit(anchorTick, 250)
        val now = anchorTick + 20
        clock.beginAppend(now)
        assertEquals(1_100, clock.programTime(100, now))
        clock.onEmit(now, 100)
        clock.beginAppend(now)
        assertEquals(1_050, clock.programTime(50, now))
    }

    @Test
    fun `全量重发后时间轴从新的起点重算`() {
        val clock = armed()
        clock.onEmit(anchorTick, 0)
        val t1 = anchorTick + 100
        clock.programTime(500, t1)
        clock.onEmit(t1, 500)

        // 成员变化触发全量重发：程序在 t2 重新 arm，游标继续累积
        val t2 = t1 + 20
        clock.onProgramStart(t2)
        val at = clock.programTime(750, t2)

        assertEquals(250, at, "重发即新的程序起点，本会话的 delay 从 0 起算")
        assertEquals(750, clock.elapsedMs(t2 + 15), "已运行时长跟着新的起点走")
    }

    @Test
    fun `已经过期的销毁时刻按 1 tick 排，不排 0`() {
        val clock = armed()
        clock.onEmit(anchorTick, 0)
        val later = anchorTick + 100
        assertEquals(1, clock.ticksFromNow(0, later))
        assertEquals(1, clock.ticksFromNow(-5000, later))
    }
}
