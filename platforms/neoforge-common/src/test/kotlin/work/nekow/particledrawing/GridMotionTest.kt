@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeFrame
import work.nekow.particledrawing.animation.recipe.RecipeMotionWorkers
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.animation.recipe.RegionBatch
import work.nekow.particledrawing.animation.recipe.RegionPulse
import work.nekow.particledrawing.animation.recipe.RegionTimeline
import work.nekow.particledrawing.animation.recipe.RegionUse
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.ParticleRegion
import work.nekow.particledrawing.api.RegionAction
import work.nekow.particledrawing.api.RegionField
import work.nekow.particledrawing.api.RegionKick
import work.nekow.particledrawing.api.RegionPose
import work.nekow.particledrawing.api.RegionSpace
import work.nekow.particledrawing.api.RegionVector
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

    private inner class Run(recipe: ParticleRecipe, expose: Boolean = false, initial: RegionUse? = null) {
        val runtime = RecipeRuntime(recipe, false)
        val batch: RecipeInstances

        init {
            if (initial != null) runtime.regions = RegionBatch().apply { configure(listOf(initial)) }
            runtime.tickInFrame(frame)
            if (expose) assertTrue(runtime.particles.isNotEmpty())
            var serial = 0L
            batch = assertNotNull(RecipeInstances.create(UUID(1, 2), runtime, 1) { UUID(2, serial++) })
            runtime.enableRanges(batch)
        }

        fun checkShared() {
            if (RecipeMotionWorkers.lanes > 1) assertEquals("grid", runtime.motionBackend)
        }

        fun checkIndependent(n: Int) {
            if (RecipeMotionWorkers.lanes > 1) assertEquals(n, runtime.gridMotion?.independentCount)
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

    @Test fun idleGridReusesOnlySettledFramesAndRetainsSignedZeroChanges() {
        if (RecipeMotionWorkers.lanes == 1) return
        val recipe = spec.copy(motion = mapOf("pos.z" to "east"))
        val run = Run(recipe)
        val old = Run(recipe, expose = true)
        val grid = assertNotNull(run.runtime.gridMotion)
        fun step() {
            run.step()
            old.step()
            run.compare(old)
        }
        fun change(z: Double) {
            for (r in listOf(run, old)) assertTrue(r.runtime.rebindVariables(mapOf("east" to z)))
        }
        repeat(3) { step() }
        assertTrue(grid.canReuseEndpoints(run.batch))
        assertFalse(grid.canReuseEndpoints(old.batch))
        change(-0.0)
        run.runtime.tick()
        old.runtime.tick()
        assertFalse(grid.canReuseEndpoints(run.batch))
        assertEquals((-0.0).toRawBits(), grid.current(150).z.toRawBits())
        run.sync()
        old.sync()
        run.compare(old)
        change(2.0)
        step()
        assertTrue(run.batch.dirty)
        assertFalse(grid.canReuseEndpoints(run.batch))
        step()
        assertContentEquals(run.batch.from, run.batch.to)
        assertTrue(grid.canReuseEndpoints(run.batch))
        step()
        assertFalse(run.batch.dirty)
        // 两次推进只发布一次。第二次坐标与第一次相同，也不能沿用变更前的帧。
        change(3.0)
        run.runtime.tick()
        old.runtime.tick()
        step()
        assertTrue(run.batch.dirty)
        step()
        change(1e100)
        repeat(2) {
            for (r in listOf(run, old)) {
                r.runtime.tick()
                assertFalse(r.batch.advance(r.runtime))
            }
        }
        change(0.0)
        step()
        run.compareParticles(old)
    }

    @Test fun invalidEditsLeaveTheWholeSelectionAndItsMotionUntouched() {
        val recipe = spec.copy(motion = emptyMap())
        val run = Run(recipe)
        val old = Run(recipe, expose = true)
        repeat(2) { run.step(); old.step() }
        run.checkShared()
        val changes = mapOf("scale" to "1 - i", "acceleration.x" to "0.5")
        for (r in listOf(run, old)) {
            var handedOff = false
            // 第三颗才得到非法尺寸。前两颗也不能被写入或提前脱离。
            assertFailsWith<IllegalArgumentException> {
                r.runtime.prepareEdit("i <= 2", changes, false) { handedOff = true }()
            }
            assertFalse(handedOff)
            assertFailsWith<IllegalArgumentException> {
                r.runtime.edit("i == 0", mapOf("scale" to "-1"), false)
            }
            assertEquals(0, r.runtime.edit("i < 0", changes, false))
            r.step()
            assertFalse(r.batch.dirty)
        }
        run.checkIndependent(0)
        run.compare(old)
        assertEquals(0.28f, run.batch.appearance[3])
        run.compareParticles(old)
    }

    @Test fun editsAndImpulsesAfterAnIdleTickCannotReuseOldOutput() {
        val recipe = spec.copy(motion = emptyMap())
        val run = Run(recipe)
        val old = Run(recipe, expose = true)
        for (r in listOf(run, old)) {
            repeat(3) { r.step() }
            r.runtime.tick()
            assertEquals(2, r.runtime.edit("i == 0 || i == 150", mapOf("scale" to "2"), false))
            r.sync()
            assertTrue(r.batch.dirty)
        }
        run.compare(old)
        for (r in listOf(run, old)) {
            repeat(2) { r.step() }
            r.runtime.tick()
            r.runtime.applyImpulse(RecipeSegmentImpulse(Vec3.ZERO, Vec3(8.0, 0.0, 0.0), 1.0, 0.1, 0.5, 0.1, 0.02))
            assertEquals(1, r.runtime.edit("i == 0", mapOf("color.g" to "0.125", "velocity.y" to "0.25"), false))
            r.sync()
            assertEquals(0.125f, r.batch.appearance[1])
        }
        run.compare(old)
        for (r in listOf(run, old)) {
            r.step()
            assertEquals(1, r.runtime.edit("i == 0", mapOf("color.a" to "0.3"), false))
            repeat(2) {
                r.step()
                assertEquals(1, r.batch.transferCount)
            }
        }
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun concentratedMotionKeepsAllSlicesContiguousAndRebalancesAfterRejoining() {
        if (RecipeMotionWorkers.lanes == 1) return
        val recipe = spec.copy(motion = emptyMap())
        val run = Run(recipe)
        val old = Run(recipe, expose = true)
        val grid = assertNotNull(run.runtime.gridMotion)
        for (r in listOf(run, old)) {
            r.step()
            assertEquals(4096, r.runtime.edit("i >= 8192 && i < 12288", mapOf("velocity.z" to "0.125"), false))
        }
        for (lanes in 2..4) {
            val cuts = (1..lanes).map { grid.boundary(it, lanes) }
            assertEquals(seeds.size, cuts.last())
            assertTrue(cuts.first() > seeds.size / lanes)
            assertTrue(cuts.zipWithNext().all { (a, b) -> a < b })
        }
        val edge = grid.boundary(1, RecipeMotionWorkers.lanes)
        for (r in listOf(run, old)) {
            assertEquals(2, r.runtime.edit("i >= ${edge - 1} && i <= $edge", mapOf("scale" to "1.5"), false))
            r.step()
        }
        run.compare(old)
        for (r in listOf(run, old)) {
            assertEquals(4096, r.runtime.edit("i >= 8192 && i < 12288", mapOf("velocity.z" to "0", "pos.z" to "0"), false))
            repeat(34) { r.step() }
        }
        run.checkIndependent(0)
        run.compare(old)
        for (r in listOf(run, old)) {
            assertEquals(1, r.runtime.edit("i == n - 1", mapOf("velocity.z" to "0.25"), false))
            r.step()
        }
        run.checkIndependent(1)
        assertEquals((seeds.size + 6) / 4, grid.boundary(1, 4))
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun shortAndIdleGridsStaySharedAfterLocalForcesWithoutChangingTheReference() {
        for (motion in listOf(emptyMap(), mapOf("velocity.x" to "velocity.x * 0.95"))) {
            val recipe = spec.copy(motion = motion)
            val run = Run(recipe)
            val old = Run(recipe, expose = true)
            val force = RegionField(ParticleRegion.sphere(Vec3.ZERO, 1.6),
                RegionAction.Acceleration(RegionVector.fixed(Vec3(0.03, -0.25, 0.0))))
            val field = RegionTimeline(force, RegionSpace.LOCAL)
            val impulse = RecipeSegmentImpulse(Vec3.ZERO, Vec3(15.0, 0.0, 0.0), 1.0, 0.1, 0.5, 0.1, 0.02)
            repeat(8) { tick ->
                val input = field.advance(RegionPose(Vec3(tick.toDouble(), 1.0, 0.0)))!!
                for (batch in listOf(run, old)) {
                    if (tick == 2) batch.runtime.applyImpulse(impulse)
                    batch.runtime.regions = if (tick < 5) RegionBatch().apply { configure(listOf(RegionUse(input))) } else null
                    batch.step()
                }
                run.checkShared()
                run.compare(old)
                assertNull(old.runtime.gridMotion)
            }
            run.compareParticles(old)
        }
        assertNull(Run(spec.copy(motion = mapOf("velocity.x" to "pos.y * 0.01"))).runtime.gridMotion)
        assertNull(Run(spec.copy(motion = emptyMap(), lifetime = 40)).runtime.gridMotion)
        assertNull(Run(spec.copy(motion = emptyMap(), birth = mapOf("velocity.z" to "0.3"))).runtime.gridMotion)
    }

    @Test fun movingWorldConstraintAndFilteredKicksSplitOnlyAffectedCells() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        val shape = ParticleRegion.sphere(Vec3.ZERO, 1.6)
        val wall = RegionTimeline(RegionField(shape, RegionAction.KeepOutside()), RegionSpace.WORLD)
        val a = RegionField(ParticleRegion.sphere(Vec3(0.0, 2.0, 0.0), 1.8),
            RegionAction.Acceleration(RegionVector.fixed(Vec3(0.1, -0.1, 0.02))))
        val lift = RegionField(shape, RegionAction.Advect(RegionVector.fixed(Vec3(0.0, 0.13, 0.0)), 0.15))
        val force = RegionTimeline(a, RegionSpace.LOCAL)
        val drift = RegionTimeline(lift, RegionSpace.WORLD)
        for (r in listOf(run, old)) {
            val pulse = RegionPulse(RegionSpace.WORLD, "i == 0 || i == 1",
                RegionKick(ParticleRegion.sphere(frame.origin, 2.5), RegionVector.outward(0.25)))
            assertEquals(2, pulse.apply(r.runtime))
        }
        run.checkIndependent(2)
        repeat(10) { tick ->
            val at = RegionPose(frame.position(tick * 0.75, 0.5, 0.1))
            val uses = listOf(RegionUse(wall.advance(at)!!), RegionUse(force.advance(RegionPose.IDENTITY)!!),
                RegionUse(drift.advance(at)!!))
            for (r in listOf(run, old)) {
                r.runtime.regions = RegionBatch().apply { configure(uses) }
                r.step()
            }
            run.checkShared()
            if (RecipeMotionWorkers.lanes > 1) assertTrue(run.runtime.gridMotion!!.independentCount < 70)
            run.compare(old)
            for (i in uses.indices) assertEquals(old.runtime.regions!!.stats(i, 0), run.runtime.regions!!.stats(i, 0))
        }
        run.compareParticles(old)
    }

    @Test fun unmatchedEditsBeforeBirthKeepGridEligible() {
        val runtime = RecipeRuntime(spec.copy(birth = emptyMap()), false)
        runtime.update(spec)
        assertFails { runtime.edit("true", mapOf("scale" to "("), false) }
        val change = mapOf("scale" to "2", "color.r" to "0.5")
        val pending = runtime.prepareEdit("true", change, false) { fail("empty edit handed off members") }
        assertEquals(0, pending())
        assertEquals(0, runtime.edit("i == 0", emptyMap(), true))
        runtime.tickInFrame(frame)
        var serial = 0L
        val batch = assertNotNull(RecipeInstances.create(UUID(1, 2), runtime, 1) { UUID(2, serial++) })
        runtime.enableRanges(batch)
        if (RecipeMotionWorkers.lanes > 1) assertEquals("grid", runtime.motionBackend)
        assertEquals(0f, batch.appearance[0])
    }

    @Test fun sameTickAppearanceEditsKeepRepresentativesAndInteriorsShared() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        for (r in listOf(run, old)) {
            repeat(3) { r.step() }
            val colors = mapOf("color.g" to "0.25", "scale" to "2 + u")
            assertEquals(4, r.runtime.edit("i == 0 || i == 1 || i == 129 || i == 130", colors, false))
            r.sync(tick = false)
            if (r === run) r.checkIndependent(0)
            assertEquals(2, r.runtime.edit("i == 0 || i == n - 1", mapOf("color.g" to "0.75"), false))
            r.sync(tick = false)
            if (r === run) r.checkIndependent(0)
        }
        run.compare(old)
        repeat(3) { run.step(); old.step(); run.compare(old) }
        run.compareParticles(old)
    }

    @Test fun editsAfterWorkerOutputArePublishedEvenWhenAnEditedMemberWasHit() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        val hit = RecipeSegmentImpulse(Vec3(0.0, 0.0, -2.0), Vec3(0.0, 0.0, 2.0), 0.4, 0.05, 0.35, 0.07, 0.25)
        for (r in listOf(run, old)) {
            assertEquals(2, r.runtime.edit("i == 0 || i == 130", mapOf("scale" to "2"), false))
            r.runtime.applyImpulse(hit)
            r.runtime.tick()
            assertEquals(1, r.runtime.edit("i == 131", mapOf("color.g" to "0.125"), false))
            r.sync()
            assertEquals(2f, r.batch.appearance[3])
            assertEquals(2f, r.batch.appearance[130 * 4 + 3])
            assertEquals(0.125f, r.batch.appearance[131 * 4 + 1])
        }
        run.checkIndependent(1)
        run.compare(old)
        run.step()
        old.step()
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun enlargedSharedMemberStillAvoidsRegions() = checkEnlargedMember(mapOf("scale" to "8"), 0)

    @Test fun enlargedMemberStillAvoidsRegionsAfterRejoining() =
        checkEnlargedMember(mapOf("scale" to "8", "velocity.x" to "0"), 1)

    private fun checkEnlargedMember(changes: Map<String, String>, detached: Int) {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        val obstacle = RegionField(ParticleRegion.sphere(Vec3(-0.75, 0.0, 0.0), 0.1), RegionAction.KeepOutside())
        val use = RegionUse(RegionTimeline(obstacle, RegionSpace.LOCAL).advance(RegionPose.IDENTITY)!!)
        for (r in listOf(run, old)) {
            val field = RegionBatch().apply { configure(listOf(use)) }
            r.runtime.regions = field
            r.step()
            assertFalse(field.hasCorrections)
            r.runtime.regions = null
            assertEquals(1, r.runtime.edit("i == 0", changes, false))
            if (r === run) r.checkIndependent(detached)
            r.step()
            if (r === run) r.checkIndependent(0)
            r.runtime.regions = field
            r.step()
            assertTrue(field.hasCorrections)
        }
        run.compare(old)
        assertEquals(old.runtime.regions!!.stats(0, 0), run.runtime.regions!!.stats(0, 0))
        run.compareParticles(old)
    }

    @Test fun projectedBirthOfARepresentativeCannotDisplaceItsRowOrColumn() {
        val field = RegionField(ParticleRegion.sphere(Vec3.ZERO, 0.4), RegionAction.KeepOutside())
        val first = RegionUse(RegionTimeline(field, RegionSpace.LOCAL).advance(RegionPose.IDENTITY)!!)
        val run = Run(spec, initial = first)
        val old = Run(spec, expose = true, initial = first)
        run.checkShared()
        run.checkIndependent(1)
        repeat(4) {
            run.step()
            old.step()
            run.checkShared()
            run.compare(old)
        }
        run.compareParticles(old)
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
        run.runtime.applyImpulse(impulse)
        impulse.apply(old.runtime.particles)
        run.checkShared()
        repeat(3) {
            run.step()
            old.step()
            run.compare(old)
        }
        run.compareParticles(old)
    }

    @Test fun hitsOnSharedAxesAtBirthAndRepeatedEditsNeverSpreadToUnselectedParticles() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        fun hit(x: Double, y: Double) {
            val impulse = RecipeSegmentImpulse(Vec3(x, y, -10.0), Vec3(x, y, 10.0), 0.4, 0.05, 0.35, 0.07, 0.25)
            run.runtime.applyImpulse(impulse)
            impulse.apply(old.runtime.particles)
        }
        fun step() {
            run.step()
            old.step()
            run.compare(old)
            run.checkShared()
        }
        hit(0.0, 0.0)
        hit(0.0, 5.0)
        hit(18.0, 0.0)
        hit(0.0, 0.0)
        run.checkIndependent(3)
        repeat(5) { step() }
        for (r in listOf(run, old)) {
            assertEquals(1, r.runtime.edit("i == n - 1", mapOf(
                "pos.x" to "-7", "pos.y" to "2", "velocity.x" to "velocity.z + age", "color.g" to "0.5",
            ), false))
            r.sync(tick = false)
            assertEquals(1, r.runtime.edit("0 == i", mapOf(
                "pos.z" to "pos.z + 0.3", "acceleration.y" to "0.03", "scale" to "2",
            ), false))
            r.sync(tick = false)
        }
        run.compare(old)
        run.checkIndependent(4)
        hit(-7.0, 2.0)
        hit(-7.0, 2.0)
        hit(128.0, 130.0)
        run.checkIndependent(4)
        for (r in listOf(run, old)) assertTrue(r.runtime.rebindVariables(mapOf("east" to 0.25)))
        repeat(7) { step() }
        run.compareParticles(old)
    }

    @Test fun changingSelectionAndDeferredCommitReadCurrentStateWithoutDisturbingTheBatch() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        for (r in listOf(run, old)) {
            repeat(4) { r.step() }
            val change = r.runtime.prepareEdit("pos.z > 0 && pos.x == 18 && age == 4",
                mapOf("velocity.y" to "pos.z + age", "scale" to "1 + pos.z"), false)
            if (r === run) r.checkIndependent(0)
            assertTrue(change() in 1..128)
            r.sync(tick = false)
            assertEquals(0, r.runtime.edit("i == 52.3", mapOf("velocity.z" to "1"), false))
            assertEquals(0, r.runtime.edit("i == n", emptyMap(), true))
            repeat(4) { r.step() }
        }
        run.checkShared()
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun overlappingAndReversedSegmentsMatchAllThreePlanesIncludingBoundaryCases() {
        val planes = listOf(Vec3(128.0, 130.0, 0.0), Vec3(128.0, 0.0, 130.0), Vec3(0.0, 128.0, 130.0))
        val random = kotlin.random.Random(8273)
        for ((flat, max) in planes.withIndex()) {
            val axis = if (flat == 0) "y" else "z"
            val recipe = spec.copy(
                seeds = ParticleSampling.gridSequence(Vec3.ZERO, max, 1.0),
                motion = spec.motion + ("velocity.z" to "velocity.z * 0.8 + 0.03 * (sin(time.s + seed.pos.$axis) - pos.z)"),
            )
            val run = Run(recipe)
            val old = Run(recipe, expose = true)
            fun point(a: Double, b: Double, c: Double) = when (flat) {
                0 -> Vec3(a, b, c)
                1 -> Vec3(a, c, b)
                else -> Vec3(c, a, b)
            }
            fun hit(start: Vec3, end: Vec3, radius: Double) {
                val impulse = RecipeSegmentImpulse(start, end, radius, 0.15, 0.6, 0.12, 0.27)
                run.runtime.applyImpulse(impulse)
                impulse.apply(old.runtime.particles)
            }
            val origin = point(7.0, 7.0, 0.0)
            hit(origin, origin, 1.0)
            hit(point(7.0, 7.0, -1.0), origin, 1.0)
            run.checkIndependent(0)
            hit(origin, point(7.0, 7.0, -1.0), 1.0)
            run.checkIndependent(1)
            repeat(18) {
                val a = random.nextDouble(-1.0, 130.0)
                val b = random.nextDouble(-1.0, 131.0)
                val start = point(a, b, -5.0)
                val end = point(a + 4.0, b - 2.5, 5.0)
                hit(start, end, 2.5)
                hit(end, start, 1.5)
                run.step()
                old.step()
                run.compare(old)
                run.checkShared()
            }
            run.compareParticles(old)
        }
    }

    @Test fun contiguousSelectionAndFullWallImpulseKeepIndependentMotionAccurate() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        for (r in listOf(run, old)) {
            r.step()
            assertEquals(1000, r.runtime.edit("i < 999.5", mapOf("velocity.z" to "velocity.z + 0.1"), false))
            assertEquals(2, r.runtime.edit("i >= n - 2", mapOf("pos.x" to "pos.x + 0.25"), false))
            r.sync(tick = false)
            repeat(3) { r.step() }
        }
        run.checkIndependent(1002)
        run.compare(old)
        val hit = RecipeSegmentImpulse(Vec3(64.0,65.0,-5.0), Vec3(64.0,65.0,5.0), 120.0, 0.5, 0.5, 0.15, 0.05)
        run.runtime.applyImpulse(hit)
        hit.apply(old.runtime.particles)
        run.checkIndependent(seeds.size)
        run.step()
        old.step()
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun wholeWallSettlesAfterRepeatedHitsAndCanBeHitAgainOnBothAxes() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        fun hit(x: Double, y: Double, radius: Double) {
            val impulse = RecipeSegmentImpulse(Vec3(x, y, -20.0), Vec3(x, y, 20.0), radius, 0.1, 1.2, 0.35, 0.0)
            run.runtime.applyImpulse(impulse)
            impulse.apply(old.runtime.particles)
        }
        fun step() {
            run.step()
            old.step()
            run.compare(old)
        }
        hit(64.0, 65.0, 110.0)
        run.checkIndependent(seeds.size)
        repeat(3) {
            repeat(8) { step() }
            hit(0.0, 0.0, 5.0)
        }
        repeat(550) { tick ->
            if (tick % 67 == 0) for (r in listOf(run, old)) {
                assertTrue(r.runtime.rebindVariables(mapOf("east" to kotlin.math.sin(tick * 0.2))))
            }
            step()
        }
        run.checkIndependent(0)
        hit(0.0, 0.0, 3.0)
        hit(17.0, 0.0, 3.0)
        hit(0.0, 20.0, 3.0)
        if (RecipeMotionWorkers.lanes > 1) assertTrue(assertNotNull(run.runtime.gridMotion).independentCount > 0)
        repeat(5) { step() }
        run.compareParticles(old)
    }

    @Test fun identicalPositionsDoNotHideVelocityPersistentAccelerationOrNegativeZero() {
        val recipe = spec.copy(motion = mapOf(
            "pos.x" to "seed.pos.x + sin(time.s + seed.pos.x) * 0.1",
            "pos.y" to "seed.pos.y", "pos.z" to "seed.pos.z",
            "velocity.x" to "-acceleration.x",
        ))
        val run = Run(recipe)
        val old = Run(recipe, expose = true)
        run.checkShared()
        for (r in listOf(run, old)) {
            assertEquals(1, r.runtime.edit("i == 0", mapOf("acceleration.x" to "0.125"), false))
            assertEquals(1, r.runtime.edit("i == 1", mapOf("velocity.y" to "1e-100"), false))
            assertEquals(1, r.runtime.edit("i == 130", mapOf("acceleration.z" to "-0.0"), false))
            repeat(3) { r.step() }
        }
        run.checkIndependent(3)
        run.compare(old)
        for (r in listOf(run, old)) {
            assertEquals(3, r.runtime.edit("i == 0 || i == 1 || i == 130",
                mapOf("acceleration.x" to "0", "velocity.y" to "0", "acceleration.z" to "0"), false))
            repeat(3) { r.step() }
        }
        run.checkIndependent(0)
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun sharedEditsAcrossWorkerBoundariesKeepAppearanceAndPendingTransfers() {
        val run = Run(spec)
        val old = Run(spec, expose = true)
        val boundary = seeds.size / 4
        for (r in listOf(run, old)) {
            r.step()
            assertEquals(2, r.runtime.edit("i >= ${boundary - 1} && i <= $boundary",
                mapOf("scale" to "2", "color.r" to "0.1"), false))
            r.runtime.tick()
            if (r === run) r.checkIndependent(0)
            r.sync()
            if (r === run) r.checkIndependent(0)
        }
        run.compare(old)
        for (r in listOf(run, old)) {
            assertEquals(1, r.runtime.edit("i == $boundary", mapOf("color.a" to "0.5"), false))
            assertEquals(1, r.runtime.edit("i == 0", mapOf("glow" to "0"), false))
            assertEquals(1, r.runtime.edit("i == n - 1", mapOf("light" to "5"), false))
            repeat(2) {
                r.step()
                assertEquals(3, r.batch.transferCount)
            }
            if (r === run) r.checkIndependent(0)
            assertEquals(2, r.runtime.edit("i == 0 || i == n - 1", mapOf("glow" to "1", "light" to "0"), false))
            assertEquals(1, r.runtime.edit("i == $boundary", mapOf("color.a" to "1", "scale" to "3"), false))
            r.sync(tick = false)
            assertEquals(0, r.batch.transferCount)
            r.step()
            if (r === run) r.checkIndependent(0)
            assertEquals(1, r.runtime.edit("i == 0", emptyMap(), true))
            assertTrue(r.batch.compact(r.runtime))
            r.sync(tick = false)
            r.step()
        }
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun denseMotionKeepsEarlyChangesTransfersAndFailuresAcrossTheWholeSlice() {
        val still = spec.copy(motion = spec.motion +
            ("velocity.z" to "velocity.z * 0.8 + 0.03 * (seed.pos.z - pos.z)"))
        val run = Run(still)
        val old = Run(still, expose = true)
        run.checkShared()
        for (r in listOf(run, old)) {
            r.step()
            assertEquals(5000, r.runtime.edit("i < 5000", mapOf("velocity.x" to "0"), false))
            assertEquals(1, r.runtime.edit("i == 0", mapOf(
                "velocity.z" to "1", "color.a" to "0.5", "scale" to "3",
            ), false))
            assertEquals(1, r.runtime.edit("i == 2049", mapOf("color.g" to "0.1", "scale" to "2"), false))
            r.step()
            assertEquals(1, r.batch.transferCount)
        }
        run.compare(old)
        val before = run.batch.to.copyOf()
        for (r in listOf(run, old)) {
            assertEquals(1, r.runtime.edit("i == 1", mapOf("velocity.z" to "1e100"), false))
            r.runtime.tick()
            assertFalse(r.batch.advance(r.runtime))
            assertContentEquals(before, r.batch.to)
        }
        run.compareParticles(old)
    }

    @Test fun settledMembersRestoreRowAndColumnCountsForDivisors() {
        val recipe = spec.copy(motion = mapOf(
            "pos.x" to "1 / (seed.pos.x + velocity.x + 1)", "pos.y" to "1 / (seed.pos.y + velocity.y + 1)",
            "pos.z" to "sin(time.s + seed.pos.y) * 0.8",
        ))
        val run = Run(recipe)
        val old = Run(recipe, expose = true)
        run.checkShared()
        repeat(2) {
            for (r in listOf(run, old)) {
                // 首行和首列各留一颗，下一轮复用同一批槽位。
                assertEquals(257, r.runtime.edit("i < 128 || (seed.pos.x == 0 && seed.pos.y < 130)",
                    mapOf("pos.x" to "-3", "pos.y" to "-5"), false))
                if (r === run) r.checkIndependent(257)
                repeat(34) { r.step() }
            }
            run.checkIndependent(0)
            run.compare(old)
        }
        run.compareParticles(old)
    }

    @Test fun fullyEditedWallNeverEvaluatesAnUnusedZeroDivisor() {
        val recipe = spec.copy(
            variables = mapOf("east" to 1.0),
            motion = spec.motion + ("velocity.z" to "velocity.z + 0.3 / (velocity.z + east)"),
        )
        val run = Run(recipe)
        val old = Run(recipe, expose = true)
        run.checkShared()
        for (r in listOf(run, old)) {
            assertEquals(seeds.size, r.runtime.edit("true", mapOf("velocity.z" to "1"), false))
            assertTrue(r.runtime.rebindVariables(mapOf("east" to 0.0)))
            r.step()
        }
        run.compare(old)
        run.compareParticles(old)
    }

    @Test fun localFieldDoesNotShareAChangedZeroSignWithOtherGridMembers() {
        val recipe = spec.copy(motion = mapOf("pos.z" to "-0.0"))
        for (column in 0..1) {
            val run = Run(recipe)
            val old = Run(recipe, expose = true)
            run.checkShared()
            val drift = RegionField(ParticleRegion.sphere(Vec3(column.toDouble(), 1.0, 0.0), 0.25),
                RegionAction.Advect(RegionVector.fixed(Vec3.ZERO)))
            val step = assertNotNull(RegionTimeline(drift, RegionSpace.LOCAL).advance(RegionPose.IDENTITY))
            for (r in listOf(run, old)) {
                r.runtime.regions = RegionBatch().apply { configure(listOf(RegionUse(step))) }
                r.step()
            }
            val hit = 129 + column
            val reference = old.runtime.particles
            assertEquals(0.0.toRawBits(), reference[hit].z.toRawBits())
            assertEquals((-0.0).toRawBits(), reference[hit + 1].z.toRawBits())
            run.checkIndependent(1)
            run.compareParticles(old)
        }
    }

    @Test fun fullRowWithPotentialZeroDivisorAndDeletionBelowWorkerThresholdRestoreIndividualMotion() {
        val divide = spec.copy(
            variables = mapOf("east" to 1.0),
            motion = spec.motion + ("velocity.z" to "velocity.z * 0.8 + 0.3 / (pos.y + east)"),
        )
        for (remove in listOf(true, false)) {
            val run = Run(divide)
            val old = Run(divide, expose = true)
            for (r in listOf(run, old)) {
                r.step()
                assertEquals(1, r.runtime.edit("i == 1024", mapOf("velocity.y" to "3"), false))
                r.step()
                if (r === run) r.checkIndependent(1)
                if (remove) {
                    assertEquals(600, r.runtime.edit("i < 600", emptyMap(), true))
                    assertTrue(r.batch.compact(r.runtime))
                    assertTrue(r.batch.size < RecipeMotionWorkers.MIN_SIZE)
                } else {
                    // 全部原 y=0 的成员均已移动，不能继续用旧的 y=0 副本求值。
                    assertEquals(129, r.runtime.edit("i < 129", mapOf("pos.y" to "1", "velocity.z" to "3"), false))
                    assertTrue(r.runtime.rebindVariables(mapOf("east" to 0.0)))
                }
                assertNull(r.runtime.gridMotion)
                r.sync(tick = false)
                repeat(3) { r.step() }
            }
            run.compare(old)
            run.compareParticles(old)
        }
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
        runtime.update(spec)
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
