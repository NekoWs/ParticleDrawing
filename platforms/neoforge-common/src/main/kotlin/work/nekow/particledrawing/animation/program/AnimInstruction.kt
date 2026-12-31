package work.nekow.particledrawing.animation.program

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.OscillationChannel
import work.nekow.particledrawing.api.OscillationWave
import work.nekow.particledrawing.api.Orient
import work.nekow.particledrawing.api.ParticleMorphSlot
import work.nekow.particledrawing.animation.morph.MorphSpec
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.AnimationProgramCodecs
import work.nekow.particledrawing.core.network.StreamCodecs
import java.util.UUID
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

// 客户端动画程序：编排式动画（ParticleGroup 链式调用）录制成的声明式指令流，服务端下发一次，客户端本地求值直写渲染，持续动画零带宽。
// 指令全部为纯数据；startMs 是相对程序起点的毫秒，客户端用 payload 的 gameTime 锚点对齐时钟（1 game tick = 50ms）。

/**
 * 动画指令类型：枚举序号即网络传输标签（VarInt），双端按同一顺序编解码。
 */
enum class InstructionType {
    FADE_IN, FADE_OUT, RECOLOR, SCALE_BY, TRANSLATE,
    ROTATE_ONCE, MOVE_PATH, SPIN, PULSE, STOP_CONTINUOUS, BIND_PIVOT, EXPRESSION,
    MOVE_EACH, SCALE_TO, MORPH, OSCILLATE;

    companion object {
        private val BY_ORDINAL = entries.toTypedArray()

        /** 序号反查；越界视为协议损坏并抛错。 */
        fun fromOrdinal(raw: Int): InstructionType =
            BY_ORDINAL.getOrNull(raw) ?: throw LocalizedArgumentException(translation("error.program.instruction_type", raw))
    }
}

/**
 * 一条指令的有限时长（毫秒）；返回 null 表示它是无限持续的（`spin`、无限 `pulse`、表达式）。
 *
 * 服务端据此排定兜底收尾，客户端据此上报完成；无限持续的指令不参与判定。
 */
internal fun AnimInstruction.finiteDurationMs(): Int? = when (this) {
    is AnimInstruction.Spin -> null
    is AnimInstruction.Morph -> spec.ticks * 50
    is AnimInstruction.Expression -> if (durationMs <= 0) null else durationMs
    is PeriodicScale -> if (cycles < 0) null else halfPeriodMs * 2 * cycles
    is AnimInstruction.FadeIn -> durationMs
    is AnimInstruction.FadeOut -> durationMs
    is AnimInstruction.Recolor -> durationMs
    is AnimInstruction.ScaleBy -> durationMs
    is AnimInstruction.ScaleTo -> durationMs
    is AnimInstruction.Translate -> durationMs
    is AnimInstruction.RotateOnce -> durationMs
    is AnimInstruction.MovePath -> durationMs
    is AnimInstruction.MoveEach -> durationMs
    is AnimInstruction.StopContinuous -> 0
    is AnimInstruction.BindPivot -> 0
}

/**
 * 变换基准点（轴心）引用：固定世界坐标，或跟随某个实体的位置（+偏移）。
 *
 * 只在 [AnimInstruction.BindPivot] 里下发。轴心是程序级的状态，绑定一次对之后所有旋转/缩放类指令生效；
 * 旋转类指令（[AnimInstruction.RotateOnce] / [AnimInstruction.Spin]）自己不带轴心，绕的就是当前绑定的那个。
 */
sealed class PivotRef {
    /** 本引用的种类标签（网络序号 = ordinal）。 */
    enum class Kind { FIXED, FOLLOW_ENTITY, MOVABLE }

    abstract val kind: Kind

    /** 固定世界坐标。 */
    data class Fixed(val pos: Vec3) : PivotRef() {
        override val kind get() = Kind.FIXED
    }

    /**
     * 跟随实体：轴心 = 实体位置 + [offset]，由客户端本地解析实体。
     * [local] 为 true 时整组连偏移一起按实体朝向旋转。
     */
    data class FollowEntity(val uuid: UUID, val offset: Vec3, val local: Boolean = false) : PivotRef() {
        override val kind get() = Kind.FOLLOW_ENTITY
    }

