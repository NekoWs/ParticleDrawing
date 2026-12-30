package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeFrame
import work.nekow.particledrawing.animation.recipe.RecipeMotionWorkers
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.core.client.RecipeInstances
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.test.*

class GridMotionTest {
    // 奇数行和奇数列，让四线程的分片边界落在行内。
    private val seeds = ParticleSampling.gridSequence(Vec3.ZERO, Vec3(128.0, 130.0, 0.0), 1.0)
    private val spec = ParticleRecipe(
        seeds, rate = seeds.size, maxAlive = seeds.size, lifetime = -1, emitUntilTick = 1,
        variables = mapOf("east" to 0.0), visual = ParticleVisual().glowing(true),
        birth = mapOf("scale" to "0.28 + u", "color.r" to "u"),
        motion = mapOf(
            "velocity.x" to "velocity.x * 0.8 + 0.03 * (seed.pos.x + east - pos.x)",
            "velocity.z" to "velocity.z * 0.8 + 0.03 * (0.8 * sin(time.s + seed.pos.y) - pos.z)",
        ),
    )
    private val frame = RecipeFrame(Vec3(0.125, -15.0, 5.0), 37f, -21f, true)

    private inner class Run(recipe: ParticleRecipe, expose: Boolean = false) {
        val runtime = RecipeRuntime(recipe, false)
        val batch: RecipeInstances

        init {
            runtime.tickInFrame(frame)
            if (expose) assertTrue(runtime.particles.isNotEmpty())
            var serial = 0L
            batch = assertNotNull(RecipeInstances.create(UUID(1, 2), runtime, 1) { UUID(2, serial++) })
            runtime.enableRanges(batch)
        }

        fun checkShared() {
            if (RecipeMotionWorkers.lanes > 1) assertEquals("grid", runtime.motionBackend)
        }

        fun sync(tick: Boolean = true) = assertTrue(batch.advance(runtime, tick))
        fun step() {
            runtime.tick()
            sync()
        }
        fun compare(other: Run) {
            assertContentEquals(other.batch.from, batch.from)
            assertContentEquals(other.batch.to, batch.to)
            assertContentEquals(other.batch.appearance, batch.appearance)
            assertContentEquals(other.batch.previousAppearance, batch.previousAppearance)
            assertEquals(other.batch.dirty, batch.dirty)
            assertEquals(other.batch.transferCount, batch.transferCount)
        }

        fun compareParticles(other: Run) {
            val actual = runtime.particles
            val expected = other.runtime.particles
            assertEquals(expected.size, actual.size)
            for (i in actual.indices) {
                val p = actual[i]
                val q = expected[i]
                assertEquals(q.age, p.age)
                assertEquals(q.index, p.index)
                assertTrue(q.regs.contentEquals(p.regs), "registers differ at $i")
            }
        }
    }

