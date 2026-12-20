package work.nekow.particledrawing

import java.util.Locale
import work.nekow.particledrawing.animation.recipe.ParticleProbe
import work.nekow.particledrawing.i18n.LocalizedFailure
import work.nekow.particledrawing.i18n.LocalizedText
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeFrame
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.ParticleWorld
import work.nekow.particledrawing.animation.recipe.SyncedRecipe
import work.nekow.particledrawing.animation.script.BuiltinRegistry
import work.nekow.particledrawing.api.*
import kotlin.test.*

class ParticleRecipeRuntimeTest {
    private fun recipe(count: Int = 1, rate: Int = 1) = ParticleRecipe(ParticleSampling.count(count), rate = rate)

    @Test fun `配方切换寄存器布局后新旧成员都能访问新增槽位`() {
        val original = recipe(4, 4).copy(lifetime = 12, maxAlive = 16)
        val changed = original.copy(
            variables = linkedMapOf("first" to 2.0, "second" to 5.0),
            emitterUpdate = linkedMapOf("first" to "first + 1", "second" to "second + 2"),
            birth = mapOf("pos.x" to "second + i"),
            motion = mapOf("pos.x" to "second + i"),
        )
        for (fast in listOf(true, false)) {
            val runtime = RecipeRuntime(original, burst = false, preferFast = fast)
            runtime.tick()
            val first = runtime.particles.first()
            runtime.update(changed)
            runtime.tick()
            assertSame(first, runtime.particles.first())
            assertEquals((0..7).map { 7.0 + it }, runtime.particles.map { it.x })
            runtime.update(original)
            runtime.tick()
            assertEquals(12, runtime.particles.size)
            assertEquals(0.0, runtime.particles.last().x)
            assertEquals(RecipeRuntime(original, false, fast).apply { tick() }.particles.first().regs.size,
                runtime.particles.last().regs.size)
        }
    }

    @Test fun invalidUpdateRejectsParametersAndFormulasBeforeChangingTheLiveRecipe() {
        val original = recipe().copy(motion = mapOf("pos.y" to "age"))
        for (fast in listOf(true, false)) {
            val runtime = RecipeRuntime(original, burst = false, preferFast = fast)
            assertFailsWith<IllegalArgumentException> { runtime.update(original.copy(maxAlive = 0)) }
            assertFailsWith<IllegalArgumentException> {
                runtime.update(original.copy(motion = mapOf("pos.y" to "unknown_variable")))
            }
            assertSame(original, runtime.recipe)
            repeat(2) { runtime.tick() }
            assertEquals(1.0, runtime.particles.first().y)
        }
    }

    @Test fun syncedPositionsSkipInvalidMembersAndRecoverInSubsequentTicks() {
        val spec = recipe(2, 2).copy(
            maxAlive = 2,
            birth = mapOf("pos.x" to "i"),
            motion = mapOf("pos.x" to "i == 0 && age == 1 ? pow(-0.01, 2.2) : i"),
        )
        val source = SyncedRecipe(spec, burst = true, world = ParticleWorld { _, _, _ -> null })
        source.tick(RecipeFrame.IDENTITY)
        assertEquals(listOf(0L, 1L), source.snapshot(includeHistory = true).particles.map { it.id })
        source.tick(RecipeFrame.IDENTITY)
        assertEquals(listOf(1L), source.snapshot(includeHistory = true).particles.map { it.id })
        source.tick(RecipeFrame.IDENTITY)
        val recovered = source.snapshot(includeHistory = true).particles
        assertEquals(listOf(0L, 1L), recovered.map { it.id })
        assertEquals(listOf(0.0, 1.0), recovered.map { it.position.x })

        val invalidBirth = SyncedRecipe(spec.copy(
            birth = mapOf("pos.x" to "i == 0 ? pow(-0.01, 2.2) : i"),
            motion = mapOf("pos.x" to "i"),
        ), burst = true, world = ParticleWorld { _, _, _ -> null })
        invalidBirth.tick(RecipeFrame.IDENTITY)
        assertEquals(listOf(1L), invalidBirth.snapshot(includeHistory = true).particles.map { it.id })
        invalidBirth.tick(RecipeFrame.IDENTITY)
        val bornAgain = invalidBirth.snapshot(includeHistory = true).particles
        assertEquals(listOf(0L, 1L), bornAgain.map { it.id })
        assertEquals(listOf(0.0, 1.0), bornAgain.map { it.position.x })
    }

