package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.recipe.RecipeNumericCompiler.Input
import work.nekow.particledrawing.animation.recipe.RecipeNumericCompiler.Shape
import work.nekow.particledrawing.animation.script.ColorVal
import work.nekow.particledrawing.animation.script.FormulaMath
import work.nekow.particledrawing.animation.script.Node
import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.animation.script.Vec2
import work.nekow.particledrawing.animation.script.Vec3
import work.nekow.particledrawing.animation.script.Vec4

internal class NumericFormula private constructor(
    private val program: RecipeNumericExpression,
    inputSize: Int,
) {
    private val inputs = DoubleArray(inputSize)
    private val outputs = DoubleArray(program.outputWidth)

    fun eval(ctx: ScriptRuntime.ProcessCtx): Any? {
        for ((name, input) in program.usedInputs) {
            val value = ctx.vars[name]
            if (numericShape(value) != input.shape) return null
            val slot = input.slot
            when (value) {
                is Double -> inputs[slot] = value
                is Boolean -> inputs[slot] = if (value) 1.0 else 0.0
                is Vec2 -> {
                    inputs[slot] = value.x
                    inputs[slot + 1] = value.y
                }
                is Vec3 -> {
                    inputs[slot] = value.x
                    inputs[slot + 1] = value.y
                    inputs[slot + 2] = value.z
                }
                is Vec4 -> {
                    inputs[slot] = value.x
                    inputs[slot + 1] = value.y
                    inputs[slot + 2] = value.z
                    inputs[slot + 3] = value.w
                }
                is ColorVal -> {
                    inputs[slot] = value.r
                    inputs[slot + 1] = value.g
                    inputs[slot + 2] = value.b
                    inputs[slot + 3] = value.a
                }
            }
        }
        return try {
            program.run(inputs, outputs)
            program.decode(outputs)
        } catch (_: ArithmeticException) {
            // The existing evaluator reports the source location for arithmetic errors.
            null
        }
    }

    companion object {
        fun compile(
            node: Node, names: Collection<String>, result: RecipeNumericCompiler.Result,
        ): NumericFormula? {
            if (!FormulaMath.isUsedBy(node)) return null
            val slots = names.withIndex().associate { (slot, name) -> name to slot }
            val program = RecipeNumericProgram.compileExpression(node, slots, result) ?: return null
            return NumericFormula(program, slots.size)
        }

        fun compileTyped(node: Node, names: Set<String>, ctx: ScriptRuntime.ProcessCtx): NumericFormula? {
            var slot = 0
            val bindings = LinkedHashMap<String, Input>()
            for (name in names) {
                val shape = numericShape(ctx.vars[name]) ?: return null
                bindings[name] = Input(slot, shape)
                slot += shape.width
            }
            val program = RecipeNumericProgram.compileTypedExpression(node, bindings, RecipeNumericCompiler.Result.VALUE)
                ?: return null
            return NumericFormula(program, slot)
        }
    }
}

private fun numericShape(value: Any?): Shape? = when (value) {
    is Double -> Shape.NUMBER
    is Boolean -> Shape.BOOLEAN
    is Vec2 -> Shape.VEC2
    is Vec3 -> Shape.VEC3
    is Vec4 -> Shape.VEC4
    is ColorVal -> Shape.COLOR
    else -> null
}
