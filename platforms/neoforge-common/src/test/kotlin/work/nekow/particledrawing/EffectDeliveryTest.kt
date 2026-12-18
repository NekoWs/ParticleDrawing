package work.nekow.particledrawing

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.DeliveredVariables
import work.nekow.particledrawing.animation.EffectRequests
import work.nekow.particledrawing.animation.ServerEffectManager
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Authority
import work.nekow.particledrawing.api.EffectOptions
import work.nekow.particledrawing.api.Effects
import work.nekow.particledrawing.api.Orient
import work.nekow.particledrawing.api.effectStepMs
import work.nekow.particledrawing.core.client.PendingEffects
import work.nekow.particledrawing.core.network.ClockSyncPayload
import work.nekow.particledrawing.core.network.PlayEffectPayload
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.toMinecraft
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EffectDeliveryTest {
    private fun effectKey(path: String) = ResourceId("test", path).toMinecraft()
    private val key = effectKey("effect")
    private val world = UUID.randomUUID()
    private val first = UUID.randomUUID()
    private val second = UUID.randomUUID()
    private val origin = Anchor.Movable(Vec3.ZERO, Vec3.ZERO, Orient.WORLD)

    @Test
    fun requestsRemainAuthorizedAndKeepTheirPlaceDuringCooldown() {
        val queue = EffectRequests()
        val next = effectKey("next")
        queue.enqueue(key)
        assertFalse(queue.hasPending())
        queue.remember(key, first)
        queue.remember(next, second)
        queue.enqueue(key)
        queue.enqueue(next)
        queue.enqueue(next)
        assertEquals(key, queue.poll(0))
        assertNull(queue.poll(199_999_999))
        assertEquals(next, queue.poll(200_000_000))
        assertFalse(queue.hasPending())
        repeat(128) { queue.remember(effectKey("new_$it"), UUID.randomUUID()) }
        assertTrue(queue.delivered(key))
        queue.finished(key, first)
        assertFalse(queue.delivered(key))
        assertTrue(queue.delivered(effectKey("new_127")))
    }

    @Test
    fun activeAndQueuedEffectsSurviveHistoryEviction() {
        val queue = EffectRequests()
        val keys = List(129) { effectKey("key_$it") }
        val ids = List(keys.size) { UUID.randomUUID() }
        for (i in keys.indices) queue.remember(keys[i], ids[i])
        for (k in keys) queue.enqueue(k)
        for (i in keys.indices) queue.finished(keys[i], ids[i])
        assertEquals(keys, keys.indices.map { queue.poll(it * 200_000_000L) })
        assertFalse(queue.hasPending())
    }

    @Test
    fun stoppingTheLastInstanceFreesQueueRoomAndRejectsLateRequests() {
        val queue = EffectRequests()
        val keys = List(256) { effectKey("pending_$it") }
        val ids = List(keys.size) { UUID.randomUUID() }
        for (i in keys.indices) {
            queue.remember(keys[i], ids[i])
            queue.enqueue(keys[i])
        }
        queue.remember(keys.first(), second)
        for (i in keys.indices) {
            queue.finished(keys[i], ids[i], stopped = true)
            queue.enqueue(keys[i])
        }
        queue.remember(key, first)
        queue.enqueue(key)
        assertEquals(keys.first(), queue.poll(0))
        assertEquals(key, queue.poll(200_000_000L))
        assertFalse(queue.hasPending())
    }

    @Test
    fun waitingForBytesHonorsTimePauseAnchorVariablesAndCancellation() {
        val pending = PendingEffects()
        val payload = PlayEffectPayload(first, key, origin, EffectOptions().startTick(3.0).speed(2.0), 0)
        var requests = 0
        repeat(2) { index ->
            pending.enqueue(payload.copy(playbackId = if (index == 0) first else second)) {
                assertEquals(key, it)
                requests++
            }
        }
        assertEquals(1, requests)
        pending.tick()
        val play = checkNotNull(pending[first])
        assertEquals(250.0, play.clock.position)
        play.clock.playing = false
        play.clock.position = 127.5
        play.move(Vec3(1.0, 2.0, 3.0), Vec3.ZERO)
        play.variables.update("size", "2")
        play.variables.update("size", "NaN")
        pending.tick()
        pending.cancel(second)
        val ready = pending.take(key).single()
        assertEquals(first, ready.payload.playbackId)
        assertEquals(127.5, ready.clock.position)
        assertFalse(ready.clock.playing)
        assertEquals(Orient.WORLD, (ready.anchor as Anchor.Movable).orient)
        assertEquals(Vec3(1.0, 2.0, 3.0), (ready.anchor as Anchor.Movable).pos)
        val variables = HashMap<String, String>()
        ready.variables.replay { name, value -> variables[name] = value }
        assertEquals(mapOf("size" to "2.0"), variables)
        assertTrue(pending.take(key).isEmpty())
        pending.enqueue(payload) { requests++ }
        assertEquals(2, requests)
        pending.cancel(null)
        assertTrue(pending.take(key).isEmpty())
    }

    @Test
    fun onlyDeclaredNumericVariablesForTheSamePlayerAreRestored() {
        val variables = DeliveredVariables(setOf("a"))
        variables.update(first, "b", "3")
        variables.update(first, "a", "1")
        variables.update(first, "a", "4.25")
        variables.update(first, "a", "bad")
        variables.update(second, "a", "42")
        val replayed = mutableListOf<Pair<String, String>>()
        variables.replay(first) { name, value -> replayed.add(name to value) }
        assertEquals(listOf("a" to "4.25"), replayed)
    }

    @Test
    fun rejoinRestoresPausedClockAndAnchorBatchesRespectAudience() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/editor-fixture/effect-additive.pdrawc")).use { it.readBytes() }
        assertTrue(Effects.register(key, bytes))
        val manager = ServerEffectManager
        val options = EffectOptions().authority(Authority.SERVER).loop(true)
        fun start(vararg ids: UUID) = manager.play(world, ids.toSet(), key, origin, options, 1L) {}
        try {
            val a = start(first)
            val b = start(second)
            val shared = start(first, second)
            for (id in listOf(a, b, shared)) manager.updateAnchor(id, Vec3(10.0, 20.0, 30.0), Vec3.ZERO)
            val batches = manager.drainAnchorUpdates().getValue(world)
            assertEquals(setOf(a, shared), batches.getValue(first).map { it.playbackId }.toSet())
            assertEquals(setOf(b, shared), batches.getValue(second).map { it.playbackId }.toSet())
            assertTrue(manager.drainAnchorUpdates().isEmpty())
            manager.stop(shared, emptyList())
            manager.seek(a, emptyList(), 27.5)
            manager.setSpeed(a, emptyList(), effectStepMs(2.0))
            manager.tickClocks()
            manager.pause(a, emptyList())
            manager.tickClocks()
            manager.forgetPlayer(first)
            assertFalse(manager.wasDelivered(first, key))
            val sent = ArrayList<CustomPacketPayload>()
            manager.syncPlaybacksToPlayer(world, first, 42L, sent::add)
            assertTrue(manager.wasDelivered(first, key))
            assertEquals(2, sent.size)
            val declaration = sent.first() as PlayEffectPayload
            assertEquals(a, declaration.playbackId)
            assertEquals(42L, declaration.startGameTick)
            assertEquals(2.0, declaration.options.speed())
            assertEquals(2.55, declaration.options.startTick())
            assertEquals(Vec3(10.0, 20.0, 30.0), (declaration.anchor as Anchor.Movable).pos)
            assertEquals(ClockSyncPayload(a, 127.5, false, 100.0, seek = true), sent.last())
        } finally {
            manager.stopAll(world, emptyList())
            manager.forgetPlayer(first)
            manager.forgetPlayer(second)
        }
    }
}