    @Test fun `点采样按输入顺序重复并校验展开数量`() {
        val first = Vec3.ZERO
        val second = Vec3(1.0, 2.0, 3.0)
        assertEquals(
            listOf(ParticleSeed(first), ParticleSeed(first), ParticleSeed(second), ParticleSeed(second)),
            ParticleSampling.points(listOf(first, second), repeatEach = 2),
        )
        assertEquals(listOf(ParticleSeed(first)), ParticleSampling.points(listOf(first)))
        assertFailsWith<IllegalArgumentException> {
            ParticleSampling.points(listOf(first, second, first), repeatEach = 1_431_655_766)
        }
    }

    @Test fun `发射器变量在出生运动与锚点前每刻统一更新一次`() {
        val spec = recipe(count = 3, rate = 3).copy(
            emitFromTick = 1,
            variables = linkedMapOf("counter" to 0.0, "previous" to 10.0),
            state = mapOf("steps" to 0.0),
            lets = linkedMapOf("increment" to "dt", "next" to "counter + increment", "perParticle" to "i"),
            emitterUpdate = linkedMapOf("counter" to "next", "previous" to "counter"),
            birth = mapOf("pos.x" to "counter", "pos.z" to "previous + perParticle"),
            motion = mapOf("pos.y" to "counter", "steps" to "steps + 1"),
            orbit = "vec3(counter,0,0)",
        )
        assertNotNull(RecipeExpressions(spec).fast)
        for (fast in listOf(true, false)) {
            val runtime = RecipeRuntime(spec, burst = false, preferFast = fast)
            val orbit = DoubleArray(3)
            runtime.tickInFrame(null, orbitOut = orbit)
            assertTrue(runtime.particles.isEmpty())
            runtime.tickInFrame(RecipeFrame.IDENTITY, orbitOut = orbit)
            val first = runtime.particles.toList()
            assertEquals(listOf(2.0, 2.0, 2.0), first.map { it.x })
            assertEquals(listOf(1.0, 2.0, 3.0), first.map { it.z })
            assertEquals(2.0, runtime.frame?.origin?.x)

            runtime.update(spec.copy(rate = 1))
            runtime.tick()
            assertEquals(listOf(3.0, 3.0, 3.0), first.map { it.y })
            assertEquals(listOf(1.0, 1.0, 1.0), first.map { it.value("steps") })
            runtime.update(spec.copy(emitterUpdate = emptyMap()))
            runtime.tick()
            assertEquals(listOf(0.0, 0.0, 0.0), first.map { it.y })
        }
    }

    @Test fun `发射器更新拒绝逐粒子输入和未声明的目标`() {
        val spec = recipe().copy(variables = mapOf("gain" to 1.0), state = mapOf("phase" to 0.0))
        for (name in listOf("phase", "missing")) {
            assertFailsWith<IllegalArgumentException> { spec.copy(emitterUpdate = mapOf(name to "1")).validate() }
        }
        for (formula in listOf("i", "phase", "world.pos.x", "indirect")) {
            assertFailsWith<IllegalArgumentException> {
                spec.copy(lets = mapOf("sampleIndex" to "i", "indirect" to "sampleIndex"),
                    emitterUpdate = mapOf("gain" to formula)).validate()
            }
        }
    }

