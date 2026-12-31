package work.nekow.particledrawing

import net.minecraft.client.renderer.culling.Frustum
import org.joml.Matrix4f
import work.nekow.particledrawing.core.client.ParticleInstanceDraws
import work.nekow.particledrawing.animation.recipe.ParticleEmitterBlock
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RecipeMotionWorkers
import work.nekow.particledrawing.animation.recipe.RegionBatch
import work.nekow.particledrawing.animation.recipe.RegionTimeline
import work.nekow.particledrawing.animation.recipe.RegionUse
import work.nekow.particledrawing.api.ParticleRegion
import work.nekow.particledrawing.api.RegionAction
import work.nekow.particledrawing.api.RegionField
import work.nekow.particledrawing.api.RegionPose
import work.nekow.particledrawing.api.RegionSpace
import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.core.client.ParticleSample
import work.nekow.particledrawing.core.client.RecipeInstances
import work.nekow.particledrawing.core.client.RecipeInstanceSet
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.test.*

class RecipeInstancesTest {
    @Test fun pageBoundsIncludeBothEndpointsAllMembersAndResetWhenReused() {
        val bounds = ParticleInstanceDraws.Bounds()
        val frustum = Frustum(Matrix4f(), Matrix4f())
        val point = ParticleInstanceDraws.Sample()
        fun include(from: Double, to: Double, first: Boolean, size: Float = 0.1f) {
            point.width0 = size
            point.from.set(from, 0.0, 0.0)
            point.to.set(to, 0.0, 0.0)
            bounds.include(point, first)
        }
        include(7.0, 4.0, true)
        assertFalse(bounds.visible(frustum))
        include(0.0, 7.0, false)
        assertTrue(bounds.visible(frustum))
        include(-7.0, 0.0, true)
        assertTrue(bounds.visible(frustum))
        include(7.0, -7.0, true)
        assertTrue(bounds.visible(frustum))
        include(7.0, 7.0, true)
        assertFalse(bounds.visible(frustum))
        include(7.0, 7.0, true, 9f)
        assertTrue(bounds.visible(frustum))
        point.width1 = 9f
        include(7.0, 7.0, true, 0f)
        assertTrue(bounds.visible(frustum))
        point.width1 = 0f
        include(-1.25, -1.25, true, 0f)
        assertTrue(bounds.visible(frustum))
    }


    private val anchor = RecipeAnchor(Vec3.ZERO)
    private val template = ParticleRecipe(
        seeds = ParticleSampling.count(19), rate = 19, lifetime = -1, emitUntilTick = 1,
        birth = mapOf("scale" to "1.25 + u", "color.r" to "u", "pos.x" to "i * 2"),
        motion = mapOf("velocity.x" to "1 + i", "velocity.z" to "2.5"),
        visual = ParticleVisual().glowing(true),
    )

    private fun instances(runtime: RecipeRuntime): RecipeInstances {
        runtime.tick()
        assertTrue(RecipeInstances.supports(runtime, anchor))
        var index = 0L
        return assertNotNull(RecipeInstances.create(UUID(1, 2), runtime, 17L) { UUID(2, index++) })
    }

    @Test fun projectedStartsFollowOriginalIndicesAcrossCompactionAndParallelPublication() {
        val count = RecipeMotionWorkers.MIN_SIZE + 82
        val r = RecipeRuntime(template.copy(seeds = ParticleSampling.count(count), rate = count,
            maxAlive = count, birth = mapOf("pos.x" to "i - 4100"),
            motion = mapOf(
                "velocity.y" to "velocity.y * 0.8 + 0.5 + 0.03 * (initial.pos.y - pos.y)",
                "velocity.z" to "velocity.z * 0.8 + 0.03 * (0.8 * sin(time.s + seed.pos.y) - pos.z)",
            )), false)
        val batch = instances(r)
        val id = batch.ids[4100]
        assertEquals(2, r.edit("i == 0 || i == 4099", emptyMap(), true))
        assertTrue(batch.compact(r))
        val solid = RegionField(ParticleRegion.Sphere(Vec3.ZERO, 0.8), RegionAction.KeepOutside())
        val step = RegionTimeline(solid, RegionSpace.WORLD).advance(RegionPose.IDENTITY)!!
        r.regions = RegionBatch().apply { configure(listOf(RegionUse(step))) }
        assertTrue(RecipeInstances.supports(r, anchor))
        r.enableRanges(batch)
        assertEquals("compiled", r.motionBackend)
        r.tick()
        assertTrue(batch.advance(r))
        val slot = batch.indexOf(id)
        assertEquals(4098, slot)
        assertEquals(4100L, batch.members[slot].index)
        assertEquals(count - 2, batch.directCount)
        val start = batch.position(slot, batch.from)
        val end = batch.position(slot)
        assertTrue(start.x > 0.94)
        assertEquals(0.0, start.y)
        assertEquals(0.5, end.y)
        assertEquals(start.x, end.x)
        assertEquals(r.particles[slot].position, Vec3(end.x, end.y, end.z))
        assertEquals(-2.0, batch.position(slot - 1, batch.from).x)
        assertEquals(1.0, batch.position(slot + 1, batch.from).x)
        val old = batch.from.copyOf()
        assertTrue(batch.advance(r, tick = false))
        assertContentEquals(old, batch.from)
    }