    /**
     * 可移动轴心：位置由服务端逐 tick 的样本更新，客户端按相邻两个样本插值渲染；
     * [orient] 为 [Orient.VELOCITY] 时整组随运动方向转向。
     *
     * 绑定一次即可，位置更新走专用小包。
     */
    data class Movable(
        val pos: Vec3,
        val velocity: Vec3 = Vec3.ZERO,
        val orient: Orient = Orient.VELOCITY,
    ) : PivotRef() {
        override val kind get() = Kind.MOVABLE
    }

    companion object {
        fun write(buf: FriendlyByteBuf, ref: PivotRef) {
            when (ref) {
                is Fixed -> {
                    buf.writeVarInt(ref.kind.ordinal)
                    writeVec(buf, ref.pos)
                }
                is FollowEntity -> {
                    buf.writeVarInt(ref.kind.ordinal)
                    buf.writeUUID(ref.uuid)
                    writeVec(buf, ref.offset)
                    buf.writeBoolean(ref.local)
                }
                is Movable -> {
                    buf.writeVarInt(ref.kind.ordinal)
                    writeVec(buf, ref.pos)
                    writeVec(buf, ref.velocity)
                    buf.writeByte(if (ref.orient == Orient.VELOCITY) 0 else 1)
                }
            }
        }

        fun read(buf: FriendlyByteBuf): PivotRef = when (buf.readVarInt()) {
            Kind.FOLLOW_ENTITY.ordinal -> FollowEntity(buf.readUUID(), readVec(buf), buf.readBoolean())
            Kind.MOVABLE.ordinal -> Movable(
                readVec(buf), readVec(buf),
                if (buf.readByte().toInt() == 0) Orient.VELOCITY else Orient.WORLD,
            )
            else -> Fixed(readVec(buf))
        }
    }
}

/**
 * 实体绑定记录：把一个实体以 [handle] 名登记进程序的实体注册表（下发顺序 = 句柄序号）。
 * 公式内通过 `entity.<handle>.<property>` 被动取值；
 * 客户端每 tick 本地解析实体，零带宽同步。亦用作轴心跟随的内部载体。
 */
data class EntityBinding(val handle: String, val uuid: UUID)

// Vec3 与缓动的编解码工具（UUID 由 FriendlyByteBuf 原生提供）。

internal fun writeVec(buf: FriendlyByteBuf, v: Vec3) {
    buf.writeDouble(v.x); buf.writeDouble(v.y); buf.writeDouble(v.z)
}
internal fun readVec(buf: FriendlyByteBuf): Vec3 = Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble())

/** 缓动序列化：复用 EasingType 的 DoubleArray 表示。 */
internal fun writeEasing(buf: FriendlyByteBuf, easing: EasingType) {
    val d = easing.serialize()
    for (v in d) buf.writeDouble(v)
}
internal fun readEasing(buf: FriendlyByteBuf): EasingType =
    EasingType.deserialize(DoubleArray(5) { buf.readDouble() })

/**
 * 动画指令基类。[startMs] 为相对程序起点的时间线时刻（毫秒，delay 游标编译产物）。
 * [type] 的 ordinal 即网络传输标签，见 [InstructionType]。
 */
sealed class AnimInstruction {
    abstract val startMs: Int
    abstract val type: InstructionType

    fun write(buf: FriendlyByteBuf) {
        buf.writeVarInt(type.ordinal)
        buf.writeVarInt(startMs)
        writeBody(buf)
    }

    protected abstract fun writeBody(buf: FriendlyByteBuf)

