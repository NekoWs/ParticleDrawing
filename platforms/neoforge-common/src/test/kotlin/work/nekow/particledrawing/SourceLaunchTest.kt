package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3
import kotlin.test.*

class SourceLaunchTest {
    private val recipe = ParticleRecipe(ParticleSampling.count(1), rate = 1, maxAlive = 1, lifetime = 10)
    private val anchor = RecipeAnchor(Vec3.ZERO)

    @Test
    fun `执行模式与发射时机独立，只有合法组合可以启动`() {
        for (cadence in SourceLaunch.Cadence.entries) {
            val automatic = SourceLaunch.automatic(cadence)
            assertEquals(ParticleRecipeMode.INSTANCED, automatic.modeFor(recipe))
            automatic.requireLocal()
            for (mode in listOf(ParticleRecipeMode.STANDARD, ParticleRecipeMode.INSTANCED)) {
                val plan = SourceLaunch.using(mode, cadence)
                plan.requireLocal()
                assertEquals(mode, plan.modeFor(recipe))
                ParticleRecipeExecution.validateStart(recipe, anchor, plan.burst, mode)
            }
            val server = SourceLaunch.synced(cadence)
            assertEquals(ParticleRecipeMode.STANDARD, server.modeFor(recipe))
            assertFailsWith<IllegalArgumentException> { server.requireLocal() }
        }
        assertFailsWith<IllegalArgumentException> { SourceLaunch.using(ParticleRecipeMode.GPU) }
        val gpu = SourceLaunch.using(ParticleRecipeMode.GPU, SourceLaunch.Cadence.BURST)
        val eligible = recipe.copy(visual = ParticleVisual().glowing(true).additive(true))
        ParticleRecipeExecution.validateStart(eligible, anchor, gpu.burst, gpu.modeFor(eligible))
        assertFailsWith<IllegalArgumentException> {
            ParticleRecipeExecution.validateStart(eligible.copy(lifetime = -1), anchor, gpu.burst, gpu.modeFor(eligible))
        }
        ParticleRecipeExecution.validateReplacement(recipe.copy(emitUntilTick = 1), anchor)
        assertFailsWith<IllegalArgumentException> { ParticleRecipeExecution.validateReplacement(recipe, anchor) }
    }

    private val plan = ParticleComposition.parse("""{
        draw pointset cloud where (sample.pos.x == 2) render points samples 3;
        draw dot where (false) render points samples 1;
        draw dot render points samples 2;
        draw dot render points samples 3
    }""")
    private fun points(name: String): List<Vec3> {
        assertEquals("cloud", name)
        return List(3) { Vec3(it.toDouble(), 0.0, 0.0) }
    }

    @Test
    fun `先解析点集并过滤空结果，整批预检只计算实际需要的容量`() {
        val events = mutableListOf<String>()
        val batch = SourceBatches<Int>(
            capacity = { events += "cap $it" },
            prepare = { r, p, size ->
                assertTrue(p.burst)
                events += "prepare ${r.seeds.size}/$size"
                return@SourceBatches { events += "start"; r.seeds.size }
            },
            remove = { fail("no running source to remove") },
        )
        assertFails { batch.composition(plan) { error("point set missing") } }
        assertTrue(events.isEmpty())
        assertTrue(batch.composition(plan.copy(dryRun = true), ::points).isEmpty())
        assertEquals(listOf("cap 3", "prepare 1/3", "prepare 2/3", "prepare 3/3"), events)
        events.clear()
        assertTrue(batch.composition(plan.copy(batches = listOf(plan.batches[1])), ::points).isEmpty())
        assertEquals(listOf("cap 0"), events)
        events.clear()
        val block = ParticleEmitterBlock.parse("{ emit burst count 1; life 3 ticks; }")
        assertNull(batch.block(block.copy(dryRun = true)))
        assertEquals(listOf("cap 1", "prepare 1/1"), events)
        assertEquals(1, batch.block(block))
        assertEquals(listOf(1, 2, 3), batch.composition(plan, ::points))
    }

    @Test
    fun `预检失败不启动，提交失败逆序撤销且保留原异常`() {
        val events = mutableListOf<Int>()
        var reject = true
        val batch = SourceBatches<Int>(
            prepare = { r, _, _ ->
                val n = r.seeds.size
                if (reject && n == 3) error("prepare")
                return@SourceBatches {
                    if (n == 3) error("start")
                    events += n
                    n
                }
            },
            remove = { n -> events += -n; if (n == 2) error("second") },
        )
        assertEquals("prepare", assertFails { batch.composition(plan, ::points) }.message)
        assertTrue(events.isEmpty())
        reject = false
        val failure = assertFails { batch.composition(plan, ::points) }
        assertEquals("start", failure.message)
        assertEquals("second", failure.suppressed.single().message)
        assertEquals(listOf(1, 2, -2, -1), events)
    }
}
