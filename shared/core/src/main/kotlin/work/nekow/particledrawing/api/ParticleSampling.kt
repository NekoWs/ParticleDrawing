package work.nekow.particledrawing.api

import work.nekow.particledrawing.math.Vec3
import kotlin.math.floor
import kotlin.math.roundToInt
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 只提供采样方式；图形与变换由出生公式组合。 */
object ParticleSampling {
    @JvmStatic
    fun count(count: Int): List<ParticleSeed> {
        requireLocalized(count in 1..ParticleRecipe.MAX_SEEDS) { translation("error.sampling.count", ParticleRecipe.MAX_SEEDS) }
        return countSequence(count).toList()
    }

    @JvmStatic
    fun range(begin: Double, end: Double, step: Double): List<ParticleSeed> {
        val samples = rangeSequence(begin, end, step)
        requireLocalized(samples.size <= ParticleRecipe.MAX_SEEDS) { translation("error.sampling.step_limit") }
        return samples.toList()
    }

    @JvmStatic
    fun grid(min: Vec3, max: Vec3, step: Double): List<ParticleSeed> {
        val samples = gridSequence(min, max, step)
        requireLocalized(samples.size <= ParticleRecipe.MAX_SEEDS) {
            translation("error.sampling.grid_limit", samples.size, ParticleRecipe.MAX_SEEDS)
        }
        return samples.toList()
    }

    /** 按输入顺序生成显式出生样本，每个点连续重复 [repeatEach] 次。 */
    @JvmStatic
    @JvmOverloads
    fun points(points: List<Vec3>, repeatEach: Int = 1): List<ParticleSeed> {
        val sampleCount = points.size.toLong() * repeatEach
        requireLocalized(sampleCount in 1L..ParticleRecipe.MAX_SEEDS.toLong()) {
            translation("error.recipe.seed_count", ParticleRecipe.MAX_SEEDS)
        }
        return buildList(sampleCount.toInt()) {
            for (point in points) {
                repeat(repeatEach) { add(ParticleSeed(point)) }
            }
        }
    }

    /** 由配方按需取样，联机只传采样参数。适合超过显式样本表上限的来源。 */
    @JvmStatic
    fun countSequence(count: Int): List<ParticleSeed> = ProceduralSamples.Count(count)

    @JvmStatic
    fun rangeSequence(begin: Double, end: Double, step: Double): List<ParticleSeed> =
        ProceduralSamples.Range(begin, end, step)

    @JvmStatic
    fun gridSequence(min: Vec3, max: Vec3, step: Double): List<ParticleSeed> =
        ProceduralSamples.Grid(min, max, step)
}

/** 不可变、可索引的采样声明。样本在调度器取用时才生成。 */
internal sealed class ProceduralSamples : AbstractList<ParticleSeed>(), RandomAccess {
    abstract val descriptor: List<Any>

    protected fun checkIndex(index: Int) {
        if (index !in indices) throw IndexOutOfBoundsException("$index / $size")
    }

    protected fun fraction(index: Int): Double = if (size == 1) 0.0 else index.toDouble() / (size - 1)

    class Curve(val sampling: CurveSampling) : ProceduralSamples() {
        override val descriptor = listOf(sampling)
        override val size: Int get() = sampling.initial.seeds.size
        override fun get(index: Int): ParticleSeed = sampling.initial.seeds[index]
    }

    class Count(override val size: Int) : ProceduralSamples() {
        init { requireLocalized(size > 0) { translation("error.sampling.count", Int.MAX_VALUE) } }
        override val descriptor = listOf(size)
        override fun get(index: Int): ParticleSeed {
            checkIndex(index)
            return ParticleSeed(Vec3.ZERO, u = fraction(index), localIndex = index)
        }
    }

    /** Parameter tables in copy order, preserving local indexing through filtered selections. */
    class AdaptiveCopies(val parameters: List<DoubleArray>) : ProceduralSamples() {
        private val starts = IntArray(parameters.size + 1).apply {
            require(parameters.isNotEmpty() && parameters.size <= ParticleRecipe.MAX_RATE / 2)
            for ((copy, row) in parameters.withIndex()) {
                require(row.size in 2..(ParticleRecipe.MAX_RATE - this[copy]))
                require(row.first() == 0.0 && row.last() == 1.0 && (1 until row.size).all { row[it - 1] < row[it] })
                this[copy + 1] = this[copy] + row.size
            }
        }
        override val size = starts.last()
        private val owners = IntArray(size).apply {
            for (copy in parameters.indices) fill(copy, starts[copy], starts[copy + 1])
        }
        override val descriptor: List<Any> get() = listOf(parameters.map { it.asList() })

        override fun get(index: Int): ParticleSeed {
            checkIndex(index)
            val copy = owners[index]
            val localIndex = index - starts[copy]
            val values = parameters[copy]
            return ParticleSeed(Vec3.ZERO, u = values[localIndex], localIndex = localIndex,
                face = index, area = values.size.toDouble(), member = copy)
        }
    }

    /** A bounded materialization of an adaptive selection used by an emission child. */
    class AdaptiveSubset(private val seeds: List<ParticleSeed>) : ProceduralSamples() {
        init { require(seeds.size in 1..RecipeEmission.MAX_CHILD_SEEDS) }
        override val size: Int get() = seeds.size
        override val descriptor: List<Any> get() = listOf(seeds)
        override fun get(index: Int): ParticleSeed = seeds[index]
    }

    /** One position table for all copies of a compose draw. */
    class Geometry(val points: List<Vec3>, val samples: Int, override val size: Int) : ProceduralSamples() {
        init {
            require(size in 1..ParticleRecipe.MAX_RATE && samples in 1..size && size % samples == 0)
            require(points.size in 1..samples)
            require(points.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() })
        }
        override val descriptor = listOf(points, samples, size)

