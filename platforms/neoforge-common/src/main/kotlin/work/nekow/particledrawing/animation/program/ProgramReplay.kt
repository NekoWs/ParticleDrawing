package work.nekow.particledrawing.animation.program

import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import work.nekow.particledrawing.api.OscillationChannel
import work.nekow.particledrawing.core.easing.EasingType
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/** 仅用于新观察者的重放。在线玩家接收原始增量，以保留已经捕获的动画起点。 */
internal class ProgramReplay {
    private var entries = ArrayList<AnimInstruction>()
    private var weight = 0L
    private var threshold = 64L
    private var nextSweep = Long.MAX_VALUE
    private var dirty = false

    fun clear() {
        entries = ArrayList()
        weight = 0L
        threshold = 64
        nextSweep = Long.MAX_VALUE
        dirty = false
    }

    fun append(batch: List<AnimInstruction>, now: Long) {
        entries.addAll(batch)
        weight += batch.sumOf { it.replayWeight() }
        dirty = true
        if (weight >= threshold) compact(now)
        else if (weight >= 8) nextSweep = minOf(nextSweep, now + sweepInterval())
    }

    fun maintain(now: Long) {
        if (now >= nextSweep) compact(now)
    }

    fun snapshot(now: Long): List<AnimInstruction> {
        if ((dirty && weight in 8L..64L) || now >= nextSweep) compact(now)
        // 分片会持有 subList 到网络线程编码，不能让下一次追加修改其底层数组。
        return entries.toList()
    }

    /** 大量未来预约尚不可合并时按比例扩大下次扫描间距，防止逐条追加变成平方开销。 */
    private fun compact(now: Long) {
        val reduction = ReplayReduction(now)
        entries = reduction.reduce(entries)
        dirty = false
        weight = entries.sumOf { it.replayWeight() }
        threshold = weight + maxOf(32L, weight / 2)
        nextSweep = if (reduction.nextChange != Long.MAX_VALUE && weight >= 8)
            maxOf(reduction.nextChange, now + sweepInterval()) else Long.MAX_VALUE
    }

    private fun sweepInterval() = (entries.size * 10L).coerceIn(1000L, 30_000L)

    // 巨型形变与路径按点数提前清理，避免按指令条数积攒多份大点表。
    private fun AnimInstruction.replayWeight() = 1L + when (this) {
        is AnimInstruction.Morph -> (slots?.size ?: 0) / 256
        is AnimInstruction.MovePath -> points.size / 256
        else -> 0
    }
}

private class ReplayReduction(private val now: Long) {
    private class Step(val ins: AnimInstruction, val start: Long) {
        val end = ins.finiteDurationMs()?.let { start + it } ?: -1L
        var stop = Long.MAX_VALUE
        var channels = 0
    }

    var nextChange = Long.MAX_VALUE
        private set
    private val result = ArrayList<AnimInstruction>()
    private val writer = InstructionTime()
    private var writtenEnd = -1L
    private val linear = EasingType.LINEAR

    private fun write(ins: AnimInstruction, start: Long = 0L) {
        writer.appendTo(result, ins, start)
        ins.finiteDurationMs()?.let { writtenEnd = maxOf(writtenEnd, start + it) }
    }

