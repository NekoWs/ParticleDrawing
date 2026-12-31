package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.*
import kotlin.math.abs
import kotlin.math.pow

/** 仅排除必假的块。沿原表达式求区间，不重排运算，不用容差。null 让整次选择走原路径。 */
internal class GridSelection(private val condition: Node, depth: Int) {
    class Bounds {
        var lo = 0.0
        var hi = 0.0

        fun set(min: Double, max: Double) {
            lo = min
            hi = max
        }

        fun load(axis: DoubleArray, start: Int, size: Int) {
            set(axis[start], axis[start])
            for (i in start + 1 until minOf(start + size, axis.size)) include(axis[i])
        }

        fun include(v: Double) = set(minOf(lo, v), maxOf(hi, v))

        fun magnitude(square: Boolean) {
            val a = if (square) lo.pow(2.0) else abs(lo)
            val b = if (square) hi.pow(2.0) else abs(hi)
            set(if (lo <= 0.0 && hi >= 0.0) 0.0 else minOf(a, b), maxOf(a, b))
        }
    }

    val x = Bounds()
    val y = Bounds()
    val z = Bounds()
    // 与同一条件的寄存器程序按相同顺序入栈，块之间复用区间。
    private val stack = Array(depth) { Bounds() }

    fun mayHit(node: Node = condition): Boolean? {
        if (node !is BinaryNode) return null
        if (node.op == "&&" || node.op == "||") {
            // 两侧都须在白名单内，不能因一侧恒假就跳过另一侧可能抛出的异常。
            val a = mayHit(node.left) ?: return null
            val b = mayHit(node.right) ?: return null
            return if (node.op == "&&") a && b else a || b
        }
        val a = value(node.left, 0) ?: return null
        val b = value(node.right, 1) ?: return null
        return when (node.op) {
            "<" -> a.lo < b.hi
            "<=" -> a.lo <= b.hi
            ">" -> a.hi > b.lo
            ">=" -> a.hi >= b.lo
            "==" -> a.lo <= b.hi && b.lo <= a.hi
            else -> null
        }
    }

    private fun value(node: Node, slot: Int): Bounds? {
        val out = stack.getOrNull(slot) ?: return null
        when (node) {
            is NumNode -> out.set(node.value, node.value)
            is VarNode -> {
                val a = when (node.name) {
                    "pos.x" -> x
                    "pos.y" -> y
                    "pos.z" -> z
                    else -> return null
                }
                out.set(a.lo, a.hi)
            }
            is UnaryNode -> {
                if (node.op != "-") return null
                val a = value(node.operand, slot) ?: return null
                out.set(-a.hi, -a.lo)
            }
            is CallNode -> {
                val a = value(node.args.firstOrNull() ?: return null, slot) ?: return null
                when ((node.callee as? VarNode)?.name) {
                    "abs" -> a.magnitude(square = false)
                    "pow" -> if (isTwo(node.args.getOrNull(1))) a.magnitude(square = true) else return null
                    else -> return null
                }
            }
            is BinaryNode -> {
                val a = value(node.left, slot) ?: return null
                val b = value(node.right, slot + 1) ?: return null
                when (node.op) {
                    "+" -> out.set(a.lo + b.lo, a.hi + b.hi)
                    "-" -> out.set(a.lo - b.hi, a.hi - b.lo)
                    "*" -> {
                        val p = a.lo * b.lo
                        val q = a.lo * b.hi
                        val r = a.hi * b.lo
                        val s = a.hi * b.hi
                        out.set(minOf(minOf(p, q), minOf(r, s)), maxOf(maxOf(p, q), maxOf(r, s)))
                    }
                    "^" -> if (isTwo(node.right)) a.magnitude(square = true) else return null
                    else -> return null
                }
            }
            else -> return null
        }
        return if (out.lo.isFinite() && out.hi.isFinite()) out else null
    }

    private fun isTwo(node: Node?) = (node as? NumNode)?.value == 2.0
}
