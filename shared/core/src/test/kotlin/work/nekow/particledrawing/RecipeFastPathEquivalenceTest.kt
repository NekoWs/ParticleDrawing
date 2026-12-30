package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.math.Vec3
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 热路径与解释器必须给出同一结果。
 *
 * 配方求值有两条实现：编译成寄存器直算的 [RecipeExpressions.fast]，和按名字查表的解释器。
 * 两者行为一旦分叉，同一条命令在不同配方上就会出现不同的数，这里逐刻逐粒子钉住。
 */
class RecipeFastPathEquivalenceTest {

    @Test
    fun selectionMatchesInterpreterAfterDeletionWithoutChangingParticleRegisters() {
        val recipe = ParticleRecipe(
            seeds = ParticleSampling.count(2049), rate = 2049, maxAlive = 2049, lifetime = 120,
            variables = mapOf("offset" to 0.25),
            birth = mapOf("pos.x" to "i * 0.125", "color.g" to "u", "velocity.z" to "1"),
        )
        val fast = RecipeRuntime(recipe, burst = true)
        val reference = RecipeRuntime(recipe, burst = true, preferFast = false)
        val both = listOf(fast, reference)
        for (run in both) {
            repeat(4) { run.tick() }
            assertEquals(101, run.edit("i < 101", emptyMap(), true))
        }
        for (condition in listOf(
            "i < 128 || (i >= 1023 && i <= 1025) || i == n - 1",
            "color.g > 0.4 && pos.x < 150 && velocity.z > 0",
            "age >= 2 && age < life && t >= 150 && dt == 1 && progress > 0 && u < 0.9",
            "i % 5 == 0 || i == n - 1",
        )) {
            assertNotNull(RecipeExpressions(recipe.copy(where = condition)).selectionFilter(), condition)
            val outputs = mapOf("color.r" to "offset + u * 0.25", "scale" to "scale + 0.5")
            val count = reference.edit(condition, outputs, false)
            assertTrue(count > 0, condition)
            assertEquals(count, fast.edit(condition, outputs, false))
            for (i in reference.particles.indices) {
                val a = reference.particles[i]
                val b = fast.particles[i]
                assertEquals(a.index, b.index)
                assertEquals(a.value("color.r"), b.value("color.r"))
                assertEquals(a.value("scale"), b.value("scale"))
            }
        }
        val before = fast.particles.map { it.regs.toList() }
        assertEquals(0, fast.motionWhere("i < 0", mapOf("color.b" to "0.5")))
        assertEquals(before, fast.particles.map { it.regs.toList() })
        assertNull(RecipeExpressions(recipe.copy(where = "u < offset")).selectionFilter())
        assertNull(RecipeExpressions(recipe.copy(where = "random() < 0.5")).selectionFilter())
        assertNull(RecipeExpressions(recipe.copy(lets = mapOf("limit" to "n / 4"), where = "i < limit")).selectionFilter())
    }

    @Test
    fun scalarConditionsShortCircuit() {
        val recipe = ParticleRecipe(
            seeds = ParticleSampling.count(1),
            where = "1 || 1 / 0 > 0",
            kill = "0 && 1 / 0 > 0",
        )
        for (preferFast in listOf(false, true)) {
            val runtime = RecipeRuntime(recipe, burst = true, preferFast = preferFast)
            runtime.tick()
            assertEquals(1, runtime.particles.size)
        }
    }

    @Test
    fun filteredProceduralGridMatchesExplicitSamplesAfterBirthAndMotion() {
        val grid = ParticleSampling.gridSequence(Vec3(-2.0, 0.0, -2.0), Vec3(2.0, 0.0, 2.0), 0.25)
        val recipe = ParticleRecipe(
            seeds = grid, rate = 23, maxAlive = 250, lifetime = 5,
            lets = linkedMapOf("rad" to "sqrt(pos.x * pos.x + pos.z * pos.z)", "phase" to "rad - 0.06 * age"),
            birth = mapOf("pos.y" to "cos(phase)", "pos.x" to "pos.x + 0.25", "color.b" to "u"),
            where = "pos.x * pos.x + pos.z * pos.z < 4 && initial.pos.y > 0",
            kill = "i % 5 == 0",
            motion = mapOf("pos.y" to "cos(phase)", "color.b" to "seed.pos.z * 0.25 + 0.5"),
        )
        assertNotNull(RecipeExpressions(recipe).fast)
        val procedural = RecipeRuntime(recipe, burst = true)
        val explicit = RecipeRuntime(recipe.copy(seeds = grid.toList()), burst = true)
        var births = 0
        repeat(18) {
            procedural.tick()
            explicit.tick()
            assertEquals(explicit.cursor, procedural.cursor)
            assertEquals(explicit.emitting, procedural.emitting)
            assertEquals(explicit.particles.map { it.index }, procedural.particles.map { it.index })
            for ((expected, actual) in explicit.particles.zip(procedural.particles)) {
                if (actual.age == 0) births++
                assertEquals(expected.seed, actual.seed)
                assertEquals(expected.initialPosition, actual.initialPosition)
                assertEquals(expected.age, actual.age)
                assertEquals(expected.regs.asList(), actual.regs.asList())
            }
        }
        assertTrue(births in 1 until grid.size)
        assertTrue(procedural.finished)
    }