    fun reduce(input: List<AnimInstruction>): ArrayList<AnimInstruction> {
        val reader = InstructionTime()
        val steps = ArrayList<Step>(input.size)
        var end = -1L
        var expression: Step? = null
        var pivot: Step? = null
        var fadeIn: Step? = null
        var fadeOut: Step? = null
        var morph: Step? = null
        var lastColor = -1
        var finishedColor = -1
        var claimed = 0
        var path = -1
        var scaleIndex = -1
        for (ins in input) {
            val start = reader.readStartMs(ins) ?: continue
            val step = Step(ins, start)
            steps.add(step)
            end = maxOf(end, step.end)
            if (start > now) nextChange = minOf(nextChange, start)
            else if (step.end > now) nextChange = minOf(nextChange, step.end)
            if (ins is AnimInstruction.Expression) expression = step
            if (start > now) continue
            when (ins) {
                is AnimInstruction.BindPivot -> pivot = step
                is AnimInstruction.FadeIn -> fadeIn = step
                is AnimInstruction.FadeOut -> fadeOut = step
                is AnimInstruction.Morph -> if (start >= (morph?.start ?: -1L)) morph = step
                is AnimInstruction.Recolor -> {
                    lastColor = steps.lastIndex
                    if (step.end <= now) finishedColor = lastColor
                }
                is AnimInstruction.Translate, is AnimInstruction.MovePath -> path = steps.lastIndex
                is AnimInstruction.ScaleBy, is AnimInstruction.ScaleTo -> scaleIndex = steps.lastIndex
                else -> Unit
            }
        }

        // stopContinuous 只冻结它之前的连续动作，迟到重放使用实际停止时刻。
        var stop = Long.MAX_VALUE
        for (i in steps.indices.reversed()) {
            val step = steps[i]
            if (step.ins is AnimInstruction.StopContinuous && step.start <= now) stop = minOf(stop, step.start)
            step.stop = stop
            if (step.ins is PeriodicScale && step.start <= stop) {
                step.channels = step.ins.channel.mask and claimed.inv()
                if (step.start <= now) claimed = claimed or step.channels
            }
        }
        for ((index, step) in steps.withIndex()) {
            val ins = step.ins
            val start = step.start
            val future = start > now
            when (ins) {
                is AnimInstruction.Expression -> if (step === expression) write(ins, start)
                is AnimInstruction.BindPivot -> if (future || step === pivot) write(ins, start)
                is AnimInstruction.FadeIn -> if (future || step === fadeIn) write(ins, start)
                is AnimInstruction.FadeOut -> if (future || step === fadeOut) write(ins, start)
                else -> if (expression == null) when (ins) {
                    is AnimInstruction.Morph -> if (future || step === morph) write(ins, start)
                    // 后一段需要前段当前的合成色，直到有一段完全结束才能抛弃更早的链。
                    is AnimInstruction.Recolor -> if (if (future) index > lastColor else index >= finishedColor) write(ins, start)
                    is PeriodicScale -> if (step.channels != 0) {
                        if (step.end < 0 || step.end > minOf(now, step.stop)) {
                            // 已被覆盖的通道可能已经结束。晚入时只重放仍在控制的那一条。
                            if (step.channels == ins.channel.mask) write(ins, start)
                            else {
                                val channel = if (step.channels == OscillationChannel.SIZE.mask)
                                    OscillationChannel.SIZE else OscillationChannel.DISTANCE
                                write(AnimInstruction.Oscillate(0, ins.peakRatio, ins.halfPeriodMs, ins.cycles, channel, ins.wave), start)
                            }
                            if (step.stop <= now) write(AnimInstruction.StopContinuous(0), step.stop)
                        }
                    }
                    is AnimInstruction.StopContinuous -> if (future) {
                        flushRotation()
                        write(ins, start)
                    }
                    is AnimInstruction.Spin -> {
                        if (start <= step.stop && ins.radiansPerMs != 0.0) {
                            if (step.stop <= now) rotate(ins.axis, ins.radiansPerMs * (step.stop - start))
                            else if (!future && ins.axis.normalize() != Vec3.ZERO) spin(ins, start)
                            else { flushRotation(); write(ins, start) }
                        }
                    }
                    is AnimInstruction.RotateOnce -> if (step.end <= now) rotate(ins.axis, ins.radians)
                        else { flushRotation(); write(ins, start) }
                    is AnimInstruction.Translate, is AnimInstruction.MovePath -> {
                        if (future && index < path) continue
                        if (step.end > now) { flushPath(); write(ins, start) }
                        else {
                            val delta = if (ins is AnimInstruction.Translate) ins.delta else {
                                val points = (ins as AnimInstruction.MovePath).points
                                points.last().subtract(points.first())
                            }
                            offset = offset.add(delta)
                        }
                    }
                    is AnimInstruction.ScaleBy, is AnimInstruction.ScaleTo -> {
                        if (future && index < scaleIndex) continue
                        if (step.end > now) { flushScale(); write(ins, start) }
                        else if (ins is AnimInstruction.ScaleBy) scale *= ins.ratio
                        else { scale = (ins as AnimInstruction.ScaleTo).target; absolute = true }
                    }
                    is AnimInstruction.MoveEach -> if (ins.offsetScale != 0f) {
                        if (step.end <= now) drift += ins.offsetScale
                        else { flushDrift(); write(ins, start) }
                    }
                }
            }
        }
        flushPath()
        flushScale()
        flushDrift()
        flushRotation()
        if (rotationScale != 1.0) write(AnimInstruction.RotateOnce(0, Vec3.ZERO, acos(rotationScale), 0, linear))
        // 已覆盖的长动作仍然参与完成账本。零位移保留原终点，不改变几何。
        if (expression == null && end > writtenEnd) write(AnimInstruction.MoveEach(0, 0f, 0, linear), end)
        writer.alignTo(result, reader)
        return result
    }

