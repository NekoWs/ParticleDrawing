package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.*
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3
import kotlin.math.*
import kotlin.random.Random
import kotlin.test.*

class RegionFieldTest {
    private fun v(x: Double, y: Double = 0.0, z: Double = 0.0) = Vec3(x, y, z)
    private val area = ParticleRegion.Sphere(Vec3.ZERO, 32.0)
    private val box = ParticleRegion.Box(v(-1.0,-1.0,-1.0), v(1.0,1.0,1.0))
    private val wall = RegionField(box, RegionAction.KeepOutside(includeVisualExtent = false))
    private val drift = RegionField(area, RegionAction.Advect(RegionVector.fixed(v(0.5)), 0.25))
    private val force = RegionField(area, RegionAction.Acceleration(RegionVector.fixed(v(2.0))))
    private val one = ParticleRecipe(listOf(ParticleSeed(Vec3.ZERO)), rate = 1, lifetime = 8)
    private fun runtime(x: Double, speed: Double, follow: Boolean = false) = RecipeRuntime(
        one.copy(birth = mapOf("pos.x" to x.toString(), "velocity.x" to speed.toString()), follow = follow), true,
    )
    private fun RegionField.use(pose: RegionPose = RegionPose.IDENTITY, ids: LongArray? = null) =
        RegionUse(RegionTimeline(this, RegionSpace.WORLD).advance(pose)!!, ids)

    private fun RecipeRuntime.bind(vararg fields: RegionUse) = RegionBatch().also {
        it.configure(fields.toList())
        regions = it
    }

    @Test fun birthOnlyProjectsAndLaterTicksUseOneIntegrationEvenWithPositionOverrides() {
        for (fast in listOf(true, false)) for (phase in listOf(null, ParticleEmitterPhases())) {
            val recipe = one.copy(birth = mapOf("velocity.x" to "1"), phases = phase)
            val runtime = RecipeRuntime(recipe, true, preferFast = fast)
            val batch = runtime.bind(drift.use(), force.use())
            runtime.tick()
            val p = runtime.particles.single()
            assertEquals(0.0, p.x)
            assertEquals(1.0, p.regs[Reg.VX])
            runtime.tick()
            assertEquals(3.5, p.x)
            assertEquals(3.125, p.regs[Reg.VX])
            assertEquals(RegionStats(1, 1, 0, 13), batch.stats(0, 13))
            assertEquals(1, runtime.motionWhere("true", mapOf("pos.x" to "-4", "velocity.x" to "3")))
            runtime.tick()
            assertEquals(-3.5, p.x)
            assertEquals(5.125, p.regs[Reg.VX])
            runtime.motionWhere("true", emptyMap())
            runtime.tick()
            assertEquals(4.125, p.x)
        }
    }

    @Test fun predicatesFreezeOriginalIndicesAndDeathsAreSkipped() {
        val spec = one.copy(seeds = ParticleSampling.count(4), rate = 4, lifetime = 3, kill = "age >= 1 && i == 2")
        val r = RecipeRuntime(spec, false)
        r.tick()
        val ids = r.regionIndices("i % 2 == 0")
        assertContentEquals(longArrayOf(0, 2), ids)
        val batch = r.bind(drift.use(ids = ids))
        r.tick()
        assertEquals(listOf(0L), r.particles.filter { it.x != 0.0 }.map { it.index })
        assertEquals(1L, batch.stats(0, 0L).hits)
        repeat(2) { r.tick() }
        assertTrue(r.particles.none { it.x != 0.0 })
        assertEquals(0L, batch.stats(0, 0L).hits)
    }

