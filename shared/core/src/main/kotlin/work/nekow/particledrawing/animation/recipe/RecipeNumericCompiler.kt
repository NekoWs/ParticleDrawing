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
 * Lowers the statically typed subset of recipe math to JVM instructions. Vector components
 * are stored as doubles, so vector operations allocate no script objects.
 * Unhandled expressions stay on the interpreter, with the same parser and validation.
 */
internal class RecipeNumericCompiler(
    private val lets: List<NumericLet>,
    private val outputs: List<RecipeExpressions.OutputGroup>,
) {
    enum class Scope { SHARED, GROUP, SAMPLE, UPDATE }
    data class NumericLet(val name: String, val node: Node, val scope: Scope)

    private enum class Shape(val width: Int) {
        NUMBER(1), BOOLEAN(1), VEC2(2), VEC3(3), VEC4(4);

        val isVector: Boolean get() = width > 1
    }
    private fun interface Operand {
        fun load(code: MethodVisitor)
    }
    private class Local(private val slot: Int) : Operand {
        override fun load(code: MethodVisitor) = code.visitVarInsn(DLOAD, slot)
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
    private var scratchSlots = 0
    private var inputMask = 0

    fun compileCurve(node: Node): RecipeNumericStage? = compiling {
        bindings["u"] = Value(Shape.NUMBER, listOf(arrayElement(INPUTS, 0)))
        bindings["t"] = Value(Shape.NUMBER, listOf(arrayElement(INPUTS, 1)))
        val position = update.expression(node)
        if (position.shape != Shape.VEC3) unsupported()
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
        val updateLocals = linkedMapOf<String, Value>()
        fun spillUpdateLocals() {
            for ((name, value) in updateLocals) {
                bindings[name] = update.save(value, INPUTS, RecipeNumericProgram.INPUTS.size + scratchSlots)
                scratchSlots += value.shape.width
            }
            updateLocals.clear()
        }
        for ((name, node, defaultScope) in lets) {
            val scope = if (groupStride > 1 && bindingStrides.getValue(name) > 1) Scope.GROUP else defaultScope
            val stage = when (scope) {
                Scope.SHARED -> shared
                Scope.GROUP -> group
                Scope.SAMPLE -> sample
                Scope.UPDATE -> update
            }
            stage.beginExpression(cost(node)) {
                if (scope == Scope.UPDATE) spillUpdateLocals()
            }
            val value = stage.expression(node)
            bindings[name] = when (scope) {
                Scope.SHARED -> stage.save(value, SHARED, sharedSlots).also { sharedSlots += value.shape.width }
                Scope.GROUP -> stage.save(value, GROUP, groupSlots).also { groupSlots += value.shape.width }
                Scope.SAMPLE -> stage.save(value, SAMPLE, sampleSlots).also { sampleSlots += value.shape.width }
                Scope.UPDATE -> update.keepLocal(value).also { updateLocals[name] = it }
            }
        }
        update.beginExpression(outputs.sumOf { cost(it.runner.node) }, ::spillUpdateLocals)
        val pending = ArrayList<Pair<Int, Operand>>()
        for (group in outputs) {
            val value = update.expression(group.runner.node)
            val expected = if (group.names.size == 1) Shape.NUMBER else Shape.VEC3
            if (value.shape != expected || group.names.size < value.shape.width) unsupported()
            for (i in value.parts.indices) {
                val register = group.registers[i]
                if (register < 0) unsupported()
                pending += register to value.parts[i]
            }
        }
        // Evaluate all outputs before writing so replay after a formula error sees the original state.
        for ((register, part) in pending) update.store(OUTPUTS, register, part)
        RecipeNumericKernel(
            shared.finish(), group.finish(), sample.finish(), update.finish(),
            sharedSlots, groupSlots, groupStride, sampleSlots, scratchSlots, inputMask,
        )
    }

    private inline fun <T> compiling(compile: () -> T): T? = try {
        compile()
    } catch (_: UnsupportedFormula) {
        null
    } catch (_: org.objectweb.asm.MethodTooLargeException) {
        null
    } catch (failure: RuntimeException) {
        // ASM 9.11 can reject frame computation before writing the method. Older hosts
        // lack that exception class, so identify it without adding a linkage dependency.
        if (failure.javaClass.name != "org.objectweb.asm.LimitExceededException") throw failure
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

    // Limit the estimated locals and control flow in each method. A single indivisible
    // expression can still exceed the host's bytecode budget and use the interpreter.
    private fun cost(node: Node): Int = when (node) {
        is UnaryNode -> 2 + cost(node.operand)
        is BinaryNode -> 3 + cost(node.left) + cost(node.right)
        is TernaryNode -> 8 + cost(node.cond) + cost(node.thenExpr) + cost(node.elseExpr)
        is CompNode -> 1 + cost(node.target)
        is CallNode -> 3 + node.args.sumOf(::cost)
        is MethodNode -> 6 + cost(node.obj) + node.args.sumOf(::cost)
        else -> 1
    }

    private inner class Stage {
        private val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        private var nextLocal = OUTPUTS + 1
        private var empty = true
        private var blockCost = 0
        private var blockCount = 0
        private var code: MethodVisitor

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
            code = openBlock()
        }

        fun beginExpression(cost: Int, beforeSplit: () -> Unit) {
            if (blockCost > 0 && blockCost + cost > MAX_BLOCK_COST) {
                beforeSplit()
                endMethod(code)
                code = openBlock()
                nextLocal = OUTPUTS + 1
                blockCost = 0
            }
            blockCost += cost
        }

        private fun openBlock(): MethodVisitor =
            writer.visitMethod(ACC_PRIVATE or ACC_STATIC, "block${blockCount++}", RUN_DESCRIPTOR, null, null).also { it.visitCode() }

        private fun endMethod(method: MethodVisitor) {
            method.visitInsn(RETURN)
            method.visitMaxs(0, 0)
            method.visitEnd()
        }

        fun finish(): RecipeNumericStage {
            if (empty) return NO_STAGE
            val emissionStart = ParticlePerf.start()
            val bytecode = try {
                endMethod(code)
                val entry = writer.visitMethod(ACC_PUBLIC, "run", RUN_DESCRIPTOR, null, null)
                entry.visitCode()
                for (block in 0 until blockCount) {
                    for (array in INPUTS..OUTPUTS) entry.visitVarInsn(ALOAD, array + 1)
                    entry.visitMethodInsn(INVOKESTATIC, KERNEL, "block$block", RUN_DESCRIPTOR, false)
                }
                endMethod(entry)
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

        fun keepLocal(value: Value): Value = Value(value.shape, value.parts.map { part ->
            if (part is Local) part else emitValue { part.load(code) }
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
                if (!vector.shape.isVector) unsupported()
                val index = when (node.comp) {
                    "x", "r" -> 0
                    "y", "g" -> 1
                    "z", "b" -> 2
                    "w", "a" -> 3
                    else -> unsupported()
                }
                Value(Shape.NUMBER, listOf(vector.parts.getOrNull(index) ?: unsupported()))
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
                return truthValue(comparison.onTrue) { compare(comparison, left, right) }
            }
            if (left.shape == Shape.BOOLEAN || right.shape == Shape.BOOLEAN) unsupported()
            val shape = if (left.shape.isVector) left.shape else right.shape
            if (left.shape.isVector && right.shape.isVector) {
                if (left.shape != right.shape || node.op !in VECTOR_OPERATORS) unsupported()
            } else if (shape.isVector && node.op != "*" && !(node.op == "/" && left.shape.isVector)) {
                unsupported()
            }
            return Value(shape, List(shape.width) { i ->
                emitValue {
                    left.parts[if (left.shape.isVector) i else 0].load(code)
                    right.parts[if (right.shape.isVector) i else 0].load(code)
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

        private fun compare(comparison: Comparison, left: Value, right: Value) {
            if (left.shape.isVector || left.shape != right.shape || !comparison.equality && left.shape != Shape.NUMBER) unsupported()
            left.load(code)
            right.load(code)
            code.visitInsn(comparison.compare)
        }

        private fun conditional(node: TernaryNode): Value {
            val alternative = Label()
            val end = Label()
            val condition = node.cond as? BinaryNode
            val comparison = condition?.let { COMPARISONS[it.op] }
            if (condition != null && comparison != null) {
                compare(comparison, expression(condition.left), expression(condition.right))
                code.visitJumpInsn(comparison.onFalse, alternative)
            } else {
                compareToZero(expression(node.cond))
                code.visitJumpInsn(IFEQ, alternative)
            }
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
            return Value(chosen.shape, slots.map(::Local))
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
            if (value.shape.isVector) unsupported()
            value.load(code)
            code.visitInsn(DCONST_0)
            code.visitInsn(DCMPL)
        }

        private fun call(node: CallNode): Value {
            val name = (node.callee as? VarNode)?.name ?: unsupported()
            val args = node.args.map(::expression)
            if (args.any { it.shape != Shape.NUMBER }) unsupported()
            val vector = when (name) {
                "vec2" -> Shape.VEC2
                "vec3", "vec" -> Shape.VEC3
                "vec4" -> Shape.VEC4
                else -> null
            }
            if (vector != null) {
                if (args.size != vector.width) unsupported()
                return Value(vector, args.map { it.parts.single() })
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
                "len" -> {
                    if (node.args.isNotEmpty()) unsupported()
                    val vector = expression(node.obj)
                    if (!vector.shape.isVector) unsupported()
                    return Value(Shape.NUMBER, listOf(emitValue {
                        for ((index, component) in vector.parts.withIndex()) {
                            component.load(code)
                            code.visitInsn(DUP2)
                            code.visitInsn(DMUL)
                            if (index > 0) code.visitInsn(DADD)
                        }
                        invokeMath("sqrt", 1, JAVA_MATH)
                    }))
                }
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
            if (vector.shape != Shape.VEC3 || angle.shape != Shape.NUMBER) unsupported()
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
            return Value(Shape.VEC3, parts)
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
            return Local(slot)
        }
    }

    private class UnsupportedFormula : RuntimeException(null, null, false, false)
    private data class Function(val name: String, val arity: Int, val owner: String)
    private data class Comparison(val onTrue: Int, val onFalse: Int, val compare: Int = DCMPL, val equality: Boolean = false)

    companion object {
        private const val INPUTS = 0
        private const val SHARED = 1
        private const val GROUP = 2
        private const val SAMPLE = 3
        private const val OUTPUTS = 4
        private const val MAX_BLOCK_COST = 256
        private const val RUN_DESCRIPTOR = "([D[D[D[D[D)V"
        private val STAGE = Type.getInternalName(RecipeNumericStage::class.java)
        private val MATH = Type.getInternalName(RecipeNumericMath::class.java)
        private const val JAVA_MATH = "java/lang/Math"
        private val KERNEL = STAGE + "Kernel"
        private val NO_STAGE = RecipeNumericStage { _, _, _, _, _ -> }
        private val VECTOR_OPERATORS = setOf("+", "-", "*")
        private val COMPARISONS = mapOf(
            "==" to Comparison(IFEQ, IFNE, equality = true), "!=" to Comparison(IFNE, IFEQ, equality = true),
            "<" to Comparison(IFLT, IFGE, DCMPG), "<=" to Comparison(IFLE, IFGT, DCMPG),
            ">" to Comparison(IFGT, IFLE), ">=" to Comparison(IFGE, IFLT),
        )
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
        private fun constant(value: Double, shape: Shape = Shape.NUMBER): Value =
            Value(shape, listOf(Operand { it.visitLdcInsn(value) }))

        private fun arrayElement(array: Int, slot: Int): Operand = Operand {
            it.visitVarInsn(ALOAD, array)
            it.visitLdcInsn(slot)
            it.visitInsn(DALOAD)
        }
    }
}
