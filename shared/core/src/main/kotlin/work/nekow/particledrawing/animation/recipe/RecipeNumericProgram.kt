package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.Node
import work.nekow.particledrawing.animation.script.RandState
import work.nekow.particledrawing.animation.script.clampNum
import work.nekow.particledrawing.animation.script.jsRound
import work.nekow.particledrawing.animation.script.jsTrunc
import work.nekow.particledrawing.animation.script.noise3D
import work.nekow.particledrawing.animation.script.toInt32
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

internal fun interface RecipeNumericStage {
    fun run(inputs: DoubleArray, shared: DoubleArray, group: DoubleArray, sample: DoubleArray, outputs: DoubleArray, constants: DoubleArray)
}

internal fun interface RecipeNumericCurve {
    fun run(inputs: DoubleArray, outputs: DoubleArray)
}

internal class RecipeNumericExpression(
    private val stage: RecipeNumericStage,
    val usedInputs: Map<String, RecipeNumericCompiler.Input>,
    val outputWidth: Int,
    val decode: (DoubleArray) -> Any,
) : RecipeNumericCurve {
    override fun run(inputs: DoubleArray, outputs: DoubleArray) =
        stage.run(inputs, EMPTY, EMPTY, EMPTY, outputs, EMPTY)

    companion object {
        private val EMPTY = DoubleArray(0)
    }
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
    val scratchSize: Int,
    val inputMask: Int,
)

/** Scratch space belongs to one runtime. The sampled values belong to their particle and plan. */
internal class RecipeNumericProgram(internal val kernel: RecipeNumericKernel, private val constants: DoubleArray) {
    class Sample(val owner: Any, val values: DoubleArray)