    @Test
    fun observationRetainsIdScaleColorAndBothInterpolationEndpoints() {
        val runtime = RecipeRuntime(template, false)
        val batch = instances(runtime)
        val streams = RecipeInstanceSet()
        streams.attach(batch)
        assertEquals(19, streams.count)
        assertEquals(0L, streams.revision)
        streams.admitted(17L)
        assertEquals(1L, streams.revision)
        runtime.tick()
        assertTrue(batch.advance(runtime))
        for (partial in listOf(0f, 0.25f, 0.5f, 1f)) {
            var seen = 0
            batch.visit(partial, ParticleSample()) { sample ->
                val i = seen++
                val p = runtime.particles[i]
                val id = UUID(2, i.toLong())
                assertEquals(id, sample.id)
                assertSame(batch, streams.find(id))
                assertEquals(i, batch.indexOf(id))
                assertEquals(i * 2.0 + (1 + i) * partial, sample.x)
                assertEquals(2.5 * partial, sample.z)
                assertEquals(p.regs[Reg.SC].toFloat(), sample.scaleX)
                assertEquals(sample.scaleX, sample.scaleY)
                assertEquals(1f, sample.scaleZ)
                assertTrue(sample.glowing)
                val snapshot = batch.snapshot(i)
                assertEquals(p.x, snapshot.position.x)
                assertEquals(p.regs[Reg.R].toFloat(), snapshot.r)
            }
            assertEquals(19, seen)
        }
        streams.detach(batch)
        assertEquals(0, streams.count)
        assertNull(streams.find(batch.ids.first()))
    }

    @Test
    fun aFailedFrameNeverPartiallyOverwritesTheLastDrawableFrame() {
        val runtime = RecipeRuntime(template, false)
        val batch = instances(runtime)
        runtime.tick()
        assertTrue(batch.advance(runtime))
        val before = batch.from.copyOf()
        val after = batch.to.copyOf()
        runtime.tick()
        runtime.particles.first().regs[Reg.A] = 0.25
        runtime.particles.last().regs[Reg.X] = Double.NaN
        assertFalse(batch.advance(runtime))
        assertEquals(0, batch.transferCount)
        assertContentEquals(before, batch.from)
        assertContentEquals(after, batch.to)
        runtime.edit("i == 4", emptyMap(), true)
        assertFalse(batch.advance(runtime))
        assertContentEquals(before, batch.from)
        assertContentEquals(after, batch.to)
    }

