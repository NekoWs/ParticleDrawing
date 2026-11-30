package work.nekow.particledrawing.core.runtime

import net.minecraft.server.level.ServerLevel
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent
import net.neoforged.neoforge.event.level.BlockEvent
import net.neoforged.neoforge.event.level.ChunkEvent
import net.neoforged.neoforge.event.level.LevelEvent
import net.neoforged.neoforge.event.level.BlockEvent.BreakEvent as BreakBlockEvent
import net.neoforged.neoforge.event.server.ServerStartedEvent
import net.neoforged.neoforge.event.server.ServerStoppingEvent
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.runtime.ChunkRef
import work.nekow.particledrawing.runtime.Pos3i

/**
 * 26.x 的事件接线：把 NeoForge 世界事件翻译成运行时事件（CP-07）。
 *
 * 1.21.1：方块破坏事件是 `BlockEvent.BreakEvent`，其余订阅点与 26.x 相同。
 */
@EventBusSubscriber(modid = ParticleDrawing.MODID)
@Suppress("unused")
object RuntimeEventHooks {

    @SubscribeEvent
    @JvmStatic
    fun onServerStarted(event: ServerStartedEvent) {
        RuntimeServer.onServerStarted(event.server)
    }

    @SubscribeEvent
    @JvmStatic
    fun onServerStopping(event: ServerStoppingEvent) {
        RuntimeServer.onServerStopping()
    }

    @SubscribeEvent
    @JvmStatic
    fun onLevelLoad(event: LevelEvent.Load) {
        (event.level as? ServerLevel)?.let(RuntimeServer::onLevelLoad)
    }

    @SubscribeEvent
    @JvmStatic
    fun onChunkLoad(event: ChunkEvent.Load) {
        val level = event.level as? ServerLevel ?: return
        val pos = event.chunk.pos
        RuntimeServer.queueChunkLoad(level, ChunkRef(pos.x, pos.z))
    }

    @SubscribeEvent
    @JvmStatic
    fun onChunkUnload(event: ChunkEvent.Unload) {
        val level = event.level as? ServerLevel ?: return
        val pos = event.chunk.pos
        RuntimeServer.queueChunkUnload(level, ChunkRef(pos.x, pos.z))
    }

    @SubscribeEvent
    @JvmStatic
    fun onBlockBreak(event: BreakBlockEvent) {
        if (event.isCanceled) return
        val level = event.level as? ServerLevel ?: return
        RuntimeServer.onBlockBreak(level, Pos3i(event.pos.x, event.pos.y, event.pos.z), blockId(event.state))
    }

    @SubscribeEvent
    @JvmStatic
    fun onBlockPlace(event: BlockEvent.EntityPlaceEvent) {
        if (event.isCanceled) return
        val level = event.level as? ServerLevel ?: return
        RuntimeServer.onBlockPlace(
            level, Pos3i(event.pos.x, event.pos.y, event.pos.z),
            blockId(event.placedBlock), blockId(event.state),
        )
    }

    @SubscribeEvent
    @JvmStatic
    fun onLivingDeath(event: LivingDeathEvent) {
        val entity = event.entity
        val level = entity.level() as? ServerLevel ?: return
        val type = ResourceId.parse(
            net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString(),
        )
        RuntimeServer.onEntityDeath(level, entity.uuid, entity.position().toCore(), type)
    }

    private fun blockId(state: net.minecraft.world.level.block.state.BlockState): ResourceId {
        val key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.block)
        return ResourceId(key.namespace, key.path)
    }
}
