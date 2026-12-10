package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.*
import work.nekow.particledrawing.perf.ParticlePerf

/** Bound the strong references to hidden classes so an evicted class can unload when idle. */
internal object RecipeNumericCache {
    private val recipes = KernelCache<RecipeNumericKernel>()
    private val curves = KernelCache<RecipeNumericCurve>()

    fun recipe(
        lets: List<RecipeNumericCompiler.NumericLet>,
        outputs: List<RecipeExpressions.OutputGroup>,
    ): RecipeNumericKernel? = recipes.get(signature {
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
    }) {
        RecipeNumericCompiler(lets, outputs).compile()
    }

    fun curve(node: Node, compile: () -> RecipeNumericCurve?): RecipeNumericCurve? =
        curves.get(signature { expression(node) }, compile)

    // A null key bypasses caching. A cached null is a deterministic compiler rejection.
    private class KernelCache<T> {
        private val entries = LinkedHashMap<String, Result<T>>(16, 0.75f, true)

        fun get(key: String?, compile: () -> T?): T? {
            if (key == null) return compileMiss(compile)
            return synchronized(entries) {
                entries[key]?.let { return it.kernel }
                val kernel = compileMiss(compile)
                entries[key] = Result(kernel)
                if (entries.size > CAPACITY) entries.pollFirstEntry()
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

    private inline fun signature(write: Signature.() -> Unit): String? = try {
        Signature().apply(write).toString()
    } catch (_: UncacheableSignature) {
        null
    }

    /** The compiler uses the node structure, not source coordinates or interpreter slots. */
    private class Signature {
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

        fun expression(node: Node, depth: Int = 0): Unit {
            if (depth >= MAX_DEPTH) throw UncacheableSignature
            val next = depth + 1
            when (node) {
                is NumNode -> text.append('n').append(node.value.toRawBits()).append(';')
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
                    expression(node.right, next)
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