    @Test
    fun oneShotEditsPublishColorAndScaleOncePerEngineTickAndSettleOnTheNext() {
        val runtime = RecipeRuntime(template.copy(motion = emptyMap()), false)
        val batch = instances(runtime)
        val initial = batch.appearance.copyOf()
        val ids = batch.ids.copyOf()
        assertNull(batch.previousAppearance)
        fun change(target: Int, r: String, scale: String) {
            assertEquals(1, runtime.edit("i == $target", mapOf("color.r" to r, "scale" to scale), false))
            assertTrue(batch.advance(runtime, tick = false, sequence = 10))
            assertTrue(batch.dirty)
            assertContentEquals(initial, batch.previousAppearance)
        }
        change(18, "0.6", "0.35")
        val cached = assertNotNull(batch.previousAppearance)
        change(1, "0.1", "0.0")
        change(18, "0.125", "2.0")
        assertSame(cached, batch.previousAppearanceAt(10))
        assertNull(batch.previousAppearanceAt(11))
        assertEquals(0.125f, batch.snapshot(18).r)
        assertEquals(2f, batch.snapshot(18).scale)
        assertEquals(0f, batch.snapshot(1).scale)
        assertContentEquals(ids, batch.ids)
        assertTrue(batch.advance(runtime, sequence = 10))
        assertSame(cached, batch.previousAppearance)
        runtime.tick()
        assertTrue(batch.advance(runtime, sequence = 11))
        assertTrue(batch.dirty)
        assertNull(batch.previousAppearance)
        runtime.tick()
        assertTrue(batch.advance(runtime, sequence = 12))
        assertFalse(batch.dirty)
        val last = batch.appearance.copyOf()
        runtime.edit("i == 9", mapOf("color.g" to "0.25"), false)
        assertTrue(batch.advance(runtime, tick = false, sequence = 12))
        assertSame(cached, batch.previousAppearance)
        assertContentEquals(last, batch.previousAppearance)
        assertEquals(0.25f, batch.snapshot(9).g)
    }

    @Test
    fun anInvalidTailCannotPublishEarlierColorsOrPosition() {
        val runtime = RecipeRuntime(template, false)
        val batch = instances(runtime)
        val prior = batch.appearance.copyOf()
        runtime.edit("i == 2", mapOf("color.b" to "0.625"), false)
        val tail = runtime.particles.last().x
        runtime.particles.last().regs[Reg.X] = Double.NaN
        assertFalse(batch.advance(runtime))
        assertFalse(batch.advance(runtime, tick = false))
        assertContentEquals(prior, batch.appearance)
        assertNull(batch.previousAppearance)
        runtime.particles.last().regs[Reg.X] = tail
        assertTrue(batch.advance(runtime, tick = false))
        assertContentEquals(prior, batch.previousAppearance)
        assertEquals(0.625f, batch.snapshot(2).b)
    }

    @Test
    fun isolatedSizeAndColorChangesInterpolateWithoutMovementThenSettle() {
        val runtime = RecipeRuntime(template.copy(motion = emptyMap()), false)
        val batch = instances(runtime)
        val before = batch.appearance.copyOf()
        assertEquals(0, runtime.motionWhere("i < 0", mapOf("scale" to "3")))
        runtime.tick()
        assertTrue(batch.advance(runtime))
        assertFalse(batch.dirty)
        assertNull(batch.previousAppearance)
        assertEquals(2, runtime.motionWhere("i == 0 || i == 18", mapOf("scale" to "scale + 2")))
        runtime.tick()
        assertTrue(batch.advance(runtime, sequence = 100))
        assertTrue(batch.dirty)
        assertContentEquals(before, batch.previousAppearanceAt(100))
        assertContentEquals(batch.from, batch.to)
        assertEquals(3.25f, batch.snapshot(0).scale)
        for (fraction in listOf(0f, 0.25f, 0.5f, 1f)) {
            var i = 0
            batch.visit(fraction, ParticleSample()) {
                val offset = if (i == 0 || i == 18) 2f * fraction else 0f
                assertEquals(before[4 * i + 3] + offset, it.scaleX)
                assertEquals(it.scaleX, it.scaleY)
                i++
            }
        }
        runtime.edit("i == 0", mapOf("scale" to "7", "color.r" to "0.7", "pos.z" to "1"), false)
        assertTrue(batch.advance(runtime, tick = false, sequence = 100))
        runtime.edit("i == 0", mapOf("color.b" to "0"), false)
        assertTrue(batch.advance(runtime, tick = false, sequence = 100))
        assertContentEquals(before, batch.previousAppearanceAt(100))
        assertEquals(0.0, batch.from[2])
        assertEquals(1.0, batch.to[2])
        assertEquals(7f, batch.snapshot(0).scale)
        assertEquals(0.7f, batch.snapshot(0).r)
        runtime.motionWhere("true", null)
        runtime.tick()
        assertTrue(batch.advance(runtime, sequence = 105))
        assertNull(batch.previousAppearance)
        assertContentEquals(batch.from, batch.to)
        assertTrue(batch.dirty)
        runtime.tick()
        assertTrue(batch.advance(runtime, sequence = 106))
        assertFalse(batch.dirty)
        runtime.motionWhere("i == 0", mapOf("color.g" to "0.25"))
        runtime.tick()
        assertTrue(batch.advance(runtime, sequence = 107))
        assertTrue(batch.dirty)
        assertEquals(0.25f, batch.snapshot(0).g)
        assertEquals(1f, checkNotNull(batch.previousAppearance)[1])
        repeat(2) {
            runtime.tick()
            assertTrue(batch.advance(runtime, sequence = 108L + it))
            assertEquals(it == 0, batch.dirty)
        }
    }

