package work.nekow.particledrawing.core.client

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.recipe.RecipeMotionWorkers
import work.nekow.particledrawing.animation.recipe.RecipeGridMotion
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.perf.ParticlePerf
import work.nekow.particledrawing.render.ParticleOutput
import java.util.BitSet
import java.util.UUID

/**
 * 一次出生的全亮不透明实例批。模拟、筛选和冲击仍使用原配方的粒子和序号。
 * 三个位置缓冲分别保留上一刻、当前刻及待提交的新端点。只有整批验证通过才轮换。
 */
internal class RecipeInstances private constructor(
    val owner: UUID,
    private val source: RecipeRuntime,
    val epoch: Long,
    val visual: ResolvedVisual,
    nextId: () -> UUID,
) : RecipeMotionWorkers.Output {
    // 删减只压紧前 size 个槽。粒子本身及配方 i/n 不变，已分配的数值缓冲继续复用。
    private val slots = source.instanceParticles.toTypedArray()
    val members: Array<RecipeRuntime.Particle> get() {
        source.requireIndividualMotion()
        return slots
    }
    var size = slots.size
        private set
    val ids = Array(size) { nextId() }
    private var separated: BitSet? = null
    private class Return(var slot: Int, var opaqueSince: Long = Long.MAX_VALUE)
    private var returns: HashMap<UUID, Return>? = null
    var directCount = size
        private set
    var transferCount = 0
        private set
    override val supportsGridMotion get() = transferCount == 0 && directCount == size
    private var transferLanes = 0
    private var lookup: HashMap<UUID, Int>? = null
    var failure = RouteCause.MEMBERS
        private set
    private enum class State(val cause: RouteCause? = null) {
        INVALID(RouteCause.MEMBERS), INVALID_POSITION(RouteCause.POSITION), STILL, MOVED
    }
    private class Slice {
        val point = DoubleArray(3)
        var tick = Long.MIN_VALUE
        var result = State.INVALID
        var first = 0
        var limit = 0
        var elapsed = 0L
        var transfers: BitSet? = null
        fun transfer(slot: Int) {
            (transfers ?: BitSet().also { transfers = it }).set(slot)
        }
    }
    private val slices = Array(if (size >= RecipeMotionWorkers.MIN_SIZE) RecipeMotionWorkers.lanes else 1) { Slice() }
    val appearance = FloatArray(size * 4) // RGB, scale
    // 两次绘制之间可能跨过整个改色插值周期，不能只检查 previousAppearance。
    var appearanceRevision = 0L
        private set
    // 首次外观变化才分配。分片按下标写互不重叠的区间，主线程等待所有分片后才发布。
    private val stagedAppearance by lazy { FloatArray(appearance.size) }
    private var savedAppearance: FloatArray? = null
    private var appearanceTick = Long.MIN_VALUE
    val previousAppearance: FloatArray? get() = if (appearanceTick == Long.MIN_VALUE) null else savedAppearance
    fun previousAppearanceAt(sequence: Long): FloatArray? = if (appearanceTick == sequence) previousAppearance else null
    var from = DoubleArray(size * 3)
        private set
    var to = DoubleArray(size * 3)
        private set
    private var pending = DoubleArray(size * 3)
    private var positionTick = Long.MIN_VALUE
    var dirty = true
        private set

    fun indexOf(id: UUID): Int {
        val map = lookup ?: HashMap<UUID, Int>(size * 4 / 3 + 1).also {
            for (i in 0 until size) it[ids[i]] = i
            lookup = it
        }
        val slot = map[id] ?: return -1
        return if (isDirect(slot)) slot else -1
    }

    fun isDirect(slot: Int) = separated?.get(slot) != true

    /** 仅在全部工作分片通过校验并发布端点后，由客户端线程执行。 */
    fun forEachTransfer(action: (Int) -> Unit) {
        for (lane in 0 until transferLanes) {
            val slots = slices[lane].transfers ?: continue
            var i = slots.nextSetBit(0)
            while (i >= 0) {
                action(i)
                i = slots.nextSetBit(i + 1)
            }
        }
        transferCount = 0
    }

    fun separate(slot: Int, temporary: Boolean) {
        check(slot in 0 until size && isDirect(slot))
        (separated ?: BitSet().also { separated = it }).set(slot)
        if (temporary) {
            val map = returns ?: HashMap<UUID, Return>().also { returns = it }
            map[ids[slot]] = Return(slot)
        }
        directCount--
    }

    /** 外部按 UUID 接管的属性不在配方寄存器中，不能在归并时覆盖。 */
    fun pin(id: UUID) = returns?.remove(id) != null
    fun temporary(id: UUID) = returns?.containsKey(id) == true

    fun ready(id: UUID, eligible: Boolean, sequence: Long): Int {
        val state = returns?.get(id) ?: return -1
        if (!eligible) state.opaqueSince = Long.MAX_VALUE
        else if (state.opaqueSince < sequence) return state.slot
        else state.opaqueSince = sequence
        return -1
    }

    fun rejoin(slot: Int) {
        check(!isDirect(slot) && returns?.remove(ids[slot])?.slot == slot)
        checkNotNull(separated).clear(slot)
        if (++directCount == size) {
            separated = null
            returns = null
        }
    }

    /** 先验证幸存者仍为原序列的子序列，再一起搬移身份、掩码和两端插值。 */
    fun compact(runtime: RecipeRuntime): Boolean {
        val current = runtime.particles
        val members = slots
        if (current.isEmpty() || current.size >= size) return false
        var count = 0
        for (i in 0 until size) if (members[i].alive) {
            if (current.getOrNull(count++) !== members[i]) return false
        }
        if (count != current.size) return false
        val mask = separated
        var target = 0
        var i = 0
        while (i < size) {
            if (!members[i].alive) {
                if (isDirect(i)) directCount-- else returns?.remove(ids[i])
                i++
                continue
            }
            val start = i
            while (i < size && members[i].alive) i++
            if (target != start) {
                // 连续删除后，整段幸存者只搬一次。掩码按原下标读取，向前写不会覆盖未读项。
                if (mask != null) for (j in start until i) {
                    val slot = target + j - start
                    mask.set(slot, mask[j])
                    if (mask[j]) returns?.get(ids[j])?.slot = slot
                }
                ids.copyInto(ids, target, start, i)
                members.copyInto(members, target, start, i)
                from.copyInto(from, target * 3, start * 3, i * 3)
                to.copyInto(to, target * 3, start * 3, i * 3)
                appearance.copyInto(appearance, target * 4, start * 4, i * 4)
                previousAppearance?.let { it.copyInto(it, target * 4, start * 4, i * 4) }
            }
            target += i - start
        }
        // 释放尾部已死对象，保留容量供下次压紧。
        members.fill(members[0], target, size)
        ids.fill(ids[0], target, size)
        mask?.clear(target, size)
        size = target
        if (directCount == size) {
            separated = null
            returns = null
        }
        lookup = null
        slices[0].tick = Long.MIN_VALUE
        return true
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
        val prior = previousAppearance
        for (i in 0 until size) {
            if (!isDirect(i)) continue
            val j = i * 3
            sample.id = ids[i]
            sample.x = start[j] + (end[j] - start[j]) * f
            sample.y = start[j + 1] + (end[j + 1] - start[j + 1]) * f
            sample.z = start[j + 2] + (end[j + 2] - start[j + 2]) * f
            sample.alpha = 1f
            val k = 4 * i + 3
            sample.scaleX = if (prior == null) appearance[k] else prior[k] + (appearance[k] - prior[k]) * f.toFloat()
            sample.scaleY = sample.scaleX
            sample.scaleZ = 1f
            sample.glowing = true
            sample.lightLevel = 0
            sample.lightIntensity = 0f
            action(sample)
        }
    }

    fun advance(runtime: RecipeRuntime, tick: Boolean = true, sequence: Long = runtime.ticks): Boolean {
        if (runtime.particleCount != size) return false
        // 推进与发布之间仍可能有编辑、冲击或成员移交，提交时再次确认。
        if (tick && supportsGridMotion && runtime.regions == null && runtime.gridMotion?.canReuseEndpoints(this) == true) {
            slices[0].tick = Long.MIN_VALUE
            transferLanes = 0
            dirty = false
            return true
        }
        return readFrame(runtime, birth = false, tick = tick, sequence = sequence)
    }

    override fun invalidatePendingFrame() {
        slices[0].tick = Long.MIN_VALUE
    }

    /** 只读取本段的配方粒子，写入尚未发布的位置和外观。工作线程不接触游戏和渲染资源。 */
    override fun write(runtime: RecipeRuntime, lane: Int, from: Int, until: Int) {
        if (runtime.particleCount != size) return
        val start = ParticlePerf.start()
        val slice = slices[lane]
        val grid = runtime.gridMotion
        val append = grid != null && slice.tick == runtime.ticks
        if (append && slice.result.cause != null) return
        slice.result = if (grid != null) readGrid(grid, slice, from, until, append)
            else readRange(runtime, false, slice, from, until)
        slice.tick = runtime.ticks
        if (start != 0L) slice.elapsed = (if (append) slice.elapsed else 0L) + (System.nanoTime() - start)
    }

    private fun readGrid(grid: RecipeGridMotion, slice: Slice, begin: Int, end: Int, append: Boolean = false): State {
        val current = to
        val output = pending
        val point = slice.point
        var changed = append && slice.result == State.MOVED
        if (!append) {
            slice.first = 0
            slice.limit = 0
            slice.transfers?.clear()
        }
        grid.positions(begin, end) { i, x, y, z, appearanceSource ->
            if (appearanceSource != null) stageAppearance(slice, i, appearanceSource.regs)
            grid.frame.positionInto(x, y, z, point)
            if (!ParticleOutput.position(point[0], point[1], point[2])) return State.INVALID_POSITION
            val j = 3 * i
            output[j] = point[0]
            output[j + 1] = point[1]
            output[j + 2] = point[2]
            if (!changed && (current[j] != point[0] || current[j + 1] != point[1] || current[j + 2] != point[2])) changed = true
        }
        return if (changed) State.MOVED else State.STILL
    }

    private fun readRange(
        runtime: RecipeRuntime, birth: Boolean, slice: Slice, begin: Int, end: Int,
    ): State {
        val current = to
        val output = pending
        var changed = false
        val point = slice.point
        val particles = runtime.instanceParticles
        slice.first = 0
        slice.limit = 0
        slice.transfers?.clear()
        for (i in begin until end) {
            val p = slots[i]
            if (particles[i] !== p || !p.alive) return State.INVALID
            val r = p.regs
            stageAppearance(slice, i, r, birth)
            runtime.frameOf(p).positionInto(p.x, p.y, p.z, point)
            val x = point[0]; val y = point[1]; val z = point[2]
            if (!ParticleOutput.position(x, y, z)) return State.INVALID_POSITION
            val j = 3 * i
            output[j] = x; output[j + 1] = y; output[j + 2] = z
            if (!changed && (current[j] != x || current[j + 1] != y || current[j + 2] != z)) changed = true
        }
        return if (changed) State.MOVED else State.STILL
    }

    private fun stageAppearance(slice: Slice, i: Int, r: DoubleArray, birth: Boolean = false) {
        if ((r[Reg.GLOW] == 0.0 || r[Reg.A].toFloat() != 1f || r[Reg.LIGHT].toInt() != 0) && isDirect(i)) {
            slice.transfer(i)
        }
        val k = 4 * i
        if (birth) {
            writeAppearance(appearance, k, r)
        } else if (appearance[k] != r[Reg.R].toFloat() || appearance[k + 1] != r[Reg.G].toFloat() ||
            appearance[k + 2] != r[Reg.B].toFloat() || appearance[k + 3].toRawBits() != r[Reg.SC].toFloat().toRawBits()) {
            val target = stagedAppearance
            // 两个变化点中间的静止段也属于本段提交区间，不能复用过期的待写值。
            if (slice.limit == 0) slice.first = k
            else if (k > slice.limit) appearance.copyInto(target, slice.limit, slice.limit, k)
            writeAppearance(target, k, r)
            slice.limit = k + 4
        }
    }

    private fun writeAppearance(target: FloatArray, k: Int, r: DoubleArray) {
        target[k] = r[Reg.R].toFloat()
        target[k + 1] = r[Reg.G].toFloat()
        target[k + 2] = r[Reg.B].toFloat()
        target[k + 3] = r[Reg.SC].toFloat()
    }

    private fun publishAppearance(sequence: Long, slice: Slice) {
        appearanceRevision++
        // 与 AppearanceBlend 一致，同一引擎刻的多次改色或缩放只保留第一个起点和最后一个终点。
        if (appearanceTick != sequence) {
            val saved = savedAppearance ?: FloatArray(appearance.size).also { savedAppearance = it }
            appearance.copyInto(saved)
            appearanceTick = sequence
        }
        stagedAppearance.copyInto(appearance, slice.first, slice.first, slice.limit)
    }

    private fun readFrame(runtime: RecipeRuntime, birth: Boolean, tick: Boolean = false, sequence: Long = runtime.ticks): Boolean {
        val lanes = runtime.motionLanes
        // 同一刻内的选区编辑必须重读当前寄存器，不能再用工作线程在编辑前写入的端点。
        val parallel = tick && lanes > 1 && slices[0].tick == runtime.ticks - 1
        val changed = if (parallel) {
            var moved = false
            for (i in 0 until lanes) {
                val slice = slices[i]
                if (slice.tick != runtime.ticks - 1) return false
                slice.result.cause?.let { failure = it; return false }
                if (ParticlePerf.enabled) ParticlePerf.directSync(slice.elapsed)
                if (slice.result == State.MOVED) moved = true
            }
            moved
        } else {
            val grid = runtime.gridMotion
            val state = if (grid != null && !birth) readGrid(grid, slices[0], 0, size)
                else readRange(runtime, birth, slices[0], 0, size)
            state.cause?.let { failure = it; return false }
            state == State.MOVED
        }
        slices[0].tick = Long.MIN_VALUE
        transferLanes = if (parallel) lanes else 1
        transferCount = 0
        for (i in 0 until transferLanes) transferCount += slices[i].transfers?.cardinality() ?: 0
        if (birth && transferCount == size) {
            failure = when {
                members.all { it.regs[Reg.A].toFloat() != 1f } -> RouteCause.ALPHA
                members.all { it.regs[Reg.GLOW] == 0.0 } -> RouteCause.SHADING
                members.all { it.regs[Reg.LIGHT].toInt() != 0 } -> RouteCause.LIGHT
                else -> RouteCause.APPEARANCE
            }
            return false
        }
        val corrected = if (tick && !birth) runtime.regions?.takeIf { it.hasCorrections } else null
        val lastPosition = positionTick != Long.MIN_VALUE && positionTick != sequence
        val lastAppearance = appearanceTick != Long.MIN_VALUE && appearanceTick != sequence
        dirty = birth || changed || corrected != null || lastPosition || lastAppearance
        if (lastAppearance) appearanceTick = Long.MIN_VALUE
        for (i in 0 until (if (parallel) lanes else 1)) {
            val slice = slices[i]
            if (slice.limit != 0) {
                publishAppearance(sequence, slice)
                dirty = true
            }
        }
        if (birth || changed || lastPosition || corrected != null) {
            val output = pending
            val current = to
            // 明确改位置时依旧从最近端点衔接，仅修改外观时保留本刻位置插值。
            pending = from
            from = current
            to = output
            if (birth) output.copyInto(from)
            // 通过全部分片校验后再发布起点。删除和压紧后，原发射序号仍有序，但不再等于槽位。
            corrected?.forEachCorrection { index, x, y, z ->
                var slot = 0
                var limit = size
                while (slot < limit) {
                    val mid = (slot + limit) ushr 1
                    if (slots[mid].index < index) slot = mid + 1 else limit = mid
                }
                if (slot < size && slots[slot].index == index && ParticleOutput.position(x, y, z)) {
                    from[3 * slot] = x
                    from[3 * slot + 1] = y
                    from[3 * slot + 2] = z
                }
            }
            positionTick = if ((changed || corrected != null) && !birth) sequence else Long.MIN_VALUE
        }
        // 仅在本刻所有独立成员的外观已提交、没有待移交成员时，才可省略后续的逐颗读取。
        if (supportsGridMotion) runtime.gridMotion?.let { grid ->
            // 插值仍需在下一个引擎刻收尾，不能把尚未合拢的端点当作静止帧。
            val settled = positionTick == Long.MIN_VALUE && appearanceTick == Long.MIN_VALUE
            grid.framePublished(if (settled) this else null)
            if (parallel) grid.rejoinSettled()
        }
        return true
    }

    companion object {
        const val MIN_SIZE = 1024

        fun supports(runtime: RecipeRuntime, anchor: RecipeAnchor) = restriction(runtime, anchor) == null

        fun restriction(runtime: RecipeRuntime, anchor: RecipeAnchor): RouteCause? {
            val recipe = runtime.recipe
            val look = recipe.visual
            return when {
                anchor.entity != null || anchor.entityId >= 0 || recipe.follow || recipe.orbit.isNotBlank() -> RouteCause.ANCHOR
                !recipe.phases?.frame.isNullOrEmpty() -> RouteCause.FRAME
                !runtime.independentMotion -> RouteCause.DEPENDENCY
                recipe.spacing > 0.0 || recipe.simulationRange > 0.0 || recipe.seeds is ProceduralSamples.Curve ||
                    recipe.rate < recipe.seeds.size || recipe.kill.trim() != "false" ||
                    (!runtime.burst && recipe.emitUntilTick != recipe.emitFromTick + 1 &&
                        (recipe.maxAlive != recipe.seeds.size || recipe.lifetime > 0)) -> RouteCause.STREAM
                recipe.lifeCurve != null || recipe.strandSamples != 0 || recipe.subEmit != null ||
                    recipe.emissions.isNotEmpty() -> RouteCause.GEOMETRY
                look.lightLevel != 0 -> RouteCause.LIGHT
                !look.copy().apply { glowing = false }.isPristine() -> RouteCause.GEOMETRY
                else -> null
            }
        }

        fun create(owner: UUID, runtime: RecipeRuntime, epoch: Long, nextId: () -> UUID): RecipeInstances? =
            create(owner, runtime, epoch, nextId) {}

        fun create(
            owner: UUID, runtime: RecipeRuntime, epoch: Long, nextId: () -> UUID, failed: (RouteCause) -> Unit,
        ): RecipeInstances? {
            val look = ResolvedVisual.of(runtime.recipe.visual, 1f)
            val instances = RecipeInstances(owner, runtime, epoch, look, nextId)
            if (instances.readFrame(runtime, true)) return instances
            failed(instances.failure)
            return null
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
        count += batch.directCount
    }

    fun detach(batch: RecipeInstances) {
        check(batches.remove(batch))
        count -= batch.directCount
        if (count == 0) ParticleInstanceDraws.releaseDirect(this)
        invalidate()
    }

    fun compact(batch: RecipeInstances, runtime: RecipeRuntime): Boolean {
        val before = batch.directCount
        if (!batch.compact(runtime)) return false
        count += batch.directCount - before
        invalidate()
        return true
    }

    fun separate(batch: RecipeInstances, slot: Int, temporary: Boolean) {
        batch.separate(slot, temporary)
        count--
        invalidate()
    }

    fun rejoin(batch: RecipeInstances, slot: Int) {
        batch.rejoin(slot)
        count++
        invalidate()
    }

    fun pin(id: UUID) {
        for (i in batches.indices) {
            val batch = batches[i]
            if (batch.pin(id)) {
                if (ParticleRoutes.session != null) ClientParticleSources.observePin(batch.owner)
                return
            }
        }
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
