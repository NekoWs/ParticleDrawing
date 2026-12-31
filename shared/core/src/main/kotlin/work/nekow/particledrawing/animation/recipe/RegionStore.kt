package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import java.util.UUID

internal enum class RegionOwner { LOCAL, SERVER, REPLICA }
internal enum class RegionChange { ATTACH, MOVE, UPDATE, CLOSE }

internal fun RegionSupport.requireSupported() {
    requireLocalized(this == RegionSupport.SUPPORTED) { translation("error.region.unsupported", name) }
}

/**
 * 各自的主线程维护来源反查表。共享声明不持有游戏对象，只有服务端有投递回调。
 * 来源被销毁时立即释放关联，暂停仍占预算。分片只读取 RegionStep 和已冻结的序号。
 */
internal class RegionStore(
    private val owner: RegionOwner,
    private val recipe: (UUID) -> ParticleRecipe?,
    private val runtime: (UUID) -> RecipeRuntime? = { null },
) {
    private val groups = linkedMapOf<UUID, Link>()
    private val sources = hashMapOf<UUID, MutableList<Link>>()
    private var samples = 0
    private var selections = 0L

    fun find(id: UUID) = groups[id]
    fun forSource(id: UUID): List<Link> = sources[id].orEmpty()

    private fun cost(field: RegionField) = field.history?.ticks ?: 1

    fun support(ids: Collection<UUID>, field: RegionField?, predicate: String?, replacing: Link? = null,
                appending: Boolean = false): RegionSupport {
        if (ids.isEmpty()) return RegionSupport.EMPTY
        if (field != null) {
            val delta = cost(field) - (replacing?.let { cost(it.field) } ?: 0)
            if (ids.size > MAX_TARGETS || samples + delta.toLong() * ids.size > MAX_SAMPLES ||
                replacing == null && !appending && groups.size >= MAX_GROUPS) return RegionSupport.BUDGET
        }
        val check = predicate?.let { RecipeExpressions.SelectorCheck(it) }
        var count = if (field == null) 0L else selections
        for (id in ids) {
            val r = recipe(id) ?: return RegionSupport.ENDED
            if (field != null) {
                if (replacing == null && forSource(id).size >= RegionBatch.MAX_BINDINGS) return RegionSupport.BUDGET
                val result = r.regionSupport(field)
                if (result != RegionSupport.SUPPORTED) return result
            }
            if (check != null) {
                if (replacing == null && owner != RegionOwner.SERVER) {
                    count += runtime(id)?.particleCount ?: 0
                    if (count > MAX_SELECTED) return RegionSupport.BUDGET
                }
                try {
                    check.validateFor(r)
                } catch (_: IllegalArgumentException) {
                    return RegionSupport.PREDICATE
                }
            }
        }
        return RegionSupport.SUPPORTED
    }

    fun validateUpdate(source: UUID, next: ParticleRecipe) {
        for (link in forSource(source)) {
            next.regionSupport(link.field).requireSupported()
            link.predicate?.let { RecipeExpressions.SelectorCheck(it).validateFor(next) }
        }
    }

    /** 拆包及重入视距不会重复安装已知来源，也不会清空该绑定在其他来源上的轨迹。 */
    fun bind(
        ids: Collection<UUID>, space: RegionSpace, predicate: String?, field: RegionField, pose: RegionPose,
        tracker: RegionTracker? = null, id: UUID = UUID.randomUUID(), paused: Boolean = false, age: Int = 0,
        publish: ((Link, RegionChange) -> Unit)? = null,
    ): Link {
        val existing = groups[id]
        if (existing != null) {
            requireLocalized(owner == RegionOwner.REPLICA && existing.space == space && existing.predicate == predicate) {
                translation("error.region.packet")
            }
        }
        val unique = ids.toMutableSet()
        if (existing != null) {
            unique.removeAll(existing.targets)
            if (unique.isEmpty()) return existing
            if (unique.size + existing.targets.size > MAX_TARGETS) RegionSupport.BUDGET.requireSupported()
        }
        val use = existing?.field ?: field
        support(unique, use, predicate, appending = existing != null).requireSupported()
        val selected = linkedMapOf<UUID, LongArray?>()
        for (source in unique) {
            selected[source] = if (predicate != null && owner != RegionOwner.SERVER)
                requireNotNull(runtime(source)).regionIndices(predicate) else null
        }
        val link = existing ?: Link(id, space, predicate, field, pose, tracker, paused, age, publish)
        for ((source, indices) in selected) {
            link.members[source] = indices
            sources.getOrPut(source) { arrayListOf() }.add(link)
            selections += indices?.size ?: 0
        }
        samples += cost(use) * unique.size
        if (existing == null) {
            groups[id] = link
            if (link.ready) try {
                publish?.invoke(link, RegionChange.ATTACH)
            } catch (error: RuntimeException) {
                link.close()
                throw error
            }
        }
        return link
    }

    fun detach(source: UUID) {
        val links = sources.remove(source) ?: return
        runtime(source)?.regions = null
        for (link in links) {
            selections -= link.members.remove(source)?.size ?: 0
            samples -= cost(link.field)
            if (link.targets.isEmpty()) link.release()
        }
    }

    /** 重新启动的来源会复用发射序号，旧选区不能作用于新一代成员。 */
    fun resetSelection(source: UUID) {
        for (link in forSource(source)) if (link.predicate != null) {
            selections -= link.members[source]?.size ?: 0
            link.members[source] = LongArray(0)
        }
    }

    fun clear() {
        groups.values.toList().forEach { it.release() }
        sources.clear()
        samples = 0
        selections = 0
    }

    fun advance(failed: (UUID, RuntimeException) -> Unit) {
        if (groups.isEmpty()) return
        // 用户提供的采样函数可以关闭绑定，不能在遍历期间持有表的迭代器。
        for (link in groups.values.toList()) {
            if (!link.active) continue
            try {
                link.advance()
            } catch (error: RuntimeException) {
                link.close()
                failed(link.id, error)
            }
        }
    }

    fun finishTick() {
        if (owner != RegionOwner.LOCAL || groups.isEmpty()) return
        if (groups.values.any { it.expired }) groups.values.filter { it.expired }.forEach { it.close() }
    }

    fun prepare(id: UUID, previous: RegionBatch?): RegionBatch? {
        val list = sources[id] ?: return null
        val uses = ArrayList<RegionUse>(list.size)
        for (link in list) {
            val step = link.step ?: continue
            uses.add(RegionUse(step, link.members[id]))
        }
        if (uses.isEmpty()) return null
        return (previous ?: RegionBatch()).also { it.configure(uses) }
    }

    fun record(id: UUID, batch: RegionBatch, elapsed: Long) {
        var slot = 0
        for (link in forSource(id)) {
            if (link.step == null) continue
            link.add(batch.stats(slot++, elapsed))
        }
    }

    inner class Link(
        val id: UUID, val space: RegionSpace, val predicate: String?, field: RegionField, pose: RegionPose,
        private var tracker: RegionTracker?, paused: Boolean, age: Int,
        private var publish: ((Link, RegionChange) -> Unit)?,
    ) : RegionBinding {
        private val thread = Thread.currentThread()
        val members = linkedMapOf<UUID, LongArray?>()
        val targets: Set<UUID> get() = members.keys
        var ready = tracker == null
            private set
        var field = field
            private set
        var pose = pose
            private set
        private var pending = pose
        private var timeline = RegionTimeline(field, space)
        private var elapsed = age.toLong()
        val phase get() = if (this.field.durationTicks == 0) 0 else minOf(elapsed.toInt(), this.field.durationTicks - 1)
        val expired get() = this.field.durationTicks > 0 && elapsed >= this.field.durationTicks
        var step: RegionStep? = null
            private set
        override var active = true
            private set
        override var paused = paused
            private set
        override var stats = RegionStats.EMPTY
            private set

        private fun checkOwner() {
            checkLocalized(active) { translation("error.region.closed") }
            checkLocalized(thread === Thread.currentThread()) { translation("error.region.thread") }
        }

        override fun move(pose: RegionPose) = apply {
            checkOwner()
            tracker = null
            pending = pose
        }

        override fun follow(tracker: RegionTracker) = apply {
            checkOwner()
            this.tracker = tracker
        }

        override fun update(field: RegionField) = apply {
            checkOwner()
            support(targets, field, predicate, this).requireSupported()
            samples += (cost(field) - cost(this.field)) * targets.size
            this.field = field
            timeline = RegionTimeline(field, space)
            elapsed = 0L
            step = null
            if (ready) publish?.invoke(this, RegionChange.UPDATE)
        }

        override fun pause() = setPaused(true)
        override fun resume() = setPaused(false)

        fun setPaused(value: Boolean) = apply {
            checkOwner()
            if (paused != value) {
                paused = value
                timeline.reset()
                step = null
                stats = RegionStats.EMPTY
                if (ready) publish?.invoke(this, RegionChange.MOVE)
            }
        }

        fun advance() {
            step = null
            stats = RegionStats.EMPTY
            if (owner == RegionOwner.SERVER && expired) {
                close()
                return
            }
            if (paused || owner == RegionOwner.REPLICA && expired) return
            val next = tracker?.sample() ?: pending
            if (!active || paused) return
            pending = next
            if (!ready || pose != next) {
                pose = next
                val change = if (ready) RegionChange.MOVE else RegionChange.ATTACH
                ready = true
                publish?.invoke(this, change)
            }
            if (owner != RegionOwner.SERVER) step = timeline.advance(pose, elapsed)
            elapsed++
        }

        fun add(delta: RegionStats) {
            stats = RegionStats(stats.candidates + delta.candidates, stats.hits + delta.hits,
                stats.unresolved + delta.unresolved, stats.elapsedNanos + delta.elapsedNanos)
        }

        override fun close() {
            if (!active) return
            checkOwner()
            try {
                if (ready) publish?.invoke(this, RegionChange.CLOSE)
            } finally {
                for ((source, indices) in members) {
                    val list = sources[source] ?: continue
                    list.remove(this)
                    if (list.isEmpty()) {
                        sources.remove(source)
                        runtime(source)?.regions = null
                    }
                    selections -= indices?.size ?: 0
                }
                samples -= cost(field) * members.size
                release()
            }
        }

        fun release() {
            groups.remove(id)
            active = false
            publish = null
            tracker = null
            step = null
            members.clear()
            timeline.reset()
        }
    }

    companion object {
        const val MAX_TARGETS = 4096
        const val MAX_SAMPLES = 65_536
        const val MAX_GROUPS = 4096
        const val MAX_SELECTED = 4_194_304L
    }
}
