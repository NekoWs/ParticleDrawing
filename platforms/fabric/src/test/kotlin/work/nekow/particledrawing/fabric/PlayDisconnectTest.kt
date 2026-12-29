package work.nekow.particledrawing.fabric

import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayDisconnectTest {
    private val pending = ArrayDeque<Runnable>()
    private val owner = Executor { pending.addLast(it) }

    @Test
    fun disconnectDoesNotClearParticlesDuringATick() {
        val listener = Any()
        var slots = IntArray(4096) { it }
        var checked = false
        for (index in slots.indices) {
            if (index == slots.size / 2) {
                onPlayDisconnect(owner, listener, {
                    checked = true
                    listener
                }) { slots = IntArray(0) }
            }
            assertEquals(index, slots[index])
        }
        assertFalse(checked)
        pending.removeFirst().run()
        assertTrue(checked)
        assertTrue(slots.isEmpty())
    }

    @Test
    fun disconnectStillCleansUpAfterTheListenerWasDetached() {
        var cleared = false
        onPlayDisconnect(owner, Any(), { null }) { cleared = true }
        pending.removeFirst().run()
        assertTrue(cleared)
    }

    @Test
    fun lateDisconnectLeavesTheNewSessionOfTheSamePlayerAlone() {
        data class Listener(val player: String)
        var active = Listener("player")
        var cleared = false
        onPlayDisconnect(owner, active, { active }) { cleared = true }
        active = Listener("player")
        pending.removeFirst().run()
        assertFalse(cleared)
    }
}
