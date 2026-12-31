@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.*
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.test.*

class RegionStoreTest {
    private val ids = listOf(UUID(1, 1), UUID(1, 2))
    private val spec = ParticleRecipe(ParticleSampling.count(3), rate = 3)
    private val runtimes = ids.associateWith { RecipeRuntime(spec, true).apply { tick() } }
    private val drift = RegionField(ParticleRegion.Sphere(Vec3.ZERO, 12.0),
        RegionAction.Advect(RegionVector.fixed(Vec3(0.0, 0.25, 0.0))))
    private val space = RegionSpace.WORLD
    private val pose = RegionPose.IDENTITY
    private fun store(owner: RegionOwner = RegionOwner.LOCAL) =
        RegionStore(owner, { runtimes[it]?.recipe }, runtimes::get)

    private fun RegionStore.tickAll() {
        advance { _, ex -> throw ex }
        for ((source, r) in runtimes) {
            r.regions = prepare(source, r.regions)
            r.tick()
            r.regions?.let { record(source, it, 10) }
        }
        finishTick()
    }

    @Test fun oneSampleAcrossTargetsPauseUpdateDurationAndRepeatClose() {
        val store = store()
        var calls = 0
        val handle = store.bind(ids + ids, space, "i != 1", drift, pose, tracker = { calls++; pose })
        store.tickAll()
        assertEquals(1, calls)
        assertEquals(RegionStats(4,4,0,20), handle.stats)
        for (r in runtimes.values) assertEquals(listOf(0.25, 0.0, 0.25), r.particles.map { it.y })
        handle.pause().pause()
        store.tickAll()
        assertEquals(1, calls)
        assertEquals(RegionStats.EMPTY, handle.stats)
        handle.resume().move(RegionPose(Vec3(16.0,0.0,0.0)))
        store.tickAll()
        assertEquals(0, handle.stats.candidates)
        handle.follow { calls++; pose }.update(drift.copy(durationTicks = 2))
        store.tickAll()
        assertEquals(2, calls)
        assertTrue(handle.active)
        store.detach(ids.first())
        store.tickAll()
        assertEquals(3, calls)
        assertEquals(2, handle.stats.hits)
        assertFalse(handle.active)
        handle.close()
        handle.close()
        assertFailsWith<IllegalStateException> { handle.resume() }
        assertNull(store.prepare(ids.last(), null))
    }

    @Test fun allChecksPrecedeRegistrationAndAnInvalidUpdatePreservesThePreviousField() {
        val store = store()
        val missing = UUID(2,0)
        assertEquals(RegionSupport.ENDED, store.support(ids + missing, drift, null))
        assertEquals(RegionSupport.EMPTY, store.support(emptyList(), drift, null))
        assertEquals(RegionSupport.PREDICATE, store.support(ids, drift, "missing_argument > 0"))
        assertFailsWith<IllegalArgumentException> { store.bind(ids + missing, space, null, drift, pose) }
        assertTrue(store.forSource(ids.first()).isEmpty())
        val link = store.bind(ids, space, null, drift, pose)
        val invalid = RegionField(ParticleRegion.Cylinder(Vec3.ZERO, Vec3.ZERO, 1.0), RegionAction.KeepOutside())
        assertFailsWith<IllegalArgumentException> { link.update(invalid) }
        assertSame(drift, link.field)
        repeat(RegionBatch.MAX_BINDINGS - 1) { store.bind(ids.takeLast(1), space, null, drift, pose) }
        assertEquals(RegionSupport.BUDGET, store.support(ids, drift, null))
        assertFailsWith<IllegalArgumentException> { store.bind(ids, space, null, drift, pose) }
        assertEquals(1, store.forSource(ids.first()).size)
        store.detach(ids.last())
        assertTrue(link.active)
        store.detach(ids.first())
        assertFalse(link.active)
        assertEquals(RegionSupport.SUPPORTED, store.support(ids, drift, null))
    }

    @Test fun budgetsChargeSamplesAcrossTargetsAndFreeThemOnClose() {
        val store = RegionStore(RegionOwner.SERVER, { spec })
        val targets = List(1024) { UUID(5, it.toLong()) }
        val path = drift.copy(history = RegionHistory(64))
        val link = store.bind(targets, space, null, path, pose)
        assertEquals(RegionSupport.BUDGET, store.support(ids, drift, null))
        link.update(drift)
        assertEquals(RegionSupport.SUPPORTED, store.support(ids, drift, null))
        val other = store.bind(ids, space, null, drift, pose)
        assertFailsWith<IllegalArgumentException> { link.update(path) }
        other.close()
        link.update(path)
        link.close()
        assertEquals(RegionSupport.SUPPORTED, store.support(targets, path, null))
    }