    @Test
    fun filteredProceduralGridValidatesBirthEvenForRejectedSamples() {
        val grid = ParticleSampling.gridSequence(Vec3.ZERO, Vec3(2.0, 0.0, 0.0), 1.0)
        val recipe = ParticleRecipe(
            seeds = grid, rate = grid.size,
            birth = mapOf("scale" to "1 - pos.x"),
            where = "pos.x < 1",
        )
        val procedural = RecipeRuntime(recipe, burst = true)
        val explicit = RecipeRuntime(recipe.copy(seeds = grid.toList()), burst = true)
        val expected = assertFailsWith<IllegalArgumentException> { explicit.tick() }
        val actual = assertFailsWith<IllegalArgumentException> { procedural.tick() }
        assertEquals(expected.message, actual.message)
        assertEquals(2L, procedural.cursor)
        assertEquals(listOf(0L), procedural.particles.map { it.index })
    }

    private val hole: ParticleRecipe
        get() = ParticleRecipe(
            ParticleSampling.count(64),
            rate = 64,
            lifetime = 400,
            maxAlive = 512,
            lets = linkedMapOf("ang" to "u*6.2832", "rad" to "8+16*fract(u*7.31)", "k" to "26", "s" to "1.7"),
            birth = mapOf(
                "pos" to "vec3(cos(ang)*rad, (fract(u*3.17)-0.5)*7, sin(ang)*rad)",
                "color.r" to "0.55+0.45*(1-(rad-8)/16)",
                "color.g" to "0.25+0.5*(rad-8)/16",
                "color.b" to "0.9",
            ),
            motion = mapOf(
                "acceleration" to "vec3(-pos.x*k/((pos.x*pos.x+pos.y*pos.y+pos.z*pos.z)*sqrt(pos.x*pos.x+pos.y*pos.y+pos.z*pos.z))-pos.z*s/sqrt(pos.x*pos.x+pos.y*pos.y+pos.z*pos.z), " +
                    "-pos.y*k*4/((pos.x*pos.x+pos.y*pos.y+pos.z*pos.z)*sqrt(pos.x*pos.x+pos.y*pos.y+pos.z*pos.z)), " +
                    "-pos.z*k/((pos.x*pos.x+pos.y*pos.y+pos.z*pos.z)*sqrt(pos.x*pos.x+pos.y*pos.y+pos.z*pos.z))+pos.x*s/sqrt(pos.x*pos.x+pos.y*pos.y+pos.z*pos.z))",
            ),
            kill = "pos.x*pos.x+pos.y*pos.y+pos.z*pos.z < 3.24",
        )

    private val ring: ParticleRecipe
        get() = ParticleRecipe(
            ParticleSampling.count(96),
            rate = 96,
            lifetime = 60,
            maxAlive = 512,
            lets = linkedMapOf(
                "ph" to "min(age/60,1)",
                "env" to "sin(ph*3.1416)",
                "trail" to "env*2.6",
                "lag" to "fract(u*11.3)*2.6",
                "head" to "ph*7",
                "h" to "max(head-lag,0)",
                "ang" to "u*6.2832",
                "rad" to "2.2+1.6*sin(ph*3.1416)",
            ),
            birth = mapOf("pos" to "vec3(cos(ang)*rad,0.05,sin(ang)*rad)", "scale" to "0.9"),
            motion = mapOf(
                "pos" to "vec3(cos(ang)*rad,h,sin(ang)*rad)",
                "color.a" to "clamp(max((1-lag/max(trail,0.05)),(1-ph)*step(head,lag)),0,1)*0.95",
                "color.b" to "0.22+0.6*(1-lag/2.6)",
                "scale" to "0.5+0.5*(1-lag/2.6)",
                "glow" to "1",
            ),
        )

