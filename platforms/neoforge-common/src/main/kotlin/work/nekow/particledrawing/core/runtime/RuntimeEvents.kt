package work.nekow.particledrawing.core.runtime

import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.runtime.EventChannel
import work.nekow.particledrawing.runtime.EventDispatchReport
import work.nekow.particledrawing.runtime.EventFilter
import work.nekow.particledrawing.runtime.EventSubscription
import work.nekow.particledrawing.runtime.WorldEvent
import work.nekow.particledrawing.runtime.WorldEventType
import java.util.UUID

/**
 * 世界事件通道的宿主接线（CP-07）。
 *
 * 游戏侧回调（方块破坏/放置、区块加载/卸载、实体死亡、关卡加载/卸载）翻译成 [WorldEvent]
 * 后统一从 [emit] 进入：先派发给订阅者，再驱动实例的守卫与对账。
 * 自定义事件只允许 API 发出，命令只能订阅/过滤。
 */
internal object RuntimeEvents {
    private val channel = EventChannel()

    fun subscribe(
        filter: EventFilter,
        once: Boolean = false,
        priority: Int = 0,
        label: String = "",
        handler: (WorldEvent) -> Unit,
    ): UUID? = channel.subscribe(filter, once, priority, label, handler)

    fun unsubscribe(id: UUID): Boolean = channel.unsubscribe(id)

    fun unsubscribeLabel(prefix: String): Int = channel.unsubscribeLabel(prefix)

    fun subscriptions(): List<EventSubscription> = channel.subscriptions()

    fun size(): Int = channel.size

    /**
     * 发出一个事件：订阅者拿到一次性快照，随后实例守卫按事件规则求值。
     */
    fun emit(event: WorldEvent): EventDispatchReport {
        val report = channel.emit(event)
        RuntimeInstances.handleEvent(event)
        return report
    }

    /** 自定义事件入口；返回派发报告。 */
    fun emitCustom(
        key: ResourceId,
        dimension: ResourceId,
        position: Vec3?,
        owner: work.nekow.particledrawing.runtime.OwnerRef? = null,
        payload: Map<String, Double> = emptyMap(),
    ): EventDispatchReport = emit(
        WorldEvent(
            type = WorldEventType.CUSTOM,
            dimension = dimension,
            gameTick = RuntimeServer.gameTime(),
            position = position,
            owner = owner,
            customKey = key,
            payload = payload,
        ),
    )

    fun handleBlockBreak(level: ServerLevel, position: work.nekow.particledrawing.runtime.Pos3i, oldBlock: ResourceId?) {
        val dimension = RuntimeWorlds.dimension(level)
        emit(
            WorldEvent(
                WorldEventType.BLOCK_BREAK,
                dimension,
                level.gameTime,
                position = Vec3(position.x + 0.5, position.y + 0.5, position.z + 0.5),
                oldBlock = oldBlock,
                owner = work.nekow.particledrawing.runtime.OwnerRef.Block(dimension, position),
            ),
        )
    }

    fun handleBlockPlace(level: ServerLevel, position: work.nekow.particledrawing.runtime.Pos3i, newBlock: ResourceId?, oldBlock: ResourceId?) {
        val dimension = RuntimeWorlds.dimension(level)
        emit(
            WorldEvent(
                WorldEventType.BLOCK_PLACE,
                dimension,
                level.gameTime,
                position = Vec3(position.x + 0.5, position.y + 0.5, position.z + 0.5),
                oldBlock = oldBlock,
                newBlock = newBlock,
                owner = work.nekow.particledrawing.runtime.OwnerRef.Block(dimension, position),
            ),
        )
    }

    fun handleChunkLoad(level: ServerLevel, chunk: work.nekow.particledrawing.runtime.ChunkRef) {
        emit(
            WorldEvent(
                WorldEventType.CHUNK_LOAD,
                RuntimeWorlds.dimension(level),
                level.gameTime,
                position = Vec3(chunk.x * 16.0 + 8.0, 0.0, chunk.z * 16.0 + 8.0),
                payload = mapOf("chunk_x" to chunk.x.toDouble(), "chunk_z" to chunk.z.toDouble()),
            ),
        )
    }

    fun handleChunkUnload(level: ServerLevel, chunk: work.nekow.particledrawing.runtime.ChunkRef) {
        emit(
            WorldEvent(
                WorldEventType.CHUNK_UNLOAD,
                RuntimeWorlds.dimension(level),
                level.gameTime,
                position = Vec3(chunk.x * 16.0 + 8.0, 0.0, chunk.z * 16.0 + 8.0),
                payload = mapOf("chunk_x" to chunk.x.toDouble(), "chunk_z" to chunk.z.toDouble()),
            ),
        )
    }

    fun handleEntityDeath(level: ServerLevel, uuid: UUID, position: Vec3, entityType: ResourceId?) {
        emit(
            WorldEvent(
                WorldEventType.ENTITY_DEATH,
                RuntimeWorlds.dimension(level),
                level.gameTime,
                position = position,
                entity = uuid,
                owner = work.nekow.particledrawing.runtime.OwnerRef.Entity(uuid),
                payload = entityType?.let { mapOf("type" to it.hashCode().toDouble()) } ?: emptyMap(),
            ),
        )
    }

    fun handleLevelChange(level: ServerLevel, loaded: Boolean) {
        val type = if (loaded) WorldEventType.LEVEL_LOAD else WorldEventType.LEVEL_UNLOAD
        emit(WorldEvent(type, RuntimeWorlds.dimension(level), level.gameTime))
    }

    /**
     * 玩家进/离维度。离开事件发生在玩家已经传送到新维度之后，位置不再属于旧维度，
     * 因此 [position] 传 null 表示“位置未知”，避免旧维度事件携带新维度坐标。
     */
    fun handlePlayer(level: ServerLevel, player: ServerPlayer, joined: Boolean, position: Vec3? = null) {
        emit(
            WorldEvent(
                if (joined) WorldEventType.PLAYER_JOIN else WorldEventType.PLAYER_LEAVE,
                RuntimeWorlds.dimension(level),
                level.gameTime,
                position = position ?: if (joined) player.position().let { Vec3(it.x, it.y, it.z) } else null,
                entity = player.uuid,
            ),
        )
    }

    fun handleDimensionChange(level: ServerLevel, player: ServerPlayer) {
        emit(
            WorldEvent(
                WorldEventType.DIMENSION_CHANGE,
                RuntimeWorlds.dimension(level),
                level.gameTime,
                position = player.position().let { Vec3(it.x, it.y, it.z) },
                entity = player.uuid,
            ),
        )
    }

    fun clear() {
        channel.clear()
    }
}
