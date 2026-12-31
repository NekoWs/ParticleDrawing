package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.*
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.math.Vec3
import kotlin.math.abs
import kotlin.test.*

class RecipeGridSelectionTest {
    private val seeds = ParticleSampling.gridSequence(Vec3.ZERO, Vec3(128.0, 130.0, 0.0), 1.0)
    private val spec = ParticleRecipe(seeds, rate = seeds.size, maxAlive = seeds.size, lifetime = -1, emitUntilTick = 1)

    private fun start(recipe: ParticleRecipe = spec) = RecipeRuntime(recipe, burst = false).apply {
        tick()
        enableRanges(object : RecipeMotionWorkers.Output {
            override val supportsGridMotion get() = true
            override fun write(runtime: RecipeRuntime, lane: Int, from: Int, until: Int) {}
        })
        if (RecipeMotionWorkers.lanes > 1) assertNotNull(gridMotion)
    }

    // 单线程环境不自动启用网格，首帧仍可直接验证候选集。
    private fun grid(r: RecipeRuntime) = r.gridMotion ?: assertNotNull(
        RecipeGridMotion.bind(r.recipe, assertNotNull(RecipeExpressions(r.recipe).fast), r.instanceParticles)
    )

    private fun selector(r: RecipeRuntime, where: String) = RecipeExpressions(r.recipe.copy(where = where), preferFast = false)

    private fun candidates(r: RecipeRuntime, where: String) =
        assertNotNull(selector(r, where).selectionFilter()).gridCandidates(grid(r))

    @Test fun showcaseKeepsTheCenterAndRingInBirthOrder() {
        val wall = ParticleSampling.gridSequence(Vec3(-10.0, -6.0, 0.0), Vec3(9.95, 6.45, 0.0), 0.05)
        val r = start(spec.copy(seeds = wall, rate = wall.size, maxAlive = wall.size))
        // local-examples/pd-showcase-133ff7/fn_mark0.mcfunction
        val where = "(abs(((pos.x-(5))*(pos.x-(5))+(pos.y-(1.3))*(pos.y-(1.3)))-5.0)-0.37)*(((pos.x-(5))*(pos.x-(5))+(pos.y-(1.3))*(pos.y-(1.3)))-0.07)<0"
        val expected = ArrayList<Long>()
        var center = 0
        for (i in wall.indices) {
            val p = wall[i].position
            val dx = p.x - 5
            val dy = p.y - 1.3
            val q = dx * dx + dy * dy
            if (q < 0.07) center++
            if (q < 0.07 || abs(q - 5) < 0.37) expected.add(i.toLong())
        }
        assertEquals(89, center)
        assertEquals(948, expected.size - center)
        val mask = assertNotNull(candidates(r, where))
        assertTrue(mask.cardinality() < wall.size / 10)
        assertTrue(expected.all { mask[it.toInt()] })
        assertContentEquals(expected.toLongArray(), r.regionIndices(where))
        assertEquals(expected.size, r.edit(where, mapOf("scale" to "2"), false))
        assertContentEquals(expected.toLongArray(), r.regionIndices("scale == 2"))
    }

    @Test fun foldedRowsMovedRepresentativesAndPartialTiles() {
        val r = start(spec.copy(motion = mapOf("pos.z" to "(seed.pos.y - 67) * (seed.pos.y - 67)")))
        r.tick()
        val last = seeds.lastIndex.toLong()
        val removed = 67 * 129 + 42
        assertEquals(2, r.edit("i == 0 || i == n - 1", mapOf("pos.x" to "41", "pos.z" to "0"), false))
        assertEquals(1, r.edit("i == $removed", mapOf("pos.x" to "-1"), false))
        val expected = buildList {
            add(0L)
            for (row in 66..68) for (col in 40..44) {
                val i = row * 129 + col
                if (i != removed) add(i.toLong())
            }
            add(last)
        }.toLongArray()
        val where = "pos.x >= 40 && pos.x < 45 && pos.z <= 1"
        if (r.gridMotion != null) assertTrue(assertNotNull(candidates(r, where)).cardinality() < seeds.size / 10)
        assertContentEquals(expected, r.regionIndices(where))
        val commit = r.prepareEdit(where, mapOf("scale" to "2 + pos.z"), false)
        assertTrue(r.regionIndices("scale > 1").isEmpty())
        assertEquals(expected.size, commit())
        assertContentEquals(expected, r.regionIndices("scale > 1"))
        if (RecipeMotionWorkers.lanes > 1) assertEquals(3, r.gridMotion?.independentCount)
    }

    @Test fun squareBoundariesSignedZerosAndSubnormals() {
        val r = start()
        val q = "(pos.x - 8)^2 + pow(pos.y - 8, 2)"
        val center = 8L * 129 + 8
        val disk = longArrayOf(center - 129, center - 1, center, center + 1, center + 129)
        assertTrue(assertNotNull(candidates(r, "$q <= 1")).cardinality() < seeds.size / 10)
        assertContentEquals(longArrayOf(center), r.regionIndices("$q <= 0.9999999999999999"))
        assertContentEquals(disk, r.regionIndices("$q <= 1"))
        assertContentEquals(disk, r.regionIndices("$q < 1.0000000000000002"))
        for ((i, x) in listOf("-0.0", "-4.9e-324", "4.9e-324").withIndex()) {
            assertEquals(1, r.edit("i == $i", mapOf("pos.x" to x), false))
        }
        assertContentEquals(longArrayOf(0, 1), r.regionIndices("pos.y == 0 && pos.x <= -0.0"))
        assertContentEquals(longArrayOf(1, 2), r.regionIndices("pos.y == 0 && abs(pos.x) == 4.9e-324"))
        assertContentEquals(longArrayOf(1, 2, center), r.regionIndices("(pos.y == 0 && abs(pos.x) == 4.9e-324) || $q == 0"))
    }

    @Test fun unsupportedOperationsKeepShortCircuitErrorsAndIndexRanges() {
        val r = start()
        val bad = "1 / (pos.x - 8) > 0"
        for (where in listOf("$bad && pos.y < 0", "pos.x * 1e308 < 0", "rand(pos.x) < 0.5", "i == n - 1")) {
            assertNull(candidates(r, where), where)
        }
        assertNull(selector(r, "pos.x < 0 || random() < 0.5").selectionFilter())
        assertFailsWith<ScriptException> { r.regionIndices("$bad && pos.y < 0") }
        assertTrue(r.regionIndices("pos.y < 0 && $bad").isEmpty())
        assertEquals(seeds.lastIndex..seeds.lastIndex, selector(r, "i == n - 1").selectionRange(seeds.size))
        assertContentEquals(longArrayOf(seeds.lastIndex.toLong()), r.regionIndices("i == n - 1"))
    }
}