    @Test fun `解释器跨刻复用固定样本公式并在配方更新后重新求值`() {
        val outputs = linkedMapOf("pos" to "vec3(fixed.x + shared + bias, fixed.y, age)", "scale" to "rolling")
        val spec = recipe(count = 2, rate = 2).copy(
            variables = mapOf("bias" to 0.0),
            lets = linkedMapOf(
                "seeded" to "rand(i)",
                "fixed" to "vec3(i, seeded, 0)",
                "shared" to "t / 50",
                "unseeded" to "rand()",
                "rolling" to "unseeded + 1",
            ),
            birth = outputs,
            motion = outputs,
        )
        val runtime = RecipeRuntime(spec, burst = true, preferFast = false)
        runtime.tick()
        val particles = runtime.particles.toList()
        assertEquals(listOf(0.0, 1.0), particles.map { it.x })
        val seeded = particles.map { it.y }
        val random = particles.map { it.value("scale") }

        runtime.tick()
        assertEquals(listOf(1.0, 2.0), particles.map { it.x })
        assertEquals(seeded, particles.map { it.y })
        assertTrue(particles.zip(random).all { (p, previous) -> p.value("scale") != previous })

        runtime.update(spec.copy(
            variables = mapOf("bias" to 2.0),
            lets = spec.lets + ("fixed" to "vec3(i + 10, seeded, 0)"),
        ))
        runtime.tick()
        assertEquals(listOf(14.0, 15.0), particles.map { it.x })
        assertEquals(seeded, particles.map { it.y })
    }

    @Test fun `表达式可以使用另一配方准备的命名输入`() {
        val source = RecipeExpressions(recipe().copy(birth = mapOf("pos.x" to "i + 1")))
        val target = RecipeExpressions(recipe())
        target.prepare(
            emptyMap(), 4.0, 1.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0,
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, emptyMap(),
        )
        assertEquals(mapOf("pos.x" to 5.0), target.evaluate(source.birth))
    }

    @Test fun `数值内核保持向量与条件表达式逐刻结果一致`() {
        val outputs = linkedMapOf(
            "pos" to "vec3(sampled, phase, -0.0).rotateX(phase).rotateY(-phase).rotateZ(sampled)",
            "color" to "phase > 1 && phase < 3 ? tint : vec3(0.2, 0.3, 0.4)",
        )
        val spec = recipe(count = 3, rate = 3).copy(
            lets = linkedMapOf(
                "sampled" to "rand(i + 13)",
                "block" to "floor(i / 2)",
                "phase" to "t / 50 + block",
                "tint" to "vec3(sampled, 0, 1).lerp(vec3(0, 1, 0), phase / 4)",
            ),
            birth = outputs,
            motion = outputs,
        )
        assertNotNull(RecipeExpressions(spec).numeric)
        val compiled = RecipeRuntime(spec, burst = true)
        val interpreted = RecipeRuntime(spec, burst = true, preferFast = false)
        repeat(5) {
            compiled.tick()
            interpreted.tick()
            assertEquals(interpreted.particles.map { it.regs.toList() }, compiled.particles.map { it.regs.toList() })
        }
    }

    @Test fun `过程网格按刻筛选超过显式样本表的候选点`() {
        val seeds = ParticleSampling.gridSequence(Vec3.ZERO, Vec3(99.0, 0.0, 99.0), 1.0)
        val spec = ParticleRecipe(seeds, rate = 128, lifetime = -1, maxAlive = 8, where = "pos.x == 0 && pos.z % 25 == 0")
        spec.validate()
        val runtime = RecipeRuntime(spec, burst = true)
        runtime.tick()
        assertEquals(128L, runtime.cursor)
        assertEquals(1, runtime.particles.size)
        repeat(78) { runtime.tick() }
        assertFalse(runtime.emitting)
        assertEquals(10_000L, runtime.cursor)
        assertEquals(listOf(0L, 2_500L, 5_000L, 7_500L), runtime.particles.map { it.index })
        assertEquals(Vec3(99.0, 0.0, 99.0), seeds.last().position)
        assertFailsWith<IllegalArgumentException> {
            ParticleSampling.gridSequence(Vec3.ZERO, Vec3(50_000.0, 50_000.0, 50_000.0), 1.0)
        }
    }

