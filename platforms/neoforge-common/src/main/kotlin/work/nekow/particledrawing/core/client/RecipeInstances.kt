package work.nekow.particledrawing.core.client

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.recipe.RecipeMotionWorkers
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.perf.ParticlePerf
import work.nekow.particledrawing.render.ParticleOutput
import java.util.UUID

/**
 * 一次出生的全亮不透明实例批。模拟、筛选和冲击仍使用原配方的粒子和序号。
 * 三个位置缓冲分别保留上一刻、当前刻及待提交的新端点。只有整批验证通过才轮换。
 */
internal class RecipeInstances private constructor(
    val owner: UUID,
    runtime: RecipeRuntime,
    val epoch: Long,
    val visual: ResolvedVisual,
    nextId: () -> UUID,
) : RecipeMotionWorkers.Output {
    val members = runtime.particles.toTypedArray()
    val size get() = members.size
    val ids = Array(size) { nextId() }
    private var lookup: HashMap<UUID, Int>? = null
    private enum class State { INVALID, STILL, MOVED }
    private class Slice {
        val point = DoubleArray(3)
        var tick = Long.MIN_VALUE
        var result = State.INVALID
        var elapsed = 0L
    }
    private val slices = Array(if (size >= RecipeMotionWorkers.MIN_SIZE) RecipeMotionWorkers.lanes else 1) { Slice() }
    val appearance = FloatArray(size * 4) // RGB, scale
    private var savedAppearance: FloatArray? = null
    private var appearanceTick = Long.MIN_VALUE
    val previousAppearance: FloatArray? get() = if (appearanceTick == Long.MIN_VALUE) null else savedAppearance
    fun previousAppearanceAt(sequence: Long): FloatArray? = if (appearanceTick == sequence) previousAppearance else null
    var from = DoubleArray(size * 3)
        private set
    var to = DoubleArray(size * 3)
        private set
    private var pending = DoubleArray(size * 3)
    private var moving = false
    var dirty = true
        private set

    fun indexOf(id: UUID): Int {
        val map = lookup ?: HashMap<UUID, Int>(size * 4 / 3 + 1).also {
            for (i in ids.indices) it[ids[i]] = i
            lookup = it
        }
        return map[id] ?: -1
    }

    fun position(i: Int, coords: DoubleArray = to): Vec3 {
        val j = 3 * i
        return Vec3(coords[j], coords[j + 1], coords[j + 2])
    }

    fun snapshot(i: Int): ClientParticleEngine.Snapshot {
        val k = 4 * i
        return ClientParticleEngine.Snapshot(position(i), appearance[k], appearance[k + 1], appearance[k + 2],
            1f, appearance[k + 3])
    }

    fun visit(partialTick: Float, sample: ParticleSample, action: (ParticleSample) -> Unit) {
        val f = partialTick.coerceIn(0f, 1f).toDouble()
        val start = from
        val end = to
        for (i in ids.indices) {
            val j = i * 3
            sample.id = ids[i]
            sample.x = start[j] + (end[j] - start[j]) * f
            sample.y = start[j + 1] + (end[j + 1] - start[j + 1]) * f
            sample.z = start[j + 2] + (end[j + 2] - start[j + 2]) * f
            sample.alpha = 1f
            sample.scaleX = appearance[4 * i + 3]
            sample.scaleY = sample.scaleX
            sample.scaleZ = 1f
            sample.glowing = true
            sample.lightLevel = 0
            sample.lightIntensity = 0f
            action(sample)
        }
    }

    fun advance(runtime: RecipeRuntime, tick: Boolean = true, sequence: Long = runtime.ticks): Boolean {
        if (runtime.particles.size != size || runtime.removedParticles.isNotEmpty()) return false
        return readFrame(runtime, birth = false, tick = tick, sequence = sequence)
    }

    /** 只读取本段的配方粒子，写入尚未发布的位置。工作线程不接触游戏和渲染资源。 */
    override fun write(runtime: RecipeRuntime, lane: Int, from: Int, until: Int) {
        if (runtime.particles.size != size) return
        val start = ParticlePerf.start()
        val slice = slices[lane]
        slice.result = readRange(runtime, false, slice.point, from, until)
        slice.tick = runtime.ticks
        if (start != 0L) slice.elapsed = System.nanoTime() - start
    }

    private fun readRange(
        runtime: RecipeRuntime, birth: Boolean, point: DoubleArray, begin: Int, end: Int, editTick: Long? = null,
    ): State {
        val current = to
        val output = pending
        var changed = false
        var edited = false
        for (i in begin until end) {
            val p = members[i]
            if (runtime.particles[i] !== p || !p.alive) return State.INVALID
            val r = p.regs
            if (r[Reg.GLOW] == 0.0 || r[Reg.A].toFloat() != 1f || r[Reg.LIGHT].toInt() != 0) return State.INVALID
            val k = 4 * i
            if (birth) {
                writeAppearance(k, r)
            } else if (appearance[k] != r[Reg.R].toFloat() || appearance[k + 1] != r[Reg.G].toFloat() ||
                appearance[k + 2] != r[Reg.B].toFloat() || appearance[k + 3].toRawBits() != r[Reg.SC].toFloat().toRawBits()) {
                if (editTick == null) return State.INVALID
                edited = true
            }
            runtime.frameOf(p).positionInto(p.x, p.y, p.z, point)
            val x = point[0]; val y = point[1]; val z = point[2]
            if (!ParticleOutput.position(x, y, z)) return State.INVALID
            val j = 3 * i
            output[j] = x; output[j + 1] = y; output[j + 2] = z
            if (!changed && (current[j] != x || current[j + 1] != y || current[j + 2] != z)) changed = true
        }
        // 一次性选区修改在主线程读取整批。所有成员验证通过后才发布，失败时仍可移交原端点。
        if (edited) publishAppearance(checkNotNull(editTick))
        return if (changed) State.MOVED else State.STILL
    }

    private fun writeAppearance(k: Int, r: DoubleArray) {
        appearance[k] = r[Reg.R].toFloat()
        appearance[k + 1] = r[Reg.G].toFloat()
        appearance[k + 2] = r[Reg.B].toFloat()
        appearance[k + 3] = r[Reg.SC].toFloat()
    }

    private fun publishAppearance(sequence: Long) {
        // 与 AppearanceBlend 一致，同一引擎刻的多次改色或缩放只保留第一个起点和最后一个终点。
        if (appearanceTick != sequence) {
            val saved = savedAppearance ?: FloatArray(appearance.size).also { savedAppearance = it }
            appearance.copyInto(saved)
            appearanceTick = sequence
        }
        for (i in members.indices) writeAppearance(4 * i, members[i].regs)
    }

    private fun readFrame(runtime: RecipeRuntime, birth: Boolean, tick: Boolean = false, sequence: Long = runtime.ticks): Boolean {
        val lanes = runtime.motionLanes
        // 同一刻内的选区编辑必须重读当前寄存器，不能再用工作线程在编辑前写入的端点。
        val changed = if (tick && lanes > 1 && slices[0].tick == runtime.ticks - 1) {
            var moved = false
            for (i in 0 until lanes) {
                val slice = slices[i]
                if (slice.tick != runtime.ticks - 1 || slice.result == State.INVALID) return false
                if (ParticlePerf.enabled) ParticlePerf.directSync(slice.elapsed)
                if (slice.result == State.MOVED) moved = true
            }
            moved
        } else {
            val state = readRange(runtime, birth, slices[0].point, 0, size, if (birth || tick) null else sequence)
            if (state == State.INVALID) return false
            state == State.MOVED
        }
        val positionsChanged = birth || moving || changed
        dirty = positionsChanged || appearanceTick != Long.MIN_VALUE
        if (appearanceTick != sequence) appearanceTick = Long.MIN_VALUE
        if (positionsChanged) {
            val output = pending
            val current = to
            pending = from
            from = current
            to = output
            if (birth) output.copyInto(from)
        }
        moving = !birth && changed
        return true
    }

    companion object {
        const val MIN_SIZE = 1024

        fun supports(runtime: RecipeRuntime, anchor: RecipeAnchor): Boolean {
            val recipe = runtime.recipe
            if (anchor.entity != null || anchor.entityId >= 0 || recipe.follow || recipe.orbit.isNotBlank() ||
                recipe.spacing > 0.0 || recipe.simulationRange > 0.0 || recipe.seeds is ProceduralSamples.Curve ||
                !recipe.phases?.frame.isNullOrEmpty() || recipe.lifeCurve != null || recipe.strandSamples != 0 ||
                recipe.subEmit != null || recipe.emissions.isNotEmpty() || !runtime.independentMotion) return false
            if (!runtime.burst && recipe.emitUntilTick != recipe.emitFromTick + 1 &&
                (recipe.maxAlive != recipe.seeds.size || recipe.lifetime > 0)) return false
            if (recipe.rate < recipe.seeds.size || recipe.kill.trim() != "false") return false
            val look = recipe.visual
            return look.lightLevel == 0 && look.copy().apply { glowing = false }.isPristine()
        }

        fun create(owner: UUID, runtime: RecipeRuntime, epoch: Long, nextId: () -> UUID): RecipeInstances? {
            val look = ResolvedVisual.of(runtime.recipe.visual, 1f)
            val instances = RecipeInstances(owner, runtime, epoch, look, nextId)
            return instances.takeIf { it.readFrame(runtime, true) }
        }
    }
}

/** 由当前客户端关卡持有。首次合格出生才分配，最后一次交接完成后即可释放。 */
internal class RecipeInstanceSet {
    val batches = arrayListOf<RecipeInstances>()
    val pending = arrayListOf<BridgeParticle>()
    var count = 0
        private set
    var revision = 0L
        private set

    fun attach(batch: RecipeInstances) {
        batches.add(batch)
        count += batch.size
    }

    fun detach(batch: RecipeInstances) {
        check(batches.remove(batch))
        count -= batch.size
        if (count == 0) ParticleInstanceDraws.releaseDirect(this)
        invalidate()
    }

    fun invalidate() { revision++ }

    /** 一次原版队列消费后，新批次才首次可见。移交给单颗桥接的粒子也在这里停止临时提交。 */
    fun admitted(epoch: Long) {
        pending.clear()
        for (i in batches.indices) if (batches[i].epoch == epoch) {
            invalidate()
            break
        }
    }

    fun find(id: UUID): RecipeInstances? {
        for (i in batches.indices) if (batches[i].indexOf(id) >= 0) return batches[i]
        return null
    }
}
