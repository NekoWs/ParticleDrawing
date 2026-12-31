@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.program.AnimInstruction as Ins
import work.nekow.particledrawing.animation.program.InstructionTime
import work.nekow.particledrawing.animation.program.PivotRef
import work.nekow.particledrawing.animation.program.ProgramReplay
import work.nekow.particledrawing.api.OscillationChannel
import work.nekow.particledrawing.api.OscillationWave
import work.nekow.particledrawing.animation.program.ratioAt
import work.nekow.particledrawing.core.client.ClientAnimationProgramManager
import work.nekow.particledrawing.core.easing.EasingType
import java.util.UUID
import kotlin.math.PI
import kotlin.test.*

class ProgramReplayTest {
    private val linear = EasingType.LINEAR
    private val x = Vec3(1.0, 0.0, 0.0)
    private val y = Vec3(0.0, 1.0, 0.0)

    // 测试直接驱动正式槽位代码，省去 Minecraft 实例、网络与渲染。
    private class Client {
        private val manager = ClientAnimationProgramManager
        private val type = manager.javaClass.declaredClasses.single { it.simpleName == "Program" }
        private val stateType = manager.javaClass.declaredClasses.single { it.simpleName == "PState" }
        private val particle = stateType.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(0f, 0f, 0f, 1f, 1f, Vec3(1.0, 0.0, 0.0), 1f)
        private val id = UUID.randomUUID()
        private val p = type.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(UUID.randomUUID(), listOf(id), Vec3.ZERO, 0L, 0L, hashMapOf(id to particle), null)
        private val append = manager.javaClass.getDeclaredMethod("addInstruction", type, Ins::class.java).apply { isAccessible = true }
        private val tick = manager.javaClass.getDeclaredMethod("advanceSlots", type, Long::class.javaPrimitiveType).apply { isAccessible = true }
        fun add(instructions: List<Ins>) = instructions.forEach { append.invoke(manager, p, it) }
        fun at(now: Long) { tick.invoke(manager, p, now) }
        fun field(name: String, obj: Any = p): Any? = obj.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(obj)
        val rotation get() = field("rel", particle) as Vec3
        val size get() = (field("slots") as List<*>).size
    }

    private fun replay(raw: List<Ins>, now: Long) = ProgramReplay().apply {
        append(raw + List(8) { Ins.FadeIn(0, 0, linear) }, now)
    }.snapshot(now)

    @Test
    fun `旧三角波保留浮点顺序，新波形在前后半周期镜像且有限周期恢复原值`() {
        val half = 237
        val rng = java.util.Random(8257)
        for (cycles in listOf(-7, -1, 0, 1, 12)) {
            val old = Ins.Pulse(0, 1.675f, half, cycles)
            val combined = Ins.Oscillate(0, 1.675f, half, cycles, OscillationChannel.BOTH, OscillationWave.TRIANGLE)
            repeat(2048) {
                val at = if (it < 1024) it.toLong() else rng.nextLong().ushr(1)
                val phase = (at % (half * 2L)).toFloat() / half
                val tri = if (phase <= 1f) phase else 2f - phase
                val expected = if (cycles >= 0 && at / (half * 2L) >= cycles) 1f else 1f + (1.675f - 1f) * tri
                assertEquals(expected.toRawBits(), old.ratioAt(at).toRawBits())
                assertEquals(expected.toRawBits(), combined.ratioAt(at).toRawBits())
            }
        }
        for (w in OscillationWave.entries) {
            val ins = Ins.Oscillate(0, 2f, 100, 2, OscillationChannel.SIZE, w)
            assertEquals(1f, ins.ratioAt(0))
            assertEquals(2f, ins.ratioAt(100))
            assertEquals(1f, ins.ratioAt(200))
            assertEquals(1f, ins.ratioAt(425))
            assertEquals(ins.ratioAt(25), ins.ratioAt(175))
            val quarter = when (w) {
                OscillationWave.TRIANGLE -> 1.25f
                OscillationWave.SINE -> 1.1464466f
                OscillationWave.SMOOTH -> 1.15625f
            }
            assertEquals(quarter, ins.ratioAt(25), 1e-6f)
        }
    }

