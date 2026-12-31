package work.nekow.particledrawing.core.runtime

import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.storage.LevelResource
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.InstallationMode
import work.nekow.particledrawing.runtime.BudgetLedger
import work.nekow.particledrawing.runtime.BudgetScope
import work.nekow.particledrawing.runtime.DimensionScheduler
import work.nekow.particledrawing.runtime.MetricsRegistry
import work.nekow.particledrawing.runtime.RuntimeResource
import work.nekow.particledrawing.runtime.TickContext
import work.nekow.particledrawing.util.ParticleUtils
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * 运行时原子能力的根入口（CP-12 的每维度调度、CP-14 的预算、CP-16 的指标都在这里持有）。
 *
 * 事件接线只做转发：游戏侧回调（版本专用文件）调用 onXxx，这里再分发给实例/事件通道。
 * 只在服务端主线程使用。
 */
internal object RuntimeServer {
    private val logger = LogManager.getLogger("ParticleDrawing")

    val metrics = MetricsRegistry()
    val budget = BudgetLedger()
    private val scheduler = DimensionScheduler()

    var server: MinecraftServer? = null
        private set

    private var initialized = false
    private var lastBudgetTick = 0L
    private val levelCallbacks = HashMap<ResourceId, java.util.UUID>()

    private data class PendingChunk(val level: ServerLevel, val chunk: work.nekow.particledrawing.runtime.ChunkRef, val loaded: Boolean)
    private val pendingChunks = ArrayDeque<PendingChunk>()

    fun gameTime(): Long = server?.tickCount?.toLong() ?: 0L

    fun anyLevel(): ServerLevel? = server?.overworld()

    // ── 生命周期 ────────────────────────────────────────────────────────────

    fun onServerStarted(server: MinecraftServer) {
        if (initialized && this.server === server) return
        this.server = server
        metrics.clear()
        budget.clear()
        budget.configure(BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.QUERIES_PER_TICK, MAX_QUERIES_PER_TICK)
        budget.configure(BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.BIRTHS_PER_TICK, MAX_BIRTHS_PER_TICK)
        RuntimeDefinitions.load(server)?.let { error ->
            logger.warn(
                "{}",
                translation(
                    "log.runtime.definition_load",
                    error.code,
                    error.detail ?: "",
                    error.target ?: "",
                ).resolve(),
            )
        }
        val replayFailures = RuntimeDefinitions.replayFailureCount()
        if (replayFailures > 0) {
            logger.warn("{}", translation("log.runtime.definition_replay_failed", replayFailures).resolve())
            metrics.increment("global", "definition_replay_errors", replayFailures.toLong())
        }
        for (level in server.allLevels) registerLevel(level)
        RuntimeInstances.init(server)
        RuntimeInstances.onServerStart(server)
        initialized = true
        logger.info("{}", translation("log.runtime.started").resolve())
    }

    fun onServerStopping() {
        server?.let { current ->
            RuntimeInstances.shutdown(current)
            RuntimeDefinitions.flush(current)
        }
        RuntimeInstances.clear()
        RuntimeEvents.clear()
        RuntimeDefinitions.clearMemory()
        scheduler.clear()
        levelCallbacks.clear()
        pendingChunks.clear()
        BlockPlacementFunctions.clear()
        metrics.clear()
        budget.clear()
        server = null
        initialized = false
    }

    private fun registerLevel(level: ServerLevel) {
        val dimension = RuntimeWorlds.dimension(level)
        if (levelCallbacks.containsKey(dimension)) return
        val id = scheduler.add(dimension, 0, "runtime:instances") { context ->
            RuntimeInstances.tickDimension(level, context.gameTime)
        } ?: return
        levelCallbacks[dimension] = id
    }

    private fun unregisterLevel(level: ServerLevel) {
        // 维度卸载时移除该维度的全部回调，重新加载后由 registerLevel 重新登记。
        val dimension = RuntimeWorlds.dimension(level)
        levelCallbacks.remove(dimension)?.let(scheduler::remove)
    }

    /** 每 tick 的主入口；按维度独立推进，不依赖主世界。单个运行时异常不能拖垮同一 tick 的其它粒子系统。 */
    fun tick(server: MinecraftServer) {
        this.server = server
        try {
            tickInternal(server)
        } catch (error: RuntimeException) {
            metrics.increment("global", "tick_errors")
            logger.error("{} {}", translation("log.runtime.tick", error.message ?: error.javaClass.simpleName).resolve(), error)
        }
    }

    private fun tickInternal(server: MinecraftServer) {
        if (!initialized) onServerStarted(server)
        val gameTime = server.tickCount.toLong()
        if (gameTime != lastBudgetTick) {
            budget.beginTick()
            lastBudgetTick = gameTime
        }
        RuntimeWorlds.beginTick(MAX_QUERIES_PER_TICK.toInt())
        drainChunks()
        BlockPlacementFunctions.tick()
        for (level in server.allLevels) {
            scheduler.dispatch(TickContext(RuntimeWorlds.dimension(level), gameTime))
        }
        RuntimeInstances.tickGlobal(server)
        metrics.gauge("global", "instances", RuntimeInstances.records().size.toLong())
        metrics.gauge("global", "event_subscriptions", RuntimeEvents.size().toLong())
        metrics.gauge("global", "guards", RuntimeInstances.guardCount().toLong())
        metrics.gauge("global", "sources", RuntimeInstances.sourceCount().toLong())
    }

    // ── 关卡 / 区块 ─────────────────────────────────────────────────────────

    fun onLevelLoad(level: ServerLevel) {
        registerLevel(level)
        RuntimeEvents.handleLevelChange(level, loaded = true)
        RuntimeInstances.onLevelLoad(level)
    }