    @Test
    fun disjointEditsDoNotReplayValuesFromOlderStagingRanges() {
        val spec = template.copy(motion = mapOf("scale" to "scale + 1"))
        val runtime = RecipeRuntime(spec, false)
        val batch = instances(runtime)
        val before = batch.appearance.copyOf()
        runtime.edit("i == 7", mapOf("color.b" to "0.875"), false)
        assertTrue(batch.advance(runtime, tick = false, sequence = 8))
        runtime.tick()
        assertTrue(batch.advance(runtime, sequence = 8))
        assertContentEquals(before, batch.previousAppearanceAt(8))
        assertEquals(0.875f, batch.snapshot(7).b)
        runtime.edit("i == 7", mapOf("color.b" to "0.25"), false)
        assertTrue(batch.advance(runtime, tick = false, sequence = 9))
        runtime.edit("i == 0 || i == 18", mapOf("color.g" to "0"), false)
        assertTrue(batch.advance(runtime, tick = false, sequence = 9))
        assertEquals(0.25f, batch.snapshot(7).b)
        assertEquals(0.875f, checkNotNull(batch.previousAppearanceAt(9))[4 * 7 + 2])
        assertNull(batch.previousAppearanceAt(10))
    }

    @Test
    fun stationaryBatchesStopUploadingAfterTheLastMovingPair() {
        val runtime = RecipeRuntime(template.copy(motion = mapOf("pos.x" to "17")), false)
        val batch = instances(runtime)
        repeat(4) { n ->
            runtime.tick()
            assertTrue(batch.advance(runtime))
            assertEquals(n < 2, batch.dirty)
        }
        assertContentEquals(batch.from, batch.to)
    }

    @Test
    fun blockBurstsWithBirthOnlyAppearanceAreEligibleButFrameFormulasStayOnBridges() {
        fun candidate(frame: String): Boolean {
            val plan = ParticleEmitterBlock.parse(
                "{ emit burst count 1029; life 60 ticks; init { pos.x = sample.u * 4; } look { glow normal; } $frame }"
            )
            val runtime = RecipeRuntime(plan.toRecipe(), plan.burst)
            return RecipeInstances.supports(runtime, anchor)
        }
        assertTrue(candidate(""))
        assertFalse(candidate("frame { scale = 0.75; }"))
    }

    @Test
    fun unsafeSourcesRetainIndividualBridges() {
        val original = RecipeRuntime(template, false)
        assertFalse(RecipeInstances.supports(original, anchor.copy(entityId = 2)))
        for (recipe in listOf(
            template.copy(follow = true),
            template.copy(simulationRange = 48.0),
            template.copy(emitUntilTick = -1),
            template.copy(kill = "i == 7"),
            template.copy(visual = ParticleVisual().glowing(true).additive(true)),
        )) assertFalse(RecipeInstances.supports(RecipeRuntime(recipe, false), anchor))
        for (birth in listOf(mapOf("color.a" to "0.8"), mapOf("light" to "3"))) {
            val runtime = RecipeRuntime(template.copy(birth = birth), false)
            runtime.tick()
            assertNull(RecipeInstances.create(UUID(1, 3), runtime, 0, UUID::randomUUID))
        }
    }