        override fun get(index: Int): ParticleSeed {
            checkIndex(index)
            val sample = index % samples
            val pointIndex = if (samples == points.size) sample else {
                val u = sample.toDouble() / maxOf(1, samples - 1)
                (u * (points.size - 1)).roundToInt()
            }
            val point = points[pointIndex]
            return ParticleSeed(point, u = fraction(index), localIndex = index)
        }
    }

    /**
     * A potentially tiled source with a baked ordered subset of its original candidates.
     * Compact scheduling indices do not replace the metadata of the original candidates.
     */
    class Selection private constructor(
        val source: ProceduralSamples,
        val candidates: Int,
        private val ordinals: IntArray?,
        private val packed: ByteArray?,
    ) : ProceduralSamples() {
        constructor(source: ProceduralSamples, candidates: Int) : this(source, candidates, null, null)

        init {
            require(source is Count || source is Geometry || source is Grid || source is AdaptiveCopies)
            require(candidates in 1..ParticleRecipe.MAX_RATE && candidates % source.size == 0)
            require(source !is AdaptiveCopies || candidates == source.size)
            if (ordinals != null) {
                require(ordinals.isNotEmpty() && ordinals.size <= candidates)
                var previous = -1
                for (ordinal in ordinals) {
                    require(ordinal > previous && ordinal < candidates)
                    previous = ordinal
                }
            }
        }

        override val size: Int get() = ordinals?.size ?: candidates
        override val descriptor = listOf("selection", source.descriptor, candidates, ordinals?.asList().orEmpty())

        override fun get(index: Int): ParticleSeed {
            checkIndex(index)
            val ordinal = ordinals?.get(index) ?: index
            val seed = source[ordinal % source.size]
            if (source is AdaptiveCopies) return seed
            return seed.copy(u = ordinal.toDouble() / maxOf(1, candidates - 1), localIndex = ordinal)
        }

        fun mask(): ByteArray? = packed?.copyOf()

        companion object {
            fun maskSize(candidates: Int): Int = (candidates + 7) ushr 3

            fun fromMask(source: ProceduralSamples, candidates: Int, size: Int, mask: ByteArray): Selection {
                require(candidates in 1..ParticleRecipe.MAX_RATE && size in 1..candidates)
                require(mask.size == maskSize(candidates))
                val selected = IntArray(size)
                var cursor = 0
                for ((byte, raw) in mask.withIndex()) {
                    var bits = raw.toInt() and 0xFF
                    while (bits != 0) {
                        require(cursor < size)
                        selected[cursor++] = byte * 8 + Integer.numberOfTrailingZeros(bits)
                        bits = bits and (bits - 1)
                    }
                }
                require(cursor == size)
                return Selection(source, candidates, selected, mask.copyOf())
            }
        }
    }

    class Range(val begin: Double, val end: Double, val step: Double) : ProceduralSamples() {
        override val size = axisSize(begin, end, step, "error.sampling.range")
        override val descriptor = listOf(begin, end, step)
        override fun get(index: Int): ParticleSeed {
            checkIndex(index)
            return ParticleSeed(Vec3.ZERO, u = begin + index * step, localIndex = index)
        }
    }

    class Grid(val min: Vec3, val max: Vec3, val step: Double) : ProceduralSamples() {
        init { requireLocalized(step.isFinite() && step > 0.0) { translation("error.sampling.grid_step") } }
        internal val nx = axisSize(min.x, max.x, step, "error.sampling.grid_bounds")
        internal val ny = axisSize(min.y, max.y, step, "error.sampling.grid_bounds")
        internal val nz = axisSize(min.z, max.z, step, "error.sampling.grid_bounds")
        private val plane = nx.toLong() * ny
        override val size: Int
        override val descriptor = listOf(min, max, step)

        init {
            requireLocalized(plane <= Int.MAX_VALUE.toLong() / nz) { translation("error.sampling.sequence_limit", Int.MAX_VALUE) }
            size = (plane * nz).toInt()
        }

        override fun get(index: Int): ParticleSeed = coordinates(index) { x, y, z, u ->
            ParticleSeed(Vec3(x, y, z), u = u, localIndex = index)
        }

        internal inline fun <T> coordinates(index: Int, sample: (Double, Double, Double, Double) -> T): T {
            checkIndex(index)
            return sample(
                min.x + (index % nx) * step,
                min.y + ((index / nx) % ny) * step,
                min.z + (index / plane) * step,
                fraction(index),
            )
        }
    }

    companion object {
        fun same(left: List<ParticleSeed>, right: List<ParticleSeed>): Boolean = when {
            left === right -> true
            left is Curve || right is Curve -> left is Curve && right is Curve && left.sampling == right.sampling
            left is ProceduralSamples && right is ProceduralSamples && left.descriptor == right.descriptor -> true
            left.size > ParticleRecipe.MAX_SEEDS || right.size > ParticleRecipe.MAX_SEEDS -> false
            else -> left == right
        }

        private fun axisSize(begin: Double, end: Double, step: Double, error: String): Int {
            requireLocalized(begin.isFinite() && end.isFinite() && step.isFinite() && step > 0.0 && end >= begin) { translation(error) }
            val count = floor((end - begin) / step + 1e-9) + 1.0
            requireLocalized(count in 1.0..Int.MAX_VALUE.toDouble() && (begin + (count - 1.0) * step).isFinite()) {
                translation("error.sampling.sequence_limit", Int.MAX_VALUE)
            }
            return count.toInt()
        }
    }
}