    @Test fun transformVectorsInWorldSpaceAndUseBothFollowerFrames() {
        val r = runtime(0.0, 0.0, follow = true)
        val basis = RecipeFrame(v(3.0), 90f, 0f, true)
        r.tickInFrame(basis)
        r.bind(force.use())
        r.tickInFrame(basis)
        val p = r.particles.single()
        assertEquals(5.0, basis.position(p.x,p.y,p.z).x, 1e-6)
        assertEquals(0.0, p.x, 1e-6)
        val moving = runtime(0.0, 0.0, follow = true)
        moving.tickInFrame(RecipeFrame(v(-6.0)))
        moving.bind(wall.use())
        val next = RecipeFrame(v(6.0))
        moving.tickInFrame(next)
        val q = moving.particles.single()
        assertEquals(-1.0, next.position(q.x,q.y,q.z).x, 2e-6)
        assertEquals(-12.0, q.regs[Reg.VX])
        val local = runtime(0.0, 0.0, follow = true)
        local.bind(RegionUse(RegionTimeline(wall, RegionSpace.LOCAL).advance(RegionPose.IDENTITY)!!))
        local.tickInFrame(next)
        assertEquals(1.0, local.particles.single().x, 2e-6)
    }

    @Test fun movingSolidsTakeRelativeVelocityAndTeleportDoesNotClearAnEntireCorridor() {
        val path = RegionTimeline(wall.copy(breakDistance = 8.0), RegionSpace.WORLD)
        path.advance(RegionPose(v(-3.0)))
        val step = path.advance(RegionPose(v(3.0)))!!
        val r = runtime(0.0, 0.0)
        r.tick()
        r.particles.single().regs[Reg.VY] = 0.4
        r.bind(RegionUse(step))
        r.tick()
        val p = r.particles.single()
        assertEquals(4.0, p.x, 2e-6)
        assertEquals(6.0, p.regs[Reg.VX])
        assertEquals(0.4, p.y)
        assertEquals(0.4, p.regs[Reg.VY])
        // 出生时只检测当前障碍，不扫出生前经过的路径。
        val birth = runtime(0.0, 0.0)
        birth.bind(RegionUse(step))
        birth.tick()
        assertEquals(0.0, birth.particles.single().x)
        birth.bind(RegionUse(path.advance(RegionPose(v(-13.0)))!!))
        birth.tick()
        assertEquals(0.0, birth.particles.single().x)
    }

    @Test fun birthAndStartInsideCorrectBothEndpointsAccountingForLargestQuad() {
        val solid = wall.copy(action = RegionAction.KeepOutside(0.05))
        val born = runtime(0.0, 0.0)
        val b = born.bind(solid.use())
        born.tick()
        assertFalse(b.hasCorrections)
        assertEquals(1.05 + sqrt(2.0) * 0.1, born.particles.single().x, 2e-6)
        val r = RecipeRuntime(one.copy(motion = mapOf("scale" to "3", "pos.x" to "-0.1")), true)
        r.tick()
        val batch = r.bind(solid.use())
        r.tick()
        val p = r.particles.single()
        val limit = 1.05 + sqrt(2.0) * 0.3
        assertEquals(limit, p.x, 2e-6)
        var n = 0
        batch.correctStart(p.index) { x, y, z ->
            assertEquals(limit, x, 2e-6)
            assertEquals(0.0, y)
            assertEquals(0.0, z)
            n++
        }
        assertEquals(1, n)
        r.tick()
        assertFalse(batch.hasCorrections)
    }

    @Test fun nearMissAndOpposingWallsTerminateDeterministically() {
        val spec = one.copy(birth = mapOf("pos.x" to "-100", "pos.y" to "1", "velocity.x" to "200"))
        val r = RecipeRuntime(spec, true)
        r.tick()
        val batch = r.bind(wall.use())
        r.tick()
        assertEquals(100.0, r.particles.single().x)
        assertEquals(0, batch.stats(0, 0).hits)
        val stuck = runtime(0.0, 0.0)
        stuck.tick()
        val constraints = stuck.bind(wall.use(RegionPose(v(-0.8))), wall.use(RegionPose(v(0.8))))
        stuck.tick()
        assertEquals(1L, constraints.stats(0, 0).unresolved)
        assertEquals(1L, constraints.stats(0, 0).hits)
        assertEquals(1L, constraints.stats(1, 0).hits)
        assertTrue(stuck.particles.single().x.isFinite())
    }

