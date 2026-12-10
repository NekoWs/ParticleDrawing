package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.Node
import work.nekow.particledrawing.animation.script.RandState
import work.nekow.particledrawing.animation.script.clampNum
import work.nekow.particledrawing.animation.script.jsRound
import work.nekow.particledrawing.animation.script.toInt32
import kotlin.math.floor

internal fun interface RecipeNumericStage {
    fun run(inputs: DoubleArray, shared: DoubleArray, group: DoubleArray, sample: DoubleArray, outputs: DoubleArray)
}

internal fun interface RecipeNumericCurve {
    fun run(inputs: DoubleArray, outputs: DoubleArray)
}

/** Generated stages are stateless and can be shared between runtimes. */
internal class RecipeNumericKernel(
    val sharedStage: RecipeNumericStage,
    val groupStage: RecipeNumericStage,
    val sampleStage: RecipeNumericStage,
    val updateStage: RecipeNumericStage,
    val sharedSize: Int,
    val groupSize: Int,
    val groupStride: Int,
    val sampleSize: Int,
    val inputMask: Int,
)

/** Scratch space belongs to one runtime. The sampled values belong to their particle and plan. */
internal class RecipeNumericProgram(internal val kernel: RecipeNumericKernel) {
    class Sample(val owner: Any, val values: DoubleArray)

    private val owner = Any()
    private val inputs = DoubleArray(INPUTS.size).also { it[4] = 1.0 }
    private val shared = DoubleArray(kernel.sharedSize)
    private val group = DoubleArray(kernel.groupSize)
    private var lastTime = Double.NaN
    private var groupStart = Double.NaN
    private var groupEnd = Double.NaN

    fun write(particle: RecipeRuntime.Particle, count: Int, time: Double): Boolean {
        val index = particle.index.toDouble()
        inputs[0] = index
        if (usesInput(1)) inputs[1] = count.toDouble()
        if (usesInput(2)) inputs[2] = particle.seed.u
        if (kernel.inputMask and AGE_INPUTS != 0) {
            inputs[5] = particle.age.toDouble()
            inputs[6] = particle.lifetime.toDouble()
            inputs[7] = if (particle.lifetime > 0) inputs[5] / inputs[6] else 0.0
        }
        if (kernel.inputMask and SEED_INPUTS != 0) {
            val position = particle.seed.position
            inputs[8] = position.x
            inputs[9] = position.y
            inputs[10] = position.z
        }
        val registers = particle.regs
        var sample = particle.numericSample?.takeIf { it.owner === owner }?.values
        try {
            if (time != lastTime) {
                inputs[3] = time
                kernel.sharedStage.run(inputs, shared, group, EMPTY, registers)
                lastTime = time
                groupStart = Double.NaN
            }
            if (kernel.groupStride > 1 && !(index >= groupStart && index < groupEnd)) {
                kernel.groupStage.run(inputs, shared, group, EMPTY, registers)
                // Beyond the exact integer range of these bounds, recompute for each sample.
                groupStart = if (index in 0.0..EXACT_BOUNDS) floor(index / kernel.groupStride) * kernel.groupStride else Double.NaN
                groupEnd = groupStart + kernel.groupStride
            }
            if (sample == null && kernel.sampleSize > 0) {
                sample = DoubleArray(kernel.sampleSize)
                kernel.sampleStage.run(inputs, shared, group, sample, registers)
                particle.numericSample = Sample(owner, sample)
            }
            kernel.updateStage.run(inputs, shared, group, sample ?: EMPTY, registers)
        } catch (_: ArithmeticException) {
            // Replay using the interpreter to report the original formula and source location.
            lastTime = Double.NaN
            groupStart = Double.NaN
            return false
        }
        return true
    }

    private fun usesInput(index: Int): Boolean = kernel.inputMask and (1 shl index) != 0

    companion object {
        val INPUTS = listOf("i", "n", "u", "t", "dt", "age", "life", "progress", "seed.pos.x", "seed.pos.y", "seed.pos.z")
        private val EMPTY = DoubleArray(0)
        private const val AGE_INPUTS = 0b111 shl 5
        private const val SEED_INPUTS = 0b111 shl 8
        private const val EXACT_BOUNDS = 4503599627370496.0

        fun compile(
            lets: List<RecipeNumericCompiler.NumericLet>,
            outputs: List<RecipeExpressions.OutputGroup>,
        ): RecipeNumericProgram? = loadKernel {
            RecipeNumericCache.recipe(lets, outputs)?.let(::RecipeNumericProgram)
        }

        fun compileCurve(node: Node): RecipeNumericCurve? = loadKernel {
            RecipeNumericCache.curve(node) {
                val stage = RecipeNumericCompiler(emptyList(), emptyList()).compileCurve(node) ?: return@curve null
                RecipeNumericCurve { inputs, output -> stage.run(inputs, EMPTY, EMPTY, EMPTY, output) }
            }
        }

        private inline fun <T> loadKernel(compile: () -> T): T? = try {
            compile()
        } catch (_: LinkageError) {
            // Standalone hosts may omit the bytecode library.
            null
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}

/** Small exact operations shared by all generated kernels. */
internal object RecipeNumericMath {
    @JvmStatic fun finite(value: Double): Double {
        if (!value.isFinite()) throw ArithmeticException()
        return value
    }

    @JvmStatic fun color(value: Double): Double {
        if (value !in 0.0..1.0) throw ArithmeticException()
        return value
    }

    @JvmStatic fun divide(a: Double, b: Double): Double {
        if (b == 0.0) throw ArithmeticException()
        return a / b
    }

    @JvmStatic fun mod(a: Double, b: Double): Double {
        if (b == 0.0) throw ArithmeticException()
        return a - b * floor(a / b)
    }

    @JvmStatic fun smoothstep(a: Double, b: Double, x: Double): Double {
        val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    @JvmStatic fun clamp(value: Double, lo: Double, hi: Double): Double = clampNum(value, lo, hi)

    @JvmStatic fun lerp(a: Double, b: Double, t: Double): Double = a + (b - a) * t
    @JvmStatic fun fract(value: Double): Double = value - floor(value)
    @JvmStatic fun round(value: Double): Double = jsRound(value)
    @JvmStatic fun step(edge: Double, value: Double): Double = if (value >= edge) 1.0 else 0.0
    @JvmStatic fun rand(seed: Double): Double = RandState(toInt32(seed)).next()
}