    @Test
    fun motionOverridesAndSameTickEditsKeepTheOriginalSlotsAndInterpolation() {
        val n = 16_401
        val spec = template.copy(
            seeds = ParticleSampling.count(n), maxAlive = n, rate = n,
            variables = mapOf("east" to 0.25),
            motion = mapOf(
                "velocity.x" to "velocity.x * 0.8 + 0.03 * (seed.pos.x + east - pos.x)",
                "velocity.z" to "velocity.z * 0.8 + 0.03 * (0.8 * sin(time.s + seed.pos.y) - pos.z)",
            ),
        )
        val runtime = RecipeRuntime(spec, false)
        val reference = RecipeRuntime(spec, false)
        val batch = instances(runtime)
        val regular = instances(reference)
        val original = batch.ids.copyOf()
        runtime.enableRanges(batch)
        val lanes = runtime.motionLanes
        assertEquals("compiled", runtime.motionBackend)
        val both = listOf(runtime, reference)
        fun compare(tick: Boolean) {
            assertTrue(batch.advance(runtime, tick))
            assertTrue(regular.advance(reference, tick))
            assertContentEquals(original, batch.ids)
            assertContentEquals(regular.from, batch.from)
            assertContentEquals(regular.to, batch.to)
        }
        fun step() {
            for (r in both) r.tick()
            compare(true)
        }
        step()
        for (r in both) assertEquals(1, r.edit("i == n - 1", mapOf("color.g" to "0.125", "scale" to "1.75"), false))
        compare(false)
        assertEquals(0.125f, batch.snapshot(n - 1).g)
        assertContentEquals(regular.previousAppearance, batch.previousAppearance)
        step()
        assertNull(batch.previousAppearance)
        assertContentEquals(regular.appearance, batch.appearance)
        val before = batch.to.copyOf()
        // 不等下一刻，末段成员的编辑也要立即生效。
        for (r in both) assertEquals(1, r.edit("i == n - 1", mapOf("pos.x" to "-3", "velocity.y" to "4"), false))
        compare(false)
        assertContentEquals(before, batch.from)
        assertEquals(-3.0, batch.position(n - 1).x)
        for (r in both) assertEquals(1, r.edit("i == 0", mapOf("pos.z" to "2"), false))
        compare(false)
        assertEquals(2.0, batch.position(0).z)
        assertEquals(-3.0, batch.position(n - 1, batch.from).x)

        val selected = "i == 0 || i == 4100 || i == n - 1"
        for (r in both) {
            assertEquals(3, r.motionWhere(selected, mapOf("pos.y" to "east + 3")))
            assertTrue(r.rebindVariables(mapOf("east" to 4.0)))
        }
        assertEquals(1, runtime.motionLanes)
        assertEquals("compiled", runtime.motionBackend)
        repeat(3) { step() }
        assertEquals(3.25, batch.position(4100).y)
        for (r in both) assertEquals(1, r.motionWhere("i == 4100", null))
        step()
        assertEquals(1, runtime.motionLanes)
        for (r in both) assertEquals(n, r.motionWhere("true", null))
        assertEquals(lanes, runtime.motionLanes)
        step()
        runtime.disableRanges()
    }

    @Test
    fun replacementPreparesAllSelectionsBeforeSwitchingNonEmptyTargets() {
        val runtime = RecipeRuntime(template, false)
        runtime.tick()
        val empty = runtime.prepareEdit("i < 0", emptyMap(), true) { fail("empty selection") }
        assertEquals(0, empty())
        var observed = 0
        val remove = runtime.prepareEdit("i == 3 || i == 5", emptyMap(), true) {
            observed++
            assertEquals(19, runtime.particles.size)
            assertTrue(runtime.particles.all { it.alive })
        }
        assertEquals(0, observed)
        assertEquals(2, remove())
        assertEquals(1, observed)
        assertEquals(17, runtime.particles.size)
    }

    @Test
    fun persistentWorldAndNeighbourInputsCannotRemainInTheIndependentBatch() {
        val runtime = RecipeRuntime(template, false)
        runtime.tick()
        assertTrue(runtime.independentMotion)
        for (input in listOf("world.blockLight", "neighbor.velocity.x")) {
            assertEquals(1, runtime.motionWhere("i == 2", mapOf("pos.x" to input)))
            assertFalse(runtime.independentMotion)
            assertEquals(1, runtime.motionWhere("i == 2", null))
            assertTrue(runtime.independentMotion)
        }
        runtime.motionWhere("i == 3", mapOf("velocity.x" to "world.blockLight"))
        runtime.edit("i == 3", emptyMap(), true)
        assertTrue(runtime.independentMotion)
    }

