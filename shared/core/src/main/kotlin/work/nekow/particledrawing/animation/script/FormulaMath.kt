package work.nekow.particledrawing.animation.script

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Exact scalar arithmetic shared by the interpreter and JVM formula kernels. */
internal object FormulaMath {
    val names = setOf("rgb", "hsv", "mix", "hypot", "length", "distance", "bezier")

    fun isUsedBy(node: Node): Boolean = when (node) {
        is CallNode -> (node.callee as? VarNode)?.name in names || node.args.any(::isUsedBy)
        is MethodNode -> CommandFormulaNames.mathFunction(node, names) != null ||
            isUsedBy(node.obj) || node.args.any(::isUsedBy)
        is UnaryNode -> isUsedBy(node.operand)
        is BinaryNode -> isUsedBy(node.left) || isUsedBy(node.right)
        is TernaryNode -> isUsedBy(node.cond) || isUsedBy(node.thenExpr) || isUsedBy(node.elseExpr)
        is CompNode -> isUsedBy(node.target)
        is ArrayNode -> node.items.any(::isUsedBy)
        else -> false
    }

    fun inputsOf(node: Node): Set<String> = buildSet {
        fun visit(value: Node) {
            when (value) {
                is VarNode -> add(value.name)
                is CallNode -> value.args.forEach(::visit)
                is MethodNode -> {
                    visit(value.obj)
                    value.args.forEach(::visit)
                }
                is UnaryNode -> visit(value.operand)
                is BinaryNode -> {
                    visit(value.left)
                    visit(value.right)
                }
                is TernaryNode -> {
                    visit(value.cond)
                    visit(value.thenExpr)
                    visit(value.elseExpr)
                }
                is CompNode -> visit(value.target)
                else -> Unit
            }
        }
        visit(node)
    }

    fun arityError(name: String, count: Int): String? = when {
        name == "hypot" && count !in 2..3 -> "hypot requires two or three scalar arguments"
        name == "length" && count != 1 -> "length requires one vector argument"
        name == "distance" && count != 2 -> "distance requires two matching vectors"
        count != 3 && (name == "rgb" || name == "hsv" || name == "mix") -> "$name requires three arguments"
        name == "bezier" && count !in 4..5 -> "bezier requires three or four points and a scalar parameter"
        else -> null
    }

    fun validateCall(name: String, args: List<Node>, node: Node) {
        if (name !in names) return
        val error = arityError(name, args.size) ?: typeError(name, args)
        if (error != null) throw ScriptException(error, node.line, node.col)
    }

    private enum class Type {
        NUMBER, VEC2, VEC3, VEC4, COLOR, OTHER;

        val vector: Boolean get() = this in VEC2..VEC4
    }

    private fun typeError(name: String, args: List<Node>): String? {
        val types = args.map(::knownType)
        return when (name) {
            "hypot", "rgb", "hsv" ->
                if (types.any { it != null && it != Type.NUMBER }) "$name requires scalar arguments" else null
            "length" ->
                if (types[0]?.vector == false) "length requires one vector argument" else null
            "distance" ->
                if (types.any { it?.vector == false } || types.filterNotNull().distinct().size > 1) {
                    "distance requires two matching vectors"
                } else null
            "mix", "bezier" -> {
                val points = types.dropLast(1).filterNotNull()
                if (types.last() != null && types.last() != Type.NUMBER) "$name requires a scalar parameter"
                else if (points.distinct().size > 1 || points.any {
                        !it.vector && it != Type.NUMBER && !(name == "mix" && it == Type.COLOR)
                    }) "$name requires matching numeric or vector arguments"
                else null
            }
            else -> null
        }
    }

    private fun knownType(node: Node): Type? = when (node) {
        is NumNode -> Type.NUMBER
        is BoolNode, is StrNode, is UndefinedNode, is ArrayNode, is ObjNode -> Type.OTHER
        is UnaryNode -> if (node.op == "-") knownType(node.operand) else Type.OTHER
        is BinaryNode -> {
            val left = knownType(node.left)
            val right = knownType(node.right)
            when {
                node.op in setOf("==", "!=", "<", "<=", ">", ">=") -> Type.OTHER
                left == right -> left
                left?.vector == true && right == Type.NUMBER && node.op in setOf("*", "/") -> left
                left == Type.NUMBER && right?.vector == true && node.op == "*" -> right
                else -> null
            }
        }
        is TernaryNode -> knownType(node.thenExpr).takeIf { it == knownType(node.elseExpr) }
        is CompNode -> knownType(node.target)?.let { if (it.vector || it == Type.COLOR) Type.NUMBER else null }
        is CallNode -> when ((node.callee as? VarNode)?.name) {
            "vec2" -> Type.VEC2
            "vec3", "vec", "rgb", "hsv", "polar", "spherical" -> Type.VEC3
            "vec4" -> Type.VEC4
            "color" -> Type.COLOR
            "bool", "mat3", "mat4" -> Type.OTHER
            "hypot", "length", "distance", "sin", "cos", "tan", "asin", "acos", "atan", "atan2",
            "sqrt", "abs", "sign", "exp", "log", "ln", "floor", "ceil", "round", "fract", "pow", "min", "max",
            "map_range", "remap", "norm", "step", "smoothstep", "mod", "noise", "fbm", "rand", "random", "hash",
            "ease_linear", "ease_in_out", "ease_out_back", "ease_in_elastic" -> Type.NUMBER
            "mix", "bezier" -> node.args.dropLast(1).firstNotNullOfOrNull(::knownType)
            else -> null
        }
        else -> null
    }

    @JvmStatic fun hsvChannel(h: Double, s: Double, v: Double, offset: Double): Double {
        val hue = h - floor(h)
        val saturation = min(max(s, 0.0), 1.0)
        val value = min(max(v, 0.0), 1.0)
        val shifted = offset + hue * 6.0
        val k = shifted - floor(shifted / 6.0) * 6.0
        return value - value * saturation * min(max(min(k, 4.0 - k), 0.0), 1.0)
    }

    @JvmStatic fun bezier(p0: Double, p1: Double, p2: Double, t: Double): Double {
        val u = 1.0 - t
        val w0 = u * u
        val w1 = 2.0 * u * t
        val w2 = t * t
        return w0 * p0 + w1 * p1 + w2 * p2
    }

    @JvmStatic fun bezier(p0: Double, p1: Double, p2: Double, p3: Double, t: Double): Double {
        val u = 1.0 - t
        val w0 = u * u * u
        val w1 = 3.0 * u * u * t
        val w2 = 3.0 * u * t * t
        val w3 = t * t * t
        return w0 * p0 + w1 * p1 + w2 * p2 + w3 * p3
    }
}
