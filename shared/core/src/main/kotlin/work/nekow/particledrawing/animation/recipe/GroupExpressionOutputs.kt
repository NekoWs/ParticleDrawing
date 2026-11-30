package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 固定成员组的公式只接管几何和颜色；运动状态由生成器的逐粒子公式维护。 */
object GroupExpressionOutputs {
    fun validate(code: String) {
        val unsupported = code.split(';').flatMap { statement ->
            // 复合赋值（vx += 1 / light *= 2）的目标名要去掉尾部运算符再比对，
            // 否则 substringBefore('=') 会得到 "vx +" 而绕过黑名单。
            statement.substringBefore('=').trim()
                .trimEnd('+', '-', '*', '/', '%', '=', ' ')
                .removeSurrounding("[", "]").split(',').map(String::trim)
        }.filter { it in setOf("vx", "vy", "vz", "glow", "light") }.distinct()
        requireLocalized(unsupported.isEmpty()) { translation("error.expression.output", unsupported.joinToString()) }
    }
}