    @Test
    fun `单通道覆盖另一通道继续，停止或补挂不会复活旧周期`() {
        val old = Ins.Pulse(0, 2f, 1000, -1)
        val size = Ins.Oscillate(250, 3f, 100, 1, OscillationChannel.SIZE, OscillationWave.SINE)
        val distance = Ins.Oscillate(900, 0.5f, 100, -1, OscillationChannel.DISTANCE, OscillationWave.SMOOTH)
        val raw = listOf(old, size, distance, Ins.StopContinuous(950))
        val live = Client().apply { add(raw) }
        for (t in listOf(0L, 100, 249, 250, 350, 449, 450, 680, 899, 900, 929, 950, 1000, 2100)) {
            live.at(t)
            val late = Client().apply { add(replay(raw, t)); at(t) }
            val jump = Client().apply { add(raw); at(t) }
            for (c in listOf(live, late, jump)) {
                assertEquals(if (t < 250) old.ratioAt(t) else size.ratioAt(t - 250), c.field("pulseMul"), "size at $t")
                assertEquals(if (t < 900) old.ratioAt(t) else distance.ratioAt(minOf(950L, t) - 900),
                    c.field("pulseDistance"), "distance at $t")
                assertEquals(950L, c.field("instructionEndMs"), "停止指令也有时间点")
                if (t >= 950) assertEquals(0, c.size)
            }
        }
    }

    @Test
    fun `后写通道覆盖较早排队的预约，完成后不恢复预约`() {
        val raw = listOf(
            Ins.Pulse(1000, 3f, 100, -1),
            Ins.Oscillate(0, 0.5f, 200, 1, OscillationChannel.DISTANCE, OscillationWave.TRIANGLE),
        )
        for (history in listOf(raw, replay(raw, 500), replay(raw, 1100))) {
            val client = Client().apply { add(history); at(500); at(1100) }
            assertEquals(3f, client.field("pulseMul"))
            assertEquals(1f, client.field("pulseDistance"))
            assertEquals(400L, client.field("instructionEndMs"))
        }
    }

    @Test
    fun `固定种子交错覆盖、停播与持续追加的实时通道和晚入一致`() {
        val rng = java.util.Random(102387)
        val replay = ProgramReplay()
        val live = Client()
        val raw = mutableListOf<Ins>()
        repeat(240) { step ->
            val now = step * 50
            val start = now + rng.nextInt(4) * 50
            val next = when (rng.nextInt(7)) {
                0 -> Ins.Pulse(start, 1.5f, 200, -1)
                1 -> Ins.StopContinuous(start)
                else -> Ins.Oscillate(start, rng.nextFloat() * 2, 50 + rng.nextInt(20) * 25, rng.nextInt(4) - 1,
                    OscillationChannel.entries[rng.nextInt(3)], OscillationWave.entries[rng.nextInt(3)])
            }
            raw += next
            val add = listOf(next)
            replay.append(add, now.toLong())
            live.add(add)
            for (t in listOf(now.toLong(), now + 29L)) {
                live.at(t)
                val late = Client().apply { add(replay.snapshot(t)); at(t) }
                val direct = Client().apply { add(raw); at(t) }
                for (name in listOf("pulseMul", "pulseDistance", "instructionEndMs")) {
                    assertEquals(direct.field(name), live.field(name), "live $name at $t")
                    assertEquals(direct.field(name), late.field(name), "late $name at $t")
                }
            }
        }
        assertTrue(replay.snapshot(13000).size < 16)
    }

