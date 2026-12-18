package work.nekow.particledrawing.animation

import net.minecraft.resources.Identifier
import java.util.UUID

/** 单个连接最近收到的特效与待发资源。仅在服务端主线程访问。 */
internal class EffectRequests {
    private val delivered = LinkedHashSet<Identifier>()
    private val active = HashMap<Identifier, MutableSet<UUID>>()
    private val pending = LinkedHashSet<Identifier>()
    private var lastSent: Long? = null

    fun remember(key: Identifier, playback: UUID) {
        active.getOrPut(key) { HashSet() }.add(playback)
        delivered.remove(key)
        delivered.add(key)
        if (delivered.size > 128) delivered.remove(delivered.first())
    }

    fun finished(key: Identifier, playback: UUID, stopped: Boolean = false) {
        val ids = active[key] ?: return
        ids.remove(playback)
        if (ids.isNotEmpty()) return
        active.remove(key)
        if (stopped) {
            pending.remove(key)
            delivered.remove(key)
        }
    }

    fun delivered(key: Identifier): Boolean = key in delivered || key in active
    fun hasPending(): Boolean = pending.isNotEmpty()

    fun enqueue(key: Identifier) {
        // 已受理的请求与最近投递记录分开，历史淘汰不会丢掉等待中的请求。
        if (pending.size < 256 && delivered(key)) pending.add(key)
    }

    fun allow(now: Long): Boolean {
        val previous = lastSent
        if (previous != null && now - previous < 200_000_000L) return false
        lastSent = now
        return true
    }

    fun poll(now: Long): Identifier? {
        if (!hasPending() || !allow(now)) return null
        return pending.first().also { pending.remove(it) }
    }
}