    /**
     * 平移时间线时刻，供服务端按「从现在起」改写增量追加指令的 [startMs]；[delta] 为 0 时原样返回。
     */
    @Suppress("DEPRECATION")
    fun shiftStartMs(delta: Int): AnimInstruction {
        if (delta == 0) return this
        return when (this) {
            is FadeIn -> copy(startMs = startMs + delta)
            is FadeOut -> copy(startMs = startMs + delta)
            is Recolor -> copy(startMs = startMs + delta)
            is ScaleBy -> copy(startMs = startMs + delta)
            is Translate -> copy(startMs = startMs + delta)
            is RotateOnce -> copy(startMs = startMs + delta)
            is MovePath -> copy(startMs = startMs + delta)
            is Spin -> copy(startMs = startMs + delta)
            is Pulse -> copy(startMs = startMs + delta)
            is Oscillate -> copy(startMs = startMs + delta)
            is StopContinuous -> copy(startMs = startMs + delta)
            is BindPivot -> copy(startMs = startMs + delta)
            is Expression -> copy(startMs = startMs + delta)
            is MoveEach -> copy(startMs = startMs + delta)
            is Morph -> copy(startMs = startMs + delta)
            is ScaleTo -> copy(startMs = startMs + delta)
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun read(buf: FriendlyByteBuf): AnimInstruction {
            val type = InstructionType.fromOrdinal(buf.readVarInt())
            val startMs = buf.readVarInt()
            return when (type) {
                InstructionType.FADE_IN -> FadeIn(startMs, buf.readVarInt(), readEasing(buf))
                InstructionType.FADE_OUT -> FadeOut(startMs, buf.readVarInt(), readEasing(buf))
                InstructionType.RECOLOR -> Recolor(startMs, buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readVarInt(), readEasing(buf))
                InstructionType.SCALE_BY -> ScaleBy(startMs, buf.readFloat(), buf.readVarInt(), readEasing(buf))
                InstructionType.TRANSLATE -> Translate(startMs, readVec(buf), buf.readVarInt(), readEasing(buf))
                InstructionType.ROTATE_ONCE -> RotateOnce(startMs, readVec(buf), buf.readDouble(), buf.readVarInt(), readEasing(buf))
                InstructionType.MOVE_PATH -> {
                    val n = buf.readVarInt()
                    requireLocalized(n in 0..(buf.readableBytes() / 24)) { translation("error.packet.instruction_count", n) }
                    MovePath(startMs, List(n) { readVec(buf) }, buf.readVarInt(), readEasing(buf))
                }
                InstructionType.SPIN -> Spin(startMs, readVec(buf), buf.readDouble())
                InstructionType.PULSE -> Pulse(startMs, buf.readFloat(), buf.readVarInt(), buf.readVarInt())
                InstructionType.STOP_CONTINUOUS -> StopContinuous(startMs)
                InstructionType.BIND_PIVOT -> BindPivot(startMs, PivotRef.read(buf))
                InstructionType.EXPRESSION -> Expression(startMs, buf.readUtf(), buf.readVarInt(), buf.readBoolean())
                InstructionType.MOVE_EACH -> MoveEach(startMs, buf.readFloat(), buf.readVarInt(), readEasing(buf))
                InstructionType.SCALE_TO -> ScaleTo(startMs, buf.readFloat(), buf.readVarInt(), readEasing(buf))
                InstructionType.MORPH -> readMorph(startMs, buf)
                InstructionType.OSCILLATE -> Oscillate(
                    startMs, buf.readFloat(), buf.readVarInt(), buf.readVarInt(),
                    OscillationChannel.entries.getOrNull(buf.readVarInt()) ?: invalidOscillation(),
                    OscillationWave.entries.getOrNull(buf.readVarInt()) ?: invalidOscillation(),
                )
            }
        }
    }

    // 外观

    /** 整组淡入：alpha 因子从 0 缓动到 1。 */
    data class FadeIn(
        override val startMs: Int,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.FADE_IN
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    /** 整组淡出：alpha 因子缓动到 0；结束后由服务端销毁组。 */
    data class FadeOut(
        override val startMs: Int,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.FADE_OUT
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    /** 重着色到目标 RGBA。 */
    data class Recolor(
        override val startMs: Int,
        val r: Float, val g: Float, val b: Float, val a: Float,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.RECOLOR
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeFloat(r); buf.writeFloat(g); buf.writeFloat(b); buf.writeFloat(a)
            buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    /** 等比缩放：粒子大小与到轴心的距离 ×[ratio]，在当前倍率之上相乘。 */
    data class ScaleBy(
        override val startMs: Int,
        val ratio: Float,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.SCALE_BY
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeFloat(ratio); buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    /**
     * 把组级倍率缓动到绝对目标 [target]（1 = 原始尺寸，0 = 完全收起不绘制）。
     *
     * 起点是执行那一刻的当前合成倍率，因此可以从任意倍率接退场、也可以从 0 展开，
     * 中途追加的缩放不会把已经累积的倍率清掉。
     */
    data class ScaleTo(
        override val startMs: Int,
        val target: Float,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.SCALE_TO
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeFloat(target); buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    // 变换

    /** 组平移 [delta]（世界空间）。 */
    data class Translate(
        override val startMs: Int,
        val delta: Vec3,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.TRANSLATE
        override fun writeBody(buf: FriendlyByteBuf) {
            writeVec(buf, delta); buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    /** 绕当前轴心绑定一次性旋转（轴心只由 [BindPivot] 决定）。 */
    data class RotateOnce(
        override val startMs: Int,
        val axis: Vec3,
        val radians: Double,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.ROTATE_ONCE
        override fun writeBody(buf: FriendlyByteBuf) {
            writeVec(buf, axis)
            buf.writeDouble(radians); buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    /** 折线路径移动：途经点为绝对坐标（从当前位置出发依次经过）。 */
    data class MovePath(
        override val startMs: Int,
        val points: List<Vec3>,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.MOVE_PATH
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeVarInt(points.size)
            for (p in points) writeVec(buf, p)
            buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    // 持续（客户端积分，零带宽）

    /**
     * 无限匀速旋转，直到 [StopContinuous]。
     *
     * 同 [RotateOnce]：绕当前轴心绑定转（只认 [BindPivot] 设的轴心），指令里不带轴心。
     */
    data class Spin(
        override val startMs: Int,
        val axis: Vec3,
        val radiansPerMs: Double,
    ) : AnimInstruction() {
        override val type get() = InstructionType.SPIN
        override fun writeBody(buf: FriendlyByteBuf) {
            writeVec(buf, axis); buf.writeDouble(radiansPerMs)
        }
    }

    /** 呼吸脉冲：1× ↔ [peakRatio]× 往复；[cycles] 负数无限。 */
    @Deprecated("Use ParticleGroup.oscillate or AnimInstruction.Oscillate with BOTH and TRIANGLE",
        level = DeprecationLevel.WARNING)
    data class Pulse(
        override val startMs: Int,
        override val peakRatio: Float,
        override val halfPeriodMs: Int,
        override val cycles: Int,
    ) : AnimInstruction(), PeriodicScale {
        override val channel get() = OscillationChannel.BOTH
        override val wave get() = OscillationWave.TRIANGLE
        override val type get() = InstructionType.PULSE
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeFloat(peakRatio); buf.writeVarInt(halfPeriodMs); buf.writeVarInt(cycles)
        }
    }

    data class Oscillate(
        override val startMs: Int,
        override val peakRatio: Float,
        override val halfPeriodMs: Int,
        override val cycles: Int,
        override val channel: OscillationChannel,
        override val wave: OscillationWave,
    ) : AnimInstruction(), PeriodicScale {
        init {
            requireLocalized(peakRatio.isFinite() && peakRatio >= 0f && halfPeriodMs > 0 &&
                (cycles < 0 || 2L * halfPeriodMs * cycles <= Int.MAX_VALUE)) {
                translation("error.program.oscillation")
            }
        }

        override val type get() = InstructionType.OSCILLATE
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeFloat(peakRatio)
            buf.writeVarInt(halfPeriodMs)
            buf.writeVarInt(cycles)
            buf.writeVarInt(channel.ordinal)
            buf.writeVarInt(wave.ordinal)
        }
    }

    /** 冻结此前全部持续型指令（spin/pulse 保持当前状态不再推进）。 */
    data class StopContinuous(override val startMs: Int) : AnimInstruction() {
        override val type get() = InstructionType.STOP_CONTINUOUS
        override fun writeBody(buf: FriendlyByteBuf) {}
    }

    /** 切换/设置变换基准点（轴心）：绑定到实体后，之后所有旋转/缩放类指令都绕它算。 */
    data class BindPivot(
        override val startMs: Int,
        val pivot: PivotRef,
    ) : AnimInstruction() {
        override val type get() = InstructionType.BIND_PIVOT
        override fun writeBody(buf: FriendlyByteBuf) {
            PivotRef.write(buf, pivot)
        }
    }

    /**
     * 表达式指令：整段标量公式代码（专用语法：i/n/t、pos=...），每粒子每 tick 求值。
     * 输出 pos 默认是世界坐标，local=true 时为当前锚点的偏移；支持实体和世界输入、i/n/t、标量函数与程序变量。
     * 一旦出现即接管位置/颜色/缩放的最终解释权，FADE 因子仍叠加在输出的 alpha 之上。
     */
    data class Expression(
        override val startMs: Int,
        val code: String,
        /** 有限时长（毫秒）；<=0 = 一直求值（默认）。到期后不再求值，粒子停在最后一帧的状态。 */
        val durationMs: Int = 0,
        /** true = 输出相对组当前锚点，实体锚点的 local 朝向同样生效。 */
        val local: Boolean = false,
    ) : AnimInstruction() {
        override val type get() = InstructionType.EXPRESSION
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeUtf(code)
            buf.writeVarInt(durationMs)
            buf.writeBoolean(local)
        }
    }

    /**
     * 逐成员各自方向的平移：每颗粒子沿自己「相对轴心的偏移」方向外移
     * `offsetScale × |偏移|`。
     *
     * 与 [Translate] 的整组一个位移向量不同，本指令整组一个包即可表达「各飞各的」。
     */
    data class MoveEach(
        override val startMs: Int,
        val offsetScale: Float,
        val durationMs: Int,
        val easing: EasingType,
    ) : AnimInstruction() {
        override val type get() = InstructionType.MOVE_EACH
        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeFloat(offsetScale); buf.writeVarInt(durationMs); writeEasing(buf, easing)
        }
    }

    /**
     * 编队变换：把整组粒子从当前位置过渡到按公式生成的槽位。
     *
     * 槽位公式在客户端求值（`i`/`n`/`u` 与本指令的形变时间 `t`），因此每颗粒子可以有
     * 自己的路径与落点；[MorphSpec.dynamicSlots] 为真时每 tick 重算，支持目标自己在动。
     */
    data class Morph(
        override val startMs: Int,
        val slotCount: Int,
        val position: String,
        val yaw: String? = null,
        val pitch: String? = null,
        val size: String? = null,
        val control1: String? = null,
        val control2: String? = null,
        val spec: MorphSpec = MorphSpec(),
        val slots: List<ParticleMorphSlot>? = null,
    ) : AnimInstruction() {
        override val type get() = InstructionType.MORPH

        init {
            if (slots != null) {
                requireLocalized(slots.size == slotCount && slotCount in 1..AnimationProgramCodecs.MAX_PROGRAM_MEMBERS) {
                    translation("error.morph.slot_count", AnimationProgramCodecs.MAX_PROGRAM_MEMBERS)
                }
                requireLocalized(!spec.dynamicSlots) { translation("error.morph.static_slots") }
                requireLocalized(spec.writeAttributes || slots.none { it.yaw != null || it.pitch != null || it.size != null }) {
                    translation("error.morph.slot_appearance")
                }
            }
        }

        override fun writeBody(buf: FriendlyByteBuf) {
            buf.writeVarInt(slotCount)
            val targetType = when {
                slots == null -> MORPH_FORMULAS
                spec.writeAttributes -> MORPH_APPEARANCE
                else -> MORPH_POINTS
            }
            buf.writeByte(targetType)
            if (slots != null) {
                for (slot in slots) {
                    StreamCodecs.writeVec(buf, slot.position)
                    if (targetType == MORPH_APPEARANCE) {
                        buf.writeDouble(slot.yaw ?: Double.NaN)
                        buf.writeDouble(slot.pitch ?: Double.NaN)
                        buf.writeDouble(slot.size ?: Double.NaN)
                    }
                }
            } else {
                buf.writeUtf(position)
                for (s in arrayOf(yaw, pitch, size, control1, control2)) {
                    buf.writeBoolean(s != null)
                    if (s != null) buf.writeUtf(s)
                }
            }
            buf.writeVarInt(spec.ticks)
            buf.writeVarInt(spec.staggerTicks)
            buf.writeDouble(spec.maxSpeed)
            buf.writeDouble(spec.maxAccel)
            buf.writeVarInt(spec.path)
            buf.writeUtf(spec.easing)
            buf.writeVarInt(spec.wobble)
            buf.writeDouble(spec.wobbleStrength)
            buf.writeDouble(spec.wobblePeaks)
            buf.writeDouble(spec.convergeEps)
            buf.writeVarInt(spec.loop)
            buf.writeVarInt(spec.allocation)
            buf.writeBoolean(spec.keepVelocity)
            buf.writeBoolean(spec.writeAttributes)
            buf.writeBoolean(spec.dynamicSlots)
            buf.writeVarInt(spec.space)
        }
    }

}

private const val MORPH_FORMULAS = 0
private const val MORPH_POINTS = 1
private const val MORPH_APPEARANCE = 2

private fun readMorph(startMs: Int, buf: FriendlyByteBuf): AnimInstruction.Morph {
    val count = buf.readVarInt()
    val targetType = buf.readUnsignedByte().toInt()
    requireLocalized(targetType in MORPH_FORMULAS..MORPH_APPEARANCE) { translation("error.morph.slot_type", targetType) }
    val slots = if (targetType == MORPH_FORMULAS) null else {
        val bytesPerSlot = if (targetType == MORPH_APPEARANCE) 48 else 24
        requireLocalized(count in 1..AnimationProgramCodecs.MAX_PROGRAM_MEMBERS && count <= buf.readableBytes() / bytesPerSlot) {
            translation("error.morph.slot_count_invalid", count)
        }
        fun readOptionalDouble() = buf.readDouble().takeUnless { it.isNaN() }
        List(count) {
            val position = StreamCodecs.readVec(buf)
            if (targetType == MORPH_APPEARANCE) {
                ParticleMorphSlot(position, readOptionalDouble(), readOptionalDouble(), readOptionalDouble())
            } else ParticleMorphSlot(position)
        }
    }
    val position = if (slots == null) buf.readUtf() else ""
    fun readFormula(): String? = if (slots == null && buf.readBoolean()) buf.readUtf() else null
    val yaw = readFormula()
    val pitch = readFormula()
    val size = readFormula()
    val control1 = readFormula()
    val control2 = readFormula()
    val spec = MorphSpec(
        ticks = buf.readVarInt(),
        staggerTicks = buf.readVarInt(),
        maxSpeed = buf.readDouble(),
        maxAccel = buf.readDouble(),
        path = buf.readVarInt(),
        easing = buf.readUtf(),
        wobble = buf.readVarInt(),
        wobbleStrength = buf.readDouble(),
        wobblePeaks = buf.readDouble(),
        convergeEps = buf.readDouble(),
        loop = buf.readVarInt(),
        allocation = buf.readVarInt(),
        keepVelocity = buf.readBoolean(),
        writeAttributes = buf.readBoolean(),
        dynamicSlots = buf.readBoolean(),
        space = buf.readVarInt(),
    )
    return AnimInstruction.Morph(startMs, count, position, yaw, pitch, size, control1, control2, spec, slots)
}

private fun invalidOscillation(): Nothing =
    throw LocalizedArgumentException(translation("error.program.oscillation_enum"))

/** 旧 PULSE 和可选通道的 OSCILLATE 共用时钟、采样与重放规则。 */
internal interface PeriodicScale {
    val peakRatio: Float
    val halfPeriodMs: Int
    val cycles: Int
    val channel: OscillationChannel
    val wave: OscillationWave
}

internal fun PeriodicScale.ratioAt(elapsedMs: Long): Float {
    val half = halfPeriodMs.coerceAtLeast(1)
    if (cycles >= 0 && elapsedMs / (half * 2L) >= cycles) return 1f
    val phase = (elapsedMs % (half * 2L)).toFloat() / half
    val t = if (phase <= 1f) phase else 2f - phase
    val k = when (wave) {
        OscillationWave.TRIANGLE -> t
        OscillationWave.SINE -> ((1.0 - kotlin.math.cos(kotlin.math.PI * t)) * 0.5).toFloat()
        OscillationWave.SMOOTH -> t * t * (3f - 2f * t)
    }
    return 1f + (peakRatio - 1f) * k
}