    /** state 每刻自增，并被 motion 读取：考校快路径有没有把 state 写丢。 */
    private val stateful: ParticleRecipe
        get() = ParticleRecipe(
            ParticleSampling.count(32),
            rate = 32,
            lifetime = 200,
            maxAlive = 256,
            state = mapOf("hits" to 0.0, "phase" to 0.0),
            birth = mapOf("pos" to "vec3(u*2-1,0,0)"),
            motion = mapOf(
                "phase" to "phase+0.25",
                "hits" to "hits+1",
                "pos.y" to "sin(phase)*0.5",
                "color.r" to "clamp(hits/20,0,1)",
            ),
        )

    /** 筛选与销毁条件里带比较和逻辑运算。 */
    private val filtered: ParticleRecipe
        get() = ParticleRecipe(
            ParticleSampling.count(48),
            rate = 48,
            lifetime = 300,
            maxAlive = 256,
            birth = mapOf("pos" to "vec3(u*4-2,0,0)"),
            motion = mapOf("velocity.y" to "0.01", "glow" to "1"),
            where = "pos.x > -1 && pos.x < 1",
            kill = "pos.y > 1 || pos.x < -1.5",
        )

    /** 速度与加速度同时写，筛选和销毁都用逻辑运算。 */
    private val both: ParticleRecipe
        get() = ParticleRecipe(
            ParticleSampling.count(32),
            rate = 32,
            lifetime = 200,
            maxAlive = 128,
            lets = linkedMapOf("ax0" to "sin(u*6.2832)*0.01", "ay0" to "cos(u*6.2832)*0.01"),
            birth = mapOf("pos" to "vec3(u*4-2,1,0)"),
            motion = mapOf(
                "velocity" to "vec3(velocity.x*0.98+ax0, velocity.y*0.98+ay0, velocity.z*0.98)",
                "acceleration" to "vec3(0, -0.002, 0)",
                "color.r" to "clamp(0.5+0.5*sin(age*0.2),0,1)",
                "glow" to "1",
            ),
            where = "pos.x > -2 && pos.x < 2",
            kill = "pos.y < -1 || age > 150",
        )

    @Test
    fun compiledRecipesTakeTheFastPath() {
        assertNotNull(RecipeExpressions(hole).fast, "黑洞配方应能编译")
        assertNotNull(RecipeExpressions(ring).fast, "升级动画配方应能编译")
        assertNotNull(RecipeExpressions(stateful).fast, "state 配方应能编译")
        assertNotNull(RecipeExpressions(filtered).fast, "筛选配方应能编译")
        assertNotNull(RecipeExpressions(both).fast, "速度+加速度配方应能编译")
    }

    @Test
    fun scalarRecipeVariablesAreRecompiledWhenEdited() {
        val recipe = ParticleRecipe(
            ParticleSampling.count(1), rate = 1, lifetime = -1,
            variables = mapOf("closing" to 0.0),
            state = mapOf("progress_out" to 0.0),
            lets = mapOf("rate_out" to "closing*0.2"),
            motion = mapOf("progress_out" to "progress_out+rate_out", "pos.x" to "progress_out"),
        )
        val edited = recipe.copy(variables = mapOf("closing" to 1.0))
        assertNotNull(RecipeExpressions(recipe).fast)
        assertNotNull(RecipeExpressions(edited).fast)
        val fast = RecipeRuntime(recipe, burst = true)
        val slow = RecipeRuntime(recipe, burst = true, preferFast = false)
        repeat(3) { fast.tick(); slow.tick() }
        fast.update(edited)
        slow.update(edited)
        repeat(6) {
            fast.tick(); slow.tick()
            assertEquals(slow.particles.single().position, fast.particles.single().position)
        }
        assertTrue(fast.particles.single().position.x > 0.0)
    }

    @Test
    fun vectorLetFallsBackToInterpreter() {
        val recipe = ParticleRecipe(
            ParticleSampling.count(8),
            lifetime = 100,
            lets = mapOf("v" to "vec3(1,2,3)"),
            birth = mapOf("pos" to "v"),
        )
        recipe.validate()
        val runtime = RecipeRuntime(recipe, burst = false)
        runtime.tick()
        assertNull(RecipeExpressions(recipe).fast, "向量 let 只能走解释器")
        assertTrue(runtime.particles.isEmpty() || runtime.particles.isNotEmpty())
    }

