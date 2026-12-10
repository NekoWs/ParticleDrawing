package work.nekow.particledrawing.api

import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.translation

/** 组程序编排时使用的条件公式。变量 n 为成员数，r 可表示重复序号。 */
class GroupProgramCondition(private val expression: String) {
    private val runner = ScriptRuntime.ExpressionRunner(expression)

    @JvmOverloads
    fun matches(members: Int, parameters: Map<String, Double> = emptyMap()): Boolean {
        val variables = LinkedHashMap<String, Any>(parameters)
        variables["n"] = members.toDouble()
        val context = ScriptRuntime.ProcessCtx(
            i = 0.0, n = members.toDouble(), t = 0.0, dt = 1.0, life = 1.0, uv_x = 0.0, uv_y = 0.0,
            vars = variables,
        )
        return when (val value = runner.evalAny(context)) {
            is Boolean -> value
            is Double -> value.isFinite() && value != 0.0
            else -> throw LocalizedArgumentException(translation("error.program.condition", expression))
        }
    }
}