    fun onLevelUnload(level: ServerLevel) {
        pendingChunks.removeIf { it.level === level }
        BlockPlacementFunctions.unload(level)
        RuntimeEvents.handleLevelChange(level, loaded = false)
        unregisterLevel(level)
        RuntimeInstances.onLevelUnload(level)
        RuntimeServer.metrics.drop("dimension:${RuntimeWorlds.dimension(level)}")
    }

    /**
     * 区块事件可能在 LevelChunk 提升到 FULL 之前触发，此时读世界会死锁。
     * 只入队，统一在下一 tick 处理。
     */
    fun queueChunkLoad(level: ServerLevel, chunk: work.nekow.particledrawing.runtime.ChunkRef) {
        pendingChunks.addLast(PendingChunk(level, chunk, loaded = true))
    }

    fun queueChunkUnload(level: ServerLevel, chunk: work.nekow.particledrawing.runtime.ChunkRef) {
        pendingChunks.addLast(PendingChunk(level, chunk, loaded = false))
    }

    private fun drainChunks() {
        if (pendingChunks.isEmpty()) return
        val batch = pendingChunks.toList()
        pendingChunks.clear()
        for (item in batch) {
            if (item.level !in (server?.allLevels ?: emptyList<ServerLevel>())) continue
            try {
                if (item.loaded) {
                    RuntimeEvents.handleChunkLoad(item.level, item.chunk)
                    RuntimeInstances.onChunkLoad(item.level, item.chunk)
                } else {
                    RuntimeEvents.handleChunkUnload(item.level, item.chunk)
                    RuntimeInstances.onChunkUnload(item.level, item.chunk)
                }
            } catch (error: RuntimeException) {
                logger.warn("{}", translation("log.runtime.chunk_event", error.message ?: error.javaClass.simpleName).resolve())
            }
        }
    }

    // ── 方块 / 实体 / 玩家 ──────────────────────────────────────────────────

    fun onBlockBreak(level: ServerLevel, position: work.nekow.particledrawing.runtime.Pos3i, oldBlock: ResourceId?) {
        RuntimeEvents.handleBlockBreak(level, position, oldBlock)
    }

    fun onBlockPlace(
        level: ServerLevel,
        position: work.nekow.particledrawing.runtime.Pos3i,
        newBlock: ResourceId?,
        oldBlock: ResourceId?,
    ) {
        if (InstallationMode.isStandalone()) BlockPlacementFunctions.enqueue(level, position, newBlock)
        RuntimeEvents.handleBlockPlace(level, position, newBlock, oldBlock)
    }

    fun onEntityDeath(level: ServerLevel, uuid: java.util.UUID, position: work.nekow.particledrawing.math.Vec3, type: ResourceId?) {
        RuntimeEvents.handleEntityDeath(level, uuid, position, type)
    }

    fun onPlayerJoin(level: ServerLevel, player: ServerPlayer) {
        RuntimeEvents.handlePlayer(level, player, joined = true)
    }

    fun onPlayerDimensionChange(level: ServerLevel, player: ServerPlayer) {
        RuntimeEvents.handleDimensionChange(level, player)
    }

    fun onPlayerLeave(level: ServerLevel, player: ServerPlayer) {
        // 换维度事件触发时玩家已在新维度，旧维度事件不能带新维度坐标。
        RuntimeEvents.handlePlayer(level, player, joined = false, position = null)
    }

    // ── 供现有粒子来源使用的可见性过滤 ─────────────────────────────────────

    fun allowSourceSync(sourceId: java.util.UUID, player: ServerPlayer): Boolean =
        RuntimeInstances.allowSourceSync(sourceId, player)

    fun claimSourceOwner(sourceId: java.util.UUID, instanceId: java.util.UUID) =
        RuntimeInstances.claimSource(sourceId, instanceId)

    fun unclaimSourceOwner(sourceId: java.util.UUID, instanceId: java.util.UUID) =
        RuntimeInstances.unclaimSource(sourceId, instanceId)

    // ── 预算 ────────────────────────────────────────────────────────────────

    fun requestQueries(count: Long): Long = budget.request(
        BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.QUERIES_PER_TICK, count,
    )

    fun requestBirths(count: Long, priority: Int = 0): Long = budget.request(
        BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.BIRTHS_PER_TICK, count, priority,
    )

    /** 快照文件按需保存（命令用）。 */
    fun saveSnapshots(): Boolean {
        val current = server ?: return false
        val instancesSaved = RuntimeInstances.saveNow(current)
        val definitionsSaved = RuntimeDefinitions.saveToDisk(current) == null
        return instancesSaved && definitionsSaved
    }

    /** 快照目录，供命令列出文件。 */
    fun dataDirectory(): Path? {
        val current = server ?: return null
        return current.getWorldPath(LevelResource.ROOT).resolve("data").resolve("particledrawing").also {
            runCatching { Files.createDirectories(it) }
        }
    }

    fun snapshotFile(name: String): Path? = dataDirectory()?.resolve("snapshots")?.resolve("$name.json")

    fun listSnapshotFiles(): List<String> {
        val directory = dataDirectory()?.resolve("snapshots") ?: return emptyList()
        if (!directory.exists()) return emptyList()
        return runCatching {
            Files.list(directory).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".json") }
                    .map { it.fileName.toString().removeSuffix(".json") }
                    .toList()
            }
        }.getOrElse { emptyList() }
    }

    fun isInitialized(): Boolean = initialized

    private const val MAX_QUERIES_PER_TICK = 65_536L
    private const val MAX_BIRTHS_PER_TICK = 65_536L
}
