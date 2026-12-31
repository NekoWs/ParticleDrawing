package work.nekow.particledrawing.core.server

import net.minecraft.server.MinecraftServer
import work.nekow.particledrawing.platform.clientTickMillis
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import work.nekow.particledrawing.platform.LoaderPlatform
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleRecipeMode
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.recipe.RecipeRuntime
import work.nekow.particledrawing.animation.recipe.RegionStore
import work.nekow.particledrawing.animation.recipe.RegionPopulation
import work.nekow.particledrawing.animation.recipe.RegionChange
import work.nekow.particledrawing.animation.recipe.RegionOwner
import work.nekow.particledrawing.animation.recipe.requireSupported
import work.nekow.particledrawing.animation.recipe.segmentOrNull
import work.nekow.particledrawing.api.RegionEndpoint
import work.nekow.particledrawing.api.RegionField
import work.nekow.particledrawing.api.RegionKick
import work.nekow.particledrawing.api.RegionPose
import work.nekow.particledrawing.api.RegionSpace
import work.nekow.particledrawing.api.RegionStats
import work.nekow.particledrawing.api.RegionSupport
import work.nekow.particledrawing.api.RegionTracker
import work.nekow.particledrawing.core.network.ParticleRegionPayload
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.animation.recipe.SyncedRecipe
import work.nekow.particledrawing.core.network.ParticleRecipePayload
import work.nekow.particledrawing.core.network.ParticleRecipeImpulsePayload
import work.nekow.particledrawing.core.network.MAX_REPLACEMENT_TARGETS
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.network.RecipeOperation
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation

/** 客户端游戏刻最多 20 Hz；服务端的回收游标按相同的目标频率推进。 */
internal class ClientSourceClock {
    private var elapsed = 0.0
    val ticks: Long get() = elapsed.toLong()

    fun advance(serverMillisecondsPerTick: Float) {
        elapsed += minOf(1.0, serverMillisecondsPerTick.toDouble() / 50.0)
    }
}

/** 服务端主线程管理配方，按选择下发运行声明或同步服务端模拟状态。 */
internal object ServerParticleSources {
    internal data class Replacement(val targets: List<UUID>, val predicate: String)

    private class Entry(
        val dimension: UUID, var recipe: ParticleRecipe, var anchor: RecipeAnchor, val burst: Boolean,
        val synced: ServerSyncedRecipe?, val mode: ParticleRecipeMode, val replacement: Replacement?, val runtimeOwned: Boolean,
    ) {
        val curve = (recipe.seeds as? ProceduralSamples.Curve)?.sampling
        var warnedCurveLimit = false
        val sent = hashSetOf<UUID>()
        var emitting = true
        val clock = ClientSourceClock()
        val ticks get() = clock.ticks
        var maxLifetime = recipe.lifetime
        var maxTail = RecipeRuntime.detachedTrailBudget(recipe)
        var retireAt = retirement(recipe, burst)

        // 普通源启动时不建选区。只有首次筛选或改动发射计划时才记录存活数上限。
        private var population: RegionPopulation? = null
        fun limit(): RegionPopulation =
            population ?: RegionPopulation(recipe, burst).also { population = it }

        fun limitAfter(next: ParticleRecipe): RegionPopulation? {
            if (!emitting) return limit()
            if (recipe.rate == next.rate && recipe.interval == next.interval && recipe.lifetime == next.lifetime &&
                recipe.maxAlive == next.maxAlive && recipe.spacing == next.spacing &&
                recipe.emitFromTick == next.emitFromTick && recipe.emitUntilTick == next.emitUntilTick &&
                (!burst || recipe.seeds.size == next.seeds.size)) return population
            return RegionPopulation(next, burst, limit())
        }

        fun updated(next: ParticleRecipe, bound: RegionPopulation?) {
            population = bound
            val previousTail = maxTail
            maxTail = maxOf(maxTail, RecipeRuntime.detachedTrailBudget(next))
            if (!emitting) {
                // stop 后不会再出生；已有粒子的 lifetime 是出生时确定的。
                // 修改持续配方不能重启退场计时或让有限寿命的来源变成永久条目。
                if (retireAt != Long.MAX_VALUE) retireAt += maxTail - previousTail
                return
            }
            maxLifetime = if (maxLifetime == -1 || next.lifetime == -1) -1 else maxOf(maxLifetime, next.lifetime)
            val widened = retirement(next.copy(lifetime = maxLifetime), burst)
            retireAt = when {
                widened == Long.MAX_VALUE -> Long.MAX_VALUE
                // 运行中更新按「从现在起重新算一整段」放宽，只会比实际更晚回收
                burst -> ticks + widened
                else -> widened
            }
        }

        fun stopEmitting() {
            if (!emitting) return
            emitting = false
            if (maxLifetime > 0) retireAt = ticks + maxLifetime + maxTail + 2L
        }

        /** 从启动算起，这个实例最晚在哪一刻不再需要保留；[Long.MAX_VALUE] = 不会自然结束。 */
        private fun retirement(recipe: ParticleRecipe, burst: Boolean): Long {
            if (recipe.lifetime <= 0) return Long.MAX_VALUE
            val base = when {
                burst -> RecipeRuntime.retirementBudget(recipe)
                // 持续模式有发射窗口时，窗口结束后粒子再活一个寿命就能回收
                recipe.emitUntilTick >= 0 -> recipe.emitUntilTick.toLong() + recipe.lifetime + 4L
                else -> return Long.MAX_VALUE
            }
            return base + maxTail
        }
    }
    private val entries = linkedMapOf<UUID, Entry>()
    private val regions = RegionStore(RegionOwner.SERVER, { entries[it]?.recipe },
        serverLimit = { entries.getValue(it).limit().maximum })
    // 只在来源注册、首次 stop、删除时改变，避免高频 stop/批量绑定反复扫描 entries。
    private var stoppedOnlyCount = 0
    private var activeSyncedCount = 0
    private val logger = LogManager.getLogger("ParticleDrawing")
    private const val MAX_SOURCES = 1_000_000