    @Test
    fun `十万次持续追加不会保留已完成动作或重复旋转`() {
        val server = ProgramReplay()
        val client = Client()
        repeat(10_000) { tick ->
            val t = tick * 50
            val batch = listOf(
                Ins.Translate(t, x, 0, linear), Ins.RotateOnce(t, y, 0.001, 0, linear),
                Ins.FadeIn(t, 50, linear), Ins.ScaleTo(t, 2f, 0, linear),
                Ins.MoveEach(t, 0.5f, 0, linear), Ins.Recolor(t, 1f, 0f, 0f, 1f, 50, linear),
                Ins.BindPivot(t, PivotRef.Fixed(y)), Ins.Pulse(t, 1.2f, 50, 1),
                Ins.FadeOut(t, 50, linear), Ins.MovePath(t, listOf(x, x.add(y)), 0, linear),
            )
            server.append(batch, t.toLong())
            client.add(batch)
            client.at(t.toLong())
            assertTrue(client.size <= 1)
        }
        server.maintain(600_000)
        val snapshot = server.snapshot(600_000)
        assertTrue(snapshot.size < 16, "重放仅保留终态，实际 ${snapshot.size}")
        val late = Client().apply { add(snapshot); at(600_000) }
        client.at(600_000)
        for (c in listOf(client, late)) {
            assertEquals(0, c.size)
            assertEquals(1f, c.field("pulseMul"))
            assertEquals(2f, c.field("scaleMul"))
            assertEquals(5000f, c.field("driftScale"))
            assertEquals(Vec3(10000.0, 10000.0, 0.0), c.field("pathOffset"))
            assertEquals(500_050L, c.field("instructionEndMs"))
        }
        assertTrue(client.rotation.distanceTo(late.rotation) < 1e-8)
    }

    @Test
    fun `多轴旋转按顺序组合且保留未完成的角度差`() {
        val batch = listOf(
            Ins.RotateOnce(0, y, PI / 2, 500, linear),
            Ins.RotateOnce(500, x, PI / 2, 500, linear),
        )
        val p = Client().apply { add(batch); at(0); at(250) }
        assertEquals(kotlin.math.sqrt(0.5), p.rotation.x, 1e-8)
        p.at(500)
        assertEquals(-1.0, p.rotation.z, 1e-8)
        p.at(1000)
        val late = Client().apply { add(replay(batch, 1000)); at(1000) }
        assertTrue(late.rotation.distanceTo(y) < 1e-8)
        assertTrue(p.rotation.distanceTo(late.rotation) < 1e-8)
        assertEquals(0, p.size)
    }

    @Test
    fun `同轴自转累计相位并在停止后允许重启`() {
        val client = Client()
        val server = ProgramReplay()
        repeat(2000) {
            val now = it * 50
            val batch = listOf(Ins.Spin(now, y, 0.0000001))
            client.add(batch)
            client.at(now.toLong())
            server.append(batch, now.toLong())
        }
        assertEquals(1, client.size)
        val snapshot = server.snapshot(100_000)
        assertTrue(snapshot.size < 8)
        val late = Client().apply { add(snapshot) }
        assertEquals(-1L, late.field("instructionEndMs"), "纯自转没有完成时刻")
        val stop = listOf(Ins.StopContinuous(100_000), Ins.Spin(100_050, x, 0.001))
        for (p in listOf(client, late)) { p.add(stop); p.at(100_000); p.at(100_100) }
        assertEquals(1, client.size)
        assertTrue(client.rotation.distanceTo(late.rotation) < 1e-8)
    }

    @Test
    fun `同轴自转和瞬时旋转反复交替追加仍然可合并`() {
        val server = ProgramReplay()
        val client = Client()
        repeat(2048) { i ->
            val t = i * 50
            val batch = listOf(Ins.Spin(t, y, 1e-7), Ins.RotateOnce(t, y, 1e-4, 0, linear),
                Ins.RotateOnce(t, Vec3.ZERO, 1e-3, 0, linear))
            server.append(batch, t.toLong())
            client.add(batch)
            client.at(t.toLong())
        }
        val snapshot = server.snapshot(120_000)
        assertTrue(snapshot.size < 8, "实际保留 ${snapshot.size} 条")
        client.at(120_000)
        val late = Client().apply { add(snapshot); at(120_000) }
        assertTrue(client.rotation.distanceTo(late.rotation) < 1e-8)
        assertEquals(client.field("instructionEndMs"), late.field("instructionEndMs"))
    }

