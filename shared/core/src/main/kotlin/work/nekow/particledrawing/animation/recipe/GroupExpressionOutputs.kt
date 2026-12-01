package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.AssignNode
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.script.UnpackTarget
import work.nekow.particledrawing.animation.script.VarTarget
import work.nekow.particledrawing.animation.script.parseStatements
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 固定成员组的公式只接管几何和颜色；运动状态由生成器的逐粒子公式维护。 */
object GroupExpressionOutputs {
    private val recipeOnly = setOf("vx", "vy", "vz", "glow", "light")

    fun validate(code: String) {
        val statements = try {
            parseStatements(code)
        } catch (error: ScriptException) {
            throw LocalizedArgumentException(translation("error.expression.formula_field", "then expression", error.message), error)
        }
        val unsupported = statements.filterIsInstance<AssignNode>().flatMap { statement ->
            when (val target = statement.target) {
                is VarTarget -> listOf(target.name)
                is UnpackTarget -> target.names
                else -> emptyList()
            }
        }.filter { it in recipeOnly }.distinct()
        requireLocalized(unsupported.isEmpty()) { translation("error.expression.output", unsupported.joinToString()) }
    }
}