    @Test fun `运动覆盖只命中当前粒子并可恢复热更新后的来源公式`() {
        val spec = recipe(count = 2, rate = 2).copy(
            variables = mapOf("gain" to 2.0), state = mapOf("steps" to 0.0),
            motion = mapOf("velocity.x" to "1"), kill = "age >= 4",
        )
        for (fast in listOf(true, false)) {
            val runtime = RecipeRuntime(spec, burst = false, preferFast = fast)
            runtime.tick()
            val (first, second) = runtime.particles
            assertEquals(1, runtime.motionWhere("i == 0", mapOf("pos" to "vec3(pos.x, pos.y + gain, pos.z)", "steps" to "steps + 1")))
            runtime.update(spec.copy(variables = mapOf("gain" to 3.0), motion = mapOf("velocity.x" to "4")))
            runtime.tick()
            assertEquals(Vec3(0.0, 2.0, 0.0), first.position)
            assertEquals(1.0, first.value("steps"))
            assertEquals(4.0, second.x)
            runtime.tick()
            assertEquals(4.0, runtime.particles.first { it.index == 2L }.x)
            assertEquals(1, runtime.motionWhere("i == 0", null))
            runtime.tick()
            assertEquals(Vec3(4.0, 4.0, 0.0), first.position)
            runtime.motionWhere("i == 0", emptyMap())
            runtime.tick()
            assertTrue(runtime.particles.none { it.index == 0L })
        }
    }

    @Test fun `声明冲突指出变量名称和两个来源`() {
        val ex = assertFailsWith<IllegalArgumentException> {
            recipe().copy(variables = mapOf("gain" to 1.0), lets = mapOf("gain" to "2")).validate()
        }
        val text = (ex as LocalizedFailure).text
        assertEquals("particledrawing.error.expression.name_overlap", text.key)
        assertEquals(listOf("gain", "variable", "let"), text.arguments)
        assertContains(text.resolve(Locale.SIMPLIFIED_CHINESE), "gain")
        assertContains(text.resolve(Locale.ENGLISH), "gain")
    }

    @Test fun `探测属性和同名裸变量互不干扰`() {
        val spec = recipe().copy(state = mapOf("probe1" to 1.0),
            birth = mapOf("pos.x" to "probe1 + probe1.distance"))
        val probe = ParticleProbe(4.0)
        assertFailsWith<IllegalArgumentException> { spec.copy(probes = listOf(probe)).validate() }
        for (preferFast in listOf(true, false)) {
            val runtime = RecipeRuntime(spec.copy(probes = listOf(probe, probe)), burst = true, preferFast = preferFast)
            runtime.tick()
            assertEquals(5.0, runtime.particles.single().x, "preferFast=$preferFast")
        }
    }

    @Test fun `公式语法错误包含字段和具体位置`() {
        val ex = assertFailsWith<IllegalArgumentException> {
            recipe().copy(where = "u @ 0").validate()
        }
        val text = (ex as LocalizedFailure).text
        assertEquals("filter", text.arguments.first())
        assertContains(text.resolve(Locale.ENGLISH), "unexpected character '@'")
        assertContains(text.resolve(Locale.ENGLISH), "line 1, col 3")
    }

    @Test fun `按预算出生且每颗有独立年龄和寿命`() {
        val r = RecipeRuntime(recipe(5, 2).copy(lifetime = 3), true)
        r.tick(); assertEquals(listOf(0, 0), r.particles.map { it.age })
        r.tick(); assertEquals(listOf(1, 1, 0, 0), r.particles.map { it.age })
        r.tick(); assertEquals(5, r.particles.size); assertFalse(r.emitting)
        r.tick(); assertEquals(listOf(2, 2, 1), r.particles.map { it.age })
        r.tick(); assertEquals(1, r.particles.size)
        r.tick(); assertTrue(r.finished)
    }

    @Test fun `颜色公式写 RGB 并保留独立透明度`() {
        val recipe = recipe(2, 2).copy(birth = mapOf("color" to "vec3(u,0.25,1-u)", "color.a" to "0.5"))
        val runtime = RecipeRuntime(recipe, true)
        runtime.tick()
        assertEquals(listOf(0.0, 1.0), runtime.particles.map { it.value("color.r") })
        assertEquals(listOf(1.0, 0.0), runtime.particles.map { it.value("color.b") })
        assertTrue(runtime.particles.all { it.value("color.g") == 0.25 && it.value("color.a") == 0.5 })
        assertFailsWith<IllegalArgumentException> { recipe.copy(birth = mapOf("color" to "vec3(2,0,0)")).validate() }
    }

