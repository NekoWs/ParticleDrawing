package work.nekow.particledrawing.animation.recipe

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.Type
import work.nekow.particledrawing.animation.script.*
import work.nekow.particledrawing.perf.ParticlePerf
import java.lang.invoke.MethodHandles

/**
 * Lowers the statically typed subset of recipe math to JVM instructions. A vector is three
 * double locals, so component extraction and vector arithmetic allocate no script objects.
 * Unhandled expressions stay on the interpreter, with the same parser and validation.
 */
internal class RecipeNumericCompiler(
    private val lets: List<NumericLet>,
    private val outputs: List<RecipeExpressions.OutputGroup>,
) {
    enum class Scope { SHARED, GROUP, SAMPLE, UPDATE }
    data class NumericLet(val name: String, val node: Node, val scope: Scope)

    private enum class Shape(val width: Int) { NUMBER(1), BOOLEAN(1), VECTOR(3) }
    private fun interface Operand {
        fun load(code: MethodVisitor)
    }
    private data class Value(val shape: Shape, val parts: List<Operand>) {
        fun load(code: MethodVisitor) = parts.single().load(code)
    }

    private val bindings = HashMap<String, Value>()
    private val shared = Stage()
    private val group = Stage()
    private val sample = Stage()
    private val update = Stage()
    private var sharedSlots = 0
    private var groupSlots = 0
    private var sampleSlots = 0
    private var inputMask = 0

    fun compileCurve(node: Node): RecipeNumericStage? = compiling {
        bindings["u"] = Value(Shape.NUMBER, listOf(arrayElement(INPUTS, 0)))
        bindings["t"] = Value(Shape.NUMBER, listOf(arrayElement(INPUTS, 1)))
        val position = update.expression(node)
        if (position.shape != Shape.VECTOR) unsupported()
        for ((index, part) in position.parts.withIndex()) update.store(OUTPUTS, index, part)
        update.finish()
    }

    fun compile(): RecipeNumericKernel? = compiling {
        RecipeNumericProgram.INPUTS.forEachIndexed { slot, name ->
            bindings[name] = Value(Shape.NUMBER, listOf(Operand {
                inputMask = inputMask or (1 shl slot)
                arrayElement(INPUTS, slot).load(it)
            }))
        }
        val bindingStrides = scopesBySampleIndex()
        val groupStride = bindingStrides.values.filter { it > 1 }.fold(0, ::gcd)
        for ((name, node, defaultScope) in lets) {
            val scope = if (groupStride > 1 && bindingStrides.getValue(name) > 1) Scope.GROUP else defaultScope
            val stage = when (scope) {
                Scope.SHARED -> shared
                Scope.GROUP -> group
                Scope.SAMPLE -> sample
                Scope.UPDATE -> update
            }
            val value = stage.expression(node)
            stage.requireFinite(value)
            bindings[name] = when (scope) {
                Scope.SHARED -> stage.save(value, SHARED, sharedSlots).also { sharedSlots += value.shape.width }
                Scope.GROUP -> stage.save(value, GROUP, groupSlots).also { groupSlots += value.shape.width }
                Scope.SAMPLE -> stage.save(value, SAMPLE, sampleSlots).also { sampleSlots += value.shape.width }
                Scope.UPDATE -> value
            }
        }
        val pending = ArrayList<Pair<Int, Operand>>()
        for (group in outputs) {
            val value = update.expression(group.runner.node)
            val color = group.names.size > 1 && group.names.first() == "color.r"
            val expected = if (group.names.size == 1) Shape.NUMBER else Shape.VECTOR
            if (value.shape != expected || group.names.size < value.shape.width) unsupported()
            update.requireFinite(value, color)
            for (i in value.parts.indices) {
                val register = group.registers[i]
                if (register < 0) unsupported()
                pending += register to value.parts[i]
            }
        }
        // Commit only once the last output has passed its checks, so interpreter replay
        // always sees the original particle state if a generated formula fails.
        for ((register, part) in pending) update.store(OUTPUTS, register, part)
        RecipeNumericKernel(
            shared.finish(), group.finish(), sample.finish(), update.finish(),
            sharedSlots, groupSlots, groupStride, sampleSlots, inputMask,
        )
    }

    private inline fun <T> compiling(compile: () -> T): T? = try {
        compile()
    } catch (_: UnsupportedFormula) {
        null
    } catch (_: org.objectweb.asm.MethodTooLargeException) {
        null
    }

    /**
     * A repeat index is lowered to a function of floor(i / stride). Its dependent bindings
     * can be evaluated once for all samples inside that repeat at a given tick.
     */
    private fun scopesBySampleIndex(): Map<String, Int> {
        val strides = LinkedHashMap<String, Int>()
        fun stride(node: Node): Int = when (node) {
            is NumNode, is BoolNode -> 0
            is VarNode -> if (node.name == "t") 0 else strides[node.name] ?: 1
            is UnaryNode -> stride(node.operand)
            is BinaryNode -> gcd(stride(node.left), stride(node.right))
            is TernaryNode -> gcd(stride(node.cond), gcd(stride(node.thenExpr), stride(node.elseExpr)))
            is CompNode -> stride(node.target)
            is MethodNode -> node.args.fold(stride(node.obj)) { count, arg -> gcd(count, stride(arg)) }
            is CallNode -> repeatStride(node) ?: node.args.fold(0) { count, arg -> gcd(count, stride(arg)) }
            else -> 1
        }
        for ((name, node) in lets) strides[name] = stride(node)
        return strides
    }

    private fun repeatStride(node: CallNode): Int? {
        if ((node.callee as? VarNode)?.name != "floor") return null
        val division = node.args.singleOrNull() as? BinaryNode ?: return null
        if (division.op != "/" || (division.left as? VarNode)?.name != "i") return null
        val value = (division.right as? NumNode)?.value ?: return null
        val stride = value.toInt()
        return stride.takeIf { it >= 2 && it.toDouble() == value }
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    private inner class Stage {
        private val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        private var nextLocal = OUTPUTS + 1
        private var empty = true
        private val code: MethodVisitor

        init {
            writer.visit(V21, ACC_FINAL or ACC_SUPER, KERNEL, null, "java/lang/Object", arrayOf(STAGE))
            writer.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
                visitCode()
                visitVarInsn(ALOAD, 0)
                visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
                visitInsn(RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
            code = writer.visitMethod(ACC_PUBLIC, "run", "([D[D[D[D[D)V", null, null)
            code.visitCode()
        }

        fun finish(): RecipeNumericStage {
            if (empty) return NO_STAGE
            val emissionStart = ParticlePerf.start()
            val bytecode = try {
                code.visitInsn(RETURN)
                code.visitMaxs(0, 0)
                code.visitEnd()
                writer.visitEnd()
                writer.toByteArray()
            } finally {
                ParticlePerf.end(ParticlePerf.BYTECODE_EMIT, emissionStart)
            }
            val classLoadStart = ParticlePerf.start()
            return try {
                val lookup = MethodHandles.lookup().defineHiddenClass(bytecode, true)
                lookup.lookupClass().getDeclaredConstructor().newInstance() as RecipeNumericStage
            } finally {
                ParticlePerf.end(ParticlePerf.CLASS_LOAD, classLoadStart)
            }
        }

        fun requireFinite(value: Value, color: Boolean = false) {
            if (value.shape == Shape.BOOLEAN) return
            empty = false
            for (part in value.parts) {
                part.load(code)
                invokeMath(if (color) "color" else "finite", 1, MATH)
                code.visitInsn(POP2)
            }
        }

        fun store(array: Int, slot: Int, part: Operand) {
            empty = false
            code.visitVarInsn(ALOAD, array)
            code.visitLdcInsn(slot)
            part.load(code)
            code.visitInsn(DASTORE)
        }

        fun save(value: Value, array: Int, start: Int): Value = Value(value.shape, value.parts.mapIndexed { i, part ->
            store(array, start + i, part)
            arrayElement(array, start + i)
        })

        fun expression(node: Node): Value = when (node) {
            is NumNode -> constant(node.value)
            is BoolNode -> constant(if (node.value) 1.0 else 0.0, Shape.BOOLEAN)
            is VarNode -> bindings[node.name] ?: unsupported()
            is UnaryNode -> unary(node)
            is BinaryNode -> binary(node)
            is TernaryNode -> conditional(node)
            is CompNode -> {
                val vector = expression(node.target)
                if (vector.shape != Shape.VECTOR) unsupported()
                val index = when (node.comp) {
                    "x", "r" -> 0
                    "y", "g" -> 1
                    "z", "b" -> 2
                    else -> unsupported()
                }
                Value(Shape.NUMBER, listOf(vector.parts[index]))
            }
            is CallNode -> call(node)
            is MethodNode -> method(node)
            else -> unsupported()
        }

        private fun unary(node: UnaryNode): Value {
            val v = expression(node.operand)
            return when (node.op) {
                "-" -> {
                    if (v.shape == Shape.BOOLEAN) unsupported()
                    Value(v.shape, v.parts.map { part ->
                        emitValue { part.load(code); code.visitInsn(DNEG) }
                    })
                }
                "!" -> truthValue(IFEQ) { compareToZero(v) }
                else -> unsupported()
            }
        }

        private fun binary(node: BinaryNode): Value {
            val left = expression(node.left)
            if (node.op == "&&" || node.op == "||") return logical(left, node)
            val right = expression(node.right)
            val comparison = COMPARISONS[node.op]
            if (comparison != null) {
                val equality = node.op == "==" || node.op == "!="
                if (left.shape == Shape.VECTOR || left.shape != right.shape || !equality && left.shape != Shape.NUMBER) unsupported()
                return truthValue(comparison) {
                    left.load(code); right.load(code)
                    code.visitInsn(if (node.op == "<" || node.op == "<=") DCMPG else DCMPL)
                }
            }
            if (left.shape == Shape.BOOLEAN || right.shape == Shape.BOOLEAN) unsupported()
            val vector = left.shape == Shape.VECTOR || right.shape == Shape.VECTOR
            if (vector) {
                val both = left.shape == right.shape
                if (both && node.op !in VECTOR_OPERATORS ||
                    !both && node.op != "*" && !(node.op == "/" && left.shape == Shape.VECTOR)) unsupported()
            }
            val shape = if (vector) Shape.VECTOR else Shape.NUMBER
            return Value(shape, List(shape.width) { i ->
                emitValue {
                    left.parts[if (left.shape == Shape.VECTOR) i else 0].load(code)
                    right.parts[if (right.shape == Shape.VECTOR) i else 0].load(code)
                    when (node.op) {
                        "+" -> code.visitInsn(DADD)
                        "-" -> code.visitInsn(DSUB)
                        "*" -> code.visitInsn(DMUL)
                        "/" -> invokeMath("divide", 2, MATH)
                        "%" -> code.visitInsn(DREM)
                        "^" -> invokeMath("pow", 2, JAVA_MATH)
                        else -> unsupported()
                    }
                }
            })
        }

        private fun logical(left: Value, node: BinaryNode): Value {
            if (left.shape != Shape.BOOLEAN) unsupported()
            val shortCircuit = Label()
            val end = Label()
            val conjunction = node.op == "&&"
            compareToZero(left)
            code.visitJumpInsn(if (conjunction) IFEQ else IFNE, shortCircuit)
            val right = expression(node.right)
            if (right.shape != Shape.BOOLEAN) unsupported()
            right.load(code)
            code.visitJumpInsn(GOTO, end)
            code.visitLabel(shortCircuit)
            left.load(code)
            code.visitLabel(end)
            return Value(Shape.BOOLEAN, listOf(saveTop()))
        }

        private fun conditional(node: TernaryNode): Value {
            val condition = expression(node.cond)
            val alternative = Label()
            val end = Label()
            compareToZero(condition)
            code.visitJumpInsn(IFEQ, alternative)
            val chosen = expression(node.thenExpr)
            val slots = chosen.parts.map { part -> nextSlot().also { slot ->
                part.load(code)
                code.visitVarInsn(DSTORE, slot)
            } }
            code.visitJumpInsn(GOTO, end)
            code.visitLabel(alternative)
            val fallback = expression(node.elseExpr)
            if (fallback.shape != chosen.shape) unsupported()
            for (i in slots.indices) {
                fallback.parts[i].load(code)
                code.visitVarInsn(DSTORE, slots[i])
            }
            code.visitLabel(end)
            return Value(chosen.shape, slots.map(::local))
        }

        private fun truthValue(jump: Int, compare: () -> Unit): Value {
            val yes = Label()
            val end = Label()
            compare()
            code.visitJumpInsn(jump, yes)
            code.visitInsn(DCONST_0)
            code.visitJumpInsn(GOTO, end)
            code.visitLabel(yes)
            code.visitInsn(DCONST_1)
            code.visitLabel(end)
            return Value(Shape.BOOLEAN, listOf(saveTop()))
        }

        private fun compareToZero(value: Value) {
            if (value.shape == Shape.VECTOR) unsupported()
            value.load(code)
            code.visitInsn(DCONST_0)
            code.visitInsn(DCMPL)
        }

        private fun call(node: CallNode): Value {
            val name = (node.callee as? VarNode)?.name ?: unsupported()
            val args = node.args.map(::expression)
            if (args.any { it.shape != Shape.NUMBER }) unsupported()
            if (name == "vec3" || name == "vec") {
                if (args.size != 3) unsupported()
                return Value(Shape.VECTOR, args.map { it.parts.single() })
            }
            val function = FUNCTIONS[name] ?: unsupported()
            if (function.arity != args.size) unsupported()
            return Value(Shape.NUMBER, listOf(emitValue {
                for (arg in args) arg.load(code)
                invokeMath(function.name, function.arity, function.owner)
            }))
        }

        private fun method(node: MethodNode): Value {
            when (node.method) {
                "rotateX", "rotateY", "rotateZ" -> return rotate(node)
            }
            if (node.method != "lerp" || node.args.size != 2) unsupported()
            val (to, fraction) = node.args.map(::expression)
            val from = expression(node.obj)
            if (from.shape == Shape.BOOLEAN || from.shape != to.shape || fraction.shape != Shape.NUMBER) unsupported()
            return Value(from.shape, List(from.shape.width) { i ->
                emitValue {
                    from.parts[i].load(code); to.parts[i].load(code); fraction.load(code)
                    invokeMath("lerp", 3, MATH)
                }
            })
        }

        private fun rotate(node: MethodNode): Value {
            val angle = expression(node.args.singleOrNull() ?: unsupported())
            val vector = expression(node.obj)
            if (vector.shape != Shape.VECTOR || angle.shape != Shape.NUMBER) unsupported()
            val (x, y, z) = vector.parts
            val c = emitValue { angle.load(code); invokeMath("cos", 1, JAVA_MATH) }
            val s = emitValue { angle.load(code); invokeMath("sin", 1, JAVA_MATH) }
            fun combine(a: Operand, b: Operand, d: Operand, e: Operand, op: Int, negateFirst: Boolean = false): Operand =
                emitValue {
                    a.load(code)
                    if (negateFirst) code.visitInsn(DNEG)
                    b.load(code)
                    code.visitInsn(DMUL)
                    d.load(code)
                    e.load(code)
                    code.visitInsn(DMUL)
                    code.visitInsn(op)
                }
            val parts = when (node.method) {
                "rotateX" -> listOf(x, combine(y, c, z, s, DSUB), combine(y, s, z, c, DADD))
                "rotateY" -> listOf(combine(x, c, z, s, DADD), y, combine(x, s, z, c, DADD, negateFirst = true))
                "rotateZ" -> listOf(combine(x, c, y, s, DSUB), combine(x, s, y, c, DADD), z)
                else -> unsupported()
            }
            return Value(Shape.VECTOR, parts)
        }

        private fun invokeMath(name: String, arity: Int, owner: String) =
            code.visitMethodInsn(INVOKESTATIC, owner, name, "(" + "D".repeat(arity) + ")D", false)

        private fun nextSlot(): Int = nextLocal.also { nextLocal += 2 }

        private fun emitValue(emit: () -> Unit): Operand {
            emit()
            return saveTop()
        }

        private fun saveTop(): Operand {
            val slot = nextSlot()
            code.visitVarInsn(DSTORE, slot)
            return local(slot)
        }
    }

    private class UnsupportedFormula : RuntimeException(null, null, false, false)
    private data class Function(val name: String, val arity: Int, val owner: String)

    companion object {
        private const val INPUTS = 1
        private const val SHARED = 2
        private const val GROUP = 3
        private const val SAMPLE = 4
        private const val OUTPUTS = 5
        private val STAGE = Type.getInternalName(RecipeNumericStage::class.java)
        private val MATH = Type.getInternalName(RecipeNumericMath::class.java)
        private const val JAVA_MATH = "java/lang/Math"
        private val KERNEL = STAGE + "Kernel"
        private val NO_STAGE = RecipeNumericStage { _, _, _, _, _ -> }
        private val VECTOR_OPERATORS = setOf("+", "-", "*")
        private val COMPARISONS = mapOf("==" to IFEQ, "!=" to IFNE, "<" to IFLT, "<=" to IFLE, ">" to IFGT, ">=" to IFGE)
        private val FUNCTIONS = buildMap {
            for (name in listOf("sin", "cos", "tan", "asin", "acos", "atan", "sqrt", "abs", "exp", "log", "floor", "ceil"))
                put(name, Function(name, 1, JAVA_MATH))
            for (name in listOf("atan2", "pow", "min", "max")) put(name, Function(name, 2, JAVA_MATH))
            put("sign", Function("signum", 1, JAVA_MATH))
            put("ln", Function("log", 1, JAVA_MATH))
            for (name in listOf("fract", "round", "rand")) put(name, Function(name, 1, MATH))
            for (name in listOf("mod", "step")) put(name, Function(name, 2, MATH))
            for (name in listOf("clamp", "smoothstep")) put(name, Function(name, 3, MATH))
        }

        private fun unsupported(): Nothing = throw UnsupportedFormula()
        private fun local(slot: Int): Operand = Operand { it.visitVarInsn(DLOAD, slot) }
        private fun constant(value: Double, shape: Shape = Shape.NUMBER): Value =
            Value(shape, listOf(Operand { it.visitLdcInsn(value) }))

        private fun arrayElement(array: Int, slot: Int): Operand = Operand {
            it.visitVarInsn(ALOAD, array)
            it.visitLdcInsn(slot)
            it.visitInsn(DALOAD)
        }
    }
}
