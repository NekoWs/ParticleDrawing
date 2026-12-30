package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AGE
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AX
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AZ
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.DT
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.DX
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.LIFE
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.PROGRESS
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.SX
import work.nekow.particledrawing.animation.script.RandState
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
    private val rowCounts = if (divisorAxes and ROW != 0) IntArray(rows.size) else null
    private val columnCounts = if (divisorAxes and COLUMN != 0) IntArray(width) else null
    private val candidates = IntArray(width)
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
        for (i in x.indices) x[i] = (if (xColumn) columns else rows)[i].x
        for (i in y.indices) y[i] = (if (yColumn) columns else rows)[i].y
        for (i in z.indices) z[i] = (if (zColumn) columns else rows)[i].z
    }

    inline fun forIndependent(begin: Int, end: Int, step: (RecipeRuntime.Particle) -> Unit) {
        var i = independent.nextSetBit(begin)
        while (i >= 0 && i < end) {
            step(particles[i])
            i = independent.nextSetBit(i + 1)
        }
    }

    inline fun positions(begin: Int, end: Int, write: (Int, Double, Double, Double, RecipeRuntime.Particle?) -> Unit) {
        var row = begin / width
        var col = begin % width
        var next = independent.nextSetBit(begin)
        for (i in begin until end) {
            if (i == next) {
                val p = particles[i]
                write(i, p.x, p.y, p.z, p)
                next = independent.nextSetBit(i + 1)
            } else {
                write(i, x[if (xColumn) col else row], y[if (yColumn) col else row], z[if (zColumn) col else row], null)
            }
            if (++col == width) {
                col = 0
                row++
            }
        }
    }

    fun apply(impulse: RecipeSegmentImpulse) {
        val random = RandState(0)
        // 已脱离的粒子可能远离原行列，按真实位置判断，且只承受一次冲击。
        forIndependent(0, particles.size) { p -> impulse.applyTo(p, random) }
        var count = 0
        for (col in columns.indices) {
            if (xColumn && !impulse.mayHitX(x[col]) || yColumn && !impulse.mayHitY(y[col]) ||
                zColumn && !impulse.mayHitZ(z[col])) continue
            candidates[count++] = col
        }
        if (count == 0) return
        for (row in rows.indices) {
            if (!xColumn && !impulse.mayHitX(x[row]) || !yColumn && !impulse.mayHitY(y[row]) ||
                !zColumn && !impulse.mayHitZ(z[row])) continue
            for (j in 0 until count) {
                val col = candidates[j]
                val i = row * width + col
                if (!independent[i]) applyCandidate(impulse, random, row, col, i)
            }
        }
    }

    private fun applyCandidate(impulse: RecipeSegmentImpulse, random: RandState, row: Int, col: Int, i: Int) {
        impulse.applyAt(x[if (xColumn) col else row], y[if (yColumn) col else row],
            z[if (zColumn) col else row], random) { detach(i) }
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
        independentCount++
        // 仅当除数依赖该行/列时，最后一个共享成员脱离后才有额外的除零风险。
        // 独立成员占多数时，直接按连续区间执行，省去位集查找。
        if (rowCounts != null && ++rowCounts[row] == width ||
            columnCounts != null && ++columnCounts[col] == rows.size || independentCount > particles.size / 2) {
            needsExpansion = true
        }
        return p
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
        private const val COLUMN = 1
        private const val ROW = 2
        private const val BOTH = COLUMN or ROW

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
                deps[Reg.X + axis] = mask
                deps[DX + axis] = mask
                deps[SX + axis] = mask
                deps[Reg.VX + axis] = 0
                deps[AX + axis] = 0
                written[Reg.X + axis] = true
                written[Reg.VX + axis] = true
            }
            val divisorAxes = analyze(fast, deps, written) ?: return null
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
                                if (mask == BOTH) return@compileRegisters null
                                if (arg < fast.base && mask != deps[arg]) changed = true
                                written[arg] = true
                                deps[arg] = mask
                            }
                            else -> {
                                if (op.pops <= 0) return@compileRegisters null
                                if (op == ScalarOp.DIV) divisorAxes = divisorAxes or stack[top - 1]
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
                        if (position == BOTH) return@compileRegisters null
                        if (deps[v] != velocity || deps[p] != position) changed = true
                        deps[v] = velocity
                        deps[p] = position
                    }
                } while (changed)
                divisorAxes
            }
    }
}
