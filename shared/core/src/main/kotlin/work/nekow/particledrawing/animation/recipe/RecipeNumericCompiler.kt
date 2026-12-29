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
    private val constantSlots: Map<NumNode, Int> = emptyMap(),
) {
    enum class Scope { SHARED, GROUP, SAMPLE, UPDATE }
    enum class Result { SCALAR, NUMBER, VEC3, VECTOR, VALUE }
    data class NumericLet(val name: String, val node: Node, val scope: Scope)

    enum class Shape(val width: Int) {
        NUMBER(1), BOOLEAN(1), VEC2(2), VEC3(3), VEC4(4), COLOR(4), MAT3(9), MAT4(16);

        val isVector: Boolean get() = this in VEC2..VEC4
        val isMatrix: Boolean get() = this == MAT3 || this == MAT4
    }
    data class Input(val slot: Int, val shape: Shape)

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
    private val bindingDependencies = hashMapOf(
        "t" to FRAME_DEPENDENCY, "dt" to 0,
        "i" to SAMPLE_DEPENDENCY, "u" to SAMPLE_DEPENDENCY, "life" to SAMPLE_DEPENDENCY,
        "seed.pos.x" to SAMPLE_DEPENDENCY, "seed.pos.y" to SAMPLE_DEPENDENCY, "seed.pos.z" to SAMPLE_DEPENDENCY,
    )
    init {
        RecipeNumericProgram.SAMPLE_METADATA.forEach { bindingDependencies[it.key] = SAMPLE_DEPENDENCY }
    }

    private val expressionDependencies = java.util.IdentityHashMap<Node, Int>()
    private val frameValues = java.util.IdentityHashMap<Node, Value>()
    private val frameAngles = java.util.IdentityHashMap<Node, Pair<Operand, Operand>>()
    private val shared = Stage()
    private val group = Stage()
    private val sample = Stage()
    private val update = Stage()
    private var sharedSlots = 0
    private var groupSlots = 0
    private var sampleSlots = 0
    private var scratchSlots = 0
    private var inputMask = 0

    fun compileExpression(
        node: Node, inputs: Map<String, Input>, definitions: List<Pair<String, Node>>, result: Result,
    ): RecipeNumericExpression? = compiling {
        val used = LinkedHashMap<String, Input>()
        for ((name, input) in inputs) {
            bindings[name] = Value(input.shape, List(input.shape.width) { component ->
                Operand { code ->
                    used[name] = input
                    arrayElement(INPUTS, input.slot + component).load(code)
                }
            })
        }
        for ((name, definition) in definitions) {
            bindings[name] = update.keepLocal(update.emitStandaloneExpression(definition))
        }
        val value = update.emitStandaloneExpression(node)
        val matches = when (result) {
            Result.SCALAR -> value.shape == Shape.NUMBER || value.shape == Shape.BOOLEAN
            Result.NUMBER -> value.shape == Shape.NUMBER
            Result.VEC3 -> value.shape == Shape.VEC3
            Result.VECTOR -> value.shape.isVector || value.shape == Shape.COLOR
            Result.VALUE -> !value.shape.isMatrix
        }
        if (!matches) unsupported()
        for ((index, part) in value.parts.withIndex()) update.store(OUTPUTS, index, part)
        val decode: (DoubleArray) -> Any = when (value.shape) {
            Shape.NUMBER -> { output -> output[0] }
            Shape.BOOLEAN -> { output -> output[0] != 0.0 }
            Shape.VEC2 -> { output -> Vec2(output[0], output[1]) }
            Shape.VEC3 -> { output -> Vec3(output[0], output[1], output[2]) }
            Shape.VEC4 -> { output -> Vec4(output[0], output[1], output[2], output[3]) }
            Shape.COLOR -> { output -> ColorVal(output[0], output[1], output[2], output[3]) }
            else -> unsupported()
        }
        RecipeNumericExpression(update.finish(), used, value.shape.width, decode)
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
            // Update values live in another generated stage. Only let bindings already stored
            // in a shared, group, or sample array can be used by another extracted stage.
            bindingDependencies[name] = when (scope) {
                Scope.SHARED -> dependencies(node)
                Scope.GROUP, Scope.SAMPLE -> dependencies(node) or SAMPLE_DEPENDENCY
                Scope.UPDATE -> LIVE_DEPENDENCY
            }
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
            val node = group.runner.node
            val value = if (node !is VarNode && dependencies(node) == SAMPLE_DEPENDENCY) {
                sample.beginExpression(cost(node)) {}
                val extracted = sample.expression(node)
                sample.save(extracted, SAMPLE, sampleSlots).also { sampleSlots += extracted.shape.width }
            } else update.expression(node)
            val color = group.names.first() == "color.r" && group.names.size > 1
            val count = when {
                group.names.size == 1 && value.shape == Shape.NUMBER -> 1
                color && group.names.size == 4 && value.shape in setOf(Shape.COLOR, Shape.VEC4) -> 4
                group.names.size >= 3 && value.shape == Shape.VEC3 -> 3
                !color && group.names.size == 3 && value.shape == Shape.VEC4 -> 3
                else -> unsupported()
            }
            for (i in 0 until count) {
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

    private fun frameInvariant(node: Node): Boolean = dependencies(node) and (SAMPLE_DEPENDENCY or LIVE_DEPENDENCY) == 0

    private fun dependencies(node: Node): Int = expressionDependencies.getOrPut(node) {
        when (node) {
            is NumNode, is BoolNode -> 0
            is VarNode -> bindingDependencies[node.name] ?: LIVE_DEPENDENCY
            is UnaryNode -> dependencies(node.operand)
            is BinaryNode -> dependencies(node.left) or dependencies(node.right)
            is TernaryNode -> dependencies(node.cond) or dependencies(node.thenExpr) or dependencies(node.elseExpr)
            is CompNode -> dependencies(node.target)
            is MethodNode -> node.args.fold(dependencies(node.obj)) { result, arg -> result or dependencies(arg) }
            is CallNode -> {
                val name = (node.callee as? VarNode)?.name
                val intrinsic = if (name == "random" || name == "rand" && node.args.isEmpty()) LIVE_DEPENDENCY else 0
                node.args.fold(intrinsic) { result, arg -> result or dependencies(arg) }
            }
            else -> LIVE_DEPENDENCY
        }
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
        private var nextLocal = CONSTANTS + 1
        private var empty = true
        private var blockCost = 0
        private var lazyBranchDepth = 0
        private var blockCount = 0
        private var code: MethodVisitor

        init {
            writer.visit(CLASS_VERSION, ACC_FINAL or ACC_SUPER, KERNEL, null, "java/lang/Object", arrayOf(STAGE))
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
                nextLocal = CONSTANTS + 1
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
                    for (array in INPUTS..CONSTANTS) entry.visitVarInsn(ALOAD, array + 1)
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

        fun expression(node: Node): Value {
            if (this === update && lazyBranchDepth == 0 &&
                node !is NumNode && node !is BoolNode && node !is VarNode && frameInvariant(node)) {
                return frameValues.getOrPut(node) {
                    shared.beginExpression(cost(node)) {}
                    val value = shared.expression(node)
                    shared.save(value, SHARED, sharedSlots).also { sharedSlots += value.shape.width }
                }
            }
            return emitExpression(node)
        }

        fun emitStandaloneExpression(node: Node): Value = lazyExpression(node)

        private fun lazyExpression(node: Node): Value {
            lazyBranchDepth++
            return try {
                expression(node)
            } finally {
                lazyBranchDepth--
            }
        }

        private fun emitExpression(node: Node): Value = when (node) {
            is NumNode -> constantSlots[node]?.takeIf { it >= 0 }?.let { Value(Shape.NUMBER, listOf(arrayElement(CONSTANTS, it))) }
                ?: constant(node.value)
            is BoolNode -> constant(if (node.value) 1.0 else 0.0, Shape.BOOLEAN)
            is VarNode -> bindings[node.name] ?: unsupported()
            is UnaryNode -> unary(node)
            is BinaryNode -> binary(node)
            is TernaryNode -> conditional(node)
            is CompNode -> {
                val vector = expression(node.target)
                if (!vector.shape.isVector && vector.shape != Shape.COLOR) unsupported()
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
                    if (v.shape != Shape.NUMBER && !v.shape.isVector) unsupported()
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
            if (left.shape.isMatrix || right.shape.isMatrix) return matrix(node.op, left, right)
            if (left.shape == Shape.BOOLEAN || right.shape == Shape.BOOLEAN ||
                left.shape == Shape.COLOR || right.shape == Shape.COLOR) unsupported()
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
            if (left.shape.width != 1) unsupported()
            val shortCircuit = Label()
            val end = Label()
            val conjunction = node.op == "&&"
            compareToZero(left)
            code.visitJumpInsn(if (conjunction) IFEQ else IFNE, shortCircuit)
            val right = lazyExpression(node.right)
            if (right.shape != left.shape) unsupported()
            right.load(code)
            code.visitJumpInsn(GOTO, end)
            code.visitLabel(shortCircuit)
            left.load(code)
            code.visitLabel(end)
            return Value(left.shape, listOf(saveTop()))
        }

        private fun compare(comparison: Comparison, left: Value, right: Value) {
            if (left.shape.width != 1 || right.shape.width != 1 ||
                !comparison.equality && (left.shape != Shape.NUMBER || right.shape != Shape.NUMBER) ||
                outputs.isEmpty() && left.shape != right.shape) unsupported()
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
            val chosen = lazyExpression(node.thenExpr)
            val slots = chosen.parts.map { part -> nextSlot().also { slot ->
                part.load(code)
                code.visitVarInsn(DSTORE, slot)
            } }
            code.visitJumpInsn(GOTO, end)
            code.visitLabel(alternative)
            val fallback = lazyExpression(node.elseExpr)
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
            if (value.shape.width != 1) unsupported()
            value.load(code)
            code.visitInsn(DCONST_0)
            code.visitInsn(DCMPL)
        }

        private fun call(node: CallNode): Value {
            val name = (node.callee as? VarNode)?.name ?: unsupported()
            val args = node.args.map(::expression)
            val shape = when (name) {
                "vec2" -> Shape.VEC2
                "vec3", "vec", "rgb" -> Shape.VEC3
                "vec4" -> Shape.VEC4
                "color" -> Shape.COLOR
                "mat3" -> Shape.MAT3
                "mat4" -> Shape.MAT4
                else -> null
            }
            if (shape != null) {
                val argument = when (shape) {
                    Shape.MAT3 -> Shape.VEC3
                    Shape.MAT4 -> Shape.VEC4
                    else -> Shape.NUMBER
                }
                if (args.size * argument.width != shape.width || args.any { it.shape != argument }) unsupported()
                return Value(shape, args.flatMap { it.parts })
            }
            when (name) {
                "hypot", "length", "distance" -> {
                    val a = args.firstOrNull() ?: unsupported()
                    val parts = when (name) {
                        "hypot" -> {
                            if (args.size !in 2..3 || args.any { it.shape != Shape.NUMBER }) unsupported()
                            args.map { it.parts.single() }
                        }
                        "length" -> {
                            if (args.size != 1 || !a.shape.isVector) unsupported()
                            a.parts
                        }
                        else -> {
                            if (args.size != 2 || !a.shape.isVector || args[1].shape != a.shape) unsupported()
                            a.parts.zip(args[1].parts) { x, y -> arithmetic(DSUB, x, y) }
                        }
                    }
                    return Value(Shape.NUMBER, listOf(length(parts)))
                }
                "hsv" -> {
                    if (args.size != 3 || args.any { it.shape != Shape.NUMBER }) unsupported()
                    val parts = args.map { it.parts.single() }
                    return Value(Shape.VEC3, listOf(5.0, 3.0, 1.0).map { offset ->
                        formulaMath("hsvChannel", parts + constant(offset).parts.single())
                    })
                }
                "mix", "bezier" -> {
                    if (FormulaMath.arityError(name, args.size) != null) unsupported()
                    val shape = args.first().shape
                    if (shape != Shape.NUMBER && !shape.isVector && !(name == "mix" && shape == Shape.COLOR)) unsupported()
                    val points = args.dropLast(1)
                    if (points.any { it.shape != shape } || args.last().shape != Shape.NUMBER) unsupported()
                    val t = args.last().parts.single()
                    return Value(shape, List(shape.width) { i ->
                        if (name == "mix") operation("lerp", points[0].parts[i], points[1].parts[i], t)
                        else formulaMath("bezier", points.map { it.parts[i] } + t)
                    })
                }
                "polar", "spherical" -> return coordinates(name, args)
                "bool" -> return truthValue(IFNE) { compareToZero(args.singleOrNull() ?: unsupported()) }
                "float", "int" -> {
                    val arg = args.singleOrNull() ?: unsupported()
                    if (arg.shape == Shape.BOOLEAN || arg.shape == Shape.COLOR) unsupported()
                    return if (name == "float") arg
                    else Value(arg.shape, arg.parts.map { operation("trunc", it) })
                }
                "clamp" -> {
                    if (args.size != 3) unsupported()
                    val shape = args.first().shape
                    if (shape != Shape.NUMBER && !shape.isVector ||
                        args.any { it.shape != shape && it.shape != Shape.NUMBER }) unsupported()
                    return Value(shape, List(shape.width) { i ->
                        operation("clamp", *args.map { it.parts[if (it.shape == Shape.NUMBER) 0 else i] }.toTypedArray())
                    })
                }
            }
            if (args.any { it.shape != Shape.NUMBER }) unsupported()
            val function = FUNCTIONS[name]?.get(args.size) ?: unsupported()
            return Value(Shape.NUMBER, listOf(emitValue {
                for (arg in args) arg.load(code)
                invokeMath(function.name, function.arity, function.owner)
            }))
        }

        private fun coordinates(name: String, args: List<Value>): Value {
            if (coordinateConstructorArityError(name, args.size) != null || args.any { it.shape != Shape.NUMBER }) unsupported()
            val r = args[0].parts.single()
            val (cosTheta, sinTheta) = trigonometry(args[1])
            var radial = r
            val y = if (name == "spherical") {
                val (cosPhi, sinPhi) = trigonometry(args[2])
                radial = arithmetic(DMUL, r, cosPhi)
                arithmetic(DMUL, r, sinPhi)
            } else args.getOrNull(2)?.parts?.single() ?: constant(0.0).parts.single()
            val x = arithmetic(DMUL, radial, cosTheta)
            val z = arithmetic(DMUL, radial, sinTheta)
            return Value(Shape.VEC3, listOf(x, y, z))
        }

        private fun method(node: MethodNode): Value {
            if (node.method in ROTATIONS) return rotate(node)
            val args = node.args.map(::expression)
            val vector = expression(node.obj)
            if (node.method == "lerp") {
                if (args.size != 2 || vector.shape != Shape.NUMBER && !vector.shape.isVector ||
                    vector.shape != args[0].shape || args[1].shape != Shape.NUMBER) unsupported()
                return Value(vector.shape, List(vector.shape.width) { i ->
                    operation("lerp", vector.parts[i], args[0].parts[i], args[1].parts.single())
                })
            }
            if (!vector.shape.isVector) unsupported()
            val a = vector.parts
            fun matchingArgument(): List<Operand> {
                val other = args.singleOrNull() ?: unsupported()
                if (other.shape != vector.shape) unsupported()
                return other.parts
            }
            fun scalar(part: Operand) = Value(Shape.NUMBER, listOf(part))
            return when (node.method) {
                "len", "len2", "normalize" -> {
                    if (args.isNotEmpty()) unsupported()
                    val length = length(a)
                    when (node.method) {
                        "len" -> scalar(length)
                        "len2" -> scalar(arithmetic(DMUL, length, length))
                        else -> {
                            val reciprocal = operation("divide", constant(1.0).parts.single(), length)
                            Value(vector.shape, a.map { arithmetic(DMUL, it, reciprocal) })
                        }
                    }
                }
                "dot" -> scalar(dot(a, matchingArgument()))
                "cross" -> {
                    if (vector.shape != Shape.VEC3) unsupported()
                    val b = matchingArgument()
                    Value(Shape.VEC3, List(3) { i ->
                        val j = (i + 1) % 3
                        val k = (i + 2) % 3
                        arithmetic(DSUB, arithmetic(DMUL, a[j], b[k]), arithmetic(DMUL, a[k], b[j]))
                    })
                }
                "dist" -> {
                    val b = matchingArgument()
                    scalar(length(a.zip(b) { x, y -> arithmetic(DSUB, x, y) }))
                }
                "angleTo" -> {
                    val b = matchingArgument()
                    scalar(operation("angle", length(a), length(b), dot(a, b)))
                }
                "project" -> {
                    val b = matchingArgument()
                    val factor = operation("divide", dot(a, b), dot(b, b))
                    Value(vector.shape, b.map { arithmetic(DMUL, it, factor) })
                }
                "reflect" -> {
                    val b = matchingArgument()
                    val factor = arithmetic(DMUL, dot(a, b), constant(2.0).parts.single())
                    Value(vector.shape, a.zip(b) { x, y -> arithmetic(DSUB, x, arithmetic(DMUL, y, factor)) })
                }
                "translate" -> {
                    if (args.size != a.size || args.any { it.shape != Shape.NUMBER }) unsupported()
                    Value(vector.shape, a.zip(args) { x, y -> arithmetic(DADD, x, y.parts.single()) })
                }
                "scale" -> {
                    val factor = args.singleOrNull() ?: unsupported()
                    if (factor.shape != Shape.NUMBER && factor.shape != vector.shape) unsupported()
                    Value(vector.shape, a.mapIndexed { i, part -> arithmetic(DMUL, part, factor.parts[i % factor.shape.width]) })
                }
                else -> unsupported()
            }
        }

        private fun dot(a: List<Operand>, b: List<Operand>, startAtZero: Boolean = false): Operand = emitValue {
            if (startAtZero) code.visitInsn(DCONST_0)
            for (i in a.indices) {
                a[i].load(code)
                b[i].load(code)
                code.visitInsn(DMUL)
                if (i > 0 || startAtZero) code.visitInsn(DADD)
            }
        }

        private fun formulaMath(name: String, parts: List<Operand>): Operand = emitValue {
            for (part in parts) part.load(code)
            invokeMath(name, parts.size, FORMULA_MATH)
        }

        private fun length(parts: List<Operand>): Operand {
            val squared = dot(parts, parts)
            return emitValue {
                squared.load(code)
                invokeMath("sqrt", 1, JAVA_MATH)
            }
        }

        private fun matrix(operator: String, a: Value, b: Value): Value {
            if (a.shape == b.shape && operator in setOf("+", "-")) {
                val opcode = if (operator == "+") DADD else DSUB
                return Value(a.shape, a.parts.zip(b.parts) { x, y -> arithmetic(opcode, x, y) })
            }
            if (a.shape.isMatrix && b.shape == Shape.NUMBER) {
                return Value(a.shape, a.parts.map {
                    when (operator) {
                        "*" -> arithmetic(DMUL, it, b.parts.single())
                        "/" -> operation("divide", it, b.parts.single())
                        else -> unsupported()
                    }
                })
            }
            if (operator != "*") unsupported()
            if (a.shape == Shape.NUMBER && b.shape.isMatrix) {
                return Value(b.shape, b.parts.map { arithmetic(DMUL, it, a.parts.single()) })
            }
            if (!a.shape.isMatrix) unsupported()
            val size = if (a.shape == Shape.MAT3) 3 else 4
            if (a.shape == b.shape) {
                return Value(a.shape, List(a.shape.width) { index ->
                    val row = index / size
                    val column = index % size
                    dot(a.parts.subList(row * size, (row + 1) * size), List(size) { b.parts[it * size + column] }, startAtZero = true)
                })
            }
            if (!b.shape.isVector || b.shape.width < 3 || b.shape.width > size) unsupported()
            return Value(b.shape, List(b.shape.width) { row ->
                val start = row * size
                val value = dot(a.parts.subList(start, start + b.shape.width), b.parts)
                if (b.shape.width < size) arithmetic(DADD, value, a.parts[start + b.shape.width]) else value
            })
        }

        private fun arithmetic(opcode: Int, a: Operand, b: Operand): Operand = emitValue {
            a.load(code)
            b.load(code)
            code.visitInsn(opcode)
        }

        private fun operation(name: String, vararg parts: Operand): Operand = emitValue {
            for (part in parts) part.load(code)
            invokeMath(name, parts.size, MATH)
        }

        private fun rotate(node: MethodNode): Value {
            val angleNode = node.args.singleOrNull() ?: unsupported()
            val (c, s) = if (this === update && lazyBranchDepth == 0 && frameInvariant(angleNode)) {
                frameAngles.getOrPut(angleNode) {
                    shared.beginExpression(4 + cost(angleNode)) {}
                    val (cosine, sine) = shared.trigonometry(shared.expression(angleNode))
                    val paired = Value(Shape.VEC2, listOf(cosine, sine))
                    val saved = shared.save(paired, SHARED, sharedSlots)
                    sharedSlots += paired.shape.width
                    saved.parts[0] to saved.parts[1]
                }
            } else trigonometry(expression(angleNode))
            val vector = expression(node.obj)
            if (vector.shape != Shape.VEC3) unsupported()
            val (x, y, z) = vector.parts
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

        private fun trigonometry(angle: Value): Pair<Operand, Operand> {
            if (angle.shape != Shape.NUMBER) unsupported()
            val cosine = emitValue { angle.load(code); invokeMath("cos", 1, JAVA_MATH) }
            val sine = emitValue { angle.load(code); invokeMath("sin", 1, JAVA_MATH) }
            return cosine to sine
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
        private const val CONSTANTS = 5
        private const val FRAME_DEPENDENCY = 1
        private const val SAMPLE_DEPENDENCY = 2
        private const val LIVE_DEPENDENCY = 4
        private const val MAX_BLOCK_COST = 256
        private const val RUN_DESCRIPTOR = "([D[D[D[D[D[D)V"
        private val STAGE = Type.getInternalName(RecipeNumericStage::class.java)
        private val MATH = Type.getInternalName(RecipeNumericMath::class.java)
        private val FORMULA_MATH = Type.getInternalName(FormulaMath::class.java)
        private const val JAVA_MATH = "java/lang/Math"
        private val CLASS_VERSION = if (Runtime.version().feature() >= 21) V21 else V17
        private val KERNEL = STAGE + "Kernel"
        private val NO_STAGE = RecipeNumericStage { _, _, _, _, _, _ -> }
        private val VECTOR_OPERATORS = setOf("+", "-", "*")
        private val COMPARISONS = mapOf(
            "==" to Comparison(IFEQ, IFNE, equality = true), "!=" to Comparison(IFNE, IFEQ, equality = true),
            "<" to Comparison(IFLT, IFGE, DCMPG), "<=" to Comparison(IFLE, IFGT, DCMPG),
            ">" to Comparison(IFGT, IFLE), ">=" to Comparison(IFGE, IFLT),
        )
        private val ROTATIONS = setOf("rotateX", "rotateY", "rotateZ")
        private val FUNCTIONS = buildList {
            for (name in listOf("sin", "cos", "tan", "asin", "acos", "atan", "sqrt", "abs", "exp", "log", "floor", "ceil"))
                add(name to Function(name, 1, JAVA_MATH))
            for (name in listOf("atan2", "pow", "min", "max")) add(name to Function(name, 2, JAVA_MATH))
            add("sign" to Function("signum", 1, JAVA_MATH))
            add("ln" to Function("log", 1, JAVA_MATH))
            for (name in listOf("fract", "round", "rand")) add(name to Function(name, 1, MATH))
            for (name in listOf("mod", "step", "norm", "hash")) add(name to Function(name, 2, MATH))
            for (name in listOf("smoothstep", "ease_linear", "ease_in_out", "ease_out_back", "ease_in_elastic"))
                add(name to Function(name, 3, MATH))
            for (name in listOf("map_range", "remap")) add(name to Function(name, 5, MATH))
            for (arity in 3..4) add("noise" to Function("noise", arity, MATH))
            for (arity in 3..5) add("fbm" to Function("fbm", arity, MATH))
        }.groupBy({ it.first }, { it.second }).mapValues { (_, overloads) -> overloads.associateBy(Function::arity) }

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
