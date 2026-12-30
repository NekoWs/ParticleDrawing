package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AGE
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AX
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.AZ
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.DT
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.DX
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.LIFE
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.PROGRESS
import work.nekow.particledrawing.animation.recipe.RecipeExpressions.Companion.SX
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.animation.script.ScalarOp
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ProceduralSamples

/**
 * 在完整的平面网格上，若每个运动槽始终只依赖行或列，第一列和第一行就包含了全部状态。
 * 代表粒子仍走原编译程序和积分，其他成员只在退出共享时展开。所有权仅限未交出粒子的实例批。
 */
internal class RecipeGridMotion private constructor(
    private val width: Int,
    private val particles: List<RecipeRuntime.Particle>,
    dependencies: IntArray,
    written: BooleanArray,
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

    inline fun advance(step: (RecipeRuntime.Particle) -> Unit) {
        for (p in columns) step(p)
        for (i in 1 until rows.size) step(rows[i])
        for (i in x.indices) x[i] = (if (xColumn) columns else rows)[i].x
        for (i in y.indices) y[i] = (if (yColumn) columns else rows)[i].y
        for (i in z.indices) z[i] = (if (zColumn) columns else rows)[i].z
    }

    inline fun positions(begin: Int, end: Int, write: (Int, Double, Double, Double) -> Unit) {
        var row = begin / width
        var col = begin % width
        for (i in begin until end) {
            write(i, x[if (xColumn) col else row], y[if (yColumn) col else row], z[if (zColumn) col else row])
            if (++col == width) {
                col = 0
                row++
            }
        }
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
            if (!separable(fast, deps, written)) return null

            return RecipeGridMotion(width, particles, deps, written)
        }

        private fun motionSlot(slot: Int) = slot in Reg.X..Reg.Z || slot in Reg.VX..Reg.VZ || slot in AX..AZ

        // 用行列依赖替代栈里的 double。反复传播到不再变化，避免下一刻通过速度或位置发生跨轴耦合。
        private fun separable(fast: RecipeFast, deps: IntArray, written: BooleanArray): Boolean =
            fast.tick.program.compileRegisters { ops, args, _ ->
                val stack = IntArray(fast.tickStack.size)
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
                                if (arg < fast.base && !motionSlot(arg)) return@compileRegisters false
                                val mask = stack[--top] or (if (arg < fast.base) deps[arg] else 0)
                                if (mask == BOTH) return@compileRegisters false
                                if (arg < fast.base && mask != deps[arg]) changed = true
                                written[arg] = true
                                deps[arg] = mask
                            }
                            else -> {
                                if (op.pops <= 0) return@compileRegisters false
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
                        if (position == BOTH) return@compileRegisters false
                        if (deps[v] != velocity || deps[p] != position) changed = true
                        deps[v] = velocity
                        deps[p] = position
                    }
                } while (changed)
                true
            }
    }
}