    @Test fun sharedPredicatesReserveTheEntireSelectionBeforePublishingAnyChunks() {
        val selection = "i % 2 == 0"
        val many = List(1025) { UUID(11, it.toLong()) }
        val budgets = mutableMapOf<UUID, Int>()
        val server = RegionStore(RegionOwner.SERVER, { spec }, serverLimit = { budgets[it] ?: 4096 })
        val sent = arrayListOf<RegionChange>()
        val first = many.take(1024)
        assertEquals(RegionSupport.BUDGET, server.support(many, null, selection))
        assertEquals(RegionSupport.BUDGET, server.support(many, drift, selection))
        assertFailsWith<IllegalArgumentException> {
            server.bind(many, space, selection, drift, pose) { _, change -> sent += change }
        }
        assertTrue(sent.isEmpty())
        assertTrue(server.forSource(many.first()).isEmpty())
        val link = server.bind(first + first, space, selection, drift, pose)
        assertEquals(RegionSupport.SUPPORTED, server.support(many, drift, null))
        assertEquals(RegionSupport.SUPPORTED, server.support(first, null, selection))
        assertEquals(RegionSupport.BUDGET, server.support(many.takeLast(1), drift, selection))
        assertFailsWith<IllegalArgumentException> { server.validateUpdate(first[0], spec, 4097) }
        server.validateUpdate(first[0], spec, 1024)
        assertEquals(RegionSupport.BUDGET, server.support(many.takeLast(1), drift, selection))
        server.detach(first.last())
        server.validateUpdate(first[0], spec, 8192)
        budgets[first[0]] = 8192
        server.commitLimit(first[0], 8192)
        assertEquals(RegionSupport.BUDGET, server.support(many.takeLast(1), drift, selection))
        link.close()
        budgets.clear()
        assertEquals(RegionSupport.SUPPORTED, server.support(first, drift, selection))
    }

    @Test fun serverPopulationBoundUsesEmissionWindowsCadenceAndEarlierGenerations() {
        val recipe = spec.copy(rate = 9, interval = 3, lifetime = 10)
        val short = RegionPopulation(recipe, false)
        assertEquals(36, short.maximum)
        assertEquals(3, RegionPopulation(recipe, true).maximum)
        assertEquals(9, RegionPopulation(recipe.copy(emitFromTick = 6, emitUntilTick = 7), false).maximum)
        assertEquals(5, RegionPopulation(recipe.copy(maxAlive = 5), false).maximum)
        val altered = RegionPopulation(recipe.copy(lifetime = 1, interval = 2, rate = 4), false, short)
        assertTrue(altered.maximum >= short.maximum)
        val far = recipe.copy(lifetime = -1, interval = 1_000_000)
        assertEquals(Int.MAX_VALUE, RegionPopulation(far, false).maximum)
        assertEquals(17, RegionPopulation(far.copy(maxAlive = 17), false).maximum)
        assertTrue(RegionPopulation(recipe.copy(spacing = 2.0), false).maximum >= 32 * 9 * 10)
        val dense = recipe.copy(rate = ParticleRecipe.MAX_RATE, lifetime = ParticleRecipe.MAX_LIFETIME)
        assertEquals(Int.MAX_VALUE, RegionPopulation(dense, false).maximum)
    }

    @Test fun plannedPopulationCoversLiveMembersAfterCadenceAndLifetimeChanges() {
        val random = kotlin.random.Random(2459)
        repeat(12) { run ->
            fun plan() = spec.copy(rate = random.nextInt(1, 10), interval = random.nextInt(1, 6),
                lifetime = if (run == 1) -1 else random.nextInt(1, 20),
                emitFromTick = random.nextInt(0, 4), emitUntilTick = if (run % 2 == 0) 36 else -1,
                maxAlive = random.nextInt(40, 190),
                spacing = if (run % 3 == 0) random.nextDouble(1.0, 32.0) else 0.0)
            val recipe = plan()
            val runtime = RecipeRuntime(recipe, false)
            var bound = RegionPopulation(recipe, false)
            repeat(48) { tick ->
                if (tick == 8 || tick == 21) {
                    val next = plan()
                    runtime.update(next)
                    bound = RegionPopulation(next, false, bound)
                }
                val x = if (tick % 4 < 2) 64.0 else 0.0
                runtime.tickInFrame(RecipeFrame(Vec3(x, 0.0, 0.0)))
                assertTrue(runtime.particleCount <= bound.maximum, "run=$run tick=$tick")
            }
        }
    }