    @Test fun `间隔暂停出生与停止都不冻结现存粒子`() {
        val r = RecipeRuntime(recipe(3).copy(interval = 2, lifetime = 8, birth = mapOf("velocity.x" to "0.1")), false)
        r.tick(); r.tick(); assertEquals(1, r.particles.size)
        r.tick(false); assertEquals(1, r.particles.size)
        r.emitting = false
        r.tick(); assertEquals(0.3, r.particles.single().position.x, 1e-9)
        repeat(8) { r.tick() }; assertTrue(r.finished)
    }

    @Test fun `达到存活上限时保留尚未生成的样本`() {
        val r = RecipeRuntime(recipe(4, 4).copy(lifetime = 2, maxAlive = 2), true)
        r.tick(); assertEquals(2L, r.cursor)
        r.tick(); assertEquals(2L, r.cursor)
        r.tick(); assertEquals(listOf(2L, 3L), r.particles.map { it.index })
        assertFalse(r.emitting)
    }

    @Test fun `空间条件只生成符合要求的网格点`() {
        val points = ParticleSampling.grid(Vec3(-1.0, -1.0, 0.0), Vec3(1.0, 1.0, 0.0), 1.0)
        val r = RecipeRuntime(ParticleRecipe(points, rate = 20, where = "pos.x*pos.x+pos.y*pos.y <= 1"), true)
        r.tick(); assertEquals(5, r.particles.size); assertEquals(9L, r.cursor)
    }

    @Test fun `采样参数与发射器时间和粒子年龄分开`() {
        val r = RecipeRuntime(recipe(3).copy(birth = mapOf("pos.x" to "u", "pos.y" to "t/50"), motion = mapOf("pos.z" to "age")), true)
        repeat(3) { r.tick() }
        assertEquals(listOf(0.0, 0.5, 1.0), r.particles.map { it.position.x })
        assertEquals(listOf(0.0, 1.0, 2.0), r.particles.map { it.position.y })
        assertEquals(listOf(2.0, 1.0, 0.0), r.particles.map { it.position.z })
    }

    @Test fun `运动读取实际位置速度且多个输出使用同一输入快照`() {
        val seed = ParticleSeed(Vec3(1.0, 2.0, 0.0))
        val r = RecipeRuntime(ParticleRecipe(listOf(seed), birth = mapOf("velocity.x" to "0.1"),
            motion = linkedMapOf("pos.x" to "pos.y", "pos.y" to "pos.x", "velocity.x" to "velocity.x*2")), true)
        r.tick(); r.tick()
        assertEquals(Vec3(2.0, 1.0, 0.0), r.particles.single().position)
        assertEquals(0.2, r.particles.single().value("velocity.x"))
    }

    @Test fun `先施力后积分且 kill 会真正移除`() {
        val r = RecipeRuntime(recipe().copy(birth = mapOf("acceleration.x" to "0.1"), kill = "pos.x >= 0.3"), true)
        r.tick(); r.tick(); assertEquals(0.1, r.particles.single().position.x, 1e-9)
        r.tick(); assertEquals(0.3, r.particles.single().position.x, 1e-9)
        r.tick(); assertTrue(r.finished)
    }

    @Test fun `state 在粒子之间隔离并逐刻保留`() {
        val r = RecipeRuntime(recipe(2).copy(state = mapOf("phase" to 0.0), motion = mapOf("phase" to "phase+1", "pos.x" to "phase")), true)
        repeat(3) { r.tick() }
        assertEquals(listOf(2.0, 1.0), r.particles.map { it.value("phase") })
        assertEquals(listOf(1.0, 0.0), r.particles.map { it.position.x })
    }

    @Test fun `let 可以分条推导变量且更新变量不重置粒子`() {
        val spec = recipe().copy(variables = mapOf("speed" to 0.1), lets = linkedMapOf("a1" to "speed*2", "a2" to "a1+speed"), motion = mapOf("velocity.x" to "a2"))
        val r = RecipeRuntime(spec, true)
        r.tick(); r.tick(); assertEquals(0.3, r.particles.single().position.x, 1e-9)
        r.update(spec.copy(variables = mapOf("speed" to 0.2)))
        r.tick(); assertEquals(0.9, r.particles.single().position.x, 1e-9); assertEquals(2, r.particles.single().age)
    }

