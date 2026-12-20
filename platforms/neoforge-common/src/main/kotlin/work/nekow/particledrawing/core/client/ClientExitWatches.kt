package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.core.easing.EasingType
import java.util.UUID

/** 同一观察可以分包；迟到成员扩充等待集合，真正的重定向另起一份等待集合。客户端主线程使用。 */
internal class ClientExitWatches(
    private val particle: (UUID) -> RenderParticle?,
    private val startFade: (RenderParticle, Int, EasingType) -> Unit,
    private val report: (UUID, Int) -> Unit,
) {
    private class Watch(val version: Int, val nativeFade: Boolean) {
        val ids = LinkedHashSet<UUID>()
        var ready = false
    }

    private val watches = mutableMapOf<UUID, Watch>()

    fun receive(exitId: UUID, version: Int, durationTicks: Int, ids: Collection<UUID>, last: Boolean,
                shrinkAndDim: EasingType?, append: Boolean) {
        val existing = watches[exitId]
        if (existing != null && version < existing.version) return
        val watch = if (existing?.version == version) existing else {
            Watch(version, shrinkAndDim != null).also {
                if (append && existing != null) it.ids.addAll(existing.ids)
                watches[exitId] = it
            }
        }
        for (id in ids) {
            val added = watch.ids.add(id)
            if (shrinkAndDim == null) continue
            val rp = particle(id) ?: continue
            // 离开视距再回来仍是同一个 UUID，但客户端粒子对象已经重新出生。
            if (added || rp.exitFade == null) startFade(rp, durationTicks, shrinkAndDim)
        }
        if (last) {
            watch.ready = true
            if (complete(watch)) {
                watches.remove(exitId)
                report(exitId, version)
            }
        }
    }

    fun tick() {
        val iterator = watches.iterator()
        while (iterator.hasNext()) {
            val (id, watch) = iterator.next()
            if (!watch.ready || !complete(watch)) continue
            iterator.remove()
            report(id, watch.version)
        }
    }

    private fun complete(watch: Watch): Boolean = watch.ids.all { id ->
        val rp = particle(id) ?: return@all true
        if (watch.nativeFade) rp.exitFade?.complete == true
        else rp.scaleCompletionAtMs()?.let { rp.engineTimeMs() >= it } == true
    }

    fun cancel(id: UUID) { watches.remove(id) }
    fun clear() = watches.clear()
}