    @Test
    fun generatedMotionPublishesEverySliceOrLeavesTheLastEndpointsIntact() {
        val n = 16_401
        val motion = linkedMapOf(
            "velocity.x" to "velocity.x * 0.9 + sin(age + u + dxShift) + i / n",
            "velocity.y" to "velocity.y + 0.125 + cos(i + t * 0.01) * 0.05",
            "velocity.z" to "velocity.z * 0.25 + sample.u * 0.001",
            "scale" to "sample.u*(1+.24*sin(time.s*2.1+sample.u*5))",
            "color.r" to ".50+.35*sin(time.s*1.3+sample.u*4)",
            "color.g" to ".55+.28*sin(time.s*1.7+sample.u*3)",
            "color.b" to ".68+.24*sin(time.s*1.1+sample.u*6)",
        )
        val recipe = template.copy(
            seeds = ParticleSampling.count(n), rate = n, maxAlive = n, variables = mapOf("dxShift" to 0.3),
            motion = motion,
        )
        val serial = RecipeRuntime(recipe, true)
        val split = RecipeRuntime(recipe, true)
        val actual = instances(split)
        val expected = instances(serial)
        split.enableRanges(actual)
        assertEquals("compiled", split.motionBackend)
        repeat(6) { tick ->
            if (tick == 2) {
                assertTrue(split.rebindVariables(mapOf("dxShift" to 1.25)))
                serial.update(recipe.copy(variables = mapOf("dxShift" to 1.25)))
            }
            if (tick == 4) {
                for (runtime in listOf(split, serial)) runtime.update(recipe)
            }
            serial.tick()
            split.tick()
            assertTrue(actual.advance(split))
            assertTrue(expected.advance(serial))
            assertContentEquals(expected.from, actual.from)
            assertContentEquals(expected.to, actual.to)
            assertContentEquals(expected.appearance, actual.appearance)
            assertContentEquals(expected.previousAppearance, actual.previousAppearance)
            assertNotNull(actual.previousAppearance)
            assertTrue(actual.dirty)
            for (i in listOf(0, 4100, 4101, n / 2, n - 1)) {
                val p = serial.particles[i].regs
                for ((channel, reg) in listOf(Reg.R, Reg.G, Reg.B, Reg.SC).withIndex()) {
                    assertEquals(p[reg].toFloat(), actual.appearance[4 * i + channel])
                }
            }
        }
        val colors = actual.appearance.copyOf()
        val start = actual.previousAppearance?.copyOf()
        val before = actual.from.copyOf()
        val after = actual.to.copyOf()
        split.update(recipe.copy(motion = motion + ("pos.x" to "pos.x + clamp(i - (n - 2), 0, 1) * 1e45")))
        split.tick()
        assertFalse(actual.advance(split))
        assertContentEquals(before, actual.from)
        assertContentEquals(after, actual.to)
        assertContentEquals(colors, actual.appearance)
        assertContentEquals(start, actual.previousAppearance)
        split.disableRanges()
        assertEquals(1, split.motionLanes)
    }

    @Test
    fun parallelTailAndDistantSlotsTransferAfterValidationAndOnlyRejoinOnceOpaque() {
        val n = 16_401
        val recipe = template.copy(seeds = ParticleSampling.count(n), rate = n, maxAlive = n,
            motion = mapOf("color.r" to "0.25", "color.a" to "1 - clamp(i - (n - 2), 0, 1) * 0.5"))
        val runtime = RecipeRuntime(recipe, true)
        val batch = instances(runtime)
        val active = RecipeInstanceSet()
        active.attach(batch)
        runtime.enableRanges(batch)
        runtime.tick()
        assertTrue(batch.advance(runtime))
        assertEquals(1, batch.transferCount)
        val last = batch.ids[n - 1]
        batch.forEachTransfer {
            assertEquals(n - 1, it)
            assertEquals(0.25f, batch.snapshot(0).r)
            active.separate(batch, it, temporary = true)
        }
        assertNull(active.find(last))
        runtime.edit("i == 0 || i == 127 || i == 128 || i == 8191 || i == 8192",
            mapOf("color.a" to "0.5"), false)
        assertTrue(batch.advance(runtime, tick = false))
        assertEquals(5, batch.transferCount)
        batch.forEachTransfer { active.separate(batch, it, temporary = true) }
        assertEquals(n - 6, active.count)
        val ids = mutableSetOf<UUID>()
        batch.visit(0.5f, ParticleSample()) { assertTrue(ids.add(it.id)) }
        assertEquals(n - 6, ids.size)
        assertFalse(last in ids)
        assertEquals(-1, batch.ready(last, true, 10L))
        assertEquals(-1, batch.ready(last, true, 10L))
        assertEquals(-1, batch.ready(last, false, 11L))
        assertEquals(-1, batch.ready(last, true, 13L))
        assertEquals(n - 1, batch.ready(last, true, 14L))
        active.rejoin(batch, n - 1)
        assertSame(batch, active.find(last))
        active.pin(batch.ids[0])
        assertEquals(-1, batch.ready(batch.ids[0], true, 20L))
        assertEquals(-1, batch.ready(batch.ids[0], true, 22L))
        assertEquals(n - 5, active.count)
        active.detach(batch)
        assertEquals(0, active.count)
        runtime.disableRanges()
    }

