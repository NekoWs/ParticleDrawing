package work.nekow.particledrawing

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.perf.ParticlePerf

/** Run with PD_WHITE_TIDE pointing at the original continued mcfunction. */
class WhiteTideRecipeBenchmarkTest {
    @Test
    fun benchmarkOriginalComposition() {
        val file = File(System.getenv("PD_WHITE_TIDE") ?: return)
        val sources = file.readText().replace(Regex("\\\\\\r?\\n\\s*"), "").lineSequence()
            .filter { it.startsWith("pdraw particle compose ") }
            .map { it.substring(it.indexOf('{')) }.toList()
        assertEquals(14, sources.size)
        val perf = LongArray(ParticlePerf.names.size)
        ParticlePerf.attach()
        val parseStart = System.nanoTime()
        val plans = sources.map(ParticleComposition::parse)
        val parseMillis = elapsedMs(parseStart)
        val subbatches = plans.sumOf { plan -> plan.batches.sumOf { it.count / it.samples } }
        assertEquals(844, subbatches)

        val initStart = System.nanoTime()
        val recipes = plans.flatMap { plan ->
            plan.batches.mapNotNull { batch -> batch.toRecipe(plan.lifetime, batch.resolveSeeds { error(it) }) }
        }
        val execution = RecipeRuntime.FormulaExecutionCounts()
        val runtimes = recipes.map { RecipeRuntime(it, burst = true).also { runtime -> runtime.formulaExecutionCounts = execution } }
        val initMillis = elapsedMs(initStart)
        val tickTimes = DoubleArray(184)
        val tickParticles = IntArray(tickTimes.size)
        val peaks = setOf(116, 168)
        val peakStates = mutableMapOf<Int, List<List<ParticleState>>>()
        repeat(tickTimes.size) { tick ->
            val start = System.nanoTime()
            for (runtime in runtimes) runtime.tick()
            tickTimes[tick] = elapsedMs(start)
            tickParticles[tick] = runtimes.sumOf { it.particles.size }
            if (tick in peaks) peakStates[tick] = capture(runtimes)
        }
        ParticlePerf.drain(perf)

        val expressionsField = RecipeRuntime::class.java.getDeclaredField("expressions").also { it.isAccessible = true }
        val expressions = runtimes.map { expressionsField.get(it) as RecipeExpressions }
        val register = expressions.count { it.fast != null }
        val numeric = expressions.mapNotNull { it.numeric }
        val fallback = expressions.size - register - numeric.size
        val stages = ParticlePerf.names.mapIndexed { i, name -> "$name=${perf[i] / 1_000_000.0}" }.joinToString(" ")
        println("WHITE TIDE subbatches=$subbatches batches=${recipes.size} register=$register bytecode=${numeric.size} " +
            "fallback=$fallback kernels=${numeric.map { it.kernel }.distinct().size} " +
            "parseMs=$parseMillis setupMs=$initMillis birthMs=${tickTimes[0]} " +
            "tick116Ms=${tickTimes[116]} tick168Ms=${tickTimes[168]} " +
            "tick116MedianMs=${medianAround(tickTimes, 116)} tick168MedianMs=${medianAround(tickTimes, 168)} " +
            "tick116Particles=${tickParticles[116]} tick168Particles=${tickParticles[168]} $stages")
        println("WHITE TIDE interpretedBirths=${execution.interpretedBirths} interpretedUpdates=${execution.interpretedUpdates} " +
            "generatedReplays=${execution.generatedReplays}")
        assertEquals(0, fallback)
        assertEquals(0, execution.interpretedBirths)
        assertEquals(0, execution.interpretedUpdates)
        assertEquals(0, execution.generatedReplays)
        for (tick in peaks) assertEquals(31_820, tickParticles[tick])
        if (System.getenv("PD_WHITE_TIDE_VERIFY") == "1") {
            val slow = recipes.map { RecipeRuntime(it, burst = true, preferFast = false) }
            repeat(tickTimes.size) { tick ->
                for (runtime in slow) runtime.tick()
                if (tick in peaks) {
                    val expected = capture(slow)
                    val actual = peakStates.getValue(tick)
                    for (batch in expected.indices) {
                        assertEquals(expected[batch].size, actual[batch].size, "tick $tick batch $batch size")
                        for (particle in expected[batch].indices) {
                            assertEquals(expected[batch][particle], actual[batch][particle], "tick $tick batch $batch particle $particle")
                        }
                    }
                }
            }
        }
    }

    private data class ParticleState(val index: Long, val age: Int, val lifespan: Int, val attributeBits: List<Long>)

    private fun capture(runtimes: List<RecipeRuntime>): List<List<ParticleState>> = runtimes.map { runtime ->
        runtime.particles.map { particle ->
            ParticleState(particle.index, particle.age, particle.lifetime,
                RecipeExpressions.ATTRIBUTES.map { particle.value(it).toRawBits() })
        }
    }

    private fun elapsedMs(start: Long): Double = (System.nanoTime() - start) / 1_000_000.0

    private fun medianAround(times: DoubleArray, tick: Int): Double =
        times.copyOfRange(tick - 15, tick + 16).apply { sort() }[15]
}