    @Test fun chunkedReplicationAndResetNeverReselectReusedIds() {
        val store = store(RegionOwner.REPLICA)
        val link = store.bind(ids.take(1), space, "i == 2", drift, pose)
        assertSame(link, store.bind(ids + ids, space, "i == 2", drift, pose, id = link.id))
        assertSame(link, store.bind(ids, space, "i == 2", drift, pose, id = link.id))
        store.resetSelection(ids[0])
        store.tickAll()
        assertEquals(1, link.stats.hits)
        assertEquals(0.0, runtimes.getValue(ids.first()).particles[2].y)
        assertEquals(0.25, runtimes.getValue(ids.last()).particles[2].y)
        store.clear()
        assertFalse(link.active)
    }

    @Test fun trackerFailureAndReentrantCloseDoNotDropOtherSources() {
        val store = store()
        val good = store.bind(ids, space, null, drift, pose)
        val bad = store.bind(ids, space, null, drift, pose, tracker = { error("tracker") })
        val drop = store.bind(ids, space, null, drift, pose)
        drop.follow { drop.close(); pose }
        var failures = 0
        store.advance { id, _ -> assertEquals(bad.id, id); failures++ }
        assertEquals(1, failures)
        assertFalse(drop.active)
        assertFalse(bad.active)
        assertTrue(good.active)
        assertEquals(1, store.prepare(ids.first(), null)!!.uses.size)
    }

    @Test fun updatesAndControlsAreOrderedAndExpiredServerFieldsCancelOnce() {
        val log = arrayListOf<RegionChange>()
        val store = store(RegionOwner.SERVER)
        val link = store.bind(ids, space, null, drift, pose, tracker = { pose }) { _, change -> log += change }
        assertTrue(log.isEmpty())
        store.tickAll()
        link.move(pose.copy(origin = Vec3(1.0, 2.0, 3.0)))
        store.tickAll()
        link.pause().pause().resume()
        link.update(drift.copy(durationTicks = 1))
        store.tickAll()
        store.tickAll()
        assertFalse(link.active)
        assertEquals(listOf(RegionChange.ATTACH, RegionChange.MOVE, RegionChange.MOVE, RegionChange.MOVE,
            RegionChange.UPDATE, RegionChange.CLOSE), log)
    }

    @Test fun finiteEnvelopeCanRunWithoutHistoryAndLateAttachmentsUseCurrentPhase() {
        val field = RegionField.builder(drift.region, drift.action).duration(4).fade(RegionFade.LINEAR).build()
        val replica = store(RegionOwner.REPLICA)
        replica.bind(ids, space, null, field, pose, age = 2)
        repeat(4) { replica.tickAll() }
        assertEquals(0.1875, runtimes.values.first().particles.first().y)
        val random = drift.copy(action = RegionAction.Advect(RegionVector.fixed(Vec3(1.0,0.0,0.0)),
            weight = RegionWeight.FLAT.randomize(0.8, 73)))
        val step = RegionTimeline(random, space).advance(pose)!!
        fun sample(i: Long) = RegionProbe().also { step.vectorAt(0.0,0.0,0.0,i,it) }.dx
        assertEquals(sample(1), sample(1))
        assertNotEquals(sample(0), sample(1))
        assertTrue(sample(2) in 0.2..1.0)
        val capped = drift.copy(action = RegionAction.Advect(RegionVector.pathVelocity(1.0)),
            history = RegionHistory(2, maxSpeed = 1.25))
        val path = RegionTimeline(capped, space)
        path.advance(pose)
        val step2 = path.advance(RegionPose(Vec3(3.0,0.0,0.0)))!!
        val out = RegionProbe()
        assertTrue(step2.vectorAt(1.5,0.0,0.0,0,out))
        assertEquals(1.25, out.dx)
        assertFailsWith<IllegalArgumentException> { field.copy(durationTicks = 0) }
    }

    @Test fun onlyLosslessKicksReuseSegmentPayloads() {
        val original = RecipeSegmentImpulse(Vec3.ZERO, Vec3(2.0,0.0,0.0), 4.0,1.5,0.3,0.8,1.1)
        val kick = original.asKick()
        val local = RegionSpace.LOCAL
        assertEquals(original, kick.segmentOrNull(local, null))
        assertNull(kick.segmentOrNull(space, null))
        assertNull(kick.segmentOrNull(local, "true"))
        assertNull(kick.copy(weight = RegionWeight.FLAT).segmentOrNull(local, null))
        assertNull(kick.copy(vector = RegionVector.axis(1.0,0.5,40)).segmentOrNull(local,null))
        assertNull(kick.copy(vector = RegionVector.perpendicularOffset(-1.0)).segmentOrNull(local,null))
        assertNull(kick.copy(pose = RegionPose(Vec3(2.0,0.0,0.0))).segmentOrNull(local,null))
    }
}