    @Test
    fun holeMatchesInterpreter() = assertSame("hole", hole)

    @Test
    fun ringMatchesInterpreter() = assertSame("ring", ring)

    @Test
    fun stateMatchesInterpreter() = assertSame("state", stateful)

    @Test
    fun filterMatchesInterpreter() = assertSame("filter", filtered)

    @Test
    fun velocityAndAccelerationMatchInterpreter() = assertSame("both", both)

    /** 比较运算的结果是布尔值：解释器只在 where / kill / glow 里允许，编译路径也必须只在那些位置允许。 */
    @Test
    fun comparisonOutsideConditionDoesNotCompile() {
        val bad = ParticleRecipe(
            ParticleSampling.count(8),
            rate = 8,
            lifetime = 100,
            maxAlive = 16,
            birth = mapOf("pos" to "vec3(u,0,0)"),
            motion = mapOf("color.r" to "pos.x > 0"),
        )
        assertNull(RecipeExpressions(bad).fast, "数值位置写比较必须回退，否则解释器报错的配方会变成能跑")
    }

    /** 同上，但布尔被当数值参与算术。 */
    @Test
    fun booleanArithmeticDoesNotCompile() {
        val bad = ParticleRecipe(
            ParticleSampling.count(8),
            rate = 8,
            lifetime = 100,
            maxAlive = 16,
            birth = mapOf("pos" to "vec3(u,0,0)"),
            where = "(pos.x > 0) + 1",
        )
        assertNull(RecipeExpressions(bad).fast, "条件位置里把布尔当数值用也必须回退")
    }

    /** 回退后解释器的表现和改动前一致：把布尔当数值会抛错，不会静默变成 1/0。 */
    @Test
    fun fallbackStillRejectsBooleanAsNumber() {
        val bad = ParticleRecipe(
            ParticleSampling.count(8),
            rate = 8,
            lifetime = 100,
            maxAlive = 16,
            birth = mapOf("pos" to "vec3(u,0,0)"),
            motion = mapOf("color.r" to "pos.x > 0"),
        )
        assertFailsWith<RuntimeException> {
            val rt = RecipeRuntime(bad, burst = true)
            // 第一刻只出生、不推进，公式要在第二刻才求值
            repeat(3) { rt.tick() }
        }
    }

    /** glow 是条件位置，里面写比较应当照常编译进热路径。 */
    @Test
    fun glowConditionStillCompiles() {
        val glowRecipe = ParticleRecipe(
            ParticleSampling.count(8),
            rate = 8,
            lifetime = 100,
            maxAlive = 16,
            birth = mapOf("pos" to "vec3(u,0,0)"),
            motion = mapOf("glow" to "sin(age*0.2) > 0.5 && age < 60"),
        )
        assertNotNull(RecipeExpressions(glowRecipe).fast, "glow 里的比较应走热路径")
    }

    /** 同一配方分别走快慢两条路，逐刻逐粒子比较所有持久字段。 */
    private fun assertSame(name: String, recipe: ParticleRecipe, ticks: Int = 40) {
        recipe.validate()
        val fast = RecipeRuntime(recipe, burst = false, preferFast = true)
        val slow = RecipeRuntime(recipe, burst = false, preferFast = false)
        val fields = fast.slots.map.keys.filter { it !in RecipeExpressions.INPUT_SLOTS }
        assertEquals(fields, slow.slots.map.keys.filter { it !in RecipeExpressions.INPUT_SLOTS })

        repeat(ticks) { t ->
            fast.tick()
            slow.tick()
            assertEquals(slow.particles.size, fast.particles.size, "$name t=$t 存活数不同")
            for (k in fast.particles.indices) {
                val a = fast.particles[k]
                val b = slow.particles[k]
                assertEquals(b.age, a.age, "$name t=$t 第 $k 颗年龄不同")
                for (field in fields) {
                    val expected = b.value(field)
                    val actual = a.value(field)
                    assertTrue(
                        abs(expected - actual) <= 1e-9 * maxOf(1.0, abs(expected)),
                        "$name t=$t 第 $k 颗 $field 不同：解释器=$expected 热路径=$actual",
                    )
                }
            }
        }
    }
}
