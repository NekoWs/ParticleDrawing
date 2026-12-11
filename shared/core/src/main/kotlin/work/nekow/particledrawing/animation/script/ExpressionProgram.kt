package work.nekow.particledrawing.animation.script

import work.nekow.particledrawing.animation.recipe.NumericFormula
import work.nekow.particledrawing.animation.recipe.RecipeNumericCompiler
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.localizedError
import work.nekow.particledrawing.i18n.translation

/** 程序表达式执行后端：快路径字节码与完整解释器共用同一入口。 */
interface CompiledExpression {
    val regCount: Int

    fun allocRegs(): DoubleArray
    fun allocStack(): DoubleArray
    fun eval(i: Double, n: Double, t: Double, regs: DoubleArray, stack: DoubleArray, external: DoubleArray? = null)
}

/**
 * 编译一段程序表达式代码块。纯标量先走字节码快路径；快路径表达不了的
 * （向量、矩阵、分量访问、高级函数等）交给完整表达式解释器。
 */
fun compileExpressionBlock(code: String, extNames: List<String> = emptyList()): CompiledExpression? =
    try {
        GroupFormulaInputs(emptyMap()).compile(code, extNames)
    } catch (_: ScriptException) {
        null
    }

internal fun compileBoundExpressionBlock(statements: List<Node>, extNames: List<String>): CompiledExpression? =
    compileScalarBlock(statements, emptyList(), extNames) ?: InterpretedExpression.parse(statements, extNames)

private sealed interface Step
private class ScalarStep(val name: String, val formula: BlockFormula) : Step
private class ListStep(val names: List<String>, val formulas: List<BlockFormula>) : Step
private class VectorStep(val names: List<String>, val formula: BlockFormula, val color: Boolean) : Step

private class BlockFormula(node: Node, inputs: Collection<String>, result: RecipeNumericCompiler.Result) {
    private val runner = ScriptRuntime.ExpressionRunner(node, groupFormula = true)
    private val numeric = NumericFormula.compile(node, inputs, result)

    fun eval(ctx: ScriptRuntime.ProcessCtx): Any? = numeric?.eval(ctx) ?: runner.evalAny(ctx)
}

/** 按语句顺序逐条求值的解释器；只在快路径编不出时使用，允许向量/矩阵和完整内建函数。 */
private class InterpretedExpression private constructor(
    private val steps: List<Step>,
    private val extNames: List<String>,
) : CompiledExpression {

    // 逐粒子逐帧求值，变量表与上下文复用同一份，不清空重建。
    // 代价是这个实例不能跨线程同时用；与 ClientAnimationProgramManager 的单线程约定一致。
    private val vars = HashMap<String, Any?>()
    private val ctx = ScriptRuntime.ProcessCtx(0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, vars)

    override val regCount: Int get() = Reg.VAR_START + extNames.size
    override fun allocRegs(): DoubleArray = DoubleArray(regCount)
    override fun allocStack(): DoubleArray = DoubleArray(0)

    override fun eval(
        i: Double, n: Double, t: Double, regs: DoubleArray, stack: DoubleArray, external: DoubleArray?,
    ) {
        Reg.resetAttrs(regs)
        vars.clear()
        vars["i"] = i; vars["n"] = n; vars["t"] = t
        for ((name, slot) in Reg.ATTR_SLOTS) vars[name] = regs[slot]
        if (external != null) {
            for (idx in extNames.indices) {
                val value = external.getOrElse(idx) { 0.0 }
                vars[extNames[idx]] = value
                regs[Reg.VAR_START + idx] = value
            }
        }
        ctx.i = i; ctx.n = n; ctx.t = t
        for (step in steps) {
            when (step) {
                is ScalarStep -> write(step.name, step.formula.eval(ctx), regs)
                is ListStep -> for (idx in step.names.indices) {
                    write(step.names[idx], step.formulas[idx].eval(ctx), regs)
                }
                is VectorStep -> {
                    val value = step.formula.eval(ctx)
                    val count = if (step.color && value is Vec3) 3 else step.names.size
                    for (idx in 0 until count) write(step.names[idx], component(value, idx), regs)
                }
            }
        }
    }

    private fun write(name: String, value: Any?, regs: DoubleArray) {
        val scalar = when (value) {
            is Double -> value
            is Boolean -> if (value) 1.0 else 0.0
            else -> throw LocalizedArgumentException(translation("error.expression.scalar_output", name))
        }
        vars[name] = scalar
        when (name) {
            "i" -> regs[Reg.I] = scalar
            "n" -> regs[Reg.N] = scalar
            "t" -> regs[Reg.T] = scalar
        }
        Reg.ATTR_SLOTS[name]?.let { regs[it] = scalar }
    }

    private fun component(value: Any?, index: Int): Any = when (value) {
        is ColorVal -> listOf(value.r, value.g, value.b, value.a)[index]
        is Vec2 -> when (index) { 0 -> value.x; 1 -> value.y; else -> localizedError(translation("error.expression.vector_components")) }
        is Vec3 -> when (index) { 0 -> value.x; 1 -> value.y; 2 -> value.z; else -> localizedError(translation("error.expression.vector_components")) }
        is Vec4 -> when (index) { 0 -> value.x; 1 -> value.y; 2 -> value.z; 3 -> value.w; else -> localizedError(translation("error.expression.vector_components")) }
        is List<*> -> value.getOrNull(index) ?: throw LocalizedArgumentException(translation("error.expression.array_components"))
        else -> throw LocalizedArgumentException(translation("error.expression.unpack_type"))
    }

    companion object {
        fun parse(statements: List<Node>, extNames: List<String>): InterpretedExpression? {
            val steps = ArrayList<Step>()
            val inputNames = (listOf("i", "n", "t") + Reg.ATTR_SLOTS.keys + extNames).toMutableSet()
            for (stmt in statements) {
                val assign = stmt as? AssignNode ?: return null
                val names = when (val target = assign.target) {
                    is VarTarget -> groupVectors[target.name] ?: listOf(target.name)
                    is UnpackTarget -> target.names
                    else -> listOf(target.formulaName()?.takeIf { it in Reg.ATTR_SLOTS } ?: return null)
                }
                if (names.isEmpty()) return null
                val value = assign.value
                val color = (assign.target as? VarTarget)?.name == "color"
                fun scalar(node: Node) = BlockFormula(node, inputNames, RecipeNumericCompiler.Result.SCALAR)
                fun vector() = VectorStep(names, BlockFormula(value, inputNames, RecipeNumericCompiler.Result.VECTOR), color)
                steps += when {
                    value is ArrayNode -> {
                        if (value.items.size != names.size || assign.target is VarTarget && names.size == 1) return null
                        if (assign.target is VarTarget) vector()
                        else ListStep(names, value.items.map(::scalar))
                    }
                    names.size == 1 -> ScalarStep(names.single(), scalar(value))
                    else -> vector()
                }
                inputNames += names
            }
            return InterpretedExpression(steps, extNames)
        }
    }
}
