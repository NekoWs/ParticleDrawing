@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import work.nekow.particledrawing.core.network.StreamCodec
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleMorphSlot
import work.nekow.particledrawing.animation.morph.MorphSpec
import work.nekow.particledrawing.animation.morph.MorphSpace
import work.nekow.particledrawing.animation.program.AnimInstruction
import work.nekow.particledrawing.animation.program.InstructionTime
import work.nekow.particledrawing.animation.program.PivotRef
import work.nekow.particledrawing.animation.program.finiteDurationMs
import work.nekow.particledrawing.api.OscillationChannel
import work.nekow.particledrawing.api.OscillationWave
import work.nekow.particledrawing.api.Orient
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.AnimationProgramAppendPayload
import work.nekow.particledrawing.core.network.AnimationProgramCodecs
import work.nekow.particledrawing.core.network.AnimationProgramPayload
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 编排动画指令流的编解码，以及旋转轴心在指令形状上的体现。
 *
 * 轴心是程序级状态：由 [AnimInstruction.BindPivot] 绑定一次，之后所有旋转/缩放类指令都绕它算，
 * 所以 [AnimInstruction.Spin] / [AnimInstruction.RotateOnce] 没有轴心字段，线上也不带轴心。
 *
 * 「先绑定轴心再旋转」是运行期程序求值的语义，本文件只压编解码与指令形状，不覆盖它。
 */
class AnimationProgramInstructionTest {

    private val sample = listOf(
        AnimInstruction.FadeIn(0, 20, EasingType.LINEAR),
        AnimInstruction.FadeOut(500, 20, EasingType.EASE_OUT),
        AnimInstruction.Recolor(0, 1f, 0.5f, 0.25f, 1f, 10, EasingType.EASE_IN),
        AnimInstruction.ScaleBy(0, 2f, 10, EasingType.LINEAR),
        AnimInstruction.Translate(0, Vec3(1.0, 2.0, 3.0), 10, EasingType.LINEAR),
        AnimInstruction.RotateOnce(50, Vec3(0.0, 1.0, 0.0), 1.5, 20, EasingType.EASE_IN_OUT),
        AnimInstruction.MovePath(0, listOf(Vec3.ZERO, Vec3(1.0, 0.0, 0.0)), 10, EasingType.LINEAR),
        AnimInstruction.Spin(100, Vec3(0.0, 1.0, 0.0), 0.02),
        AnimInstruction.Pulse(0, 1.5f, 10, -1),
        AnimInstruction.Oscillate(20, 0.75f, 50, 7, OscillationChannel.DISTANCE, OscillationWave.SINE),
        AnimInstruction.StopContinuous(200),
        AnimInstruction.BindPivot(0, PivotRef.Fixed(Vec3(4.0, 5.0, 6.0))),
        AnimInstruction.BindPivot(0, PivotRef.FollowEntity(UUID.randomUUID(), Vec3(0.0, 1.0, 0.0), local = true)),
        AnimInstruction.BindPivot(0, PivotRef.Movable(Vec3(1.0, 2.0, 3.0), Vec3(0.5, 0.0, 0.0), Orient.VELOCITY)),
        AnimInstruction.Expression(0, "pos=entity.p.pos"),
        AnimInstruction.Expression(30, "pos.x=1;pos.y=2;pos.z=3;", 1000, local = true),
        AnimInstruction.MoveEach(0, 0.35f, 12, EasingType.EASE_OUT),
        AnimInstruction.ScaleTo(0, 0.01f, 12, EasingType.EASE_IN_OUT),
        AnimInstruction.Morph(50, 32, "vec3(i, t, 0)", control1 = "vec3(3, 1, 0)", spec = MorphSpec(dynamicSlots = true)),
        AnimInstruction.Morph(
            100, 2, "", spec = MorphSpec(easing = "in_out_cubic"),
            slots = listOf(ParticleMorphSlot(Vec3(0.5, 64.25, -2.125)), ParticleMorphSlot(Vec3(10000.01, 65.0, 0.0))),
        ),
    )