    @Test fun `条件修改和删除只作用于当前选中的成员`() {
        val r = RecipeRuntime(recipe(5, 5).copy(birth = mapOf("pos.x" to "u*4")), false)
        r.tick()
        assertEquals(2, r.edit("pos.x>2", mapOf("velocity.y" to "0.2"), false))
        assertEquals(2, r.particles.count { it.value("velocity.y") == 0.2 })
        assertEquals(2, r.edit("pos.x<2", emptyMap(), true))
        assertEquals(listOf(2.0, 3.0, 4.0), r.particles.map { it.position.x })
        r.tick(); assertEquals(8, r.particles.size)
        assertEquals(2, r.particles.count { it.value("velocity.y") == 0.2 })
    }

    @Test fun `间隔删除和自然到期都保留存活成员顺序并在末尾补齐`() {
        val runtime = RecipeRuntime(recipe(6, 6).copy(lifetime = 2, maxAlive = 6), burst = false)
        runtime.tick()
        val first = runtime.particles.toList()
        assertEquals(3, runtime.edit("i % 2 == 0", emptyMap(), true))
        assertEquals(listOf(first[0], first[2], first[4]), runtime.removedParticles)
        val survivors = listOf(first[1], first[3], first[5])
        assertEquals(survivors, runtime.particles)
        runtime.tick()
        assertEquals(survivors, runtime.particles.take(3))
        val refill = runtime.particles.drop(3)
        assertEquals(listOf(6L, 7L, 8L), refill.map { it.index })
        runtime.tick()
        assertEquals(survivors, runtime.removedParticles)
        assertEquals(refill, runtime.particles.take(3))
        assertEquals(listOf(9L, 10L, 11L), runtime.particles.drop(3).map { it.index })
    }

    @Test fun `公式可以使用向量和矩阵变换`() {
        val r = RecipeRuntime(recipe().copy(birth = mapOf("pos.x" to "(mat3(vec3(0,1,0),vec3(1,0,0),vec3(0,0,1))*vec3(2,3,4)).x", "pos.y" to "vec3(1,2,3).rotateZ(PI/2).y")), true)
        r.tick()
        assertEquals(3.0, r.particles.single().position.x, 1e-9)
        assertEquals(1.0, r.particles.single().position.y, 1e-9)
    }

    @Test fun `let 可以保留向量和矩阵并一次写 position 与 velocity`() {
        val r = RecipeRuntime(recipe().copy(
            lets = linkedMapOf(
                "dir" to "vec3(1,2,0)",
                "swap" to "mat3(vec3(0,1,0),vec3(1,0,0),vec3(0,0,1))",
            ),
            birth = mapOf("pos" to "swap*dir"),
            motion = mapOf("velocity" to "vec3(0.1,0.2,0.3)"),
        ), true)
        r.tick()
        assertEquals(Vec3(2.0, 1.0, 0.0), r.particles.single().position)
        r.tick()
        assertEquals(Vec3(2.1, 1.2, 0.3), r.particles.single().position)
    }

    @Test fun `where 可以按原始样本坐标筛选而不受出生位移影响`() {
        val grid = ParticleSampling.grid(Vec3(-1.0, 0.0, 0.0), Vec3(1.0, 0.0, 0.0), 1.0)
        val r = RecipeRuntime(ParticleRecipe(grid, rate = 9, birth = mapOf("pos" to "vec3(10,0,0)"),
            where = "seed.pos.x < 0"), true)
        r.tick()
        assertEquals(1, r.particles.size)
        assertEquals(Vec3(10.0, 0.0, 0.0), r.particles.single().position)
    }

    @Test fun `命令公式白名单都是运行时真的有的名字`() {
        val missing = RecipeExpressions.FUNCTIONS.filterNot { it in BuiltinRegistry.names }
        assertTrue(missing.isEmpty(), "命令公式白名单里有运行时没有的函数：$missing")
    }

    @Test fun `向量字段不能和同名标量字段同时写`() {
        assertFailsWith<IllegalArgumentException> {
            recipe().copy(birth = mapOf("pos" to "vec3(1,2,3)", "pos.x" to "1")).validate()
        }
    }