    @Test
    fun compactMovesBothEndpointsAndOnlyDeletesSelectedIds() {
        val runtime = RecipeRuntime(template, false)
        val batch = instances(runtime)
        val active = RecipeInstanceSet()
        active.attach(batch)
        val original = batch.ids.copyOf()
        assertSame(batch, active.find(original.last()))
        runtime.tick()
        runtime.edit("i < 4", mapOf("color.a" to "0.5", "scale" to "4", "color.r" to "0.125"), false)
        assertTrue(batch.advance(runtime))
        batch.forEachTransfer { active.separate(batch, it, temporary = true) }
        val start = batch.from.copyOf()
        val end = batch.to.copyOf()
        val prior = assertNotNull(batch.previousAppearance).copyOf()
        val current = batch.appearance.copyOf()
        assertEquals(5, runtime.edit("i == 0 || i == 2 || i == 4 || i == 8 || i == 18", emptyMap(), true))
        assertTrue(active.compact(batch, runtime))
        assertTrue(batch.advance(runtime, tick = false))
        assertEquals(14, batch.size)
        assertEquals(12, active.count)
        for ((slot, p) in runtime.particles.withIndex()) {
            val i = p.index.toInt()
            assertSame(p, batch.members[slot])
            assertEquals(original[i], batch.ids[slot])
            assertEquals(if (i < 4) -1 else slot, batch.indexOf(original[i]))
            for (k in 0..2) {
                assertEquals(start[3 * i + k], batch.from[3 * slot + k])
                assertEquals(end[3 * i + k], batch.to[3 * slot + k])
            }
            for (k in 0..3) {
                assertEquals(prior[4 * i + k], batch.previousAppearance!![4 * slot + k])
                assertEquals(current[4 * i + k], batch.appearance[4 * slot + k])
            }
        }
        for (i in listOf(0, 2, 4, 8, 18)) assertNull(active.find(original[i]))
        assertEquals(-1, batch.ready(original[3], true, 7))
        assertEquals(1, batch.ready(original[3], true, 8))
        active.rejoin(batch, 1)
        assertEquals(13, active.count)
        active.detach(batch)
        assertEquals(0, active.count)
    }

    @Test
    fun mixedBirthCanTemporarilyTransferEverySlotWithoutLosingItsOwner() {
        val runtime = RecipeRuntime(template.copy(birth = mapOf("color.a" to "0.5 + 0.5 * clamp(i, 0, 1)")), true)
        val batch = instances(runtime)
        val active = RecipeInstanceSet()
        active.attach(batch)
        assertEquals(1, batch.transferCount)
        batch.forEachTransfer { active.separate(batch, it, temporary = true) }
        runtime.edit("true", mapOf("color.a" to "0.5"), false)
        assertTrue(batch.advance(runtime, tick = false))
        assertEquals(18, batch.transferCount)
        batch.forEachTransfer { active.separate(batch, it, temporary = true) }
        assertEquals(0, active.count)
        assertSame(batch, active.batches.single())
        runtime.edit("true", mapOf("color.a" to "1"), false)
        runtime.tick()
        assertTrue(batch.advance(runtime))
        for (i in 0 until batch.size) {
            assertEquals(-1, batch.ready(batch.ids[i], true, 6))
            active.rejoin(batch, batch.ready(batch.ids[i], true, 7))
        }
        assertEquals(19, active.count)
        assertEquals(19, batch.directCount)
    }
}