    private val owner = Any()
    // Split update blocks can pass let values through the tail of the runtime's input array.
    private val inputs = DoubleArray(INPUTS.size + kernel.scratchSize).also { it[4] = 1.0 }
    private val shared = DoubleArray(kernel.sharedSize)
    private val group = DoubleArray(kernel.groupSize)
    private var lastTime = UNSET_TIME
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
        if (usesInput(SAMPLE_INDEX)) inputs[SAMPLE_INDEX] = particle.seed.localIndex.toDouble()
        if (usesInput(SAMPLE_FACE)) inputs[SAMPLE_FACE] = particle.seed.face.toDouble()
        if (usesInput(SAMPLE_AREA)) inputs[SAMPLE_AREA] = particle.seed.area
        if (usesInput(SAMPLE_MEMBER)) inputs[SAMPLE_MEMBER] = particle.seed.member.toDouble()
        val registers = particle.regs
        var sample = particle.numericSample?.takeIf { it.owner === owner }?.values
        try {
            if (time.toRawBits() != lastTime) {
                inputs[3] = time
                kernel.sharedStage.run(inputs, shared, group, EMPTY, registers, constants)
                lastTime = time.toRawBits()
                groupStart = Double.NaN
            }
            if (kernel.groupStride > 1 && !(index >= groupStart && index < groupEnd)) {
                kernel.groupStage.run(inputs, shared, group, EMPTY, registers, constants)
                // Beyond the exact integer range of these bounds, recompute for each sample.
                groupStart = if (index in 0.0..EXACT_BOUNDS) floor(index / kernel.groupStride) * kernel.groupStride else Double.NaN
                groupEnd = groupStart + kernel.groupStride
            }
            if (sample == null && kernel.sampleSize > 0) {
                sample = DoubleArray(kernel.sampleSize)
                kernel.sampleStage.run(inputs, shared, group, sample, registers, constants)
                particle.numericSample = Sample(owner, sample)
            }
            kernel.updateStage.run(inputs, shared, group, sample ?: EMPTY, registers, constants)
        } catch (_: ArithmeticException) {
            // Replay using the interpreter to report the original formula and source location.
            lastTime = UNSET_TIME
            groupStart = Double.NaN
            return false
        }
        return true
    }

    private fun usesInput(index: Int): Boolean = kernel.inputMask and (1 shl index) != 0

    companion object {
        private const val SAMPLE_INDEX = 11
        private const val SAMPLE_FACE = 12
        private const val SAMPLE_AREA = 13
        private const val SAMPLE_MEMBER = 14
        val SAMPLE_METADATA = listOf(RecipeInput.SAMPLE_INDEX, RecipeInput.SAMPLE_FACE, RecipeInput.SAMPLE_AREA, RecipeInput.SAMPLE_MEMBER)
        val INPUTS = listOf("i", "n", "u", "t", "dt", "age", "life", "progress", "seed.pos.x", "seed.pos.y", "seed.pos.z") +
            SAMPLE_METADATA.map { it.key }
        private val EMPTY = DoubleArray(0)
        private val CURVE_INPUTS = mapOf("u" to 0, "t" to 1)
        private const val AGE_INPUTS = 0b111 shl 5
        private const val SEED_INPUTS = 0b111 shl 8
        private val UNSET_TIME = Double.NaN.toRawBits()
        private const val EXACT_BOUNDS = 4503599627370496.0

        fun compile(
            lets: List<RecipeNumericCompiler.NumericLet>,
            outputs: List<RecipeExpressions.OutputGroup>,
        ): RecipeNumericProgram? = loadKernel {
            RecipeNumericCache.recipe(lets, outputs)
        }

        fun compileCurve(node: Node): RecipeNumericCurve? =
            compileExpression(node, CURVE_INPUTS, RecipeNumericCompiler.Result.VEC3)

        fun compileExpression(
            node: Node, inputs: Map<String, Int>, result: RecipeNumericCompiler.Result,
            definitions: List<Pair<String, Node>> = emptyList(),
        ): RecipeNumericExpression? = compileTypedExpression(
            node, inputs.mapValues { (_, slot) -> RecipeNumericCompiler.Input(slot, RecipeNumericCompiler.Shape.NUMBER) },
            result, definitions,
        )

        fun compileTypedExpression(
            node: Node, inputs: Map<String, RecipeNumericCompiler.Input>, result: RecipeNumericCompiler.Result,
            definitions: List<Pair<String, Node>> = emptyList(),
        ): RecipeNumericExpression? = loadKernel {
            RecipeNumericCache.standalone(node, inputs, definitions, result) {
                RecipeNumericCompiler(emptyList(), emptyList()).compileExpression(node, inputs, definitions, result)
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

    @JvmStatic fun angle(a: Double, b: Double, dot: Double): Double =
        if (a == 0.0 || b == 0.0) PI / 2 else acos((dot / (a * b)).coerceIn(-1.0, 1.0))

    @JvmStatic fun trunc(value: Double): Double = jsTrunc(value)

    @JvmStatic fun norm(index: Double, count: Double): Double {
        if (index % 1.0 != 0.0 || count % 1.0 != 0.0 || index < 0.0 || count < 0.0) throw ArithmeticException()
        return index.toInt().toDouble() / maxOf(count.toInt() - 1, 1).toDouble()
    }

    @JvmStatic fun hash(seed: Double, salt: Double): Double {
        if (seed % 1.0 != 0.0 || salt % 1.0 != 0.0) throw ArithmeticException()
        var bits = (toInt32(seed) xor toInt32(salt)) + 0x9e3779b9.toInt()
        bits = (bits xor (bits ushr 16)) * 0x85ebca6b.toInt()
        bits = (bits xor (bits ushr 13)) * 0xc2b2ae35.toInt()
        return ((bits xor (bits ushr 16)) and Int.MAX_VALUE).toDouble() / 2147483648.0
    }

    @JvmStatic fun map_range(value: Double, low: Double, high: Double, from: Double, to: Double): Double {
        if (low == high) throw ArithmeticException()
        return lerp(from, to, (value - low) / (high - low))
    }

    @JvmStatic fun remap(value: Double, low: Double, high: Double, from: Double, to: Double): Double =
        map_range(value, low, high, from, to).coerceIn(minOf(from, to), maxOf(from, to))

    @JvmStatic fun noise(x: Double, y: Double, z: Double): Double = noise3D(x, y, z, 0)
    @JvmStatic fun noise(x: Double, y: Double, z: Double, seed: Double): Double = noise3D(x, y, z, toInt32(seed))

    @JvmStatic fun fbm(x: Double, y: Double, z: Double): Double = fbm(x, y, z, 4.0, 0.0)
    @JvmStatic fun fbm(x: Double, y: Double, z: Double, octaves: Double): Double = fbm(x, y, z, octaves, 0.0)
    @JvmStatic fun fbm(x: Double, y: Double, z: Double, octaves: Double, seed: Double): Double =
        work.nekow.particledrawing.animation.script.fbm(x, y, z, jsTrunc(octaves).toInt(), toInt32(seed))

    @JvmStatic fun ease_linear(a: Double, b: Double, t: Double): Double = lerp(a, b, t)

    @JvmStatic fun ease_in_out(a: Double, b: Double, fraction: Double): Double {
        val t = fraction.coerceIn(0.0, 1.0)
        return a + (b - a) * t * t * (3 - 2 * t)
    }

    @JvmStatic fun ease_out_back(a: Double, b: Double, fraction: Double): Double {
        val t = fraction.coerceIn(0.0, 1.0)
        val c1 = 1.70158
        val c3 = c1 + 1
        return a + (b - a) * (1 + c3 * (t - 1).pow(3) + c1 * (t - 1).pow(2))
    }

    @JvmStatic fun ease_in_elastic(a: Double, b: Double, fraction: Double): Double {
        val t = fraction.coerceIn(0.0, 1.0)
        val v = if (t == 0.0 || t == 1.0) t else (-2.0).pow(10 * (t - 1)) * sin((t * 10 - 10.75) * (2 * PI) / 3)
        return lerp(a, b, v)
    }
}