    @Test fun `无限寿命必须显式给出且仍可用条件销毁`() {
        val r = RecipeRuntime(recipe().copy(lifetime = -1, kill = "age >= 100"), true)
        repeat(100) { r.tick() }; assertEquals(99, r.particles.single().age)
        r.tick(); assertTrue(r.finished)
    }

    @Test fun `非法配置与未知符号提前报错`() {
        for (r in listOf(recipe().copy(lifetime = 0), recipe().copy(rate = 0), recipe().copy(maxAlive = 0),
            recipe().copy(birth = mapOf("oops" to "1")), recipe().copy(motion = mapOf("velocity.x" to "missing+1")),
            recipe().copy(variables = mapOf("pos.x" to 2.0)), recipe().copy(variables = mapOf("same" to 1.0), state = mapOf("same" to 0.0)),
            recipe().copy(lets = linkedMapOf("first" to "second+1", "second" to "2")),
            recipe().copy(motion = mapOf("pos.x" to "this.spawn()")))) {
            assertFailsWith<IllegalArgumentException> { r.validate() }
        }
    }

    @Test fun `运行错误不转换为默认粒子`() {
        val r = RecipeRuntime(recipe().copy(birth = mapOf("scale" to "-1")), true)
        assertFailsWith<IllegalArgumentException> { r.tick() }
        assertTrue(r.particles.isEmpty())
    }

    @Test fun `回收上界同时考虑发射间隔和小存活容量`() {
        for (capacity in listOf(1, 2, 5)) for (interval in listOf(1, 7, 30)) for (rate in listOf(1, 8)) {
            val spec = recipe(9, rate).copy(maxAlive = capacity, interval = interval, lifetime = 2)
            val runtime = RecipeRuntime(spec, true)
            val budget = RecipeRuntime.retirementBudget(spec)
            while (!runtime.finished && runtime.ticks <= budget) runtime.tick()
            assertTrue(runtime.finished, "capacity=$capacity interval=$interval rate=$rate 超过了 $budget")
            assertEquals(9L, runtime.cursor)
        }
    }

    @Test fun `发射窗口之前只走时钟不出生`() {
        val r = RecipeRuntime(recipe(2, 2).copy(emitFromTick = 3, lifetime = 1), true)
        repeat(3) { r.tick() }
        assertTrue(r.particles.isEmpty())
        assertEquals(0L, r.cursor)
        r.tick()
        assertEquals(2, r.particles.size)
        assertEquals(2L, r.cursor)
        assertFalse(r.emitting)
    }

    @Test fun `发射窗口结束后停止出生但保留已出生粒子`() {
        val r = RecipeRuntime(recipe(1).copy(lifetime = 3, emitUntilTick = 2), false)
        repeat(3) { r.tick() }
        assertEquals(2, r.particles.size)
        assertFalse(r.emitting)
        assertFalse(r.finished)
        repeat(3) { r.tick() }
        assertTrue(r.finished)
    }

    @Test fun `发射窗口起始刻也让逐步绘制整体后移`() {
        val r = RecipeRuntime(recipe(5, 1).copy(emitFromTick = 4, lifetime = -1), true)
        repeat(4) { r.tick() }
        assertEquals(0, r.particles.size)
        repeat(5) { r.tick() }
        assertEquals(5, r.particles.size)
        assertFalse(r.emitting)
    }

    @Test fun `发射窗口参数非法时报错`() {
        for (spec in listOf(
            recipe().copy(emitFromTick = -1),
            recipe().copy(emitUntilTick = 0),
            recipe().copy(emitFromTick = 5, emitUntilTick = 5),
            recipe().copy(emitUntilTick = ParticleRecipe.MAX_EMIT_TICK + 1),
        )) {
            assertFailsWith<IllegalArgumentException> { spec.validate() }
        }
    }

    @Test fun `回收上界计入发射窗口起点`() {
        val spec = recipe(2, 2).copy(emitFromTick = 5, lifetime = 2)
        val runtime = RecipeRuntime(spec, true)
        val budget = RecipeRuntime.retirementBudget(spec)
        while (!runtime.finished && runtime.ticks <= budget) runtime.tick()
        assertTrue(runtime.finished, "window budget $budget 太短")
    }

