package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.animation.recipe.ParticleWorld
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.animation.recipe.RecipeFrame
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleRecipeMode
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.math.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class ParticleScalingTest {
    private val origin = RecipeFrame.IDENTITY
    private val seeds = ParticleSampling.count(5)
    private val look = ParticleVisual().apply {
        glowing = true
        additive = true
        lightLevel = 0
    }

    @Test fun `从暂停恢复保留粒子和时钟且不会扫掠暂停时锚点的位移`() {
        val sweeps = arrayListOf<Pair<Vec3, Vec3>>()
        val world = ParticleWorld { _, from, target ->
            sweeps += from to target
            null
        }
        val source = RecipeRuntime(ParticleRecipe(seeds, rate = 1, interval = 100, follow = true,
            collision = RecipeCollision.SOLID, birth = mapOf("velocity.x" to "0.5")), burst = false, world = world)
        source.tickInFrame(origin)
        source.tickInFrame(origin)
        val particle = source.particles.single()
        source.resumeSimulation()
        assertSame(particle, source.particles.single())
        assertEquals(2L, source.ticks)
        assertEquals(1, particle.age)
        assertEquals(1L, source.cursor)

        source.tickInFrame(RecipeFrame(Vec3(100.0, 0.0, 0.0)))
        assertEquals(Vec3(100.5, 0.0, 0.0) to Vec3(101.0, 0.0, 0.0), sweeps.last())
        assertEquals(2, particle.age)
    }

    @Test fun `恢复等距发射不补算暂停时经过的里程`() {
        val source = RecipeRuntime(ParticleRecipe(seeds, rate = 1, spacing = 1.0), burst = false)
        source.tickInFrame(origin)
        source.tickInFrame(RecipeFrame(Vec3(0.5, 0.0, 0.0)))
        source.resumeSimulation()
        source.tickInFrame(RecipeFrame(Vec3(100.0, 0.0, 0.0)))
        source.tickInFrame(RecipeFrame(Vec3(100.5, 0.0, 0.0)))
        assertEquals(0L, source.cursor)
        source.tickInFrame(RecipeFrame(Vec3(101.0, 0.0, 0.0)))
        assertEquals(1L, source.cursor)
    }

    @Test fun `GPU 弹道初值沿用出生公式和发射间隔并与离散积分一致`() {
        val recipe = ParticleRecipe(seeds, rate = 2, interval = 3, lifetime = 15, visual = look,
            birth = mapOf("pos.x" to "i", "velocity.x" to "u*0.4", "velocity.y" to "0.5 + t/500", "acceleration.z" to "-0.04"),
            motion = mapOf("acceleration.y" to "-0.08"), where = "i != 1")
        val anchor = RecipeAnchor(Vec3(80.0, 1.0, -20.0))
        val shots = ParticleRecipeExecution.bake(recipe, anchor)
        assertEquals(listOf(0L, 3L, 3L, 6L), shots.map { it.birthTick })
        val cpu = RecipeRuntime(recipe, burst = true)
        for (tick in 0L..22L) {
            cpu.tickInFrame(RecipeFrame(anchor.position))
            val visible = shots.filter { tick - it.birthTick in 0 until recipe.lifetime }
            assertEquals(visible.size, cpu.particles.size)
            for ((shot, particle) in visible.zip(cpu.particles)) {
                val expected = shot.positionAt(tick)
                assertEquals(expected.x, particle.x, 1e-10)
                assertEquals(expected.y, particle.y, 1e-10)
                assertEquals(expected.z, particle.z, 1e-10)
            }
        }
    }

    @Test
    fun ballisticInvalidStateKeepsItsFiniteBirthAndNeighboringShots() {
        val recipe = ParticleRecipe(ParticleSampling.count(3), rate = 3, lifetime = 15, visual = look,
            birth = mapOf(
                "pos.x" to "i == 0 ? pow(-0.01, 2.2) : i",
                "velocity.x" to "i == 1 ? sqrt(-1) : 0",
                "scale" to "exp(1000)",
            ))
        val shots = ParticleRecipeExecution.bake(recipe, RecipeAnchor(Vec3.ZERO))
        assertEquals(listOf(1.0, 2.0), shots.map { it.position.x })
        assertEquals(listOf(true, false), shots.map { it.birthOnly })
        assertEquals(listOf(Vec3.ZERO, Vec3.ZERO), shots.map { it.velocity })
        assertEquals(listOf(Float.MAX_VALUE, Float.MAX_VALUE), shots.map { it.scale })
    }

    @Test
    fun instancedStrandsAcceptEditableFullBrightBursts() {
        val anchor = RecipeAnchor(Vec3.ZERO)
        val ribbon = ParticleRecipe(ParticleSampling.count(8), strandSamples = 4, visual = look,
            lifetime = -1, motion = mapOf("pos.x" to "u+sin(t/1000)"))
        ParticleRecipeExecution.validate(ribbon, anchor, true, ParticleRecipeMode.INSTANCED)
        ParticleRecipeExecution.validate(ribbon, anchor, true, ParticleRecipeMode.STANDARD)
        assertFailsWith<IllegalArgumentException> {
            ParticleRecipeExecution.validate(ribbon, anchor, false, ParticleRecipeMode.INSTANCED)
        }
        assertFailsWith<IllegalArgumentException> {
            ParticleRecipeExecution.validate(ribbon.copy(motion = mapOf("light" to "2")),
                anchor, true, ParticleRecipeMode.INSTANCED)
        }
        assertFailsWith<IllegalArgumentException> {
            ParticleRecipeExecution.validate(ribbon, anchor, true, ParticleRecipeMode.GPU)
        }
    }

    @Test
    fun strandStartKeepsExactlyOneBatchAlive() {
        val anchor = RecipeAnchor(Vec3.ZERO)
        val recipe = ParticleRecipe(ParticleSampling.count(8), strandSamples = 4, visual = look,
            lifetime = -1, rate = 8, maxAlive = 8, emitUntilTick = 1)
        ParticleRecipeExecution.validate(recipe, anchor, false, ParticleRecipeMode.INSTANCED)
        val runtime = RecipeRuntime(recipe, burst = false)
        repeat(6) { runtime.tick() }
        assertEquals((0L..7L).toList(), runtime.particles.map { it.index })
        assertFailsWith<IllegalArgumentException> {
            ParticleRecipeExecution.validate(recipe.copy(rate = 4), anchor, false, ParticleRecipeMode.INSTANCED)
        }
    }

    @Test fun `两种图形模式明确拒绝无法复现的效果`() {
        val recipe = ParticleRecipe(seeds, visual = look)
        val anchor = RecipeAnchor(Vec3.ZERO)
        for (unsupported in listOf(recipe.copy(collision = RecipeCollision.SOLID),
            recipe.copy(motion = mapOf("acceleration.y" to "sin(t)")), recipe.copy(birth = mapOf("velocity.x" to "world.flow.x")))) {
            assertFailsWith<IllegalArgumentException> {
                ParticleRecipeExecution.validate(unsupported, anchor, true, ParticleRecipeMode.GPU)
            }
        }
        assertFailsWith<IllegalArgumentException> {
            ParticleRecipeExecution.validate(recipe.copy(visual = look.copy().apply {
                sceneMaterial = work.nekow.particledrawing.api.ParticleSceneMaterial(0f, 12f)
            }),
                anchor, true, ParticleRecipeMode.INSTANCED)
        }
        ParticleRecipeExecution.validate(recipe.copy(visual = look.copy().apply {
            glowing = false
            additive = false
            trailTicks = 8
            model = work.nekow.particledrawing.math.ResourceId.parse("particledrawing:builtin/octahedron")
        }), anchor, true, ParticleRecipeMode.INSTANCED)
    }
}