    @Test fun aLargeBillboardPassingABoxCornerKeepsTheEntireChordClear() {
        val half = v(0.3, 0.9, 0.3)
        val shape = RegionGeometry(ParticleRegion.box(half.scale(-1.0), half), RegionPose.IDENTITY)
        val sweep = RegionBarrier(shape, shape, RegionAction.KeepOutside(0.09))
        val pad = 0.2322
        val p = RegionContact()
        p.reset(3.34, -1.04, 1.72, 0.531, -1.077, 0.509, -2.809, -0.037, -1.211)
        fun outside(t: Double) = abs(p.ax + (p.bx - p.ax) * t) > half.x + pad ||
            abs(p.ay + (p.by - p.ay) * t) > half.y + pad ||
            abs(p.az + (p.bz - p.az) * t) > half.z + pad
        assertFalse(outside(1.0))
        assertTrue(sweep.solve(p, 57L, pad))
        for (i in 0..256) assertTrue(outside(i / 256.0))
        assertFalse(sweep.solve(p, 57L, pad, checkOnly = true))
    }

    @Test fun movingRotatedAndRescaledObstaclesLeaveTheWholeVisibleChordOutside() {
        val rng = Random(971)
        val poses = listOf(
            RegionPose(v(0.0), v(2.0,1.0,0.5), yaw = 57.0, roll = -15.0),
            RegionPose(v(3.0), v(1.5,1.5,0.9), yaw = 57.0, roll = -15.0),
            RegionPose(v(3.8), v(1.5,1.5,0.9), yaw = 125.0, roll = 42.0),
        )
        val c = RegionContact()
        for (shape in listOf(box, ParticleRegion.Sphere(Vec3.ZERO, 1.0),
            ParticleRegion.Ellipsoid(Vec3.ZERO, v(0.6,1.2,1.0)))) {
            for ((a,b) in poses.zipWithNext()) {
                val steps = (0..24).map { i ->
                    val t = i / 24.0
                    RegionGeometry(shape, RegionPose(a.origin.lerp(b.origin,t), a.scale.lerp(b.scale,t),
                        a.yaw + (b.yaw - a.yaw)*t, roll = a.roll + (b.roll - a.roll)*t))
                }
                val sweep = RegionBarrier(steps.first(), steps.last(), RegionAction.KeepOutside())
                val probe = RegionProbe()
                var hits = 0
                repeat(400) { i ->
                    fun rnd() = rng.nextDouble(-2.0, 2.0)
                    c.reset(a.origin.x + rnd(), rnd(), rnd(), b.origin.x + rnd(), rnd(), rnd(), 0.0,0.0,0.0)
                    if (sweep.solve(c, i.toLong(), 0.1)) hits++
                    for (index in steps.indices) {
                        val t = index / 24.0
                        val x = c.ax + (c.bx - c.ax) * t
                        val y = c.ay + (c.by - c.ay) * t
                        val z = c.az + (c.bz - c.az) * t
                        for (n in listOf(-0.099, 0.0, 0.099)) {
                            assertFalse(steps[index].sample(x+n, y, z, probe))
                            assertFalse(steps[index].sample(x, y+n, z, probe))
                            assertFalse(steps[index].sample(x, y, z+n, probe))
                        }
                    }
                }
                assertTrue(hits > 30)
            }
        }
    }

    @Test fun historyUsesNewestTieFiniteDecayAndHardCuts() {
        fun path(mode: RegionCombine) = RegionTimeline(RegionField.builder(area,
            RegionAction.Advect(RegionVector.pathVelocity(2.0)))
            .history(RegionHistory(3, 0.1, 1.0, RegionFade.CONSTANT, mode, 1.0))
            .breakDistance(5.0).duration(24).build(), RegionSpace.WORLD)
        for (mode in RegionCombine.entries) {
            val p = path(mode)
            assertNull(p.advance(RegionPose.IDENTITY))
            assertNull(p.advance(RegionPose(v(0.05))))
            assertNotNull(p.advance(RegionPose(v(1.05))))
            val last = p.advance(RegionPose(v(1.05,1.0)))!!
            val probe = RegionProbe()
            assertTrue(last.vectorAt(0.0,0.0,0.0,1L,probe))
            val sum = when (mode) {
                RegionCombine.STRONGEST -> v(0.0,2.0)
                RegionCombine.SUM -> v(2.0,2.0)
                RegionCombine.CAPPED -> v(1.0,1.0).normalize()
            }
            assertEquals(sum.x, probe.dx, 1e-10)
            assertEquals(sum.y, probe.dy, 1e-10)
            repeat(2) { assertNotNull(p.advance(RegionPose(v(1.05,1.0)))) }
            assertNull(p.advance(RegionPose(v(1.05,1.0))))
            assertNotNull(p.advance(RegionPose(v(0.0))))
            assertNull(p.advance(RegionPose(v(6.0))))
            assertNotNull(p.advance(RegionPose(v(7.0))))
            p.reset()
            assertNull(p.advance(RegionPose(v(7.5))))
        }
    }

