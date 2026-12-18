package work.nekow.particledrawing.core.server

import net.minecraft.server.MinecraftServer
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
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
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

        fun updated(next: ParticleRecipe) {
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
        RecipeRuntime.requireCadence(recipe, burst)
        ParticleRecipeExecution.validate(recipe, anchor, burst, mode)
        if (replacement != null) {
            requireLocalized(!burst && !synced && mode == ParticleRecipeMode.INSTANCED &&
                replacement.targets.size <= MAX_REPLACEMENT_TARGETS &&
                replacement.predicate.length <= ParticleRecipe.MAX_EXPRESSION) {
                translation("error.command.v2.replace_launch")
            }
            validateReplacementRecipe(recipe, anchor)
            val selector = RecipeExpressions.SelectorCheck(replacement.predicate)
            for (target in replacement.targets) {
                val entry = requireNotNullLocalized(entries[target]) { translation("error.recipe.ended") }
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
            // owner 必须在首次 sync 之前登记，否则可见性过滤在首次下发时会被绕过。
            owner?.let { RuntimeServer.claimSourceOwner(id, it) }
            for (player in level.players()) sync(id, entry, player, ParticleUtils.dimensionUUID(player.level()), initial = true)
            id
        }
    }

    private fun validateReplacementRecipe(recipe: ParticleRecipe, anchor: RecipeAnchor) {
        requireLocalized(anchor.entity == null && recipe.simulationRange == 0.0 && recipe.spacing == 0.0 &&
            recipe.emitFromTick == 0 && recipe.emitUntilTick == 1 &&
            recipe.seeds !is ProceduralSamples.Curve && recipe.seeds.size == minOf(recipe.rate, recipe.maxAlive)) {
            translation("error.command.v2.replace_launch")
        }
    }

    internal fun checkUpdate(id: UUID, recipe: ParticleRecipe, anchor: RecipeAnchor) {
        val entry = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(entry)
        RecipeRuntime.requireCadence(recipe, entry.burst)
        ParticleRecipeExecution.validate(recipe, anchor, entry.burst, entry.mode)
        if (entry.replacement != null) validateReplacementRecipe(recipe, anchor)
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
        if (entry.replacement != null) validateReplacementRecipe(entry.recipe, anchor)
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
        if (e.replacement != null) validateReplacementRecipe(recipe, e.anchor)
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
        e.updated(frozen)
        e.recipe = frozen
        send(e, level, ParticleRecipePayload(id, RecipeOperation.UPDATE, recipe = e.recipe))
    }

    fun anchor(id: UUID, anchor: RecipeAnchor, level: ServerLevel) {
        val e = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
        requireMutable(e)
        if (e.replacement != null) validateReplacementRecipe(e.recipe, anchor)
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
            send(e, level, ParticleRecipePayload(id, RecipeOperation.REMOVE))
            removeEntry(id)
            refreshSourceGauges()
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

    fun impulse(level: ServerLevel, targets: List<UUID>, impulse: RecipeSegmentImpulse) {
        val intended = targets.distinct().map { id ->
            val entry = requireNotNullLocalized(entries[id]) { translation("error.recipe.ended") }
            requireLocalized(entry.synced == null && entry.mode != ParticleRecipeMode.GPU) {
                translation("error.recipe.impulse_mode")
            }
            id to entry
        }
        for (player in level.players()) {
            intended.mapNotNull { (id, entry) -> id.takeIf { player.uuid in entry.sent } }
                .chunked(ParticleRecipeImpulsePayload.MAX_TARGETS).forEach {
                    LoaderPlatform.sendToPlayer(player, ParticleRecipeImpulsePayload(it, impulse))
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
        val tickRate = server.tickRateManager()
        val clientStepMs = if (tickRate.runsNormally()) tickRate.millisecondsPerTick() else 0f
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
            val e = removeEntry(id) ?: continue
            if (e.synced != null) {
                e.synced.close()
                continue
            }
            val level = levelsByDimension[e.dimension] ?: continue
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
                val operation = revocationOperation(e.curve != null, e.maxLifetime)
                LoaderPlatform.sendToPlayer(player, ParticleRecipePayload(id, operation))
                RuntimeServer.metrics.increment("global", "visibility_revocations")
            }
        }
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
