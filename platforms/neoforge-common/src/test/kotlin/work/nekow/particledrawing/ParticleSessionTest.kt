package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleBudget
import work.nekow.particledrawing.core.server.ParticleStore
import work.nekow.particledrawing.core.server.ParticleTasks
import work.nekow.particledrawing.core.server.ProgramCompletions
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParticleSessionTest {
    private val world = UUID.randomUUID()
    private val id = UUID.randomUUID()

    @Test
    fun scheduledBirthAndCompletionAreOwnedByTheirSessionEvenInTheSameDimension() {
        val local = ParticleTasks()
        val shared = ParticleTasks()
        val events = mutableListOf<String>()
        val localEnd = ProgramCompletions(local) { _, _ -> events.add("local-retire") }
        val sharedEnd = ProgramCompletions(shared) { _, _ -> events.add("shared-retire") }
        local.scheduleOwned(world, 2, id) { events.add("local-birth") }
        shared.scheduleOwned(world, 2, id) { events.add("shared-birth") }
        localEnd.onComplete(id, world, 3) { events.add("local-done") }
        sharedEnd.onComplete(id, world, 3) { events.add("shared-done") }
        localEnd.retire(id, world, 1, 3)
        sharedEnd.retire(id, world, 1, 3)
        localEnd.rescheduleFallback(id, 5)
        assertEquals(2, local.pendingCount())
        repeat(3) { local.tick() }
        assertFalse(localEnd.isDue(id, world))
        assertFalse(sharedEnd.isDue(id, world))
        repeat(2) { local.tick() }
        assertTrue(localEnd.isDue(id, world))
        localEnd.complete(id)
        localEnd.complete(id)
        local.tick()
        assertEquals(listOf("local-birth", "local-done", "local-retire"), events)
        assertEquals(0, local.pendingCount())
        local.clearAll()
        localEnd.clearAll()
        assertTrue(shared.hasOwner(id))
        assertEquals(0L, shared.currentTick())
        repeat(24) { shared.tick() }
        assertEquals(listOf("shared-birth", "shared-done", "shared-retire"), events.takeLast(3))
        assertEquals(0, shared.pendingCount())
    }

    @Test
    fun pendingParticlesAndReservationsCannotOutliveTheGroupOrMoveToAnUnknownGroup() {
        val tasks = ParticleTasks()
        val store = ParticleStore(tasks, { false }) { 10 - it }
        val group = store.createGroup(id, Vec3.ZERO)
        val member = UUID.randomUUID()
        store.reserveDraw(id, 4)
        assertEquals(6, store.availableDrawCapacity(null))
        assertEquals(10, store.availableDrawCapacity(id))
        assertTrue(store.claimDraw(id))
        assertFalse(store.readyToPrune(group))
        store.associatePending(member, id, null)
        tasks.scheduleOwned(world, 100, member) { error("stale birth") }
        assertEquals(1, group.size())
        store.removeGroup(id)
        store.clearPendingGroup(id)
        assertFalse(tasks.hasOwner(member))
        assertEquals(10, store.availableDrawCapacity(null))
        assertTrue(store.pendingGroups.isEmpty())
        assertFailsWith<IllegalArgumentException> { store.associatePending(member, id, null) }
        assertTrue(store.pendingGroups.isEmpty())
    }

    @Test
    fun sameNamespaceDoesNotShareQuotasAcrossWorldsAndSources() {
        val first = ParticleStore(ParticleTasks(), { false }) { 12 - it }
        val second = ParticleStore(ParticleTasks(), { false }) { 5 - it }
        val a = first.budget("test", ParticleBudget(8, 1, 3))
        val b = second.budget("test", ParticleBudget(6, 0, 0))
        a.occupy(7)
        assertEquals(1, first.availableDrawCapacity(null, a))
        assertEquals(5, second.availableDrawCapacity(null, b))
        assertTrue(a.startEmitter())
        assertFalse(a.startEmitter())
        assertFalse(b.startEmitter())
        assertFailsWith<IllegalArgumentException> { first.budget("test", ParticleBudget(6, 0, 0)) }
        second.clear()
        assertEquals(1, a.available)
        first.clear()
        assertEquals(8, a.available)
    }
}