    @Test
    fun `旧脉冲仍为第八号标签，新周期指令只追加在形变之后`() {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            AnimInstruction.Pulse(5, 1.75f, 500, -1).write(buf)
            assertEquals(8, buf.readVarInt())
            assertEquals(5, buf.readVarInt())
            assertEquals(1.75f, buf.readFloat())
            assertEquals(500, buf.readVarInt())
            assertEquals(-1, buf.readVarInt())
            assertEquals(0, buf.readableBytes())
            for (channel in OscillationChannel.entries) for (wave in OscillationWave.entries) {
                val ins = AnimInstruction.Oscillate(25, 2f, 100, 3, channel, wave)
                assertEquals(15, ins.type.ordinal)
                ins.write(buf)
                assertEquals(ins, AnimInstruction.read(buf))
                assertEquals(600, ins.finiteDurationMs())
                assertNull(ins.copy(cycles = -1).finiteDurationMs())
            }
            for ((channel, wave) in listOf(-1 to 0, 3 to 0, 0 to -1, 0 to 3)) {
                buf.clear()
                buf.writeVarInt(15)
                buf.writeVarInt(0)
                buf.writeFloat(1.5f)
                buf.writeVarInt(50)
                buf.writeVarInt(1)
                buf.writeVarInt(channel)
                buf.writeVarInt(wave)
                assertFailsWith<IllegalArgumentException> { AnimInstruction.read(buf) }
            }
            val base = AnimInstruction.Oscillate(0, 1f, 100, 1, OscillationChannel.SIZE, OscillationWave.SINE)
            assertFailsWith<IllegalArgumentException> { base.copy(peakRatio = Float.NaN) }
            assertFailsWith<IllegalArgumentException> { base.copy(halfPeriodMs = 0) }
            assertFailsWith<IllegalArgumentException> { base.copy(cycles = Int.MAX_VALUE) }
        } finally {
            buf.release()
        }
    }

    @Test
    fun `指令流逐条编解码对称，顺序不变`() {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        for (ins in sample) ins.write(buf)

        val decoded = List(sample.size) { AnimInstruction.read(buf) }

        assertEquals(sample, decoded, "指令编解码必须逐字段对称（改指令布局就要同时改双端）")
        assertEquals(0, buf.readableBytes(), "解码后不该剩下字节")
    }

    @Test
    fun `原有起点逐字节兼容且任意毫秒不会被当作整刻回绕`() {
        val writer = InstructionTime()
        val reader = InstructionTime()
        val original = sample + listOf(
            AnimInstruction.Spin(1, Vec3.ZERO, 0.0),
            AnimInstruction.StopContinuous(Int.MIN_VALUE),
            AnimInstruction.StopContinuous(-1),
        )
        val encoded = ArrayList<AnimInstruction>()
        for (ins in original) writer.appendTo(encoded, ins, Integer.toUnsignedLong(ins.startMs))
        assertEquals(original, encoded)
        val a = FriendlyByteBuf(Unpooled.buffer())
        val b = FriendlyByteBuf(Unpooled.buffer())
        try {
            AnimationProgramCodecs.writeInstructionList(a, original)
            AnimationProgramCodecs.writeInstructionList(b, encoded)
            assertEquals(a, b)
            val decoded = AnimationProgramCodecs.readInstructionList(b)
            assertEquals(original.map { Integer.toUnsignedLong(it.startMs) }, decoded.map { reader.readStartMs(it) })
        } finally {
            a.release()
            b.release()
        }
    }

    @Test
    fun `高位标记可以跨分包且远期指令后允许追加近期指令`() {
        val writer = InstructionTime()
        val history = ArrayList<AnimInstruction>()
        val starts = ArrayList<Long>()
        fun emit(at: Long, ins: AnimInstruction = AnimInstruction.StopContinuous(0)) {
            writer.appendTo(history, ins, at)
            starts.add(at)
        }
        val wrap = 1L shl 32
        repeat(510) { emit(it * 50L) }
        emit(wrap - 46)
        emit(wrap + 4, AnimInstruction.FadeIn(300, 500, EasingType.LINEAR))
        emit(wrap + 54, AnimInstruction.Morph(0, 1, "vec3(0,0,0)"))
        emit(90L * 86_400_000, AnimInstruction.Expression(0, "x=t", 500))
        emit(30 * wrap + 120)
        emit(250)
        val chunks = AnimationProgramCodecs.instructionChunks(history).toList()
        assertEquals(512, chunks.first().size)
        val marker = chunks.first().last() as AnimInstruction.Spin
        assertEquals(0.0, marker.radiansPerMs)
        assertNull(marker.finiteDurationMs())
        assertEquals(3, history.size - starts.size)
        assertTrue(chunks.any { it.singleOrNull() is AnimInstruction.Morph })
        val id = UUID.randomUUID()
        // 已在场玩家逐条接收与迟到玩家从完整快照分包接收，结果必须一致。
        for (packets in listOf(history.map { listOf(it) }, chunks)) {
            val reader = InstructionTime()
            val times = ArrayList<Long>()
            for ((index, packet) in packets.withIndex()) {
                val received = if (index == 0) {
                    val full = AnimationProgramPayload(id, emptyList(), 3_000_000_000L, 0L, Vec3.ZERO, emptyList(), emptyMap(), packet)
                    roundTrip(AnimationProgramPayload.STREAM_CODEC, full).instructions
                } else {
                    roundTrip(AnimationProgramAppendPayload.STREAM_CODEC, AnimationProgramAppendPayload(id, packet)).instructions
                }
                received.mapNotNullTo(times, reader::readStartMs)
            }
            assertEquals(starts, times)
        }
    }

    @Test
    fun `分包可独立重复迭代且取首包时不读取下一包`() {
        val limit = AnimationProgramCodecs.MAX_INSTRUCTIONS_PER_PAYLOAD
        var reads = 0
        val input = object : AbstractList<AnimInstruction>() {
            override val size = limit * 2
            override fun get(index: Int): AnimInstruction {
                reads++
                return AnimInstruction.StopContinuous(index)
            }
        }
        val chunks = AnimationProgramCodecs.instructionChunks(input)
        val cursor = chunks.iterator()
        assertEquals(0, reads)
        assertEquals(limit, cursor.next().size)
        assertEquals(limit, reads)
        assertEquals(listOf(limit, limit), chunks.map { it.size }.toList())
        assertEquals(limit, cursor.next().first().startMs)
        assertFailsWith<NoSuchElementException> { cursor.next() }
        assertTrue(AnimationProgramCodecs.instructionChunks(emptyList()).none())
    }

    @Test
    fun `坐标列表独立分包且保持指令顺序`() {
        val fade = AnimInstruction.FadeIn(0, 20, EasingType.LINEAR)
        val count = AnimationProgramCodecs.MAX_PROGRAM_MEMBERS
        val morph = AnimInstruction.Morph(100, count, "", slots = List(count) { ParticleMorphSlot(Vec3(it.toDouble(), 64.0, 0.0)) })
        val before = List(AnimationProgramCodecs.MAX_INSTRUCTIONS_PER_PAYLOAD + 1) { fade }
        val instructions = before + listOf(morph, morph.copy(startMs = 200), fade)
        val chunks = AnimationProgramCodecs.instructionChunks(instructions).toList()
        assertEquals(listOf(512, 1, 1, 1, 1), chunks.map { it.size })
        assertEquals(instructions, chunks.flatten())
    }

    @Test
    fun `完整程序和追加包保留全部 65536 个静态槽位及全局成员顺序`() {
        val count = 65_536
        val ids = List(count) { UUID(0L, it.toLong()) }
        val slots = List(count) { ParticleMorphSlot(Vec3(it.toDouble(), 0.0, 0.0), yaw = it.toDouble()) }
        val morph = AnimInstruction.Morph(0, count, "", spec = MorphSpec(writeAttributes = true), slots = slots)
        val bindings = List(8192) { work.nekow.particledrawing.animation.program.EntityBinding("e$it", ids[it]) }
        val variables = (0 until 8192).associate { "v$it" to it.toDouble() }
        val program = AnimationProgramPayload(UUID.randomUUID(), ids, 0L, 0L, Vec3.ZERO, bindings, variables, listOf(morph))
        val full = roundTrip(AnimationProgramPayload.STREAM_CODEC, program)
        assertEquals(ids, full.particleIds)
        assertEquals(bindings, full.entityBindings)
        assertEquals(variables, full.vars)
        assertFailsWith<IllegalArgumentException> { AnimationProgramCodecs.checkDeclarations(8193, 0) }
        assertFailsWith<IllegalArgumentException> { AnimationProgramCodecs.checkDeclarations(0, 8193) }
        assertEquals(morph, full.instructions.single())
        val append = AnimationProgramAppendPayload(program.programId, listOf(morph))
        assertEquals(morph, roundTrip(AnimationProgramAppendPayload.STREAM_CODEC, append).instructions.single())
    }

    @Test
    fun `完整包排队后保留原指令顺序与迟到时钟`() {
        val original = sample.takeWhile { it !is AnimInstruction.MovePath }
        val delivered = ArrayList(original)
        val programId = UUID.randomUUID()
        val packet = AnimationProgramPayload(
            programId, listOf(UUID.randomUUID()), 240L, 120L, Vec3.ZERO, emptyList(), emptyMap(),
            AnimationProgramCodecs.instructionChunks(delivered).first(),
        )

        delivered.add(sample.last())

        val decoded = roundTrip(AnimationProgramPayload.STREAM_CODEC, packet)
        assertEquals(programId, decoded.programId)
        assertEquals(original, decoded.instructions)
        assertEquals(240L, decoded.anchorGameTime)
        assertEquals(120L, decoded.programStartGameTime)
    }

    @Test
    fun `追加包排队后保留原指令顺序`() {
        val original = listOf(sample.last(), sample.first())
        val batch = ArrayList(original)
        val programId = UUID.randomUUID()
        val packet = AnimationProgramAppendPayload(programId, batch)

        batch.reverse()
        batch.add(sample[1])

        val decoded = roundTrip(AnimationProgramAppendPayload.STREAM_CODEC, packet)
        assertEquals(programId, decoded.programId)
        assertEquals(original, decoded.instructions)
    }

    private fun <T : Any> roundTrip(codec: StreamCodec<FriendlyByteBuf, T>, packet: T): T {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            codec.encode(buf, packet)
            return codec.decode(buf).also { assertEquals(0, buf.readableBytes()) }
        } finally {
            buf.release()
        }
    }

    @Test
    fun `带外观的槽位保留角度、零尺寸和缺省属性`() {
        val morph = AnimInstruction.Morph(
            50, 2, "", spec = MorphSpec(writeAttributes = true),
            slots = listOf(ParticleMorphSlot(Vec3.ZERO, 170.0, -25.0, 0.0), ParticleMorphSlot(Vec3(1.0, 2.0, 3.0), pitch = 45.0)),
        )
        val buf = FriendlyByteBuf(Unpooled.buffer())
        morph.write(buf)
        assertEquals(morph, AnimInstruction.read(buf))
        assertEquals(0, buf.readableBytes())
        assertFailsWith<IllegalArgumentException> { ParticleMorphSlot(Vec3.ZERO, yaw = Double.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { ParticleMorphSlot(Vec3.ZERO, size = -1.0) }
    }

    @Test
    fun `形变坐标系随指令往返`() {
        for (space in MorphSpace.entries) {
            val morph = AnimInstruction.Morph(0, 8, "vec3(u, 0, 0)", spec = MorphSpec(space = space.ordinal))
            val buf = FriendlyByteBuf(Unpooled.buffer())
            try {
                morph.write(buf)
                assertEquals(morph, AnimInstruction.read(buf))
                assertEquals(0, buf.readableBytes())
            } finally {
                buf.release()
            }
        }
        assertEquals(MorphSpace.LOCAL, MorphSpec(space = MorphSpace.LOCAL.ordinal).toOptions().space)
        assertEquals(MorphSpace.WORLD, MorphSpec().toOptions().space)
    }

    @Test
    fun `坐标形变拒绝非有限坐标与空列表`() {
        assertFailsWith<IllegalArgumentException> {
            ParticleMorphSlot(Vec3(Double.NaN, 0.0, 0.0))
        }
        assertFailsWith<IllegalArgumentException> { AnimInstruction.Morph(0, 0, "", slots = emptyList()) }
    }

    @Test
    fun `旋转类指令不带轴心字段，轴心只能来自 BindPivot`() {
        for (cls in listOf(AnimInstruction.Spin::class.java, AnimInstruction.RotateOnce::class.java)) {
            val fields = cls.declaredFields.map { it.name }
            assertTrue(
                "pivot" !in fields,
                "${cls.simpleName} 不该带逐指令轴心（现在有：$fields），轴心由 BindPivot 绑定、对后续指令粘性生效"
            )
        }
        assertTrue(
            AnimInstruction.BindPivot::class.java.declaredFields.any { it.name == "pivot" },
            "BindPivot 才是轴心的唯一载体"
        )
    }

    @Test
    fun `指令平移时刻保留其余字段，且可逆`() {
        val shifted = sample.map { it.shiftStartMs(1500) }

        for ((i, ins) in shifted.withIndex()) {
            assertEquals(sample[i].startMs + 1500, ins.startMs, "第 $i 条的时刻没平移")
        }
        assertEquals(sample, shifted.map { it.shiftStartMs(-1500) }, "平移必须可逆、不丢字段")
        assertTrue(sample[0].shiftStartMs(0) === sample[0], "偏移为 0 时原样返回，不做无谓拷贝")
    }

    @Test
    fun `旋转指令的线上长度里没有轴心的位置`() {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        AnimInstruction.Spin(100, Vec3(0.0, 1.0, 0.0), 0.02).write(buf)

        // tag(1) + startMs(1) + axis(24) + radiansPerMs(8)；若再塞一个 PivotRef.Fixed 会多出 1 + 24 字节
        assertEquals(34, buf.readableBytes(), "Spin 的载荷只该有轴向量与角速度")
    }

    @Test
    fun `有限指令给出终点，无限持续的不参与判定`() {
        assertEquals(250, AnimInstruction.FadeOut(0, 250, EasingType.LINEAR).finiteDurationMs())
        assertEquals(400, AnimInstruction.ScaleTo(0, 0f, 400, EasingType.LINEAR).finiteDurationMs())
        assertEquals(80, AnimInstruction.MoveEach(0, 0.5f, 80, EasingType.LINEAR).finiteDurationMs())
        assertEquals(0, AnimInstruction.BindPivot(0, PivotRef.Movable(Vec3.ZERO)).finiteDurationMs())

        assertNull(AnimInstruction.Spin(0, Vec3(0.0, 1.0, 0.0), 0.02).finiteDurationMs(), "无限自转没有终点")
        assertNull(AnimInstruction.Pulse(0, 1.2f, 100, -1).finiteDurationMs(), "无限脉冲没有终点")
        assertNull(AnimInstruction.Expression(0, "[x]=0").finiteDurationMs())
    }

    @Test
    fun `有限脉冲的终点按「半周期 × 2 × 圈数」算`() {
        assertEquals(600, AnimInstruction.Pulse(0, 1.2f, 100, 3).finiteDurationMs())
    }

    @Test
    fun `表达式可带有限时长，且随指令一起编解码`() {
        val infinite = AnimInstruction.Expression(0, "[x]=0")
        assertNull(infinite.finiteDurationMs(), "默认一直求值：没有终点")
        assertEquals(350, AnimInstruction.Expression(0, "[x]=t", 350).finiteDurationMs())

        val buf = FriendlyByteBuf(Unpooled.buffer())
        val finite = AnimInstruction.Expression(120, "pos=entity.e.pos", 350)
        finite.write(buf)
        assertEquals(finite, AnimInstruction.read(buf), "表达式时长必须逐字段往返")
        assertEquals(0, buf.readableBytes())
    }
}
