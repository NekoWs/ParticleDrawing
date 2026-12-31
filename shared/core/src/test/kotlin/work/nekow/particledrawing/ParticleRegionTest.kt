package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.*
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.pointset.PointSet
import kotlin.math.sqrt
import kotlin.test.*

class ParticleRegionTest {
    private val o = Vec3.ZERO
    private val end = Vec3(1.0, 0.0, 0.0)
    private val sample = listOf(o, end, Vec3(-0.5,0.0,0.0), Vec3(0.5,0.1,0.0), Vec3(0.5,1.0,0.0))

    @Test fun flatCapsuleBoxAndClosedPointQueryAreDistinct() {
        val points = PointSet(sample)
        assertEquals(listOf(0,3), points.indicesIn(ParticleRegion.cylinder(o,end,1.0)))
        assertEquals(listOf(0,1,2,3), points.indicesIn(ParticleRegion.capsule(o,end,1.0)))
        assertEquals(listOf(0,2,3), points.indicesIn(ParticleRegion.sphere(o,1.0)))
        assertEquals(listOf(0,2,3), points.indicesIn(ParticleRegion.capsule(o,o,1.0)))
        assertEquals(listOf(0,1,2,3,4), points.indicesNearSegment(o,end,1.0))
        assertEquals(emptyList(), points.indicesIn(ParticleRegion.cylinder(o,o,1.0)))
        val box = ParticleRegion.box(Vec3(-0.25,-0.5,-0.5),Vec3(0.25,0.5,0.5))
        assertEquals(listOf(1), points.indicesIn(box, RegionPose(end)))
        assertEquals(listOf(0,1,2,3), points.indicesIn(ParticleRegion.ellipsoid(o,Vec3(2.0,0.5,1.0))))
    }

    @Suppress("DEPRECATION")
    @Test fun reusableKicksCompileOnceAndEmptySegmentsNeverReadMembers() {
        val legacy = RecipeSegmentImpulse(o, o, 2.0, 0.1, 0.2, 0.05, 0.1)
        val kick = legacy.asKick()
        assertSame(kick, legacy.asKick())
        assertSame(kick.velocity(), kick.velocity())
        val never = object : AbstractList<RecipeRuntime.Particle>() {
            override val size get() = error("unexpected traversal")
            override fun get(index: Int) = error("unexpected access")
        }
        legacy.apply(never)
        val next = legacy.copy(end = end).asKick()
        assertNotSame(kick.velocity(), next.velocity())
        assertFalse(next.velocity().geometry.empty)
        assertEquals(0, next.velocity().apply(never, selected = LongArray(0)))
        assertEquals(next, next.copy())
        assertNotSame(next.velocity(), next.copy().velocity())
    }

    @Test fun normalsRemainFiniteNearTheCenterWhenSquaringWouldUnderflow() {
        val box = ParticleRegion.box(Vec3(-1.0, -2.0, -3.0), Vec3(1.0, 2.0, 3.0))
        val tiny = ParticleRegion.sphere(o, 1e-180)
        val inner = Vec3(1e-200, 0.0, 0.0)
        assertEquals(end, assertNotNull(box.sample(inner)).normal)
        assertEquals(end, assertNotNull(tiny.sample(inner)).normal)
        assertNotNull(tiny.sample(o))
        assertNull(tiny.sample(Vec3(1e-180, 0.0, 0.0)))
    }

    @Test fun scaledNormalIsInverseTransposeAndVelocityIsNotScaled() {
        val shape = ParticleRegion.sphere(o,1.0)
        val pose = RegionPose(Vec3(7.0,2.0,3.0),Vec3(2.0,1.0,1.0),roll=90.0)
        val point = Vec3(6.5,3.0,3.0)
        val hit = assertNotNull(shape.sample(point,pose))
        assertEquals(sqrt(0.5), hit.distance, 1e-14)
        assertEquals(-2.0/sqrt(5.0),hit.normal.x,1e-14)
        assertEquals(1.0/sqrt(5.0),hit.normal.y,1e-14)
        val bounds = shape.bounds(pose)
        assertEquals(4.0,bounds.max.y,1e-14)
        val sim = runtime(listOf(point))
        val kick = RegionVelocity(RegionKick(shape, RegionVector.outward(3.0), pose = pose))
        assertEquals(1,kick.apply(sim.particles))
        assertEquals(3.0,velocity(sim.particles.single()).length(),1e-12)
    }

