package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.*
import work.nekow.particledrawing.perf.ParticlePerf
import java.util.IdentityHashMap

/** Bound the strong references to hidden classes so an evicted class can unload when idle. */
internal object RecipeNumericCache {
    private val recipes = KernelCache<RecipeNumericKernel>()
    private val expressions = KernelCache<RecipeNumericExpression>()

    fun recipe(
        lets: List<RecipeNumericCompiler.NumericLet>,
        outputs: List<RecipeExpressions.OutputGroup>,
    ): RecipeNumericProgram? {
        val template = Signature(IdentityHashMap())
        val key = signature(template) {
            number(lets.size)
            for ((binding, node, scope) in lets) {
                name(binding)
                number(scope.ordinal)
                expression(node)
            }
            number(outputs.size)
            for (output in outputs) {
                number(output.names.size)
                for (field in output.names) name(field)
                number(output.registers.size)
                for (register in output.registers) number(register)
                expression(output.runner.node)
            }
        }
        val kernel = recipes.get(key) {
            RecipeNumericCompiler(lets, outputs, if (key == null) emptyMap() else checkNotNull(template.slots)).compile()
        } ?: return null
        return RecipeNumericProgram(kernel, if (key == null) DoubleArray(0) else template.constants.toDoubleArray())
    }

    fun standalone(
        node: Node, inputs: Map<String, RecipeNumericCompiler.Input>, definitions: List<Pair<String, Node>>,
        result: RecipeNumericCompiler.Result, compile: () -> RecipeNumericExpression?,
    ): RecipeNumericExpression? = expressions.get(signature(Signature()) {
        number(result.ordinal)
        number(inputs.size)
        for ((binding, input) in inputs) {
            name(binding)
            number(input.slot)
            number(input.shape.ordinal)
        }
        number(definitions.size)
        for ((binding, value) in definitions) {
            name(binding)
            expression(value)
        }
        expression(node)
    }, compile)

    // A null key bypasses caching. A cached null is a deterministic compiler rejection.
    internal class KernelCache<T> {
        private val entries = object : LinkedHashMap<String, Result<T>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result<T>>) = size > CAPACITY
        }

        fun get(key: String?, compile: () -> T?): T? {
            if (key == null) return compileMiss(compile)
            return synchronized(entries) {
                entries[key]?.let { return it.kernel }
                val kernel = compileMiss(compile)
                entries[key] = Result(kernel)
                kernel
            }
        }

        private fun compileMiss(compile: () -> T?): T? {
            val start = ParticlePerf.start()
            return try {
                compile()
            } finally {
                ParticlePerf.end(ParticlePerf.BYTECODE_COMPILE, start)
            }
        }
    }

    private class Result<T>(val kernel: T?)

    private inline fun signature(signature: Signature, write: Signature.() -> Unit): String? = try {
        signature.apply(write).toString()
    } catch (_: UncacheableSignature) {
        null
    }

    /** The compiler uses the node structure, not source coordinates or interpreter slots. */
    private class Signature(val slots: IdentityHashMap<NumNode, Int>? = null) {
        val constants = ArrayList<Double>()
        private val text = StringBuilder()

        fun number(value: Int) {
            text.append(value).append(';')
            checkSize()
        }

        fun name(value: String) {
            if (value.length > MAX_KEY_CHARS - text.length) throw UncacheableSignature
            number(value.length)
            text.append(value)
            checkSize()
        }

        fun expression(node: Node, depth: Int = 0, structuralLiteral: Boolean = false): Unit {
            if (depth >= MAX_DEPTH) throw UncacheableSignature
            val next = depth + 1
            when (node) {
                is NumNode -> {
                    val slot = if (slots == null || structuralLiteral) -1 else constants.size
                    if (slots?.put(node, slot) != null) throw UncacheableSignature
                    if (slot >= 0) {
                        text.append('k')
                        constants += node.value
                    } else text.append('n').append(node.value.toRawBits()).append(';')
                }
                is BoolNode -> text.append(if (node.value) 't' else 'f')
                is VarNode -> {
                    text.append('v')
                    name(node.name)
                }
                is UnaryNode -> {
                    text.append('u')
                    name(node.op)
                    expression(node.operand, next)
                }
                is BinaryNode -> {
                    text.append('b')
                    name(node.op)
                    expression(node.left, next)
                    // Repeat stride changes stage partitioning and belongs to the template shape.
                    expression(node.right, next, node.op == "/" && (node.left as? VarNode)?.name == "i")
                }
                is TernaryNode -> {
                    text.append('?')
                    expression(node.cond, next)
                    expression(node.thenExpr, next)
                    expression(node.elseExpr, next)
                }
                is CompNode -> {
                    text.append('.')
                    name(node.comp)
                    expression(node.target, next)
                }
                is CallNode -> {
                    text.append('c')
                    expression(node.callee, next)
                    arguments(node.args, next)
                }
                is MethodNode -> {
                    text.append('m')
                    name(node.method)
                    expression(node.obj, next)
                    arguments(node.args, next)
                }
                else -> throw UncacheableSignature
            }
            checkSize()
        }

        private fun arguments(nodes: List<Node>, depth: Int) {
            number(nodes.size)
            for (node in nodes) expression(node, depth)
        }

        private fun checkSize() {
            if (text.length > MAX_KEY_CHARS) throw UncacheableSignature
        }

        override fun toString(): String = text.toString()
    }

    private object UncacheableSignature : RuntimeException(null, null, false, false)

    private const val CAPACITY = 64
    private const val MAX_KEY_CHARS = 32_768
    private const val MAX_DEPTH = 128
}