    fun start(level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean, synced: Boolean = false,
              mode: ParticleRecipeMode = ParticleRecipeMode.STANDARD, owner: UUID? = null): UUID {
        recipe.validate()
        return prepareValidatedStart(level, recipe, anchor, burst, synced, mode, emptySet(), owner)()
    }

    /** Command drafts validate their recipe before preparing the launch. */
    internal fun prepareValidatedStart(
        level: ServerLevel, recipe: ParticleRecipe, anchor: RecipeAnchor, burst: Boolean,
        synced: Boolean, mode: ParticleRecipeMode, replacing: Set<UUID>, owner: UUID? = null, batchSize: Int = 1,
        replacement: Replacement? = null,
    ): () -> UUID {
        requireLocalized(!(burst && owner != null)) { translation("error.recipe.burst_owner") }
        ParticleRecipeExecution.validateStart(recipe, anchor, burst, mode)
        if (replacement != null) {
            requireLocalized(!burst && !synced && mode == ParticleRecipeMode.INSTANCED &&
                replacement.targets.size <= MAX_REPLACEMENT_TARGETS &&
                replacement.predicate.length <= ParticleRecipe.MAX_EXPRESSION) {
                translation("error.command.v2.replace_launch")
            }
            ParticleRecipeExecution.validateReplacement(recipe, anchor)
            val selector = RecipeExpressions.SelectorCheck(replacement.predicate)
            for (target in replacement.targets) {
                val entry = requireNotNullLocalized(entries[target]) { translation("error.recipe.ended") }
                requireLocalized(entry.dimension == ParticleUtils.dimensionUUID(level)) { translation("error.recipe.source_level") }
                requireLocalized(entry.synced == null && entry.mode != ParticleRecipeMode.GPU) {
                    translation("error.command.v2.replace_target")
                }
                selector.validateFor(entry.recipe)
            }
        }
        requireLocalized(activeCount() <= MAX_SOURCES - batchSize ||
            activeCount() - replacing.count { id -> entries[id]?.let { !isStoppedOnly(it) } == true } <= MAX_SOURCES - batchSize) {
            translation("error.recipe.active_limit", MAX_SOURCES)
        }
        if (synced) {
            requireLocalized(recipe.visual.uvGrid == null) { translation("error.recipe.uv_grid_synced") }
            SyncedRecipe.validate(recipe)
            val available = SyncedRecipe.MAX_SOURCES - batchSize
            requireLocalized(
                activeSyncedCount <= available ||
                    activeSyncedCount - replacing.count { id ->
                        entries[id]?.let { it.synced != null && !isStoppedOnly(it) } == true
                    } <= available,
            ) {
                translation("error.recipe.synced_sources", SyncedRecipe.MAX_SOURCES)
            }
        }
        val frozen = freeze(recipe)
        return {
            val id = UUID.randomUUID()
            val serverRecipe = if (synced) ServerSyncedRecipe(id, level, frozen, burst) else null
            val entry = Entry(ParticleUtils.dimensionUUID(level), frozen, anchor, burst, serverRecipe, mode, replacement, owner != null)
            entries[id] = entry
            if (entry.synced != null) activeSyncedCount++
            refreshSourceGauges()
            try {
                // 首次同步也要按 owner 过滤可见性。
                owner?.let { RuntimeServer.claimSourceOwner(id, it) }
                for (player in level.players()) sync(id, entry, player, ParticleUtils.dimensionUUID(player.level()), initial = true)
                id
            } catch (failure: RuntimeException) {
                owner?.let { RuntimeServer.unclaimSourceOwner(id, it) }
                try {
                    stop(id, level, remove = true)
                } catch (cleanup: RuntimeException) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }
    }

    internal fun checkUpdate(id: UUID, recipe: ParticleRecipe, anchor: RecipeAnchor) {
        val entry = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(entry)
        RecipeRuntime.requireCadence(recipe, entry.burst)
        ParticleRecipeExecution.validate(recipe, anchor, entry.burst, entry.mode)
        regions.validateUpdate(id, recipe, entry.limitAfter(recipe)?.maximum)
        if (entry.replacement != null) ParticleRecipeExecution.validateReplacement(recipe, anchor)
        requireLocalized(entry.recipe.state.keys == recipe.state.keys) { translation("error.recipe.state_change") }
        requireLocalized(ProceduralSamples.same(entry.recipe.seeds, recipe.seeds)) { translation("error.command.v2.live_sample") }
        if (entry.synced != null) {
            requireLocalized(recipe.visual.uvGrid == null) { translation("error.recipe.uv_grid_synced") }
            SyncedRecipe.validate(recipe)
        }
    }

    internal fun checkAnchor(id: UUID, anchor: RecipeAnchor) {
        val entry = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(entry)
        ParticleRecipeExecution.validate(entry.recipe, anchor, entry.burst, entry.mode)
        if (entry.replacement != null) ParticleRecipeExecution.validateReplacement(entry.recipe, anchor)
    }

    internal fun checkEdit(id: UUID, predicate: String, changes: Map<String, String>) {
        val entry = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(entry)
        entry.recipe.copy(birth = changes, where = predicate).validate()
    }

    internal fun isContinuouslyEmitting(id: UUID): Boolean {
        val entry = entries[id] ?: return false
        if (entry.burst || !entry.emitting) return false
        return entry.synced?.simulation?.runtime?.emitting
            ?: (entry.recipe.emitUntilTick < 0 || entry.ticks < entry.recipe.emitUntilTick)
    }

    fun update(id: UUID, recipe: ParticleRecipe, level: ServerLevel) {
        recipe.validate()
        val e = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(e)
        RecipeRuntime.requireCadence(recipe, e.burst)
        ParticleRecipeExecution.validate(recipe, e.anchor, e.burst, e.mode)
        val bound = e.limitAfter(recipe)
        regions.validateUpdate(id, recipe, bound?.maximum)
        if (e.replacement != null) ParticleRecipeExecution.validateReplacement(recipe, e.anchor)
        requireLocalized(e.recipe.state.keys == recipe.state.keys) { translation("error.recipe.state_change") }
        requireLocalized(e.curve == (recipe.seeds as? ProceduralSamples.Curve)?.sampling) {
            translation("error.command.v2.live_sample")
        }
        val frozen = freeze(recipe)
        if (e.synced != null) {
            requireLocalized(frozen.visual.uvGrid == null) { translation("error.recipe.uv_grid_synced") }
            SyncedRecipe.validate(frozen)
            e.synced.simulation.runtime.update(frozen)
        }
        e.updated(frozen, bound)
        if (bound != null) regions.commitLimit(id, bound.maximum)
        e.recipe = frozen
        send(e, level, ParticleRecipePayload(id, RecipeOperation.UPDATE, recipe = e.recipe))
    }

    fun anchor(id: UUID, anchor: RecipeAnchor, level: ServerLevel) {
        val e = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(e)
        if (e.replacement != null) ParticleRecipeExecution.validateReplacement(e.recipe, anchor)
        e.anchor = anchor
        send(e, level, ParticleRecipePayload(id, RecipeOperation.ANCHOR, anchor = anchor))
    }

    fun variable(id: UUID, name: String, value: Double, level: ServerLevel) {
        val e = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(e)
        val next = e.recipe.copy(variables = e.recipe.variables + (name to value))
        next.validate()
        e.synced?.simulation?.runtime?.update(next)
        e.recipe = next
        send(e, level, ParticleRecipePayload(id, RecipeOperation.VARIABLE, variables = mapOf(name to value)))
    }

    fun stop(id: UUID, level: ServerLevel, remove: Boolean) {
        val e = entries[id] ?: return
        if (e.synced != null) {
            if (remove) {
                removeEntry(id)
                e.synced.close()
                refreshSourceGauges()
            } else {
                stopEmitting(e)
                e.synced.simulation.runtime.emitting = false
                refreshSourceGauges()
            }
            return
        }
        stopEmitting(e)
        if (remove) {
            try {
                send(e, level, ParticleRecipePayload(id, RecipeOperation.REMOVE))
            } finally {
                removeEntry(id)
                refreshSourceGauges()
            }
            return
        }
        send(e, level, ParticleRecipePayload(id, RecipeOperation.STOP))
        refreshSourceGauges()
    }

    fun edit(id: UUID, predicate: String, changes: Map<String, String>, remove: Boolean, level: ServerLevel) {
        val e = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(e)
        val synced = e.synced
        if (synced != null) {
            synced.simulation.edit(predicate, changes, remove)
            return
        }
        e.recipe.copy(birth = changes, where = predicate).validate()
        send(e, level, ParticleRecipePayload(id, RecipeOperation.EDIT, predicate = predicate, changes = changes, deleteSelected = remove))
    }

    fun endpoint(level: ServerLevel, targets: List<UUID>) = object : RegionEndpoint {
        private fun checkScope(): RegionSupport {
            checkLocalized(level.server.isSameThread) { translation("error.region.thread") }
            val dimension = ParticleUtils.dimensionUUID(level)
            for (id in targets) {
                val entry = entries[id] ?: return RegionSupport.ENDED
                if (entry.dimension != dimension) return RegionSupport.WRONG_LEVEL
                if (entry.synced != null) return RegionSupport.SYNCED
                if (entry.mode == ParticleRecipeMode.GPU) return RegionSupport.GPU
            }
            return RegionSupport.SUPPORTED
        }

        override fun support(field: RegionField?, predicate: String?): RegionSupport {
            val scope = checkScope()
            if (scope != RegionSupport.SUPPORTED) return scope
            return regions.support(targets, field, predicate)
        }

        override fun once(space: RegionSpace, predicate: String?, kick: RegionKick): RegionStats {
            if (targets.isEmpty()) return RegionStats.EMPTY
            val legacy = kick.segmentOrNull(space, predicate)
            val scope = checkScope()
            if (legacy != null) {
                requireLocalized(scope != RegionSupport.ENDED) { translation("error.recipe.ended") }
                requireLocalized(scope != RegionSupport.WRONG_LEVEL) { translation("error.recipe.source_level") }
                requireLocalized(scope == RegionSupport.SUPPORTED) { translation("error.recipe.impulse_mode") }
            } else {
                scope.requireSupported()
                if (predicate != null) regions.support(targets, null, predicate).requireSupported()
            }
            val max = if (legacy != null) ParticleRecipeImpulsePayload.MAX_TARGETS else ParticleRegionPayload.MAX_TARGETS
            for (player in level.players()) {
                visibleChunks(targets, max, { id -> player.uuid in entries.getValue(id).sent }) { ids ->
                    if (legacy != null) LoaderPlatform.sendToPlayer(player, ParticleRecipeImpulsePayload(ids, legacy))
                    else LoaderPlatform.sendToPlayer(player, ParticleRegionPayload.Once(ids, space, predicate, kick))
                }
            }
            return RegionStats.EMPTY
        }

        override fun bind(
            space: RegionSpace, predicate: String?, field: RegionField, pose: RegionPose, tracker: RegionTracker?,
        ): RegionStore.Link {
            checkScope().requireSupported()
            return regions.bind(targets, space, predicate, field, pose, tracker) { link, change ->
                publish(level, link, change)
            }
        }
    }

    /** targets 在选择时按出现顺序去重，过滤可见性后才切包。 */
    internal inline fun visibleChunks(
        targets: Collection<UUID>, limit: Int, visible: (UUID) -> Boolean, send: (List<UUID>) -> Unit,
    ) {
        var chunk = arrayListOf<UUID>()
        for (id in targets) {
            if (!visible(id)) continue
            chunk.add(id)
            if (chunk.size == limit) {
                send(chunk)
                chunk = arrayListOf()
            }
        }
        if (chunk.isNotEmpty()) send(chunk)
    }

    private fun RegionStore.Link.attach(ids: List<UUID>) =
        ParticleRegionPayload.Attach(id, ids, space, predicate, field, pose, paused, phase)

    private fun publish(level: ServerLevel, link: RegionStore.Link, change: RegionChange) {
        for (player in level.players()) {
            fun visible(id: UUID) = entries[id]?.sent?.contains(player.uuid) == true
            if (change == RegionChange.ATTACH) {
                visibleChunks(link.targets, ParticleRegionPayload.MAX_TARGETS, ::visible) {
                    LoaderPlatform.sendToPlayer(player, link.attach(it))
                }
            } else if (link.targets.any(::visible)) {
                val message = when (change) {
                    RegionChange.MOVE -> ParticleRegionPayload.Move(link.id, link.pose, link.paused)
                    RegionChange.UPDATE -> ParticleRegionPayload.Update(link.id, link.field)
                    RegionChange.CLOSE -> ParticleRegionPayload.Close(link.id)
                    RegionChange.ATTACH -> error("unreachable")
                }
                LoaderPlatform.sendToPlayer(player, message)
            }
        }
    }

    internal fun prepareMotion(id: UUID, predicate: String, motion: Map<String, String>?, level: ServerLevel): () -> Unit {
        val entry = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(entry)
        val runtime = entry.synced?.simulation?.runtime
        if (runtime != null) {
            val apply = runtime.prepareMotionWhere(predicate, motion)
            return { apply() }
        }
        val changes = motion?.toMap()
        RecipeRuntime.motionSelection(entry.recipe, predicate, changes).validate()
        val op = if (changes == null) RecipeOperation.RESET_MOTION else RecipeOperation.MOTION
        val packet = ParticleRecipePayload(id, op, predicate = predicate, changes = changes.orEmpty())
        return { send(entry, level, packet) }
    }

    /** 对外 `ParticleSourceHandle.isActive` 表示“来源条目仍登记”，停止但保留清理能力的条目也为 true。 */
    fun active(id: UUID) = id in entries

    /** 已停止、仅在等待后续 clear/delete 发 REMOVE 的无限寿命来源。 */
    private fun isStoppedOnly(entry: Entry): Boolean = !entry.emitting && entry.maxLifetime <= 0 && entry.curve == null

    private fun stopEmitting(entry: Entry) {
        if (!entry.emitting) return
        entry.stopEmitting()
        if (isStoppedOnly(entry)) {
            stoppedOnlyCount++
            if (entry.synced != null) activeSyncedCount--
        }
    }

    private fun removeEntry(id: UUID): Entry? {
        val entry = entries.remove(id) ?: return null
        regions.detach(id)
        if (isStoppedOnly(entry)) stoppedOnlyCount--
        else if (entry.synced != null) activeSyncedCount--
        return entry
    }

    /** 活跃来源数（不含仅等清理的停止来源）。 */
    internal fun activeCount(): Int = entries.size - stoppedOnlyCount

    /** 把活跃/待清理条目数写进 metrics，`/pdraw runtime metrics` 可看。 */
    private fun refreshSourceGauges() {
        RuntimeServer.metrics.gauge("global", "sources_active", activeCount().toLong())
        RuntimeServer.metrics.gauge("global", "sources_stopped", stoppedOnlyCount.toLong())
    }

    /** 剩余可登记来源数；原子运行时按这个额度决定成员绑定多少。 */
    internal fun availableSlots(): Int = (MAX_SOURCES - activeCount()).coerceAtLeast(0)

    private fun send(e: Entry, level: ServerLevel, payload: ParticleRecipePayload) {
        for (player in level.players()) if (player.uuid in e.sent) LoaderPlatform.sendToPlayer(player, payload)
    }

    private fun sync(id: UUID, e: Entry, player: ServerPlayer, dimension: UUID, initial: Boolean = false) {
        // burst 只有首次投递一次；owner 可见性门控与一次性语义冲突，在 prepareStart 已显式拒绝组合。
        if (e.synced != null || (e.burst && !initial) || e.dimension != dimension ||
            !e.emitting || (e.curve != null && e.ticks >= e.curve.duration)) return
        // 原子运行时的实例可见性：standard/synced 都要遵守，未登记的来源默认可发。
        if (player.uuid in e.sent || (e.runtimeOwned && !RuntimeServer.allowSourceSync(id, player))) return
        e.sent.add(player.uuid)
        val replacement = e.replacement
        LoaderPlatform.sendToPlayer(player, ParticleRecipePayload(
            id, if (replacement == null) RecipeOperation.START else RecipeOperation.START_REPLACING,
            e.recipe, e.anchor, e.burst, predicate = replacement?.predicate ?: "true",
            mode = e.mode, curveElapsed = if (e.curve == null) 0 else e.ticks.toInt(),
            replacementTargets = replacement?.targets.orEmpty(),
        ))
        // 补发当前仍在生效的绑定。瞬时作用从不入表，轨迹从本次接收的姿态开始。
        for (link in regions.forSource(id)) if (link.ready) LoaderPlatform.sendToPlayer(player, link.attach(listOf(id)))
    }

    fun sync(player: ServerPlayer) {
        if (entries.isEmpty()) return
        val dimension = ParticleUtils.dimensionUUID(player.level())
        for ((id, e) in entries) sync(id, e, player, dimension)
    }
    fun forgetSynced(player: UUID) { entries.values.forEach { it.synced?.forget(player) } }
    fun forget(player: UUID) {
        entries.values.forEach { it.sent.remove(player) }
        forgetSynced(player)
    }

    fun tick(server: MinecraftServer) {
        if (entries.isEmpty()) return
        val levelsByDimension = server.allLevels.associateBy { ParticleUtils.dimensionUUID(it) }
        val expired = arrayListOf<UUID>()
        val clientStepMs = clientTickMillis(server)
        for ((id, e) in entries) {
            val synced = e.synced
            val curve = e.curve
            if (curve != null) {
                if (e.ticks >= curve.duration) {
                    expired += id
                    continue
                }
                e.clock.advance(if (synced == null) clientStepMs else 50f)
            }
            if (synced == null) {
                if (curve != null) continue
                // 无限寿命来源 stop 后必须保留 entry 供后续 remove 清理客户端粒子；
                // 最后一名实际接收者已经离开后，即使维度里还有其他玩家，也不再有尾粒子可清理。
                if (!e.emitting && e.maxLifetime <= 0) {
                    val level = levelsByDimension[e.dimension]
                    if (level == null || e.sent.isEmpty() || level.players().isEmpty()) {
                        expired += id
                        continue
                    }
                }
                e.clock.advance(clientStepMs)
                if (e.ticks >= e.retireAt) expired += id
                continue
            }
            try {
                synced.tick(e.anchor)
                if (synced.simulation.runtime.curveLimited && !e.warnedCurveLimit) {
                    logger.warn("{}", translation("log.recipe.curve_limited", id).resolve())
                    e.warnedCurveLimit = true
                }
                if (synced.simulation.finished) expired += id
            } catch (error: RuntimeException) {
                logger.error(translation("log.recipe.instance").resolve(), id, error.message, error)
                expired += id
            }
        }
        for (id in expired) {
            val hasFields = regions.forSource(id).isNotEmpty()
            val e = removeEntry(id) ?: continue
            if (e.synced != null) {
                e.synced.close()
                continue
            }
            val level = levelsByDimension[e.dimension] ?: continue
            if (hasFields) for (player in level.players()) if (player.uuid in e.sent) {
                LoaderPlatform.sendToPlayer(player, ParticleRegionPayload.Detach(id))
            }
            val operation = if (e.curve == null) RecipeOperation.STOP else RecipeOperation.REMOVE
            send(e, level, ParticleRecipePayload(id, operation))
        }
        if (expired.isNotEmpty()) refreshSourceGauges()
        // 运行时可见性：已经下发过的玩家如果不再满足策略，要撤销并移出 sent，
        // 否则 standard/instanced 来源会永久继续向该玩家同步更新。
        val playersByDimension = hashMapOf<UUID, Map<UUID, ServerPlayer>>()
        for ((id, e) in entries) {
            if (e.synced != null || !e.runtimeOwned || e.sent.isEmpty()) continue
            if (!e.emitting) {
                // 已停止，但仍保留 sent：后续 clear/delete 的 REMOVE 必须送达曾收到 START 的玩家。
                continue
            }
            val level = levelsByDimension[e.dimension] ?: continue
            val online = playersByDimension.getOrPut(e.dimension) { level.players().associateBy { it.uuid } }
            revokeHidden(e.sent, online, { RuntimeServer.allowSourceSync(id, it) }) { player ->
                // 无限寿命的尾粒子不会自行退出，移出 sent 前必须一并清理。
                if (regions.forSource(id).isNotEmpty()) LoaderPlatform.sendToPlayer(player, ParticleRegionPayload.Detach(id))
                val operation = revocationOperation(e.curve != null, e.maxLifetime)
                LoaderPlatform.sendToPlayer(player, ParticleRecipePayload(id, operation))
                RuntimeServer.metrics.increment("global", "visibility_revocations")
            }
        }
        regions.advance { id, error -> logger.error(translation("log.region.failure", id).resolve(), error) }
        val recipientsByDimension = server.playerList.players.groupBy { ParticleUtils.dimensionUUID(it.level()) }
        for ((id, e) in entries) {
            if (e.synced != null || e.burst || !e.emitting) continue
            for (player in recipientsByDimension[e.dimension].orEmpty()) sync(id, e, player, e.dimension)
        }
    }

    internal fun revocationOperation(curve: Boolean, lifetime: Int): RecipeOperation =
        if (curve || lifetime <= 0) RecipeOperation.REMOVE else RecipeOperation.STOP

    /** 跨维度与离线记录由玩家事件清理。这里只撤销仍在线且不再可见的来源。 */
    internal inline fun <P : Any> revokeHidden(
        sent: MutableSet<UUID>, online: Map<UUID, P>, allowed: (P) -> Boolean, revoke: (P) -> Unit,
    ) {
        val recipients = sent.iterator()
        while (recipients.hasNext()) {
            val player = online[recipients.next()] ?: continue
            if (allowed(player)) continue
            revoke(player)
            recipients.remove()
        }
    }

    fun discard(dimension: UUID) {
        val removed = entries.filterValues { it.dimension == dimension }.keys
        for (id in removed) removeEntry(id)?.synced?.close()
        if (removed.isNotEmpty()) refreshSourceGauges()
    }
    fun clear() {
        regions.clear()
        entries.clear()
        stoppedOnlyCount = 0
        activeSyncedCount = 0
    }

    private fun requireMutable(entry: Entry) =
        requireLocalized(entry.mode != ParticleRecipeMode.GPU) { translation("error.recipe.gpu_immutable") }

    internal fun freeze(r: ParticleRecipe): ParticleRecipe = r.copy(seeds = if (r.seeds is ProceduralSamples) r.seeds else r.seeds.toList(), visual = r.visual.copy(),
        variables = LinkedHashMap(r.variables), state = LinkedHashMap(r.state), lets = LinkedHashMap(r.lets),
        birth = LinkedHashMap(r.birth), motion = LinkedHashMap(r.motion), emitterUpdate = LinkedHashMap(r.emitterUpdate),
        probes = r.probes.toList(), emissions = r.emissions.map { it.copy(child = freeze(it.child)) },
        phases = r.phases?.let {
            it.copy(initLets = LinkedHashMap(it.initLets), tickLets = LinkedHashMap(it.tickLets),
                frameLets = LinkedHashMap(it.frameLets), frame = LinkedHashMap(it.frame))
        })

}