    @Test fun explosionAtCenterHasAStableUnitDirectionAndUsesOriginalIds() {
        val sim = runtime(List(7) { o })
        val kick = RegionVelocity(RegionKick(ParticleRegion.sphere(o,4.0),RegionVector.outward(0.8),RegionWeight.smooth(0.6)))
        assertEquals(7, kick.apply(sim.particles))
        val first = sim.particles.map(::velocity)
        assertEquals(6, first.toSet().size)
        assertTrue(first.all { it.length() == 0.8 })
        assertEquals(2, kick.apply(sim.particles.reversed(),selected=longArrayOf(1,3)))
        for (i in first.indices) {
            assertEquals(first[i].scale(if (i == 1 || i == 3) 2.0 else 1.0), velocity(sim.particles[i]))
            assertEquals(o,sim.particles[i].position)
        }
    }

    @Test fun worldKickRotatesVelocityBackIntoTheSource() {
        val origin = Vec3(9.0,3.0,-4.0)
        val frame = RecipeFrame(origin, 90f, 0f, true)
        val sim = runtime(listOf(end), frame)
        val center = frame.position(1.0,0.0,0.0)
        val kick = RegionVelocity(RegionKick(ParticleRegion.sphere(center,0.1),RegionVector.fixed(end)))
        assertEquals(0,kick.apply(sim.particles))
        assertEquals(1,kick.apply(sim.particles,sim))
        assertTrue(frame.velocity(velocity(sim.particles.single())).distanceTo(end)<1e-6)
    }

    @Test fun compiledAndFilteredVelocityAgreeAtBothCapsWithArbitrarySignsAndSeeds() {
        val axial = RegionVector.axis(-0.25, 0.45, -72) + RegionVector.perpendicularOffset(-0.7)
        val ids = LongArray(sample.size) { it.toLong() }
        for (region in listOf(ParticleRegion.cylinder(o, end, 1.0), ParticleRegion.capsule(o, end, 1.0),
                ParticleRegion.capsule(o, o, 1.0))) {
            for (weight in listOf(RegionWeight.FLAT, RegionWeight.quadratic(), RegionWeight.smooth(0.1))) {
                val shift = RegionPose(Vec3(0.125, -0.125, 0.25))
                val impulse = RegionVelocity(RegionKick(region, axial, weight, shift))
                val a = runtime(sample)
                val b = runtime(sample)
                repeat(3) {
                    assertEquals(impulse.apply(a.particles), impulse.apply(b.particles, selected = ids))
                    a.tick()
                    b.tick()
                    for (i in sample.indices) assertContentEquals(a.particles[i].regs, b.particles[i].regs)
                }
            }
        }
    }

    @Test fun invalidDescriptionsFailBeforeTheyTouchParticles() {
        assertFailsWith<IllegalArgumentException> { RegionPose(o, Vec3(1.0,0.0,1.0)) }
        assertFailsWith<IllegalArgumentException> { RegionPose(o, yaw = Double.NaN) }
        assertFailsWith<IllegalArgumentException> { ParticleRegion.capsule(o,end,Double.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { RegionKick(ParticleRegion.sphere(o,1.0),RegionVector.axis(1.0)) }
        assertFailsWith<IllegalArgumentException> {
            RegionKick(ParticleRegion.sphere(o,1.0),RegionVector.outward(1.0), RegionWeight.smooth(1.0))
        }
    }

    private fun runtime(points: List<Vec3>, space: RecipeFrame = RecipeFrame.IDENTITY) =
        RecipeRuntime(ParticleRecipe(ParticleSampling.points(points), rate=points.size, maxAlive=points.size, lifetime=8), true)
            .also { it.tickInFrame(space) }

    private fun velocity(p: RecipeRuntime.Particle) = Vec3(p.regs[Reg.VX],p.regs[Reg.VY],p.regs[Reg.VZ])
}
