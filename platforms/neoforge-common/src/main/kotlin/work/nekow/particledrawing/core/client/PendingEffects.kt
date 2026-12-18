package work.nekow.particledrawing.core.client

import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.PlaybackVariables
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Orient
import work.nekow.particledrawing.api.playbackClock
import work.nekow.particledrawing.core.network.PlayEffectPayload
import java.util.UUID

/** 资源等待期间按客户端 tick 走时，同一 key 只请求一次。所有操作在客户端主线程执行。 */
internal class PendingEffects {
    class Play(val payload: PlayEffectPayload) {
        val clock = payload.options.playbackClock()
        val variables = PlaybackVariables()
        var anchor = payload.anchor
            private set

        fun move(position: Vec3, velocity: Vec3) {
            anchor = Anchor.Movable(position, velocity, (anchor as? Anchor.Movable)?.orient ?: Orient.VELOCITY)
        }
    }

    private val plays = LinkedHashMap<UUID, Play>()

    fun enqueue(payload: PlayEffectPayload, request: (Identifier) -> Unit): Boolean {
        if (plays.size >= 256 && payload.playbackId !in plays) return false
        val requested = plays.values.any { it.payload.key == payload.key }
        plays[payload.playbackId] = Play(payload)
        if (!requested) request(payload.key)
        return true
    }

    operator fun get(id: UUID): Play? = plays[id]

    fun tick() {
        if (plays.isEmpty()) return
        for (play in plays.values) play.clock.advanceLongRunning()
    }

    fun cancel(id: UUID?) {
        if (id == null) plays.clear() else plays.remove(id)
    }

    fun take(key: Identifier): List<Play> {
        val ready = plays.values.filter { it.payload.key == key }
        for (play in ready) plays.remove(play.payload.playbackId)
        return ready
    }
}
