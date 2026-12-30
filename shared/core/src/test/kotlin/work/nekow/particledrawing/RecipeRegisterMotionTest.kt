package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeRegisterMotion
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.script.compileRegisterCode
import work.nekow.particledrawing.animation.script.parseExpressionNode
import kotlin.test.*

class RecipeRegisterMotionTest {
    private val slots = mapOf("x0" to 16, "y0" to 17, "z0" to 18, "s0" to 19, "s1" to 20, "s2" to 21, "s3" to 22)
    private fun program(gain: Double, tail: String = "sqrt(abs(s2)) + pow(x0, 2)") =
        assertNotNull(compileRegisterCode(listOf(
            "s0" to assertNotNull(parseExpressionNode("clamp(x0 + y0 * -gain, y0, z0)")),
            "s1" to assertNotNull(parseExpressionNode("sin(x0) * cos(y0) + atan2(y0, z0)")),
            "s2" to assertNotNull(parseExpressionNode("min(s0, s1) - max(s1, s0) + y0 % 3")),
            "s3" to assertNotNull(parseExpressionNode(tail)),
        ), slots, 23, constantValues = mapOf("gain" to gain)))

    @Test
    fun kernelSharesOnlyTheLayoutAndRetainsDoubleSemantics() {
        val a = program(0.25)
        val b = program(0.75)
        val first = assertNotNull(RecipeRegisterMotion.bind(a.program))
        val second = assertNotNull(RecipeRegisterMotion.bind(b.program))
        for (round in 0..1) {
            if (round == 1) a.rebind(mapOf("gain" to 2.5))
            for ((code, kernel) in listOf(a to first, b to second)) {
                for (x in doubleArrayOf(-0.0, 0.0, 1.0, -0.25, 1e-30, Double.NaN, Double.POSITIVE_INFINITY)) {
                    for (y in doubleArrayOf(-0.0, 0.0, 0.35, -1.0, 2.0)) {
                        val input = DoubleArray(23)
                        input[16] = x
                        input[17] = y
                        input[18] = 0.1
                        val expected = input.copyOf()
                        code.program.exec(expected, DoubleArray(code.stackSize), null)
                        kernel.run(input)
                        assertContentEquals(expected, input)
                    }
                }
            }
        }
        val vars = DoubleArray(23).also { it[16] = 1.0; it[17] = -1.0; it[18] = 4.0 }
        val copy = vars.copyOf()
        first.run(vars)
        second.run(copy)
        assertEquals(3.5, vars[19])
        assertEquals(1.75, copy[19])
    }

    @Test
    fun unsupportedProgramsAndErrorsDoNotSilentlyChangeEvaluation() {
        val unsupported = program(1.0, "random()")
        assertNull(RecipeRegisterMotion.bind(unsupported.program))
        val division = program(1.0, "x0 / z0")
        val compiled = assertNotNull(RecipeRegisterMotion.bind(division.program))
        val expected = assertFailsWith<ScriptException> {
            division.program.exec(DoubleArray(23), DoubleArray(division.stackSize), null)
        }
        assertEquals(expected.message, assertFailsWith<ScriptException> { compiled.run(DoubleArray(23)) }.message)
    }
}
