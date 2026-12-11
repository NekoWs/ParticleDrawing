package work.nekow.particledrawing.api

import work.nekow.particledrawing.animation.recipe.RecipeNumericProgram
import work.nekow.particledrawing.animation.script.BuiltinRegistry
import work.nekow.particledrawing.animation.script.CommandFormulaNames
import work.nekow.particledrawing.animation.script.bindFormulaMembers
import work.nekow.particledrawing.animation.script.parseExpression
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.script.ScriptRuntime
import work.nekow.particledrawing.animation.script.Vec3 as ScriptVec3
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3

internal data class CurveSampling(
    val expression: String,
    val strategy: Strategy,
    val live: Boolean,
    val duration: Int,
) {
    sealed interface Strategy { val limit: Int }
    data class Fixed(override val limit: Int) : Strategy
    data class Adaptive(val maxGap: Double, override val limit: Int) : Strategy

    init {
        requireLocalized(expression.isNotBlank() && expression.length <= ParticleRecipe.MAX_EXPRESSION) {
            translation("error.recipe.curve_expression")
        }
        val minPoints = if (strategy is Adaptive) 2 else 1
        requireLocalized(strategy.limit in minPoints..ParticleRecipe.MAX_SEEDS) {
            translation("error.recipe.curve_count", minPoints, ParticleRecipe.MAX_SEEDS)
        }
        requireLocalized(strategy !is Adaptive || (strategy.maxGap.isFinite() && strategy.maxGap > 0.0)) {
            translation("error.recipe.curve_gap")
        }
        requireLocalized(duration in 1..ParticleRecipe.MAX_EMIT_TICK) {
            translation("error.recipe.curve_duration", ParticleRecipe.MAX_EMIT_TICK)
        }
    }

    private val node by lazy {
        formula {
            parseExpression(expression).bindFormulaMembers(
                methodFunction = { CommandFormulaNames.mathFunction(it, BuiltinRegistry.names) },
            ) { path, origin ->
                // Adaptive probes have a parameter but no final index or sample count.
                CommandFormulaNames.bind(path, origin, mapOf("sample.u" to "u", "time.ms" to "t"), clock = "t")
            }
        }
    }
    private val numeric by lazy { RecipeNumericProgram.compileCurve(node) }

    val initial by lazy { Cursor(this, emptyList()).sample(0.0) }
    fun cursor(): Cursor = Cursor(this, initial.seeds.map { it.u })

    data class Frame(val seeds: List<ParticleSeed>, val limited: Boolean)

    /** Parameter indices stay in insertion order; only interval traversal uses sorted parameters. */
    class Cursor internal constructor(private val sampling: CurveSampling, initial: List<Double>) {
        private val parameters = ArrayList(initial)
        private val numeric = sampling.numeric
        private val inputs = DoubleArray(2)
        private val output = DoubleArray(3)
        private val runner by lazy(LazyThreadSafetyMode.NONE) { ScriptRuntime.ExpressionRunner(sampling.node) }
        private val variables = hashMapOf<String, Any?>()
        private val context = ScriptRuntime.ProcessCtx(0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 0.0, variables)

        fun sample(timeMs: Double): Frame {
            context.t = timeMs
            variables["t"] = timeMs
            inputs[1] = timeMs
            return when (val strategy = sampling.strategy) {
                is Fixed -> {
                    if (parameters.isEmpty()) seed(strategy.limit)
                    Frame(parameters.mapIndexed { index, u -> ParticleSeed(evaluate(u), u = u, localIndex = index) }, false)
                }
                is Adaptive -> {
                    val evaluated = HashMap<Double, Vec3>()
                    fun point(u: Double): Vec3 = evaluated.getOrPut(u) { evaluate(u) }
                    if (parameters.isEmpty()) parameters.addAll(AdaptiveCurveParameters.initial(strategy.limit))
                    val limited = AdaptiveCurveParameters.refine(parameters, strategy.limit, strategy.maxGap, ::point)
                    Frame(parameters.mapIndexed { index, u -> ParticleSeed(point(u), u = u, localIndex = index) }, limited)
                }
            }
        }

        private fun seed(count: Int) {
            if (count == 1) parameters += 0.0
            else repeat(count) { parameters += it.toDouble() / (count - 1) }
        }

        private fun evaluate(u: Double): Vec3 {
            if (numeric != null) {
                inputs[0] = u
                try {
                    numeric.run(inputs, output)
                    return checkedPosition(output[0], output[1], output[2])
                } catch (_: ArithmeticException) {
                    // The interpreter identifies the original failing operation.
                }
            }
            variables["u"] = u
            val value = requireNotNullLocalized(formula { runner.evalAny(context) } as? ScriptVec3) {
                translation("error.recipe.curve_expression")
            }
            return checkedPosition(value.x, value.y, value.z)
        }

        private fun checkedPosition(x: Double, y: Double, z: Double): Vec3 {
            requireLocalized(x.toFloat().isFinite() && y.toFloat().isFinite() && z.toFloat().isFinite()) {
                translation("error.recipe.curve_expression")
            }
            return Vec3(x, y, z)
        }
    }

    companion object {
        const val DEFAULT_COUNT = 128
        const val DEFAULT_LIMIT = 1600
        const val DEFAULT_DURATION = 80

        private inline fun <T> formula(action: () -> T): T = try {
            action()
        } catch (error: ScriptException) {
            throw LocalizedArgumentException(translation("error.expression.formula_field", "sample curve", error.message), error)
        }
    }
}