    // 每个通道独立按原顺序合并完成段，遇到仍在运行或尚未开始的同通道动作就截断。
    private var offset = Vec3.ZERO
    private var scale = 1f
    private var absolute = false
    private var drift = 0f
    private var rotation: Quaterniond? = null
    private var rotationScale = 1.0
    private var spinning: AnimInstruction.Spin? = null
    private var spinStart = 0L
    private var spinLatest = 0L
    private var spinPhase = 0.0

    private fun spin(ins: AnimInstruction.Spin, start: Long) {
        val previous = spinning
        if (previous == null || previous.axis != ins.axis) {
            flushRotation()
            spinning = ins
            spinStart = start
            spinLatest = start
            spinPhase = 0.0
        } else {
            // 累计到最晚起点的相位，兼容先预约远期、再追加近期动作。
            val latest = maxOf(start, spinLatest)
            spinPhase += previous.radiansPerMs * (latest - spinLatest) + ins.radiansPerMs * (latest - start)
            spinning = ins.copy(radiansPerMs = previous.radiansPerMs + ins.radiansPerMs)
            spinStart = minOf(spinStart, start)
            spinLatest = latest
        }
    }

    private fun flushPath() {
        if (offset != Vec3.ZERO) write(AnimInstruction.Translate(0, offset, 0, linear))
        offset = Vec3.ZERO
    }

    private fun flushScale() {
        if (absolute) write(AnimInstruction.ScaleTo(0, scale, 0, linear))
        else if (scale != 1f) write(AnimInstruction.ScaleBy(0, scale, 0, linear))
        scale = 1f
        absolute = false
    }

    private fun flushDrift() {
        if (drift != 0f) write(AnimInstruction.MoveEach(0, drift, 0, linear))
        drift = 0f
    }

    private fun rotate(axis: Vec3, angle: Double) {
        if (angle == 0.0) return
        val a = axis.normalize()
        if (a == Vec3.ZERO) {
            // 与客户端 Rodrigues 公式一致，退化轴只会给相对位置乘上 cos。
            rotationScale *= cos(angle)
            return
        }
        // 已完成的同轴旋转可移到自转前，不必拆开一串仍在运行的同轴自转。
        if (spinning != null && spinning?.axis != axis) flushRotation()
        val q = rotation ?: Quaterniond().also { rotation = it }
        q.premul(Quaterniond().rotationAxis(angle, a.x, a.y, a.z))
    }

    private fun flushRotation() {
        rotation?.normalize()?.let { q ->
            val s = sqrt(q.x * q.x + q.y * q.y + q.z * q.z)
            if (s > 0.0) write(AnimInstruction.RotateOnce(0, Vec3(q.x / s, q.y / s, q.z / s), 2 * atan2(s, q.w), 0, linear))
            rotation = null
        }
        spinning?.let {
            // 用首尾两个自转保留相位和合速度。写成一次性旋转会让纯无限程序误报完成。
            val early = if (spinLatest == spinStart) 0.0 else spinPhase / (spinLatest - spinStart)
            if (early != 0.0) write(it.copy(radiansPerMs = early), spinStart)
            if (it.radiansPerMs != early) write(it.copy(radiansPerMs = it.radiansPerMs - early), spinLatest)
        }
        spinning = null
    }
}