    @Test fun advectionPrecedesBlockQueriesWhileHardConstraintsRefuseConflictingModes() {
        val spec = one.copy(collision = RecipeCollision.SOLID)
        var last = Vec3.ZERO
        val runtime = RecipeRuntime(spec, true, world = ParticleWorld { _, _, to -> last = to; null })
        runtime.bind(drift.use())
        runtime.tick()
        runtime.tick()
        assertEquals(0.5, last.x)
        assertEquals(RegionSupport.SUPPORTED, spec.regionSupport(drift))
        assertEquals(RegionSupport.COLLISION, spec.regionSupport(wall))
        val animated = one.copy(phases = ParticleEmitterPhases(frame = mapOf("pos.x" to "1")))
        assertEquals(RegionSupport.FRAME_POSITION, animated.regionSupport(wall))
        val stretched = one.copy(visual = ParticleVisual().apply { alignVelocity = true })
        assertEquals(RegionSupport.SUPPORTED, stretched.regionSupport(wall))
        assertEquals(RegionSupport.VISUAL_EXTENT, stretched.regionSupport(wall.copy(action = RegionAction.KeepOutside())))
        assertEquals(RegionSupport.SHAPE, one.regionSupport(wall.copy(region = ParticleRegion.Capsule(v(0.0),v(1.0),0.5))))
        assertFailsWith<IllegalArgumentException> { RegionHistory(65) }
        assertFailsWith<IllegalArgumentException> { RegionAction.Advect(RegionVector.outward(1.0), Double.NaN) }
        assertFailsWith<IllegalArgumentException> { wall.copy(history = RegionHistory(2)) }
        assertFailsWith<IllegalArgumentException> { drift.copy(action = RegionAction.Acceleration(RegionVector.alongPath(1.0))) }
    }

    @Test fun parallelOutputsSeeCorrectionsBeforePublicationAndMatchSerialResults() {
        val n = RecipeMotionWorkers.MIN_SIZE + 77
        val recipe = ParticleRecipe(ParticleSampling.count(n), rate = n, maxAlive = n,
            birth = mapOf("pos.x" to "u * 12 - 6", "velocity.x" to "0.8"),
            motion = mapOf(
                "velocity.x" to "velocity.x * 0.85 + 0.01 + 0.02 * (initial.pos.x - pos.x)",
                "velocity.z" to "velocity.z * 0.8 + 0.003 * (0.8 * sin(time.s + seed.pos.y) - pos.z)",
            ))
        val input = listOf(drift.use(), force.use(), wall.use())
        val reference = RecipeRuntime(recipe,true)
        val actual = RecipeRuntime(recipe,true)
        reference.tick()
        actual.tick()
        val serial = reference.bind(*input.toTypedArray())
        val split = actual.bind(*input.toTypedArray())
        val output = DoubleArray(n)
        actual.enableRanges { rt, _, start, end ->
            for (i in start until end) output[i] = rt.particles[i].x
        }
        assertEquals(RecipeMotionWorkers.lanes, actual.motionLanes)
        repeat(4) {
            reference.tick()
            actual.tick()
            for (i in 0 until n) {
                val p = actual.particles[i]
                assertEquals(reference.particles[i].position, p.position)
                assertEquals(reference.particles[i].regs[Reg.VX], p.regs[Reg.VX])
                assertTrue(abs(p.x) >= 1.0)
                if (actual.motionLanes > 1) assertEquals(p.x, output[i])
            }
            for (i in input.indices) assertEquals(serial.stats(i,0), split.stats(i,0))
        }
    }
}