    @Test fun rotatedWallMatchesBothEndpointsAndAllRegistersAcrossVariableChangesAndImpulse() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        assertEquals("compiled", old.runtime.motionBackend)
        repeat(13) { tick ->
            for (r in listOf(run, old)) {
                if (tick == 3 || tick == 9) assertTrue(r.runtime.rebindVariables(mapOf("east" to tick - 5.5)))
                r.step()
            }
            run.checkShared()
            run.compare(old)
        }
        val impulse = RecipeSegmentImpulse(Vec3(20.0, 10.0, -4.0), Vec3(20.0, 10.0, 4.0), 1.25, 0.5, 1.0, 0.1, 0.3)
        for (r in listOf(run, old)) impulse.apply(r.runtime.particles)
        run.compareParticles(old)
        assertEquals("compiled", run.runtime.motionBackend)
        repeat(3) {
            run.step()
            old.step()
            run.compare(old)
        }
        run.compareParticles(old)
    }

    @Test fun sameTickEditTransferAndCompactionKeepIdentityAndInterpolation() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        for (r in listOf(run, old)) {
            r.step()
            r.runtime.tick()
            if (r === run) r.checkShared()
            assertEquals(1, r.runtime.edit("i == n - 1", mapOf(
                "pos.x" to "pos.x + 7", "color.a" to "0.5", "scale" to "2", "light" to "3",
            ), false))
            r.sync(tick = false)
            assertEquals(1, r.batch.transferCount)
        }
        run.compare(old)
        val last = run.batch.ids.last()
        for (r in listOf(run, old)) {
            assertEquals(2, r.runtime.edit("i == 0 || i == 130", emptyMap(), true))
            assertTrue(r.batch.compact(r.runtime))
            r.sync(tick = false)
            assertEquals(last, r.batch.ids[r.batch.size - 1])
            r.step()
        }
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun handoffThroughMembersAndOverridesPreservesEveryState() {
        for (mode in listOf("member", "override", "update", "release")) {
            val run = Run(spec)
            val old = Run(spec, expose = true)
            for (r in listOf(run, old)) {
                repeat(3) { r.step() }
                if (r === run) r.checkShared()
                when (mode) {
                    "member" -> {
                        val p = r.batch.members.last()
                        assertEquals(3, p.age)
                        p.regs[Reg.VZ] += 1.25
                    }
                    "override" -> assertEquals(1, r.runtime.motionWhere("i == 140", mapOf("velocity.y" to "pos.z")))
                    "update" -> r.runtime.update(spec.copy(motion = spec.motion + ("velocity.y" to "pos.z * 0.5")))
                    "release" -> r.runtime.disableRanges()
                }
                r.step()
            }
            run.compare(old)
            run.compareParticles(old)
        }
    }

    @Test fun otherPlanesExplicitPositionsAndAccelerationMatchAfterRelease() {
        for (xz in listOf(true, false)) {
            val max = if (xz) Vec3(128.0, 0.0, 130.0) else Vec3(0.0, 128.0, 130.0)
            val axis = if (xz) "x" else "y"
            val recipe = spec.copy(
                seeds = ParticleSampling.gridSequence(Vec3.ZERO, max, 1.0),
                motion = mapOf(
                    "pos.$axis" to "initial.pos.$axis + cos(time.s + seed.pos.$axis) * 0.03",
                    "acceleration.z" to "0.3 * sin(time.s + seed.pos.z) - 0.1 * velocity.z",
                ),
            )
            val run = Run(recipe)
            val old = Run(recipe, expose = true)
            repeat(5) {
                run.step()
                old.step()
                run.checkShared()
                run.compare(old)
            }
            run.compareParticles(old)
        }
    }

    @Test fun couplingAfterIntegrationAndIndividualInputsNeverShare() {
        val coupled = spec.motion + ("velocity.x" to "velocity.x * 0.8 + 0.03 * (seed.pos.x + pos.z - pos.x)")
        for (recipe in listOf(
            spec.copy(motion = coupled),
            spec.copy(motion = spec.motion + ("velocity.z" to "cos(time.s + u + i) * 0.3")),
            spec.copy(motion = spec.motion + ("scale" to "1 + sin(time.s) * 0.1")),
            spec.copy(birth = mapOf("velocity.x" to "u")),
            spec.copy(birth = mapOf("pos" to "vec3(i, 0, 0)")),
            spec.copy(birth = mapOf("acceleration.z" to "u * 0.05")),
            spec.copy(emitterUpdate = mapOf("east" to "east + 1")),
            spec.copy(lifetime = 8),
            spec.copy(where = "i > 0"),
            spec.copy(birth = mapOf("color.a" to "u")),
        )) {
            val run = Run(recipe)
            assertNotEquals("grid", run.runtime.motionBackend)
            run.step()
        }
    }

    @Test fun heldReferencesAndStaggeredBirthsAlwaysUseIndividualState() {
        val runtime = RecipeRuntime(spec, false)
        val held = runtime.particles
        runtime.tick()
        val last = held.last().regs
        var index = 0L
        val batch = assertNotNull(RecipeInstances.create(UUID(1, 2), runtime, 1) { UUID(2, index++) })
        runtime.enableRanges(batch)
        assertNotEquals("grid", runtime.motionBackend)
        last[Reg.VY] = 4.0
        runtime.tick()
        assertTrue(batch.advance(runtime))
        assertEquals(134.0, batch.position(batch.size - 1).y)

        val partial = RecipeRuntime(spec.copy(emitUntilTick = 2), false)
        partial.tickInFrame(frame, birthBudget = 500)
        partial.tickInFrame(frame)
        val split = assertNotNull(RecipeInstances.create(UUID(1, 2), partial, 1) { UUID(2, index++) })
        assertEquals(seeds.size, split.size)
        partial.enableRanges(split)
        assertNotEquals("grid", partial.motionBackend)
    }

    @Test fun invalidEndPointNeverReplacesLastValidFrame() {
        val run = Run(spec)
        run.step()
        run.checkShared()
        val previous = run.batch.from.copyOf()
        val current = run.batch.to.copyOf()
        assertTrue(run.runtime.rebindVariables(mapOf("east" to 1e100)))
        run.runtime.tick()
        assertFalse(run.batch.advance(run.runtime))
        assertContentEquals(previous, run.batch.from)
        assertContentEquals(current, run.batch.to)
    }
}