    @Test fun `初始位置保存出生公式的结果而非原点占位样本`() {
        val runtime = RecipeRuntime(recipe(2, 2).copy(birth = mapOf("pos.x" to "2+u", "pos.z" to "1"),
            motion = mapOf("pos.x" to "initial.pos.x*cos(PI/2)-initial.pos.z*sin(PI/2)", "pos.z" to "initial.pos.x*sin(PI/2)+initial.pos.z*cos(PI/2)")), true)
        runtime.tick(); runtime.tick()
        runtime.particles.forEach { assertEquals(-1.0, it.position.x, 1e-9) }
        assertEquals(2.0, runtime.particles[0].position.z, 1e-9)
        assertEquals(3.0, runtime.particles[1].position.z, 1e-9)
        runtime.tick()
        assertEquals(2.0, runtime.particles[0].position.z, 1e-9)
    }

    @Test fun `锚点偏移按发射器运行毫秒求值`() {
        val r = RecipeRuntime(recipe(1).copy(orbit = "vec3(t*0.001, 2, -1)"), true)
        val out = DoubleArray(3)
        assertTrue(r.orbitOffset(out, 0f))
        assertEquals(0.0, out[0], 1e-9)
        assertEquals(2.0, out[1], 1e-9)
        assertEquals(-1.0, out[2], 1e-9)
        r.tick(); r.tick()
        assertTrue(r.orbitOffset(out, 0f))
        assertEquals(0.1, out[0], 1e-9)
    }

    @Test fun `没有锚点偏移公式时不偏移`() {
        val r = RecipeRuntime(recipe(1), true)
        assertFalse(r.orbitOffset(DoubleArray(3), 0f))
    }

    @Test fun `锚点偏移不能引用样本级变量`() {
        val ex = assertFailsWith<IllegalArgumentException> {
            RecipeRuntime(recipe(1).copy(orbit = "vec3(u, 0, 0)"), true)
        }
        val text = (ex as LocalizedFailure).text
        assertEquals("orbit", text.arguments.first())
        val reason = text.arguments[1] as LocalizedText
        assertEquals("particledrawing.error.expression.unknown_variable", reason.key)
        assertEquals(listOf("u"), reason.arguments)
    }

    @Test fun `锚点偏移存在时引用样本变量的 let 仍走逐粒子路径`() {
        val r = RecipeRuntime(recipe(3).copy(
            lets = mapOf("ang" to "u*6.2832"),
            birth = mapOf("pos.x" to "cos(ang)*3"),
            orbit = "vec3(t*0.001, 0, 0)"), true)
        val out = DoubleArray(3)
        assertTrue(r.orbitOffset(out, 0f))
        repeat(3) { r.tick() }
        assertEquals(3, r.particles.size)
        val expected = listOf(3.0, -3.0, 3.0)
        r.particles.forEachIndexed { i, p -> assertEquals(expected[i], p.position.x, 1e-6) }
    }

    @Test fun `fbm 省略倍频时按默认层数求值`() {
        val r = RecipeRuntime(recipe(2).copy(birth = mapOf("pos.x" to "fbm(u, 0.5, 0.5)", "pos.y" to "fbm(u, 0.5, 0.5, 2)")), true)
        repeat(2) { r.tick() }
        assertEquals(2, r.particles.size)
        r.particles.forEach {
            assertTrue(it.position.x.isFinite())
            assertTrue(it.position.y.isFinite())
        }
    }

    @Test fun `爆发样本不超过 rate 时同刻出生`() {
        val r = RecipeRuntime(recipe(1001, 1024).copy(lifetime = 10), burst = true)
        r.tick()
        assertEquals(1001, r.particles.size)
        r.particles.forEach { assertEquals(0, it.age) }
    }

    @Test fun `爆发样本超过 rate 时按 rate 分刻出生`() {
        // 逐刻公式（例如按 age 的慢摆动）会在多批之间看到年龄差；示例里的爆发段因此把样本压在 rate 内。
        val r = RecipeRuntime(recipe(1500, 1024).copy(lifetime = 10), burst = true)
        r.tick()
        assertEquals(1024, r.particles.size)
        r.tick()
        assertEquals(1500, r.particles.size)
        assertEquals(0, r.particles.minOf { it.age })
        assertEquals(1, r.particles.maxOf { it.age })
    }
}
