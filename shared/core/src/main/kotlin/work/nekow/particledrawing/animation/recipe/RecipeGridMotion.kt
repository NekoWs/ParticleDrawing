package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AGE
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AX
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AZ
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.DT
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.DX
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.LIFE
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.PROGRESS
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.SX
import work.nekow.particledrawing.util.VisualMath
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.animation.script.ScalarOp
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ProceduralSamples
import java.util.BitSet

/**
 * 在完整的平面网格上，若每个运动槽始终只依赖行或列，第一列和第一行就包含了全部状态。
 * 代表粒子和局部脱离的成员仍走原编译程序和积分。所有权仅限未交出粒子的实例批。
 */
internal class RecipeGridMotion private constructor(
    private val width: Int,
    private val particles: List<RecipeRuntime.Particle>,
    dependencies: IntArray,
    written: BooleanArray,
    divisorAxes: Int,
) {
    val frame = particles[0].birthFrame
    private val columns = Array(width) { particles[it] }
    private val rows = Array(particles.size / width) { particles[it * width] }
    private val columnSlots = dependencies.indices.filter { written[it] && dependencies[it] == COLUMN }.toIntArray()
    private val rowSlots = dependencies.indices.filter { written[it] && dependencies[it] != COLUMN }.toIntArray()
    private val xColumn = dependencies[Reg.X] == COLUMN
    private val yColumn = dependencies[Reg.Y] == COLUMN
    private val zColumn = dependencies[Reg.Z] == COLUMN
    private val x = DoubleArray(if (xColumn) columns.size else rows.size)
    private val y = DoubleArray(if (yColumn) columns.size else rows.size)
    private val z = DoubleArray(if (zColumn) columns.size else rows.size)
    private val independent = BitSet()
    private val independentByBlock = IntArray((particles.size - 1) / BLOCK + 1)
    private val appearanceEdits = BitSet()
    // 仅在实例批已经接收完整静止端点时有效。跨过一次发布也不能丢失中间的坐标变化。
    private var published: RecipeMotionWorkers.Output? = null
    private val rowCounts = if (divisorAxes and ROW != 0) IntArray(rows.size) else null
    private val columnCounts = if (divisorAxes and COLUMN != 0) IntArray(width) else null
    private val motionDivisor = divisorAxes and MOTION != 0
    private val candidates = IntArray(width)
    private val rejoinSpan = (particles.size + 31) / 32
    private var rejoinCursor = 0
    var independentCount = 0
        private set
    var needsExpansion = false
        private set

    init { updateCoordinates() }

    inline fun advance(step: (RecipeRuntime.Particle) -> Unit) {
        for (p in columns) step(p)
        for (i in 1 until rows.size) step(rows[i])
        updateCoordinates()
    }

    private fun updateCoordinates() {
        updateAxis(x, if (xColumn) columns else rows, Reg.X)
        updateAxis(y, if (yColumn) columns else rows, Reg.Y)
        updateAxis(z, if (zColumn) columns else rows, Reg.Z)
    }

    private fun updateAxis(axis: DoubleArray, source: Array<RecipeRuntime.Particle>, slot: Int) {
        for (i in axis.indices) {
            val v = source[i].regs[slot]
            if (published != null && axis[i].toRawBits() != v.toRawBits()) published = null
            axis[i] = v
        }
    }

    fun canReuseEndpoints(output: RecipeMotionWorkers.Output?) =
        published != null && published === output && independentCount == 0 && appearanceEdits.isEmpty

    /** 每个槽位都要写端点，独立成员还要积分。按块估算前缀工作量，仍让每条线程处理连续的出生序号。 */
    fun boundary(lane: Int, lanes: Int): Int {
        val size = particles.size
        if (lane == lanes) return size
        if (independentCount == 0 || independentCount == size) return (size.toLong() * lane / lanes).toInt()
        val target = (size + independentCount.toLong() * EXTRA_WORK) * lane / lanes
        var cumulative = 0L
        for (i in independentByBlock.indices) {
            val length = minOf(BLOCK, size - i * BLOCK)
            val cost = length + independentByBlock[i] * EXTRA_WORK
            if (cumulative + cost >= target) {
                return i * BLOCK + ((target - cumulative) * length / cost).toInt()
            }
            cumulative += cost
        }
        return size
    }

    inline fun forIndependent(begin: Int, end: Int, step: (RecipeRuntime.Particle) -> Unit) {
        if (independentCount == particles.size) {
            for (i in begin until end) step(particles[i])
            return
        }
        var i = independent.nextSetBit(begin)
        while (i >= 0 && i < end) {
            step(particles[i])
            i = independent.nextSetBit(i + 1)
        }
    }

    inline fun positions(begin: Int, end: Int, write: (Int, Double, Double, Double, RecipeRuntime.Particle?) -> Unit) {
        var edit = appearanceEdits.nextSetBit(begin)
        if (independentCount == particles.size) {
            for (i in begin until end) {
                val p = particles[i]
                write(i, p.x, p.y, p.z, if (i == edit) p else null)
                if (i == edit) edit = appearanceEdits.nextSetBit(i + 1)
            }
            return
        }
        var row = begin / width
        var col = begin % width
        var next = independent.nextSetBit(begin)
        for (i in begin until end) {
            // 编辑后又被冲击的成员同时在两个集合中，只发布一次。
            val edited = if (i == edit) {
                edit = appearanceEdits.nextSetBit(i + 1)
                particles[i]
            } else null
            if (i == next) {
                val p = particles[i]
                write(i, p.x, p.y, p.z, edited)
                next = independent.nextSetBit(i + 1)
            } else {
                write(i, x[if (xColumn) col else row], y[if (yColumn) col else row], z[if (zColumn) col else row], edited)
            }
            if (++col == width) {
                col = 0
                row++
            }
        }
    }

    fun apply(velocity: RegionVelocity, world: Boolean, selected: LongArray?): Int {
        val probe = RegionProbe()
        val transform = if (world) frame else null
        var hits = 0
        // 先处理已经脱离的粒子，再按行列排除候选。新脱离的成员不能在本次再次命中。
        forIndependent(0, particles.size) { p ->
            if (velocity.applyTo(p, transform, selected, probe)) hits++
        }
        if (independentCount == particles.size) return hits
        val shape = velocity.geometry
        val bounds = if (world) shape.bounds.inFrame(frame) else null
        fun acceptsX(v: Double) = if (bounds == null) shape.mayHitX(v) else v in bounds.min.x..bounds.max.x
        fun acceptsY(v: Double) = if (bounds == null) shape.mayHitY(v) else v in bounds.min.y..bounds.max.y
        fun acceptsZ(v: Double) = if (bounds == null) shape.mayHitZ(v) else v in bounds.min.z..bounds.max.z
        var count = 0
        for (col in columns.indices) {
            if (xColumn && !acceptsX(x[col]) || yColumn && !acceptsY(y[col]) || zColumn && !acceptsZ(z[col])) continue
            candidates[count++] = col
        }
        if (count == 0) return hits
        for (row in rows.indices) {
            if (!xColumn && !acceptsX(x[row]) || !yColumn && !acceptsY(y[row]) || !zColumn && !acceptsZ(z[row])) continue
            for (j in 0 until count) {
                val col = candidates[j]
                val i = row * width + col
                if (independent[i]) continue
                if (applyCandidate(velocity, transform, selected, probe, row, col, i)) hits++
            }
        }
        return hits
    }

    private fun applyCandidate(
        velocity: RegionVelocity, transform: RecipeFrame?, selected: LongArray?, probe: RegionProbe,
        row: Int, col: Int, i: Int,
    ) = velocity.applyAt(i.toLong(), x[if (xColumn) col else row], y[if (yColumn) col else row],
        z[if (zColumn) col else row], transform, selected, probe) { detach(i) }

    val age get() = columns[0].age

    /** 初生投影发生在决定是否启用网格前。为被投影的代表恢复一份未受力的行列状态。 */
    fun projectBirths(changed: BitSet) {
        var i = changed.nextSetBit(0)
        while (i >= 0 && i < particles.size) {
            val p = detach(i)
            if (i < width || i % width == 0) {
                val r = if (i < width) columns[i].regs else rows[i / width].regs
                // bind 已排除出生时写入位置、速度和加速度的程序。
                r[Reg.X] = p.seed.position.x
                r[Reg.Y] = p.seed.position.y
                r[Reg.Z] = p.seed.position.z
                r[Reg.VX] = 0.0; r[Reg.VY] = 0.0; r[Reg.VZ] = 0.0
            }
            i = changed.nextSetBit(i + 1)
        }
        updateCoordinates()
    }

    private class Start(val x: DoubleArray, val y: DoubleArray, val z: DoubleArray)
    private var start: Start? = null
    private var maxRadius = -1.0
    private fun radius(scale: Double) = scale.toFloat() * VisualMath.EDITOR_TO_MC_SCALE * kotlin.math.sqrt(2.0)

    fun edited(p: RecipeRuntime.Particle) {
        // 脱离只改变运动，外观仍由显式编辑写入。混合编辑、透明移交也要等整批发布后再清位。
        appearanceEdits.set(p.index.toInt())
        if (independent[p.index.toInt()]) return
        // 下一刻可能在发布外观前先做区域避让，放大后立即扩展裁剪范围。
        if (maxRadius >= 0.0) maxRadius = maxOf(maxRadius, radius(p.regs[Reg.SC]))
    }

    fun framePublished(settled: RecipeMotionWorkers.Output?) {
        appearanceEdits.clear()
        published = if (independentCount == 0) settled else null
    }

    fun saveStart() {
        val old = start
        if (old == null) {
            start = Start(x.copyOf(), y.copyOf(), z.copyOf())
            return
        }
        x.copyInto(old.x); y.copyInto(old.y); z.copyInto(old.z)
    }

    /** 先按行、列的运动区间剔除。只在主线程拆分命中成员，然后工作分片才读取位集。 */
    fun applyFields(batch: RegionBatch, runtime: RecipeRuntime, fast: RecipeFast) {
        if (independentCount == particles.size) return
        val old = checkNotNull(start)
        val bounds = batch.inFrame(frame)
        // 共享路径不允许逐刻修改外观，独立成员另用各自的实际尺寸。
        if (batch.extent && maxRadius < 0.0) {
            maxRadius = radius(particles.maxOf { it.regs[Reg.SC] })
        }
        val pad = if (batch.extent) maxRadius else 0.0
        fun possible(k: Int, column: Boolean): Boolean =
            (xColumn != column || maxOf(x[k], old.x[k]) + pad >= bounds.min.x && minOf(x[k], old.x[k]) - pad <= bounds.max.x) &&
            (yColumn != column || maxOf(y[k], old.y[k]) + pad >= bounds.min.y && minOf(y[k], old.y[k]) - pad <= bounds.max.y) &&
            (zColumn != column || maxOf(z[k], old.z[k]) + pad >= bounds.min.z && minOf(z[k], old.z[k]) - pad <= bounds.max.z)
        var count = 0
        for (col in columns.indices) if (possible(col, true)) candidates[count++] = col
        if (count == 0) return
        val lane = batch.lanes.last()
        for (row in rows.indices) {
            if (!possible(row, false)) continue
            for (j in 0 until count) {
                val col = candidates[j]
                val i = row * width + col
                if (independent[i]) continue
                applyFieldsAt(i, lane, runtime, fast, old.x[if (xColumn) col else row],
                    old.y[if (yColumn) col else row], old.z[if (zColumn) col else row])
            }
        }
    }

    private fun applyFieldsAt(
        i: Int, lane: RegionLane, runtime: RecipeRuntime, fast: RecipeFast,
        oldX: Double, oldY: Double, oldZ: Double,
    ) {
        val p = current(i)
        val r = p.regs
        val a = p.x; val b = p.y; val c = p.z
        val u = r[Reg.VX]; val v = r[Reg.VY]; val w = r[Reg.VZ]
        lane.priorSize = r[Reg.SC]
        if (lane.accelerates) {
            lane.accelerate(p, frame, oldX, oldY, oldZ)
            // 与逐颗路径相同的加法顺序，不对脚本指定位置的轴重新积分。
            if (!fast.writesX) r[Reg.X] = oldX + r[Reg.VX]
            if (!fast.writesY) r[Reg.Y] = oldY + r[Reg.VY]
            if (!fast.writesZ) r[Reg.Z] = oldZ + r[Reg.VZ]
        }
        lane.finish(p, runtime, oldX, oldY, oldZ)
        val dx = p.x; val dy = p.y; val dz = p.z
        val vx = r[Reg.VX]; val vy = r[Reg.VY]; val vz = r[Reg.VZ]
        // 与重新归并的规则一致，正负零也能改变下一刻的公式结果。
        if (dx.toRawBits() == a.toRawBits() && dy.toRawBits() == b.toRawBits() && dz.toRawBits() == c.toRawBits() &&
            vx.toRawBits() == u.toRawBits() && vy.toRawBits() == v.toRawBits() && vz.toRawBits() == w.toRawBits()) return
        // 行列代表可能就是 p。先还原共享状态再拆分，避免单点改动传播到同一整行。
        r[Reg.X] = a; r[Reg.Y] = b; r[Reg.Z] = c
        r[Reg.VX] = u; r[Reg.VY] = v; r[Reg.VZ] = w
        detach(i)
        r[Reg.X] = dx; r[Reg.Y] = dy; r[Reg.Z] = dz
        r[Reg.VX] = vx; r[Reg.VY] = vy; r[Reg.VZ] = vz
    }

    /** 行列可以折返，须覆盖块内所有代表值。脱离者按实际坐标扩展原块，位集仍按出生顺序读取。 */
    fun selectionCandidates(test: GridSelection): BitSet? {
        val side = 8
        val result = BitSet(particles.size)
        for (row in rows.indices step side) {
            val bottom = minOf(row + side, rows.size)
            for (col in columns.indices step side) {
                val right = minOf(col + side, width)
                test.x.load(x, if (xColumn) col else row, side)
                test.y.load(y, if (yColumn) col else row, side)
                test.z.load(z, if (zColumn) col else row, side)
                if (independentCount != 0) {
                    for (r in row until bottom) {
                        for (i in r * width + col until r * width + right) {
                            if (!independent[i]) continue
                            val p = particles[i]
                            test.x.include(p.x)
                            test.y.include(p.y)
                            test.z.include(p.z)
                        }
                    }
                }
                if (!(test.mayHit() ?: return null)) continue
                for (r in row until bottom) result.set(r * width + col, r * width + right)
            }
        }
        return result
    }

    /** 选择器读取当前状态，不改变选区未提交时的共享关系。 */
    fun current(i: Int): RecipeRuntime.Particle {
        val p = particles[i]
        if (i >= width && i % width != 0 && !independent[i] && columns[0].age != 0) {
            restore(p, columns[i % width].regs, rows[i / width])
        }
        return p
    }

    fun detach(i: Int): RecipeRuntime.Particle {
        val p = current(i)
        if (independent[i]) return p
        val row = i / width
        val col = i % width
        if (row == 0 || col == 0) {
            // 原对象保留身份和外部修改，副本延续未受影响的运动。原点只推进一次。
            val shared = RecipeRuntime.Particle(p.index, p.seed, p.lifetime, p.regs.copyOf(), p.slots)
            shared.age = p.age
            shared.birthFrame = p.birthFrame
            if (row == 0) columns[col] = shared
            if (col == 0) rows[row] = shared
        }
        independent.set(i)
        independentByBlock[i / BLOCK]++
        independentCount++
        // 除数对应的行、列或整墙失去最后一个共享成员时，旧轨迹可能独自触发除零。
        if (rowCounts != null && ++rowCounts[row] == width ||
            columnCounts != null && ++columnCounts[col] == rows.size ||
            motionDivisor && independentCount == particles.size) {
            needsExpansion = true
        }
        return p
    }

    /** 各分片完成且本刻外观已发布。只在主线程更改位集和代表，整墙受击时也保留原轨迹。 */
    fun rejoinSettled() {
        if (independentCount == 0) return
        // 少量成员直接检查，大批冲击的检查分摊到连续的 32 刻。
        val small = independentCount <= 64
        val begin = if (small) 0 else rejoinCursor
        val end = if (small) particles.size else minOf(particles.size, begin + rejoinSpan)
        rejoinCursor = if (end == particles.size) 0 else end
        var i = independent.nextSetBit(begin)
        while (i >= 0 && i < end) {
            val row = i / width
            val col = i % width
            val p = particles[i]
            if (matches(p.regs, columns[col].regs, columnSlots) && matches(p.regs, rows[row].regs, rowSlots)) {
                // 首行和首列的真身重新参与推进，原点同时代表两轴。
                if (row == 0) columns[col] = p
                if (col == 0) rows[row] = p
                // 独立期间可能放大过，后续区域避让仍须覆盖该成员的可见范围。
                if (maxRadius >= 0.0) maxRadius = maxOf(maxRadius, radius(p.regs[Reg.SC]))
                independent.clear(i)
                independentByBlock[i / BLOCK]--
                independentCount--
                if (rowCounts != null) rowCounts[row]--
                if (columnCounts != null) columnCounts[col]--
            }
            i = independent.nextSetBit(i + 1)
        }
    }

    private fun matches(actual: DoubleArray, shared: DoubleArray, slots: IntArray): Boolean {
        // 后续改参可能放大任意微小差异，连正负零和临时槽也必须精确一致。
        for (slot in slots) if (actual[slot].toRawBits() != shared[slot].toRawBits()) return false
        return true
    }

    fun expand() {
        // 未推进过时临时槽还属于出生程序，各颗粒子的值可能不同。
        if (columns[0].age == 0) return
        // 以整行为单位分片，所有线程只读第一行和第一列，调用方在全部写回后才接管。
        RecipeMotionWorkers(RecipeMotionWorkers.lanes, RecipeMotionWorkers.pool) { _, begin, end ->
            for (row in maxOf(1, begin) until end) expandRow(row)
            false
        }.run(rows.size)
    }

    private fun expandRow(row: Int) {
        val source = rows[row]
        val start = row * width
        for (col in 1 until width) {
            if (independent[start + col]) continue
            restore(particles[start + col], columns[col].regs, source)
        }
    }

    private fun restore(p: RecipeRuntime.Particle, column: DoubleArray, source: RecipeRuntime.Particle) {
        p.age = source.age
        val target = p.regs
        val row = source.regs
        for (slot in columnSlots) target[slot] = column[slot]
        for (slot in rowSlots) target[slot] = row[slot]
    }

    companion object {
        // 固定大小的块仅用于估算分界。每个独立成员在写端点外，还要读取寄存器、执行公式和积分。
        private const val BLOCK = 256
        private const val EXTRA_WORK = 6
        private const val COLUMN = 1
        private const val ROW = 2
        private const val BOTH = COLUMN or ROW
        private const val MOTION = 4

        /** 仅在直线寄存器程序绑定成功后调用，不接受随机、分支、外观写入或逐颗输入。 */
        fun bind(recipe: ParticleRecipe, fast: RecipeFast, particles: List<RecipeRuntime.Particle>): RecipeGridMotion? {
            val grid = recipe.seeds as? ProceduralSamples.Grid ?: return null
            if (grid.size != particles.size || particles.first().age != 0 || recipe.lifetime > 0 || recipe.spacing != 0.0 ||
                recipe.where.trim() != "true" || recipe.kill.trim() != "false" || recipe.state.isNotEmpty() ||
                recipe.lets.isNotEmpty() || recipe.emitterUpdate.isNotEmpty()) return null
            // 完整首批、无筛选或间距发射，且未交出成员。出生只改外观时，位置必为种子，速度与加速度均为 +0。
            val changesMotion = fast.birth.program.compileRegisters { ops, args, _ ->
                ops.indices.any { ops[it] == ScalarOp.POP_REG && motionSlot(args[it]) }
            }
            if (changesMotion) return null
            val sizes = intArrayOf(grid.nx, grid.ny, grid.nz)
            val axes = sizes.indices.filter { sizes[it] > 1 }
            if (axes.size != 2 || axes.any { sizes[it] < 8 }) return null
            val width = sizes[axes.first()]
            val deps = IntArray(fast.regCount) { BOTH }
            val written = BooleanArray(fast.regCount)
            for (slot in intArrayOf(Reg.N, Reg.T, AGE, PROGRESS, DT, LIFE)) deps[slot] = 0
            written[Reg.T] = true
            written[AGE] = true
            for (axis in sizes.indices) {
                val mask = when (axis) {
                    axes.first() -> COLUMN
                    axes.last() -> ROW
                    else -> 0
                }
                deps[Reg.X + axis] = mask or MOTION
                deps[DX + axis] = mask
                deps[SX + axis] = mask
                deps[Reg.VX + axis] = MOTION
                deps[AX + axis] = MOTION
                written[Reg.X + axis] = true
                written[Reg.VX + axis] = true
                // 未由公式写入的加速度也能被单颗编辑改变，并在下刻继续参与积分。
                written[AX + axis] = true
            }
            val divisorAxes = analyze(fast, deps, written) ?: return null
            for (slot in deps.indices) deps[slot] = deps[slot] and BOTH
            return RecipeGridMotion(width, particles, deps, written, divisorAxes)
        }

        private fun motionSlot(slot: Int) = slot in Reg.X..Reg.Z || slot in Reg.VX..Reg.VZ || slot in AX..AZ

        // 用行列依赖替代栈里的 double。反复传播到不再变化，避免下一刻通过速度或位置发生跨轴耦合。
        private fun analyze(fast: RecipeFast, deps: IntArray, written: BooleanArray): Int? =
            fast.tick.program.compileRegisters { ops, args, _ ->
                val stack = IntArray(fast.tickStack.size)
                var divisorAxes = 0
                var changed: Boolean
                do {
                    changed = false
                    var top = 0
                    for (i in ops.indices) {
                        val arg = args[i]
                        when (val op = ops[i]) {
                            ScalarOp.PUSH_CONST -> stack[top++] = 0
                            ScalarOp.PUSH_REG -> stack[top++] = deps[arg]
                            ScalarOp.POP_REG -> {
                                if (arg < fast.base && !motionSlot(arg)) return@compileRegisters null
                                val mask = stack[--top] or (if (arg < fast.base) deps[arg] else 0)
                                if (mask and BOTH == BOTH) return@compileRegisters null
                                if (arg < fast.base && mask != deps[arg]) changed = true
                                written[arg] = true
                                deps[arg] = mask
                            }
                            else -> {
                                if (op.pops <= 0) return@compileRegisters null
                                // 只有读取可被冲击或编辑改变的运动量，除数才可能与旧轨迹不同。
                                if (op == ScalarOp.DIV && stack[top - 1] and MOTION != 0) {
                                    divisorAxes = divisorAxes or stack[top - 1]
                                }
                                var mask = 0
                                repeat(op.pops) { mask = mask or stack[--top] }
                                stack[top++] = mask
                            }
                        }
                    }
                    for (axis in 0..2) {
                        val v = Reg.VX + axis
                        val p = Reg.X + axis
                        val velocity = deps[v] or deps[AX + axis]
                        val position = deps[p] or velocity
                        if (position and BOTH == BOTH) return@compileRegisters null
                        if (deps[v] != velocity || deps[p] != position) changed = true
                        deps[v] = velocity
                        deps[p] = position
                    }
                } while (changed)
                divisorAxes
            }
    }
}
