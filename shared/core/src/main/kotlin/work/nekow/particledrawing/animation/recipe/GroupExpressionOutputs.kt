package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.AssignNode
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.script.UnpackTarget
import work.nekow.particledrawing.animation.script.formulaName
import work.nekow.particledrawing.animation.script.parseStatements
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 固定成员组的公式只接管几何和颜色；运动状态由生成器的逐粒子公式维护。 */
object GroupExpressionOutputs {
    private val recipeOnly = setOf("velocity", "acceleration", "glow", "light")

    fun validate(code: String) {
        val statements = try {
            parseStatements(code)
        } catch (error: ScriptException) {
            throw LocalizedArgumentException(translation("error.expression.formula_field", "then expression", error.message), error)
        }
        val unsupported = statements.filterIsInstance<AssignNode>().flatMap { statement ->
            when (val target = statement.target) {
                is UnpackTarget -> target.names
                else -> listOfNotNull(target.formulaName())
            }
        }.filter { it.substringBefore('.') in recipeOnly }.distinct()
        requireLocalized(unsupported.isEmpty()) { translation("error.expression.output", unsupported.joinToString()) }
    }
}