    @Test
    fun `反复覆盖长动作只保留最长截止时间且不修改已排队的补发分片`() {
        val server = ProgramReplay()
        server.append(List(3) { Ins.FadeIn(0, 50, linear) }, 0)
        val queued = server.snapshot(0).subList(0, 3)
        repeat(4096) {
            server.append(listOf(Ins.FadeIn(it, 900_000, linear), Ins.FadeIn(it, 0, linear)), it.toLong())
        }
        assertEquals(3, queued.size)
        server.maintain(500_000)
        val snapshot = server.snapshot(500_000)
        // 不足八条的小批次允许留到下一次清理，过去的截止标记不能越积越多。
        assertTrue(snapshot.size < 8)
        assertEquals(1, snapshot.count { it is Ins.MoveEach })
        val client = Client().apply { add(snapshot); at(500_000) }
        assertEquals(0, client.size)
        assertEquals(904_095L, client.field("instructionEndMs"))
    }

    @Test
    fun `大路径按点数提前折叠并在停止追加后释放`() {
        val server = ProgramReplay()
        val batch = List(3) { Ins.MovePath(0, List(8192) { if (it == 0) x else y }, 100, linear) }
        server.append(batch, 0)
        assertEquals(3, server.snapshot(0).size)
        server.maintain(2000)
        val snapshot = server.snapshot(2000)
        assertTrue(snapshot.none { it is Ins.MovePath })
        val client = Client().apply { add(snapshot); at(2000) }
        assertEquals(y.subtract(x).scale(3.0), client.field("pathOffset"))
        assertEquals(100L, client.field("instructionEndMs"))
    }

    @Test
    fun `压缩后保留高位并保留被覆盖的最长终点`() {
        val writer = InstructionTime()
        val start = 90L * 86_400_000
        val batch = buildList {
            writer.appendTo(this, Ins.FadeIn(0, 800, linear), start)
            repeat(50) { writer.appendTo(this, Ins.FadeIn(0, 50, linear), start + 50) }
        }
        val client = Client().apply { add(replay(batch, start + 100)); at(start + 100) }
        assertEquals(start + 800, client.field("instructionEndMs"))
        client.add(buildList { writer.appendTo(this, Ins.Translate(0, x, 100, linear), start + 400) })
        client.at(start + 350)
        assertEquals(Vec3.ZERO, client.field("pathOffset"))
        client.at(start + 450)
        assertEquals(x.scale(0.5), client.field("pathOffset"))
    }

    @Test
    fun `预约顺序屏障与已经停止的脉冲不会被压缩翻转`() {
        val raw = listOf(
            Ins.Translate(4000, x, 0, linear), Ins.Translate(0, y, 0, linear), Ins.Translate(0, y.scale(-1.0), 0, linear),
            Ins.ScaleBy(4000, 8f, 0, linear), Ins.ScaleBy(0, 1f, 0, linear),
            Ins.Pulse(0, 2f, 1000, -1), Ins.StopContinuous(500),
            Ins.Pulse(2000, 3f, 200, -1), Ins.StopContinuous(1000),
        )
        for (instructions in listOf(raw, replay(raw, 3000))) {
            val c = Client().apply { add(instructions); at(3000); at(4500) }
            assertEquals(Vec3.ZERO, c.field("pathOffset"))
            assertEquals(1f, c.field("scaleMul"))
            assertEquals(1.5f, c.field("pulseMul"))
            assertEquals(4000L, c.field("instructionEndMs"))
        }
    }

    @Test
    fun `多段重叠重着色保留全部未完成的贡献`() {
        val raw = listOf(
            Ins.Recolor(0, 1f, 0f, 0f, 1f, 1000, linear),
            Ins.Recolor(0, 0f, 1f, 0f, 1f, 1000, linear),
            Ins.Recolor(0, 0f, 0f, 1f, 1f, 1000, linear),
        )
        for (instructions in listOf(raw, replay(raw, 500))) {
            val c = Client().apply { add(instructions); at(500) }
            val rc = checkNotNull(c.field("recolor"))
            assertEquals(0.25f, c.field("fromR", rc))
            assertEquals(0.5f, c.field("fromG", rc))
            assertEquals(1f, c.field("b", rc))
            assertEquals(0, c.size)
        }
    }
}
